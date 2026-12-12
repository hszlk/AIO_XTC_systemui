package com.xtc.statusbar;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.content.Context;
import android.graphics.Color;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.android.systemui.R;

/**
 * Full-row status tip overlay ({@code @+id/stv_tip} in the vendor
 * {@code res/layout-xhdpi/statusbar_bar.xml}).
 *
 * Vendor reference: {@code com.xtc.statusbar.StatusTipView} - a FrameLayout with
 * a centered white {@code sp_10} message that fades in over 1 s, fades out over
 * 1 s and then hides itself, notifying its listener so the status row above it
 * can be hidden while the tip is visible. The vendor class starts with
 * {@code visibility=GONE} and a fully transparent background, so an idle tip
 * never covers the row (the layout's {@code @color/color_black} background is
 * overridden at runtime) - this copy keeps exactly that behaviour.
 *
 * Framework-only reimplementation: no vendor LogUtil, only the vendor resources
 * that already exist in the rebuilt resource table ({@code sp_10},
 * {@code status_bar_red_color}).
 */
public class StatusTipView extends FrameLayout {

    /** Notified with {@link #VISIBLE} / {@link #GONE}. */
    public interface OnVisibilityChangedListener {
        void onVisibilityChanged(int visibility);
    }

    private static final long FADE_MS = 1000L;

    private final TextView mText;
    private OnVisibilityChangedListener mListener;

    public StatusTipView(Context context) {
        this(context, null);
    }

    public StatusTipView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public StatusTipView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        // Vendor behaviour: transparent and gone by default; the black
        // android:background from statusbar_bar.xml must not stay visible.
        setBackgroundColor(Color.TRANSPARENT);
        setVisibility(GONE);
        mText = new TextView(context);
        mText.setBackgroundColor(Color.TRANSPARENT);
        mText.setTextColor(Color.WHITE);
        mText.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                getResources().getDimension(R.dimen.sp_10));
        mText.setGravity(android.view.Gravity.CENTER);
        mText.setAlpha(0f);
        addView(mText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
    }

    public void setVisibilityChangedListener(OnVisibilityChangedListener listener) {
        mListener = listener;
    }

    /** Shows a message; {@code error=true} uses the vendor red tip colour. */
    public void show(String text, boolean error) {
        mText.setText(text == null ? "" : text);
        mText.setTextColor(error
                ? getResources().getColor(R.color.status_bar_red_color)
                : Color.WHITE);
        animateShow();
    }

    private void animateShow() {
        mText.animate().cancel();
        mText.animate()
                .alpha(1f)
                .setDuration(FADE_MS)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        animateHide();
                    }
                })
                .start();
        if (mListener != null) {
            mListener.onVisibilityChanged(VISIBLE);
        }
        setVisibility(VISIBLE);
    }

    private void animateHide() {
        mText.animate().cancel();
        mText.animate()
                .alpha(0f)
                .setDuration(FADE_MS)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        setVisibility(GONE);
                        if (mListener != null) {
                            mListener.onVisibilityChanged(GONE);
                        }
                    }
                })
                .start();
    }
}
