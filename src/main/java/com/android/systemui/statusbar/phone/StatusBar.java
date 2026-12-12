package com.android.systemui.statusbar.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.os.Binder;
import android.os.Build;
import android.os.BatteryManager;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.android.systemui.R;
import com.android.systemui.SystemUI;
import com.android.systemui.statusbar.provider.PanelStateHolder;

import java.util.Date;

/**
 * Watch status bar component (configured by @string/config_statusBarComponent).
 *
 * Original APK logic: builds StatusBarWindowView from super_status_bar.xml, gets
 * the window layout from the vendor StatusBarServiceEx (falls back to
 * TYPE_STATUS_BAR + translucent + full-width/bar-height params), registers
 * IStatusBar with the system StatusBarManagerService, then drives phone/panel
 * state (clock, icons, panel expansion) through CommandQueue callbacks.
 *
 * W2 reimplementation (this stage, public API only):
 *   - window  : a STATUS_BAR type overlay sized to the bar height, expanded to
 *               the full screen while the pull-down is open (same geometry the
 *               original StatusBarWindowManager uses);
 *   - content : super_status_bar inflate, status_bar into status_bar_container,
 *               XTCPanelView pull-down host;
 *   - live data: ACTION_TIME_TICK/TIME_CHANGED battery/idle clock + battery,
 *               painted by PhoneStatusBarView and the panel header.
 * The CommandQueue/IStatusBar registration and the tile/notification content are
 * reimplemented in later waves on top of this window.
 */
public class StatusBar extends SystemUI
        implements XTCPanelView.PanelStateListener {

    private static final String TAG = "StatusBar";

    private WindowManager mWindowManager;
    private StatusBarWindowView mRoot;
    private PhoneStatusBarView mBarView;
    private XTCPanelView mPanelView;
    private StatusBarServiceBridge mStatusBarService;
    private WindowManager.LayoutParams mWindowLayoutParams;
    private int mBarHeight;

    private String mTimeText = "";
    private int mBatteryLevel = -1;
    private boolean mCharging;

    private final BroadcastReceiver mStatusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_TIME_TICK.equals(action)
                    || Intent.ACTION_TIME_CHANGED.equals(action)
                    || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
                updateClock();
            } else if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                updateBattery(intent);
            }
        }
    };

    @Override
    protected void start() {
        mWindowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
        mBarHeight = mContext.getResources().getDimensionPixelSize(R.dimen.status_bar_height);
        inflateStatusBarWindow();
        mStatusBarService = new StatusBarServiceBridge(mPanelView);
        mStatusBarService.register();
        addStatusBarWindow();
        registerStatusReceiver();
        updateClock();
        // bind the external keyguard service (com.xtc.i3launcher) lazily, as the
        // original StatusBar did after registering the status bar service
        DndBannerController dndBanners = new DndBannerController(mContext);
        dndBanners.start();
        try {
            KeyguardController keyguard = KeyguardController.get(mContext);
            keyguard.setLauncherConnectedCallback(dndBanners::onLauncherConnected);
            keyguard.ensureConnected();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ window

    private void inflateStatusBarWindow() {
        mRoot = (StatusBarWindowView) View.inflate(mContext, R.layout.super_status_bar, null);
        InfoToast.bind(mRoot);
        ViewGroup container = mRoot.findViewById(R.id.status_bar_container);
        mBarView = (PhoneStatusBarView) View.inflate(mContext, R.layout.status_bar, null);
        container.addView(mBarView,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, mBarHeight));
        mPanelView = mRoot.findViewById(R.id.notification_panel);
        mPanelView.setPanelStateListener(this);
        mPanelView.setupContent();
        mRoot.setPanelForTouch(mPanelView);
        // launcher integration: collapse request from StatusBarProxyProvider
        PanelStateHolder.setCollapseCallback(new Runnable() {
            @Override
            public void run() {
                if (mPanelView != null) {
                    mPanelView.collapse();
                }
            }
        });
    }

    private void addStatusBarWindow() {
        if (Build.VERSION.SDK_INT >= 30) {
            // StatusBarServiceEx.getWindowLayout: policy must know this window
            // for the launcher's showStatusBar() and top-edge gestures to work.
            mWindowLayoutParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, mBarHeight,
                    WindowManager.LayoutParams.TYPE_STATUS_BAR,
                    -2139095032, PixelFormat.TRANSLUCENT);
            mWindowLayoutParams.token = new Binder();
            mWindowLayoutParams.layoutInDisplayCutoutMode = 3;
            try {
                java.lang.reflect.Field field =
                        WindowManager.LayoutParams.class.getField("privateFlags");
                field.setInt(mWindowLayoutParams,
                        field.getInt(mWindowLayoutParams) | 16777216);
                WindowManager.LayoutParams.class.getMethod("setFitInsetsTypes", int.class)
                        .invoke(mWindowLayoutParams, 0);
            } catch (ReflectiveOperationException error) {
                android.util.Log.w(TAG, "ROM status bar layout flags unavailable", error);
            }
        } else {
            // The W4 policy observes top-edge drags without taking the app's DOWN.
            mWindowLayoutParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, mBarHeight,
                    WindowManager.LayoutParams.TYPE_STATUS_BAR,
                    -2138832824, PixelFormat.TRANSLUCENT);
            mWindowLayoutParams.token = new Binder();
            mWindowLayoutParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        }
        mWindowLayoutParams.gravity = Gravity.TOP;
        mWindowLayoutParams.setTitle("StatusBar");
        mWindowLayoutParams.packageName = mContext.getPackageName();
        android.util.Log.i("XtcGest", "STATUSBAR window " + mWindowLayoutParams.width
                + "x" + mWindowLayoutParams.height + " flags=0x"
                + Integer.toHexString(mWindowLayoutParams.flags));
        mWindowManager.addView(mRoot, mWindowLayoutParams);
    }

    /** Resizes the status bar window: bar-height while collapsed, full screen while opened. */
    private void updateWindowHeight(boolean panelExpanded) {
        if (mWindowLayoutParams == null) {
            return;
        }
        int height = panelExpanded ? WindowManager.LayoutParams.MATCH_PARENT : mBarHeight;
        if (mWindowLayoutParams.height == height) {
            return;
        }
        int previous = mWindowLayoutParams.height;
        mWindowLayoutParams.height = height;
        try {
            mWindowManager.updateViewLayout(mRoot, mWindowLayoutParams);
        } catch (RuntimeException error) {
            mWindowLayoutParams.height = previous;
            throw error;
        }
    }

    // ------------------------------------------------------------- panel state

    @Override
    public void onPanelExpandedChanged(boolean expanded) {
        updateWindowHeight(expanded);
        PanelStateHolder.setPanelState(expanded, expanded);
        if (expanded) {
            updateHeaderConnectivity();
        } else if (mStatusBarService != null) {
            mStatusBarService.onPanelCollapsed();
        }
        mRoot.setSystemUiVisibility(expanded
                ? (mRoot.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                : (mRoot.getSystemUiVisibility() & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
    }

    /** Refreshes the Wi-Fi / airplane glyphs of the panel header row. */
    private void updateHeaderConnectivity() {
        if (mPanelView == null) {
            return;
        }
        boolean wifi = false;
        boolean airplane = false;
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    mContext.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            wifi = wm != null && wm.isWifiEnabled();
            airplane = android.provider.Settings.Global.getInt(mContext.getContentResolver(),
                    android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
        } catch (Throwable ignored) {
        }
        mPanelView.updateHeaderConnectivity(wifi && !airplane, airplane);
    }

    public boolean onPullDown() {
        if (mPanelView != null && !mPanelView.isExpanded()) {
            mPanelView.expand();
            return true;
        }
        return false;
    }

    public boolean onPullUp() {
        if (mPanelView != null && mPanelView.isExpanded()) {
            mPanelView.collapse();
            return true;
        }
        return false;
    }

    // -------------------------------------------------------------- live data

    private void registerStatusReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        mContext.registerReceiver(mStatusReceiver, filter);
    }

    private void updateClock() {
        mTimeText = DateFormat.format("HH:mm", new Date()).toString();
        pushStatusToViews();
    }

    private void updateBattery(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level >= 0 && scale > 0) {
            mBatteryLevel = (int) (level * 100f / scale);
        }
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        mCharging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
        pushStatusToViews();
    }

    private void pushStatusToViews() {
        if (mBarView != null) {
            mBarView.updateTime(mTimeText);
            mBarView.updateBattery(mBatteryLevel, mCharging);
        }
        if (mPanelView != null) {
            mPanelView.updateHeaderStatus(mTimeText, mBatteryLevel, mCharging);
        }
    }
}
