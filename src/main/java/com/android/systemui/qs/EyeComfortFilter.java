package com.android.systemui.qs;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

final class EyeComfortFilter {
    private static final String TAG = "EyeComfortFilter";
    private static final int TYPE_SECURE_SYSTEM_OVERLAY = 2015;
    private static final int PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY = 1 << 20;
    private static final int FILTER_COLOR = 0x55222200;
    static final int MAX_STRENGTH = 100;
    private static final long FADE_MS = 1_000L;

    private static View sOverlay;
    private static boolean sEnabled;

    private EyeComfortFilter() {
    }

    static boolean isEnabled() {
        return sEnabled;
    }

    static int getStrength(Context context) {
        return Math.max(0, Math.min(MAX_STRENGTH,
                context.getSharedPreferences("panel_theme", Context.MODE_PRIVATE)
                        .getInt("eye_strength", MAX_STRENGTH)));
    }

    static int colorAtStrength(int strength) {
        return (Math.round((FILTER_COLOR >>> 24) * strength / (float) MAX_STRENGTH) << 24)
                | (FILTER_COLOR & 0xFFFFFF);
    }

    static void previewStrength(int strength) {
        if (sEnabled && sOverlay != null) {
            sOverlay.setBackgroundColor(colorAtStrength(strength));
        }
    }

    static void saveStrength(Context context, int strength) {
        context.getSharedPreferences("panel_theme", Context.MODE_PRIVATE)
                .edit().putInt("eye_strength", strength).apply();
    }

    static boolean setEnabled(Context context, boolean enabled, boolean animate) {
        WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windows == null) {
            return false;
        }
        if (enabled && sOverlay == null) {
            View overlay = new View(context);
            overlay.setBackgroundColor(colorAtStrength(getStrength(context)));
            overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            overlay.setAlpha(animate ? 0f : 1f);
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    TYPE_SECURE_SYSTEM_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN, PixelFormat.TRANSLUCENT);
            if (Build.VERSION.SDK_INT >= 28) {
                params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                params.setFitInsetsTypes(0);
            }
            params.setTitle("ScreenFilter");
            excludeFromCapture(params);
            try {
                windows.addView(overlay, params);
                sOverlay = overlay;
            } catch (RuntimeException error) {
                Log.w(TAG, "unable to attach filter", error);
                return false;
            }
        }

        sEnabled = enabled;
        View overlay = sOverlay;
        if (overlay == null) {
            return true;
        }
        overlay.animate().cancel();
        if (!animate) {
            if (enabled) {
                overlay.setAlpha(1f);
            } else {
                remove(windows, overlay);
            }
        } else if (enabled) {
            overlay.animate().alpha(1f).setDuration(FADE_MS).start();
        } else {
            overlay.animate().alpha(0f).setDuration(FADE_MS)
                    .withEndAction(() -> remove(windows, overlay)).start();
        }
        return true;
    }

    private static void remove(WindowManager windows, View overlay) {
        if (sOverlay == overlay && !sEnabled) {
            windows.removeView(overlay);
            sOverlay = null;
        }
    }

    private static void excludeFromCapture(WindowManager.LayoutParams params) {
        // As in Xposed Edge, keep the tint out of the backdrop's screenshot.
        try {
            java.lang.reflect.Field flags =
                    WindowManager.LayoutParams.class.getField("privateFlags");
            flags.setInt(params, flags.getInt(params) | PRIVATE_FLAG_IS_ROUNDED_CORNERS_OVERLAY);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "capture exclusion unavailable", error);
        }
    }
}
