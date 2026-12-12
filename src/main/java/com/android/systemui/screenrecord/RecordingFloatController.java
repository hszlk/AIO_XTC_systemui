package com.android.systemui.screenrecord;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import com.android.systemui.R;

/**
 * Owns the floating recording indicator window.
 *
 * Original APK logic (screenrecord.b / RecordingFloatController): a
 * {@code TYPE_PHONE} overlay with wrap_content size, gravity TOP|CENTER,
 * FLAG_KEEP_SCREEN_ON|FLAG_NOT_FOCUSABLE, wrapper padding, alpha/scale entrance
 * animation and a click handler that cancels/stops the recording. The vendor
 * also added a private {@code flagsEx} extension and a second translucent
 * chronometer window; both are dropped here (flagsEx does not exist in the
 * public API, and the second window is only a cosmetic duplicate).
 *
 * This reimplementation uses {@code TYPE_APPLICATION_OVERLAY} (2038, the public
 * API 26+ replacement for the vendor type 2003). During recording, a tap
 * stops the session, a drag moves the pill, and an upward swipe hides it.
 */
public class RecordingFloatController {

    private static final String TAG = "RecordingFloat";

    private static final int WINDOW_TYPE_APPLICATION_OVERLAY = 2038;
    private static final int WINDOW_FLAGS =
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
    private static final int RESTORE_WIDTH_DP = 48;
    private static final int RESTORE_HEIGHT_DP = 14;
    private static final long MESSAGE_HIDE_DELAY_MS = 2600L;
    private static final long ENTER_ANIMATION_MS = 300L;
    private static final long CLICK_MAX_DURATION_MS = 500L;

    /** Asked to stop the current recording (float view clicked). */
    public interface Callback {
        void onStopRequested();
    }

    private final Context mContext;
    private final Callback mCallback;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final int mTouchSlop;
    private final int mHideDistance;
    private final int mRestoreDistance;

    private WindowManager mWindowManager;
    private FrameLayout mContainer;
    private RecordingFloatView mFloatView;
    private View mRestoreView;
    private WindowManager.LayoutParams mLayoutParams;
    private boolean mAdded;
    private boolean mRecording;
    private long mChronometerBase;
    private int mScreenWidth;
    private int mScreenHeight;

    private final Runnable mHideRunnable = new Runnable() {
        @Override
        public void run() {
            hide();
        }
    };

    public RecordingFloatController(Context context, Callback callback) {
        mContext = context;
        mCallback = callback;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mHideDistance = Math.max(mTouchSlop, dp(10));
        mRestoreDistance = Math.max(mTouchSlop, dp(20));
    }

    /** Shows the indicator and starts the elapsed-time chronometer. Call on the main thread. */
    public void show(long chronometerBase) {
        mHandler.removeCallbacks(mHideRunnable);
        removeRestoreWindow();
        ensureView();
        mRecording = true;
        mChronometerBase = chronometerBase;
        mContainer.setClickable(true);
        mContainer.setContentDescription("\u505c\u6b62\u5f55\u5c4f");
        mFloatView.startTimer(mChronometerBase);
        if (!mAdded) {
            addWindow();
        }
        if (!mAdded) {
            mFloatView.stopTimer();
        }
    }

    /** Keeps the window visible while the recording is being exported. */
    public void showStatus(CharSequence message) {
        mHandler.removeCallbacks(mHideRunnable);
        mRecording = false;
        removeRestoreWindow();
        ensureView();
        mContainer.setClickable(false);
        mContainer.setContentDescription(null);
        mFloatView.setStatusText(message);
        if (!mAdded) {
            addWindow();
        }
    }

    /** Shows a final status message and removes the window afterwards. */
    public void showFinalMessage(CharSequence message) {
        showStatus(message);
        mHandler.removeCallbacks(mHideRunnable);
        mHandler.postDelayed(mHideRunnable, MESSAGE_HIDE_DELAY_MS);
    }

    /** Removes the window immediately. Call on the main thread. */
    public void hide() {
        mHandler.removeCallbacks(mHideRunnable);
        mRecording = false;
        removeRestoreWindow();
        removeIndicatorWindow();
    }

    private void removeIndicatorWindow() {
        if (mFloatView != null) {
            mFloatView.stopTimer();
        }
        if (!mAdded) {
            return;
        }
        mContainer.animate().cancel();
        mAdded = false;
        try {
            mWindowManager.removeView(mContainer);
        } catch (IllegalArgumentException t) {
            Log.w(TAG, "hide: unable to remove overlay", t);
        }
    }

    private void ensureView() {
        if (mContainer != null) {
            return;
        }
        mWindowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        if (mWindowManager != null && mWindowManager.getDefaultDisplay() != null) {
            mWindowManager.getDefaultDisplay().getRealMetrics(metrics);
        }
        mScreenWidth = metrics.widthPixels;
        mScreenHeight = metrics.heightPixels;
        mFloatView = new RecordingFloatView(mContext);
        mContainer = new FrameLayout(mContext);
        int wrapperPadding = dp(2);
        mContainer.setPadding(wrapperPadding, wrapperPadding, wrapperPadding, wrapperPadding);
        mContainer.setClipToPadding(false);
        mContainer.addView(mFloatView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        mContainer.setOnClickListener(view -> {
            if (mRecording && mCallback != null) {
                mCallback.onStopRequested();
            }
        });
        mContainer.setOnTouchListener(new DragTouchListener());
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                mContext.getResources().getDisplayMetrics()));
    }

    private WindowManager.LayoutParams newTopWindow(int width, int height, String title) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                width, height, WINDOW_TYPE_APPLICATION_OVERLAY, WINDOW_FLAGS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        params.setTitle(title);
        return params;
    }

    private void addWindow() {
        if (mWindowManager == null) {
            return;
        }
        WindowManager.LayoutParams params = newTopWindow(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, "RecordingFloatView");
        params.y = dp(12);
        mLayoutParams = params;
        try {
            mWindowManager.addView(mContainer, params);
            mAdded = true;
        } catch (Throwable t) {
            Log.e(TAG, "addWindow: unable to add overlay", t);
            mAdded = false;
            // Continue without the indicator: recording must not depend on it.
            return;
        }
        mContainer.setAlpha(0f);
        mContainer.setScaleX(0.5f);
        mContainer.setScaleY(0.5f);
        mContainer.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(ENTER_ANIMATION_MS)
                .setInterpolator(new PathInterpolator(0.42f, 0f, 0.58f, 1f))
                .start();
    }

    private void hideUntilPulledDown() {
        if (!mRecording || !mAdded || mRestoreView != null) {
            return;
        }
        // The indicator is detached while hidden. Only this small top-center
        // target receives touches, leaving the rest of the edge to SystemUI.
        View target = new View(mContext);
        target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        target.setOnTouchListener(new RestoreTouchListener());
        try {
            mWindowManager.addView(target, newTopWindow(dp(RESTORE_WIDTH_DP),
                    dp(RESTORE_HEIGHT_DP), "RecordingFloatRestore"));
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to add recording restore target", error);
            return;
        }
        mRestoreView = target;
        removeIndicatorWindow();
    }

    private void restoreIndicator() {
        if (!mRecording || mRestoreView == null) {
            return;
        }
        addWindow();
        if (mAdded) {
            removeRestoreWindow();
            mFloatView.startTimer(mChronometerBase);
        }
    }

    private void removeRestoreWindow() {
        if (mRestoreView == null) {
            return;
        }
        View target = mRestoreView;
        mRestoreView = null;
        try {
            mWindowManager.removeView(target);
        } catch (IllegalArgumentException error) {
            Log.w(TAG, "Unable to remove recording restore target", error);
        }
    }

    private final class RestoreTouchListener implements View.OnTouchListener {
        private float mDownX;
        private float mDownY;
        private boolean mTracking;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownX = event.getRawX();
                    mDownY = event.getRawY();
                    mTracking = true;
                    break;
                case MotionEvent.ACTION_UP:
                    float dx = event.getRawX() - mDownX;
                    float dy = event.getRawY() - mDownY;
                    if (mTracking && dy >= mRestoreDistance && dy >= Math.abs(dx)) {
                        restoreIndicator();
                    }
                    mTracking = false;
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:
                    mTracking = false;
                    break;
                default:
                    break;
            }
            return true;
        }
    }

    /**
     * Moves the overlay to the requested offsets, clamped to the visible screen
     * so the pill can never be dragged completely off-screen.
     */
    private void moveWindow(float rawX, float rawY) {
        if (mLayoutParams == null || mWindowManager == null || mContainer == null || !mAdded) {
            return;
        }
        int viewWidth = mContainer.getWidth();
        int viewHeight = mContainer.getHeight();
        int maxX = Math.max(0, (mScreenWidth - viewWidth) / 2);
        int maxY = Math.max(0, mScreenHeight - viewHeight);
        int x = Math.round(rawX);
        int y = Math.round(rawY);
        mLayoutParams.x = Math.max(-maxX, Math.min(maxX, x));
        mLayoutParams.y = Math.max(0, Math.min(maxY, y));
        try {
            mWindowManager.updateViewLayout(mContainer, mLayoutParams);
        } catch (Throwable t) {
            Log.w(TAG, "moveWindow failed", t);
        }
    }

    /** Tap-vs-drag detection, same idea as the vendor ClickHelper used by the original. */
    private final class DragTouchListener implements View.OnTouchListener {

        private float mDownRawX;
        private float mDownRawY;
        private int mStartX;
        private int mStartY;
        private long mDownTime;
        private boolean mDragging;
        private boolean mTracking;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            if (!mRecording) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownRawX = event.getRawX();
                    mDownRawY = event.getRawY();
                    mStartX = mLayoutParams != null ? mLayoutParams.x : 0;
                    mStartY = mLayoutParams != null ? mLayoutParams.y : 0;
                    mDownTime = SystemClock.uptimeMillis();
                    mDragging = false;
                    mTracking = true;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!mTracking) {
                        return true;
                    }
                    float dx = event.getRawX() - mDownRawX;
                    float dy = event.getRawY() - mDownRawY;
                    if (isHideSwipe(dx, dy)) {
                        mDragging = true;
                        hideUntilPulledDown();
                        return true;
                    }
                    if (!mDragging && (Math.abs(dx) > mTouchSlop || Math.abs(dy) > mTouchSlop)) {
                        mDragging = true;
                    }
                    if (mDragging) {
                        moveWindow(mStartX + dx, mStartY + dy);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    float upDx = event.getRawX() - mDownRawX;
                    float upDy = event.getRawY() - mDownRawY;
                    if (mTracking && isHideSwipe(upDx, upDy)) {
                        hideUntilPulledDown();
                    } else if (mTracking && !mDragging
                            && Math.abs(upDx) <= mTouchSlop && Math.abs(upDy) <= mTouchSlop
                            && SystemClock.uptimeMillis() - mDownTime < CLICK_MAX_DURATION_MS) {
                        view.performClick();
                    }
                    mTracking = false;
                    mDragging = false;
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    mTracking = false;
                    mDragging = false;
                    return true;
                default:
                    return false;
            }
        }

        private boolean isHideSwipe(float dx, float dy) {
            return -dy >= mHideDistance && -dy >= Math.abs(dx);
        }
    }
}
