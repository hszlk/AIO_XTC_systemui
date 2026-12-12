package com.android.systemui.screenrecord;

/**
 * Audio source used for a screen recording session (wire-compatible with the
 * vendor enum: the START intent carries the ordinal in {@code extra_useAudio}).
 *
 * <ul>
 *   <li>{@link #NONE} - silent recording (used by tests / explicit opt-out).</li>
 *   <li>{@link #INTERNAL} - device playback audio only. This is the DEFAULT of
 *       {@link RecordingService#start(android.content.Context)}: on the Android
 *       8.1 watch (W4) the legacy REMOTE_SUBMIX loopback is used, on Android 11
 *       (W5) the public AudioPlaybackCapture API is used. If the platform
 *       refuses, the recording degrades to silent (logged, never crashes).</li>
 *   <li>{@link #MIC} - microphone only, encoded through the same AAC pipeline.</li>
 *   <li>{@link #MIC_AND_INTERNAL} - internal audio with the microphone mixed in
 *       (1.4x gain, same as the vendor implementation).</li>
 * </ul>
 */
public enum ScreenRecordingAudioSource {
    NONE,
    INTERNAL,
    MIC,
    MIC_AND_INTERNAL;

    /** True when this source contains the device playback (internal) audio. */
    public boolean usesInternalAudio() {
        return this == INTERNAL || this == MIC_AND_INTERNAL;
    }

    /** True when this source contains the device microphone. */
    public boolean usesMicrophone() {
        return this == MIC || this == MIC_AND_INTERNAL;
    }

    /** True when any audio is recorded at all. */
    public boolean usesAudio() {
        return this != NONE;
    }

    /** Parses an ordinal coming from an Intent extra; falls back to NONE. */
    public static ScreenRecordingAudioSource fromOrdinal(int ordinal) {
        ScreenRecordingAudioSource[] values = values();
        if (ordinal < 0 || ordinal >= values.length) {
            return NONE;
        }
        return values[ordinal];
    }
}
