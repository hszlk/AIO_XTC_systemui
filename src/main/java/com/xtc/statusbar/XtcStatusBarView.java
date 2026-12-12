package com.xtc.statusbar;

import android.app.AlarmManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.AttributeSet;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.android.systemui.R;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Calendar;
import java.util.Locale;

/**
 * XTC watch status bar header (top row of the pull-down panel).
 *
 * <p><b>1:1 replica of the vendor view.</b> The vendor implementation
 * ({@code com.xtc.statusbar.XtcStatusBarView}) is a {@link RelativeLayout} whose
 * constructor <em>inflates the vendor layout</em>
 * {@code res/layout-xhdpi/statusbar_bar.xml} and binds the widgets by id. This
 * rebuild does exactly the same: {@link R.layout#statusbar_bar} is part of the
 * byte-identical vendor resource table shipped in the APK (Mode A), so the row
 * is no longer hand-built in code - it is inflated and then driven by the same
 * vendor update logic:</p>
 *
 * <pre>
 *   left  : iv_signal_level, iv_airplane_mode, ll_data_traffic
 *           (iv_data_traffic_network_type + fl_data_up_down
 *            [tv_data_traffic_transmitted, tv_data_traffic_received]
 *            + iv_international_roaming), iv_wifi, iv_hotspot,
 *           iv_im_state, iv_download, iv_hd_voice
 *   centre: tv_telecom_operators  (operator name or HH:mm, mode switch)
 *   right : iv_gps, iv_bluetooth, iv_headset, iv_alarm_clock,
 *           FrameLayout[iv_battery + tv_battery_num]
 *   overlay: stv_tip (com.xtc.statusbar.StatusTipView)
 * </pre>
 *
 * <p>Vendor behaviours carried over method by method (vendor name in brackets):</p>
 * <ul>
 *   <li>signal level -&gt; {@code ic_signal_zero..four}, no SIM -&gt;
 *       {@code ic_status_bar_no_sim_card} ({@code a(int, boolean)});</li>
 *   <li>airplane mode hides the signal and shows the airplane glyph
 *       ({@code d(boolean)});</li>
 *   <li>mobile data block: network type glyph ({@code k.b(int)} -&gt;
 *       {@code ic_data_traffic_network_*}, {@code m1749a(int)}), up/down arrow
 *       blink from {@code TrafficStats} deltas every second
 *       ({@code startTrafficUpdate/stopTrafficUpdate}), roaming replaces the
 *       arrow group ({@code c(boolean)}), visibility follows mobile
 *       connectivity ({@code a(boolean, boolean)} -&gt; {@code f(boolean)});</li>
 *   <li>Wi-Fi: hidden when off, {@code ic_wifi_network_unavalible} when not
 *       connected, otherwise {@code ic_wifi_zero..four} by RSSI level
 *       ({@code e(boolean)} + the vendor WifiHelper level mapping);</li>
 *   <li>operator / time shared in {@code tv_telecom_operators}
 *       ({@code c(String)}, {@code setShowContext(int)}); SIM states 2 = "protect",
 *       3/7 = "locking", absent = "no SIM card", airplane = "airplane mode";</li>
 *   <li>battery icon {@code ic_battery_1..11} / {@code ic_battery_charging_1..11}
 *       by 10 % steps + percentage text (vendor BatteryHelper mapping,
 *       {@code a(int, boolean, boolean)});</li>
 *   <li>HD voice, download, headset, alarm clock, GPS, IM state, hotspot, status
 *       tip ({@code @+id/stv_tip}) each with their own update method;</li>
 *   <li>{@code setShow(show, context, lowPower)} / {@code setShowContext(int)}
 *       update entry points and {@code a(String)}/{@code b(String)} from the
 *       vendor tip interface {@code n}.</li>
 * </ul>
 *
 * <p><b>First-party enhancements kept on purpose</b> (they are not in the vendor
 * view and must not be lost):</p>
 * <ol>
 *   <li>long-press on the battery opens the enlarged card with level, charging
 *       state and live charging current in mA (1 s refresh,
 *       {@code showBatteryPopup/dismissBatteryPopup/updateBatteryPopup/
 *       startPopupTicker}, sysfs {@code current_now/current_avg} +
 *       {@code BatteryManager} fallback);</li>
 *   <li>{@code updateHotspot()} via
 *       {@code WifiManager.isWifiApEnabled()} reflection +
 *       {@code WIFI_AP_STATE_CHANGED};</li>
 *   <li>data-traffic port: {@code dataNetworkIcon(int)} mapping,
 *       {@code updateDataTraffic()}, {@code startTrafficUpdate/stopTrafficUpdate}
 *       (TrafficStats 1 s sampling, {@code _changed/_normal} arrows), roaming
 *       arrow swap and airplane-mode coupling - merged into the vendor-equivalent
 *       methods above;</li>
 *   <li>the battery FrameLayout keeps the vendor XML margins
 *       {@code dp_1_point_5} top / {@code dp_0_point_5} end automatically now
 *       that the layout is inflated;</li>
 *   <li>every glyph keeps its natural {@code wrap_content} size from the vendor
 *       XML.</li>
 * </ol>
 *
 * <p>Framework-only notes: the vendor controllers ({@code baseservice.k},
 * {@code baseservice.p}, {@code baseservice.a}, headset manager, downloads,
 * RX telemetry) are not part of this APK, so their public-API equivalents are
 * used: {@link TelephonyManager}/{@link PhoneStateListener},
 * {@link WifiManager}, {@link ConnectivityManager}, {@link AlarmManager},
 * {@link LocationManager}, {@link BluetoothAdapter}, {@link BatteryManager}.
 * See the methods' comments for the vendor mapping of each one.</p>
 */
public class XtcStatusBarView extends RelativeLayout implements n {

    private static final String TAG = "XtcStatusBarView";

    /** {@code tv_telecom_operators} mode: show operator / SIM state. */
    public static final int CONTEXT_OPERATOR = 0;
    /** {@code tv_telecom_operators} mode: show the clock. */
    public static final int CONTEXT_TIME = 1;

    private static final long TRAFFIC_SAMPLE_MS = 1000L;
    private static final long PERIODIC_REFRESH_MS = 30_000L;
    private static final long CURRENT_POLL_MS = 1000L;
    /** Hidden vendor broadcast fired when the SoftAP state changes. */
    private static final String ACTION_WIFI_AP_STATE_CHANGED =
            "android.net.wifi.WIFI_AP_STATE_CHANGED";
    private static final String ACTION_SIM_STATE_CHANGED =
            "android.intent.action.SIM_STATE_CHANGED";
    private static final String BATTERY_CURRENT_NOW =
            "/sys/class/power_supply/battery/current_now";
    private static final String BATTERY_CURRENT_AVG =
            "/sys/class/power_supply/battery/current_avg";

    // ---------------------------------------------------------------- views

    private LinearLayout mLeftGroup;
    private ImageView mSignal;
    private ImageView mAirplaneIcon;
    private LinearLayout mDataTraffic;
    private ImageView mDataNetworkType;
    private FrameLayout mUpDownGroup;
    private ImageView mDataReceived;
    private ImageView mDataTransmitting;
    private ImageView mRoamingIcon;
    private ImageView mWifi;
    private ImageView mHotspot;
    private ImageView mImState;
    private ImageView mDownload;
    private ImageView mHdVoice;
    private TextView mTime;
    private LinearLayout mRightGroup;
    private ImageView mGps;
    private ImageView mBluetooth;
    private ImageView mHeadset;
    private ImageView mAlarm;
    private ImageView mBattery;
    private TextView mBatteryNum;
    private StatusTipView mStatusTip;

    // ---------------------------------------------------------------- state

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private TelephonyManager mTelephony;
    private PhoneStateListener mPhoneStateListener;
    private BroadcastReceiver mReceiver;

    private boolean mAttached;
    private boolean mScreenOn = true;
    private boolean mStockMode;
    /**
     * Vendor default is {@link #CONTEXT_OPERATOR} (the centre slot shows the
     * operator / SIM state). Our rebuilt panel pushes the clock through
     * {@link #updateStatus(String, int, boolean)} on every tick, so the default
     * here is {@link #CONTEXT_TIME} to keep the visible clock of the previous
     * build; {@link #setShowContext(int)} restores the vendor operator mode.
     */
    private int mShowContext = CONTEXT_TIME;
    private boolean mAirplaneMode;
    private boolean mRoaming;
    private int mSignalLevel;
    private int mDataNetworkTypeValue;

    private Handler mTrafficHandler;
    private Runnable mTrafficTask;
    private long mLastRxPackets = -1;
    private long mLastTxPackets = -1;

    private int mBatteryLevel = -1;
    private boolean mCharging;

    // battery long-press card (first-party enhancement)
    private TextView mPopupPercent;
    private TextView mPopupState;
    private TextView mPopupCurrent;
    private View mBatteryPopup;
    private WindowManager mPopupWm;
    private int mPopupKind;
    private final LinkRate mLinkRate = new LinkRate();
    private HandlerThread mCurrentThread;
    private volatile Handler mCurrentHandler;
    private volatile boolean mCurrentPolling;

    private final Runnable mPeriodicRefresh = new Runnable() {
        @Override
        public void run() {
            if (!shouldRefresh()) {
                return;
            }
            updateTimeOrOperator();
            updateWifi();
            updateDataTraffic();
            updateBluetooth();
            updateAlarm();
            updateGps();
            updateHeadset();
            updateImState();
            updateHdVoice();
            mMainHandler.postDelayed(this, PERIODIC_REFRESH_MS);
        }
    };

    private final Runnable mCurrentPollTask = new Runnable() {
        @Override
        public void run() {
            final Handler worker = mCurrentHandler;
            if (!mCurrentPolling || worker == null || Looper.myLooper() != worker.getLooper()) {
                return;
            }
            final String text = readChargeCurrent();
            mMainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (!mCurrentPolling || mCurrentHandler != worker) {
                        return;
                    }
                    if (mPopupCurrent != null) {
                        mPopupCurrent.setText(text == null ? "--" : text);
                    }
                }
            });
            if (mCurrentPolling && mCurrentHandler == worker) {
                worker.postDelayed(this, CURRENT_POLL_MS);
            }
        }
    };

    // ---------------------------------------------------------------- lifecycle

    public XtcStatusBarView(Context context) {
        this(context, null);
    }

    public XtcStatusBarView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    private void init(Context context) {
        long started = System.currentTimeMillis();
        // Vendor: LayoutInflater.from(context).inflate(k.l.statusbar_bar, this)
        // The vendor statusbar_bar.xml is shipped byte-identical in the Mode A
        // resource table, so the row is inflated instead of hand-built.
        LayoutInflater.from(context).inflate(R.layout.statusbar_bar, this, true);
        // NOTE: the vendor constructor also installs an OnTouchListener on the
        // inflated root that swallows every touch. It is deliberately not copied:
        // our pull-down panel relies on header touch handling and on the
        // first-party battery long-press card, both would be eaten by it.
        bindViews();
        mTelephony = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
        configureCards();
        initStatusTip();
        initReceiver();
        Log.d(TAG, "statusbar_bar inflated in "
                + (System.currentTimeMillis() - started) + "ms");
    }

    private void configureCards() {
        initBatteryLongPress();
        bindLinkCard(mWifi, 1);
        bindLinkCard(mDataTraffic, 2);
        bindLinkCard(mSignal, 2);
    }

    public void setStockMode(boolean stockMode) {
        if (mStockMode == stockMode) return;
        mStockMode = stockMode;
        if (stockMode) {
            dismissBatteryPopup();
            clearCard(mBattery == null ? null : (View) mBattery.getParent());
            clearCard(mWifi);
            clearCard(mDataTraffic);
            clearCard(mSignal);
            setPadding(0, getPaddingTop(), 0, getPaddingBottom());
            setShowContext(CONTEXT_OPERATOR);
        } else {
            configureCards();
            centreStatusRow();
            setShowContext(CONTEXT_TIME);
        }
    }

    private static void clearCard(View view) {
        if (view == null) return;
        view.setOnLongClickListener(null);
        view.setLongClickable(false);
        view.setClickable(false);
    }

    /** findViewById of every widget declared by the vendor statusbar_bar.xml. */
    private void bindViews() {
        mLeftGroup = (LinearLayout) findViewById(R.id.linear_layout);
        mSignal = (ImageView) findViewById(R.id.iv_signal_level);
        mAirplaneIcon = (ImageView) findViewById(R.id.iv_airplane_mode);
        mDataTraffic = (LinearLayout) findViewById(R.id.ll_data_traffic);
        mDataNetworkType = (ImageView) findViewById(R.id.iv_data_traffic_network_type);
        mUpDownGroup = (FrameLayout) findViewById(R.id.fl_data_up_down);
        mDataReceived = (ImageView) findViewById(R.id.tv_data_traffic_received);
        mDataTransmitting = (ImageView) findViewById(R.id.tv_data_traffic_transmitted);
        mRoamingIcon = (ImageView) findViewById(R.id.iv_international_roaming);
        mWifi = (ImageView) findViewById(R.id.iv_wifi);
        mHotspot = (ImageView) findViewById(R.id.iv_hotspot);
        mImState = (ImageView) findViewById(R.id.iv_im_state);
        mDownload = (ImageView) findViewById(R.id.iv_download);
        mHdVoice = (ImageView) findViewById(R.id.iv_hd_voice);
        mTime = (TextView) findViewById(R.id.tv_telecom_operators);
        mRightGroup = (LinearLayout) findViewById(R.id.ll_status_right);
        mGps = (ImageView) findViewById(R.id.iv_gps);
        mBluetooth = (ImageView) findViewById(R.id.iv_bluetooth);
        mHeadset = (ImageView) findViewById(R.id.iv_headset);
        mAlarm = (ImageView) findViewById(R.id.iv_alarm_clock);
        mBattery = (ImageView) findViewById(R.id.iv_battery);
        mBatteryNum = (TextView) findViewById(R.id.tv_battery_num);
        mStatusTip = (StatusTipView) findViewById(R.id.stv_tip);
    }

    /** Vendor {@code a(view)} + our long-press battery card entry point. */
    private void initBatteryLongPress() {
        if (mBattery == null) {
            return;
        }
        View batteryBox = (View) mBattery.getParent();
        if (batteryBox == null) {
            return;
        }
        batteryBox.setClickable(true);
        batteryBox.setLongClickable(true);
        batteryBox.setOnLongClickListener(new OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showBatteryPopup();
                return true;
            }
        });
    }

    private void bindLinkCard(View view, int kind) {
        if (view != null) view.setOnLongClickListener(v -> {
            showInfoCard(kind);
            return true;
        });
    }

    /**
     * Vendor {@code stv_tip} listener: while the tip overlay is visible the whole
     * status row behind it is hidden, exactly like the vendor implementation.
     */
    private void initStatusTip() {
        if (mStatusTip == null) {
            return;
        }
        mStatusTip.setVisibilityChangedListener(
                new StatusTipView.OnVisibilityChangedListener() {
                    @Override
                    public void onVisibilityChanged(int visibility) {
                        int rowVisibility = visibility == VISIBLE ? GONE : VISIBLE;
                        if (mLeftGroup != null) {
                            mLeftGroup.setVisibility(rowVisibility);
                        }
                        if (mTime != null) {
                            mTime.setVisibility(rowVisibility);
                        }
                        if (mRightGroup != null) {
                            mRightGroup.setVisibility(rowVisibility);
                        }
                    }
                });
    }

    private void initReceiver() {
        mReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) {
                    return;
                }
                String action = intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    mScreenOn = false;
                    updateRefreshSchedule();
                    return;
                } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    mScreenOn = true;
                    updateRefreshSchedule();
                    return;
                } else if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                    applyBatteryFromIntent(intent);
                } else if (Intent.ACTION_AIRPLANE_MODE_CHANGED.equals(action)) {
                    updateAirplaneMode();
                } else if (Intent.ACTION_TIME_TICK.equals(action)
                        || Intent.ACTION_TIME_CHANGED.equals(action)
                        || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
                    updateTimeOrOperator();
                } else if (Intent.ACTION_HEADSET_PLUG.equals(action)) {
                    updateHeadset();
                } else if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(action)
                        || WifiManager.RSSI_CHANGED_ACTION.equals(action)
                        || WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(action)
                        || ConnectivityManager.CONNECTIVITY_ACTION.equals(action)) {
                    updateWifi();
                    updateDataTraffic();
                    updateImState();
                } else if (ACTION_WIFI_AP_STATE_CHANGED.equals(action)) {
                    updateHotspot();
                } else if (ACTION_SIM_STATE_CHANGED.equals(action)) {
                    updateSignal();
                    updateTimeOrOperator();
                    updateDataTraffic();
                } else if (AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED.equals(action)) {
                    updateAlarm();
                } else if (LocationManager.PROVIDERS_CHANGED_ACTION.equals(action)) {
                    updateGps();
                } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)
                        || BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                    updateBluetooth();
                }
            }
        };
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mAttached) {
            return;
        }
        mAttached = true;
        android.os.PowerManager power = (android.os.PowerManager)
                getContext().getSystemService(Context.POWER_SERVICE);
        mScreenOn = power == null || power.isInteractive();
        centreStatusRow();

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_HEADSET_PLUG);
        filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        filter.addAction(WifiManager.RSSI_CHANGED_ACTION);
        filter.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        filter.addAction(ACTION_WIFI_AP_STATE_CHANGED);
        filter.addAction(ACTION_SIM_STATE_CHANGED);
        filter.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
        filter.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
        try {
            getContext().registerReceiver(mReceiver, filter);
        } catch (Throwable t) {
            Log.w(TAG, "unable to register status receiver", t);
        }

        // sticky battery broadcast gives the current value immediately
        try {
            Intent battery = getContext().registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                applyBatteryFromIntent(battery);
            }
        } catch (Throwable t) {
            Log.w(TAG, "unable to read sticky battery state", t);
        }

        mAirplaneMode = readAirplaneMode();
        startSignalListener();
        updateTimeOrOperator();
        updateSignal();
        updateAirplaneMode();
        updateWifi();
        updateHotspot();
        updateDataTraffic();
        updateBluetooth();
        updateAlarm();
        updateGps();
        updateHeadset();
        updateImState();
        updateHdVoice();
        updateDownload();
        mMainHandler.removeCallbacks(mPeriodicRefresh);
        if (shouldRefresh()) mMainHandler.postDelayed(mPeriodicRefresh, PERIODIC_REFRESH_MS);
        Log.d(TAG, "onAttachedToWindow: showContext=" + mShowContext);
    }

    @Override
    protected void onDetachedFromWindow() {
        mAttached = false;
        mMainHandler.removeCallbacksAndMessages(null);
        mMainHandler.removeCallbacks(mPeriodicRefresh);
        stopTrafficUpdate();
        dismissBatteryPopup();
        stopCurrentPolling();
        if (mCurrentThread != null) {
            mCurrentThread.quitSafely();
            mCurrentThread = null;
            mCurrentHandler = null;
        }
        try {
            getContext().unregisterReceiver(mReceiver);
        } catch (Throwable ignored) {
            // receiver was not registered
        }
        stopSignalListener();
        super.onDetachedFromWindow();
    }

    @Override
    public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (mMainHandler != null) updateRefreshSchedule();
    }

    private boolean shouldRefresh() {
        return mAttached && mScreenOn && isShown() && getWindowVisibility() == VISIBLE;
    }

    private void updateRefreshSchedule() {
        mMainHandler.removeCallbacks(mPeriodicRefresh);
        if (shouldRefresh()) {
            mMainHandler.post(mPeriodicRefresh);
        } else {
            stopTrafficUpdate();
            dismissBatteryPopup();
        }
    }

    // ------------------------------------------------------------ public API

    /**
     * Vendor {@code a(boolean, int, boolean)}: panel show/hide entry point.
     * {@code showContext} is {@link #CONTEXT_OPERATOR} or {@link #CONTEXT_TIME}.
     */
    public void setShow(boolean show, int showContext, boolean lowPower) {
        mShowContext = showContext;
        if (show) {
            updateTimeOrOperator();
            updateSignal();
            updateAirplaneMode();
            updateWifi();
            updateHotspot();
            updateDataTraffic();
            updateBluetooth();
            updateAlarm();
            updateGps();
            updateHeadset();
            updateImState();
            updateHdVoice();
            updateDownload();
            startTrafficUpdate();
        } else {
            stopTrafficUpdate();
        }
        Log.d(TAG, "setShow show=" + show + " context=" + showContext
                + " lowPower=" + lowPower);
    }

    /** Vendor {@code setShowContext(int)}: operator vs clock in the centre slot. */
    public void setShowContext(int showContext) {
        mShowContext = showContext;
        updateTimeOrOperator();
    }

    public int getShowContext() {
        return mShowContext;
    }

    /**
     * Compatibility entry point used by our rebuilt panel
     * ({@code XTCPanelView.updateHeaderStatus}): the clock text pushed by
     * {@code StatusBar} wins over the operator mode, the battery value is applied
     * as-is.
     */
    public void updateStatus(String time, int batteryLevel, boolean charging) {
        if (!mStockMode && time != null && mTime != null) {
            mShowContext = CONTEXT_TIME;
            mTime.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                    getResources().getDimension(R.dimen.dimen_status_bar_time_size));
            mTime.setText(time);
        }
        if (batteryLevel >= 0) {
            applyBattery(batteryLevel, charging);
        }
    }

    /** Compatibility helper: force a signal level (0..4). */
    public void setSignalLevel(int level) {
        mSignalLevel = level;
        updateSignal();
    }

    /** Compatibility helper: re-evaluate the Wi-Fi indicator. */
    public void setWifiEnabled(boolean enabled) {
        updateWifi();
    }

    /** Compatibility helper: re-evaluate airplane-mode dependent widgets. */
    public void setAirplaneMode(boolean on) {
        updateAirplaneMode();
    }

    /** Shows an informational status tip (vendor {@code n.a(String)}). */
    public void showTip(String text) {
        if (mStatusTip != null) {
            mStatusTip.show(text, false);
        }
    }

    /** Shows an error (red) status tip (vendor {@code n.b(String)}). */
    public void showErrorTip(String text) {
        if (mStatusTip != null) {
            mStatusTip.show(text, true);
        }
    }

    @Override
    public void a(String str) {
        showTip(str);
    }

    @Override
    public void b(String str) {
        showErrorTip(str);
    }

    // --------------------------------------------------------------- signal

    private void startSignalListener() {
        if (mTelephony == null || mPhoneStateListener != null) {
            return;
        }
        mPhoneStateListener = new PhoneStateListener() {
            @Override
            public void onSignalStrengthsChanged(SignalStrength signalStrength) {
                super.onSignalStrengthsChanged(signalStrength);
                // vendor: k.PhoneStateListener.onSignalStrengthsChanged -> level
                int level = 0;
                try {
                    if (signalStrength != null) {
                        level = signalStrength.getLevel();
                    }
                } catch (Throwable ignored) {
                    // keep 0
                }
                mSignalLevel = level;
                updateSignal();
            }

            @Override
            public void onServiceStateChanged(ServiceState serviceState) {
                super.onServiceStateChanged(serviceState);
                // vendor: roaming + hasService from ServiceState
                try {
                    mRoaming = serviceState != null && serviceState.getRoaming();
                } catch (Throwable ignored) {
                    mRoaming = false;
                }
                updateSignal();
                updateDataTraffic();
                updateHdVoice();
                updateTimeOrOperator();
            }

            @Override
            public void onDataConnectionStateChanged(int state, int networkType) {
                super.onDataConnectionStateChanged(state, networkType);
                mDataNetworkTypeValue = networkType;
                updateDataTraffic();
                updateHdVoice();
            }
        };
        try {
            mTelephony.listen(mPhoneStateListener,
                    PhoneStateListener.LISTEN_SIGNAL_STRENGTHS
                            | PhoneStateListener.LISTEN_SERVICE_STATE
                            | PhoneStateListener.LISTEN_DATA_CONNECTION_STATE);
        } catch (Throwable t) {
            Log.w(TAG, "unable to start phone state listener", t);
        }
        try {
            mDataNetworkTypeValue = mTelephony.getNetworkType();
        } catch (Throwable ignored) {
            // keep 0
        }
    }

    private void stopSignalListener() {
        if (mTelephony != null && mPhoneStateListener != null) {
            try {
                mTelephony.listen(mPhoneStateListener, PhoneStateListener.LISTEN_NONE);
            } catch (Throwable ignored) {
                // nothing to do
            }
        }
        mPhoneStateListener = null;
    }

    /** Vendor {@code a(int level, boolean hasSim)}. */
    private void updateSignal() {
        if (mSignal == null || mAirplaneIcon == null) {
            return;
        }
        if (mAirplaneMode) {
            mSignal.setVisibility(GONE);
            mAirplaneIcon.setVisibility(VISIBLE);
            return;
        }
        mAirplaneIcon.setVisibility(GONE);
        mSignal.setVisibility(VISIBLE);
        boolean hasSim = hasSimCard();
        mSignal.setImageResource(hasSim
                ? signalIcon(mSignalLevel) : R.drawable.ic_status_bar_no_sim_card);
    }

    /** Vendor {@code k.a(int)}: level 1..4 -> ic_signal_one..four, else zero. */
    private int signalIcon(int level) {
        switch (level) {
            case 1:
                return R.drawable.ic_signal_one;
            case 2:
                return R.drawable.ic_signal_two;
            case 3:
                return R.drawable.ic_signal_three;
            case 4:
                return R.drawable.ic_signal_four;
            default:
                return R.drawable.ic_signal_zero;
        }
    }

    private boolean hasSimCard() {
        try {
            return mTelephony != null
                    && mTelephony.getSimState() != TelephonyManager.SIM_STATE_ABSENT;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------- airplane

    private boolean readAirplaneMode() {
        try {
            return Settings.Global.getInt(getContext().getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Vendor {@code d(boolean)}: signal / airplane are mutually exclusive. */
    private void updateAirplaneMode() {
        mAirplaneMode = readAirplaneMode();
        updateSignal();
        updateDataTraffic();
        updateTimeOrOperator();
        updateHdVoice();
    }

    // ---------------------------------------------------------- data traffic

    /** Vendor {@code a(boolean, boolean)} -&gt; {@code f(boolean)} + Wi-Fi part. */
    private void updateConnectivity() {
        updateDataTraffic();
        updateWifi();
    }

    /**
     * Vendor {@code m1749a(int networkType)} + {@code f(boolean)}: show the mobile
     * data block while mobile data is connected, with the network-type glyph, the
     * up/down arrow group (or the roaming glyph) and the 1 s TrafficStats blink.
     */
    private void updateDataTraffic() {
        if (mDataTraffic == null || mDataNetworkType == null) {
            return;
        }
        boolean mobileConnected = isMobileConnected();
        int networkType = mDataNetworkTypeValue > 0
                ? mDataNetworkTypeValue : readNetworkType();
        int icon = dataNetworkIcon(networkType);
        boolean show = !mAirplaneMode && mobileConnected && icon != 0;
        if (!show) {
            if (mDataTraffic.getVisibility() != GONE) {
                mDataTraffic.setVisibility(GONE);
            }
            stopTrafficUpdate();
            return;
        }
        mDataNetworkType.setImageResource(icon);
        if (mDataTraffic.getVisibility() != VISIBLE) {
            mDataTraffic.setVisibility(VISIBLE);
        }
        // vendor c(boolean): roaming replaces the up/down arrows
        boolean roaming = isRoaming();
        if (mRoamingIcon != null) {
            mRoamingIcon.setVisibility(roaming ? VISIBLE : GONE);
        }
        if (mUpDownGroup != null) {
            mUpDownGroup.setVisibility(roaming ? GONE : VISIBLE);
        }
        startTrafficUpdate();
    }

    /** Vendor {@code k.b(int)}: TelephonyManager network type -&gt; drawable. */
    private int dataNetworkIcon(int networkType) {
        switch (networkType) {
            // vendor: 1, 16 -> G
            case TelephonyManager.NETWORK_TYPE_GPRS:
            case TelephonyManager.NETWORK_TYPE_GSM:
                return R.drawable.ic_data_traffic_network_g;
            // vendor: 2, 11 -> E
            case TelephonyManager.NETWORK_TYPE_EDGE:
            case TelephonyManager.NETWORK_TYPE_IDEN:
                return R.drawable.ic_data_traffic_network_e;
            // vendor: 3, 5, 6, 8, 9, 10, 12, 14, 15, 17 -> 3G
            case TelephonyManager.NETWORK_TYPE_UMTS:
            case TelephonyManager.NETWORK_TYPE_EVDO_0:
            case TelephonyManager.NETWORK_TYPE_EVDO_A:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA:
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_EVDO_B:
            case TelephonyManager.NETWORK_TYPE_EHRPD:
            case TelephonyManager.NETWORK_TYPE_HSPAP:
            case TelephonyManager.NETWORK_TYPE_TD_SCDMA:
                return R.drawable.ic_data_traffic_network_3g;
            // vendor: 4, 7 -> 2G
            case TelephonyManager.NETWORK_TYPE_CDMA:
            case TelephonyManager.NETWORK_TYPE_1xRTT:
                return R.drawable.ic_data_traffic_network_2g;
            // vendor: 13, 18, 19 -> 4G (20 = NR, not present on W4 but mapped)
            case TelephonyManager.NETWORK_TYPE_LTE:
            case TelephonyManager.NETWORK_TYPE_IWLAN:
            case 19: // NETWORK_TYPE_LTE_CA (@hide constant in the vendor table)
            case TelephonyManager.NETWORK_TYPE_NR:
                return R.drawable.ic_data_traffic_network_4g;
            default:
                return 0;
        }
    }

    /**
     * Vendor {@code startTrafficUpdate()}: 1 s {@link android.net.TrafficStats}
     * mobile packet sampling; moving packets swap the arrows to the
     * {@code *_changed} glyphs (kept from the first-party data-traffic port).
     */
    private void startTrafficUpdate() {
        if (!shouldRefresh() || mTrafficHandler != null) {
            return;
        }
        mTrafficTask = new Runnable() {
            @Override
            public void run() {
                if (!shouldRefresh()) {
                    stopTrafficUpdate();
                    return;
                }
                try {
                    long rx = android.net.TrafficStats.getMobileRxPackets();
                    long tx = android.net.TrafficStats.getMobileTxPackets();
                    if (mLastRxPackets >= 0 && mLastTxPackets >= 0
                            && mDataReceived != null && mDataTransmitting != null) {
                        boolean rxMoving = rx != mLastRxPackets;
                        boolean txMoving = tx != mLastTxPackets;
                        mDataReceived.setImageResource(rxMoving
                                ? R.drawable.ic_data_traffic_received_changed
                                : R.drawable.ic_data_traffic_received_normal);
                        mDataTransmitting.setImageResource(txMoving
                                ? R.drawable.ic_data_traffic_transmitted_changed
                                : R.drawable.ic_data_traffic_transmitted_normal);
                    }
                    mLastRxPackets = rx;
                    mLastTxPackets = tx;
                } catch (Throwable ignored) {
                    // TrafficStats unavailable
                }
                if (mTrafficHandler != null && shouldRefresh()) {
                    mTrafficHandler.postDelayed(mTrafficTask, TRAFFIC_SAMPLE_MS);
                }
            }
        };
        mTrafficHandler = new Handler(Looper.getMainLooper());
        mTrafficHandler.postDelayed(mTrafficTask, TRAFFIC_SAMPLE_MS);
    }

    /** Vendor {@code stopTrafficUpdate()}. */
    private void stopTrafficUpdate() {
        if (mTrafficHandler != null && mTrafficTask != null) {
            mTrafficHandler.removeCallbacks(mTrafficTask);
        }
        mTrafficTask = null;
        mTrafficHandler = null;
    }

    private boolean isMobileConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            NetworkInfo info = cm.getNetworkInfo(ConnectivityManager.TYPE_MOBILE);
            return info != null && info.isConnected();
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isRoaming() {
        if (mRoaming) {
            return true;
        }
        try {
            return mTelephony != null && mTelephony.isNetworkRoaming();
        } catch (Throwable t) {
            return false;
        }
    }

    private int readNetworkType() {
        try {
            return mTelephony == null ? 0 : mTelephony.getNetworkType();
        } catch (Throwable t) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- Wi-Fi

    /** Vendor {@code e(boolean)} + WifiHelper level mapping ({@code p.f}). */
    private void updateWifi() {
        if (mWifi == null) {
            return;
        }
        WifiManager wifiManager = getWifiManager();
        if (wifiManager == null || !wifiManager.isWifiEnabled()) {
            mWifi.setVisibility(GONE);
            return;
        }
        mWifi.setVisibility(VISIBLE);
        WifiInfo info = null;
        try {
            info = wifiManager.getConnectionInfo();
        } catch (Throwable ignored) {
            // keep null
        }
        boolean connected = isWifiConnected()
                && info != null && info.getNetworkId() != -1;
        if (!connected) {
            // vendor: not connected -> ic_wifi_network_unavalible
            mWifi.setImageResource(R.drawable.ic_wifi_network_unavalible);
            return;
        }
        int rssi = info.getRssi();
        int level = 0;
        try {
            level = WifiManager.calculateSignalLevel(rssi, 5);
        } catch (Throwable ignored) {
            level = 0;
        }
        mWifi.setImageResource(wifiIcon(level));
    }

    /** Vendor WifiHelper {@code a(int level)}: 0..4 -&gt; ic_wifi_zero..four. */
    private int wifiIcon(int level) {
        if (level < 1) {
            return R.drawable.ic_wifi_zero;
        }
        switch (level) {
            case 1:
                return R.drawable.ic_wifi_one;
            case 2:
                return R.drawable.ic_wifi_two;
            case 3:
                return R.drawable.ic_wifi_three;
            default:
                return R.drawable.ic_wifi_four;
        }
    }

    private WifiManager getWifiManager() {
        try {
            return (WifiManager) getContext().getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean isWifiConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            NetworkInfo info = cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
            return info != null && info.isConnected();
        } catch (Throwable t) {
            return false;
        }
    }

    // -------------------------------------------------------------- hotspot

    /**
     * First-party enhancement: SoftAP indicator via the hidden
     * {@code WifiManager.isWifiApEnabled()} method (reflection) and the
     * {@code WIFI_AP_STATE_CHANGED} broadcast.
     */
    @SuppressWarnings("PrivateApi")
    private void updateHotspot() {
        if (mHotspot == null) {
            return;
        }
        boolean on = false;
        try {
            WifiManager wifiManager = getWifiManager();
            if (wifiManager != null) {
                java.lang.reflect.Method method =
                        WifiManager.class.getDeclaredMethod("isWifiApEnabled");
                method.setAccessible(true);
                Object result = method.invoke(wifiManager);
                on = (result instanceof Boolean) && ((Boolean) result);
            }
        } catch (Throwable ignored) {
            // not supported / not permitted
        }
        mHotspot.setVisibility(on ? VISIBLE : GONE);
    }

    // ---------------------------------------------------------- operator/time

    /**
     * Vendor {@code c(String)}: the centre TextView is shared by the operator
     * name and the clock; {@code mShowContext} selects which one is rendered and
     * which vendor text size is used.
     */
    private void updateTimeOrOperator() {
        if (mTime == null) {
            return;
        }
        if (mShowContext == CONTEXT_TIME) {
            mTime.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                    getResources().getDimension(R.dimen.dimen_status_bar_time_size));
            mTime.setText(DateFormat.format(
                    DateFormat.is24HourFormat(getContext()) ? "HH:mm" : "hh:mm",
                    Calendar.getInstance()));
        } else {
            mTime.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                    getResources().getDimension(R.dimen.dimen_status_bar_text_size));
            mTime.setText(composeTelecomText());
        }
    }

    /** Vendor SIM/telecom text: airplane / no SIM / protect / locking / operator. */
    private String composeTelecomText() {
        if (mAirplaneMode) {
            return getResources().getString(R.string.string_airplane_mode);
        }
        int simState = TelephonyManager.SIM_STATE_UNKNOWN;
        try {
            if (mTelephony != null) {
                simState = mTelephony.getSimState();
            }
        } catch (Throwable ignored) {
            // keep unknown
        }
        if (simState == TelephonyManager.SIM_STATE_ABSENT) {
            return getResources().getString(R.string.string_no_sim_card);
        }
        if (simState == TelephonyManager.SIM_STATE_PIN_REQUIRED) {
            return getResources().getString(R.string.string_sim_protect);
        }
        // vendor checks the raw SIM states 3 (PUK) and 7 (PERM_READY, @hide)
        if (simState == TelephonyManager.SIM_STATE_PUK_REQUIRED || simState == 7) {
            return getResources().getString(R.string.string_sim_locking);
        }
        String operator = null;
        try {
            operator = mTelephony == null ? null : mTelephony.getNetworkOperatorName();
        } catch (Throwable ignored) {
            operator = null;
        }
        if (TextUtils.isEmpty(operator)) {
            try {
                operator = mTelephony == null ? null : mTelephony.getSimOperatorName();
            } catch (Throwable ignored) {
                operator = null;
            }
        }
        if (TextUtils.isEmpty(operator)) {
            return getResources().getString(R.string.operator_no_service);
        }
        return operator;
    }

    // ------------------------------------------------------------- HD voice

    /** Vendor {@code b(boolean)}: show/hide the VoLTE (HD voice) glyph. */
    private void updateHdVoice() {
        if (mHdVoice == null) {
            return;
        }
        boolean volte = false;
        try {
            // Public-API approximation of the vendor IMS radio-technology flag.
            volte = mTelephony != null
                    && mTelephony.getVoiceNetworkType() == TelephonyManager.NETWORK_TYPE_LTE;
        } catch (Throwable ignored) {
            volte = false;
        }
        mHdVoice.setVisibility(volte && !mAirplaneMode ? VISIBLE : GONE);
    }

    // -------------------------------------------------------------- download

    /** Vendor download glyph: there is no download service in this rebuild. */
    private void updateDownload() {
        if (mDownload != null) {
            mDownload.setVisibility(GONE);
        }
    }

    // ---------------------------------------------------------------- IM state

    /**
     * IM connectivity glyph. The vendor asks its IM service for TCP state; the
     * framework-only rebuild keeps the first-party connectivity plane icon
     * ({@link NetworkPlaneIcons}) driven by the active network.
     */
    private void updateImState() {
        if (mImState == null) {
            return;
        }
        boolean online = isNetworkOnline();
        android.graphics.drawable.Drawable plane =
                NetworkPlaneIcons.get(getContext(), online);
        if (plane != null) {
            mImState.setImageDrawable(plane);
        }
        mImState.setVisibility(VISIBLE);
    }

    private boolean isNetworkOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---------------------------------------------------------------- headset

    /** Vendor headset glyph (wired headset detection, no battery protocol). */
    private void updateHeadset() {
        if (mHeadset == null) {
            return;
        }
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    getContext().getSystemService(Context.AUDIO_SERVICE);
            boolean plugged = am != null && am.isWiredHeadsetOn();
            mHeadset.setVisibility(plugged ? VISIBLE : GONE);
        } catch (Throwable t) {
            mHeadset.setVisibility(GONE);
        }
    }

    // ------------------------------------------------------------------ alarm

    /** Vendor alarm callback ({@code d.a}): next alarm clock exists. */
    private void updateAlarm() {
        if (mAlarm == null) {
            return;
        }
        try {
            AlarmManager am = (AlarmManager)
                    getContext().getSystemService(Context.ALARM_SERVICE);
            mAlarm.setVisibility(am != null && am.getNextAlarmClock() != null
                    ? VISIBLE : GONE);
        } catch (Throwable t) {
            mAlarm.setVisibility(GONE);
        }
    }

    // -------------------------------------------------------------------- GPS

    /** Vendor location callback: GPS provider enabled. */
    private void updateGps() {
        if (mGps == null) {
            return;
        }
        try {
            LocationManager lm = (LocationManager)
                    getContext().getSystemService(Context.LOCATION_SERVICE);
            boolean on = lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
            mGps.setVisibility(on ? VISIBLE : GONE);
        } catch (Throwable t) {
            mGps.setVisibility(GONE);
        }
    }

    // -------------------------------------------------------------- bluetooth

    /** Vendor BluetoothHelper callback: visible when the adapter is on. */
    private void updateBluetooth() {
        if (mBluetooth == null) {
            return;
        }
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                mBluetooth.setVisibility(GONE);
                return;
            }
            mBluetooth.setVisibility(VISIBLE);
            boolean connected = false;
            try {
                connected = adapter.getProfileConnectionState(BluetoothProfile.GATT)
                        == BluetoothProfile.STATE_CONNECTED;
            } catch (Throwable ignored) {
                connected = false;
            }
            mBluetooth.setImageResource(connected
                    ? R.drawable.ic_bluetooth_mate : R.drawable.ic_bluetooth);
        } catch (Throwable t) {
            mBluetooth.setVisibility(GONE);
        }
    }

    // ---------------------------------------------------------------- battery

    /** Vendor battery listener ({@code a(int, boolean, boolean)}). */
    private void applyBatteryFromIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) {
            return;
        }
        int percent = Math.min(100, (int) (level * 100f / scale));
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        boolean charging = plugged == BatteryManager.BATTERY_PLUGGED_AC
                || plugged == BatteryManager.BATTERY_PLUGGED_USB
                || status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
        applyBattery(percent, charging);
    }

    private void applyBattery(int percent, boolean charging) {
        mBatteryLevel = percent;
        mCharging = charging;
        if (mBattery != null) {
            mBattery.setImageResource(batteryIcon(percent, charging));
        }
        if (mBatteryNum != null) {
            mBatteryNum.setText(String.valueOf(percent));
            try {
                mBatteryNum.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                        getResources().getDimension(R.dimen.sp_8));
                mBatteryNum.setTypeface(
                        Typeface.createFromFile("/system/fonts/Roboto-Bold.ttf"),
                        Typeface.BOLD);
            } catch (Throwable t) {
                mBatteryNum.setTypeface(Typeface.DEFAULT_BOLD);
            }
            mBatteryNum.setTextColor(getResources().getColor(charging
                    ? R.color.expanded_clock_text_color : R.color.color_ff333333));
        }
        if (mBatteryPopup != null) {
            updateBatteryPopup();
        }
    }

    /** Vendor BatteryHelper {@code a(int level, boolean charging)} 10 % mapping. */
    private static int batteryIconIndex(int percent) {
        if (percent >= 100) {
            return 11;
        }
        int index = percent / 10 + 1;
        return Math.max(1, Math.min(11, index));
    }

    private int batteryIcon(int percent, boolean charging) {
        int index = batteryIconIndex(percent);
        switch (index) {
            case 1:
                return charging ? R.drawable.ic_battery_charging_1 : R.drawable.ic_battery_1;
            case 2:
                return charging ? R.drawable.ic_battery_charging_2 : R.drawable.ic_battery_2;
            case 3:
                return charging ? R.drawable.ic_battery_charging_3 : R.drawable.ic_battery_3;
            case 4:
                return charging ? R.drawable.ic_battery_charging_4 : R.drawable.ic_battery_4;
            case 5:
                return charging ? R.drawable.ic_battery_charging_5 : R.drawable.ic_battery_5;
            case 6:
                return charging ? R.drawable.ic_battery_charging_6 : R.drawable.ic_battery_6;
            case 7:
                return charging ? R.drawable.ic_battery_charging_7 : R.drawable.ic_battery_7;
            case 8:
                return charging ? R.drawable.ic_battery_charging_8 : R.drawable.ic_battery_8;
            case 9:
                return charging ? R.drawable.ic_battery_charging_9 : R.drawable.ic_battery_9;
            case 10:
                return charging ? R.drawable.ic_battery_charging_10 : R.drawable.ic_battery_10;
            default:
                return charging ? R.drawable.ic_battery_charging_11 : R.drawable.ic_battery_11;
        }
    }

    // -------------------------------------------------- battery long-press card

    /**
     * First-party enhancement: long-press on the battery opens an enlarged card
     * with the level, the charging state and the live charging current. It
     * replaces the old inline mA text, which could not fit the status row.
     */
    private void showBatteryPopup() {
        showInfoCard(0);
    }

    private void showInfoCard(int kind) {
        if (mBatteryPopup != null) {
            boolean same = mPopupKind == kind;
            dismissBatteryPopup();
            if (same) return;
        }
        mPopupKind = kind;
        try {
            Context ctx = getContext();
            if (mPopupWm == null) {
                mPopupWm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            }
            if (mPopupWm == null) {
                return;
            }

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            int padH = dp(16);
            int padV = dp(11);
            card.setPadding(padH, padV, padH, padV);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xF2202020);
            bg.setCornerRadius(dp(14));
            bg.setStroke(Math.max(1, dp(1)), 0x66FFFFFF);
            card.setBackground(bg);
            card.setClickable(true);
            card.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissBatteryPopup();
                }
            });

            mPopupPercent = new TextView(ctx);
            mPopupPercent.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(24));
            mPopupPercent.setTypeface(Typeface.DEFAULT_BOLD);
            mPopupPercent.setTextColor(Color.WHITE);
            mPopupPercent.setIncludeFontPadding(false);
            mPopupPercent.setGravity(android.view.Gravity.CENTER);
            card.addView(mPopupPercent);

            mPopupState = new TextView(ctx);
            mPopupState.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(9));
            mPopupState.setTextColor(0xCCFFFFFF);
            mPopupState.setIncludeFontPadding(false);
            mPopupState.setGravity(android.view.Gravity.CENTER);
            LinearLayout.LayoutParams stateLp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            stateLp.topMargin = dp(3);
            card.addView(mPopupState, stateLp);

            mPopupCurrent = new TextView(ctx);
            mPopupCurrent.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(13));
            mPopupCurrent.setTypeface(Typeface.DEFAULT_BOLD);
            mPopupCurrent.setTextColor(0xFF6FD3FF);
            mPopupCurrent.setIncludeFontPadding(false);
            mPopupCurrent.setGravity(android.view.Gravity.CENTER);
            LinearLayout.LayoutParams curLp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            curLp.topMargin = dp(4);
            card.addView(mPopupCurrent, curLp);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.CENTER;
            lp.dimAmount = 0f;
            lp.setTitle(kind == 0 ? "XTCBatteryCard" : "XTCNetworkCard");
            mPopupWm.addView(card, lp);

            mBatteryPopup = card;
            if (kind == 0) {
                updateBatteryPopup();
                startPopupTicker();
            } else {
                mPopupPercent.setText(kind == 1 ? "Wi-Fi" : "移动数据");
                mPopupState.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(13));
                mLinkRate.start(kind);
            }
        } catch (Throwable t) {
            Log.w(TAG, "battery popup failed: " + t);
            mBatteryPopup = null;
        }
    }

    private void dismissBatteryPopup() {
        stopCurrentPolling();
        mLinkRate.stop();
        if (mBatteryPopup != null && mPopupWm != null) {
            try {
                mPopupWm.removeView(mBatteryPopup);
            } catch (Throwable ignored) {
                // already detached
            }
        }
        mBatteryPopup = null;
        mPopupPercent = null;
        mPopupState = null;
        mPopupCurrent = null;
    }

    /** Refreshes the card content from the last battery broadcast + live current. */
    private void updateBatteryPopup() {
        if (mPopupKind != 0) return;
        if (mPopupPercent != null && mBatteryLevel >= 0) {
            mPopupPercent.setText(mBatteryLevel + "%");
        }
        if (mPopupState != null) {
            mPopupState.setText(mCharging ? "充电中" : "未充电");
        }
        if (mPopupCurrent != null) {
            String text = readChargeCurrent();
            mPopupCurrent.setText(text == null ? "--" : text);
        }
    }

    private final class LinkRate {
        private int generation;
        private final java.util.concurrent.ExecutorService worker =
                new java.util.concurrent.ThreadPoolExecutor(0,1,1L,java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<>());
        private Runnable tick;

        void stop() {
            generation++;
            if (tick != null) mMainHandler.removeCallbacks(tick);
            tick = null;
        }

        void start(final int kind) {
            stop();
            final int id=generation;
            mPopupState.setText("下载  --");
            mPopupCurrent.setText("上传  --");
            tick=new Runnable() {
                long previousRx=-1, previousTx=-1, previousTime;
                String previousIface;
                @Override public void run() {
                    worker.execute(() -> {
                        String iface=kind==1 ? wifiInterface() : "";
                        long rx=-1, tx=-1;
                        try {
                            if (kind==2) {
                                rx=android.net.TrafficStats.getMobileRxBytes();
                                tx=android.net.TrafficStats.getMobileTxBytes();
                            } else if (iface!=null) {
                                rx=interfaceBytes(iface,true);
                                tx=interfaceBytes(iface,false);
                            }
                        } catch (RuntimeException ignored) {}
                        long now=android.os.SystemClock.elapsedRealtime();
                        boolean same=iface!=null && iface.equals(previousIface);
                        String down=rate(rx, same ? previousRx : -1,now-previousTime);
                        String up=rate(tx, same ? previousTx : -1,now-previousTime);
                        previousRx=rx; previousTx=tx; previousTime=now; previousIface=iface;
                        mMainHandler.post(() -> {
                            if (generation!=id || mBatteryPopup==null) return;
                            mPopupState.setText("下载  "+down);
                            mPopupCurrent.setText("上传  "+up);
                            mMainHandler.postDelayed(this,1000L);
                        });
                    });
                }
            };
            tick.run();
        }

        private long interfaceBytes(String iface, boolean rx) {
            try {
                return Long.parseLong(readSysfsFile("/sys/class/net/"+iface+"/statistics/"
                        +(rx ? "rx_bytes" : "tx_bytes")));
            } catch (NumberFormatException unavailable) {
                try {
                    return (Long)android.net.TrafficStats.class.getMethod(
                            rx ? "getRxBytes" : "getTxBytes", String.class).invoke(null,iface);
                } catch (ReflectiveOperationException | RuntimeException ignored) { return -1; }
            }
        }

        String wifiInterface() {
            try {
                ConnectivityManager cm=(ConnectivityManager)getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
                for (android.net.Network n : cm.getAllNetworks()) {
                    android.net.NetworkCapabilities c=cm.getNetworkCapabilities(n);
                    android.net.LinkProperties p=cm.getLinkProperties(n);
                    if (c!=null && p!=null && c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))
                        return p.getInterfaceName();
                }
            } catch (RuntimeException ignored) {}
            return null;
        }

        String rate(long value,long old,long elapsed) {
            if (old<0 || value<old || elapsed<=0) return "--";
            double speed=(value-old)*1000.0/elapsed;
            if (speed<1024) return Math.round(speed)+" B/s";
            return speed<1048576 ? String.format(Locale.US,"%.1f KB/s",speed/1024)
                    : String.format(Locale.US,"%.1f MB/s",speed/1048576);
        }
    }

    /** While the card is visible the current is re-read once per second. */
    private void startPopupTicker() {
        startCurrentPolling();
    }

    private void startCurrentPolling() {
        if (mCurrentThread == null) {
            mCurrentThread = new HandlerThread("battery-current",
                    android.os.Process.THREAD_PRIORITY_BACKGROUND);
            mCurrentThread.start();
            mCurrentHandler = new Handler(mCurrentThread.getLooper());
        }
        if (mCurrentPolling) {
            return;
        }
        mCurrentPolling = true;
        mCurrentHandler.removeCallbacksAndMessages(null);
        mCurrentHandler.post(mCurrentPollTask);
    }

    private void stopCurrentPolling() {
        mCurrentPolling = false;
        if (mCurrentHandler != null) {
            mCurrentHandler.removeCallbacksAndMessages(null);
        }
        mCurrentHandler = null;
        if (mCurrentThread != null) {
            mCurrentThread.quitSafely();
            mCurrentThread = null;
        }
    }

    /** Reads current_now (fallback current_avg / BatteryManager) as "xxx.x mA". */
    private String readChargeCurrent() {
        String raw = readSysfsFile(BATTERY_CURRENT_NOW);
        if (raw.isEmpty()) {
            raw = readSysfsFile(BATTERY_CURRENT_AVG);
        }
        if (!raw.isEmpty()) {
            try {
                long value = Long.parseLong(raw.trim());
                double ma = Math.abs(value) > 1000 ? value / 1000.0 : (double) value;
                return String.format(Locale.US, "%.1f mA", Math.abs(ma));
            } catch (NumberFormatException ignored) {
                // fall through to BatteryManager
            }
        }
        try {
            BatteryManager bm = (BatteryManager)
                    getContext().getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                long ua = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (ua != Long.MIN_VALUE && ua != 0) {
                    return String.format(Locale.US, "%.1f mA", Math.abs(ua) / 1000.0);
                }
            }
        } catch (Throwable ignored) {
            // no BatteryManager property support
        }
        return null;
    }

    private static String readSysfsFile(String path) {
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader(path));
            String line = reader.readLine();
            return line == null ? "" : line.trim();
        } catch (Throwable t) {
            return "";
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                    // nothing to do
                }
            }
        }
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
    /** Centres the status row: the vendor layout only insets the start side. */
    private void centreStatusRow() {
        post(new Runnable() {
            @Override
            public void run() {
                if (mStockMode) return;
                try {
                    android.view.View left = findViewById(
                            com.android.systemui.R.id.linear_layout);
                    android.view.View right = findViewById(
                            com.android.systemui.R.id.ll_status_right);
                    if (left == null || right == null) {
                        return;
                    }
                    int l = left.getLeft();
                    int r = getWidth() - right.getRight();
                    int target = Math.max(l, r);
                    if (target > 0) {
                        setPadding(target - l, getPaddingTop(),
                                target - r, getPaddingBottom());
                    }
                    android.util.Log.i("XtcStatusBar", "centreRow l=" + l + " r=" + r
                            + " pad=" + (target - l) + "/" + (target - r)
                            + " w=" + getWidth());
                } catch (Throwable t) {
                    android.util.Log.w("XtcStatusBar", "centreRow failed: " + t);
                }
            }
        });
    }


}
