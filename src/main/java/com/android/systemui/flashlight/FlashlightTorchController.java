package com.android.systemui.flashlight;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Hardware torch controller for W5 (Android 11 / API 30) - the public-API
 * equivalent of the vendor {@code statusbar.policy.q}
 * (TorchFlashlightControllerImpl).
 *
 * Vendor reference behaviour reproduced here:
 *  - torch camera discovery: {@code CameraCharacteristics.FLASH_INFO_AVAILABLE}
 *    plus {@code LENS_FACING == BACK} (the vendor
 *    {@code FlashlightControllerDelegate.getTorchCameraId} rule); if the device
 *    exposes no back camera, the first flash-capable camera is used as a
 *    fallback;
 *  - ON/OFF through {@code CameraManager.setTorchMode(cameraId, enabled)};
 *  - camera occupancy / conflict handling through
 *    {@code CameraManager.registerTorchCallback}: when another client takes the
 *    camera the vendor callback {@code onTorchModeUnavailable} turns the light
 *    off, notifies the UI and shows
 *    {@code R.string.interrupt_flashlight_when_use_camera}; a failed
 *    {@code setTorchMode} maps to
 *    {@code R.string.no_flashlight_when_use_camera};
 *  - the vendor also listens to phone calls / hall switch / torch callbacks; the
 *    rebuild keeps the torch callback (the only public-API occupancy signal) and
 *    leaves call/hall handling to the vendor framework layer, which is not part
 *    of this APK.
 *
 * This is an independent implementation living in the flashlight package (the
 * screen-record camera monitor is intentionally not reused or modified).
 */
public final class FlashlightTorchController {

    private static final String TAG = "FlashlightTorch";

    /** Notifications are delivered on the main thread. */
    public interface Listener {
        /** False when another client occupies the camera (torch unavailable). */
        void onTorchAvailabilityChanged(boolean available);

        /** The torch mode changed (also fired when the framework forces it off). */
        void onTorchStateChanged(boolean enabled);
    }

    private static volatile FlashlightTorchController sInstance;

    private final CameraManager mCameraManager;
    private final Handler mHandler;
    private final TorchFlipGuard mFlipGuard;
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();
    private final String mTorchId;

    private volatile boolean mAvailable = true;
    private volatile boolean mEnabled;
    private boolean mCallbackRegistered;
    private final Runnable mRestoreFlip = this::restoreFlipIfOff;

    private final CameraManager.TorchCallback mTorchCallback = new CameraManager.TorchCallback() {
        @Override
        public void onTorchModeUnavailable(String cameraId) {
            if (!isOurTorch(cameraId)) {
                return;
            }
            Log.d(TAG, "onTorchModeUnavailable: " + cameraId);
            mAvailable = false;
            if (mEnabled) {
                mEnabled = false;
                notifyTorchState(false);
            }
            scheduleFlipRestore();
            notifyAvailability(false);
        }

        @Override
        public void onTorchModeChanged(String cameraId, boolean enabled) {
            if (!isOurTorch(cameraId)) {
                return;
            }
            Log.d(TAG, "onTorchModeChanged: " + cameraId + " enabled=" + enabled);
            mAvailable = true;
            notifyAvailability(true);
            if (mEnabled != enabled) {
                mEnabled = enabled;
                notifyTorchState(enabled);
            }
            if (!enabled) scheduleFlipRestore();
        }
    };

    private FlashlightTorchController(Context context) {
        Context appContext = context == null ? null : context.getApplicationContext();
        mCameraManager = getCameraManager(appContext == null ? context : appContext);
        mFlipGuard = TorchFlipGuard.forDevice(appContext == null ? context : appContext);
        mHandler = new Handler(Looper.getMainLooper());
        mTorchId = findTorchCameraId(mCameraManager);
        registerTorchCallback();
        Log.d(TAG, "torchCameraId=" + mTorchId);
    }

    public static FlashlightTorchController getInstance(Context context) {
        if (sInstance == null) {
            synchronized (FlashlightTorchController.class) {
                if (sInstance == null) {
                    sInstance = new FlashlightTorchController(context);
                }
            }
        }
        return sInstance;
    }

    /** True when the device exposes a camera flash that can act as a torch. */
    public static boolean isTorchSupported(Context context) {
        return context != null && findTorchCameraId(getCameraManager(context)) != null;
    }

    /**
     * Vendor decision (FlashlightControllerDelegate): the hardware torch is used
     * on Android 11 / API 30+ when a torch camera exists, the legacy screen
     * flashlight is used otherwise (W4 / Android 8.1).
     */
    public static boolean shouldUseTorch(Context context) {
        return Build.VERSION.SDK_INT >= 30 && isTorchSupported(context);
    }

    /** Turns an already-running torch off without needing a Context. */
    public static void turnOffIfOn() {
        FlashlightTorchController controller = sInstance;
        if (controller != null) {
            controller.setTorchEnabled(false);
        }
    }

    public boolean isSupported() {
        return mTorchId != null;
    }

    /** True while no other client occupies the camera. */
    public boolean isAvailable() {
        return mAvailable;
    }

    /** True when the camera is occupied by another client (occupancy detection). */
    public boolean isCameraInUse() {
        return mTorchId != null && !mAvailable;
    }

    public boolean isOn() {
        return mEnabled;
    }

    public String getTorchCameraId() {
        return mTorchId;
    }

    /**
     * Sets the torch mode.
     *
     * @return true when the framework accepted the request; false when the
     *         camera is in use or the device has no torch
     */
    public boolean setTorchEnabled(boolean enabled) {
        if (mCameraManager == null || mTorchId == null) {
            return false;
        }
        if (enabled && mFlipGuard != null && !FlashlightStatus.isSos()) {
            mHandler.removeCallbacks(mRestoreFlip);
            mFlipGuard.suppress();
        }
        try {
            mCameraManager.setTorchMode(mTorchId, enabled);
            if (mEnabled != enabled) {
                mEnabled = enabled;
                notifyTorchState(enabled);
            }
            if (!enabled) restoreFlipIfOff();
            return true;
        } catch (CameraAccessException | IllegalArgumentException | SecurityException e) {
            Log.w(TAG, "setTorchMode(" + enabled + ") failed: " + e);
            mAvailable = false;
            notifyAvailability(false);
            restoreFlipIfOff();
            return false;
        }
    }

    private void scheduleFlipRestore() {
        if (mFlipGuard != null) {
            mHandler.removeCallbacks(mRestoreFlip);
            mHandler.postDelayed(mRestoreFlip, 250);
        }
    }

    private void restoreFlipIfOff() {
        if (mFlipGuard != null && !mEnabled) mFlipGuard.restore();
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            mListeners.addIfAbsent(listener);
        }
    }

    public void removeListener(Listener listener) {
        if (listener != null) {
            mListeners.remove(listener);
        }
    }

    /** Unregisters the torch callback; only used when the process tears down. */
    public void release() {
        if (mCallbackRegistered && mCameraManager != null) {
            try {
                mCameraManager.unregisterTorchCallback(mTorchCallback);
            } catch (Throwable t) {
                Log.w(TAG, "unable to unregister torch callback", t);
            }
        }
        mCallbackRegistered = false;
        mListeners.clear();
    }

    private void registerTorchCallback() {
        if (mCameraManager == null || mTorchId == null || mCallbackRegistered) {
            return;
        }
        try {
            mCameraManager.registerTorchCallback(mTorchCallback, mHandler);
            mCallbackRegistered = true;
        } catch (Throwable t) {
            Log.w(TAG, "unable to register torch callback", t);
        }
    }

    private boolean isOurTorch(String cameraId) {
        return mTorchId != null && mTorchId.equals(cameraId);
    }

    private void notifyAvailability(boolean available) {
        for (Listener listener : mListeners) {
            listener.onTorchAvailabilityChanged(available);
        }
    }

    private void notifyTorchState(boolean enabled) {
        FlashlightStatus.setTorch(enabled);
        for (Listener listener : mListeners) {
            listener.onTorchStateChanged(enabled);
        }
    }

    private static CameraManager getCameraManager(Context context) {
        if (context == null) {
            return null;
        }
        try {
            Object service = context.getSystemService(Context.CAMERA_SERVICE);
            return service instanceof CameraManager ? (CameraManager) service : null;
        } catch (Throwable t) {
            Log.w(TAG, "camera service unavailable", t);
            return null;
        }
    }

    private static String findTorchCameraId(CameraManager cameraManager) {
        if (cameraManager == null) {
            return null;
        }
        try {
            String fallback = null;
            for (String cameraId : cameraManager.getCameraIdList()) {
                CameraCharacteristics characteristics =
                        cameraManager.getCameraCharacteristics(cameraId);
                Boolean flashAvailable =
                        characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (flashAvailable == null || !flashAvailable) {
                    continue;
                }
                Integer lensFacing = characteristics.get(CameraCharacteristics.LENS_FACING);
                if (lensFacing != null
                        && lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                    return cameraId;
                }
                if (fallback == null) {
                    fallback = cameraId;
                }
            }
            return fallback;
        } catch (CameraAccessException | RuntimeException e) {
            Log.w(TAG, "unable to query camera characteristics", e);
            return null;
        }
    }
}
