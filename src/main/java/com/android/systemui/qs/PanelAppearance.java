package com.android.systemui.qs;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

/** Shared by the settings page and the live panel. Accessed on the UI thread. */
public final class PanelAppearance {
    public static final int MODE_GLASS = 0, MODE_STOCK = 1, MODE_GOOGLE = 2;
    static final int LIGHT = 0, DARK = 1, CLEAR = 2;
    static final int TOP = 0, BETWEEN = 1, BOTTOM = 2, ABOVE_SHORTCUTS = 3;
    static final int MAX_DISTORTION = 200;
    static final int DEFAULT_CONTROL_CORNERS = -1, MAX_CONTROL_CORNERS_DP = 24;
    static final int MIN_LYRIC_SP = 6, MAX_LYRIC_SP = 16, DEFAULT_LYRIC_SP = 7;
    private static PanelAppearance sInstance;

    private final SharedPreferences mPrefs;
    private int mPanelMode;
    boolean glass, blurBackground, blurControls, solidBlurBackground;
    boolean skipFastGlass, liquidTap, waterFill;
    boolean flowGlass;
    int theme, distortion, solidColor, activeBallColor;
    int controlCorners;
    int lyricSize, lyricColor;
    private int mMusicPosition;

    private PanelAppearance(Context context) {
        mPrefs = context.getSharedPreferences("panel_theme", Context.MODE_PRIVATE);
        int oldMode = mPrefs.getBoolean("stock_mode", false) ? MODE_STOCK : MODE_GLASS;
        mPanelMode = bounded(mPrefs.getInt("panel_mode", oldMode), MODE_GOOGLE);
        glass = mPrefs.getBoolean("glass", true);
        blurBackground = mPrefs.getBoolean("blur_background", true);
        blurControls = mPrefs.getBoolean("blur_controls", true);
        solidBlurBackground = mPrefs.getBoolean("solid_blur_background",
                !mPrefs.getBoolean("translucent", true));
        skipFastGlass = mPrefs.getBoolean("skip_fast_glass", true);
        liquidTap = mPrefs.getBoolean("liquid_tap", true);
        waterFill = mPrefs.getBoolean("water_fill", true);
        flowGlass = mPrefs.getBoolean("flow_glass", false);
        theme = bounded(mPrefs.getInt("theme", mPrefs.getBoolean("dark", false) ? DARK : LIGHT),
                CLEAR);
        distortion = bounded(mPrefs.getInt("distortion", 100), MAX_DISTORTION);
        controlCorners = Math.max(DEFAULT_CONTROL_CORNERS, Math.min(MAX_CONTROL_CORNERS_DP,
                mPrefs.getInt("control_corners_dp", DEFAULT_CONTROL_CORNERS)));
        mMusicPosition = bounded(mPrefs.getInt("music_position", TOP), ABOVE_SHORTCUTS);
        solidColor = Color.BLACK | mPrefs.getInt("solid_color", 0xFF20252A);
        activeBallColor = mPrefs.getInt("active_ball_color", 0);
        lyricSize = Math.max(MIN_LYRIC_SP, Math.min(MAX_LYRIC_SP,
                mPrefs.getInt("lyric_size", DEFAULT_LYRIC_SP)));
        lyricColor = Color.BLACK | mPrefs.getInt("lyric_color", Color.WHITE);
    }

    public static PanelAppearance get(Context context) {
        if (sInstance == null) {
            sInstance = new PanelAppearance(context);
        }
        return sInstance;
    }

    void save() {
        mPrefs.edit().putBoolean("glass", glass).putBoolean("blur_background", blurBackground)
                .putBoolean("blur_controls", blurControls)
                .putBoolean("solid_blur_background", solidBlurBackground)
                .putBoolean("skip_fast_glass", skipFastGlass).putBoolean("liquid_tap", liquidTap)
                .putBoolean("water_fill", waterFill)
                .putBoolean("flow_glass", flowGlass)
                .putInt("theme", theme).putInt("distortion", distortion)
                .putInt("control_corners_dp", controlCorners)
                .putInt("active_ball_color", activeBallColor)
                .putInt("lyric_size", lyricSize).putInt("lyric_color", lyricColor)
                .putInt("solid_color", solidColor).apply();
    }

    int musicPosition() {
        return mMusicPosition;
    }

    void saveMusicPosition(int position) {
        if (mMusicPosition != position) {
            mMusicPosition = position;
            mPrefs.edit().putInt("music_position", position).apply();
        }
    }

    public boolean glassEnabled() {
        return mPanelMode == MODE_GLASS && glass;
    }

    public int panelMode() {
        return mPanelMode;
    }

    public boolean stockMode() {
        return mPanelMode == MODE_STOCK;
    }

    void setStockMode(boolean stockMode) {
        setPanelMode(stockMode ? MODE_STOCK : MODE_GLASS);
    }

    boolean stockExitHintSeen() {
        return mPrefs.getBoolean("stock_exit_hint_seen", false);
    }

    void markStockExitHintSeen() {
        mPrefs.edit().putBoolean("stock_exit_hint_seen", true).apply();
    }

    void setPanelMode(int mode) {
        mode = bounded(mode, MODE_GOOGLE);
        if (mPanelMode != mode) {
            mPanelMode = mode;
            mPrefs.edit().putInt("panel_mode", mode)
                    .putBoolean("stock_mode", mode == MODE_STOCK).apply();
        }
    }

    public boolean backgroundBlurred() {
        if (mPanelMode == MODE_GOOGLE) return true;
        return glass ? blurBackground : solidBlurBackground;
    }

    public boolean controlsBlurred() {
        return blurControls;
    }

    public int backgroundTint() {
        if (mPanelMode == MODE_GOOGLE) return 0x730D1017;
        if (!glass) {
            return Color.TRANSPARENT;
        }
        if (!blurBackground || theme == CLEAR) {
            return Color.TRANSPARENT;
        }
        return theme == DARK ? 0x69000000 : 0x33000000;
    }

    boolean lightText() {
        if (glass) {
            return theme != LIGHT;
        }
        // Account for the dark backing visible through a translucent control.
        return Color.luminance(solidColor) < 0.46f;
    }

    int controlTint() {
        return controlTint(solidColor);
    }

    int activeBallColor() {
        return activeBallColor == 0 ? LiquidGlass.ACTIVE_COLOR : activeBallColor;
    }

    static int controlTint(int color) {
        return 0xB5000000 | (color & 0xFFFFFF);
    }

    boolean needsFullGlassSample() {
        return !blurBackground || !blurControls;
    }

    private static int bounded(int value, int max) {
        return Math.max(0, Math.min(value, max));
    }
}
