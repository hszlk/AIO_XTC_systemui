package com.android.systemui.statusbar.phone;

import android.animation.Animator;
import android.content.Context;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/** DC_SYSUI statusbar/a.java (FlingAnimationUtils), expansion configuration. */
final class PanelFlingAnimationUtils {
    private final float mMinVelocity;
    private final Interpolator mLinearOutSlowIn = new PathInterpolator(0f, 0f, 0.2f, 1f);
    private final Interpolator mFastOutSlowIn = new PathInterpolator(0.4f, 0f, 0.2f, 1f);

    PanelFlingAnimationUtils(Context context) {
        mMinVelocity = context.getResources().getDisplayMetrics().density * 250f;
    }

    void apply(Animator animator, float start, float end, float velocity, float maxDistance) {
        float distance = Math.abs(end - start);
        final float speed = Math.abs(velocity);
        float duration = 0.6f * (float) Math.sqrt(distance / Math.max(1f, maxDistance));
        float velocityFraction = Math.min(speed / 3000f, 1f);
        float gradient = 0.75f + (1f / 0.548f - 0.75f) * velocityFraction;
        float startControl = 0.6f * (1f - velocityFraction);
        final Interpolator path = new PathInterpolator(
                startControl, startControl * gradient, 0.548f, 1f);
        float velocityDuration = gradient * distance / speed;
        if (velocityDuration <= duration) {
            duration = velocityDuration;
            animator.setInterpolator(path);
        } else if (speed >= mMinVelocity) {
            final float time = duration;
            final float length = distance;
            animator.setInterpolator(new Interpolator() {
                @Override
                public float getInterpolation(float input) {
                    float blend = mLinearOutSlowIn.getInterpolation(input);
                    return (1f - blend) * input * time * speed / length
                            + blend * path.getInterpolation(input);
                }
            });
        } else {
            animator.setInterpolator(mFastOutSlowIn);
        }
        animator.setDuration((long) (duration * 1000f));
    }
}
