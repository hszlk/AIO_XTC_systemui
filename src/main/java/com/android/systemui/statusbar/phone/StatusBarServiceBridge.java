package com.android.systemui.statusbar.phone;

import android.graphics.Rect;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.util.SparseArray;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Uses the ROM's own Binder interface, including its transaction numbering. */
final class StatusBarServiceBridge extends Binder {
    private static final String TAG = "XtcStatusBarService";
    private static final String DESCRIPTOR = "com.android.internal.statusbar.IStatusBar";
    private static final int STATUS_BAR_WINDOW = 1;
    private static final int WINDOW_SHOWING = 0;
    private static final int WINDOW_HIDDEN = 2;
    private static final int W4_DISABLE_EXPAND = 0x00010000;
    private static final int W4_TRANSIENT_BARS = 0x0c000000;
    private static final int W4_STATUS_BAR_UNHIDE = 0x10000000;
    private static final String STATUS_BAR_SERVICE = "com.android.internal.statusbar.IStatusBarService";
    private static final String WINDOW_MANAGER = "android.view.IWindowManager";
    // XTC's SDK 30 framework.jar AIDL ABI. Other SDKs use their own Stub.
    private static final int W5_REGISTER_STATUS_BAR = 14;
    private static final int W5_HIDE_TRANSIENT_BARS = 67;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final SparseArray<String> mTransactions = new SparseArray<>();
    private final XTCPanelView mPanel;
    private final boolean mW4 = Build.VERSION.SDK_INT < 30;
    private boolean mTransientShown;
    private int mWindowState = -1;
    private int mW4WindowState = WINDOW_SHOWING;
    private int mW4Visibility;
    private int mW4ReportedVisibility;
    private int mW4Disabled;
    private Object mW4WindowManager;
    private Method mW4ReportVisibility;

    StatusBarServiceBridge(XTCPanelView panel) {
        mPanel = panel;
        if (mW4) {
            // Oreo compares the attached descriptor before creating the proxy.
            attachInterface(null, DESCRIPTOR);
        }
    }

    boolean register() {
        try {
            if (Build.VERSION.SDK_INT == 30) {
                registerW5();
                Log.i(TAG, "registered ROM status bar callbacks, W4=false (XTC SDK 30)");
                return true;
            }
            Class<?> callback = Class.forName(DESCRIPTOR);
            Class<?> stub = Class.forName(DESCRIPTOR + "$Stub");
            for (Field field : stub.getDeclaredFields()) {
                if (field.getName().startsWith("TRANSACTION_")) {
                    field.setAccessible(true);
                    mTransactions.put(field.getInt(null),
                            field.getName().substring("TRANSACTION_".length()));
                }
            }
            if (mTransactions.size() == 0) {
                throw new IllegalStateException("ROM status bar transactions unavailable");
            }
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "statusbar");
            Class<?> service = Class.forName(
                    "com.android.internal.statusbar.IStatusBarService");
            Object manager = Class.forName(service.getName() + "$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, binder);
            Object endpoint = stub.getMethod("asInterface", IBinder.class)
                    .invoke(null, this);
            if (mW4) {
                registerW4(service, callback, manager, endpoint);
            } else {
                service.getMethod("registerStatusBar", callback).invoke(manager, endpoint);
            }
            Log.i(TAG, "registered ROM status bar callbacks, W4=" + mW4);
            return true;
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            Log.w(TAG, "ROM status bar registration unavailable", error);
            return false;
        }
    }

    private void registerW5() throws ReflectiveOperationException, RemoteException {
        // ART can filter the Stub's TRANSACTION_* fields out of reflection.
        mTransactions.put(4, "animateExpandNotificationsPanel");
        mTransactions.put(5, "animateExpandSettingsPanel");
        mTransactions.put(6, "animateCollapsePanels");
        mTransactions.put(7, "togglePanel");
        mTransactions.put(11, "setWindowState");
        mTransactions.put(47, "showTransient");

        IBinder service = getRomService("statusbar", STATUS_BAR_SERVICE);
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(STATUS_BAR_SERVICE);
            data.writeStrongBinder(this);
            if (!service.transact(W5_REGISTER_STATUS_BAR, data, reply, 0)) {
                throw new RemoteException("W5 registerStatusBar transaction not supported");
            }
            reply.readException();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static IBinder getRomService(String name, String descriptor)
            throws ReflectiveOperationException, RemoteException {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, name);
        if (binder == null || !descriptor.equals(binder.getInterfaceDescriptor())) {
            throw new RemoteException("ROM service unavailable: " + name);
        }
        return binder;
    }

    private void registerW4(Class<?> service, Class<?> callback, Object manager, Object endpoint)
            throws ReflectiveOperationException {
        Class<?> window = Class.forName("android.view.IWindowManager");
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "window");
        mW4WindowManager = Class.forName(window.getName() + "$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, binder);
        mW4ReportVisibility = window.getMethod("statusBarVisibilityChanged", int.class);

        int[] switches = new int[9];
        service.getMethod("registerStatusBar", callback, List.class, List.class,
                int[].class, List.class, Rect.class, Rect.class).invoke(manager, endpoint,
                new ArrayList<String>(), new ArrayList<>(), switches,
                new ArrayList<IBinder>(), new Rect(), new Rect());
        mW4Disabled = switches[0];
        mHandler.post(() -> onW4Visibility(switches[1], -1));
    }

    void onPanelCollapsed() {
        mTransientShown = false;
        if (mW4) {
            onW4Visibility(0, W4_TRANSIENT_BARS);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT == 30) {
                hideW5TransientBars();
                return;
            }
            Class<?> type = Class.forName("android.view.IWindowManager");
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "window");
            Object service = Class.forName(type.getName() + "$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, binder);
            type.getMethod("hideTransientBars", int.class).invoke(service, 0);
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            Log.w(TAG, "could not hide transient status bar", error);
        }
    }

    private void hideW5TransientBars() throws ReflectiveOperationException, RemoteException {
        IBinder service = getRomService("window", WINDOW_MANAGER);
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(WINDOW_MANAGER);
            data.writeInt(0); // Default display.
            if (!service.transact(W5_HIDE_TRANSIENT_BARS, data, null, IBinder.FLAG_ONEWAY)) {
                throw new RemoteException("W5 hideTransientBars transaction not supported");
            }
        } finally {
            data.recycle();
        }
    }

    private void onW4Visibility(int visibility, int mask) {
        mW4Visibility = ((mW4Visibility & ~mask) | (visibility & mask)) & ~W4_STATUS_BAR_UNHIDE;
        if (mW4ReportVisibility == null || mW4ReportedVisibility == mW4Visibility) {
            return;
        }
        try {
            // Reporting visibility without UNHIDE acknowledges the ROM's transient show.
            mW4ReportVisibility.invoke(mW4WindowManager, mW4Visibility);
            mW4ReportedVisibility = mW4Visibility;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not report W4 status bar visibility", error);
        }
    }

    private void onW4WindowState(int window, int state) {
        if (window != STATUS_BAR_WINDOW || mW4WindowState == state) {
            return;
        }
        mW4WindowState = state;
        Log.d(TAG, "W4 status bar state=" + state);
        if (state == WINDOW_SHOWING) {
            if (!mTransientShown) {
                mTransientShown = true;
                expandW4();
            }
        } else if (state == WINDOW_HIDDEN && mPanel.isExpanded()) {
            mPanel.collapse();
        }
    }

    private void expandW4() {
        if ((mW4Disabled & W4_DISABLE_EXPAND) != 0 || mPanel.isTouchDisabled()) {
            onPanelCollapsed();
        } else if (!mPanel.isExpanded()) {
            mPanel.expand();
        }
    }

    private void onWindowState(int window, int state) {
        if (window != 1 || mWindowState == state) {
            return;
        }
        mWindowState = state;
        if (state == 0 && !mTransientShown) {
            mTransientShown = true;
            mPanel.expand();
        } else if (state == 2 && mPanel.isExpanded()) {
            mPanel.collapse();
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == INTERFACE_TRANSACTION) {
            if (reply != null) {
                reply.writeString(DESCRIPTOR);
            }
            return true;
        }
        final String command = mTransactions.get(code);
        if (command == null) {
            return super.onTransact(code, data, reply, flags);
        }
        data.enforceInterface(DESCRIPTOR);
        if (mW4) {
            dispatchW4(command, data);
        } else if (command.equals("showTransient")) {
            final int display = data.readInt();
            data.createIntArray();
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (display == 0) {
                        Log.i(TAG, "showTransient");
                        mTransientShown = true;
                        mPanel.expand();
                    }
                }
            });
        } else if (command.equals("setWindowState")) {
            final int display = data.readInt();
            final int window = data.readInt();
            final int state = data.readInt();
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (display == 0) {
                        Log.i(TAG, "setWindowState window=" + window + " state=" + state);
                        onWindowState(window, state);
                    }
                }
            });
        } else if (command.equals("animateExpandNotificationsPanel")
                || command.equals("animateExpandSettingsPanel")
                || command.equals("animateCollapsePanels")
                || command.equals("togglePanel")) {
            Log.i(TAG, command);
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (command.equals("animateCollapsePanels")
                            || (command.equals("togglePanel") && mPanel.isExpanded())) {
                        mPanel.collapse();
                    } else {
                        mPanel.expand();
                    }
                }
            });
        } else if (Log.isLoggable("XtcTouch", Log.DEBUG)) {
            Log.d(TAG, "callback " + command);
        }
        // The vendor's XtcIStatusBar also leaves unrelated callbacks empty.
        if (reply != null) {
            reply.writeNoException();
        }
        return true;
    }

    private void dispatchW4(String command, Parcel data) {
        switch (command) {
            case "setSystemUiVisibility": {
                int visibility = data.readInt();
                data.readInt(); // Fullscreen stack visibility.
                data.readInt(); // Docked stack visibility.
                int mask = data.readInt();
                mHandler.post(() -> onW4Visibility(visibility, mask));
                break;
            }
            case "setWindowState": {
                int window = data.readInt();
                int state = data.readInt();
                mHandler.post(() -> onW4WindowState(window, state));
                break;
            }
            case "disable": {
                int disabled = data.readInt();
                mHandler.post(() -> {
                    mW4Disabled = disabled;
                    if ((disabled & W4_DISABLE_EXPAND) != 0 && mPanel.isExpanded()) {
                        mPanel.collapse();
                    }
                });
                break;
            }
            case "animateExpandNotificationsPanel":
            case "animateExpandSettingsPanel":
                mHandler.post(this::expandW4);
                break;
            case "animateCollapsePanels":
                mHandler.post(mPanel::collapse);
                break;
            case "togglePanel":
                mHandler.post(() -> {
                    if (mPanel.isExpanded()) {
                        mPanel.collapse();
                    } else {
                        expandW4();
                    }
                });
                break;
            default:
                break;
        }
    }
}
