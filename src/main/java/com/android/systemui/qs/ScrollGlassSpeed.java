package com.android.systemui.qs;

/** Classifies content motion for rendering only, in viewport heights per second. */
final class ScrollGlassSpeed {
    private static final float FAST = 2.0f;
    private static final float SLOW = 1.2f;
    private long mLastFrame;
    private float mSpeed;
    private boolean mFast;

    boolean update(int delta, long now, int height, boolean skipFast) {
        if (!skipFast) {
            reset();
            return false;
        }
        if (mLastFrame == 0L) {
            // The first delta can include the distance used to cross touch slop.
            mLastFrame = now;
            return false;
        }
        long elapsed = now - mLastFrame;
        float instant = Math.abs(delta) * 1000f / (Math.max(1, height)
                * Math.max(16L, elapsed));
        mSpeed = 0.6f * instant + 0.4f * mSpeed;
        mLastFrame = now;
        mFast = mSpeed >= (mFast ? SLOW : FAST);
        return mFast;
    }

    void reset() {
        mLastFrame = 0L;
        mSpeed = 0f;
        mFast = false;
    }
}
