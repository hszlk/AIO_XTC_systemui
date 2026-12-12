package com.android.systemui.statusbar.phone;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Build;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import com.android.systemui.R;

/**
 * Gesture path ported from DC_SYSUI PanelView: expanded height is state, while
 * OutCanScrollView controls when the parent may intercept an upward drag.
 */
public abstract class PanelView extends FrameLayout {
    private final int mTouchSlop;
    private final PanelGesturePolicy mGesturePolicy;
    private float mExpandedHeight;
    private float mInitialHeight;
    private float mInitialX;
    private float mInitialY;
    private int mPointerId = -1;
    private boolean mTracking;
    private boolean mTouchSlopExceeded;
    private boolean mStartedClosed;
    private boolean mAnimatingOnDown;
    private boolean mGestureActive;
    private boolean mClosing;
    private VelocityTracker mVelocityTracker;
    private ValueAnimator mHeightAnimator;
    private final PanelPerformance mPerformance = new PanelPerformance();

    public PanelView(Context context, AttributeSet attrs) {
        this(context, attrs, Build.VERSION.SDK_INT);
    }

    protected PanelView(Context context, AttributeSet attrs, int sdk) {
        super(context, attrs);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mGesturePolicy = PanelGesturePolicy.forSdk(sdk);
    }

    protected abstract int getMaxPanelHeight();

    protected abstract void onHeightUpdated(float height);

    protected abstract void onExpansionStarted();

    protected abstract void onExpansionFinished();

    protected boolean isTouchDisabled() {
        return false;
    }

    protected float getMinimumFlingVelocity() {
        return mGesturePolicy.minimumFlingVelocity(
                getResources().getDisplayMetrics().density);
    }

    public final float getExpandedHeight() {
        return mExpandedHeight;
    }

    public final float getExpandedFraction() {
        return Math.min(1f, mExpandedHeight / Math.max(1, getMaxPanelHeight()));
    }

    public final void setExpandedHeightInternal(float height) {
        mExpandedHeight = Math.max(0f, Math.min(getMaxPanelHeight(), height));
        onHeightUpdated(mExpandedHeight);
    }

    private void startExpansion() {
        onExpansionStarted();
    }

    private void resetOrigin(float x, float y) {
        mInitialX = x;
        mInitialY = y;
        mInitialHeight = mExpandedHeight;
    }

    private int pointerIndex(MotionEvent event) {
        int index = event.findPointerIndex(mPointerId);
        if (index < 0) {
            index = 0;
            mPointerId = event.getPointerId(index);
        }
        return index;
    }

    private void initDown(MotionEvent event) {
        mPointerId = event.getPointerId(0);
        resetOrigin(event.getX(), event.getY());
        mStartedClosed = mExpandedHeight <= 0f;
        mTouchSlopExceeded = false;
        mTracking = false;
        mGestureActive = true;
        mAnimatingOnDown = mHeightAnimator != null;
        recycleVelocityTracker();
        mVelocityTracker = VelocityTracker.obtain();
        trackMovement(event);
    }

    private void trackMovement(MotionEvent event) {
        if (mVelocityTracker == null) {
            return;
        }
        MotionEvent raw = MotionEvent.obtain(event);
        raw.offsetLocation(event.getRawX() - event.getX(),
                event.getRawY() - event.getY());
        mVelocityTracker.addMovement(raw);
        raw.recycle();
    }

    private void switchPointer(MotionEvent event) {
        if (event.getPointerId(event.getActionIndex()) != mPointerId) {
            return;
        }
        int index = event.getActionIndex() == 0 ? 1 : 0;
        mPointerId = event.getPointerId(index);
        resetOrigin(event.getX(index), event.getY(index));
    }

    private void recycleVelocityTracker() {
        if (mVelocityTracker != null) {
            mVelocityTracker.recycle();
            mVelocityTracker = null;
        }
    }

    private void cancelHeightAnimator() {
        ValueAnimator animator = mHeightAnimator;
        mHeightAnimator = null;
        mClosing = false;
        if (animator != null) {
            animator.cancel();
        }
        mPerformance.release();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (isTouchDisabled()) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            boolean closing = mHeightAnimator != null && mClosing;
            initDown(event);
            if (closing) {
                cancelHeightAnimator();
                mTracking = true;
                mTouchSlopExceeded = true;
                startExpansion();
                return true;
            }
            return false;
        }
        if (!mGestureActive) {
            return false;
        }
        int index = pointerIndex(event);
        float x = event.getX(index);
        float y = event.getY(index);
        if (action == MotionEvent.ACTION_MOVE) {
            trackMovement(event);
            float dy = y - mInitialY;
            // Vendor mo516b() is true: no content-hit-test or extra screen zones.
            if (mGesturePolicy.interceptPanel(
                    x - mInitialX, dy, mTouchSlop, mAnimatingOnDown)) {
                cancelHeightAnimator();
                resetOrigin(x, y);
                mTracking = true;
                mTouchSlopExceeded = true;
                startExpansion();
                if (android.util.Log.isLoggable("XtcTouch", android.util.Log.DEBUG)) {
                    android.util.Log.d("XtcTouch", "panel intercept x=" + x + " y=" + y);
                }
                return true;
            }
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            switchPointer(event);
        } else if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            mGestureActive = false;
            mPointerId = -1;
            recycleVelocityTracker();
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (isTouchDisabled()) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            initDown(event);
            if (!mStartedClosed || mAnimatingOnDown) {
                cancelHeightAnimator();
                mTracking = true;
                startExpansion();
            }
            return true;
        }
        if (!mGestureActive) {
            return false;
        }
        int index = pointerIndex(event);
        float x = event.getX(index);
        float y = event.getY(index);
        trackMovement(event);
        if (action == MotionEvent.ACTION_MOVE) {
            float dy = y - mInitialY;
            // A gesture starting closed uses vendor z=true, including diagonals.
            if (mGesturePolicy.startPanel(
                    x - mInitialX, dy, mTouchSlop, mStartedClosed)) {
                mTouchSlopExceeded = true;
                if (!mTracking) {
                    cancelHeightAnimator();
                    mTracking = true;
                    startExpansion();
                }
            }
            if (mTracking) {
                setExpandedHeightInternal(Math.max(0f, mInitialHeight + dy));
            }
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            switchPointer(event);
        } else if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            float velocityY = 0f;
            float velocity = 0f;
            if (mVelocityTracker != null) {
                mVelocityTracker.computeCurrentVelocity(1000);
                velocityY = mVelocityTracker.getYVelocity(mPointerId);
                velocity = (float) Math.hypot(
                        mVelocityTracker.getXVelocity(mPointerId), velocityY);
            }
            boolean moved = (mTracking && mTouchSlopExceeded)
                    || Math.abs(x - mInitialX) > mTouchSlop
                    || Math.abs(y - mInitialY) > mTouchSlop;
            float minimumFlingVelocity = getMinimumFlingVelocity();
            boolean dragged = mTracking && mTouchSlopExceeded;
            boolean open = action == MotionEvent.ACTION_CANCEL
                    || (mGesturePolicy.openOnRelease(mStartedClosed, dragged,
                            getExpandedFraction(), velocity, velocityY, minimumFlingVelocity)
                        && !(velocity < minimumFlingVelocity && dragged
                                && mGesturePolicy.closeOnShortUpwardDrag(mStartedClosed,
                                        y - mInitialY, mTouchSlop, getMaxPanelHeight())));
            mGestureActive = false;
            mTracking = false;
            mPointerId = -1;
            recycleVelocityTracker();
            if (moved || action == MotionEvent.ACTION_CANCEL) {
                android.util.Log.i("XtcGest", "PANEL release height=" + mExpandedHeight
                        + " vy=" + velocityY + " min=" + minimumFlingVelocity
                        + " open=" + open);
                animateTo(open, velocityY);
            } else if (!mStartedClosed) {
                animateTo(false, 0f);
            }
        }
        return true;
    }

    protected final void animateTo(final boolean open, float velocity) {
        cancelHeightAnimator();
        final float target = open ? getMaxPanelHeight() : 0f;
        if (open || mExpandedHeight > 0f) {
            startExpansion();
        }
        if (target == mExpandedHeight) {
            setExpandedHeightInternal(target);
            onExpansionFinished();
            return;
        }
        mClosing = !open;
        final ValueAnimator animator = ValueAnimator.ofFloat(mExpandedHeight, target);
        if (open) {
            new PanelFlingAnimationUtils(getContext()).apply(
                    animator, mExpandedHeight, target, velocity, Math.max(1, getHeight()));
            if (velocity == 0f) {
                animator.setDuration(getResources().getInteger(
                        R.integer.qs_panel_expand_duration_ms));
            }
        } else {
            int duration = getResources().getInteger(R.integer.qs_panel_collapse_duration_ms);
            animator.setDuration((long) (duration * (0.7f
                    + 0.3f * mExpandedHeight / Math.max(1, getHeight()))));
            animator.setInterpolator(new PathInterpolator(0.3f, 0f, 0.5f, 1f));
        }
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                setExpandedHeightInternal((Float) animation.getAnimatedValue());
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
                mPerformance.release();
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (mCancelled || mHeightAnimator != animation) {
                    return;
                }
                mHeightAnimator = null;
                mClosing = false;
                mPerformance.release();
                setExpandedHeightInternal(target);
                onExpansionFinished();
            }
        });
        mHeightAnimator = animator;
        mPerformance.acquire(getContext().getPackageName());
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelHeightAnimator();
        recycleVelocityTracker();
        mGestureActive = false;
        mTracking = false;
        mPointerId = -1;
        super.onDetachedFromWindow();
    }
}
