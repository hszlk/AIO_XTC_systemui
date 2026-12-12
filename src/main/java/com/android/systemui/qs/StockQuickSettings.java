package com.android.systemui.qs;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.database.ContentObserver;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.airbnb.lottie.LottieCompositionFactory;
import com.airbnb.lottie.LottieDrawable;
import com.android.systemui.R;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.function.IntConsumer;

/** Binds the OEM layout and animation assets to local device controllers. */
final class StockQuickSettings extends FrameLayout {
    private static final String BRIGHTNESS_MODE = Settings.System.SCREEN_BRIGHTNESS_MODE;
    private static final String BRIGHTNESS_LEVEL = Settings.System.SCREEN_BRIGHTNESS;
    private static final String BRIGHTNESS_FLOAT = "screen_brightness_float";
    private static final String LONG_ENDURANCE = "persist.sys.wleswitch";
    private static final String LAUNCHER = "com.xtc.i3launcher";
    private static final String LAUNCHER_PROXY = "com.xtc.i3launcher.service.LauncherProxyService";
    private static final String POWER_SETTINGS = "com.xtc.launcher.WatchLongEnduranceRecorderSettingActivity";
    private static final String VIBRATE_WHEN_RINGING = "vibrate_when_ringing";
    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String COLOR_CORRECTION_ENABLED = "accessibility_display_daltonizer_enabled";
    private static final int RING = -1, POWER_SAVE = -2;

    private final Context mApp;
    private final ContentResolver mResolver;
    private final AudioManager mAudio;
    private final StockBrightness mBrightnessStore;
    private final boolean mSplitVolume;
    private final QsToggles mToggles;
    private final ArrayList<Tile> mTiles = new ArrayList<>();
    private final Slider mVolume;
    private final Slider mBrightness;
    private final ImageView mVolumeIcon;
    private final ImageView mBrightnessIcon;
    private final FrameLayout mMusic;
    private final TextView mSong;
    private final ImageView mPlayback;
    private final View mVolumeTip;
    private final View mColorTip;
    private final NowPlayingController mNowPlaying;
    private AlertDialog mPowerDialog;
    private Toast mToast;
    private boolean mActive;
    private int mVolumeStream = AudioManager.STREAM_MUSIC;

    private final ContentObserver mSettings = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { refreshControls(); }
    };
    private final BroadcastReceiver mVolumeChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refreshControls(); }
    };

    StockQuickSettings(Context context, Runnable openSettings, Runnable collapse) {
        super(context);
        mApp = context.getApplicationContext();
        mResolver = context.getContentResolver();
        mAudio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        mBrightnessStore = new StockBrightness(context);
        mSplitVolume = Build.VERSION.SDK_INT >= 30
                || context.getPackageManager().hasSystemFeature("android.software.mcu.volume_split");
        mToggles = new QsToggles(context);
        // Bind only the custom widgets in the original XML; ordinary views use the theme inflater.
        LayoutInflater inflater = LayoutInflater.from(context).cloneInContext(context);
        inflater.setFactory2(new LayoutInflater.Factory2() {
            @Override public View onCreateView(View parent, String name, Context ctx, AttributeSet attrs) {
                return onCreateView(name, ctx, attrs);
            }
            @Override public View onCreateView(String name, Context ctx, AttributeSet attrs) {
                switch (name) {
                    case "com.android.systemui.qs.TileTipView":
                    case "com.android.systemui.qs.tiles.music.MusicShortCutView":
                        return new FrameLayout(ctx, attrs);
                    case "com.android.systemui.qs.TileGridLayout":
                        return new TileGrid(ctx, attrs);
                    case "com.android.systemui.qs.tiles.SettingSeekBar":
                    case "com.android.systemui.qs.tiles.BrightnessSettingSeekBar":
                        return new Slider(ctx, attrs);
                    case "com.xtc.ui.widget.textview.MarqueeTextView":
                        TextView marquee = new TextView(ctx, attrs);
                        marquee.setSingleLine(true);
                        marquee.setEllipsize(TextUtils.TruncateAt.MARQUEE);
                        marquee.setMarqueeRepeatLimit(-1);
                        return marquee;
                    default:
                        return null;
                }
            }
        });
        View content = inflater.inflate(R.layout.xtc_tile_layout, this, false);
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        mVolume = findViewById(R.id.sb_volume);
        mBrightness = findViewById(R.id.sb_brightness);
        mVolumeIcon = findViewById(R.id.iv_volume);
        mBrightnessIcon = findViewById(R.id.iv_brightness);
        mBrightnessIcon.setContentDescription("\u81ea\u52a8\u4eae\u5ea6");
        mBrightnessIcon.setOnClickListener(view -> toggleAutoBrightness());
        mBrightnessIcon.setOnLongClickListener(view -> { openSettings.run(); return true; });
        // The icon overlays the original left-hand tap area. Keep its drag gesture on the slider.
        mBrightnessIcon.setOnTouchListener((view, event) -> {
            MotionEvent copy = MotionEvent.obtain(event);
            copy.offsetLocation(view.getLeft() - mBrightness.getLeft(),
                    view.getTop() - mBrightness.getTop());
            boolean handled = mBrightness.onTouchEvent(copy);
            copy.recycle();
            return handled;
        });
        mBrightness.setMax(100);
        mBrightness.setContentDescription("\u4eae\u5ea6");
        mBrightness.setChangeListener(mBrightnessStore::preview);
        mBrightness.setFinishListener(value -> {
            mBrightnessStore.commit(value);
            if (value == 0 || value == 100) {
                showToast(getContext().getText(value == 0 ? R.string.level_min : R.string.level_max));
            }
            refreshControls();
        });
        mBrightness.setCancelListener(() -> {
            mBrightnessStore.clearPreview();
            if (mActive) refreshControls();
        });
        mBrightness.setIcon(mBrightnessIcon);
        mVolume.setContentDescription("\u97f3\u91cf");
        mVolume.setChangeListener(this::bindVolumeIcon);
        mVolume.setFinishListener(this::commitVolume);
        mVolume.setCancelListener(() -> { if (mActive) refreshControls(); });
        mVolumeTip = findViewById(R.id.fl_volume_tip);
        ((TextView) findViewById(R.id.tv_volume_tip_title)).setText(R.string.pull_down_volume_tip_title);
        ((TextView) findViewById(R.id.tv_volume_tip_desc)).setText(R.string.pull_down_volume_tip_content);
        mVolumeTip.setVisibility(mSplitVolume && !mApp.getSharedPreferences("stock_qs", Context.MODE_PRIVATE)
                .getBoolean("volume_tip_seen", false) ? VISIBLE : GONE);
        Runnable volumeSettings = () -> {
            if (launch(collapse, mSplitVolume
                    ? "android.settings.SYSTEM_MUSIC_VOLUME_SETTINGS" : "android.settings.VOLUME_SETTINGS",
                    Settings.ACTION_SOUND_SETTINGS) && mVolumeTip.getVisibility() == VISIBLE) {
                mVolumeTip.setVisibility(GONE);
                mApp.getSharedPreferences("stock_qs", Context.MODE_PRIVATE)
                        .edit().putBoolean("volume_tip_seen", true).apply();
            }
        };
        mVolume.setOnLongClickListener(view -> { volumeSettings.run(); return true; });
        findViewById(R.id.tv_see_click).setOnClickListener(view -> volumeSettings.run());
        mColorTip = findViewById(R.id.ll_color_crrector_root);
        mColorTip.setOnClickListener(view ->
                launch(collapse, "com.xtc.launcher.color.rectify", Settings.ACTION_ACCESSIBILITY_SETTINGS));

        mMusic = findViewById(R.id.music_short_cut);
        mMusic.setBackgroundResource(R.drawable.bg_normal_shortcut);
        inflater.inflate(R.layout.layout_music_shortcut, mMusic, true);
        mMusic.findViewById(R.id.ll_state_fold).setVisibility(GONE);
        mMusic.findViewById(R.id.ll_state_unfold).setVisibility(VISIBLE);
        mSong = mMusic.findViewById(R.id.tv_unfold_song_name);
        mPlayback = mMusic.findViewById(R.id.iv_unfold_play_pause);
        mNowPlaying = new NowPlayingController(context, this::bindMusic);
        mSong.setOnClickListener(view -> { if (mNowPlaying.openPlayer()) collapse.run(); });
        mMusic.findViewById(R.id.iv_previous).setOnClickListener(view -> mNowPlaying.onPrevious());
        mPlayback.setOnClickListener(view -> mNowPlaying.onPlayPause());
        mMusic.findViewById(R.id.iv_next).setOnClickListener(view -> mNowPlaying.onNext());
        addTiles(collapse);
    }

    void setActive(boolean active) {
        if (mActive == active) return;
        mActive = active;
        if (active) {
            mToggles.setListener((index, on) -> {
                for (Tile tile : mTiles) if (tile.index == index) tile.refresh();
                refreshSpecialTiles();
            });
            mToggles.register();
            mResolver.registerContentObserver(Settings.System.getUriFor(BRIGHTNESS_LEVEL), false, mSettings);
            if (mBrightnessStore.usesFloat()) {
                mResolver.registerContentObserver(Settings.System.getUriFor(BRIGHTNESS_FLOAT), false, mSettings);
            }
            mResolver.registerContentObserver(Settings.System.getUriFor(BRIGHTNESS_MODE), false, mSettings);
            mResolver.registerContentObserver(Settings.System.getUriFor(VIBRATE_WHEN_RINGING), false, mSettings);
            mResolver.registerContentObserver(Settings.Secure.getUriFor(COLOR_CORRECTION_ENABLED), false, mSettings);
            IntentFilter filter = new IntentFilter(VOLUME_CHANGED);
            filter.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
            filter.addAction("com.xtc.i3launcher.VOLUME_UPDATE_ACTION");
            mApp.registerReceiver(mVolumeChanges, filter);
            refreshControls();
            for (Tile tile : mTiles) tile.refresh();
            mNowPlaying.attach();
            mNowPlaying.resume();
        } else {
            mBrightness.cancelGesture();
            mVolume.cancelGesture();
            if (mPowerDialog != null) mPowerDialog.dismiss();
            mNowPlaying.detach();
            mToggles.setListener(null);
            mToggles.unregister();
            mResolver.unregisterContentObserver(mSettings);
            mApp.unregisterReceiver(mVolumeChanges);
            for (Tile tile : mTiles) tile.releaseAnimation();
        }
    }

    private void bindMusic(String title, String artist, android.graphics.Bitmap art, boolean playing) {
        boolean visible = !TextUtils.isEmpty(title);
        mMusic.setVisibility(visible ? VISIBLE : GONE);
        if (visible) {
            if (!TextUtils.equals(mSong.getText(), title)) mSong.setText(title);
            mSong.setSelected(true);
            mPlayback.setImageResource(playing ? R.drawable.ic_action_pause_song : R.drawable.ic_action_play_song);
        }
        if (mActive) refreshControls();
    }

    private void refreshControls() {
        boolean auto = Settings.System.getInt(mResolver, BRIGHTNESS_MODE, 0) == 1;
        mBrightnessIcon.setImageResource(auto ? R.drawable.vector_drawable_auto_light : R.drawable.vector_drawable_light);
        mBrightness.sync(0, 100, mBrightnessStore.get());
        mColorTip.setVisibility(Settings.Secure.getInt(mResolver, COLOR_CORRECTION_ENABLED, 0) == 1 ? VISIBLE : GONE);
        if (mAudio != null) {
            boolean inCall = mAudio.getMode() == AudioManager.MODE_IN_CALL
                    || mAudio.getMode() == AudioManager.MODE_IN_COMMUNICATION;
            if (!mVolume.isDragging()) {
                mVolumeStream = inCall ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC;
                int value = mAudio.getStreamVolume(mVolumeStream);
                mVolume.sync(inCall ? 1 : 0, mAudio.getStreamMaxVolume(mVolumeStream), value);
                bindVolumeIcon(value);
            }
        }
        refreshSpecialTiles();
    }

    private void bindVolumeIcon(int value) {
        mVolumeIcon.setImageResource(mSplitVolume && mVolumeStream == AudioManager.STREAM_MUSIC
                ? (value == 0 ? R.drawable.ic_media_volume_mute : R.drawable.ic_media_volume)
                : (value == 0 ? R.drawable.ic_system_volume_mute : R.drawable.ic_system_volume));
    }

    private void commitVolume(int value) {
        if (mAudio == null) return;
        try {
            mAudio.setStreamVolume(mVolumeStream, value, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
            int label = mVolumeStream == AudioManager.STREAM_VOICE_CALL ? R.string.voice_call_volume
                    : mSplitVolume ? R.string.music_volume_value : R.string.volume_value;
            showToast(!mSplitVolume && value == 0 ? getContext().getText(R.string.volume_slient)
                    : getContext().getString(label, String.valueOf(value)));
        } catch (RuntimeException ignored) { }
        refreshControls();
    }

    private void showToast(CharSequence text) {
        if (mToast != null) mToast.cancel();
        mToast = Toast.makeText(getContext(), text, Toast.LENGTH_SHORT);
        mToast.show();
    }

    private void toggleAutoBrightness() {
        try {
            int next = Settings.System.getInt(mResolver, BRIGHTNESS_MODE, 0) == 1 ? 0 : 1;
            if (Settings.System.putInt(mResolver, BRIGHTNESS_MODE, next)) {
                refreshControls();
                showToast(getContext().getText(next == 1 ? R.string.auto_brightness_open
                        : R.string.auto_brightness_close));
            }
        } catch (RuntimeException ignored) { }
    }

    private void addTiles(Runnable collapse) {
        LinearLayout first = findViewById(R.id.ll_tile_container_one);
        LinearLayout second = findViewById(R.id.ll_tile_container_two);
        ViewGroup rest = findViewById(R.id.gl_tile_container_three);
        int width = getResources().getDimensionPixelSize(R.dimen.tile_grid_layout_default_cell_width);
        int height = getResources().getDimensionPixelSize(R.dimen.tile_grid_layout_default_cell_height);
        int margin = getResources().getDimensionPixelSize(R.dimen.tile_grid_layout_default_cell_margin);
        int columns = getResources().getInteger(R.integer.qs_panel_default_columns);
        for (String spec : getResources().getString(R.string.quick_settings_tiles_default).split(",")) {
            Tile tile;
            switch (spec) {
                case "wifi":
                    tile = new Tile(QsToggles.TILE_WIFI, R.drawable.ic_wifi_four, "wifi");
                    tile.setOnLongClickListener(v -> launch(collapse, "android.net.wifi.PICK_WIFI_NETWORK", Settings.ACTION_WIFI_SETTINGS));
                    break;
                case "bt":
                    tile = new Tile(QsToggles.TILE_BLUETOOTH, R.drawable.ic_bluetooth, "bluetooth");
                    tile.setOnLongClickListener(v -> launch(collapse, Settings.ACTION_BLUETOOTH_SETTINGS, null));
                    break;
                case "flashlight":
                    tile = new Tile(QsToggles.TILE_FLASHLIGHT, R.drawable.ic_quick_flashlight, null);
                    break;
                case "ringMode":
                    tile = new Tile(RING, R.drawable.ic_system_volume, "vibration");
                    tile.setOnLongClickListener(v -> launch(collapse,
                            "android.settings.REMINDMODE_SETTINGS", Settings.ACTION_SOUND_SETTINGS));
                    break;
                case "powerSave":
                    tile = new Tile(POWER_SAVE, R.drawable.ic_battery_11, "power_save");
                    tile.setOnLongClickListener(v -> launch(collapse, POWER_SETTINGS, Settings.ACTION_BATTERY_SAVER_SETTINGS));
                    break;
                case "screenRecord":
                    tile = new Tile(QsToggles.TILE_SCREEN_RECORD, R.drawable.ic_quick_screen_record, null);
                    tile.setOnLongClickListener(view -> {
                        mToggles.showRecordingAudioOptions(view);
                        return true;
                    });
                    break;
                case "airplane":
                    tile = new Tile(QsToggles.TILE_AIRPLANE, R.drawable.ic_qs_airplane_mode, null);
                    break;
                default:
                    continue;
            }
            tile.setOnClickListener(view -> {
                if (tile.index == QsToggles.TILE_SCREEN_RECORD) {
                    if (mToggles.onScreenRecordTap()) collapse.run();
                    return;
                }
                mToggles.cancelScreenRecordTap();
                if (tile.index == RING) cycleRinger();
                else if (tile.index == POWER_SAVE) togglePowerSave(collapse);
                else {
                    mToggles.toggle(tile.index);
                    if (tile.index == QsToggles.TILE_FLASHLIGHT) collapse.run();
                }
                tile.refresh();
            });
            int position = mTiles.size();
            mTiles.add(tile);
            if (position < columns * 2) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(width, height);
                lp.setMarginStart(margin);
                (position < columns ? first : second).addView(tile, lp);
            } else {
                rest.addView(tile, new ViewGroup.LayoutParams(width, height));
            }
        }
        View arrow = ((ViewGroup) getChildAt(0)).getChildAt(((ViewGroup) getChildAt(0)).getChildCount() - 1);
        arrow.setContentDescription("\u6536\u8d77");
        arrow.setOnClickListener(view -> collapse.run());
    }

    private void refreshSpecialTiles() {
        for (Tile tile : mTiles) if (tile.index == RING || tile.index == POWER_SAVE) tile.refresh();
    }

    private int ringerMode() {
        if (mAudio == null) return 2;
        int mode = mAudio.getRingerMode();
        if (mode == AudioManager.RINGER_MODE_SILENT) return 0;
        if (mode == AudioManager.RINGER_MODE_VIBRATE) return 1;
        return Settings.System.getInt(mResolver, VIBRATE_WHEN_RINGING, 1) == 1 ? 3 : 2;
    }

    private void cycleRinger() {
        if (mAudio == null) return;
        int mode = (ringerMode() + 1) % 4;
        if (mode == 0 && !mSplitVolume) mode = 1;
        try {
            mAudio.setRingerMode(mode == 0 ? AudioManager.RINGER_MODE_SILENT
                    : mode == 1 ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_NORMAL);
            if (mode >= 2) Settings.System.putInt(mResolver, VIBRATE_WHEN_RINGING, mode == 3 ? 1 : 0);
            int[] labels = {R.string.volume_slient, R.string.remind_mode_vibrate,
                    R.string.remind_mode_ring, R.string.remind_mode_vibrate_ring};
            showToast(getContext().getText(labels[mode]));
        } catch (RuntimeException ignored) { }
    }

    private boolean isPowerSave() {
        try {
            return (boolean) Class.forName("android.os.SystemProperties")
                    .getMethod("getBoolean", String.class, boolean.class)
                    .invoke(null, LONG_ENDURANCE, false);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private void togglePowerSave(Runnable collapse) {
        boolean enabled = !isPowerSave();
        BatteryManager battery = (BatteryManager) mApp.getSystemService(Context.BATTERY_SERVICE);
        int charge = battery == null ? -1 : battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (!enabled && (charge < 0 || charge > 10)) {
            setPowerSave(false, collapse);
            return;
        }
        if (mPowerDialog != null) return;
        AlertDialog dialog = new AlertDialog.Builder(getContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(enabled ? R.string.watch_long_battery : R.string.low_power)
                .setMessage(enabled ? R.string.watch_long_battery_tip : R.string.low_power_tip)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(enabled ? R.string.open : android.R.string.ok,
                        (d, which) -> setPowerSave(enabled, collapse))
                .create();
        if (dialog.getWindow() == null) return;
        dialog.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        dialog.setOnDismissListener(d -> mPowerDialog = null);
        try {
            dialog.show();
            mPowerDialog = dialog;
        } catch (RuntimeException ignored) {
            launch(collapse, POWER_SETTINGS, Settings.ACTION_BATTERY_SAVER_SETTINGS);
        }
    }

    private void setPowerSave(boolean enabled, Runnable collapse) {
        Handler handler = new Handler(Looper.getMainLooper());
        class Request implements ServiceConnection {
            private final Runnable mTimeout = () -> finish(false);
            private boolean mFinished;

            boolean start() {
                if (!mApp.bindService(new Intent(LAUNCHER_PROXY).setPackage(LAUNCHER),
                        this, Context.BIND_AUTO_CREATE)) return false;
                handler.postDelayed(mTimeout, 3000L);
                return true;
            }

            private void finish(boolean applied) {
                if (mFinished) return;
                mFinished = true;
                handler.removeCallbacks(mTimeout);
                mApp.unbindService(this);
                if (!mActive) return;
                if (applied) collapse.run();
                else launch(collapse, POWER_SETTINGS, Settings.ACTION_BATTERY_SAVER_SETTINGS);
            }

            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                new Thread(() -> {
                    boolean applied = false;
                    Parcel data = Parcel.obtain(), reply = Parcel.obtain();
                    try {
                        // ILauncherProxyInterface.setWatchToWatchPowerSaveMode(boolean).
                        data.writeInterfaceToken("com.android.systemui.ILauncherProxyInterface");
                        data.writeInt(enabled ? 1 : 0);
                        if (binder.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0)) {
                            reply.readException();
                            applied = (reply.readInt() != 0) == enabled;
                        }
                    } catch (RemoteException | RuntimeException ignored) {
                    } finally {
                        data.recycle();
                        reply.recycle();
                    }
                    boolean accepted = applied;
                    handler.post(() -> finish(accepted));
                }, "stock-endurance").start();
            }

            @Override public void onServiceDisconnected(ComponentName name) { finish(false); }
            @Override public void onNullBinding(ComponentName name) { finish(false); }
        }
        try {
            if (new Request().start()) return;
        } catch (RuntimeException ignored) { }
        launch(collapse, POWER_SETTINGS, Settings.ACTION_BATTERY_SAVER_SETTINGS);
    }

    private boolean launch(Runnable collapse, String action, String fallback) {
        for (String candidate : new String[]{action, fallback}) {
            if (candidate == null) continue;
            try {
                getContext().startActivity(new Intent(candidate).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                collapse.run();
                return true;
            } catch (RuntimeException ignored) { }
        }
        return false;
    }

    private final class Tile extends ImageView {
        final int index;
        final int icon;
        final String animation;
        private String mCurrentAsset;
        private LottieDrawable mDrawable;
        private int mState = -1;
        private long mLastClick = -400L;

        Tile(int index, int icon, String animation) {
            super(StockQuickSettings.this.getContext());
            this.index = index;
            this.icon = icon;
            this.animation = animation;
            setImageResource(icon);
            setScaleType(ScaleType.FIT_CENTER);
            setContentDescription(index == RING ? "\u94c3\u58f0\u6a21\u5f0f"
                    : index == POWER_SAVE ? getContext().getText(R.string.dialog_longbattery)
                    : QsToggles.label(index));
            setBackgroundResource(R.drawable.setting_func_disable_bg);
        }

        void refresh() {
            int state = index == RING ? ringerMode() : index == POWER_SAVE
                    ? (isPowerSave() ? 1 : 0)
                    : (mToggles.isOn(index) ? 1 : 0);
            if (state == mState) return;
            boolean animate = mState != -1;
            mState = state;
            setBackgroundResource(index == RING || state == 0 ? R.drawable.setting_func_disable_bg
                    : index == POWER_SAVE ? R.drawable.setting_func_enable_bg_green
                    : R.drawable.setting_func_enable_bg);
            if (animation == null) return;
            String name = index == RING
                    ? new String[]{"silence", "vibration", "bell", "bell_vibration"}[state]
                    : animation;
            if (name.equals(mCurrentAsset) && mDrawable != null) {
                showFrame(mDrawable, state, animate);
                return;
            }
            mCurrentAsset = name;
            LottieCompositionFactory.fromAsset(mApp, "pull_up_setting/" + name + ".json", null)
                    .addListener(composition -> {
                        if (!mActive || !name.equals(mCurrentAsset)) return;
                        if (mDrawable != null) mDrawable.cancelAnimation();
                        mDrawable = new LottieDrawable();
                        mDrawable.setComposition(composition);
                        setImageDrawable(mDrawable);
                        showFrame(mDrawable, mState, mActive && animate);
                    }).addFailureListener(error -> {
                        android.util.Log.w("StockQuickSettings", "Unable to load " + name, error);
                        if (name.equals(mCurrentAsset)) {
                            mDrawable = null;
                            setImageResource(icon);
                        }
                    });
        }

        private void showFrame(LottieDrawable drawable, int state, boolean animate) {
            drawable.cancelAnimation();
            drawable.setMaxProgress(index == QsToggles.TILE_BLUETOOTH && state == 1 ? .9f : 1f);
            if (animate && (state != 0 || index == RING)) {
                drawable.setProgress(0f);
                drawable.playAnimation();
            } else {
                drawable.setProgress(index == POWER_SAVE ? 0f
                        : index == QsToggles.TILE_BLUETOOTH && state == 1 ? .9f : 1f);
            }
        }

        void releaseAnimation() {
            if (animation == null) return;
            mCurrentAsset = null;
            mState = -1;
            if (mDrawable != null) {
                mDrawable.cancelAnimation();
                mDrawable = null;
                setImageResource(icon);
            }
        }

        @Override public boolean performClick() {
            if (index == QsToggles.TILE_SCREEN_RECORD) return super.performClick();
            long now = SystemClock.uptimeMillis();
            if (now - mLastClick < 400L) return true;
            mLastClick = now;
            return super.performClick();
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    animate().scaleX(.8f).scaleY(.8f).setDuration(100).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    break;
            }
            return super.dispatchTouchEvent(event);
        }
    }

    private static final class StockBrightness {
        private final ContentResolver mResolver;
        private final DisplayManager mDisplay;
        private final float mMin, mMax;
        private Method mTemporary;
        private boolean mPreviewing;

        StockBrightness(Context context) {
            mResolver = context.getContentResolver();
            mDisplay = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            float min = 0f;
            if (usesFloat()) {
                try {
                    PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                    min = (float) PowerManager.class.getMethod("getBrightnessConstraint", int.class)
                            .invoke(power, 0);
                } catch (ReflectiveOperationException | RuntimeException ignored) { }
                try {
                    mTemporary = DisplayManager.class.getMethod("setTemporaryBrightness", float.class);
                } catch (ReflectiveOperationException | RuntimeException ignored) { }
            }
            float max = Settings.System.getFloat(mResolver, "config_screen_brightness_float_max", 1f);
            mMax = Float.isFinite(max) && max > 0f ? Math.min(1f, max) : 1f;
            mMin = min >= 0f && min < mMax ? min : 0f;
        }

        boolean usesFloat() { return Build.VERSION.SDK_INT >= 30; }

        int get() {
            if (usesFloat()) {
                float value = Settings.System.getFloat(mResolver, BRIGHTNESS_FLOAT, Float.NaN);
                if (Float.isFinite(value)) {
                    return Math.max(0, Math.min(100, Math.round(100f * (value - mMin) / (mMax - mMin))));
                }
            }
            return Math.round(100f * Settings.System.getInt(mResolver, BRIGHTNESS_LEVEL, 128) / 255f);
        }

        private float floatLevel(int value) {
            // Do not send the vendor's brightness-off sentinel when the slider reaches zero.
            return Math.max(mMax / 255f, mMin + (mMax - mMin) * value / 100f);
        }

        void preview(int value) {
            if (mDisplay == null || mTemporary == null) return;
            try {
                mTemporary.invoke(mDisplay, floatLevel(value));
                mPreviewing = true;
            } catch (ReflectiveOperationException | RuntimeException ignored) { mTemporary = null; }
        }

        void commit(int value) {
            try {
                if (!usesFloat() || !Settings.System.putFloat(mResolver, BRIGHTNESS_FLOAT, floatLevel(value))) {
                    Settings.System.putInt(mResolver, BRIGHTNESS_LEVEL, Math.max(1, Math.round(value * 2.55f)));
                }
            } catch (RuntimeException ignored) {
            } finally {
                clearPreview();
            }
        }

        void clearPreview() {
            if (!mPreviewing) return;
            mPreviewing = false;
            if (mTemporary == null) return;
            try {
                mTemporary.invoke(mDisplay, Float.NaN);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
    }

    private static final class TileGrid extends ViewGroup {
        private final int mWidth, mHeight, mGap, mColumns;

        TileGrid(Context context, AttributeSet attrs) {
            super(context, attrs);
            mWidth = getResources().getDimensionPixelSize(R.dimen.tile_grid_layout_default_cell_width);
            mHeight = getResources().getDimensionPixelSize(R.dimen.tile_grid_layout_default_cell_height);
            mGap = getResources().getDimensionPixelSize(R.dimen.tile_grid_layout_default_cell_margin);
            mColumns = getResources().getInteger(R.integer.qs_panel_default_columns);
        }

        @Override protected void onMeasure(int width, int height) {
            int count = getChildCount();
            for (int i = 0; i < count; i++) getChildAt(i).measure(
                    MeasureSpec.makeMeasureSpec(mWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(mHeight, MeasureSpec.EXACTLY));
            setMeasuredDimension(MeasureSpec.getSize(width), (mHeight + mGap) * ((count + mColumns - 1) / mColumns));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            for (int i = 0; i < getChildCount(); i++) {
                int x = mGap + (i % mColumns) * (mWidth + mGap);
                int y = mGap + (i / mColumns) * (mHeight + mGap);
                getChildAt(i).layout(x, y, x + mWidth, y + mHeight);
            }
        }
    }

    private static final class Slider extends SeekBar {
        private final int mSlop;
        private IntConsumer mOnChange;
        private IntConsumer mOnFinish;
        private Runnable mOnCancel;
        private View mIcon;
        private float mX, mY;
        private int mInitial;
        private boolean mDrag, mIgnored, mHeld, mIconDown;
        private final Runnable mHold = () -> {
            if (!mDrag && !mIgnored) {
                mHeld = mIconDown ? mIcon.performLongClick() : performLongClick();
            }
        };

        Slider(Context context, AttributeSet attrs) {
            super(context, attrs);
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setPadding(0, 0, 0, 0);
            setProgressTintList(null);
            setProgressBackgroundTintList(null);
            setThumbTintList(null);
            setSplitTrack(false);
            setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser && mOnFinish != null) mOnFinish.accept(progress);
                }
            });
        }

        void setChangeListener(IntConsumer changed) { mOnChange = changed; }
        void setFinishListener(IntConsumer finished) { mOnFinish = finished; }
        void setCancelListener(Runnable canceled) { mOnCancel = canceled; }
        void setIcon(View view) { mIcon = view; }
        boolean isDragging() { return mDrag; }

        void sync(int min, int max, int value) {
            if (mDrag) return;
            if (getMax() != max) setMax(max);
            if (getMin() != min) setMin(min);
            if (getProgress() != value) setProgress(value);
        }

        private boolean hitsIcon(MotionEvent event) {
            return mIcon != null && event.getX() >= mIcon.getLeft() && event.getX() < mIcon.getRight()
                    && event.getY() >= mIcon.getTop() && event.getY() < mIcon.getBottom();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mX = event.getX();
                    mY = event.getY();
                    mInitial = getProgress();
                    mDrag = mIgnored = mHeld = false;
                    mIconDown = hitsIcon(event);
                    if (mIconDown || isLongClickable()) postDelayed(mHold, 1000L);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (mHeld || mIgnored) return true;
                    float dx = event.getX() - mX, dy = event.getY() - mY;
                    if (!mDrag && Math.max(Math.abs(dx), Math.abs(dy)) >= mSlop) {
                        removeCallbacks(mHold);
                        if (Math.abs(dy) * 2f > Math.abs(dx)) {
                            mIgnored = true;
                            return true;
                        }
                        mDrag = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (mDrag) {
                        int next = Math.max(getMin(), Math.min(getMax(), mInitial
                                + Math.round(dx * (getMax() - getMin()) / Math.max(1, getWidth()))));
                        if (next != getProgress()) {
                            setProgress(next);
                            if (mOnChange != null) mOnChange.accept(next);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    boolean dragged = mDrag;
                    boolean click = !mHeld && !dragged && !mIgnored && mIconDown && hitsIcon(event);
                    resetGesture();
                    if (click) {
                        mIcon.performClick();
                    } else if (dragged) {
                        if (getProgress() != mInitial && mOnFinish != null) mOnFinish.accept(getProgress());
                        else if (mOnCancel != null) mOnCancel.run();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:
                    cancelGesture();
                    return true;
                default:
                    return true;
            }
        }

        private void resetGesture() {
            removeCallbacks(mHold);
            if (mDrag && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            mDrag = false;
            mIgnored = true;
        }

        void cancelGesture() {
            boolean dragged = mDrag;
            resetGesture();
            if (dragged && mOnCancel != null) mOnCancel.run();
        }

        @Override protected void onDetachedFromWindow() {
            cancelGesture();
            super.onDetachedFromWindow();
        }
    }
}
