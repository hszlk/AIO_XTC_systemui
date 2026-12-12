package com.android.systemui.screenrecord;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.Chronometer;
import android.widget.LinearLayout;

/**
 * Floating recording indicator content, built entirely in code.
 *
 * <p>Vendor reference ({@code RecordingFloatView}): a white pill inflated from
 * {@code layout_recording_float_view} containing a red dot
 * ({@code iv_tips_icon}) and a {@link Chronometer} ({@code tv_tips}), with a
 * breathing (alpha) animation on the dot and a text swap when the state changes
 * from "recording" to "saving"/"saved". This rebuild draws the same visuals
 * without adding (or depending on) layout/drawable resources:</p>
 * <ul>
 *   <li>the red dot is a Canvas-drawn circle ({@link DotView});</li>
 *   <li>the pill background is a code-created {@link GradientDrawable};</li>
 *   <li>the timer is a framework {@link Chronometer}, with a square stop icon.</li>
 * </ul>
 *
 * <p>The window itself is owned by {@link RecordingFloatController}, which makes
 * the pill draggable and treats a tap as "stop recording".</p>
 */
public class RecordingFloatView extends LinearLayout {

    private static final long BREATHE_DURATION_MS = 1500L;
    private static final float BREATHE_MIN_ALPHA = 0.35f;

    private static final int COLOR_PILL = 0xF2FFFFFF;
    private static final int COLOR_DOT = 0xFFFF3B30;
    private static final int COLOR_TEXT = 0xFF000000;

    private final DotView mDot;
    private final Chronometer mClock;
    private final View mStopIcon;

    private ValueAnimator mBreathe;

    public RecordingFloatView(Context context) {
        super(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClipToPadding(false);

        int padHorizontal = dp(context, 7f);
        int padVertical = dp(context, 2f);
        setPadding(padHorizontal, padVertical, padHorizontal, padVertical);
        setMinimumHeight(dp(context, 24f));
        setElevation(dp(context, 4f));
        setBackground(createPillBackground(context));

        int dotSize = dp(context, 7f);
        mDot = new DotView(context);
        LayoutParams dotParams = new LayoutParams(dotSize, dotSize);
        addView(mDot, dotParams);

        mClock = new Chronometer(context);
        mClock.setFormat("%s");
        mClock.setTextColor(COLOR_TEXT);
        mClock.setTypeface(Typeface.DEFAULT_BOLD);
        mClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        LayoutParams clockParams = new LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT);
        clockParams.setMarginStart(dp(context, 4f));
        addView(mClock, clockParams);

        mStopIcon = new View(context);
        GradientDrawable stopBackground = new GradientDrawable();
        stopBackground.setColor(COLOR_TEXT);
        stopBackground.setCornerRadius(dp(context, 1.5f));
        mStopIcon.setBackground(stopBackground);
        int stopSize = dp(context, 8f);
        LayoutParams stopParams = new LayoutParams(stopSize, stopSize);
        stopParams.setMarginStart(dp(context, 5f));
        addView(mStopIcon, stopParams);
    }

    private static GradientDrawable createPillBackground(Context context) {
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(context, 22f));
        background.setColor(COLOR_PILL);
        return background;
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    /** Starts the chronometer at the given elapsed-realtime base and breathes. */
    public void startTimer(long baseElapsedRealtime) {
        mClock.setVisibility(View.VISIBLE);
        mClock.setBase(baseElapsedRealtime);
        mClock.start();
        mStopIcon.setVisibility(View.VISIBLE);
        startBreathing();
    }

    /** Stops the chronometer (recording finished). */
    public void stopTimer() {
        mClock.stop();
        startBreathingStop();
    }

    /** Replaces the chronometer with a status message ("saving"/"saved"/error). */
    public void setStatusText(CharSequence text) {
        mClock.stop();
        mClock.setVisibility(View.VISIBLE);
        mClock.setText(text == null ? "" : text);
        mStopIcon.setVisibility(View.GONE);
        startBreathingStop();
    }

    private void startBreathing() {
        stopBreathing();
        mBreathe = ValueAnimator.ofFloat(1f, BREATHE_MIN_ALPHA, 1f);
        mBreathe.setDuration(BREATHE_DURATION_MS);
        mBreathe.setRepeatMode(ValueAnimator.REVERSE);
        mBreathe.setRepeatCount(ValueAnimator.INFINITE);
        mBreathe.setInterpolator(new PathInterpolator(0.42f, 0f, 0.58f, 1f));
        mBreathe.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                Object value = animation.getAnimatedValue();
                if (value instanceof Float) {
                    mDot.setAlpha((Float) value);
                }
            }
        });
        mBreathe.start();
    }

    private void startBreathingStop() {
        stopBreathing();
        mDot.setAlpha(1f);
    }

    private void stopBreathing() {
        if (mBreathe != null) {
            mBreathe.cancel();
            mBreathe = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopBreathing();
        mClock.stop();
        super.onDetachedFromWindow();
    }

    /** Canvas-drawn red recording dot (replaces the drawable resource). */
    private static final class DotView extends View {

        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DotView(Context context) {
            super(context);
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(COLOR_DOT);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float radius = Math.min(getWidth(), getHeight()) / 2f;
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, radius, mPaint);
        }
    }
}
