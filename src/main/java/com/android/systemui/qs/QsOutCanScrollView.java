package com.android.systemui.qs;

import android.content.Context;
import android.os.Build;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.ScrollView;

import com.android.systemui.statusbar.phone.PanelGesturePolicy;

/**
 * DC_SYSUI OutCanScrollView with XTCPanelView's setCanSlideRightOut(false).
 * Keep the vendor DOWN lock; device policies own the MOVE hand-off.
 */
public class QsOutCanScrollView extends ScrollView {
    private boolean mScrollEnabled = true;
    private final int mTouchSlop;
    private final PanelGesturePolicy mGesturePolicy;
    private float mDownY;
    private float mInitialScrollY;
    private boolean mStartedWithMoreContent;
    private boolean mKeepShortcutGestureInPage;

    public QsOutCanScrollView(Context context) {
        this(context, null);
    }

    public QsOutCanScrollView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public QsOutCanScrollView(Context context, AttributeSet attrs, int defStyleAttr) {
        this(context, attrs, defStyleAttr, Build.VERSION.SDK_INT);
    }

    protected QsOutCanScrollView(Context context, AttributeSet attrs,
            int defStyleAttr, int sdk) {
        super(context, attrs, defStyleAttr);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mGesturePolicy = PanelGesturePolicy.forSdk(sdk);
    }

    public void setScrollEnabled(boolean enabled) {
        mScrollEnabled = enabled;
    }

    void keepShortcutGestureInPage() {
        mKeepShortcutGestureInPage = true;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mKeepShortcutGestureInPage = false;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (!mScrollEnabled) {
            return false;
        }
        boolean intercepted = super.onInterceptTouchEvent(event);
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            mDownY = event.getY();
            mInitialScrollY = getScrollY();
            mStartedWithMoreContent = canScrollVertically(1);
            if (android.util.Log.isLoggable("XtcTouch", android.util.Log.DEBUG)) {
                android.util.Log.d("XtcTouch", "scroll down y=" + mDownY
                        + " bottom=" + getBottom() + " height=" + getHeight()
                        + " child=" + (getChildCount() == 0 ? 0 : getChildAt(0).getHeight())
                        + " scrollY=" + getScrollY());
            }
            ViewParent parent = getParent();
            if (parent != null) {
                parent.requestDisallowInterceptTouchEvent(true);
            }
        } else if (event.getAction() == MotionEvent.ACTION_MOVE) {
            if (Math.abs(event.getY() - mDownY) < mTouchSlop) {
                return false;
            }
            if (canHandOff() && mGesturePolicy.releaseScrollOnIntercept(
                    event.getY() - mDownY, mTouchSlop, canScrollVertically(1))) {
                ViewParent parent = getParent();
                if (parent != null) {
                    parent.requestDisallowInterceptTouchEvent(false);
                }
            }
        }
        return intercepted;
    }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallow) {
        super.requestDisallowInterceptTouchEvent(disallow);
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(true);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!mScrollEnabled || event == null) {
            return false;
        }
        boolean handled = super.onTouchEvent(event);
        if (event.getAction() == MotionEvent.ACTION_MOVE) {
            ViewParent parent = getParent();
            if (parent != null) {
                boolean release = canHandOff()
                        && mGesturePolicy.releaseScrollOnMove(mDownY, getBottom(),
                        getScrollY() == mInitialScrollY, canScrollVertically(1),
                        event.getY() - mDownY, mTouchSlop);
                parent.requestDisallowInterceptTouchEvent(!release);
            }
        }
        return handled;
    }

    private boolean canHandOff() {
        // A swipe that starts as a page scroll keeps ownership through the bottom edge.
        return !mStartedWithMoreContent && !mKeepShortcutGestureInPage;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (!canScrollVertically(1)
                && event.getAxisValue(MotionEvent.AXIS_VSCROLL) < 0f) {
            return false;
        }
        return super.onGenericMotionEvent(event);
    }
}
