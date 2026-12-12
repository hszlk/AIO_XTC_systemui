package com.android.systemui.statusbar.phone;

import android.content.Context;
import android.util.AttributeSet;
import android.util.Log;
import android.view.MotionEvent;
import android.widget.FrameLayout;

/** Window host. Expanded touches use normal child/parent dispatch. */
public class StatusBarWindowView extends FrameLayout {
    // Published by QSPanel for diagnostics, not used to partition gestures.
    public static final android.graphics.Rect sBottomRowBounds =
            new android.graphics.Rect();
    public static volatile boolean sGestureSuspended;

    private XTCPanelView mPanel;
    private boolean mForwardToPanel;
    private boolean mTraceTouch;

    public StatusBarWindowView(Context context) {
        this(context, null);
    }

    public StatusBarWindowView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setMotionEventSplittingEnabled(false);
    }

    public void setPanelForTouch(XTCPanelView panel) {
        mPanel = panel;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mTraceTouch = Log.isLoggable("XtcTouch", Log.DEBUG);
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (mTraceTouch && action != MotionEvent.ACTION_MOVE) {
            Log.d("XtcTouch", "window action=" + action + " x=" + event.getRawX()
                    + " y=" + event.getRawY() + " handled=" + handled
                    + " forward=" + mForwardToPanel + " size=" + getWidth() + "x"
                    + getHeight() + " panel=" + (mPanel != null && mPanel.isExpanded()));
        }
        return handled;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (sGestureSuspended || mPanel == null) {
            return super.onTouchEvent(event);
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // PanelBar forwards a closed-bar stream without intercepting the
            // expanded panel's children. Keep ownership until UP/CANCEL.
            mForwardToPanel = !mPanel.isExpanded();
        }
        if (!mForwardToPanel) {
            return super.onTouchEvent(event);
        }
        boolean handled = mPanel.onTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mForwardToPanel = false;
        }
        return handled;
    }
}
