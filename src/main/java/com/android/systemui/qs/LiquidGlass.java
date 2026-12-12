package com.android.systemui.qs;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.LightingColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Xfermode;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ScrollView;

import com.android.systemui.R;

import java.util.ArrayList;

/** Reprojects a static backdrop along the edges of each glass control. */
public final class LiquidGlass implements ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnPreDrawListener {
    private static final boolean USE_GPU = Build.VERSION.SDK_INT >= 30;
    // Solid center color of DC_SYSUI's setting_func_enable_bg.png.
    static final int ACTIVE_COLOR = 0xFF008AFF;
    private static final LightingColorFilter LIGHT_BACKDROP = new LightingColorFilter(0xFFCCCCCC, 0);
    private static final LightingColorFilter DARK_BACKDROP = new LightingColorFilter(0xFF969696, 0);
    private static final ColorFilter[][] PRISM_FILTERS = {
            {new LightingColorFilter(0x00CC0000, 0), new LightingColorFilter(0x0000CC00, 0),
                    new LightingColorFilter(0x000000CC, 0)},
            {new LightingColorFilter(0x00960000, 0), new LightingColorFilter(0x00009600, 0),
                    new LightingColorFilter(0x00000096, 0)},
            {new LightingColorFilter(0x00FF0000, 0), new LightingColorFilter(0x0000FF00, 0),
                    new LightingColorFilter(0x000000FF, 0)}
    };
    private static final Xfermode PRISM_SOURCE = new PorterDuffXfermode(PorterDuff.Mode.SRC);
    private static final Xfermode PRISM_ADD = new PorterDuffXfermode(PorterDuff.Mode.ADD);
    private static final Xfermode PRISM_MASK = new PorterDuffXfermode(PorterDuff.Mode.DST_IN);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Host {
        Surface getGlassSurface();
    }

    enum Kind { BOARD, PILL, BUTTON }

    private static final class RimLight implements SensorEventListener, DisplayManager.DisplayListener {
        private static final int SAMPLE_US = 40_000;
        private static final float STEPS = 16f;
        private final View mHost;
        private final Runnable mChanged;
        private final float[] mRotation = new float[9];
        private DisplayManager mDisplays;
        private SensorManager mSensors;
        private Sensor mOrientation;
        private boolean mActive;
        private long mLastSample;
        private float mX, mY;
        private int mStepX, mStepY;

        RimLight(View host, Runnable changed) {
            mHost = host;
            mChanged = changed;
        }

        void setVisible(boolean visible) {
            if (visible && mDisplays == null) {
                Context context = mHost.getContext();
                mSensors = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
                // The game rotation vector uses the gyroscope without needing magnetic north.
                mOrientation = mSensors == null ? null
                        : mSensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
                if (mOrientation == null) return;
                mDisplays = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
                if (mDisplays != null) mDisplays.registerDisplayListener(this, MAIN);
            } else if (!visible && mDisplays != null) {
                mDisplays.unregisterDisplayListener(this);
                mDisplays = null;
            }
            updateSampling();
        }

        private void updateSampling() {
            Display display = mDisplays == null ? null : mHost.getDisplay();
            boolean active = display != null && display.getState() == Display.STATE_ON;
            if (active == mActive) return;
            if (!active) {
                mActive = false;
                mSensors.unregisterListener(this);
                mLastSample = 0;
                return;
            }
            try {
                mActive = mSensors.registerListener(this, mOrientation, SAMPLE_US, MAIN);
            } catch (RuntimeException unavailable) {
                Log.w("LiquidGlass", "Tilt highlight unavailable", unavailable);
            }
        }

        @Override
        public void onDisplayAdded(int displayId) {}

        @Override
        public void onDisplayRemoved(int displayId) {
            updateSampling();
        }

        @Override
        public void onDisplayChanged(int displayId) {
            updateSampling();
        }

        @Override
        public void onSensorChanged(SensorEvent event) {
            if (!mActive || event.values.length < 3 || (mLastSample != 0
                    && event.timestamp - mLastSample < 34_000_000L)) return;
            SensorManager.getRotationMatrixFromVector(mRotation, event.values);
            // The last row projects world-up onto the device axes, independent of yaw.
            float x = mRotation[6], y = mRotation[7];
            if (!Float.isFinite(x) || !Float.isFinite(y)) return;
            Display display = mHost.getDisplay();
            int rotation = display == null ? android.view.Surface.ROTATION_0 : display.getRotation();
            float screenX = x, screenY = -y;
            switch (rotation) {
                case android.view.Surface.ROTATION_90: screenX = y; screenY = x; break;
                case android.view.Surface.ROTATION_180: screenX = -x; screenY = y; break;
                case android.view.Surface.ROTATION_270: screenX = -y; screenY = -x; break;
            }
            float blend = mLastSample == 0 ? 1f : 0.38f;
            mLastSample = event.timestamp;
            mX += (clampUnit(screenX) - mX) * blend;
            mY += (clampUnit(screenY) - mY) * blend;
            int stepX = lightStep(mX, mStepX);
            int stepY = lightStep(mY, mStepY);
            if (stepX != mStepX || stepY != mStepY) {
                mStepX = stepX;
                mStepY = stepY;
                mChanged.run();
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}

        private static float clampUnit(float value) {
            return Math.max(-1f, Math.min(1f, value));
        }

        private static int lightStep(float value, int previous) {
            float target = value * STEPS;
            return Math.abs(target - previous) > 0.74f ? Math.round(target) : previous;
        }
    }

    static final class Preview extends View {
        private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Surface mSurface = new Surface(this, Kind.PILL, true);
        private final RimLight mLight = new RimLight(this, this::postInvalidateOnAnimation);
        private Bitmap mSharp;
        private Backdrop mPreviewBackdrop;
        private FramePixels mPreviewPixels;
        private int mStrength = -1;

        Preview(Context context) {
            super(context);
            mSurface.mLight = mLight;
        }

        @Override
        public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            mLight.setVisible(visible);
            if (!visible) releasePreview();
        }

        @Override
        protected void onDetachedFromWindow() {
            mLight.setVisible(false);
            releasePreview();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            releasePreview();
            if (width <= 0 || height <= 0) {
                return;
            }
            float density = getResources().getDisplayMetrics().density;
            float inset = Math.min(8f * density, Math.min(width, height) / 4f);
            mSurface.setBounds(inset, inset, width - inset, height - inset, 8f * density);
        }

        private void releasePreview() {
            mSharp = null;
            mPreviewBackdrop = null;
            mPreviewPixels = null;
            mStrength = -1;
            mSurface.release();
        }

        private static Bitmap grid(int width, int height, float density) {
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint lines = new Paint(Paint.ANTI_ALIAS_FLAG);
            canvas.drawColor(0xFF18262B);
            lines.setColor(0xFF71C4C1);
            lines.setStrokeWidth(Math.max(1f, density));
            float step = Math.max(1f, Math.round(8f * density));
            for (float x = width % step / 2f; x < width; x += step) {
                canvas.drawLine(x, 0f, x, height, lines);
            }
            for (float y = height % step / 2f; y < height; y += step) {
                canvas.drawLine(0f, y, width, y, lines);
            }
            return bitmap;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (getWidth() <= 0 || getHeight() <= 0 || mSurface.mBounds.isEmpty()) {
                return;
            }
            if (mSharp == null) {
                mSharp = grid(getWidth(), getHeight(), getResources().getDisplayMetrics().density);
            }
            PanelAppearance appearance = PanelAppearance.get(getContext());
            mSurface.updateControlCorners(appearance);
            canvas.drawBitmap(mSharp, 0f, 0f, mPaint);
            if (!appearance.glass) {
                mSurface.draw(canvas, false, appearance, true);
                return;
            }
            if (canvas.isHardwareAccelerated() || !USE_GPU) {
                boolean mapped = !USE_GPU;
                if (mapped && mPreviewPixels == null) mPreviewPixels = new FramePixels(mSharp, 1f);
                mSurface.mFramePixels = mapped ? mPreviewPixels : null;
                mSurface.setTexture(mSharp, 1f, 0f, 0f);
            } else if (mStrength != appearance.distortion || mSurface.mLens == null) {
                if (mPreviewBackdrop == null) {
                    mPreviewBackdrop = new Backdrop(mSharp, getWidth(), getHeight());
                }
                mStrength = appearance.distortion;
                RectF bounds = mSurface.mBounds;
                mSurface.mLens = refract(new Lens(mSurface, bounds.left, bounds.top),
                        mPreviewBackdrop, mStrength, true, 1f);
            }
            mSurface.draw(canvas, false, appearance, true);
        }
    }

    public static final class Surface {
        private static final long PULSE_MS = 420L;
        private static final int BITMAP_GRID = 10;
        private final View mOwner;
        private final Kind mKind;
        private final boolean mAdjustableCorners;
        private final RectF mBounds = new RectF();
        private final Path mShape = new Path();
        private final Paint mTone = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mInnerRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mImage = new Paint(Paint.FILTER_BITMAP_FLAG);
        private RimLight mLight;
        private Matrix mRimMatrix;
        private int mRenderedLightX, mRenderedLightY;
        private float mRadius;
        private float mDefaultRadius;
        private Bitmap mLens;
        private Mesh mMesh;
        private LegacyLens mLegacyLens;
        private FramePixels mFramePixels;
        private Bitmap mTexture;
        private BitmapShader mTextureShader;
        private Matrix mTextureMatrix;
        private float mTextureScale, mTextureX, mTextureY;
        private int mMeshStrength = -1;
        private boolean mMeshFull;
        private long mPulseStart = -1;
        private float mPulseX, mPulseY, mPulseRadius, mWave, mWaveWidth, mWaveSize;
        private float[] mBitmapGrid;
        private boolean mBackdropCovered;

        Surface(View owner, Kind kind) {
            this(owner, kind, kind == Kind.BOARD);
        }

        Surface(View owner, Kind kind, boolean adjustableCorners) {
            mOwner = owner;
            mKind = kind;
            mAdjustableCorners = adjustableCorners;
            mRim.setStyle(Paint.Style.STROKE);
            mInnerRim.setStyle(Paint.Style.STROKE);
        }

        void setBounds(RectF rect, float radius) {
            setBounds(rect.left, rect.top, rect.right, rect.bottom, radius);
        }

        boolean visibleBounds(Rect result) {
            if (!mOwner.isShown() || !mOwner.getLocalVisibleRect(result) || mBounds.isEmpty()) return false;
            return result.intersect((int)Math.ceil(mBounds.left), (int)Math.ceil(mBounds.top),
                    (int)Math.floor(mBounds.right), (int)Math.floor(mBounds.bottom));
        }

        void setBounds(float left, float top, float right, float bottom, float radius) {
            mDefaultRadius = radius;
            if (mAdjustableCorners) {
                radius = controlRadius(PanelAppearance.get(mOwner.getContext()));
            }
            setGeometry(left, top, right, bottom, radius);
        }

        private float controlRadius(PanelAppearance appearance) {
            return appearance.controlCorners == PanelAppearance.DEFAULT_CONTROL_CORNERS
                    ? mDefaultRadius
                    : appearance.controlCorners * mOwner.getResources().getDisplayMetrics().density;
        }

        private void updateControlCorners(PanelAppearance appearance) {
            if (mAdjustableCorners) {
                setGeometry(mBounds.left, mBounds.top, mBounds.right, mBounds.bottom,
                        controlRadius(appearance));
            }
        }

        private void setGeometry(float left, float top, float right, float bottom, float radius) {
            radius = Math.max(0f, Math.min(radius, Math.min(right - left, bottom - top) / 2f));
            if (mBounds.left == left && mBounds.top == top && mBounds.right == right
                    && mBounds.bottom == bottom && mRadius == radius) {
                return;
            }
            mLens = null;
            mMesh = null;
            mLegacyLens = null;
            mBounds.set(left, top, right, bottom);
            mRadius = radius;
            mShape.reset();
            if (mBounds.isEmpty()) {
                return;
            }
            if (radius == 0f) {
                mShape.addRect(mBounds, Path.Direction.CW);
            } else if (mKind != Kind.BOARD) {
                mShape.addRoundRect(mBounds, radius, radius, Path.Direction.CW);
            } else {
                // Use the same 4.5 exponent as the reference, only on resize.
                for (int corner = 0; corner < 4; corner++) {
                    float cx = corner < 2 ? right - radius : left + radius;
                    float cy = corner == 0 || corner == 3 ? top + radius : bottom - radius;
                    for (int i = 0; i <= 12; i++) {
                        double angle = (corner - 1 + i / 12.0) * Math.PI / 2.0;
                        float x = cx + radius * superellipse(Math.cos(angle));
                        float y = cy + radius * superellipse(Math.sin(angle));
                        if (corner == 0 && i == 0) {
                            mShape.moveTo(x, y);
                        } else {
                            mShape.lineTo(x, y);
                        }
                    }
                }
                mShape.close();
            }
            mRim.setStrokeWidth(1.7f);
            mRim.setShader(new LinearGradient(left, top, right, bottom,
                    new int[]{0xFFFFFFFF, 0xBFFFFFFF, 0x28FFFFFF, 0x60FFFFFF, 0xDFFFFFFF},
                    new float[]{0f, 0.23f, 0.55f, 0.79f, 1f}, Shader.TileMode.CLAMP));
            mInnerRim.setStrokeWidth(3.8f);
            mInnerRim.setShader(new LinearGradient(left, top, right, bottom,
                    new int[]{0x54FFFFFF, 0x00FFFFFF, 0x24FFFFFF},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            mRenderedLightX = mRenderedLightY = 0;
        }

        private static float superellipse(double value) {
            return (float) Math.copySign(Math.pow(Math.abs(value), 2.0 / 4.5), value);
        }

        void draw(Canvas canvas, boolean active) {
            PanelAppearance appearance = PanelAppearance.get(mOwner.getContext());
            updateControlCorners(appearance);
            draw(canvas, active, appearance, appearance.needsFullGlassSample());
        }

        void pulse(float x, float y) {
            if (mBounds.isEmpty() || !PanelAppearance.get(mOwner.getContext()).liquidTap) return;
            mPulseX = Math.max(mBounds.left, Math.min(x, mBounds.right));
            mPulseY = Math.max(mBounds.top, Math.min(y, mBounds.bottom));
            mPulseRadius = (float) Math.hypot(
                    Math.max(mPulseX - mBounds.left, mBounds.right - mPulseX),
                    Math.max(mPulseY - mBounds.top, mBounds.bottom - mPulseY));
            mPulseStart = SystemClock.uptimeMillis();
            mOwner.postInvalidateOnAnimation();
        }

        private void draw(Canvas canvas, boolean active, PanelAppearance appearance, boolean full) {
            if (mBounds.isEmpty()) {
                return;
            }
            float t = mPulseStart < 0 ? 1f : (SystemClock.uptimeMillis() - mPulseStart)
                    / (float) PULSE_MS;
            boolean pulsing = t < 1f && appearance.liquidTap && mOwner.isShown();
            int saved = -1;
            if (pulsing) {
                float size = Math.min(mBounds.width(), mBounds.height());
                float fade = (1f - t) * (1f - t);
                float spring = (float) Math.sin(t * 4f * Math.PI) * fade;
                mWave = (0.05f + t * 1.18f) * mPulseRadius;
                mWaveWidth = Math.max(3f, size * 0.22f);
                mWaveSize = Math.min(5f, size * 0.095f) * (1f - t);
                saved = canvas.save();
                canvas.scale(1f + spring * 0.062f, 1f + spring * 0.040f, mPulseX, mPulseY);
                mOwner.postInvalidateOnAnimation();
            } else {
                mPulseStart = -1;
            }
            boolean filled = active && mKind == Kind.BUTTON;
            mBackdropCovered = filled && !pulsing;
            int fillColor = appearance.activeBallColor();
            if (!appearance.glass) {
                mTone.setColor(filled ? fillColor : appearance.controlTint());
                canvas.drawPath(mShape, mTone);
                if (pulsing) canvas.restoreToCount(saved);
                return;
            }
            boolean dark = appearance.theme == PanelAppearance.DARK;
            LightingColorFilter filter = appearance.theme == PanelAppearance.CLEAR ? null
                    : dark ? DARK_BACKDROP : LIGHT_BACKDROP;
            if (!filled || pulsing) {
                if (mFramePixels != null && !USE_GPU) {
                    if (appearance.distortion > 0 || full || pulsing) {
                        boolean fullLens = full || pulsing;
                        if (mLegacyLens == null || mLegacyLens.strength != appearance.distortion
                                || mLegacyLens.flow != appearance.flowGlass
                                || mLegacyLens.full != fullLens) {
                            mLegacyLens = new LegacyLens(this, appearance.distortion, fullLens,
                                    appearance.flowGlass);
                        }
                        mImage.setColorFilter(filter);
                        mLens = mLegacyLens.sample(this);
                        if (pulsing) drawPulsingBitmap(canvas);
                        else canvas.drawBitmap(mLens, null, mBounds, mImage);
                    }
                } else if (mTextureShader != null && canvas.isHardwareAccelerated()) {
                    mImage.setColorFilter(filter);
                    mImage.setShader(mTextureShader);
                    if (appearance.distortion > 0 || pulsing) {
                        boolean fullLens = full || pulsing;
                        if (mMesh == null || mMeshStrength != appearance.distortion
                                || mMeshFull != fullLens) {
                            mMeshStrength = appearance.distortion;
                            mMeshFull = fullLens;
                            mMesh = new Mesh(mBounds, mRadius, mKind, mMeshStrength, fullLens);
                        }
                        mMesh.draw(canvas, mImage, pulsing ? this : null,
                                appearance.flowGlass, appearance.theme);
                    } else if (full) {
                        canvas.drawPath(mShape, mImage);
                    }
                    mImage.setShader(null);
                } else if (mLens != null && (appearance.distortion > 0 || full || pulsing)) {
                    mImage.setColorFilter(filter);
                    if (pulsing) {
                        drawPulsingBitmap(canvas);
                    } else {
                        canvas.drawBitmap(mLens, null, mBounds, mImage);
                    }
                }
            }
            if (filled && pulsing) {
                fillColor = (fillColor & 0x00FFFFFF) | (Math.round(164f + 91f * t) << 24);
            }
            mTone.setColor(filled ? fillColor
                    : appearance.theme == PanelAppearance.CLEAR ? 0 : tint(mKind, dark));
            canvas.drawPath(mShape, mTone);
            mTone.setColor(0xFFFFFFFF);
            // Specular light is independent of the cached refraction and the theme.
            updateRimLighting();
            canvas.drawPath(mShape, mInnerRim);
            canvas.drawPath(mShape, mRim);
            if (pulsing) canvas.restoreToCount(saved);
        }

        private void drawPulsingBitmap(Canvas canvas) {
            if (mBitmapGrid == null) {
                mBitmapGrid = new float[(BITMAP_GRID + 1) * (BITMAP_GRID + 1) * 2];
            }
            int index = 0;
            for (int row = 0; row <= BITMAP_GRID; row++) {
                float y = lerp(mBounds.top, mBounds.bottom, row / (float) BITMAP_GRID);
                for (int col = 0; col <= BITMAP_GRID; col++) {
                    float x = lerp(mBounds.left, mBounds.right, col / (float) BITMAP_GRID);
                    float shift = waveShift(x, y);
                    mBitmapGrid[index++] = x - (x - mPulseX) * shift;
                    mBitmapGrid[index++] = y - (y - mPulseY) * shift;
                }
            }
            int clip = canvas.save();
            canvas.clipPath(mShape);
            canvas.drawBitmapMesh(mLens, BITMAP_GRID, BITMAP_GRID, mBitmapGrid, 0, null, 0, mImage);
            canvas.restoreToCount(clip);
        }

        private float waveShift(float x, float y) {
            float dx = x - mPulseX, dy = y - mPulseY;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            float u = (d - mWave) / mWaveWidth;
            if (Math.abs(u) >= 1f || d < 1f) return 0f;
            float falloff = 1f - Math.abs(u);
            return 4f * u * falloff * falloff * mWaveSize / d;
        }

        private void updateRimLighting() {
            int stepX = mLight == null ? 0 : mLight.mStepX;
            int stepY = mLight == null ? 0 : mLight.mStepY;
            if (mRenderedLightX == stepX && mRenderedLightY == stepY) return;
            mRenderedLightX = stepX;
            mRenderedLightY = stepY;
            if (mRimMatrix == null) mRimMatrix = new Matrix();
            float x = stepX / RimLight.STEPS, y = stepY / RimLight.STEPS;
            mRimMatrix.setRotate(58f * x - 28f * y, mBounds.centerX(), mBounds.centerY());
            mRimMatrix.postTranslate(mBounds.width() * 0.14f * x, mBounds.height() * 0.14f * y);
            mRim.getShader().setLocalMatrix(mRimMatrix);
            mInnerRim.getShader().setLocalMatrix(mRimMatrix);
        }

        void drawPressed(Canvas canvas) {
            mTone.setColor(0x35FFFFFF);
            canvas.drawPath(mShape, mTone);
            mTone.setColor(0xFFFFFFFF);
        }

        private void clear() {
            mPulseStart = -1;
            mLegacyLens = null;
            mFramePixels = null;
            mImage.setShader(null);
            if (mLens != null || mTexture != null) {
                mLens = null;
                mTexture = null;
                mTextureShader = null;
                mOwner.invalidate();
            }
        }

        private void release() {
            clear();
            mMesh = null;
            mTextureMatrix = null;
            mBitmapGrid = null;
        }

        private void setTexture(Bitmap source, float scale, float x, float y) {
            if (!USE_GPU || mFramePixels != null) {
                if (mTexture == source && mTextureScale == scale && mTextureX == x
                        && mTextureY == y && mTextureShader == null) return;
                mTextureShader = null;
                mTexture = source;
                mTextureScale = scale;
                mTextureX = x;
                mTextureY = y;
                if (!mBackdropCovered) mOwner.invalidate();
                return;
            }
            if (mTexture != source || mTextureShader == null) {
                mTexture = source;
                mTextureShader = new BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                if (mTextureMatrix == null) {
                    mTextureMatrix = new Matrix();
                }
            } else if (mTextureScale == scale && mTextureX == x && mTextureY == y) {
                return;
            }
            mTextureScale = scale;
            mTextureX = x;
            mTextureY = y;
            mTextureMatrix.setScale(scale, scale);
            mTextureMatrix.postTranslate(x, y);
            mTextureShader.setLocalMatrix(mTextureMatrix);
            if (!mBackdropCovered) mOwner.invalidate();
        }
    }

    // Interpolate the capture once, so moving a control only translates its lookup table.
    private static final class FramePixels {
        final int width, height;
        final int[] rgb;
        FramePixels(Bitmap capture, float scale) {
            width = Math.max(1, Math.round(scale * capture.getWidth()));
            height = Math.max(1, Math.round(scale * capture.getHeight()));
            Bitmap raster = Bitmap.createScaledBitmap(capture, width, height, true);
            rgb = new int[width * height];
            raster.getPixels(rgb, 0, width, 0, 0, width, height);
            if (raster != capture) raster.recycle();
        }
    }

    private static final class LegacyLens {
        final int strength;
        final boolean full, flow;
        final int w, h;
        final int[] offsets, destinations, output;
        final long[] prismSamples;
        final byte[] alpha;
        int[] fringes = new int[24];
        int fringeSize;
        final Bitmap image;
        final FramePixels frame;
        int count, maxX, maxY, prismMaxX, prismMaxY, lastX = Integer.MIN_VALUE, lastY;

        LegacyLens(Surface s, int distortion, boolean full, boolean flow) {
            strength = distortion;
            this.full = full;
            this.flow = flow;
            frame = s.mFramePixels;
            RectF b = s.mBounds;
            float res = s.mOwner instanceof Preview ? 1f : 0.5f;
            w = Math.max(1, (int) Math.ceil(b.width() * res));
            h = Math.max(1, (int) Math.ceil(b.height() * res));
            image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            offsets = new int[w*h];
            destinations = new int[w*h];
            alpha = new byte[w*h];
            output = new int[w*h];
            prismSamples = flow ? new long[w*h*3] : null;
            float hx = b.width()/2f, hy = b.height()/2f, r = Math.min(s.mRadius, Math.min(hx,hy));
            float band = Math.max(8f, Math.min(Math.min(hx,hy)*0.84f, 42f));
            float amount = distortion/100f;
            float amp = Math.min(Math.min(hx,hy)*0.60f, 42f)*amount;
            PrismDispersion prism = flow ? new PrismDispersion(b.width(), b.height(), amount) : null;
            float sampleWidth = b.width()/w, sampleHeight = b.height()/h;
            for (int j=0; j<h; j++) for (int i=0; i<w; i++) {
                float x=(i+.5f)*sampleWidth, y=(j+.5f)*sampleHeight;
                float qx=Math.abs(x-hx)-hx+r, qy=Math.abs(y-hy)-hy+r;
                float ax=Math.max(0f,qx), ay=Math.max(0f,qy);
                boolean board = s.mKind == Kind.BOARD;
                float d=Math.min(0f,Math.max(qx,qy))-r;
                if (ax>0 || ay>0) d += board
                        ? (float)Math.pow(Math.pow(ax,4.5)+Math.pow(ay,4.5),1/4.5)
                        : (float)Math.sqrt(ax*ax+ay*ay);
                float mask=clamp((1f-d)*.5f);
                float depth=Math.max(0f,-d), f=clamp(1f-depth/band);
                int a=Math.round(255f*mask*(full ? 1f : f*(2f-f)));
                if (a==0) continue;
                float dx=x-hx, dy=y-hy;
                float nx=qx>qy ? 1f : 0f, ny=1f-nx;
                if (ax>0 && ay>0) {
                    float vx=board ? (float)Math.pow(ax/r,3.5) : ax;
                    float vy=board ? (float)Math.pow(ay/r,3.5) : ay;
                    float n=(float)Math.hypot(vx,vy);
                    nx=vx/n; ny=vy/n;
                }
                float bend=amp*exp(-depth*2.35f/band)*(full ? f : 1f);
                float ox=-Math.copySign(nx*bend,dx), oy=-Math.copySign(ny*bend,dy);
                float gx=x+ox, gy=y+oy;
                float dispersion=res<1f ? .045f*exp(-depth/1.5f) : 0f;
                float cx=ox*dispersion, cy=oy*dispersion;
                if (prism != null) {
                    prism.map(dx, dy);
                    cx=prism.x; cy=prism.y;
                }
                offsets[count]=offset(gx,gy,b);
                int red=offset(gx-cx,gy-cy,b), blue=offset(gx+cx,gy+cy,b);
                if (flow) {
                    prismSamples[count * 3] = fixed(gx-cx, gy-cy, b);
                    prismSamples[count * 3 + 1] = fixed(gx, gy, b);
                    prismSamples[count * 3 + 2] = fixed(gx+cx, gy+cy, b);
                } else if (red!=offsets[count] || blue!=offsets[count]) {
                    if (fringeSize+3>fringes.length)
                        fringes=java.util.Arrays.copyOf(fringes,fringes.length*2);
                    fringes[fringeSize++]=j*w+i;
                    fringes[fringeSize++]=red;
                    fringes[fringeSize++]=blue;
                }
                alpha[count]=(byte)a;
                destinations[count++]=j*w+i;
            }
        }

        private int offset(float x,float y,RectF bounds) {
            int sx=Math.max(0,Math.min(Math.min(frame.width-1,(int)bounds.width()-1),Math.round(x-.5f)));
            int sy=Math.max(0,Math.min((int)bounds.height()-1,Math.round(y-.5f)));
            maxX=Math.max(maxX,sx);
            maxY=Math.max(maxY,sy);
            return sy*frame.width+sx;
        }

        private int clamped(int offset,int x,int y) {
            int row=offset/frame.width;
            return frame.rgb[Math.max(0,Math.min(frame.height-1,y+row))*frame.width
                    +Math.max(0,Math.min(frame.width-1,x+offset-row*frame.width))];
        }

        private long fixed(float x, float y, RectF bounds) {
            int sx = Math.round(Math.max(0f, Math.min(Math.min(frame.width - 1,
                    bounds.width() - 1f), x - .5f)) * 256f);
            int sy = Math.round(Math.max(0f, Math.min(bounds.height() - 1f, y - .5f)) * 256f);
            // Include the bilinear neighbour. A whole-lens bounds test replaces
            // twelve coordinate clamps per output pixel during ordinary scroll.
            prismMaxX = Math.max(prismMaxX, (sx >> 8) + 1);
            prismMaxY = Math.max(prismMaxY, (sy >> 8) + 1);
            return ((long)((sy >> 8) * frame.width + (sx >> 8)) << 16)
                    | ((sy & 255) << 8) | (sx & 255);
        }

        private int interpolate(long sample, int x, int y, int shift) {
            int pixel = (int)(sample >>> 16);
            int row = pixel / frame.width, col = pixel - row * frame.width;
            int x0 = Math.max(0, Math.min(frame.width - 1, x + col));
            int y0 = Math.max(0, Math.min(frame.height - 1, y + row));
            int x1 = Math.max(0, Math.min(frame.width - 1, x + col + 1));
            int y1 = Math.max(0, Math.min(frame.height - 1, y + row + 1));
            int fx = (int)sample & 255, fy = (int)(sample >> 8) & 255;
            int a = channel(frame.rgb[y0 * frame.width + x0], shift);
            int b = channel(frame.rgb[y0 * frame.width + x1], shift);
            int c = channel(frame.rgb[y1 * frame.width + x0], shift);
            int d = channel(frame.rgb[y1 * frame.width + x1], shift);
            int top = a * (256 - fx) + b * fx;
            int bottom = c * (256 - fx) + d * fx;
            return (top * (256 - fy) + bottom * fy + 32768) >>> 16;
        }

        private int interpolateInside(long sample, int origin, int shift) {
            int pixel = origin + (int)(sample >>> 16);
            int fx = (int)sample & 255, fy = (int)(sample >> 8) & 255;
            int[] rgb = frame.rgb;
            int top = channel(rgb[pixel], shift) * (256 - fx)
                    + channel(rgb[pixel + 1], shift) * fx;
            int bottom = channel(rgb[pixel + frame.width], shift) * (256 - fx)
                    + channel(rgb[pixel + frame.width + 1], shift) * fx;
            return (top * (256 - fy) + bottom * fy + 32768) >>> 16;
        }

        private int interpolateRgbInside(long sample, int origin) {
            int pixel = origin + (int)(sample >>> 16);
            return interpolateRgb(sample, frame.rgb[pixel], frame.rgb[pixel + 1],
                    frame.rgb[pixel + frame.width], frame.rgb[pixel + frame.width + 1]);
        }

        private int interpolateRgb(long sample, int a, int b, int c, int d) {
            int fx = (int)sample & 255, fy = (int)(sample >> 8) & 255;
            int color = 0;
            for (int shift = 0; shift <= 16; shift += 8) {
                int top = channel(a, shift) * (256 - fx) + channel(b, shift) * fx;
                int bottom = channel(c, shift) * (256 - fx) + channel(d, shift) * fx;
                color |= ((top * (256 - fy) + bottom * fy + 32768) >>> 16) << shift;
            }
            return color;
        }

        Bitmap sample(Surface s) {
            int x=Math.round(s.mBounds.left-s.mTextureX), y=Math.round(s.mBounds.top-s.mTextureY);
            if (x==lastX && y==lastY) return image;
            lastX=x;
            lastY=y;
            int stride=frame.width, origin=y*stride+x;
            int[] rgb=frame.rgb;
            if (flow) {
                boolean inside = x >= 0 && y >= 0 && x + prismMaxX < stride
                        && y + prismMaxY < frame.height;
                for (int i = 0; i < count; i++) {
                    long red = prismSamples[i*3], green = prismSamples[i*3+1];
                    long blue = prismSamples[i*3+2];
                    int color;
                    if (inside) {
                        color = red == green && green == blue
                                ? interpolateRgbInside(green, origin)
                                : (interpolateInside(red, origin, 16) << 16)
                                    | (interpolateInside(green, origin, 8) << 8)
                                    | interpolateInside(blue, origin, 0);
                    } else {
                        color = (interpolate(red, x, y, 16) << 16)
                                | (interpolate(green, x, y, 8) << 8)
                                | interpolate(blue, x, y, 0);
                    }
                    output[destinations[i]] = (alpha[i] << 24) | color;
                }
            } else if (x>=0 && y>=0 && x+maxX<stride && y+maxY<frame.height) {
                for (int i=0;i<count;i++) output[destinations[i]]=(alpha[i]<<24)
                        | (rgb[origin+offsets[i]] & 0xffffff);
                for (int k=0;k<fringeSize;k+=3) {
                    int d=fringes[k];
                    output[d]=(output[d]&0xff00ff00) | (rgb[origin+fringes[k+1]]&0xff0000)
                            | (rgb[origin+fringes[k+2]]&255);
                }
            } else {
                for (int i=0;i<count;i++) {
                    output[destinations[i]]=(alpha[i]<<24) | (clamped(offsets[i],x,y)&0xffffff);
                }
                for (int k=0;k<fringeSize;k+=3) {
                    int d=fringes[k];
                    output[d]=(output[d]&0xff00ff00) | (clamped(fringes[k+1],x,y)&0xff0000)
                            | (clamped(fringes[k+2],x,y)&255);
                }
            }
            image.setPixels(output,0,w,0,0,w,h);
            return image;
        }
    }

    /** GlassMirror.exe's RGB sample separation, applied to the soft glass sample. */
    private static final class PrismDispersion {
        private final float halfX, halfY, maxDistance, strength;
        float x, y;

        PrismDispersion(float width, float height, float amount) {
            halfX = width * .5f;
            halfY = height * .5f;
            maxDistance = (float) Math.hypot(halfX, halfY);
            strength = 1.8f * (width / 360f) * 3f * amount;
        }

        void map(float dx, float dy) {
            float length = (float) Math.hypot(dx, dy);
            if (length < .0001f || strength == 0f) {
                x = y = 0f;
                return;
            }
            float u = Math.abs(dx) / halfX, v = Math.abs(dy) / halfY;
            float distance = (float) Math.pow(Math.pow(u, 8) + Math.pow(v, 8), 1.0 / 8);
            float factor = (float) Math.pow(Math.min(distance, 1f), 16);
            float scaleFactor = 1f - .2f * (1f - Math.min(length / maxDistance, 1f));
            float chromatic = strength * factor * scaleFactor;
            x = -dx / length * chromatic;
            y = -dy / length * chromatic;
        }
    }

    /** Cached geometry and refraction offsets. Motion only translates the bitmap shader. */
    private static final class Mesh {
        private static final int ARC_STEPS = 8;
        private static final int PERIMETER = 4 * (ARC_STEPS + 1);
        private static final int RINGS = 5;
        private static final short[] EDGE_TRIANGLES = triangles(false);
        private static final short[] FULL_TRIANGLES = triangles(true);
        private final float[] mPositions;
        private final float[] mSamples;
        private float[] mRedSamples, mBlueSamples;
        private float[] mPrismWaveSamples;
        private final float mCenterX, mCenterY, mWidth, mHeight;
        private final int mDistortion;
        private final boolean mFull;
        private float[] mWaveSamples;
        private final int[] mColors;
        private final short[] mTriangles;

        Mesh(RectF rect, float radius, Kind kind, int distortion, boolean full) {
            mCenterX = rect.centerX();
            mCenterY = rect.centerY();
            mWidth = rect.width();
            mHeight = rect.height();
            mDistortion = distortion;
            mFull = full;
            int center = PERIMETER * RINGS;
            int vertices = center + (full ? 1 : 0);
            mPositions = new float[vertices * 2];
            mSamples = new float[mPositions.length];
            mColors = new int[vertices];
            mTriangles = full ? FULL_TRIANGLES : EDGE_TRIANGLES;
            if (full) {
                mPositions[center * 2] = mSamples[center * 2] = rect.centerX();
                mPositions[center * 2 + 1] = mSamples[center * 2 + 1] = rect.centerY();
                mColors[center] = 0xFFFFFFFF;
            }
            float size = Math.min(rect.width(), rect.height());
            float band = Math.max(8f, Math.min(size * 0.42f, 42f));
            band = Math.min(band, size * 0.5f);
            float strength = Math.min(size * 0.30f, 42f) * distortion / 100f;
            for (int ring = 0; ring < RINGS; ring++) {
                float depthFraction = (float) ring / (RINGS - 1);
                float depth = depthFraction * band;
                float insetRadius = Math.max(0f, radius - depth);
                float offset = strength * exp(-depthFraction * 2.35f)
                        * (full ? 1f - depthFraction : 1f);
                int color = full ? 0xFFFFFFFF
                        : (Math.round(255f * (1f - depthFraction * depthFraction)) << 24)
                                | 0x00FFFFFF;
                for (int corner = 0; corner < 4; corner++) {
                    float inset = depth + insetRadius;
                    float cx = corner < 2 ? rect.right - inset : rect.left + inset;
                    float cy = corner == 0 || corner == 3 ? rect.top + inset : rect.bottom - inset;
                    for (int i = 0; i <= ARC_STEPS; i++) {
                        double angle = (corner - 1 + (double) i / ARC_STEPS) * Math.PI / 2.0;
                        float nx = (float) Math.cos(angle);
                        float ny = (float) Math.sin(angle);
                        float rx = nx;
                        float ry = ny;
                        if (kind == Kind.BOARD) {
                            rx = Surface.superellipse(nx);
                            ry = Surface.superellipse(ny);
                            nx = (float) Math.copySign(Math.pow(Math.abs(rx), 3.5), rx);
                            ny = (float) Math.copySign(Math.pow(Math.abs(ry), 3.5), ry);
                            float length = (float) Math.hypot(nx, ny);
                            nx /= length;
                            ny /= length;
                        }
                        int vertex = ring * PERIMETER + corner * (ARC_STEPS + 1) + i;
                        int index = vertex * 2;
                        float x = cx + rx * insetRadius;
                        float y = cy + ry * insetRadius;
                        mPositions[index] = x;
                        mPositions[index + 1] = y;
                        mSamples[index] = x - nx * offset;
                        mSamples[index + 1] = y - ny * offset;
                        mColors[vertex] = color;
                    }
                }
            }
        }

        private static short[] triangles(boolean full) {
            short[] indices = new short[((RINGS - 1) * 6 + (full ? 3 : 0)) * PERIMETER];
            int index = 0;
            for (int ring = 0; ring < RINGS - 1; ring++) {
                for (int i = 0; i < PERIMETER; i++) {
                    short a = (short) (ring * PERIMETER + i);
                    short b = (short) (ring * PERIMETER + (i + 1) % PERIMETER);
                    short c = (short) (a + PERIMETER);
                    short d = (short) (b + PERIMETER);
                    indices[index++] = a;
                    indices[index++] = b;
                    indices[index++] = c;
                    indices[index++] = b;
                    indices[index++] = d;
                    indices[index++] = c;
                }
            }
            if (full) {
                int lastRing = (RINGS - 1) * PERIMETER;
                for (int i = 0; i < PERIMETER; i++) {
                    indices[index++] = (short) (lastRing + i);
                    indices[index++] = (short) (lastRing + (i + 1) % PERIMETER);
                    indices[index++] = (short) (lastRing + PERIMETER);
                }
            }
            return indices;
        }

        void draw(Canvas canvas, Paint paint, Surface pulse, boolean prism, int theme) {
            float[] samples = mSamples;
            if (pulse != null) {
                if (mWaveSamples == null) mWaveSamples = new float[mSamples.length];
                for (int i = 0; i < mPositions.length; i += 2) {
                    float x = mPositions[i], y = mPositions[i + 1];
                    float shift = pulse.waveShift(x, y);
                    mWaveSamples[i] = mSamples[i] + (x - pulse.mPulseX) * shift;
                    mWaveSamples[i + 1] = mSamples[i + 1] + (y - pulse.mPulseY) * shift;
                }
                samples = mWaveSamples;
            }
            if (!prism || mDistortion == 0) {
                drawSamples(canvas, paint, samples, mColors);
                return;
            }
            if (mRedSamples == null) {
                mRedSamples = new float[mSamples.length];
                mBlueSamples = new float[mSamples.length];
                PrismDispersion dispersion = new PrismDispersion(mWidth, mHeight,
                        mDistortion / 100f);
                for (int i = 0; i < mPositions.length; i += 2) {
                    dispersion.map(mPositions[i] - mCenterX, mPositions[i + 1] - mCenterY);
                    mRedSamples[i] = mSamples[i] - dispersion.x;
                    mRedSamples[i + 1] = mSamples[i + 1] - dispersion.y;
                    mBlueSamples[i] = mSamples[i] + dispersion.x;
                    mBlueSamples[i + 1] = mSamples[i + 1] + dispersion.y;
                }
            }
            ColorFilter filter = paint.getColorFilter();
            Xfermode mode = paint.getXfermode();
            Shader shader = paint.getShader();
            int color = paint.getColor();
            int saved = canvas.saveLayer(mCenterX - mWidth * .5f, mCenterY - mHeight * .5f,
                    mCenterX + mWidth * .5f, mCenterY + mHeight * .5f, null);
            try {
                for (int channel = 0; channel < 3; channel++) {
                    float[] channelSamples = channel == 0 ? mRedSamples
                            : channel == 1 ? mSamples : mBlueSamples;
                    if (pulse != null) {
                        if (mPrismWaveSamples == null) mPrismWaveSamples = new float[mSamples.length];
                        for (int i = 0; i < channelSamples.length; i++) {
                            mPrismWaveSamples[i] = channelSamples[i] + samples[i] - mSamples[i];
                        }
                        channelSamples = mPrismWaveSamples;
                    }
                    paint.setColorFilter(PRISM_FILTERS[theme][channel]);
                    paint.setXfermode(channel == 0 ? PRISM_SOURCE : PRISM_ADD);
                    drawSamples(canvas, paint, channelSamples, null);
                }
                if (!mFull) {
                    paint.setShader(null);
                    paint.setColorFilter(null);
                    paint.setColor(0xFFFFFFFF);
                    paint.setXfermode(PRISM_MASK);
                    drawSamples(canvas, paint, mSamples, mColors);
                }
            } finally {
                paint.setShader(shader);
                paint.setColorFilter(filter);
                paint.setColor(color);
                paint.setXfermode(mode);
                canvas.restoreToCount(saved);
            }
        }

        private void drawSamples(Canvas canvas, Paint paint, float[] samples, int[] colors) {
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, mPositions.length, mPositions, 0,
                    samples, 0, colors, 0, mTriangles, 0, mTriangles.length, paint);
        }
    }

    private static final class Lens {
        final Kind kind;
        final float x, y, width, height, radius;

        Lens(Surface surface, float x, float y) {
            kind = surface.mKind;
            this.x = x;
            this.y = y;
            width = surface.mBounds.width();
            height = surface.mBounds.height();
            radius = surface.mRadius;
        }
    }

    private static final class Backdrop {
        final int[] pixels;
        final int width, height;
        final float scale, left, top;

        Backdrop(Bitmap image, int panelWidth, int panelHeight) {
            width = image.getWidth();
            height = image.getHeight();
            pixels = new int[width * height];
            image.getPixels(pixels, 0, width, 0, 0, width, height);
            scale = Math.max((float) panelWidth / width, (float) panelHeight / height);
            left = (panelWidth - width * scale) * 0.5f;
            top = (panelHeight - height * scale) * 0.5f;
        }

        float sample(float x, float y, int shift) {
            float u = Math.max(0, Math.min(width - 1, (x - left) / scale - 0.5f));
            float v = Math.max(0, Math.min(height - 1, (y - top) / scale - 0.5f));
            int i = (int) u;
            int j = (int) v;
            int nextX = Math.min(i + 1, width - 1);
            int nextY = Math.min(j + 1, height - 1);
            float a = u - i;
            float row1 = lerp(channel(pixels[j * width + i], shift),
                    channel(pixels[j * width + nextX], shift), a);
            float row2 = lerp(channel(pixels[nextY * width + i], shift),
                    channel(pixels[nextY * width + nextX], shift), a);
            return lerp(row1, row2, v - j);
        }
    }

    private final ViewGroup mPanel;
    private final View mBackdrop;
    private final ScrollGlassSpeed mSpeed = new ScrollGlassSpeed();
    private final int[] mOrigin = new int[2];
    private final int[] mPosition = new int[2];
    private final Rect mVisibleBounds = new Rect();
    private final ArrayList<Surface> mSurfaces = new ArrayList<>();
    private final RimLight mLight;
    private Bitmap mCapture;
    private FramePixels mFramePixels;
    private ScrollView mScroll;
    private ViewTreeObserver mObserver;
    private int mScrollY, mThemeVersion;
    private boolean mShowing, mWindowVisible, mScrolling, mFastScroll, mRimsPending, mRenderPending;

    public LiquidGlass(ViewGroup panel, View backdrop) {
        mPanel = panel;
        mBackdrop = backdrop;
        mLight = new RimLight(panel, this::invalidateRims);
    }

    public void attach() {
        View scroll = mPanel.findViewById(R.id.ocsv_root);
        mScroll = scroll instanceof ScrollView ? (ScrollView) scroll : null;
        mScrollY = mScroll == null ? 0 : mScroll.getScrollY();
    }

    public void detach() {
        setWindowVisible(false);
        setPanelState(false, false);
        mScroll = null;
    }

    public void setWindowVisible(boolean visible) {
        mWindowVisible = visible;
        mLight.setVisible(mShowing && visible);
    }

    private void stopObserving() {
        if (mObserver != null && mObserver.isAlive()) {
            mObserver.removeOnGlobalLayoutListener(this);
            mObserver.removeOnScrollChangedListener(this);
            mObserver.removeOnPreDrawListener(this);
        }
        mObserver = null;
    }

    public void setPanelState(boolean showing, boolean scrolling) {
        scrolling &= showing;
        if (mShowing == showing && mScrolling == scrolling) {
            return;
        }
        mShowing = showing;
        mScrolling = scrolling;
        mLight.setVisible(showing && mWindowVisible);
        if (!showing) {
            stopObserving();
            mCapture = null;
            mFramePixels = null;
            clear(mPanel, true);
            mSurfaces.clear();
            mRimsPending = false;
            mRenderPending = false;
        }
        if (!showing || !scrolling) {
            mSpeed.reset();
            setFastScroll(false);
            mScrollY = mScroll == null ? 0 : mScroll.getScrollY();
        }
        if (showing && mObserver == null) {
            mObserver = mPanel.getViewTreeObserver();
            mObserver.addOnGlobalLayoutListener(this);
            mObserver.addOnScrollChangedListener(this);
            mObserver.addOnPreDrawListener(this);
            onGlobalLayout();
        } else {
            requestRender();
        }
    }

    @Override
    public void onScrollChanged() {
        if (mScroll == null) {
            return;
        }
        int y = mScroll.getScrollY();
        int delta = y - mScrollY;
        mScrollY = y;
        if (mShowing && delta != 0) {
            long now = SystemClock.uptimeMillis();
            boolean fast = mSpeed.update(delta, now, mScroll.getHeight(),
                    PanelAppearance.get(mPanel.getContext()).skipFastGlass);
            setFastScroll(fast);
            requestRender();
        }
    }

    public void setCapture(Bitmap capture) {
        if (mCapture == capture) {
            return;
        }
        mCapture = capture;
        mFramePixels = null;
        clear(mPanel, false);
        onGlobalLayout();
    }

    @Override
    public void onGlobalLayout() {
        if (!mShowing) {
            return;
        }
        int theme = PillBackground.getThemeVersion();
        if (mThemeVersion != theme) {
            mThemeVersion = theme;
            mBackdrop.invalidate();
        }
        mSurfaces.clear();
        collectSurfaces(mPanel);
        requestRender();
    }

    private void setFastScroll(boolean fast) {
        mFastScroll = fast;
        if (!fast && mRimsPending) invalidateRims();
    }

    private void invalidateRims() {
        mRimsPending = mFastScroll;
        if (mRimsPending) return;
        for (int i = 0; i < mSurfaces.size(); i++) {
            View owner = mSurfaces.get(i).mOwner;
            if (owner.isShown() && owner.getGlobalVisibleRect(mVisibleBounds)) {
                owner.postInvalidateOnAnimation();
            }
        }
    }

    private void requestRender() {
        if (!mShowing || !mPanel.isAttachedToWindow() || mRenderPending) return;
        mRenderPending = true;
        mPanel.invalidate();
    }

    @Override
    public boolean onPreDraw() {
        if (mRenderPending) {
            mRenderPending = false;
            syncTextures();
        }
        return true;
    }

    private static void clear(View view, boolean releaseMesh) {
        if (view instanceof Host) {
            Surface surface = ((Host) view).getGlassSurface();
            if (releaseMesh) {
                surface.release();
            } else {
                surface.clear();
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                clear(group.getChildAt(i), releaseMesh);
            }
        }
    }

    private void collectSurfaces(View view) {
        if (view instanceof Host) {
            Surface surface = ((Host) view).getGlassSurface();
            surface.mLight = mLight;
            mSurfaces.add(surface);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectSurfaces(group.getChildAt(i));
            }
        }
    }

    private void syncTextures() {
        Bitmap source = mCapture;
        int width = mBackdrop.getWidth();
        int height = mBackdrop.getHeight();
        if (!mShowing || mFastScroll || source == null
                || width == 0 || height == 0) {
            return;
        }
        float scale = Math.max((float) width / source.getWidth(),
                (float) height / source.getHeight());
        float left = (width - source.getWidth() * scale) * 0.5f;
        float top = (height - source.getHeight() * scale) * 0.5f;
        boolean mapped = !USE_GPU;
        if (mapped && (mFramePixels == null || mFramePixels.width != Math.round(scale * source.getWidth())
                || mFramePixels.height != Math.round(scale * source.getHeight()))) {
            mFramePixels = new FramePixels(source, scale);
        }
        mBackdrop.getLocationInWindow(mOrigin);
        for (int i = 0; i < mSurfaces.size(); i++) {
            Surface surface = mSurfaces.get(i);
            View view = surface.mOwner;
            if (surface.mBounds.isEmpty() || !view.isShown()) {
                continue;
            }
            view.getLocationInWindow(mPosition);
            int y = mPosition[1] - mOrigin[1];
            if (y + surface.mBounds.bottom > -16f && y + surface.mBounds.top < height + 16f) {
                if (surface.mFramePixels != (mapped ? mFramePixels : null)) {
                    surface.mFramePixels = mapped ? mFramePixels : null;
                    surface.mLegacyLens = null;
                }
                surface.setTexture(source, scale, left - (mPosition[0] - mOrigin[0]), top - y);
            } else if (!USE_GPU && y + surface.mBounds.bottom > -height
                    && y + surface.mBounds.top < height * 2f) {
                // Keep one neighbouring viewport warm for reversing a scroll.
                // It is not sampled or redrawn while outside the visible band.
            } else if (surface.mTexture != null) {
                if (USE_GPU) surface.clear();
                else surface.release();
            }
        }
    }

    private static Bitmap refract(Lens lens, Backdrop backdrop, int distortion, boolean full,
            float resolution) {
        int width = Math.max(1, (int) Math.ceil(lens.width * resolution));
        int height = Math.max(1, (int) Math.ceil(lens.height * resolution));
        float dx = lens.width / width;
        float dy = lens.height / height;
        float halfX = lens.width * 0.5f;
        float halfY = lens.height * 0.5f;
        float minSize = Math.min(lens.width, lens.height);
        float band = Math.max(8f, Math.min(minSize * 0.42f, 42f));
        float strength = Math.min(minSize * 0.30f, 42f) * distortion / 100f;
        int[] pixels = new int[width * height];
        for (int j = 0; j < height; j++) {
            float y = (j + 0.5f) * dy;
            float py = y - halfY;
            float qy = Math.abs(py) - halfY + lens.radius;
            for (int i = 0; i < width; i++) {
                float x = (i + 0.5f) * dx;
                float px = x - halfX;
                float qx = Math.abs(px) - halfX + lens.radius;
                float nx, ny, d;
                if (qx > 0 && qy > 0) {
                    if (lens.kind != Kind.BOARD) {
                        float norm = (float) Math.sqrt(qx * qx + qy * qy);
                        d = norm - lens.radius;
                        nx = qx / norm;
                        ny = qy / norm;
                    } else {
                        float ax = qx / lens.radius;
                        float ay = qy / lens.radius;
                        float gx = ax * ax * ax * (float) Math.sqrt(ax);
                        float gy = ay * ay * ay * (float) Math.sqrt(ay);
                        d = lens.radius * ((float) Math.pow(ax * gx + ay * gy, 1.0 / 4.5) - 1f);
                        float norm = (float) Math.sqrt(gx * gx + gy * gy);
                        nx = gx / norm;
                        ny = gy / norm;
                    }
                } else {
                    d = Math.max(qx, qy) - lens.radius;
                    nx = qx > qy ? 1f : 0f;
                    ny = 1f - nx;
                }
                int index = j * width + i;
                float depth = Math.max(-d, 0f);
                if (d > 1f || (!full && depth > band * 1.1f)) {
                    continue;
                }
                nx = Math.copySign(nx, px);
                ny = Math.copySign(ny, py);
                float mask = clamp((1f - d) * 0.5f);
                float falloff = exp(-depth * 2.35f / band);
                // Keep the displaced texture visible through the rim and feather the interior.
                float feather = clamp(1f - depth / band);
                float coverage = full ? mask : mask * feather * (2f - feather);
                int color = Math.round(coverage * 255f) << 24;
                float displacement = full ? strength * falloff * feather : strength * falloff;
                float offX = -nx * displacement;
                float offY = -ny * displacement;
                float dispersion = resolution < 1f ? 0.045f * exp(-depth / 1.5f) : 0f;
                for (int shift = 16; shift >= 0; shift -= 8) {
                    float factor = 1f + dispersion * (1 - shift / 8);
                    float sample = backdrop.sample(lens.x + x + offX * factor,
                            lens.y + y + offY * factor, shift);
                    color |= Math.round(sample) << shift;
                }
                pixels[index] = color;
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    private static int tint(Kind kind, boolean dark) {
        switch (kind) {
            case BOARD: return dark ? 0x6917191B : 0x80F9FBFD;
            case PILL: return dark ? 0x5517191B : 0x72F4F7FA;
            default: return dark ? 0x46141719 : 0x66F4F7FA;
        }
    }

    static int foreground(boolean accented) {
        return accented || PillBackground.isDarkMode() ? 0xFFFFFFFF : 0xFF20252A;
    }

    private static int channel(int color, int shift) {
        return (color >>> shift) & 255;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float exp(float x) {
        return (float) Math.exp(x);
    }

    private static float clamp(float x) {
        return Math.max(0f, Math.min(1f, x));
    }
}
