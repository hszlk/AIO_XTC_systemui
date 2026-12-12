package com.android.systemui.statusbar.phone;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * Screen capture + fast blur helper for the "fake glass" pull-down background.
 *
 * Why this exists: the device runs Android 8.1 (API 27).  That platform has no
 * compositor blur (no RenderEffect / no background blur radius / FLAG_BLUR_BEHIND
 * is ignored since API 14), so a real-time blurred backdrop of the window below
 * can only be faked by capturing the screen and blurring it ourselves.
 *
 * Implementation notes for the weak hardware (1 GB RAM, Cortex-A53 class):
 *   - capture directly at a small target size (SurfaceControl.screenshot can
 *     scale), so no full-size bitmap ever exists in our heap;
 *   - blur with two separable box-blur passes on the small bitmap (integer
 *     pixels, no RenderScript init cost, no per-frame allocations);
 *   - the captured small bitmap is drawn stretched by the glass view, which
 *     hides the low resolution while looking like frosted glass.
 *
 * The screenshot call is a hidden framework API, reached through reflection so
 * the app keeps compiling against the public SDK.  SystemUI holds
 * READ_FRAME_BUFFER in the manifest, which is what the platform checks.
 */
public final class ScreenBlur {

    private static final String TAG = "ScreenBlur";

    private ScreenBlur() {
    }

    static Bitmap captureSharpFrame(android.content.Context context, int width, int height,
            long deadline) {
        if (width <= 0 || height <= 0 || !canCapture(deadline)) return null;
        Bitmap shot = softwareFrame(capture(width, height));
        if (shot != null) return shot;

        if (Build.VERSION.SDK_INT >= 30 && canCapture(deadline)) {
            waitForFrame();
            if (canCapture(deadline)) {
                shot = softwareFrame(capture(width, height));
                if (shot != null) return shot;
            }
        }
        return context != null && canCapture(deadline)
                ? captureViaMirror(context, width, height, deadline) : null;
    }

    private static boolean canCapture(long deadline) {
        return !Thread.currentThread().isInterrupted() && SystemClock.uptimeMillis() < deadline;
    }

    private static void waitForFrame() {
        try {
            Thread.sleep(16L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static Bitmap softwareFrame(Bitmap shot) {
        if (shot == null) return null;
        if (shot.getConfig() == Bitmap.Config.HARDWARE) {
            Bitmap hardware = shot;
            try {
                shot = hardware.copy(Bitmap.Config.ARGB_8888, false);
            } finally {
                hardware.recycle();
            }
        }
        if (shot == null || hasImageContent(shot)) return shot;
        shot.recycle();
        return null;
    }

    private static boolean hasImageContent(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        for (int row = 0; row <= 16; row++) {
            int y = row * (height - 1) / 16;
            for (int col = 0; col <= 16; col++) {
                int x = col * (width - 1) / 16;
                int color = bitmap.getPixel(x, y);
                if ((color >>> 24) != 0 && (color & 0x00ffffff) != 0) return true;
            }
        }
        return false;
    }

    static Bitmap blurFrame(Bitmap sharp) {
        // One pass on the reduced snapshot also feeds the independent control blur.
        return blurShot(sharp, sharp.getWidth(), sharp.getHeight(), 4, 1);
    }

    static Bitmap fitImage(Bitmap image, int width, int height) {
        float scale = Math.max((float) width / image.getWidth(),
                (float) height / image.getHeight());
        float x = (width - image.getWidth() * scale) / 2f;
        float y = (height - image.getHeight() * scale) / 2f;
        Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(output);
        canvas.drawColor(0xFF15191D);
        canvas.drawBitmap(image, null, new android.graphics.RectF(x, y, width - x, height - y),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        return output;
    }

    /** Mirror-based capture: no hidden API, failures are ordinary exceptions. */
    private static Bitmap captureViaMirror(android.content.Context context, int width, int height,
            long deadline) {
        android.media.ImageReader reader = null;
        android.hardware.display.VirtualDisplay display = null;
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            context.getSystemService(android.content.Context.DISPLAY_SERVICE);
            if (dm == null) {
                return null;
            }
            int dpi = context.getResources().getDisplayMetrics().densityDpi;
            reader = android.media.ImageReader.newInstance(width, height,
                    android.graphics.PixelFormat.RGBA_8888, 2);
            display = dm.createVirtualDisplay("xtc-panel-blur", width, height, dpi,
                    reader.getSurface(),
                    android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR);
            if (display == null) {
                return null;
            }
            while (canCapture(deadline)) {
                try (android.media.Image image = reader.acquireLatestImage()) {
                    if (image != null) {
                        Bitmap frame = softwareFrame(copyImage(image, width, height));
                        if (frame != null) return frame;
                    }
                }
                waitForFrame();
            }
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "mirror capture failed: " + t);
            return null;
        } finally {
            if (display != null) {
                try {
                    display.release();
                } catch (Throwable ignored) {
                }
            }
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Bitmap copyImage(android.media.Image image, int width, int height) {
        android.media.Image.Plane[] planes = image.getPlanes();
        if (planes.length == 0 || planes[0].getPixelStride() != 4) return null;

        java.nio.ByteBuffer source = planes[0].getBuffer();
        int rowStride = planes[0].getRowStride();
        int rowBytes = width * 4;
        int start = source.position();
        int limit = source.limit();
        if (rowStride < rowBytes || limit - start < (height - 1) * rowStride + rowBytes) {
            return null;
        }

        java.nio.ByteBuffer pixels = source;
        if (rowStride != rowBytes) {
            pixels = java.nio.ByteBuffer.allocate(rowBytes * height);
            for (int row = 0; row < height; row++) {
                int offset = start + row * rowStride;
                source.limit(limit);
                source.position(offset);
                source.limit(offset + rowBytes);
                pixels.put(source);
            }
            pixels.flip();
        }
        Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        result.copyPixelsFromBuffer(pixels);
        return result;
    }

    /**
     * Captures the current screen into a blurred bitmap of roughly
     * {@code width x height} pixels.  Returns null when capture is unavailable
     * (e.g. secure window on top) - callers must keep a fallback background.
     */
    public static Bitmap captureAndBlur(int width, int height) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        Bitmap shot = capture(width, height);
        if (shot == null) {
            return null;
        }
        try {
            return blurShot(shot, width, height);
        } finally {
            shot.recycle();
        }
    }

    /** Repaints the capture into a mutable ARGB bitmap and box-blurs it. */
    private static Bitmap blurShot(Bitmap shot, int width, int height) {
        return blurShot(shot, width, height, 2, 2);
    }

    private static Bitmap blurShot(Bitmap shot, int width, int height, int radius, int passes) {
        Bitmap argb = null;
        try {
            argb = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(argb);
            android.graphics.Paint paint = new android.graphics.Paint(
                    android.graphics.Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(shot, null, new Rect(0, 0, width, height), paint);
        } catch (Throwable t) {
            Log.w(TAG, "cannot copy capture into a mutable bitmap: " + t);
            if (argb != null) {
                argb.recycle();
            }
            return null;
        }
        if (argb == null) {
            return null;
        }
        try {
            for (int i = 0; i < passes; i++) {
                boxBlur(argb, radius);
            }
        } catch (Throwable t) {
            Log.w(TAG, "blur failed: " + t);
            argb.recycle();
            return null;
        }
        return argb;
    }

    /** Display-size Rect used as sourceCrop: API 30 JNI dereferences it, null aborts. */
    private static Rect displayRect() {
        try {
            android.util.DisplayMetrics dm =
                    android.content.res.Resources.getSystem().getDisplayMetrics();
            int w = Math.max(1, dm.widthPixels);
            int h = Math.max(1, dm.heightPixels);
            return new Rect(0, 0, w, h);
        } catch (Throwable t) {
            return new Rect(0, 0, 1, 1);
        }
    }

    /** Real display token; getInternalDisplayToken() may be null, then try physical ids. */
    private static Object resolveDisplayToken() {
        try {
            Class<?> sc = Class.forName("android.view.SurfaceControl");
            try {
                Method m = sc.getDeclaredMethod("getInternalDisplayToken");
                m.setAccessible(true);
                Object t = m.invoke(null);
                if (t != null) {
                    Log.i(TAG, "display token: internal " + t);
                    return t;
                }
            } catch (Throwable ignored) {
            }
            try {
                Method gpt = sc.getDeclaredMethod("getPhysicalDisplayToken", long.class);
                gpt.setAccessible(true);
                for (long id = 0; id <= 3; id++) {
                    try {
                        Object t = gpt.invoke(null, id);
                        if (t != null) {
                            Log.i(TAG, "display token: physical[" + id + "] " + t);
                            return t;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "getPhysicalDisplayToken unavailable: " + t);
            }
        } catch (Throwable t) {
            Log.w(TAG, "token resolve failed: " + t);
        }
        return null;
    }

    private static Bitmap capture(int width, int height) {
        final Rect crop = displayRect();
        final int sdk = android.os.Build.VERSION.SDK_INT;
        Log.i(TAG, "capture " + width + "x" + height + " crop=" + crop + " sdk=" + sdk);
        try {
            Class<?> sc = Class.forName("android.view.SurfaceControl");
            Object token = resolveDisplayToken();

            // API 30+: nativeScreenshot needs a NON-NULL token AND a NON-NULL
            // sourceCrop - a null Rect makes the JNI layer call GetIntField on
            // null and abort the process (this is what killed SystemUI before).
            if (token != null) {
                try {
                    Method ns = sc.getDeclaredMethod("nativeScreenshot",
                            Class.forName("android.os.IBinder"), Rect.class,
                            int.class, int.class, boolean.class, int.class, boolean.class);
                    ns.setAccessible(true);
                    Object bmp = ns.invoke(null, token, crop, width, height, false, 0, false);
                    if (bmp instanceof Bitmap) {
                        return (Bitmap) bmp;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "nativeScreenshot failed: " + t);
                }
            } else if (sdk >= 30) {
                Log.i(TAG, "no display token on API" + sdk + ", blur skipped");
                return null;
            }

            // All remaining overloads: pass the REAL rect, never null.
            try {
                Method m = sc.getMethod("screenshot", Rect.class, int.class, int.class, int.class);
                Object bmp = m.invoke(null, crop, width, height, 0);
                if (bmp instanceof Bitmap) {
                    return (Bitmap) bmp;
                }
            } catch (NoSuchMethodException ignored) {
            }
            try {
                Method m = sc.getMethod("screenshot", int.class, int.class, int.class);
                Object bmp = m.invoke(null, width, height, 0);
                if (bmp instanceof Bitmap) {
                    return (Bitmap) bmp;
                }
            } catch (NoSuchMethodException ignored) {
            }
            try {
                Method m = sc.getMethod("screenshot", int.class, int.class);
                Object bmp = m.invoke(null, width, height);
                if (bmp instanceof Bitmap) {
                    return (Bitmap) bmp;
                }
            } catch (NoSuchMethodException ignored) {
            }
        } catch (Throwable t) {
            Log.w(TAG, "screen capture unavailable: " + t);
        }
        return null;
    }
    /** In-place separable box blur (two passes: horizontal then vertical). */
    private static void boxBlur(Bitmap bitmap, int radius) {
        if (radius <= 0 || bitmap == null || bitmap.isRecycled() || !bitmap.isMutable()) {
            return;
        }
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        final int[] pixels = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        final int[] tmp = new int[w * h];
        // horizontal
        int div = radius * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -radius; i <= radius; i++) {
                int x = clamp(i, w);
                int c = pixels[row + x];
                rSum += (c >> 16) & 0xFF;
                gSum += (c >> 8) & 0xFF;
                bSum += c & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = 0xFF000000 | ((rSum / div) << 16) | ((gSum / div) << 8) | (bSum / div);
                int addX = clamp(x + radius + 1, w);
                int subX = clamp(x - radius, w);
                int add = pixels[row + addX];
                int sub = pixels[row + subX];
                rSum += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gSum += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bSum += (add & 0xFF) - (sub & 0xFF);
            }
        }
        // vertical
        for (int x = 0; x < w; x++) {
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -radius; i <= radius; i++) {
                int y = clamp(i, h);
                int c = tmp[y * w + x];
                rSum += (c >> 16) & 0xFF;
                gSum += (c >> 8) & 0xFF;
                bSum += c & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                pixels[y * w + x] = 0xFF000000 | ((rSum / div) << 16) | ((gSum / div) << 8) | (bSum / div);
                int addY = clamp(y + radius + 1, h);
                int subY = clamp(y - radius, h);
                int add = tmp[addY * w + x];
                int sub = tmp[subY * w + x];
                rSum += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gSum += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bSum += (add & 0xFF) - (sub & 0xFF);
            }
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    private static int clamp(int v, int size) {
        if (v < 0) {
            return 0;
        }
        return v >= size ? size - 1 : v;
    }
}
