package com.android.systemui.flashlight;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

/** Temporarily suppresses the Z10's two stock flip-camera triggers. */
public final class TorchFlipGuard {
    private static final String TAG = "TorchFlipGuard";
    private static final String HALL_FUNCTION = "persist.sys.hall.fun";
    private static final String SNAPSHOT = "persist.sys.hall.snapshot";
    private static final String PHOTO = "take_photo";
    private static final String NONE = "none";
    private static final String SNAPSHOT_OFF = "false";

    private final Context mContext;
    private final SharedPreferences mRecovery;

    private TorchFlipGuard(Context context) {
        mContext = context;
        mRecovery = context.createDeviceProtectedStorageContext()
                .getSharedPreferences("torch_flip_restore", Context.MODE_PRIVATE);
    }

    static TorchFlipGuard forDevice(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 30) return null;
        try {
            return "ND08".equalsIgnoreCase(getProperty("ro.product.innermodel"))
                    ? new TorchFlipGuard(context) : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "Cannot identify flip-camera device", e);
            return null;
        }
    }

    public static void recover(Context context) {
        if (FlashlightStatus.isTorchOn()) return;
        TorchFlipGuard guard = forDevice(context);
        if (guard != null) guard.restore();
    }

    void suppress() {
        try {
            // Journal the settings before changing them so a process restart can restore them.
            if (!mRecovery.contains(HALL_FUNCTION) && PHOTO.equals(getHallFunction())
                    && mRecovery.edit().putString(HALL_FUNCTION, PHOTO).commit()) {
                setHallFunction(NONE);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "Cannot pause flip camera", e);
        }
        try {
            if (!mRecovery.contains(SNAPSHOT) && (boolean) systemProperties()
                    .getMethod("getBoolean", String.class, boolean.class)
                    .invoke(null, SNAPSHOT, false)) {
                String value = getProperty(SNAPSHOT);
                if (mRecovery.edit().putString(SNAPSHOT, value).commit()) {
                    setProperty(SNAPSHOT, SNAPSHOT_OFF);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "Cannot pause flip snapshot", e);
        }
    }

    void restore() {
        String function = mRecovery.getString(HALL_FUNCTION, null);
        if (function != null) {
            try {
                String current = getHallFunction();
                if (NONE.equals(current)) {
                    setHallFunction(function);
                    current = getHallFunction();
                }
                if (current != null && !NONE.equals(current)) {
                    mRecovery.edit().remove(HALL_FUNCTION).apply();
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "Cannot restore flip camera", e);
            }
        }
        String snapshot = mRecovery.getString(SNAPSHOT, null);
        if (snapshot != null) {
            try {
                if (SNAPSHOT_OFF.equals(getProperty(SNAPSHOT))) {
                    setProperty(SNAPSHOT, snapshot);
                }
                mRecovery.edit().remove(SNAPSHOT).apply();
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "Cannot restore flip snapshot", e);
            }
        }
    }

    private String getHallFunction() {
        return Settings.System.getString(mContext.getContentResolver(), HALL_FUNCTION);
    }

    private static void setHallFunction(String key) throws ReflectiveOperationException {
        Object manager = Class.forName("android.app.ActivityManagerNative")
                .getMethod("getDefault").invoke(null);
        Class.forName("android.app.IActivityManager")
                .getMethod("requestHallEvent", String.class, String.class)
                .invoke(manager, HALL_FUNCTION, key);
    }

    private static Class<?> systemProperties() throws ClassNotFoundException {
        return Class.forName("android.os.SystemProperties");
    }

    private static String getProperty(String key) throws ReflectiveOperationException {
        return (String) systemProperties().getMethod("get", String.class).invoke(null, key);
    }

    private static void setProperty(String key, String value) throws ReflectiveOperationException {
        systemProperties().getMethod("set", String.class, String.class).invoke(null, key, value);
    }
}
