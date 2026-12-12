package com.android.systemui.statusbar.phone;

import android.app.ActivityManager;
import android.app.TaskStackListener;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.ServiceManager;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;

final class DndBannerController {
    private static final String TAG = "DndBannerController";
    private static final String ZEN_MODE = "zen_mode";
    private static final String LAUNCHER = "com.xtc.i3launcher";
    private static final String FOCUS_PACKAGE = "focus_package";
    private static final long FOCUS_CHECK_INTERVAL_MS = 400;

    private final Context mContext;
    private final ActivityManager mActivityManager;
    private final PowerManager mPowerManager;
    private final SharedPreferences mPrefs;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mRefreshTask = () -> refresh(false);
    private final Runnable mCheckFocus = this::checkFocus;
    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            mHandler.removeCallbacks(mCheckFocus);
            if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                checkFocus();
            }
        }
    };
    private final TaskStackListener mTaskListener = new TaskStackListener() {
        @Override
        public void onTaskStackChanged() {
            mHandler.removeCallbacks(mRefreshTask);
            mHandler.post(mRefreshTask);
        }
    };
    private String mFocusPackage;
    private boolean mTrackFocus;
    private boolean mPollingFocus;
    private Object mTaskService;
    private Method mUnregisterTaskListener;

    DndBannerController(Context context) {
        mContext = context.getApplicationContext();
        mActivityManager = mContext.getSystemService(ActivityManager.class);
        mPowerManager = mContext.getSystemService(PowerManager.class);
        mPrefs = mContext.getSharedPreferences("dnd_banners", Context.MODE_PRIVATE);
        mFocusPackage = mPrefs.getString(FOCUS_PACKAGE, null);
    }

    void start() {
        mContext.getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(ZEN_MODE), false, new ContentObserver(mHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        refresh(false);
                    }
                });
        refresh(true);
    }

    void onLauncherConnected() {
        refresh(true);
    }

    private void refresh(boolean force) {
        boolean enabled = Settings.Global.getInt(mContext.getContentResolver(), ZEN_MODE, 0) != 0;
        setTaskTracking(enabled);
        String next = enabled ? foregroundPackage() : null;
        if (Objects.equals(next, mFocusPackage) && !force) {
            return;
        }
        // The stock receiver mutes popups for the foreground app, not the sender.
        if (next != null) {
            setLauncherFocus(next, true);
        }
        if (mFocusPackage != null && !mFocusPackage.equals(next)) {
            setLauncherFocus(mFocusPackage, false);
        }
        if (!Objects.equals(next, mFocusPackage)) {
            mFocusPackage = next;
            mPrefs.edit().putString(FOCUS_PACKAGE, next).apply();
        }
    }

    private void checkFocus() {
        if (!mPollingFocus || !mPowerManager.isInteractive()) {
            return;
        }
        refresh(false);
        if (mPollingFocus) {
            mHandler.postDelayed(mCheckFocus, FOCUS_CHECK_INTERVAL_MS);
        }
    }

    @SuppressWarnings("deprecation")
    private String foregroundPackage() {
        try {
            List<ActivityManager.RunningTaskInfo> tasks = mActivityManager.getRunningTasks(1);
            if (!tasks.isEmpty() && tasks.get(0).topActivity != null) {
                return tasks.get(0).topActivity.getPackageName();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read foreground task", e);
        }
        return LAUNCHER;
    }

    private void setLauncherFocus(String packageName, boolean enabled) {
        Intent intent = new Intent("com.xtc.i3launcher.action.nodisturb")
                .setComponent(new ComponentName(LAUNCHER, LAUNCHER + ".receiver.NoDisturbReceiver"))
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("packageName", packageName)
                .putExtra("isFocus", enabled);
        mContext.sendBroadcast(intent);
    }

    private void setTaskTracking(boolean enabled) {
        if (enabled == mTrackFocus) {
            return;
        }
        mTrackFocus = enabled;
        if (!enabled && mPollingFocus) {
            mPollingFocus = false;
            mHandler.removeCallbacks(mCheckFocus);
            mContext.unregisterReceiver(mScreenReceiver);
        }
        try {
            if (enabled && mTaskService == null) {
                // Android 10 moved task stack callbacks out of ActivityManager.
                boolean split = Build.VERSION.SDK_INT >= 29;
                Class<?> service = Class.forName(split ? "android.app.IActivityTaskManager"
                        : "android.app.IActivityManager");
                Class<?> listener = Class.forName("android.app.ITaskStackListener");
                IBinder binder = ServiceManager.getService(split ? "activity_task" : "activity");
                Object instance = Class.forName(service.getName() + "$Stub")
                        .getMethod("asInterface", IBinder.class).invoke(null, binder);
                Method unregister = service.getMethod("unregisterTaskStackListener", listener);
                service.getMethod("registerTaskStackListener", listener).invoke(instance, mTaskListener);
                mTaskService = instance;
                mUnregisterTaskListener = unregister;
            } else if (!enabled && mTaskService != null) {
                mUnregisterTaskListener.invoke(mTaskService, mTaskListener);
                mTaskService = null;
                mUnregisterTaskListener = null;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Could not change foreground task tracking", e);
            if (enabled) {
                // Some ROMs hide task callbacks. Check only while DND is on and the screen is awake.
                IntentFilter screen = new IntentFilter(Intent.ACTION_SCREEN_ON);
                screen.addAction(Intent.ACTION_SCREEN_OFF);
                mContext.registerReceiver(mScreenReceiver, screen);
                mPollingFocus = true;
                if (mPowerManager.isInteractive()) {
                    mHandler.postDelayed(mCheckFocus, FOCUS_CHECK_INTERVAL_MS);
                }
            }
        }
    }
}
