package com.android.systemui.statusbar.phone;

import android.util.Log;
import java.lang.reflect.Method;

/** The same animation hint used by the vendor PanelView. */
final class PanelPerformance {
    private Object mBoost;
    private Method mHint;
    private Method mRelease;
    private boolean mHeld;

    PanelPerformance() {
        try {
            Class<?> type = Class.forName("android.util.BoostFramework");
            mBoost = type.getConstructor().newInstance();
            mHint = type.getMethod("perfHint", int.class, String.class, int.class, int.class);
            mRelease = type.getMethod("perfLockRelease");
        } catch (ReflectiveOperationException | RuntimeException error) {
            mBoost = null;
        }
    }

    void acquire(String packageName) {
        if (mBoost == null || mHeld) {
            return;
        }
        try {
            mHint.invoke(mBoost, 4224, packageName, -1, 3);
            mHeld = true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w("XtcGest", "panel performance hint unavailable", error);
            mBoost = null;
        }
    }

    void release() {
        if (!mHeld) {
            return;
        }
        mHeld = false;
        try {
            mRelease.invoke(mBoost);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w("XtcGest", "panel performance release failed", error);
            mBoost = null;
        }
    }
}
