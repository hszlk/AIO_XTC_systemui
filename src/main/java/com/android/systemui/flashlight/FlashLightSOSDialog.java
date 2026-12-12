package com.android.systemui.flashlight;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.android.systemui.R;

import java.lang.ref.WeakReference;

/**
 * SOS flashlight activity - functional replica of the vendor
 * {@code com.android.systemui.flashlight.FlashLightSOSDialog} UI, driven by the
 * exact SOS rhythm of the vendor torch controller
 * ({@code statusbar.policy.q} / {@code flashlight.a}).
 *
 * <p>SOS rhythm (vendor constants, unchanged):</p>
 * <pre>
 *   toggle points inside one 8180 ms cycle:
 *   1000, 1230, 1330, 1560, 1660, 1890,
 *   2390, 3190, 3690,
 *   4490, 4990, 5790,
 *   6290, 6520, 6620, 6850, 6950, 7180
 * </pre>
 * <p>The first toggle is ON, the 18th is OFF, so one cycle is the standard
 * "3 short - 3 long - 3 short" SOS signal; then it repeats.</p>
 *
 * <p><b>W4 (screen flashlight):</b> every ON phase show the white full-screen
 * light overlay and hold the window at maximum brightness; OFF phases fall back
 * to the vendor dark gradient background. The vendor WakeLock
 * ({@code PARTIAL_WAKE_LOCK}, 1805000 ms) and the 30 minute auto-stop
 * (1800000 ms) are kept.</p>
 *
 * <p><b>W5 (hardware torch):</b> every toggle point switches
 * {@code CameraManager.setTorchMode()}; camera occupancy is detected through the
 * independent {@link FlashlightTorchController} callback - a camera conflict
 * turns the SOS off and warns with
 * {@code R.string.interrupt_flashlight_when_use_camera}, a failed start warns
 * with {@code R.string.no_flashlight_when_use_camera}.</p>
 *
 * <p>Vendor UI elements rebuilt in code (Mode A cannot add resources): the full
 * screen {@code ib_sos_switch} state selector, the {@code dp_80 x dp_80} "switch
 * to normal flashlight" hot zone at {@code dp_40} from the top, the
 * {@code sp_10} warning text {@code flash_sos_tip} and the
 * {@code sp_15} button {@code flash_sos_title} with the
 * {@code selector_flash_sos_title_bg} background. The activity keeps the vendor
 * window flags (keep screen on + show when locked) and the
 * {@code XtcStayFront} metadata declared in the manifest.</p>
 */
public class FlashLightSOSDialog extends Activity {

    private static final String TAG = "FlashLightSOS";

    /** Vendor SOS toggle points (relative to the start of one cycle). */
    private static final int[] SOS_PATTERN_MS = new int[]{
            1000, 1230, 1330, 1560, 1660, 1890,
            2390, 3190, 3690,
            4490, 4990, 5790,
            6290, 6520, 6620, 6850, 6950, 7180
    };
    private static final long SOS_CYCLE_MS = 8180L;
    private static final long SOS_MAX_DURATION_MS = 1_800_000L;
    private static final long WAKE_LOCK_TIMEOUT_MS = 1_805_000L;
    private static final String WAKE_LOCK_TAG = "SystemUI:FlashLightSOS";

    private static WeakReference<FlashLightSOSDialog> sInstance;

    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private FrameLayout mRoot;
    private FlashLightBeamView mBeamView;
    private View mLightOverlay;
    private ImageView mSosSwitchView;
    private TextView mTitleButton;

    private boolean mTorchMode;
    private FlashlightTorchController mTorchController;
    private PowerManager.WakeLock mWakeLock;

    private boolean mSosRunning;
    private boolean mLightOn;
    private int mStepIndex;
    private long mCycleStartElapsed;
    private WindowManager.LayoutParams mWindowParams;
    private float mOriginalWindowBrightness = -1f;

    private final Runnable mStepTask = new Runnable() {
        @Override
        public void run() {
            if (!mSosRunning) {
                return;
            }
            setLight(!mLightOn);
            mStepIndex++;
            if (mStepIndex >= SOS_PATTERN_MS.length) {
                mStepIndex = 0;
                mCycleStartElapsed += SOS_CYCLE_MS;
            }
            long nextAt = mCycleStartElapsed + SOS_PATTERN_MS[mStepIndex];
            long delay = Math.max(1L, nextAt - SystemClock.uptimeMillis());
            mHandler.postDelayed(this, delay);
        }
    };

    private final Runnable mAutoStopTask = new Runnable() {
        @Override
        public void run() {
            Log.d(TAG, "SOS auto-stop after " + SOS_MAX_DURATION_MS + " ms");
            stopSos();
            finish();
        }
    };

    private final FlashlightTorchController.Listener mTorchListener =
            new FlashlightTorchController.Listener() {
                @Override
                public void onTorchAvailabilityChanged(boolean available) {
                    if (available || !mSosRunning) {
                        return;
                    }
                    Toast.makeText(FlashLightSOSDialog.this,
                            R.string.interrupt_flashlight_when_use_camera,
                            Toast.LENGTH_SHORT).show();
                    stopSos();
                }

                @Override
                public void onTorchStateChanged(boolean enabled) {
                    // Authoritative torch state from the framework.
                    if (mTorchMode && mSosRunning) {
                        FlashlightStatus.setTorch(enabled);
                        mLightOn = enabled;
                        updateSosUi();
                    }
                }
            };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        try {
            setShowWhenLocked(true);
        } catch (Throwable t) {
            Log.w(TAG, "setShowWhenLocked unavailable", t);
        }
        sInstance = new WeakReference<>(this);
        mTorchMode = FlashlightTorchController.shouldUseTorch(this);
        mWindowParams = window.getAttributes();
        mOriginalWindowBrightness = mWindowParams.screenBrightness;
        buildUi();
        if (mTorchMode) {
            mTorchController = FlashlightTorchController.getInstance(this);
            mTorchController.addListener(mTorchListener);
        }
        startSos();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mHandler.removeCallbacksAndMessages(null);
        stopSos();
        if (mTorchController != null) {
            mTorchController.removeListener(mTorchListener);
            mTorchController = null;
        }
        FlashLightSOSDialog current = sInstance == null ? null : sInstance.get();
        if (current == this) {
            sInstance = null;
        }
    }

    // -------------------------------------------------------------------- UI

    private void buildUi() {
        mRoot = new FrameLayout(this);
        mRoot.setBackgroundResource(R.drawable.shape_rectangle_sos_gradient_bg);

        mBeamView = new FlashLightBeamView(this);
        mBeamView.setStyle(mTorchMode
                ? FlashLightBeamView.STYLE_TORCH : FlashLightBeamView.STYLE_SCREEN);
        mBeamView.setPanelSize(
                getResources().getDimensionPixelSize(R.dimen.dp_160),
                getResources().getDimensionPixelSize(R.dimen.dp_180));
        mRoot.addView(mBeamView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        // Vendor ib_sos_switch: full-screen state selector (on/off artwork).
        mSosSwitchView = new ImageView(this);
        mSosSwitchView.setImageResource(R.drawable.selector_sos_switch);
        mSosSwitchView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mSosSwitchView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                toggleSos();
            }
        });
        mRoot.addView(mSosSwitchView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        // W4 screen flash layer (white); unused in W5 torch mode.
        mLightOverlay = new View(this);
        mLightOverlay.setBackgroundColor(Color.WHITE);
        mLightOverlay.setVisibility(View.INVISIBLE);
        mLightOverlay.setClickable(false);
        mLightOverlay.setFocusable(false);
        mRoot.addView(mLightOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        // Bottom block: warning text (flash_sos_tip) above the SOS button.
        LinearLayout bottomBlock = new LinearLayout(this);
        bottomBlock.setOrientation(LinearLayout.VERTICAL);
        bottomBlock.setGravity(Gravity.CENTER_HORIZONTAL);
        int bottomMargin = getResources().getDimensionPixelSize(R.dimen.dp_14);
        bottomBlock.setPadding(0, 0, 0, bottomMargin);

        TextView warning = new TextView(this);
        warning.setText(R.string.flash_sos_tip);
        warning.setTextColor(getColor(R.color.color_white_percent_70));
        warning.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                getResources().getDimension(R.dimen.sp_10));
        warning.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams warningParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        warningParams.bottomMargin = getResources().getDimensionPixelSize(R.dimen.dp_8);
        bottomBlock.addView(warning, warningParams);

        mTitleButton = new TextView(this);
        mTitleButton.setText(R.string.flash_sos_title);
        mTitleButton.setTextColor(getColor(R.color.white));
        mTitleButton.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                getResources().getDimension(R.dimen.sp_15));
        mTitleButton.setGravity(Gravity.CENTER);
        mTitleButton.setBackgroundResource(R.drawable.selector_flash_sos_title_bg);
        mTitleButton.setClickable(true);
        mTitleButton.setPadding(dp(18), dp(8), dp(18), dp(8));
        mTitleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                toggleSos();
            }
        });
        bottomBlock.addView(mTitleButton);

        FrameLayout.LayoutParams bottomParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        mRoot.addView(bottomBlock, bottomParams);

        // Vendor v_switch_instead: dp_80 x dp_80 hot zone, dp_40 from the top.
        View switchInstead = new View(this);
        switchInstead.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                Log.d(TAG, "switch to normal flashlight");
                stopSos();
                finish();
                FlashLightActivity.requestOn(FlashLightSOSDialog.this);
            }
        });
        FrameLayout.LayoutParams switchParams = new FrameLayout.LayoutParams(
                getResources().getDimensionPixelSize(R.dimen.dp_80),
                getResources().getDimensionPixelSize(R.dimen.dp_80),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        switchParams.topMargin = getResources().getDimensionPixelSize(R.dimen.dp_40);
        mRoot.addView(switchInstead, switchParams);

        setContentView(mRoot);
    }

    // -------------------------------------------------------------- SOS engine

    private void toggleSos() {
        if (mSosRunning) {
            stopSos();
        } else {
            startSos();
        }
    }

    private void startSos() {
        if (mSosRunning) {
            return;
        }
        if (mTorchMode) {
            if (mTorchController == null) {
                mTorchController = FlashlightTorchController.getInstance(this);
                mTorchController.addListener(mTorchListener);
            }
            if (!mTorchController.isAvailable()) {
                // Another client occupies the camera: vendor shows this hint and
                // keeps the SOS off.
                Toast.makeText(this, R.string.no_flashlight_when_use_camera,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            // The torch stays off until the first toggle point (vendor signal).
            mTorchController.setTorchEnabled(false);
        } else {
            // W4: the screen is the light source - keep it at maximum.
            applySosWindowBrightness();
        }
        mSosRunning = true;
        mLightOn = false;
        mStepIndex = 0;
        mCycleStartElapsed = SystemClock.uptimeMillis();
        acquireWakeLock();
        mHandler.removeCallbacks(mStepTask);
        mHandler.postDelayed(mStepTask, SOS_PATTERN_MS[0]);
        mHandler.removeCallbacks(mAutoStopTask);
        mHandler.postDelayed(mAutoStopTask, SOS_MAX_DURATION_MS);
        FlashlightStatus.setSos(true);
        FlashlightStatus.setTorch(false);
        if (mBeamView != null) {
            mBeamView.open();
            mBeamView.setBlinkAlpha(0.25f);
        }
        updateSosUi();
        Log.d(TAG, "SOS started (torchMode=" + mTorchMode + ")");
    }

    private void stopSos() {
        mHandler.removeCallbacks(mStepTask);
        mHandler.removeCallbacks(mAutoStopTask);
        releaseWakeLock();
        mSosRunning = false;
        mLightOn = false;
        if (mTorchMode && mTorchController != null) {
            mTorchController.setTorchEnabled(false);
        }
        if (mLightOverlay != null) {
            mLightOverlay.setVisibility(View.INVISIBLE);
        }
        if (mBeamView != null) {
            mBeamView.close();
            mBeamView.setBlinkAlpha(1f);
        }
        restoreSosWindowBrightness();
        FlashlightStatus.setSos(false);
        FlashlightStatus.setTorch(false);
        updateSosUi();
        Log.d(TAG, "SOS stopped");
    }

    /** Applies one ON/OFF phase of the SOS signal to the active light source. */
    private void setLight(boolean on) {
        mLightOn = on;
        if (mTorchMode) {
            if (mTorchController != null) {
                boolean ok = mTorchController.setTorchEnabled(on);
                if (!ok && on) {
                    // Camera taken away mid-signal: vendor stops the SOS.
                    if (mSosRunning) {
                        Toast.makeText(this, R.string.interrupt_flashlight_when_use_camera,
                                Toast.LENGTH_SHORT).show();
                        mHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                stopSos();
                            }
                        });
                    }
                    return;
                }
            }
            FlashlightStatus.setTorch(on);
        } else if (mLightOverlay != null) {
            mLightOverlay.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }
        if (mBeamView != null) {
            mBeamView.setBlinkAlpha(on ? 1f : 0.18f);
        }
        updateSosUi();
    }

    private void updateSosUi() {
        boolean selected = mSosRunning;
        if (mSosSwitchView != null) {
            mSosSwitchView.setSelected(selected);
        }
        if (mTitleButton != null) {
            mTitleButton.setSelected(selected);
            mTitleButton.setTextColor(getColor(selected
                    ? R.color.color_sos_title_selected : R.color.white));
        }
    }

    // ---------------------------------------------------- W4 screen brightness

    private void applySosWindowBrightness() {
        if (mWindowParams == null) {
            return;
        }
        mWindowParams.screenBrightness = 1f;
        try {
            getWindow().setAttributes(mWindowParams);
        } catch (Throwable t) {
            Log.w(TAG, "unable to set SOS window brightness", t);
        }
    }

    private void restoreSosWindowBrightness() {
        if (mWindowParams == null) {
            return;
        }
        mWindowParams.screenBrightness = mOriginalWindowBrightness;
        try {
            getWindow().setAttributes(mWindowParams);
        } catch (Throwable t) {
            Log.w(TAG, "unable to restore SOS window brightness", t);
        }
    }

    // ---------------------------------------------------------------- wake lock

    private void acquireWakeLock() {
        if (mWakeLock != null && mWakeLock.isHeld()) {
            return;
        }
        try {
            PowerManager powerManager =
                    (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (powerManager == null) {
                return;
            }
            mWakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG);
            mWakeLock.setReferenceCounted(false);
            mWakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
        } catch (Throwable t) {
            Log.w(TAG, "unable to acquire wake lock", t);
            mWakeLock = null;
        }
    }

    private void releaseWakeLock() {
        PowerManager.WakeLock wakeLock = mWakeLock;
        mWakeLock = null;
        if (wakeLock == null) {
            return;
        }
        try {
            if (wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable t) {
            Log.w(TAG, "unable to release wake lock", t);
        }
    }

    // --------------------------------------------------------------- static API

    public static boolean isSosOn() {
        return FlashlightStatus.isSos();
    }

    public static boolean isShowing() {
        return sInstance != null && sInstance.get() != null;
    }

    /** Opens the SOS page (flashlight tile / assistant target). */
    public static void requestShow(Context context) {
        if (context == null || !FlashlightTorchController.shouldUseTorch(context)) {
            return;
        }
        try {
            Intent intent = new Intent(context, FlashLightSOSDialog.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            context.startActivity(intent);
        } catch (Throwable t) {
            Log.e(TAG, "requestShow: unable to start activity", t);
        }
    }

    /** Closes the SOS page and stops the pattern. */
    public static void requestClose() {
        FlashlightStatus.setSos(false);
        FlashLightSOSDialog current = sInstance == null ? null : sInstance.get();
        if (current != null) {
            try {
                current.finish();
            } catch (Throwable t) {
                Log.w(TAG, "requestClose: unable to finish activity", t);
            }
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
