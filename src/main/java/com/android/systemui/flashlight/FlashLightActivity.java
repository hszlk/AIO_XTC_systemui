package com.android.systemui.flashlight;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.android.systemui.R;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;

/** The vendor legacy flashlight: the display is the light source. */
public class FlashLightActivity extends Activity {
    private static final String TAG = "FlashLightActivity";
    public static final String ACTION_FLASH_LIGHT = "android.settings.FLASH_LIGHT";
    private static final int LIGHTING = 0;
    private static final int BLINKING = 1;
    private static final int PAGE_MARGIN_PX = 25;
    private static final long SETTLE_MS = 2000L;
    private static final long TAP_HINT_MS = 1000L;
    private static final long HINT_FADE_MS = 300L;
    private static final long FIRST_DARKEN_MS = 130L;
    private static final long BLINK_FADE_MS = 100L;
    private static final long BRIGHT_PAUSE_MS = 30L;
    private static final long DARK_PAUSE_MS = 130L;
    private static final int DEFAULT_EXIT_SECONDS = 180;

    private static final PathInterpolator FAST_OUT_LINEAR_IN =
            new PathInterpolator(0.4f, 0f, 1f, 1f);
    private static final PathInterpolator LINEAR_OUT_SLOW_IN =
            new PathInterpolator(0f, 0f, 0.2f, 1f);
    private static WeakReference<FlashLightActivity> sInstance;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mExit = this::finish;
    private final Runnable mHideHints = () -> setHintsVisible(false, true);
    private final Runnable mStartBlink = () -> animateBlink(0f, FIRST_DARKEN_MS, 0L);

    private View mLightingHint;
    private View mBlinkingHint;
    private ImageView mLightingDot;
    private ImageView mBlinkingDot;
    private View mBlinkSurface;
    private ValueAnimator mBrightness;
    private ValueAnimator mBlink;
    private int mPage = LIGHTING;
    private boolean mStopped;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);

        // The replacement dex has no XTC ViewPager dependency. Everything else
        // in the two vendor layouts is inflated from the original resources.
        LayoutInflater inflater = getLayoutInflater().cloneInContext(this);
        inflater.setFactory((name, context, attrs) ->
                "com.android.common.library.widget.viewpager.ViewPager".equals(name)
                        ? new FlashlightPager(context, attrs) : null);
        FrameLayout root = (FrameLayout) inflater.inflate(R.layout.activity_flash_light, null);
        root.setBackgroundColor(Color.BLACK);
        FlashlightPager pager = root.findViewById(R.id.vp_flash_light);
        mLightingDot = root.findViewById(R.id.iv_select_light_mode);
        mBlinkingDot = root.findViewById(R.id.iv_select_flash_mode);
        View lighting = inflatePage(inflater, pager, R.string.string_light_title);
        View blinking = inflatePage(inflater, pager, R.string.string_flash_title);
        mLightingHint = lighting.findViewById(R.id.ll_tip);
        mBlinkingHint = blinking.findViewById(R.id.ll_tip);
        mBlinkSurface = blinking.findViewById(R.id.v_back);
        int width = getResources().getDimensionPixelSize(R.dimen.dp_160);
        int height = getResources().getDimensionPixelSize(R.dimen.dp_180);
        pager.setPages(lighting, blinking, width, height);

        setContentView(root);
        sInstance = new WeakReference<>(this);
        FlashlightStatus.setIlluminated(true);
        showPage(LIGHTING);
        mHandler.postDelayed(mExit, getExitSeconds() * 1000L);
        Log.d(TAG, "legacy screen flashlight on");
    }

    private View inflatePage(LayoutInflater inflater, FlashlightPager pager, int title) {
        View page = inflater.inflate(R.layout.item_flash_light, pager, false);
        page.setBackgroundColor(Color.BLACK);
        ((TextView) page.findViewById(R.id.tv_title)).setText(title);
        return page;
    }

    private int getExitSeconds() {
        Uri uri = Uri.parse("content://com.xtc.moduledata/query");
        try (Cursor cursor = getContentResolver().query(uri, null, "module=2726", null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex("extra");
                if (column >= 0 && !cursor.isNull(column)) {
                    int seconds = new JSONObject(cursor.getString(column))
                            .optInt("exitTime", DEFAULT_EXIT_SECONDS);
                    return seconds > 0 ? seconds : DEFAULT_EXIT_SECONDS;
                }
            }
        } catch (RuntimeException | JSONException e) {
            Log.d(TAG, "Using default flashlight timeout", e);
        }
        return DEFAULT_EXIT_SECONDS;
    }

    private void showPage(int page) {
        mPage = page;
        mLightingDot.setImageResource(page == LIGHTING
                ? R.drawable.ic_point_select : R.drawable.ic_point_unselect);
        mBlinkingDot.setImageResource(page == BLINKING
                ? R.drawable.ic_point_select : R.drawable.ic_point_unselect);
        pauseBlink();
        rampBrightness();
        settle(SETTLE_MS);
        Log.d(TAG, "screen flashlight mode=" + page);
    }

    private void rampBrightness() {
        if (mBrightness != null) {
            mBrightness.cancel();
        }
        mBrightness = ValueAnimator.ofFloat(0f, 1f);
        mBrightness.setDuration(SETTLE_MS);
        mBrightness.addUpdateListener(animation -> {
            WindowManager.LayoutParams params = getWindow().getAttributes();
            params.screenBrightness = (int) (100f + 155f * animation.getAnimatedFraction())
                    / 255f;
            getWindow().setAttributes(params);
        });
        mBrightness.start();
    }

    private void setHintsVisible(boolean show, boolean animate) {
        setHintVisible(mLightingHint, show, animate);
        setHintVisible(mBlinkingHint, show, animate);
        setHintVisible(mLightingDot, show, animate);
        setHintVisible(mBlinkingDot, show, animate);
    }

    private void setHintVisible(View view, boolean show, boolean animate) {
        view.animate().cancel();
        if (show && view.getVisibility() != View.VISIBLE) {
            view.setAlpha(0f);
            view.setVisibility(View.VISIBLE);
        }
        if (!animate) {
            view.setAlpha(show ? 1f : 0f);
            view.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
        } else {
            view.animate().alpha(show ? 1f : 0f).setDuration(HINT_FADE_MS)
                    .setInterpolator(show ? FAST_OUT_LINEAR_IN : LINEAR_OUT_SLOW_IN)
                    .withEndAction(() -> {
                        if (!show) {
                            view.setVisibility(View.INVISIBLE);
                        }
                    }).start();
        }
    }

    private void settle(long hintDelay) {
        mHandler.removeCallbacks(mHideHints);
        mHandler.postDelayed(mHideHints, hintDelay);
        if (mPage == BLINKING) {
            mHandler.postDelayed(mStartBlink, SETTLE_MS);
        }
    }

    private void pauseBlink() {
        mHandler.removeCallbacks(mStartBlink);
        if (mBlink != null) {
            mBlink.removeAllListeners();
            mBlink.cancel();
            mBlink = null;
        }
        mBlinkSurface.setAlpha(1f);
    }

    private void animateBlink(float target, long duration, long delay) {
        if (mStopped || mPage != BLINKING) {
            return;
        }
        ValueAnimator pulse = ValueAnimator.ofFloat(mBlinkSurface.getAlpha(), target);
        pulse.setDuration(duration);
        pulse.setStartDelay(delay);
        pulse.setInterpolator(FAST_OUT_LINEAR_IN);
        pulse.addUpdateListener(animation ->
                mBlinkSurface.setAlpha((Float) animation.getAnimatedValue()));
        pulse.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mBlink != pulse || mStopped) {
                    return;
                }
                animateBlink(1f - target, BLINK_FADE_MS,
                        target == 0f ? DARK_PAUSE_MS : BRIGHT_PAUSE_MS);
            }
        });
        mBlink = pulse;
        pulse.start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        mStopped = true;
        mHandler.removeCallbacksAndMessages(null);
        if (mBrightness != null) {
            mBrightness.cancel();
        }
        pauseBlink();
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (sInstance != null && sInstance.get() == this) {
            sInstance = null;
            FlashlightStatus.setIlluminated(false);
        }
        Log.d(TAG, "legacy screen flashlight off");
    }

    public static boolean isOn() {
        return FlashlightStatus.isOn();
    }

    public static void requestOn(Context context) {
        if (context == null || isOn()) {
            return;
        }
        if (FlashlightTorchController.shouldUseTorch(context)) {
            if (FlashlightTorchController.getInstance(context).setTorchEnabled(true)) {
                FlashlightStatus.setTorch(true);
            } else {
                Toast.makeText(context, R.string.no_flashlight_when_use_camera,
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }
        try {
            Intent intent = new Intent(context, FlashLightActivity.class);
            intent.setAction(ACTION_FLASH_LIGHT);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (RuntimeException e) {
            Log.e(TAG, "Unable to open screen flashlight", e);
        }
    }

    public static void requestOff() {
        FlashLightActivity current = sInstance == null ? null : sInstance.get();
        if (current != null) {
            current.finish();
        }
        if (FlashLightSOSDialog.isShowing()) {
            FlashLightSOSDialog.requestClose();
        }
        FlashlightTorchController.turnOffIfOn();
        FlashlightStatus.setTorch(false);
    }

    public static void toggle(Context context) {
        if (isOn()) {
            requestOff();
        } else {
            requestOn(context);
        }
    }

    private final class FlashlightPager extends HorizontalScrollView {
        private final int mTouchSlop;
        private int mPageStride;
        private float mDownX;
        private float mDownY;

        FlashlightPager(Context context, AttributeSet attrs) {
            super(context, attrs);
            mTouchSlop = ViewConfiguration.get(context).getScaledPagingTouchSlop();
            setHorizontalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        void setPages(View lighting, View blinking, int width, int height) {
            mPageStride = width + PAGE_MARGIN_PX;
            LinearLayout pages = new LinearLayout(getContext());
            pages.setOrientation(LinearLayout.HORIZONTAL);
            pages.setBackgroundColor(Color.BLACK);
            LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(width, height);
            first.rightMargin = PAGE_MARGIN_PX;
            pages.addView(lighting, first);
            pages.addView(blinking, new LinearLayout.LayoutParams(width, height));
            addView(pages, new FrameLayout.LayoutParams(mPageStride + width, height));
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownX = event.getX();
                    mDownY = event.getY();
                    mHandler.removeCallbacks(mHideHints);
                    pauseBlink();
                    setHintsVisible(true, true);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.onTouchEvent(cancel);
                    cancel.recycle();
                    float dx = event.getX() - mDownX;
                    float dy = event.getY() - mDownY;
                    boolean swipe = event.getActionMasked() == MotionEvent.ACTION_UP
                            && Math.abs(dx) > mTouchSlop && Math.abs(dx) > Math.abs(dy);
                    int page = swipe ? (dx < 0 ? BLINKING : LIGHTING) : mPage;
                    smoothScrollTo(page * mPageStride, 0);
                    if (page != mPage) {
                        showPage(page);
                    } else {
                        settle(swipe ? SETTLE_MS : TAP_HINT_MS);
                    }
                    return true;
                default:
                    break;
            }
            return super.onTouchEvent(event);
        }
    }
}
