package com.android.systemui.qs;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

final class PanelSettingsView extends LinearLayout {
    private static final int SURFACE = 0xFF1C1E21;
    private static final int ACCENT = LiquidGlass.ACTIVE_COLOR;
    private static final int LABEL = 0xFFE5E8EC;
    private static final int MUTED = 0xFFAAB0B8;
    private static final int MATCH = LayoutParams.MATCH_PARENT;
    private static final int WRAP = LayoutParams.WRAP_CONTENT;

    private final PanelAppearance mAppearance;
    private final LinearLayout mGlassOptions;
    private final LinearLayout mSolidOptions;
    private final LiquidGlass.Preview mGlassPreview;
    private final LinearLayout mToolbar;
    private final ScrollView mSettingsScroll;
    private final TextView mControlSwatch;
    private final TextView mActiveSwatch;
    private final TextView mResetActive;
    private final TextView mLyricSwatch;
    private final LyricsFloat.LyricView mLyricPreview;
    private enum ColorTarget { CONTROL, ACTIVE, LYRIC }
    private View mColorPage;
    private ColorTarget mColorTarget;
    private int mPendingColor;
    private int mEyeStrength;
    private AlertDialog mStockExitHint;
    private Runnable mStockExitHintBack;
    private final Runnable mDismissStockExitHint = () -> {
        if (mStockExitHint != null) mStockExitHint.dismiss();
    };

    PanelSettingsView(Context context, Runnable back, Runnable pickImage, Runnable clearImage) {
        super(context);
        setOrientation(VERTICAL);
        setBackgroundColor(Color.BLACK);
        setClickable(true);
        mAppearance = PanelAppearance.get(context);
        mEyeStrength = EyeComfortFilter.getStrength(context);

        LinearLayout toolbar = mToolbar = row();
        int inset = dp(12);
        toolbar.setPadding(dp(4), 0, inset, 0);
        View backButton = new BackButton(context);
        backButton.setContentDescription("返回");
        backButton.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
                null, rounded(Color.WHITE)));
        backButton.setOnClickListener(view -> { if (!goBack()) back.run(); });
        toolbar.addView(backButton, new LayoutParams(dp(42), MATCH));
        TextView title = text("设置", 17, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        toolbar.addView(title, new LayoutParams(0, MATCH, 1f));
        addView(toolbar, new LayoutParams(MATCH, dp(42)));

        ScrollView scroll = mSettingsScroll = new ScrollView(context);
        scroll.setFillViewport(true);
        addView(scroll, new LayoutParams(MATCH, 0, 1f));
        LinearLayout body = column();
        body.setPadding(inset, 0, inset, dp(20));
        scroll.addView(body, new ScrollView.LayoutParams(MATCH, WRAP));

        LinearLayout appearance = column();
        body.addView(appearance, new LayoutParams(MATCH, WRAP));
        View divider = new View(context);
        divider.setBackgroundColor(0xFF41464C);
        LayoutParams dividerParams = new LayoutParams(MATCH, dp(1));
        dividerParams.topMargin = dp(14);
        dividerParams.bottomMargin = dp(6);
        body.addView(divider, dividerParams);
        LinearLayout other = column();
        body.addView(other, new LayoutParams(MATCH, WRAP));

        section(appearance, "下拉模式");
        choices(appearance, new String[]{"玻璃", "原厂", "谷歌"}, mAppearance.panelMode(), index -> {
            if (index != mAppearance.panelMode()) {
                mAppearance.setPanelMode(index);
                if (index == PanelAppearance.MODE_STOCK && !mAppearance.stockExitHintSeen()
                        && showStockExitHint(back)) return;
                back.run();
            }
        });
        TextView stockHint = text("原厂模式：长按亮度条左侧的自动亮度图标打开设置。", 12, MUTED);
        LayoutParams stockHintParams = new LayoutParams(MATCH, WRAP);
        stockHintParams.topMargin = dp(6);
        appearance.addView(stockHint, stockHintParams);
        section(appearance, "背景图片");
        LinearLayout images = row();
        TextView chooseImage = button("选择图片");
        TextView resetImage = button("恢复默认");
        addOption(images, chooseImage);
        addOption(images, resetImage);
        java.io.File image = new java.io.File(context.getFilesDir(), "panel_bg.png");
        resetImage.setEnabled(image.isFile());
        resetImage.setAlpha(resetImage.isEnabled() ? 1f : 0.45f);
        chooseImage.setOnClickListener(view -> pickImage.run());
        resetImage.setOnClickListener(view -> {
            clearImage.run();
            resetImage.setEnabled(image.isFile());
            resetImage.setAlpha(resetImage.isEnabled() ? 1f : 0.45f);
        });
        appearance.addView(images, new LayoutParams(MATCH, WRAP));

        section(other, "护眼黄度");
        View eyePreview = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas canvas) {
                float radius = dp(8);
                paint.setColor(Color.WHITE);
                canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
                if (!EyeComfortFilter.isEnabled()) {
                    paint.setColor(EyeComfortFilter.colorAtStrength(mEyeStrength));
                    canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
                }
            }
        };
        addSlider(other, "护眼黄度", EyeComfortFilter.MAX_STRENGTH, mEyeStrength, value -> {
            mEyeStrength = value;
            EyeComfortFilter.previewStrength(value);
            eyePreview.invalidate();
        });
        other.addView(eyePreview, new LayoutParams(MATCH, dp(30)));

        Switch toggle = addSwitch(appearance, "玻璃效果", mAppearance.glass);

        mGlassOptions = column();
        appearance.addView(mGlassOptions, new LayoutParams(MATCH, WRAP));
        addSwitch(mGlassOptions, "快滑时跳过玻璃更新", mAppearance.skipFastGlass)
                .setOnCheckedChangeListener((button, checked) -> {
            mAppearance.skipFastGlass = checked;
            mAppearance.save();
        });

        mGlassPreview = new LiquidGlass.Preview(context);
        mGlassPreview.setBackground(rounded(SURFACE));
        mGlassPreview.setClipToOutline(true);
        section(mGlassOptions, "玻璃样式");
        choices(mGlassOptions, new String[]{"柔和", "流光"}, mAppearance.flowGlass ? 1 : 0, index -> {
            mAppearance.flowGlass = index == 1;
            mAppearance.save();
            mGlassPreview.invalidate();
        });
        section(mGlassOptions, "背景效果");
        choices(mGlassOptions, new String[]{"透明", "模糊"}, mAppearance.blurBackground ? 1 : 0,
                index -> mAppearance.blurBackground = index == 1);
        section(mGlassOptions, "控件效果");
        choices(mGlassOptions, new String[]{"透明", "模糊"}, mAppearance.blurControls ? 1 : 0,
                index -> mAppearance.blurControls = index == 1);
        section(mGlassOptions, "玻璃配色");
        choices(mGlassOptions, new String[]{"浅色", "深色", "无色"}, mAppearance.theme, index -> {
            mAppearance.theme = index;
            mGlassPreview.invalidate();
        });
        section(mGlassOptions, "玻璃扭曲");
        addSlider(mGlassOptions, "玻璃扭曲", PanelAppearance.MAX_DISTORTION,
                mAppearance.distortion, value -> {
                    mAppearance.distortion = value;
                    mGlassPreview.invalidate();
                });

        mSolidOptions = column();
        appearance.addView(mSolidOptions, new LayoutParams(MATCH, WRAP));
        section(mSolidOptions, "背景效果");
        mControlSwatch = button("");
        mControlSwatch.setContentDescription("选择控件颜色");
        choices(mSolidOptions, new String[]{"透明", "模糊"}, mAppearance.solidBlurBackground ? 1 : 0,
                index -> mAppearance.solidBlurBackground = index == 1);
        section(mSolidOptions, "控件取色");
        updateSwatch(mControlSwatch, mAppearance.solidColor, false);
        mSolidOptions.addView(mControlSwatch, new LayoutParams(MATCH, dp(40)));
        mControlSwatch.setOnClickListener(view -> openColorPicker(ColorTarget.CONTROL));

        TextView corners = section(appearance, cornerLabel());
        addSlider(appearance, "方形控件圆角", PanelAppearance.MAX_CONTROL_CORNERS_DP + 1,
                mAppearance.controlCorners + 1, value -> {
                    mAppearance.controlCorners = value - 1;
                    corners.setText(cornerLabel());
                    mGlassPreview.invalidate();
                });
        appearance.addView(mGlassPreview, new LayoutParams(MATCH, dp(62)));

        section(appearance, "小球开启填充色");
        LinearLayout activeColors = row();
        mActiveSwatch = button("");
        mActiveSwatch.setContentDescription("选择小球开启填充色");
        mActiveSwatch.setOnClickListener(view -> openColorPicker(ColorTarget.ACTIVE));
        mResetActive = button("恢复默认");
        mResetActive.setOnClickListener(view -> {
            mAppearance.activeBallColor = 0;
            updateActiveColor();
        });
        addOption(activeColors, mActiveSwatch);
        addOption(activeColors, mResetActive);
        appearance.addView(activeColors, new LayoutParams(MATCH, WRAP));
        updateActiveColor();
        addSwitch(appearance, "液态点击反馈", mAppearance.liquidTap)
                .setOnCheckedChangeListener((button, checked) -> mAppearance.liquidTap = checked);
        addSwitch(appearance, "亮度 / 音量水面流动", mAppearance.waterFill)
                .setOnCheckedChangeListener((button, checked) -> mAppearance.waterFill = checked);

        LyricsFloat.LyricView lyricPreview = new LyricsFloat.LyricView(context, true);
        mLyricPreview = lyricPreview;
        section(other, "歌词样式");
        TextView lyricSize = text(lyricSizeLabel(), 12, MUTED);
        other.addView(lyricSize, new LayoutParams(MATCH, dp(22)));
        addSlider(other, "歌词字号", PanelAppearance.MAX_LYRIC_SP - PanelAppearance.MIN_LYRIC_SP,
                mAppearance.lyricSize - PanelAppearance.MIN_LYRIC_SP, value -> {
                    mAppearance.lyricSize = value + PanelAppearance.MIN_LYRIC_SP;
                    lyricSize.setText(lyricSizeLabel());
                    applyLyricStyle();
                });
        lyricPreview.setBackground(rounded(SURFACE));
        other.addView(lyricPreview, new LayoutParams(MATCH, dp(34)));
        section(other, "歌词颜色");
        mLyricSwatch = button("");
        mLyricSwatch.setContentDescription("选择歌词颜色");
        updateSwatch(mLyricSwatch, mAppearance.lyricColor, true);
        mLyricSwatch.setOnClickListener(view -> openColorPicker(ColorTarget.LYRIC));
        other.addView(mLyricSwatch, new LayoutParams(MATCH, dp(40)));

        updateMode();
        toggle.setOnCheckedChangeListener((button, checked) -> {
            mAppearance.glass = checked;
            mAppearance.save();
            updateMode();
        });
    }

    void save() {
        mAppearance.save();
        EyeComfortFilter.saveStrength(getContext(), mEyeStrength);
    }

    private boolean showStockExitHint(Runnable back) {
        if (getWindowToken() == null) return false;
        AlertDialog dialog = new AlertDialog.Builder(getContext(),
                android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("退出原厂模式")
                .setMessage("长按亮度条左侧的自动亮度图标打开设置，"
                        + "再在“下拉模式”中选择“玻璃”或“谷歌”。\n\n此提示 5 秒后自动关闭。")
                .create();
        Window window = dialog.getWindow();
        WindowManager.LayoutParams params = window.getAttributes();
        params.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
        params.token = getWindowToken();
        params.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        window.setAttributes(params);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(ignored -> {
            removeCallbacks(mDismissStockExitHint);
            mStockExitHint = null;
            Runnable finish = mStockExitHintBack;
            mStockExitHintBack = null;
            if (finish != null && isAttachedToWindow() && getWindowVisibility() == VISIBLE) {
                finish.run();
            }
        });
        try {
            dialog.show();
            mStockExitHint = dialog;
            mStockExitHintBack = back;
            mAppearance.markStockExitHintSeen();
            postDelayed(mDismissStockExitHint, 5_000L);
            return true;
        } catch (RuntimeException error) {
            dialog.setOnDismissListener(null);
            if (dialog.isShowing()) dialog.dismiss();
            android.util.Log.w("PanelSettings", "Cannot show stock exit hint", error);
            return false;
        }
    }

    private void clearStockExitHint() {
        removeCallbacks(mDismissStockExitHint);
        mStockExitHintBack = null;
        AlertDialog dialog = mStockExitHint;
        mStockExitHint = null;
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) clearStockExitHint();
    }

    @Override
    protected void onDetachedFromWindow() {
        clearStockExitHint();
        super.onDetachedFromWindow();
    }

    boolean goBack() {
        return closeColorPicker(false);
    }

    private Switch addSwitch(LinearLayout target, String label, boolean checked) {
        LinearLayout line = row();
        TextView caption = text(label, 14, LABEL);
        caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        line.addView(caption, new LayoutParams(0, MATCH, 1f));
        Switch toggle = new Switch(getContext(), null, 0);
        toggle.setShowText(false);
        toggle.setContentDescription(label);
        toggle.setClickable(true);
        toggle.setFocusable(true);
        toggle.setPadding(0, 0, 0, 0);
        toggle.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        toggle.setSwitchMinWidth(dp(44));
        toggle.setSplitTrack(false);
        toggle.setThumbDrawable(pill(Color.WHITE, 18, 18));
        toggle.setTrackDrawable(pill(Color.WHITE, 44, 22));
        int[][] states = {{android.R.attr.state_checked}, new int[0]};
        toggle.setThumbTintList(new ColorStateList(states, new int[]{ACCENT, 0xFFD4D8DE}));
        toggle.setTrackTintList(new ColorStateList(states, new int[]{0xFF224F77, 0xFF51565E}));
        toggle.setChecked(checked);
        line.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        line.setOnClickListener(view -> {
            if (toggle.isEnabled()) toggle.performClick();
        });
        line.addView(toggle, new LayoutParams(dp(44), MATCH));
        target.addView(line, new LayoutParams(MATCH, dp(44)));
        return toggle;
    }

    private String lyricSizeLabel() {
        return "字号  " + mAppearance.lyricSize + " sp";
    }

    private String cornerLabel() {
        return "方形控件圆角  " + (mAppearance.controlCorners == PanelAppearance.DEFAULT_CONTROL_CORNERS
                ? "默认" : mAppearance.controlCorners + " dp");
    }

    private void applyLyricStyle() {
        mLyricPreview.applyStyle(mAppearance);
        LyricsFloat.refreshStyle();
    }

    private void updateActiveColor() {
        updateSwatch(mActiveSwatch, mAppearance.activeBallColor(), true);
        mResetActive.setEnabled(mAppearance.activeBallColor != 0);
        mResetActive.setAlpha(mResetActive.isEnabled() ? 1f : 0.45f);
    }

    private void openColorPicker(ColorTarget colorTarget) {
        if (mColorPage != null) return;
        mColorTarget = colorTarget;
        String heading;
        switch (colorTarget) {
            case ACTIVE:
                heading = "小球填充色";
                mPendingColor = mAppearance.activeBallColor();
                break;
            case LYRIC:
                heading = "歌词颜色";
                mPendingColor = mAppearance.lyricColor;
                break;
            default:
                heading = "控件取色";
                mPendingColor = mAppearance.solidColor;
        }
        boolean opaque = colorTarget != ColorTarget.CONTROL;
        LinearLayout page = column();
        page.setPadding(dp(8), 0, dp(8), dp(12));
        LinearLayout toolbar = row();
        View backButton = new BackButton(getContext());
        backButton.setContentDescription("取消取色");
        backButton.setOnClickListener(v -> closeColorPicker(false));
        toolbar.addView(backButton, new LayoutParams(dp(32), MATCH));
        TextView title = text(heading, 14, LABEL);
        toolbar.addView(title, new LayoutParams(0, MATCH, 1f));
        TextView save = button("保存");
        save.setOnClickListener(v -> closeColorPicker(true));
        toolbar.addView(save, new LayoutParams(dp(44), dp(30)));
        page.addView(toolbar, new LayoutParams(MATCH, dp(36)));
        TextView preview = button("");
        preview.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        updateSwatch(preview, mPendingColor, opaque);
        page.addView(new ColorPicker(getContext(), () -> updateSwatch(preview, mPendingColor, opaque)),
                new LayoutParams(MATCH, 0, 1f));
        page.addView(preview, new LayoutParams(MATCH, dp(29)));
        mToolbar.setVisibility(GONE);
        mSettingsScroll.setVisibility(GONE);
        mColorPage = page;
        addView(page, new LayoutParams(MATCH, MATCH));
    }

    boolean closeColorPicker(boolean commit) {
        if (mColorPage == null) return false;
        if (commit) {
            if (mColorTarget == ColorTarget.ACTIVE) {
                mAppearance.activeBallColor = mPendingColor;
                updateActiveColor();
            } else if (mColorTarget == ColorTarget.LYRIC) {
                mAppearance.lyricColor = mPendingColor;
                updateSwatch(mLyricSwatch, mAppearance.lyricColor, true);
                applyLyricStyle();
            } else {
                mAppearance.solidColor = mPendingColor;
                updateSwatch(mControlSwatch, mPendingColor, false);
                mGlassPreview.invalidate();
            }
            mAppearance.save();
        }
        removeView(mColorPage);
        mColorPage = null;
        mToolbar.setVisibility(VISIBLE);
        mSettingsScroll.setVisibility(VISIBLE);
        return true;
    }

    private void updateMode() {
        mGlassOptions.setVisibility(mAppearance.glass ? VISIBLE : GONE);
        mSolidOptions.setVisibility(mAppearance.glass ? GONE : VISIBLE);
        mGlassPreview.invalidate();
    }

    private interface Selection {
        void select(int index);
    }

    private void choices(LinearLayout target, String[] labels, int selected, Selection listener) {
        LinearLayout strip = row();
        TextView[] buttons = new TextView[labels.length];
        for (int index = 0; index < labels.length; index++) {
            int choice = index;
            TextView button = button(labels[index]);
            buttons[index] = button;
            styleChoice(button, selected == index);
            addOption(strip, button);
            button.setOnClickListener(view -> {
                for (int other = 0; other < buttons.length; other++) {
                    styleChoice(buttons[other], other == choice);
                }
                listener.select(choice);
            });
        }
        target.addView(strip, new LayoutParams(MATCH, WRAP));
    }

    private void styleChoice(TextView button, boolean selected) {
        button.setSelected(selected);
        button.setTextColor(selected ? Color.WHITE : MUTED);
        button.setBackground(interactive(selected ? 0xFF175280 : SURFACE));
    }

    private void addSlider(LinearLayout target, String label, int max, int progress,
            Selection listener) {
        SeekBar slider = new SeekBar(getContext(), null, 0);
        slider.setContentDescription(label);
        slider.setFocusable(true);
        slider.setPadding(dp(8), dp(15), dp(8), dp(15));
        LayerDrawable track = new LayerDrawable(new Drawable[]{
                pill(0xFF3A4048, 0, 4),
                new ClipDrawable(pill(ACCENT, 0, 4), Gravity.LEFT, ClipDrawable.HORIZONTAL)
        });
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        slider.setProgressDrawable(track);
        slider.setThumb(pill(0xFFEAF4FF, 12, 12));
        slider.setThumbOffset(dp(6));
        slider.setMax(max);
        slider.setProgress(progress);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) listener.select(value);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                bar.getParent().requestDisallowInterceptTouchEvent(true);
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                bar.getParent().requestDisallowInterceptTouchEvent(false);
            }
        });
        target.addView(slider, new LayoutParams(MATCH, dp(34)));
    }

    private TextView section(LinearLayout target, String label) {
        TextView heading = text(label, 13, LABEL);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        LayoutParams params = new LayoutParams(MATCH, dp(24));
        params.topMargin = dp(8);
        target.addView(heading, params);
        return heading;
    }

    private void addOption(LinearLayout strip, TextView button) {
        LayoutParams params = new LayoutParams(0, dp(36), 1f);
        if (strip.getChildCount() != 0) params.leftMargin = dp(4);
        strip.addView(button, params);
    }

    private void updateSwatch(TextView swatch, int picked, boolean opaque) {
        int color = opaque ? picked : PanelAppearance.controlTint(picked);
        float alpha = Color.alpha(color) / 255f;
        int overBlack = Color.rgb(Math.round(Color.red(color) * alpha),
                Math.round(Color.green(color) * alpha), Math.round(Color.blue(color) * alpha));
        swatch.setText(String.format(Locale.ROOT, "#%06X", picked & 0xFFFFFF));
        swatch.setTextColor(Color.luminance(overBlack) > 0.24f ? Color.BLACK : Color.WHITE);
        swatch.setBackground(interactive(color));
    }

    private TextView button(String value) {
        TextView button = text(value, 12, LABEL);
        button.setGravity(Gravity.CENTER);
        button.setBackground(interactive(SURFACE));
        return button;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        return column;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(8));
        return shape;
    }

    private GradientDrawable pill(int color, int width, int height) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setSize(dp(width), dp(height));
        shape.setCornerRadius(dp(height) / 2f);
        return shape;
    }

    private RippleDrawable interactive(int color) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(color), null);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class BackButton extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BackButton(Context context) {
            super(context);
            mPaint.setColor(Color.WHITE);
            mPaint.setStrokeWidth(dp(2));
            mPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;
            float half = dp(6);
            canvas.drawLine(x - half, y, x + half, y, mPaint);
            canvas.drawLine(x - half, y, x, y - half, mPaint);
            canvas.drawLine(x - half, y, x, y + half, mPaint);
        }
    }

    private final class ColorPicker extends View {
        private final RectF mField = new RectF();
        private final RectF mHue = new RectF();
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] mHsv = new float[3];
        private final float[] mHueColor = {0f, 1f, 1f};
        private final Runnable mChanged;
        private Shader mHueShader, mSaturationShader, mValueShader;
        private boolean mDragHue;

        ColorPicker(Context context, Runnable changed) {
            super(context);
            mChanged = changed;
            setContentDescription("颜色选择");
            setClickable(true);
            Color.colorToHSV(mPendingColor, mHsv);
        }

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            float pad = dp(5);
            if (width <= 2 * pad || height <= dp(38)) {
                mHueShader = null;
                return;
            }
            mField.set(pad, pad, width - pad, height - dp(33));
            mHue.set(pad, height - dp(25), width - pad, height - pad);
            mHueShader = new LinearGradient(mHue.left, 0, mHue.right, 0,
                    new int[]{Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE,
                            Color.MAGENTA, Color.RED}, null, Shader.TileMode.CLAMP);
            mValueShader = new LinearGradient(0, mField.top, 0, mField.bottom,
                    0x00000000, Color.BLACK, Shader.TileMode.CLAMP);
            updateHue();
        }

        private void updateHue() {
            mHueColor[0] = mHsv[0];
            mSaturationShader = new LinearGradient(mField.left, 0, mField.right, 0,
                    Color.WHITE, Color.HSVToColor(mHueColor), Shader.TileMode.CLAMP);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (mHueShader == null) return;
            mPaint.setShader(mSaturationShader);
            canvas.drawRect(mField, mPaint);
            mPaint.setShader(mValueShader);
            canvas.drawRect(mField, mPaint);
            mPaint.setShader(mHueShader);
            canvas.drawRoundRect(mHue, dp(4), dp(4), mPaint);
            mPaint.setShader(null);
            marker(canvas, mField.left + mHsv[1] * mField.width(),
                    mField.top + (1f - mHsv[2]) * mField.height());
            marker(canvas, mHue.left + mHsv[0] / 360f * mHue.width(), mHue.centerY());
        }

        private void marker(Canvas canvas, float x, float y) {
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setColor(Color.BLACK);
            mPaint.setStrokeWidth(dp(3));
            canvas.drawCircle(x, y, dp(5), mPaint);
            mPaint.setColor(Color.WHITE);
            mPaint.setStrokeWidth(dp(1));
            canvas.drawCircle(x, y, dp(5), mPaint);
            mPaint.setStyle(Paint.Style.FILL);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (mHueShader == null) return false;
            if (action == MotionEvent.ACTION_DOWN) {
                mDragHue = event.getY() > (mField.bottom + mHue.top) / 2f;
                getParent().requestDisallowInterceptTouchEvent(true);
            } else if (action == MotionEvent.ACTION_CANCEL) {
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            } else if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP) {
                return true;
            }
            if (mDragHue) {
                mHsv[0] = 359.99f * fraction(event.getX(), mHue.left, mHue.width());
                updateHue();
            } else {
                mHsv[1] = fraction(event.getX(), mField.left, mField.width());
                mHsv[2] = 1f - fraction(event.getY(), mField.top, mField.height());
            }
            mPendingColor = Color.HSVToColor(mHsv);
            mChanged.run();
            invalidate();
            if (action == MotionEvent.ACTION_UP) {
                performClick();
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            return true;
        }

        @Override
        public boolean performClick() {
            super.performClick();
            return true;
        }

        private float fraction(float coordinate, float start, float length) {
            return Math.max(0f, Math.min(1f, (coordinate - start) / length));
        }
    }
}
