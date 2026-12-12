package com.android.systemui.qs;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

/**
 * Compact card style quick settings page.
 *
 * This view deliberately owns only its visible controls.  It does not keep
 * observers or polling jobs alive while the QS page is closed; the host calls
 * {@link #setActive(boolean)} when the page is opened or closed.
 */
final class CardQuickSettings extends LinearLayout {
    private static final int TILE_RINGER = -100;
    private static final int BASE_WIDTH = 320;
    // Material 3 dark-scheme tonal surfaces.  Keeping these opaque enough to
    // read over the host blur also prevents the card edges from becoming a
    // hard rectangular seam on the watch panel.
    private static final int COLOR_TEXT = 0xffeeeaf2;
    private static final int COLOR_MUTED = 0xffc8c1cc;
    private static final int COLOR_SURFACE = 0xff302e35;
    private static final int COLOR_SURFACE_PRESSED = 0xff403d46;
    private static final int COLOR_ON_TONE = 0xff282331;
    private static final int COLOR_ON_TONE_MUTED = 0xff51485b;
    private static final int TONE_LAVENDER = 0xffdfc5ff;
    private static final int TONE_GREEN = 0xffb9efc7;
    private static final int TONE_BLUE = 0xffc5d4ff;
    private static final int TONE_ORANGE = 0xffffd0a5;

    private final Context mContext;
    private final Runnable mOpenSettings;
    private final Runnable mCollapse;
    private final QsToggles mToggles;
    private final BrightnessController mBrightness;
    private final VolumeController mVolume;
    private final CardView[] mCards = new CardView[4];
    private final RangeView mBrightnessBar;
    private final RangeView mVolumeBar;
    private final ShortcutView[] mShortcuts = new ShortcutView[10];
    private final ShortcutStrip mShortcutStrip;
    private final float mScale;
    private final AudioManager mAudio;
    private boolean mActive;
    private boolean mRingerRegistered;
    private final BroadcastReceiver mRingerChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (mActive) refreshCard(mCards[3]);
        }
    };

    CardQuickSettings(Context context, Runnable openSettings, Runnable collapse) {
        super(context);
        mContext = context;
        mOpenSettings = openSettings == null ? () -> { } : openSettings;
        mCollapse = collapse == null ? () -> { } : collapse;
        mScale = Math.max(0.8f, context.getResources().getDisplayMetrics().widthPixels
                / (float) BASE_WIDTH);
        mAudio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        mToggles = new QsToggles(context);
        mBrightness = new BrightnessController(context);
        mVolume = new VolumeController(context);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setPadding(px(10), px(20), px(10), px(24));
        setClipChildren(false);

        LinearLayout controls = row();
        controls.setOrientation(VERTICAL);
        mBrightnessBar = new RangeView(context, "亮度", true);
        mVolumeBar = new RangeView(context, "音量", false);
        controls.addView(mBrightnessBar, new LayoutParams(LayoutParams.MATCH_PARENT, px(44)));
        LayoutParams volumeLp = new LayoutParams(LayoutParams.MATCH_PARENT, px(44));
        volumeLp.topMargin = px(10);
        controls.addView(mVolumeBar, volumeLp);
        LayoutParams controlLp = new LayoutParams(LayoutParams.MATCH_PARENT, px(98));
        controlLp.bottomMargin = px(16);
        addView(controls, controlLp);
        mBrightnessBar.setOnValueChanged(value -> mBrightness.setBrightness(value));
        mVolumeBar.setOnValueChanged(value -> mVolume.setVolume(value));

        LinearLayout grid = row();
        grid.setOrientation(VERTICAL);
        CardView wifi = new CardView(context, QsToggles.TILE_WIFI, "Wi-Fi", "未连接", TONE_GREEN);
        CardView mobile = new CardView(context, QsToggles.TILE_MOBILE_DATA, "移动数据", "未连接", TONE_BLUE);
        CardView bluetooth = new CardView(context, QsToggles.TILE_BLUETOOTH, "蓝牙", "未连接", TONE_LAVENDER);
        CardView ringer = new CardView(context, TILE_RINGER, "铃声", "静音", TONE_ORANGE);
        mCards[0] = wifi;
        mCards[1] = mobile;
        mCards[2] = bluetooth;
        mCards[3] = ringer;
        LinearLayout top = row();
        LinearLayout bottom = row();
        top.addView(wifi, weightParams(0, 1f));
        top.addView(mobile, weightParams(0, 1f));
        bottom.addView(bluetooth, weightParams(0, 1f));
        bottom.addView(ringer, weightParams(0, 1f));
        grid.addView(top, new LayoutParams(LayoutParams.MATCH_PARENT, px(82)));
        LayoutParams bottomLp = new LayoutParams(LayoutParams.MATCH_PARENT, px(82));
        bottomLp.topMargin = px(10);
        grid.addView(bottom, bottomLp);
        LayoutParams gridLp = new LayoutParams(LayoutParams.MATCH_PARENT, px(174));
        gridLp.bottomMargin = px(16);
        addView(grid, gridLp);

        LinearLayout shortcutRow = row();
        int[] shortcutTiles = {QsToggles.TILE_EYE_COMFORT, QsToggles.TILE_SCREEN_RECORD,
                QsToggles.TILE_FLASHLIGHT, QsToggles.TILE_KEEP_AWAKE, -101,
                QsToggles.TILE_HOTSPOT, QsToggles.TILE_AIRPLANE, QsToggles.TILE_DND,
                QsToggles.TILE_ROTATION, QsToggles.TILE_MULTI_TOUCH};
        String[] shortcutLabels = {"护眼", "录屏", "手电筒", "常亮", "设置",
                "热点", "飞行", "勿扰", "旋转", "多点触控"};
        for (int i = 0; i < shortcutTiles.length; i++) {
            ShortcutView shortcut = new ShortcutView(context, shortcutTiles[i], shortcutLabels[i]);
            mShortcuts[i] = shortcut;
            shortcutRow.addView(shortcut, new LayoutParams(px(60), LayoutParams.MATCH_PARENT));
            bindShortcut(shortcut);
        }
        mShortcutStrip = new ShortcutStrip(context);
        mShortcutStrip.addView(shortcutRow, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        addView(mShortcutStrip, new LayoutParams(LayoutParams.MATCH_PARENT, px(68)));
        bindCards();
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LayoutParams weightParams(int width, float weight) {
        LayoutParams lp = new LayoutParams(width, LayoutParams.MATCH_PARENT, weight);
        lp.setMarginStart(px(2));
        lp.setMarginEnd(px(2));
        return lp;
    }

    private int px(float value) {
        return Math.round(value * mScale);
    }

    private float fs(float value) {
        // Text sizes are supplied in physical pixels so 320px and 416px watch
        // panels keep the same visual proportions regardless of density.
        return value * mScale;
    }

    private void bindCards() {
        for (CardView card : mCards) {
            card.setOnClickListener(v -> {
                mToggles.cancelScreenRecordTap();
                if (card.mTile == TILE_RINGER) {
                    cycleRinger();
                } else {
                    mToggles.toggle(card.mTile);
                }
                refreshCard(card);
            });
        }
        mCards[0].setOnLongClickListener(v -> {
            launch(Settings.ACTION_WIFI_SETTINGS);
            return true;
        });
        mCards[2].setOnLongClickListener(v -> {
            launch(Settings.ACTION_BLUETOOTH_SETTINGS);
            return true;
        });
    }

    private void bindShortcut(ShortcutView shortcut) {
        shortcut.setOnClickListener(v -> {
            int tile = shortcut.mTile;
            if (tile == -101) {
                mToggles.cancelScreenRecordTap();
                mOpenSettings.run();
                return;
            }
            if (tile == QsToggles.TILE_SCREEN_RECORD) {
                if (mToggles.onScreenRecordTap()) mCollapse.run();
                return;
            }
            mToggles.cancelScreenRecordTap();
            mToggles.toggle(tile);
            refreshShortcut(shortcut);
            if (tile == QsToggles.TILE_FLASHLIGHT) mCollapse.run();
        });
        if (shortcut.mTile == QsToggles.TILE_SCREEN_RECORD) {
            shortcut.setOnLongClickListener(v -> {
                mToggles.showRecordingAudioOptions(v);
                return true;
            });
        }
    }

    private void launch(String action) {
        try {
            mContext.startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            mCollapse.run();
        } catch (RuntimeException ignored) { }
    }

    private void cycleRinger() {
        if (mAudio == null) return;
        int mode = mAudio.getRingerMode();
        int next = mode == AudioManager.RINGER_MODE_NORMAL
                ? AudioManager.RINGER_MODE_VIBRATE
                : mode == AudioManager.RINGER_MODE_VIBRATE
                ? AudioManager.RINGER_MODE_SILENT : AudioManager.RINGER_MODE_NORMAL;
        try {
            mAudio.setRingerMode(next);
            refreshCard(mCards[3]);
        } catch (RuntimeException ignored) { }
    }

    void setActive(boolean active) {
        if (mActive == active) return;
        mActive = active;
        if (active) {
            mToggles.setListener((index, on) -> {
                for (CardView card : mCards) if (card.mTile == index) refreshCard(card);
                if (index == QsToggles.TILE_DND) refreshCard(mCards[3]);
                for (ShortcutView shortcut : mShortcuts) if (shortcut.mTile == index) refreshShortcut(shortcut);
            });
            mToggles.register();
            mBrightness.register((value, max) -> mBrightnessBar.sync(value, max));
            mVolume.register((value, max) -> mVolumeBar.sync(value, max));
            try {
                mContext.getApplicationContext().registerReceiver(mRingerChanges,
                        new IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION));
                mRingerRegistered = true;
            } catch (RuntimeException ignored) { }
            refreshAll();
        } else {
            mShortcutStrip.cancelGesture();
            mBrightnessBar.cancelGesture();
            mVolumeBar.cancelGesture();
            mToggles.setListener(null);
            mToggles.unregister();
            mBrightness.unregister();
            mVolume.unregister();
            if (mRingerRegistered) {
                mRingerRegistered = false;
                try { mContext.getApplicationContext().unregisterReceiver(mRingerChanges); }
                catch (RuntimeException ignored) { }
            }
        }
    }

    private void refreshAll() {
        mBrightnessBar.sync(mBrightness.getBrightness(), mBrightness.getMax());
        mVolumeBar.sync(mVolume.getVolume(), mVolume.getMax());
        for (CardView card : mCards) refreshCard(card);
        for (ShortcutView shortcut : mShortcuts) refreshShortcut(shortcut);
    }

    private void refreshCard(CardView card) {
        boolean on = card.mTile == TILE_RINGER ? ringerOn() : mToggles.isOn(card.mTile);
        String secondary;
        if (card.mTile == QsToggles.TILE_WIFI) secondary = wifiName(on);
        else if (card.mTile == QsToggles.TILE_MOBILE_DATA) secondary = on ? "已开启" : "已关闭";
        else if (card.mTile == QsToggles.TILE_BLUETOOTH) secondary = on ? "已开启" : "未连接";
        else secondary = ringerText();
        card.setState(on, secondary);
    }

    private void refreshShortcut(ShortcutView shortcut) {
        if (shortcut.mTile >= 0) shortcut.setState(mToggles.isOn(shortcut.mTile));
    }

    private boolean ringerOn() {
        return mAudio != null && mAudio.getRingerMode() != AudioManager.RINGER_MODE_SILENT;
    }

    private String ringerText() {
        if (mAudio == null) return "静音";
        switch (mAudio.getRingerMode()) {
            case AudioManager.RINGER_MODE_VIBRATE: return "振动";
            case AudioManager.RINGER_MODE_SILENT: return "静音";
            default: return "响铃";
        }
    }

    private String wifiName(boolean on) {
        if (!on) return "未连接";
        try {
            WifiManager wm = (WifiManager) mContext.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wm == null ? null : wm.getConnectionInfo();
            String ssid = info == null ? null : info.getSSID();
            if (TextUtils.isEmpty(ssid) || "<unknown ssid>".equals(ssid)) return "已开启";
            return ssid.replace("\"", "");
        } catch (RuntimeException ignored) {
            return "已开启";
        }
    }

    @Override protected void onDetachedFromWindow() {
        setActive(false);
        super.onDetachedFromWindow();
    }

    private final class RangeView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mTrack = new RectF();
        private final String mLabel;
        private final boolean mBrightnessIcon;
        private final int mSlop;
        private int mMax = 100;
        private int mValue;
        private float mDownX;
        private float mDownY;
        private boolean mDragging;
        private boolean mIgnored;
        private OnValueChanged mListener;

        RangeView(Context context, String label, boolean brightness) {
            super(context);
            mLabel = label;
            mBrightnessIcon = brightness;
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setFocusable(true);
            setContentDescription(label);
        }

        void setOnValueChanged(OnValueChanged listener) { mListener = listener; }
        void sync(int value, int max) {
            mMax = Math.max(1, max);
            mValue = Math.max(0, Math.min(mMax, value));
            setContentDescription(mLabel + " " + Math.round(mValue * 100f / mMax) + "%");
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(COLOR_SURFACE);
            float radius = getHeight() * .5f;
            canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, mPaint);
            float left = px(23), right = getWidth() - px(19);
            float cy = getHeight() * .5f;
            float end = left + (right - left) * mValue / (float) mMax;
            mPaint.setColor(mBrightnessIcon ? TONE_LAVENDER : TONE_GREEN);
            // A filled pill, rather than a narrow legacy SeekBar track.
            mTrack.set(0, 0, Math.max(getHeight(), end + px(18)), getHeight());
            canvas.drawRoundRect(mTrack, radius, radius, mPaint);
            mPaint.setColor(COLOR_TEXT);
            drawRangeIcon(canvas, px(19), cy);
            mPaint.setTextSize(fs(11));
            mPaint.setTypeface(Typeface.DEFAULT_BOLD);
            canvas.drawText(mLabel, px(36), cy + fs(4), mPaint);
            canvas.save();
            canvas.clipRect(0, 0, mTrack.right, getHeight());
            mPaint.setColor(COLOR_ON_TONE);
            drawRangeIcon(canvas, px(19), cy);
            canvas.drawText(mLabel, px(36), cy + fs(4), mPaint);
            canvas.restore();
            mPaint.setTextAlign(Paint.Align.RIGHT);
            mPaint.setTypeface(Typeface.DEFAULT);
            mPaint.setTextSize(fs(10));
            mPaint.setColor(end > getWidth() - px(48) ? COLOR_ON_TONE : COLOR_TEXT);
            canvas.drawText(Math.round(mValue * 100f / mMax) + "%", getWidth() - px(14), cy + fs(3.5f), mPaint);
            mPaint.setTextAlign(Paint.Align.LEFT);
            if (end > px(74)) {
                mPaint.setColor(COLOR_ON_TONE);
                canvas.drawRoundRect(end - px(1.5f), px(9), end + px(1.5f), getHeight() - px(9),
                        px(1.5f), px(1.5f), mPaint);
            }
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mToggles.cancelScreenRecordTap();
                    mDownX = event.getX();
                    mDownY = event.getY();
                    mDragging = false;
                    mIgnored = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getX() - mDownX;
                    float dy = event.getY() - mDownY;
                    if (mIgnored) return true;
                    if (!mDragging && Math.max(Math.abs(dx), Math.abs(dy)) >= mSlop) {
                        if (Math.abs(dy) * 1.3f > Math.abs(dx)) {
                            mIgnored = true;
                            return true;
                        }
                        mDragging = true;
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (mDragging) updateAt(event.getX());
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!mIgnored && !mDragging) updateAt(event.getX());
                    if (!mIgnored) performClick();
                    cancelGesture();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:
                    cancelGesture();
                    return true;
                default: return true;
            }
        }
        @Override public boolean performClick() { super.performClick(); return true; }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.SeekBar");
            info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, mMax, mValue));
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                int step = Math.max(1, mMax / 20);
                int value = Math.max(0, Math.min(mMax, mValue
                        + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? step : -step)));
                if (value != mValue) {
                    mValue = value;
                    setContentDescription(mLabel + " " + Math.round(mValue * 100f / mMax) + "%");
                    if (mListener != null) mListener.onValueChanged(value);
                    invalidate();
                    return true;
                }
            }
            return super.performAccessibilityAction(action, arguments);
        }
        void cancelGesture() {
            if (mDragging && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            mDragging = false;
            mIgnored = true;
        }
        private void drawRangeIcon(Canvas canvas, float x, float y) {
            mPaint.setStrokeWidth(Math.max(1f, px(1.3f)));
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStyle(Paint.Style.STROKE);
            float r = px(4);
            if (mBrightnessIcon) {
                canvas.drawCircle(x, y, r, mPaint);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    canvas.drawLine(x + (float)Math.cos(a) * r * 1.5f, y + (float)Math.sin(a) * r * 1.5f,
                            x + (float)Math.cos(a) * r * 2f, y + (float)Math.sin(a) * r * 2f, mPaint);
                }
            } else {
                canvas.drawLine(x - r, y - r * .4f, x - r, y + r * .4f, mPaint);
                canvas.drawLine(x - r, y - r * .4f, x, y - r * .4f, mPaint);
                canvas.drawLine(x - r, y + r * .4f, x, y + r * .4f, mPaint);
                canvas.drawLine(x, y - r * .4f, x + r, y - r * 1.2f, mPaint);
                canvas.drawLine(x + r, y - r * 1.2f, x + r, y + r * 1.2f, mPaint);
                canvas.drawLine(x + r, y + r * 1.2f, x, y + r * .4f, mPaint);
            }
            mPaint.setStyle(Paint.Style.FILL);
        }
        private void updateAt(float x) {
            float left = px(23), right = getWidth() - px(19);
            float fraction = right <= left ? 0f : (x - left) / (right - left);
            int value = Math.round(Math.max(0f, Math.min(1f, fraction)) * mMax);
            if (value != mValue) {
                mValue = value;
                setContentDescription(mLabel + " " + Math.round(mValue * 100f / mMax) + "%");
                invalidate();
                if (mListener != null) mListener.onValueChanged(value);
            }
        }
    }

    private interface OnValueChanged { void onValueChanged(int value); }

    /** Locks only horizontal drags; vertical motion belongs to the outer page. */
    private final class ShortcutStrip extends HorizontalScrollView {
        private final int mSlop;
        private float mDownX, mDownY;
        private int mDirection;

        ShortcutStrip(Context context) {
            super(context);
            mSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setHorizontalScrollBarEnabled(true);
            setVerticalScrollBarEnabled(false);
            setScrollbarFadingEnabled(true);
            setFillViewport(true);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setContentDescription("快捷功能，左右滑动查看更多");
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mDownX = event.getX();
                mDownY = event.getY();
                mDirection = 0;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            } else if (action == MotionEvent.ACTION_MOVE && mDirection == 0) {
                float dx = Math.abs(event.getX() - mDownX);
                float dy = Math.abs(event.getY() - mDownY);
                if (Math.max(dx, dy) > mSlop) {
                    mDirection = dx > dy ? 1 : 2;
                    if (mDirection == 1) {
                        mToggles.cancelScreenRecordTap();
                        android.view.ViewParent page = getParent();
                        while (page != null && !(page instanceof QsOutCanScrollView)) {
                            page = page.getParent();
                        }
                        if (page instanceof QsOutCanScrollView) {
                            ((QsOutCanScrollView) page).keepShortcutGestureInPage();
                        }
                    }
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(mDirection == 1);
                    }
                }
            }
            boolean handled = super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                cancelGesture();
            }
            return handled;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (mDirection == 2) return false;
            return super.onInterceptTouchEvent(event);
        }

        void cancelGesture() {
            mDirection = 0;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
    }

    private final class CardView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mBounds = new RectF();
        private final Path mVolumePath = new Path();
        private final int mTile;
        private final String mTitle;
        private final int mAccent;
        private String mSecondary;
        private boolean mOn;
        CardView(Context context, int tile, String title, String secondary, int accent) {
            super(context);
            mTile = tile;
            mTitle = title;
            mSecondary = secondary;
            mAccent = accent;
            setPadding(px(8), px(5), px(5), px(3));
            setFocusable(true);
            setContentDescription(title);
        }
        void setState(boolean on, String secondary) {
            mOn = on; mSecondary = secondary;
            setContentDescription(mTitle + "，" + secondary);
            invalidate();
        }
        @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.Switch");
            info.setCheckable(true);
            info.setChecked(mOn);
        }
        @Override protected void onDraw(Canvas canvas) {
            mBounds.set(0, 0, getWidth(), getHeight());
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(mOn ? mAccent : isPressed() ? COLOR_SURFACE_PRESSED : COLOR_SURFACE);
            canvas.drawRoundRect(mBounds, px(22), px(22), mPaint);
            if (mOn && isPressed()) {
                mPaint.setColor(0x17282331);
                canvas.drawRoundRect(mBounds, px(22), px(22), mPaint);
            }
            mPaint.setColor(mOn ? COLOR_ON_TONE : COLOR_TEXT);
            float iconX = px(21), iconY = getHeight() * .36f;
            if (mTile == TILE_RINGER) drawVolume(canvas, iconX, iconY, px(10));
            else if (!QsIcons.drawTile(canvas, mTile, iconX, iconY, px(18), mPaint)) drawFallbackIcon(canvas, iconX, iconY, px(10));
            mPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            mPaint.setTextSize(fs(13));
            drawFittedText(canvas, mTitle, px(39), getHeight() * .44f, getWidth() - px(50), mPaint);
            mPaint.setTypeface(Typeface.DEFAULT);
            mPaint.setColor(mOn ? COLOR_ON_TONE_MUTED : COLOR_MUTED);
            mPaint.setTextSize(fs(11));
            drawFittedText(canvas, mSecondary, px(14), getHeight() * .78f, getWidth() - px(28), mPaint);
        }
        private void drawVolume(Canvas c, float x, float y, float r) {
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(Math.max(1, px(1.5f)));
            Path p = mVolumePath;
            p.reset();
            p.moveTo(x - r, y - r * .3f); p.lineTo(x - r * .35f, y - r * .3f);
            p.lineTo(x + r * .4f, y - r); p.lineTo(x + r * .4f, y + r);
            p.lineTo(x - r * .35f, y + r * .3f); p.lineTo(x - r, y + r * .3f); p.close();
            c.drawPath(p, mPaint);
            c.drawArc(x - r * .25f, y - r * .7f, x + r * 1.1f, y + r * .7f, -52, 104, false, mPaint);
            mPaint.setStyle(Paint.Style.FILL);
        }
        private void drawFallbackIcon(Canvas c, float x, float y, float r) {
            mPaint.setStyle(Paint.Style.STROKE); mPaint.setStrokeWidth(px(1.5f));
            c.drawCircle(x, y, r, mPaint); mPaint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawFittedText(Canvas canvas, String text, float left, float baseline,
            float width, Paint paint) {
        if (width <= 0 || text == null) return;
        String shown = text;
        if (paint.measureText(text) > width) {
            String ellipsis = "…";
            int count = paint.breakText(text, true, Math.max(0, width - paint.measureText(ellipsis)), null);
            shown = text.substring(0, count) + ellipsis;
        }
        canvas.drawText(shown, left, baseline, paint);
    }

    private final class ShortcutView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mTile;
        private final String mLabel;
        private boolean mOn;
        ShortcutView(Context context, int tile, String label) {
            super(context); mTile = tile; mLabel = label; setFocusable(true);
            setContentDescription(label);
        }
        void setState(boolean on) {
            mOn = on;
            setContentDescription(mLabel + "，" + (on ? "已开启" : "已关闭"));
            invalidate();
        }
        @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(mTile == -101 ? "android.widget.Button" : "android.widget.Switch");
            if (mTile != -101) {
                info.setCheckable(true);
                info.setChecked(mOn);
            }
        }
        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() * .5f, cy = px(23);
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(mOn ? TONE_LAVENDER : isPressed() ? COLOR_SURFACE_PRESSED : COLOR_SURFACE);
            canvas.drawCircle(cx, cy, px(22), mPaint);
            if (mOn && isPressed()) {
                mPaint.setColor(0x17282331);
                canvas.drawCircle(cx, cy, px(22), mPaint);
            }
            mPaint.setColor(mOn ? COLOR_ON_TONE : COLOR_TEXT);
            if (mTile == -101) drawGear(canvas, cx, cy, px(9));
            else if (mTile == QsToggles.TILE_HOTSPOT) drawHotspot(canvas, cx, cy);
            else if (!QsIcons.drawTile(canvas, mTile, cx, cy, px(36), mPaint)) drawSimple(canvas, cx, cy);
            mPaint.setTextSize(fs(8)); mPaint.setTypeface(Typeface.DEFAULT);
            mPaint.setColor(COLOR_TEXT);
            float w = mPaint.measureText(mLabel);
            canvas.drawText(mLabel, cx - w * .5f, getHeight() - px(4), mPaint);
        }
        private void drawHotspot(Canvas canvas, float cx, float cy) {
            // Draw the radio rings directly: the legacy SVG arc parser can
            // deform the hotspot's relative elliptical-arc segments.
            mPaint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, px(2.3f), mPaint);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeWidth(px(1.8f));
            float inner = px(6), outer = px(10);
            canvas.drawArc(cx - inner, cy - inner, cx + inner, cy + inner,
                    135, 270, false, mPaint);
            canvas.drawArc(cx - outer, cy - outer, cx + outer, cy + outer,
                    135, 270, false, mPaint);
            mPaint.setStyle(Paint.Style.FILL);
        }
        private void drawGear(Canvas c, float x, float y, float r) {
            mPaint.setStyle(Paint.Style.STROKE); mPaint.setStrokeWidth(px(2));
            c.drawCircle(x, y, r * .65f, mPaint);
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4;
                c.drawLine(x + (float)Math.cos(a) * r * .75f, y + (float)Math.sin(a) * r * .75f,
                        x + (float)Math.cos(a) * r, y + (float)Math.sin(a) * r, mPaint);
            }
            mPaint.setStyle(Paint.Style.FILL);
        }
        private void drawSimple(Canvas c, float x, float y) {
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(Math.max(1f, px(1.8f)));
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            if (mTile == QsToggles.TILE_EYE_COMFORT) {
                float rx = px(10), ry = px(6);
                c.drawArc(x - rx, y - ry, x + rx, y + ry, 0, 180, false, mPaint);
                c.drawArc(x - rx, y - ry, x + rx, y + ry, 180, 180, false, mPaint);
                c.drawCircle(x, y, px(3), mPaint);
            } else if (mTile == QsToggles.TILE_KEEP_AWAKE) {
                float r = px(9);
                c.drawArc(x - r, y - r, x + r, y + r, -48, 276, false, mPaint);
                c.drawLine(x, y - r * 1.12f, x, y - r * .12f, mPaint);
            } else if (mTile == QsToggles.TILE_ROTATION) {
                float r = px(9);
                c.drawRoundRect(x - r * .38f, y - r * .7f, x + r * .38f,
                        y + r * .7f, px(1), px(1), mPaint);
                c.drawArc(x - r, y - r, x + r, y + r, 200, 135, false, mPaint);
                c.drawArc(x - r, y - r, x + r, y + r, 20, 135, false, mPaint);
                c.drawLine(x + r * .9f, y - r * .45f, x + r * .5f, y - r * .45f, mPaint);
                c.drawLine(x - r * .9f, y + r * .45f, x - r * .5f, y + r * .45f, mPaint);
            } else if (mTile == QsToggles.TILE_MULTI_TOUCH) {
                c.drawCircle(x - px(5), y + px(3), px(4), mPaint);
                c.drawCircle(x + px(5), y - px(3), px(4), mPaint);
            }
            mPaint.setStyle(Paint.Style.FILL);
        }
    }
}
