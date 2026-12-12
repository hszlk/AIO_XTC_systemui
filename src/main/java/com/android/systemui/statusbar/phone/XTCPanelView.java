package com.android.systemui.statusbar.phone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ScrollView;

import com.android.systemui.R;
import com.android.systemui.qs.LiquidGlass;
import com.android.systemui.qs.PanelAppearance;
import com.android.systemui.qs.QSPanel;

/** Pull-down host using the vendor PanelView/OutCanScrollView gesture chain. */
public class XTCPanelView extends PanelView {
    private static final long SHARP_FRAME_TIMEOUT_MS = 250L;
    private static final long CAPTURE_DELIVERY_MARGIN_MS = 24L;
    private static final long IDLE_TRIM_DELAY_MS = 4_000L;
    private static final long IDLE_TRIM_INTERVAL_MS = 30_000L;
    public interface PanelStateListener {
        /** True while the panel owns the expanded window, including settling. */
        void onPanelExpandedChanged(boolean expanded);
    }

    private static java.lang.ref.WeakReference<XTCPanelView> sActive;
    private static boolean sCollapseLocked;
    private final PathInterpolator mCollapseInterpolator =
            new PathInterpolator(0.65f, 0f, 0.65f, 1f);
    private PanelStateListener mListener;
    private GlassBackgroundView mGlass;
    private LiquidGlass mLiquidGlass;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private volatile int mCaptureVersion;
    private Thread mCaptureThread;
    private int mCustomRevision;
    private Bitmap mSharpCapture;
    private Bitmap mCustomFrame;
    private Bitmap mBlurredFrame;
    private Bitmap mBlurSource;
    private View mSettings;
    private View mQs;
    private View mHeader;
    private ScrollView mScroll;
    private View mContentRoot;
    private int mStockScrollTop;
    private boolean mContentConfigured;
    private boolean mExpanded;
    private boolean mWasFullyExpanded;
    private boolean mAnimationLayers;
    private boolean mTouching;
    private boolean mScrollMoving;
    private boolean mPanelMoving;
    private boolean mWaitingForSharpFrame;
    private long mLastIdleTrim;
    private final Runnable mSharpFrameTimeout = this::showAfterSharpFrame;
    private final Runnable mIdleTrim = () -> {
        if ((getWindowVisibility() == VISIBLE && (mExpanded || mSettings != null))
                || !isAttachedToWindow()
                || com.android.systemui.screenrecord.RecordingService.isBusy()) return;
        long now = SystemClock.uptimeMillis();
        if (mLastIdleTrim != 0 && now - mLastIdleTrim < IDLE_TRIM_INTERVAL_MS) {
            postDelayed(this.mIdleTrim, IDLE_TRIM_INTERVAL_MS - (now - mLastIdleTrim));
            return;
        }
        mLastIdleTrim = now;
        if (mQs instanceof QSPanel) ((QSPanel) mQs).releaseIdleCaches();
        try {
            // SystemUI remains a foreground process, so Android does not send
            // UI_HIDDEN when just the pull-down closes. Purge reusable Skia
            // resources after a quiet period instead of retaining the peak.
            Class<?> windows = Class.forName("android.view.WindowManagerGlobal");
            Object global = windows.getDeclaredMethod("getInstance").invoke(null);
            windows.getDeclaredMethod("trimMemory", int.class).invoke(global,
                    android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Rendering remains functional on firmware without this hidden API.
        }
    };
    private final Runnable mScrollIdle = new Runnable() {
        @Override
        public void run() {
            mScrollMoving = false;
            updateMusicAnimation();
        }
    };
    public XTCPanelView(Context context) {
        this(context, null);
    }

    public XTCPanelView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setBackgroundColor(Color.TRANSPARENT);
        setVisibility(INVISIBLE);
        ensureGlassView();
    }

    private void ensureGlassView() {
        if (mGlass == null) {
            mGlass = new GlassBackgroundView(getContext());
            addView(mGlass, 0, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            mLiquidGlass = new LiquidGlass(this, mGlass);
        }
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        mQs = findViewById(R.id.quick_settings_panel);
        mHeader = findViewById(R.id.status_bar_view);
        mContentRoot = findViewById(R.id.fl_root);
        View scroll = findViewById(R.id.ocsv_root);
        mScroll = scroll instanceof ScrollView ? (ScrollView) scroll : null;
        if (mScroll != null && mScroll.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            mStockScrollTop = ((FrameLayout.LayoutParams) mScroll.getLayoutParams()).topMargin;
        }
    }

    public void setPanelStateListener(PanelStateListener listener) {
        mListener = listener;
        sActive = new java.lang.ref.WeakReference<>(this);
    }

    public static XTCPanelView getActive() {
        return sActive == null ? null : sActive.get();
    }

    public static boolean collapseActive() {
        XTCPanelView panel = getActive();
        if (panel == null) {
            return false;
        }
        panel.collapse();
        return true;
    }

    public static boolean expandActive() {
        XTCPanelView panel = getActive();
        if (panel == null) {
            return false;
        }
        panel.expand();
        return true;
    }

    public boolean isExpanded() {
        return mExpanded;
    }

    public void expand() {
        animateTo(true, 0f);
    }

    public void collapse() {
        if (!sCollapseLocked) {
            animateTo(false, 0f);
        }
    }

    public static void setCollapseLocked(boolean locked) {
        sCollapseLocked = locked;
    }

    public static boolean isCollapseLocked() {
        return sCollapseLocked;
    }

    @Override
    protected boolean isTouchDisabled() {
        return mSettings != null || sCollapseLocked || StatusBarWindowView.sGestureSuspended;
    }

    @Override
    protected int getMaxPanelHeight() {
        return Math.max(1, getResources().getDimensionPixelSize(R.dimen.qs_panel_max_height));
    }

    @Override
    protected void onExpansionStarted() {
        removeCallbacks(mIdleTrim);
        mPanelMoving = true;
        updateMusicAnimation();
        if (mExpanded) {
            return;
        }
        setupContent();
        PanelAppearance appearance = PanelAppearance.get(getContext());
        if (isStockMode()) {
            setStockBackdrop();
        }
        boolean glass = appearance.glassEnabled();
        boolean blurred = appearance.backgroundBlurred();
        boolean customBackground = new java.io.File(getContext().getFilesDir(),
                "panel_bg.png").isFile();
        mWaitingForSharpFrame = !isStockMode() && (customBackground || (glass && !blurred)
                || (android.os.Build.VERSION.SDK_INT >= 30 && (glass || blurred)));
        if (mWaitingForSharpFrame) {
            postDelayed(mSharpFrameTimeout, SHARP_FRAME_TIMEOUT_MS);
        }
        refreshGlassBackground();
        mExpanded = true;
        mWasFullyExpanded = false;
        setPanelVisualFraction(1f);
        setContentExpanded(true);
        updateMusicAnimation();
        if (mListener != null) {
            mListener.onPanelExpandedChanged(true);
        }
        if (!mWaitingForSharpFrame) setVisibility(VISIBLE);
        setAlpha(1f);
    }

    private void showAfterSharpFrame() {
        if (!mWaitingForSharpFrame) return;
        mWaitingForSharpFrame = false;
        removeCallbacks(mSharpFrameTimeout);
        if (mExpanded) setVisibility(VISIBLE);
    }

    @Override
    protected void onHeightUpdated(float height) {
        // Vendor height is a logical state value, not LayoutParams.height.
        // Keep the scroll viewport fixed while the closing content scales.
        if (mWasFullyExpanded) {
            setAnimationLayers(getExpandedFraction() > 0f && getExpandedFraction() < 1f);
            setPanelVisualFraction(mCollapseInterpolator.getInterpolation(getExpandedFraction()));
        }
        if (getExpandedFraction() >= 1f) {
            mWasFullyExpanded = true;
        }
    }

    private void setPanelVisualFraction(float fraction) {
        // The replica root is transparent. Fade the two cached layers directly
        // instead of allocating an offscreen buffer for the entire scrolling page.
        float alpha = Math.max(0f, 2f * fraction - 1f);
        setContentVisual(mQs, fraction, alpha);
        setContentVisual(mHeader, fraction, alpha);
        if (mGlass != null) {
            mGlass.setAlpha(fraction);
        }
        if (isStockMode() && mContentRoot != null) mContentRoot.setAlpha(alpha);
    }

    private static void setContentVisual(View view, float fraction, float alpha) {
        if (view == null) {
            return;
        }
        view.setPivotX(view.getWidth() * 0.5f);
        view.setPivotY(0f);
        view.setScaleX(fraction);
        view.setScaleY(fraction);
        view.setAlpha(alpha);
    }

    private void setAnimationLayers(boolean enabled) {
        if (mAnimationLayers == enabled) {
            return;
        }
        mAnimationLayers = enabled;
        int type = enabled ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        if (mQs != null) {
            mQs.setLayerType(type, null);
        }
        if (mHeader != null) {
            mHeader.setLayerType(type, null);
        }
        mGlass.setLayerType(type, null);
    }

    @Override
    protected void onExpansionFinished() {
        mPanelMoving = false;
        updateMusicAnimation();
        if (getExpandedHeight() > 0f) {
            setAnimationLayers(false);
            return;
        }
        setVisibility(INVISIBLE);
        setAnimationLayers(false);
        setContentExpanded(false);
        mWasFullyExpanded = false;
        setPanelVisualFraction(1f);
        boolean wasExpanded = mExpanded;
        mExpanded = false;
        mScrollMoving = false;
        removeCallbacks(mScrollIdle);
        releaseBackground();
        if (isStockMode() && mContentRoot != null) mContentRoot.setBackground(null);
        updateGlassState();
        if (mScroll != null) {
            mScroll.scrollTo(0, 0);
        }
        removeCallbacks(mIdleTrim);
        postDelayed(mIdleTrim, IDLE_TRIM_DELAY_MS);
        if (wasExpanded && mListener != null) {
            mListener.onPanelExpandedChanged(false);
        }
    }

    public void setCustomBackground(Bitmap bitmap) {
        // The picker has already persisted the image. Only hold it while open.
        mCustomRevision++;
        if (!mExpanded || isStockMode()) {
            return;
        }
        cancelBackgroundCapture();
        mSharpCapture = null;
        mBlurredFrame = null;
        mBlurSource = null;
        Point screen = screenSize(getContext());
        mCustomFrame = bitmap == null ? null : ScreenBlur.fitImage(bitmap,
                Math.max(32, screen.x / 2), Math.max(32, screen.y / 2));
        applyAppearance();
        if (bitmap == null) {
            // Reset from the settings overlay must not capture that overlay.
            if (mSettings == null) refreshBackgroundBehindPanel();
        }
    }

    public void showSettings(View settings) {
        if (mSettings != null) {
            removeView(mSettings);
        }
        mSettings = settings;
        if (mScroll != null) {
            mScroll.setVisibility(settings == null ? VISIBLE : INVISIBLE);
        }
        if (mHeader != null) {
            mHeader.setVisibility(settings == null ? VISIBLE : INVISIBLE);
        }
        if (settings != null) {
            addView(settings, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        updateMusicAnimation();
        if (settings == null) {
            applyAppearance();
            if (mExpanded && mCustomFrame == null && mSharpCapture == null) {
                refreshBackgroundBehindPanel();
            }
        }
    }

    private void refreshBackgroundBehindPanel() {
        PanelAppearance appearance = PanelAppearance.get(getContext());
        if (!appearance.glassEnabled() && !appearance.backgroundBlurred()) return;
        mWaitingForSharpFrame = true;
        setVisibility(INVISIBLE);
        removeCallbacks(mSharpFrameTimeout);
        postDelayed(mSharpFrameTimeout, SHARP_FRAME_TIMEOUT_MS);
        postOnAnimation(() -> {
            if (mExpanded && mSettings == null && mWaitingForSharpFrame) {
                refreshGlassBackground();
            }
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (mSettings != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()
                    && mQs instanceof QSPanel) {
                ((QSPanel) mQs).onPanelSettingsBack();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private Bitmap sharpFrame(PanelAppearance appearance) {
        return mCustomFrame == null ? mSharpCapture : mCustomFrame;
    }

    private void applyAppearance() {
        PanelAppearance appearance = PanelAppearance.get(getContext());
        Bitmap sharp = sharpFrame(appearance);
        if (mBlurSource != sharp) {
            mBlurSource = null;
            mBlurredFrame = null;
        }
        if (!mExpanded || mSettings != null || isStockMode()) {
            mGlass.setFrame(null);
            mLiquidGlass.setCapture(null);
            return;
        }
        Bitmap blur = mBlurredFrame == null ? sharp : mBlurredFrame;
        mGlass.setFrame(appearance.backgroundBlurred() ? blur
                : mCustomFrame == null ? null : sharp);
        boolean glass = appearance.glassEnabled();
        mLiquidGlass.setCapture(glass ? (appearance.controlsBlurred() ? blur : sharp) : null);
        if (sharp != null && mBlurSource == null && (appearance.backgroundBlurred()
                || (glass && appearance.controlsBlurred()))) {
            mBlurSource = sharp;
            int version = mCaptureVersion;
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                if (version != mCaptureVersion) return;
                Bitmap blurred = ScreenBlur.blurFrame(sharp);
                if (version != mCaptureVersion) {
                    if (blurred != null) blurred.recycle();
                    return;
                }
                mMainHandler.post(() -> {
                    if (version != mCaptureVersion || sharp != sharpFrame(appearance)) {
                        if (blurred != null) {
                            blurred.recycle();
                        }
                        return;
                    }
                    mBlurredFrame = blurred;
                    applyAppearance();
                });
            }, "xtc-panel-blur").start();
        }
    }

    private void releaseBackground() {
        mWaitingForSharpFrame = false;
        removeCallbacks(mSharpFrameTimeout);
        cancelBackgroundCapture();
        mSharpCapture = null;
        mCustomFrame = null;
        mBlurredFrame = null;
        mBlurSource = null;
        mGlass.setFrame(null);
        mLiquidGlass.setCapture(null);
    }

    private void cancelBackgroundCapture() {
        mCaptureVersion++;
        if (mCaptureThread != null) {
            mCaptureThread.interrupt();
            mCaptureThread = null;
        }
    }

    public void refreshGlassBackground() {
        if (isStockMode()) return;
        cancelBackgroundCapture();
        final Context context = getContext();
        PanelAppearance appearance = PanelAppearance.get(context);
        final boolean blurBackground = appearance.backgroundBlurred();
        final java.io.File file = new java.io.File(context.getFilesDir(), "panel_bg.png");
        if (!file.isFile() && !blurBackground && !appearance.glassEnabled()) return;

        ensureGlassView();
        Point screen = screenSize(context);
        final int width = Math.max(32, screen.x / 2);
        final int height = Math.max(32, screen.y / 2);
        final int version = mCaptureVersion;
        final int customRevision = mCustomRevision;
        final boolean captureWhileHidden = mWaitingForSharpFrame;
        final long deadline = SystemClock.uptimeMillis()
                + SHARP_FRAME_TIMEOUT_MS - CAPTURE_DELIVERY_MARGIN_MS;
        mCaptureThread = new Thread(() -> {
            // A selected picture is the background and the glass refraction
            // source, including when background blur is switched off.
            if (file.isFile() && version == mCaptureVersion) {
                Bitmap custom = null;
                try {
                    custom = loadCustomFrame(file, width, height);
                } catch (RuntimeException error) {
                    android.util.Log.w("XTCPanel", "load panel background failed", error);
                }
                final Bitmap picked = custom;
                if (picked != null) {
                    mMainHandler.post(() -> {
                        if (version == mCaptureVersion) mCaptureThread = null;
                        if (version != mCaptureVersion || !mExpanded || !isAttachedToWindow()
                                || customRevision != mCustomRevision) {
                            picked.recycle();
                            return;
                        }
                        mSharpCapture = null;
                        mCustomFrame = picked;
                        showAfterSharpFrame();
                        applyAppearance();
                    });
                    return;
                }
            }
            Bitmap shot = null;
            try {
                shot = ScreenBlur.captureSharpFrame(context, width, height, deadline);
            } catch (RuntimeException error) {
                android.util.Log.w("XTCPanel", "capture panel background failed", error);
            }
            final Bitmap captured = shot;
            mMainHandler.post(() -> {
                if (version != mCaptureVersion || !mExpanded || !isAttachedToWindow()
                        || (captureWhileHidden && !mWaitingForSharpFrame)) {
                    if (captured != null) captured.recycle();
                    return;
                }
                mCaptureThread = null;
                mCustomFrame = null;
                if (captured != null) mSharpCapture = captured;
                showAfterSharpFrame();
                applyAppearance();
            });
        }, "xtc-panel-capture");
        mCaptureThread.start();
    }

    private static Bitmap loadCustomFrame(java.io.File file, int width, int height) {
        android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        options.inSampleSize = 1;
        while (options.outWidth / options.inSampleSize / 2 >= width
                && options.outHeight / options.inSampleSize / 2 >= height) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        Bitmap image = android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (image == null) return null;
        try {
            return ScreenBlur.fitImage(image, width, height);
        } finally {
            image.recycle();
        }
    }

    private void setContentExpanded(boolean expanded) {
        if (mQs instanceof QSPanel) {
            ((QSPanel) mQs).setExpanded(expanded);
        }
    }

    private void updateMusicAnimation() {
        if (mQs instanceof QSPanel) {
            ((QSPanel) mQs).setMusicAnimationPaused(
                    mTouching || mScrollMoving || mPanelMoving || mSettings != null);
        }
        updateGlassState();
    }

    private void updateGlassState() {
        mLiquidGlass.setPanelState(mExpanded && getWindowVisibility() == VISIBLE
                && mSettings == null && !isStockMode()
                && PanelAppearance.get(getContext()).glassEnabled(), mScrollMoving);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mLiquidGlass.attach();
        updateGlassState();
        if (mExpanded) {
            refreshGlassBackground();
        }
    }

    @Override
    public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (mLiquidGlass != null) mLiquidGlass.setWindowVisible(visible);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (mMainHandler == null || mLiquidGlass == null || !mExpanded) return;
        if (visibility != VISIBLE) {
            setContentExpanded(false);
            updateGlassState();
            releaseBackground();
            removeCallbacks(mIdleTrim);
            postDelayed(mIdleTrim, IDLE_TRIM_DELAY_MS);
        } else {
            removeCallbacks(mIdleTrim);
            setContentExpanded(true);
            updateGlassState();
            refreshGlassBackground();
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mTouching = true;
            updateMusicAnimation();
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mTouching = false;
            updateMusicAnimation();
        }
        return handled;
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(mIdleTrim);
        if (mSettings != null && mQs instanceof QSPanel) {
            ((QSPanel) mQs).closePanelSettings();
        }
        removeCallbacks(mScrollIdle);
        releaseBackground();
        mLiquidGlass.detach();
        mTouching = false;
        mScrollMoving = false;
        mPanelMoving = false;
        if (mQs instanceof QSPanel) {
            ((QSPanel) mQs).setMusicAnimationPaused(true);
        }
        super.onDetachedFromWindow();
    }

    public void updateHeaderStatus(String time, int batteryLevel, boolean charging) {
        View header = findViewById(R.id.status_bar_view);
        if (header instanceof com.xtc.statusbar.XtcStatusBarView) {
            ((com.xtc.statusbar.XtcStatusBarView) header).updateStatus(time, batteryLevel, charging);
        }
    }

    public void updateHeaderConnectivity(boolean wifiEnabled, boolean airplaneMode) {
        View header = findViewById(R.id.status_bar_view);
        if (header instanceof com.xtc.statusbar.XtcStatusBarView) {
            com.xtc.statusbar.XtcStatusBarView bar = (com.xtc.statusbar.XtcStatusBarView) header;
            bar.setWifiEnabled(wifiEnabled);
            bar.setAirplaneMode(airplaneMode);
        }
    }

    public void setupContent() {
        int panelMode = PanelAppearance.get(getContext()).panelMode();
        if (!mExpanded && mScroll != null && mQs instanceof QSPanel
                && ((QSPanel) mQs).panelMode() != panelMode) {
            ViewGroup.LayoutParams layout = mQs.getLayoutParams();
            mScroll.removeView(mQs);
            QSPanel replacement = new QSPanel(getContext());
            replacement.setId(R.id.quick_settings_panel);
            mQs = replacement;
            mScroll.addView(replacement, layout);
            mContentConfigured = false;
        }
        if (mContentConfigured) {
            return;
        }
        if (mQs instanceof QSPanel) {
            ((QSPanel) mQs).setup();
        }
        final View header = mHeader;
        if (header == null || mScroll == null) {
            return;
        }
        mContentConfigured = true;
        boolean stock = isStockMode();
        if (header instanceof com.xtc.statusbar.XtcStatusBarView) {
            ((com.xtc.statusbar.XtcStatusBarView) header).setStockMode(stock);
        }
        if (mContentRoot != null) mContentRoot.setAlpha(1f);
        ScrollView page = mScroll;
        android.view.ViewGroup.LayoutParams params = page.getLayoutParams();
        params.height = Math.max(1, screenSize(getContext()).y - (stock ? mStockScrollTop : 0));
        if (params instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) params).topMargin = stock ? mStockScrollTop : 0;
        }
        page.setLayoutParams(params);
        header.bringToFront();
        header.setTranslationY(0f);
        page.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View view, int x, int y, int oldX, int oldY) {
                if (!stock) header.setTranslationY(Math.max(-header.getHeight(), -y));
                if (!mExpanded || stock) {
                    return;
                }
                mScrollMoving = true;
                updateMusicAnimation();
                removeCallbacks(mScrollIdle);
                postDelayed(mScrollIdle, 150L);
            }
        });
        page.scrollTo(0, 0);
    }

    private boolean isStockMode() {
        return mQs instanceof QSPanel && ((QSPanel) mQs).isStockMode();
    }

    private void setStockBackdrop() {
        if (mContentRoot == null) return;
        // The vendor uses the launcher's latest blurred dial wallpaper, otherwise black.
        java.io.File dir = new java.io.File(android.os.Environment.getExternalStorageDirectory(),
                "Android/data/com.xtc.i3launcher/files/xtc/dial/blur_cache");
        Drawable wallpaper = null;
        try {
            java.io.File[] files = dir.listFiles();
            java.io.File latest = null;
            if (files != null) for (java.io.File file : files) {
                if (file.isFile() && (latest == null || file.lastModified() > latest.lastModified())) {
                    latest = file;
                }
            }
            if (latest != null) wallpaper = Drawable.createFromPath(latest.getAbsolutePath());
        } catch (RuntimeException ignored) {
            // The launcher cache may not be accessible on every device.
        }
        mContentRoot.setBackground(wallpaper == null
                ? new android.graphics.drawable.ColorDrawable(Color.BLACK) : wallpaper);
    }

    private static Point screenSize(Context context) {
        WindowManager manager =
                (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        Point size = new Point();
        if (manager != null) {
            manager.getDefaultDisplay().getSize(size);
        }
        return size;
    }
}
