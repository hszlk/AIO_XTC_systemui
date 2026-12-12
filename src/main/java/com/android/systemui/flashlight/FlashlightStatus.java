package com.android.systemui.flashlight;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Process-wide flashlight state shared by the flashlight activity, the SOS
 * activity, the QS tile and the assistant directive handler.
 *
 * Vendor reference: the state lives in {@code statusbar.policy.g}
 * (FlashlightController). On W4 (Android 8.1 / API 27) the vendor picks the
 * legacy implementation {@code statusbar.policy.j}: it only keeps a boolean and
 * opens {@code FlashLightActivity} (screen flashlight). On W5 (Android 11 /
 * API 30) {@code statusbar.policy.q} (TorchFlashlightControllerImpl) drives the
 * camera torch through {@code CameraManager.setTorchMode}.
 *
 * The rebuild keeps the same single-source-of-truth model but hosts the state in
 * this package:
 *  - {@code screen}: the screen-flashlight activity is showing (W4 light source)
 *  - {@code torch}: the camera torch (W5) is on
 *  - {@code sos}: the hardware SOS signal pattern is running
 *
 * "isOn" (QS tile / assistant query) is true when any of them is active, which
 * matches the vendor tile value ({@code flashlight || SOS || SOS dialog shown}).
 */
public final class FlashlightStatus {

    /** Receives flashlight/sos state changes on the calling thread. */
    public interface Listener {
        /**
         * @param lit  any light source is on (screen flashlight or hardware torch)
         * @param sos  the SOS pattern is running
         */
        void onFlashlightChanged(boolean lit, boolean sos);
    }

    private static final CopyOnWriteArrayList<Listener> sListeners = new CopyOnWriteArrayList<>();
    private static volatile boolean sIlluminated;
    private static volatile boolean sTorch;
    private static volatile boolean sSos;

    private FlashlightStatus() {
    }

    /** True while the screen-flashlight activity owns the light (W4). */
    public static boolean isIlluminated() {
        return sIlluminated;
    }

    /** True while the camera torch is on. */
    public static boolean isTorchOn() {
        return sTorch;
    }

    public static boolean isSos() {
        return sSos;
    }

    /** Any light source is on. */
    public static boolean isOn() {
        return sIlluminated || sTorch || sSos;
    }

    /** True when the light is on and not just the SOS pattern. */
    public static boolean isLightOn() {
        return sIlluminated || sTorch;
    }

    public static void setIlluminated(boolean on) {
        if (sIlluminated == on) {
            return;
        }
        sIlluminated = on;
        notifyListeners();
    }

    public static void setTorch(boolean on) {
        if (sTorch == on) {
            return;
        }
        sTorch = on;
        notifyListeners();
    }

    public static void setSos(boolean on) {
        if (sSos == on) {
            return;
        }
        sSos = on;
        notifyListeners();
    }

    public static void addListener(Listener listener) {
        if (listener != null) {
            sListeners.addIfAbsent(listener);
        }
    }

    public static void removeListener(Listener listener) {
        if (listener != null) {
            sListeners.remove(listener);
        }
    }

    private static void notifyListeners() {
        boolean lit = sIlluminated || sTorch;
        boolean sos = sSos;
        for (Listener listener : sListeners) {
            listener.onFlashlightChanged(lit, sos);
        }
    }
}
