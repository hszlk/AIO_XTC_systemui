package com.android.systemui.flashlight;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;

import com.android.systemui.R;

/**
 * Canvas light-beam animation - the "light cone / spreading rays" required for
 * the rebuilt flashlight (no new resource files: everything is drawn with
 * Canvas/Paint, per the Mode A constraint).
 *
 * Two visual styles:
 *  - {@link #STYLE_SCREEN} for W4: the window itself is the light source, so the
 *    view only adds a warm ray sweep + faint halo on top of the white window and
 *    never darkens the background;
 *  - {@link #STYLE_TORCH} for W5: the hardware torch is the light source, so the
 *    view draws a strong white halo plus rotating rays and expanding rings on
 *    the dark window backdrop.
 *
 * The view is driven by two ValueAnimators: a one-shot open/close fade
 * ({@link #open()} / {@link #close()}) and a continuous sweep used while the
 * light is on. Both are cancelled when the Activity stops.
 *
 * All dimensions are converted from dp with {@link #dp(float)}; the panel size
 * comes from the vendor dimens ({@code dp_160 x dp_180}) supplied by the
 * activity.
 */
public class FlashLightBeamView extends View {

    public static final int STYLE_SCREEN = 0;
    public static final int STYLE_TORCH = 1;

    private static final long OPEN_DURATION_MS = 420L;
    private static final long CLOSE_DURATION_MS = 260L;
    private static final long SWEEP_DURATION_MS = 3600L;
    private static final int RAY_COUNT = 16;
    private static final int RING_COUNT = 3;

    private final Paint mGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mOutlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mRayPath = new Path();
    private final RectF mPanelRect = new RectF();

    private ValueAnimator mOpenAnimator;
    private ValueAnimator mSweepAnimator;

    private float mOpenFraction;
    private float mPhase;
    private float mBlinkAlpha = 1f;
    private float mPanelWidth;
    private float mPanelHeight;
    private int mStyle = STYLE_SCREEN;

    public FlashLightBeamView(Context context) {
        this(context, null);
    }

    public FlashLightBeamView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FlashLightBeamView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mGlowPaint.setStyle(Paint.Style.FILL);
        mRayPaint.setStyle(Paint.Style.FILL);
        mRingPaint.setStyle(Paint.Style.STROKE);
        mRingPaint.setStrokeWidth(dp(1.2f));
        mOutlinePaint.setStyle(Paint.Style.STROKE);
        mOutlinePaint.setStrokeWidth(dp(1.4f));
    }

    /** Visual style: W4 screen flashlight vs W5 hardware torch. */
    public void setStyle(int style) {
        mStyle = style;
        invalidate();
    }

    /** Panel footprint from the vendor dimens (dp_160 x dp_180 converted to px). */
    public void setPanelSize(float widthPx, float heightPx) {
        mPanelWidth = widthPx;
        mPanelHeight = heightPx;
        invalidate();
    }

    /** Fade the light in and start the continuous sweep. */
    public void open() {
        cancelOpenAnimator();
        mOpenAnimator = ValueAnimator.ofFloat(mOpenFraction, 1f);
        mOpenAnimator.setDuration(OPEN_DURATION_MS);
        mOpenAnimator.setInterpolator(new DecelerateInterpolator(1.6f));
        mOpenAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                Object value = animation.getAnimatedValue();
                if (value instanceof Float) {
                    mOpenFraction = (Float) value;
                    invalidate();
                }
            }
        });
        mOpenAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mOpenFraction >= 0.999f) {
                    startSweep();
                }
            }
        });
        mOpenAnimator.start();
    }

    /** Fade the light out (no-op sweep) - used on exit. */
    public void close() {
        cancelOpenAnimator();
        stopSweep();
        mOpenAnimator = ValueAnimator.ofFloat(mOpenFraction, 0f);
        mOpenAnimator.setDuration(CLOSE_DURATION_MS);
        mOpenAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        mOpenAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                Object value = animation.getAnimatedValue();
                if (value instanceof Float) {
                    mOpenFraction = (Float) value;
                    invalidate();
                }
            }
        });
        mOpenAnimator.start();
    }

    /** Cancels every animation and clears the beam. */
    public void stop() {
        cancelOpenAnimator();
        stopSweep();
        mOpenFraction = 0f;
        invalidate();
    }

    /** Scales the whole beam (used to sync the page-2 flashing with the light). */
    public void setBlinkAlpha(float alpha) {
        float clamped = alpha < 0f ? 0f : (alpha > 1f ? 1f : alpha);
        if (mBlinkAlpha == clamped) {
            return;
        }
        mBlinkAlpha = clamped;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float openFraction = mOpenFraction;
        if (openFraction <= 0.001f) {
            return;
        }
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        float cx = width / 2f;
        float cy = height / 2f;
        float baseAlpha = openFraction * mBlinkAlpha;
        boolean screenStyle = mStyle == STYLE_SCREEN;
        float diagonal = (float) Math.hypot(width / 2f, height / 2f);
        float panelRadius = Math.max(mPanelWidth, mPanelHeight) * 0.34f;

        // 1) halo
        float glowRadius = diagonal * (screenStyle ? 0.92f : 0.80f)
                * (0.55f + 0.45f * openFraction);
        int coreColor = argb((screenStyle ? 0.05f : 0.55f) * baseAlpha, 0xFFFFFFFF);
        int midColor = argb((screenStyle ? 0.03f : 0.22f) * baseAlpha, 0xFFFDF3DA);
        mGlowPaint.setShader(new RadialGradient(cx, cy, Math.max(1f, glowRadius),
                new int[]{coreColor, midColor, 0x00000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, glowRadius, mGlowPaint);

        // W4: a white panel on a white window would be invisible - draw a soft
        // warm rim so the vendor dp_160 x dp_180 light panel stays visible.
        if (screenStyle && mPanelWidth > 0f && mPanelHeight > 0f) {
            float halfWidth = mPanelWidth / 2f;
            float halfHeight = mPanelHeight / 2f;
            mPanelRect.set(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight);
            mOutlinePaint.setColor(argb(0.22f * baseAlpha, 0xFFFFC94D));
            float cornerRadius = getResources().getDimension(R.dimen.dp_18);
            canvas.drawRoundRect(mPanelRect, cornerRadius, cornerRadius, mOutlinePaint);
        }

        // 2) rotating light rays (the "light cone")
        canvas.save();
        canvas.rotate(mPhase * 360f, cx, cy);
        for (int i = 0; i < RAY_COUNT; i++) {
            double angle = Math.toRadians(i * 360.0 / RAY_COUNT);
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            float shimmer = 0.55f + 0.45f * (float) Math.sin(
                    mPhase * Math.PI * 2f + i * 1.7f);
            float length = (diagonal - panelRadius) * (0.45f + 0.55f * shimmer)
                    * openFraction;
            float outer = panelRadius + Math.max(0f, length);
            float baseHalf = dp(5.5f);
            float tipHalf = dp(1.2f);
            mRayPath.reset();
            mRayPath.moveTo(cx + cos * panelRadius - sin * baseHalf,
                    cy + sin * panelRadius + cos * baseHalf);
            mRayPath.lineTo(cx + cos * panelRadius + sin * baseHalf,
                    cy + sin * panelRadius - cos * baseHalf);
            mRayPath.lineTo(cx + cos * outer + sin * tipHalf,
                    cy + sin * outer - cos * tipHalf);
            mRayPath.lineTo(cx + cos * outer - sin * tipHalf,
                    cy + sin * outer + cos * tipHalf);
            mRayPath.close();
            float rayAlpha = (screenStyle ? 0.30f : 0.55f) * baseAlpha
                    * (0.30f + 0.70f * shimmer);
            mRayPaint.setColor(argb(rayAlpha, screenStyle ? 0xFFFFE28A : 0xFFFFF1CE));
            canvas.drawPath(mRayPath, mRayPaint);
        }
        canvas.restore();

        // 3) expanding rings (light diffusion)
        for (int i = 0; i < RING_COUNT; i++) {
            float t = (mPhase + i / (float) RING_COUNT) % 1f;
            float radius = panelRadius + (diagonal - panelRadius) * t;
            float ringAlpha = (1f - t) * (screenStyle ? 0.10f : 0.26f) * baseAlpha;
            mRingPaint.setColor(argb(ringAlpha, screenStyle ? 0xFFFFD970 : 0xFFFFFFFF));
            canvas.drawCircle(cx, cy, radius, mRingPaint);
        }
    }

    private void startSweep() {
        if (mSweepAnimator != null) {
            return;
        }
        mSweepAnimator = ValueAnimator.ofFloat(0f, 1f);
        mSweepAnimator.setDuration(SWEEP_DURATION_MS);
        mSweepAnimator.setRepeatMode(ValueAnimator.RESTART);
        mSweepAnimator.setRepeatCount(ValueAnimator.INFINITE);
        mSweepAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                Object value = animation.getAnimatedValue();
                if (value instanceof Float) {
                    mPhase = (Float) value;
                    invalidate();
                }
            }
        });
        mSweepAnimator.start();
    }

    private void stopSweep() {
        if (mSweepAnimator != null) {
            mSweepAnimator.cancel();
            mSweepAnimator = null;
        }
    }

    private void cancelOpenAnimator() {
        if (mOpenAnimator != null) {
            mOpenAnimator.cancel();
            mOpenAnimator = null;
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static int argb(float alphaFraction, int rgb) {
        float clamped = alphaFraction < 0f ? 0f : (alphaFraction > 1f ? 1f : alphaFraction);
        int alpha = (int) (255f * clamped);
        return (alpha << 24) | (rgb & 0x00FFFFFF);
    }
}
