package com.android.systemui.qs;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.CheckedTextView;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;

import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

final class AppShortcutsView extends HorizontalScrollView implements LiquidGlass.Host {
    private static final int MATCH = LayoutParams.MATCH_PARENT;
    private static final int WRAP = LayoutParams.WRAP_CONTENT;
    private static final String APPS = "apps";

    private final LinearLayout mRow;
    private final SharedPreferences mPrefs;
    private final PackageManager mPackages;
    private final Runnable mOpenPicker;
    private final Runnable mCollapse;
    private final Runnable mEnterEditing;
    private final LiquidGlass.Surface mGlass = new LiquidGlass.Surface(this, LiquidGlass.Kind.PILL, true);
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, ComponentName> mSelected = new LinkedHashMap<>();
    private final ArrayList<App> mApps = new ArrayList<>();
    private final int mTouchSlop;
    private boolean mLoaded;
    private volatile int mLoadGeneration;
    private boolean mEditing;
    private float mDownX, mDownY, mTouchX;
    private boolean mAxisLocked, mVertical, mTouchActive;
    private View mAdd;
    private AppSlot mDragged;
    private int mDragTarget;
    private float mDragOffset, mDragStartX;
    private boolean mReordering;
    private final Runnable mEdgeScroll = this::scrollWhileDragging;

    AppShortcutsView(Context context, Runnable openPicker, Runnable collapse, Runnable enterEditing) {
        super(context);
        mOpenPicker = openPicker;
        mCollapse = collapse;
        mEnterEditing = enterEditing;
        mPackages = context.getPackageManager();
        mPrefs = context.getSharedPreferences("qs_app_shortcuts", Context.MODE_PRIVATE);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setFillViewport(true);
        setWillNotDraw(false);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(8));
            }
        });
        setClipToOutline(true);
        mRow = new LinearLayout(context);
        mRow.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        mRow.setGravity(Gravity.CENTER);
        mRow.setClipChildren(false);
        addView(mRow, new LayoutParams(WRAP, MATCH));
        setVisibility(GONE);
        try {
            JSONArray saved = new JSONArray(mPrefs.getString(APPS, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                ComponentName component = ComponentName.unflattenFromString(saved.optString(i));
                if (component != null) {
                    mSelected.put(component.getPackageName(), component);
                }
            }
        } catch (JSONException ignored) {
        }
    }

    void loadSavedApps() {
        if (mLoaded || mSelected.isEmpty()) {
            return;
        }
        mLoaded = true;
        final int generation = ++mLoadGeneration;
        List<ComponentName> components = new ArrayList<>(mSelected.values());
        new Thread(() -> {
            ArrayList<App> restored = new ArrayList<>();
            for (ComponentName component : components) {
                if (generation != mLoadGeneration) return;
                try {
                    ActivityInfo info = mPackages.getActivityInfo(component, 0);
                    if (info.enabled && info.applicationInfo.enabled) {
                        restored.add(new App(info, info.loadLabel(mPackages), info.loadIcon(mPackages)));
                    }
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                }
            }
            mUi.post(() -> {
                if (generation != mLoadGeneration || !isAttachedToWindow()) return;
                LinkedHashMap<ComponentName, App> available = new LinkedHashMap<>();
                for (App app : restored) {
                    available.put(app.component, app);
                }
                for (App app : mApps) {
                    available.put(app.component, app);
                }
                mApps.clear();
                for (ComponentName component : mSelected.values()) {
                    App app = available.get(component);
                    if (app != null) {
                        mApps.add(app);
                    }
                }
                rebuild();
            });
        }, "qs-saved-apps").start();
    }

    void releaseIdleIcons() {
        ++mLoadGeneration;
        mLoaded = false;
        mTouchActive = false;
        finishReorder(false);
        mApps.clear();
        mRow.removeAllViews();
        mAdd = null;
        setVisibility(GONE);
    }

    void setEditing(boolean editing) {
        if (mEditing != editing) {
            if (!editing) finishReorder(false);
            mEditing = editing;
            updateEditing();
        }
    }

    private void rebuild() {
        finishReorder(false);
        mRow.removeAllViews();
        mAdd = null;
        for (App app : mApps) {
            mRow.addView(new AppSlot(app), slotParams());
        }
        updateEditing();
    }

    private void updateEditing() {
        if (mEditing && mAdd == null) {
            mAdd = new Ball("添加应用", null, false);
            mAdd.setOnClickListener(v -> {
                pulseAtBall(v);
                mOpenPicker.run();
            });
            mRow.addView(mAdd, 0, slotParams());
        } else if (!mEditing && mAdd != null) {
            mRow.removeView(mAdd);
            mAdd = null;
        }
        for (int i = mEditing ? 1 : 0; i < mRow.getChildCount(); i++) {
            ((AppSlot) mRow.getChildAt(i)).setEditing(mEditing);
        }
        setVisibility(mRow.getChildCount() == 0 ? GONE : VISIBLE);
    }

    private int slotWidth(int width) {
        return Math.max(1, (width - 2 * dp(2)) / 5);
    }

    private LinearLayout.LayoutParams slotParams() {
        return new LinearLayout.LayoutParams(slotWidth(getMeasuredWidth()), MATCH);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = slotWidth(MeasureSpec.getSize(widthSpec));
        for (int i = 0; i < mRow.getChildCount(); i++) {
            mRow.getChildAt(i).getLayoutParams().width = width;
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        mGlass.setBounds(1, 1, getWidth() - 1, getHeight() - 1, dp(8));
        if (mDragged != null) moveDragged();
        updateScales();
    }

    @Override
    protected void onScrollChanged(int x, int y, int oldX, int oldY) {
        super.onScrollChanged(x, y, oldX, oldY);
        if (mDragged != null) moveDragged();
        updateScales();
        invalidate();
    }

    @Override
    public LiquidGlass.Surface getGlassSurface() {
        return mGlass;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int restore = canvas.save();
        canvas.translate(getScrollX(), 0);
        mGlass.draw(canvas, false);
        canvas.restoreToCount(restore);
    }

    private void pulseAtBall(View ball) {
        Ball target = (Ball) ball;
        if (target.mBeganWithTouch) {
            mGlass.pulse(target.mTapX, target.mTapY);
            target.mBeganWithTouch = false;
            return;
        }
        float x = ball.getX() + ball.getWidth() * 0.5f + mRow.getX() - getScrollX();
        float y = ball.getY() + ball.getHeight() * 0.5f + mRow.getY();
        if (ball.getParent() instanceof AppSlot) {
            View slot = (View) ball.getParent();
            x += slot.getX();
            y += slot.getY();
        }
        mGlass.pulse(x, y);
    }

    private void updateScales() {
        float half = Math.max(1f, getWidth() * 0.5f);
        float center = getScrollX() + half;
        for (int i = 0; i < mRow.getChildCount(); i++) {
            View slot = mRow.getChildAt(i);
            float x = slotCenter(slot) + slot.getTranslationX();
            float distance = Math.min(1f, Math.abs(x - center) / half);
            float scale = slot == mDragged ? 1f : 1f - 0.23f * distance;
            View ball = slot instanceof AppSlot ? ((AppSlot) slot).mBall : slot;
            ball.setScaleX(scale);
            ball.setScaleY(scale);
        }
    }

    private float slotCenter(View slot) {
        return mRow.getLeft() + slot.getLeft() + slot.getWidth() * 0.5f;
    }

    private void launch(App app) {
        try {
            getContext().startActivity(Intent.makeMainActivity(app.component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            mCollapse.run();
        } catch (ActivityNotFoundException | SecurityException failure) {
            Toast.makeText(getContext(), "无法打开应用", Toast.LENGTH_SHORT).show();
        }
    }

    private void remove(App app) {
        mSelected.remove(app.component.getPackageName());
        mApps.remove(app);
        saveOrder();
        rebuild();
    }

    private void toggle(App app) {
        String key = app.component.getPackageName();
        if (mSelected.remove(key) != null) {
            mApps.removeIf(item -> item.component.getPackageName().equals(key));
        } else {
            mSelected.put(key, app.component);
            mApps.add(new App(app.component, app.label, app.loadIcon(mPackages)));
        }
        saveOrder();
        rebuild();
    }

    private void saveOrder() {
        JSONArray entries = new JSONArray();
        for (ComponentName component : mSelected.values()) {
            entries.put(component.flattenToShortString());
        }
        mPrefs.edit().putString(APPS, entries.toString()).apply();
    }

    private boolean startReorder(AppSlot slot) {
        if (mDragged != null || mVertical) return false;
        if (!mEditing) {
            mEnterEditing.run();
            setEditing(true);
        }
        if (!mTouchActive) return true;
        mDragged = slot;
        mDragTarget = mApps.indexOf(slot.mApp);
        mDragOffset = slotCenter(slot) - getScrollX() - mTouchX;
        mDragStartX = mTouchX;
        mReordering = false;
        slot.setTranslationZ(dp(4));
        getParent().requestDisallowInterceptTouchEvent(true);
        moveDragged();
        updateScales();
        return true;
    }

    private void moveDragged() {
        int from = mRow.indexOfChild(mDragged);
        int to = from;
        float x = getScrollX() + mTouchX + mDragOffset;
        if (mReordering) {
            float nearest = Float.MAX_VALUE;
            for (int i = 1; i < mRow.getChildCount(); i++) {
                float distance = Math.abs(x - slotCenter(mRow.getChildAt(i)));
                if (distance < nearest) {
                    nearest = distance;
                    to = i;
                }
            }
        }
        mDragTarget = to - 1;
        for (int i = 1; i < mRow.getChildCount(); i++) {
            View slot = mRow.getChildAt(i);
            slot.setTranslationX(i == from ? x - slotCenter(slot)
                    : (i > from && i <= to) ? -slot.getWidth()
                    : (i < from && i >= to) ? slot.getWidth() : 0f);
        }
    }

    private void scrollWhileDragging() {
        if (mDragged == null) return;
        int edge = dp(19);
        int step = mTouchX < edge ? -dp(3) : mTouchX > getWidth() - edge ? dp(3) : 0;
        int before = getScrollX();
        if (step != 0) {
            scrollTo(before + step, 0);
            if (before != getScrollX()) postOnAnimation(mEdgeScroll);
        }
    }

    private void finishReorder(boolean drop) {
        if (mDragged == null) return;
        removeCallbacks(mEdgeScroll);
        int from = mApps.indexOf(mDragged.mApp);
        int to = mDragTarget;
        mDragged.setTranslationZ(0f);
        mDragged = null;
        for (int i = 1; i < mRow.getChildCount(); i++) {
            mRow.getChildAt(i).setTranslationX(0f);
        }
        if (drop && from >= 0 && to >= 0 && to < mApps.size() && from != to) {
            mApps.add(to, mApps.remove(from));
            LinkedHashMap<String, ComponentName> ordered = new LinkedHashMap<>();
            for (App app : mApps) {
                ordered.put(app.component.getPackageName(), app.component);
            }
            mSelected.forEach(ordered::putIfAbsent);
            mSelected.clear();
            mSelected.putAll(ordered);
            saveOrder();
            rebuild();
        }
        updateScales();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        mTouchX = event.getX();
        if (action == MotionEvent.ACTION_DOWN) mTouchActive = true;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mTouchActive = false;
        }
        if (mDragged != null) {
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                mReordering |= Math.abs(mTouchX - mDragStartX) > mTouchSlop;
                moveDragged();
                updateScales();
            }
            if (action == MotionEvent.ACTION_MOVE && mReordering) {
                removeCallbacks(mEdgeScroll);
                postOnAnimation(mEdgeScroll);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_POINTER_DOWN) {
                cancelChildTouch(event);
                finishReorder(action == MotionEvent.ACTION_UP && mReordering);
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            mDownX = event.getX();
            mDownY = event.getY();
            mAxisLocked = mVertical = false;
            android.view.ViewParent ancestor = getParent();
            while (ancestor != null && !(ancestor instanceof QsOutCanScrollView)) {
                ancestor = ancestor.getParent();
            }
            if (ancestor != null) {
                ((QsOutCanScrollView) ancestor).keepShortcutGestureInPage();
            }
            getParent().requestDisallowInterceptTouchEvent(true);
        } else if (action == MotionEvent.ACTION_MOVE && !mAxisLocked) {
            float dx = Math.abs(event.getX() - mDownX);
            float dy = Math.abs(event.getY() - mDownY);
            if (Math.max(dx, dy) > mTouchSlop) {
                mAxisLocked = true;
                if (dy > dx || (!canScrollHorizontally(-1) && !canScrollHorizontally(1))) {
                    mVertical = true;
                    cancelChildTouch(event);
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
        }
        return mVertical || super.dispatchTouchEvent(event);
    }

    private void cancelChildTouch(MotionEvent event) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    @Override
    protected void onDetachedFromWindow() {
        mTouchActive = false;
        finishReorder(false);
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !mAxisLocked) {
            return false;
        }
        return super.onInterceptTouchEvent(event);
    }

    private int dp(float size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private final class AppSlot extends FrameLayout {
        final App mApp;
        final Ball mBall;
        final Ball mRemove;

        AppSlot(App app) {
            super(AppShortcutsView.this.getContext());
            mApp = app;
            mBall = new Ball(app.label,
                    app.icon == null ? mPackages.getDefaultActivityIcon() : app.icon, false);
            mBall.setOnClickListener(v -> {
                if (!mEditing) {
                    pulseAtBall(v);
                    launch(app);
                }
            });
            mBall.setOnLongClickListener(v -> startReorder(this));
            addView(mBall, new LayoutParams(MATCH, MATCH));
            mRemove = new Ball("删除 " + app.label, null, true);
            mRemove.setOnClickListener(v -> {
                pulseAtBall(v);
                remove(app);
            });
            addView(mRemove, new LayoutParams(dp(19), dp(19), Gravity.TOP | Gravity.RIGHT));
        }

        void setEditing(boolean editing) {
            mRemove.setVisibility(editing ? VISIBLE : GONE);
        }
    }

    private final class Ball extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Drawable mIcon;
        private final boolean mRemove;
        private boolean mBeganWithTouch;
        private float mTapX, mTapY;

        Ball(String label, Drawable icon, boolean remove) {
            super(AppShortcutsView.this.getContext());
            setContentDescription(label);
            setFocusable(true);
            mRemove = remove;
            Drawable.ConstantState state = icon == null ? null : icon.getConstantState();
            mIcon = state == null ? icon : state.newDrawable(getResources()).mutate();
            mPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return android.widget.ImageButton.class.getName();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                mBeganWithTouch = true;
                mTapX = mDownX;
                mTapY = mDownY;
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                mBeganWithTouch = false;
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            if (mIcon != null) {
                int half = Math.min(dp(10), Math.min(width, height) * 3 / 8);
                mIcon.setBounds(width / 2 - half, height / 2 - half,
                        width / 2 + half, height / 2 + half);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float x = getWidth() * 0.5f, y = getHeight() * 0.5f;
            if (mRemove) {
                mPaint.setColor(0xFFF12336);
                canvas.drawCircle(x, y, dp(6), mPaint);
                mPaint.setColor(0xFFFFFFFF);
                mPaint.setStrokeWidth(dp(1.5f));
                canvas.drawLine(x - dp(3), y, x + dp(3), y, mPaint);
                return;
            }
            PanelAppearance appearance = PanelAppearance.get(getContext());
            int foreground = LiquidGlass.foreground(false);
            float radius = Math.max(0f, Math.min(dp(14), Math.min(x, y) - dp(1)));
            if (mIcon != null) {
                mPaint.setColor(appearance.lightText() ? 0x31FFFFFF : 0x24FFFFFF);
                canvas.drawCircle(x, y, radius, mPaint);
            }
            if (isPressed() || isFocused()) {
                mPaint.setColor(0x36FFFFFF);
                canvas.drawCircle(x, y, radius, mPaint);
            }
            if (mIcon != null) {
                mIcon.draw(canvas);
            } else {
                float arm = radius * 0.5f;
                mPaint.setColor(foreground);
                mPaint.setStrokeWidth(dp(1.5f));
                mPaint.setStyle(Paint.Style.STROKE);
                canvas.drawCircle(x, y, radius - dp(1), mPaint);
                mPaint.setStyle(Paint.Style.FILL);
                canvas.drawLine(x - arm, y, x + arm, y, mPaint);
                canvas.drawLine(x, y - arm, x, y + arm, mPaint);
            }
        }
    }

    private static final class App {
        final ComponentName component;
        final String label;
        final ActivityInfo info;
        final Drawable icon;

        App(ActivityInfo info, CharSequence label, Drawable icon) {
            this.info = info;
            component = new ComponentName(info.packageName, info.name);
            this.label = TextUtils.isEmpty(label) ? info.packageName : label.toString();
            this.icon = icon;
        }

        App(ComponentName component, String label, Drawable icon) {
            this.component = component;
            this.label = label;
            this.icon = icon;
            info = null;
        }

        Drawable loadIcon(PackageManager packages) {
            return icon != null || info == null ? icon : info.loadIcon(packages);
        }
    }

    Picker createPicker(Runnable close) {
        return new Picker(close);
    }

    final class Picker extends LinearLayout {
        private final ListView mList;
        private final TextView mEmpty;

        Picker(Runnable close) {
            super(AppShortcutsView.this.getContext());
            setOrientation(VERTICAL);
            setBackgroundColor(0xFF000000);
            setClickable(true);
            Context context = getContext();
            LinearLayout toolbar = new LinearLayout(context);
            TextView title = new TextView(context);
            title.setText("应用快捷栏");
            title.setTextSize(16);
            title.setTextColor(0xFFFFFFFF);
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setPadding(dp(10), 0, 0, 0);
            toolbar.addView(title, new LayoutParams(0, MATCH, 1f));
            TextView done = new TextView(context);
            done.setText("完成");
            done.setTextColor(LiquidGlass.ACTIVE_COLOR);
            done.setGravity(Gravity.CENTER);
            done.setOnClickListener(v -> close.run());
            toolbar.addView(done, new LayoutParams(dp(54), MATCH));
            addView(toolbar, new LayoutParams(MATCH, dp(42)));

            mEmpty = new TextView(context);
            mEmpty.setText("正在加载");
            mEmpty.setTextColor(0xFFB8BDC3);
            mEmpty.setGravity(Gravity.CENTER);
            addView(mEmpty, new LayoutParams(MATCH, WRAP));
            mList = new ListView(context);
            addView(mList, new LayoutParams(MATCH, 0, 1f));
            mList.setEmptyView(mEmpty);
        }

        void loadApps() {
            new Thread(() -> {
                LinkedHashMap<String, App> available = new LinkedHashMap<>();
                try {
                    Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                    for (ResolveInfo result : mPackages.queryIntentActivities(launcher, 0)) {
                        ActivityInfo info = result.activityInfo;
                        if (info != null && !getContext().getPackageName().equals(info.packageName)
                                && info.exported && !available.containsKey(info.packageName)) {
                            available.put(info.packageName, new App(info, result.loadLabel(mPackages), null));
                        }
                    }
                } catch (RuntimeException ignored) {
                }
                List<App> apps = new ArrayList<>(available.values());
                Collator collator = Collator.getInstance();
                apps.sort((a, b) -> collator.compare(a.label, b.label));
                mUi.post(() -> {
                    if (isAttachedToWindow()) {
                        showApps(apps);
                    }
                });
            }, "qs-app-picker").start();
        }

        private void showApps(List<App> apps) {
            mEmpty.setText("没有可添加的应用");
            BaseAdapter adapter = new BaseAdapter() {
                @Override public int getCount() { return apps.size(); }
                @Override public App getItem(int position) { return apps.get(position); }
                @Override public long getItemId(int position) { return position; }

                @Override
                public View getView(int position, View view, ViewGroup parent) {
                    CheckedTextView row = view == null ? new CheckedTextView(getContext())
                            : (CheckedTextView) view;
                    if (view == null) {
                        row.setCheckMarkDrawable(android.R.drawable.checkbox_on_background);
                        row.setCheckMarkTintList(new android.content.res.ColorStateList(
                                new int[][] {{android.R.attr.state_checked}, new int[0]},
                                new int[] {LiquidGlass.ACTIVE_COLOR, 0xFF666A70}));
                        row.setTextColor(0xFFF3F5F7);
                        row.setTextSize(14);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setMinHeight(dp(42));
                        row.setPadding(dp(10), dp(4), dp(10), dp(4));
                    }
                    App app = getItem(position);
                    row.setText(app.label);
                    row.setChecked(mSelected.containsKey(app.component.getPackageName()));
                    return row;
                }
            };
            mList.setAdapter(adapter);
            mList.setOnItemClickListener((parent, view, position, id) -> {
                toggle(apps.get(position));
                adapter.notifyDataSetChanged();
            });
        }
    }
}
