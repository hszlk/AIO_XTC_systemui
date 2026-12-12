package com.android.systemui.screenrecord;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.media.projection.IMediaProjection;
import android.media.projection.IMediaProjectionManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.telephony.TelephonyManager;
import android.util.Log;

import com.android.systemui.R;
import com.android.systemui.statusbar.phone.InfoToast;

import java.io.File;
import java.io.FileDescriptor;
import java.io.PrintWriter;

/**
 * Screen-recording foreground service (manifest: foregroundServiceType=0x20,
 * exported=false).
 *
 * Responsibilities:
 *  - own the VIDEO capture pipeline, {@link ScreenMediaRecorder}
 *    (mirrored virtual display + MediaRecorder -> H.264 mp4),
 *  - own the DEVICE-AUDIO pipeline, {@link InternalAudioRecorder}
 *    (AudioRecord -> AAC encoder -> audio-only mp4) and merge both tracks with
 *    {@link AvMuxer} when the recording stops,
 *  - use a MediaProjection on W4 or the privileged DisplayManager API on W5,
 *  - run the foreground notification (channel {@code screen_record}, id 4274)
 *    with a stop action and a max-duration backstop,
 *  - show/hide the {@link RecordingFloatController} overlay (red dot + timer,
 *    draggable; tap to stop),
 *  - export the finished clip and tell the user (InfoToast) where it went,
 *  - stop on screen-off / camera-in-use and clean every resource up.
 *
 * <h3>Internal (device) audio - forced on by default</h3>
 * <ul>
 *   <li>W4 / API 27: no AudioPlaybackCapture exists, so the loopback mixer is
 *       opened with {@code AudioRecord} source {@code REMOTE_SUBMIX}
 *       (numeric 8) and encoded to AAC by {@link InternalAudioRecorder}.</li>
 *   <li>W5 / API 30: the system display path uses the existing REMOTE_SUBMIX
 *       fallback because it does not create a MediaProjection.</li>
 *   <li>Any audio failure (permission, audio policy, codec) is logged and the
 *       session continues as a SILENT recording - the UI/feature never breaks.</li>
 * </ul>
 *
 * Original APK logic: {@code screenrecord.RecordingService} + {@code screenrecord.f}
 * (ScreenMediaRecorder) + {@code screenrecord.e}
 * (ScreenInternalAudioRecorder) + {@code screenrecord.g}
 * (ScreenRecordingMuxer) + {@code screenrecord.b} (float window) +
 * {@code screenrecord.d} (storage). No RxJava (plain worker HandlerThread), no vendor album database
 * (MediaStore on API 29+, DCIM + media scanner on API 27), no cloud config and
 * no telemetry.
 *
 * Intent contract (kept compatible with the original assistant directive and
 * with adb testing):
 *   - action {@code com.android.systemui.screenrecord.START}
 *     extra {@code extra_useAudio} (int, ScreenRecordingAudioSource ordinal)
 *     or {@code extra_use_audio} (boolean)
 *   - action {@code com.android.systemui.screenrecord.STOP}
 *   - action {@code com.android.systemui.screenrecord.STOP_FROM_NOTIF}
 */
public class RecordingService extends Service implements MediaRecorder.OnInfoListener {

    private static final String TAG = "RecordingService";

    public static final String ACTION_START = "com.android.systemui.screenrecord.START";
    public static final String ACTION_STOP = "com.android.systemui.screenrecord.STOP";
    public static final String ACTION_STOP_FROM_NOTIF =
            "com.android.systemui.screenrecord.STOP_FROM_NOTIF";

    /** Original extra name: int ordinal of {@link ScreenRecordingAudioSource}. */
    public static final String EXTRA_USE_AUDIO = "extra_useAudio";
    /** Convenience boolean extra used by the assistant directive handler. */
    public static final String EXTRA_USE_AUDIO_BOOL = "extra_use_audio";
    /** MediaProjection result code delivered by MediaProjectionPermissionActivity. */
    public static final String EXTRA_RESULT_CODE = "extra_result_code";
    /** MediaProjection result data delivered by MediaProjectionPermissionActivity. */
    public static final String EXTRA_RESULT_DATA = "extra_result_data";
    private static final String EXTRA_FROM_QS = "extra_from_qs";
    private static final String CAPTURE_VIDEO_OUTPUT = "android.permission.CAPTURE_VIDEO_OUTPUT";

    /** Maximum recording length (original RemoteRecordingConfig default). */
    public static final long MAX_RECORDING_MS = 0L; // unlimited (user request)

    private static final String CHANNEL_ID = "screen_record";
    private static final int NOTIFICATION_ID = 4274;
    private static final String NOTIFICATION_ACTION_STOP = "停止";
    /** Only used when MAX_RECORDING_MS > 0; 0 disables the time backstop. */
    private static final long MAX_DURATION_BACKSTOP_MS =
            MAX_RECORDING_MS > 0L ? MAX_RECORDING_MS + 5_000L : 0L;
    private static final long SERVICE_SHUTDOWN_DELAY_MS = 3_000L;
    private static final int ERROR_CAPTURE_PERMISSION = -2;
    private static final int STATE_IDLE = 0;
    private static final int STATE_STARTING = 2;
    private static final int STATE_RECORDING = 3;
    private static final int STATE_SAVING = 4;

    private static volatile int sState = STATE_IDLE;

    private static volatile File sLastSavedFile;
    private static volatile Uri sLastSavedUri;

    private NotificationManager mNotificationManager;
    private HandlerThread mWorkerThread;
    private Handler mWorker;
    private Handler mMain;
    private ScreenMediaRecorder mRecorder;
    private ScreenRecordingAudioSource mAudioSource = ScreenRecordingAudioSource.NONE;
    private RecordingFloatController mFloatController;
    private BroadcastReceiver mInterruptReceiver;
    private CameraInUseMonitor.Watch mCameraWatch;
    private MediaProjection mProjection;
    private Runnable mMaxDurationBackstop;
    private Runnable mShutdownTask;

    private final MediaProjection.Callback mProjectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            Log.d(TAG, "media projection stopped by framework");
            Handler main = mMain;
            if (main == null) {
                return;
            }
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (sState == STATE_RECORDING) {
                        requestStop();
                    }
                }
            });
        }
    };

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        mMain = new Handler(Looper.getMainLooper());
        mWorkerThread = new HandlerThread("screen-record");
        mWorkerThread.start();
        mWorker = new Handler(mWorkerThread.getLooper());
        mNotificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        mFloatController = new RecordingFloatController(this, new RecordingFloatController.Callback() {
            @Override
            public void onStopRequested() {
                requestStop();
            }
        });
        createNotificationChannel();
        Log.d(TAG, "onCreate");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        Log.d(TAG, "onStartCommand action=" + action + " state=" + sState);
        if (ACTION_START.equals(action)) {
            handleStartRequest(intent);
        } else if (ACTION_STOP.equals(action) || ACTION_STOP_FROM_NOTIF.equals(action)) {
            requestStop();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        Log.d(TAG, "onDestroy state=" + sState);
        cancelShutdown();
        cancelMaxDurationBackstop();
        unregisterInterruptReceiver();
        stopCameraWatch();
        if (mMain != null) {
            mMain.removeCallbacksAndMessages(null);
        }
        final ScreenMediaRecorder recorder = mRecorder;
        mRecorder = null;
        final InternalAudioRecorder audioRecorder = mInternalAudio;
        mInternalAudio = null;
        Handler worker = mWorker;
        if (worker != null) {
            worker.post(new Runnable() {
                @Override
                public void run() {
                    // Audio first: it owns its own AudioRecord/MediaCodec pair.
                    if (audioRecorder != null) {
                        audioRecorder.stop();
                    }
                    if (recorder != null) {
                        recorder.stop();
                    }
                    Log.d(TAG, "worker shutdown");
                }
            });
        }
        if (mWorkerThread != null) {
            mWorkerThread.quitSafely();
            mWorkerThread = null;
        }
        if (mFloatController != null) {
            mFloatController.hide();
            mFloatController = null;
        }
        sState = STATE_IDLE;
        super.onDestroy();
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        writer.println("RecordingService state=" + sState
                + " audio=" + mAudioSource
                + " audioCaptureActive=" + (mInternalAudio != null)
                + " lastSaved=" + sLastSavedFile
                + " lastUri=" + sLastSavedUri);
    }

    // -------------------------------------------------------------- public API

    public static boolean isRecording() {
        return sState == STATE_RECORDING;
    }

    public static boolean isSaving() {
        return sState == STATE_SAVING;
    }

    /** True while a recording session owns the screen (starting/recording/saving). */
    public static boolean isBusy() {
        int state = sState;
        return state == STATE_STARTING || state == STATE_RECORDING || state == STATE_SAVING;
    }

    public static File getLastSavedFile() {
        return sLastSavedFile;
    }

    public static Uri getLastSavedUri() {
        return sLastSavedUri;
    }

    /**
     * Starts a screen recording <b>with device sound</b> (the default entry
     * point used by the QS tile and the assistant {@code VideoRecord}
     * directive).
     *
     * <p>Audio source is {@link ScreenRecordingAudioSource#INTERNAL}. If the
     * audio pipeline cannot start, the recording continues without sound.</p>
     */
    public static void start(Context context) {
        start(context, ScreenRecordingAudioSource.INTERNAL);
    }

    /** Starts a screen recording with the requested audio source. */
    public static void start(Context context, ScreenRecordingAudioSource source) {
        start(context, source, false);
    }

    private static void start(Context context, ScreenRecordingAudioSource source, boolean fromQs) {
        if (context == null) {
            return;
        }
        ScreenRecordingAudioSource audio = source == null ? ScreenRecordingAudioSource.NONE : source;
        Intent intent = new Intent(context, RecordingService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_USE_AUDIO, audio.ordinal());
        intent.putExtra(EXTRA_FROM_QS, fromQs);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable t) {
            Log.e(TAG, "start: unable to start service", t);
        }
    }

    /** Stops the current session and saves what has been recorded so far. */
    public static void stop(Context context) {
        if (context == null) {
            return;
        }
        Intent intent = new Intent(context, RecordingService.class);
        intent.setAction(ACTION_STOP);
        try {
            context.startService(intent);
        } catch (Throwable t) {
            Log.e(TAG, "stop: unable to reach service", t);
        }
    }

    /** Quick Settings entry: starts when idle, stops when a session is active. */
    public static void toggle(Context context) {
        toggle(context, ScreenRecordingAudioSource.INTERNAL);
    }

    public static void toggle(Context context, ScreenRecordingAudioSource audioSource) {
        if (isBusy()) {
            stop(context);
        } else {
            start(context, audioSource, true);
        }
    }

    /** User visible string for a precondition error code (0 when silent). */
    public static int errorTextRes(int code) {
        switch (code) {
            case 2:
                return 0; // in call: the original silently ignored the request
            case 4:
                return R.string.can_not_record_screen_cause_storage;
            case 5:
                return R.string.disable_screen_record_when_open_camera;
            default:
                return 0;
        }
    }

    /**
     * Pre-flight checks (subset of the original 0..7 codes that can be evaluated
     * without vendor framework hooks): 0 = ok, 2 = call in progress,
     * 4 = not enough storage, 5 = camera already in use.
     */
    public static int checkPreconditions(Context context) {
        if (context == null) {
            return 0;
        }
        try {
            TelephonyManager telephony = (TelephonyManager)
                    context.getSystemService(Context.TELEPHONY_SERVICE);
            if (telephony != null && telephony.getCallState() != TelephonyManager.CALL_STATE_IDLE) {
                return 2;
            }
        } catch (Throwable t) {
            Log.w(TAG, "checkPreconditions: call state check failed", t);
        }
        if (!RecordingStorageHelper.hasEnoughSpace(context)) {
            return 4;
        }
        if (CameraInUseMonitor.isCameraInUse(context)) {
            return 5;
        }
        return 0;
    }

    // ------------------------------------------------------------ start plumbing

    private void handleStartRequest(Intent intent) {
        if (sState == STATE_STARTING || sState == STATE_RECORDING || sState == STATE_SAVING) {
            Log.w(TAG, "start ignored, session already running: " + sState);
            return;
        }
        // A pending shutdown from the previous session must not kill this one.
        cancelShutdown();
        // Mandatory for startForegroundService() callers.
        startForegroundInternal();
        sState = STATE_STARTING;

        boolean systemDisplay = Build.VERSION.SDK_INT >= 30;
        if (systemDisplay && !intent.getBooleanExtra(EXTRA_FROM_QS, false)) {
            Log.w(TAG, "system screen capture requires a Quick Settings request");
            failStart(ERROR_CAPTURE_PERMISSION);
            return;
        }
        Intent grant = null;
        try {
            if (!systemDisplay
                    && intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                    == Activity.RESULT_OK) {
                grant = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            }
        } catch (Throwable t) {
            Log.w(TAG, "unable to read projection data", t);
        }
        mAudioSource = resolveAudioSource(intent);
        beginCapture(systemDisplay, grant);
    }

    private boolean isSystemCaptureAllowed() {
        if (checkSelfPermission(CAPTURE_VIDEO_OUTPUT) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "CAPTURE_VIDEO_OUTPUT is not granted");
            return false;
        }
        try {
            DevicePolicyManager policy = getSystemService(DevicePolicyManager.class);
            if (policy != null && !policy.getScreenCaptureDisabled(null)) {
                return true;
            }
            Log.w(TAG, "screen capture disabled or device policy unavailable");
        } catch (RuntimeException e) {
            Log.w(TAG, "could not check screen capture policy", e);
        }
        return false;
    }

    /**
     * Resolves the requested audio source from the START intent.
     *
     * <p><b>Device sound is forced on by default</b> (this is a product
     * requirement for both the W4 and W5 builds): when neither the vendor
     * ordinal extra nor the convenience boolean is present, the session records
     * the internal/device audio. Explicit extras are still honoured so the
     * assistant/tests can request {@code NONE} or {@code MIC_AND_INTERNAL}.</p>
     */
    private ScreenRecordingAudioSource resolveAudioSource(Intent intent) {
        if (intent.hasExtra(EXTRA_USE_AUDIO)) {
            try {
                return ScreenRecordingAudioSource.fromOrdinal(intent.getIntExtra(EXTRA_USE_AUDIO, 0));
            } catch (Throwable t) {
                Log.w(TAG, "bad audio source extra", t);
            }
        }
        if (intent.hasExtra(EXTRA_USE_AUDIO_BOOL)) {
            // Legacy boolean protocol: "record audio" -> internal device audio.
            return intent.getBooleanExtra(EXTRA_USE_AUDIO_BOOL, false)
                    ? ScreenRecordingAudioSource.INTERNAL
                    : ScreenRecordingAudioSource.NONE;
        }
        return ScreenRecordingAudioSource.INTERNAL;
    }

    // ------------------------------------------------------- device audio capture

    /** Device-audio recorder (playback capture on 29+, REMOTE_SUBMIX on 27). */
    private InternalAudioRecorder mInternalAudio;

    /**
     * Starts the AAC audio pipeline next to the video. The resulting mp4 is
     * merged into the clip by {@link AvMuxer} when the recording stops.
     *
     * <p>Failure is not fatal: the method logs the reason and the service keeps
     * the video-only recording (degraded-to-silent mode).</p>
     */
    private void startAudioCapture(ScreenRecordingAudioSource source, MediaProjection projection) {
        if (source == null || !source.usesAudio()) {
            Log.d(TAG, "startAudioCapture: silent session requested");
            return;
        }
        try {
            File cacheDir = RecordingStorageHelper.getCacheDir(this);
            if (cacheDir == null) {
                Log.w(TAG, "startAudioCapture: no cache dir, recording stays silent");
                return;
            }
            File audioFile = new File(cacheDir,
                    "audio_" + System.currentTimeMillis() + RecordingStorageHelper.FILE_SUFFIX);
            if (audioFile.exists() && !audioFile.delete()) {
                Log.w(TAG, "startAudioCapture: unable to clear stale " + audioFile);
            }
            InternalAudioRecorder recorder = new InternalAudioRecorder(audioFile);
            if (recorder.start(this, projection, source)) {
                mInternalAudio = recorder;
                Log.i(TAG, "device audio capture active: " + source
                        + " sdk=" + Build.VERSION.SDK_INT);
            } else {
                Log.w(TAG, "device audio capture unavailable (SDK " + Build.VERSION.SDK_INT
                        + "); recording continues WITHOUT sound (degraded)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "startAudioCapture failed; recording continues without sound: " + t);
        }
    }

    /** Stops the device-audio capture; returns the audio-only mp4 or null. */
    private File stopInternalAudio() {
        InternalAudioRecorder rec = mInternalAudio;
        mInternalAudio = null;
        if (rec == null) {
            return null;
        }
        return rec.stop();
    }

    private void beginCapture(final boolean systemDisplay, final Intent grant) {
        mWorker.post(new Runnable() {
            @Override
            public void run() {
                int check = checkPreconditions(RecordingService.this);
                if (check != 0) {
                    Log.w(TAG, "refusing to record, precondition code " + check);
                    failStart(check);
                    return;
                }
                if (systemDisplay && !isSystemCaptureAllowed()) {
                    failStart(ERROR_CAPTURE_PERMISSION);
                    return;
                }
                MediaProjection projection = systemDisplay ? null : createProjection(grant);
                if (!systemDisplay && projection == null) {
                    failStart(ERROR_CAPTURE_PERMISSION);
                    return;
                }
                MediaRecorder.OnInfoListener infoListener = RecordingService.this;
                ScreenMediaRecorder recorder = new ScreenMediaRecorder(RecordingService.this);
                try {
                    if (systemDisplay) {
                        recorder.startSystemCapture(infoListener);
                    } else {
                        recorder.start(projection, infoListener);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "ScreenMediaRecorder.start failed", t);
                    recorder.stop();
                    failStart(-1);
                    return;
                }
                mRecorder = recorder;
                mProjection = projection;
                startAudioCapture(mAudioSource, projection);
                Handler main = mMain;
                if (main != null) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onCaptureStarted();
                        }
                    });
                }
            }
        });
    }

    /**
     * Obtains a MediaProjection through the same direct Binder path used by the
     * vendor SystemUI. The hidden interfaces are intentionally called directly:
     * this ROM's framework does not expose their methods to reflection.
     */
    private MediaProjection obtainSystemProjection() {
        try {
            IMediaProjectionManager manager = IMediaProjectionManager.Stub.asInterface(
                    ServiceManager.getService("media_projection"));
            if (manager == null) {
                Log.w(TAG, "media_projection service unavailable");
                return null;
            }
            IMediaProjection projection = manager.createProjection(
                    getApplicationInfo().uid,
                    getPackageName(),
                    0,
                    false);
            if (projection == null) {
                Log.w(TAG, "createProjection returned null");
                return null;
            }
            MediaProjection mediaProjection = new MediaProjection(
                    this,
                    IMediaProjection.Stub.asInterface(projection.asBinder()));
            Log.d(TAG, "obtained system MediaProjection (vendor Binder path)");
            return mediaProjection;
        } catch (Throwable t) {
            Log.e(TAG, "vendor MediaProjection Binder path failed", t);
        }
        return null;
    }

    private MediaProjection createProjection(Intent grant) {
        MediaProjection projection;
        try {
            if (grant == null) {
                projection = obtainSystemProjection();
            } else {
                MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
                projection = manager == null ? null
                        : manager.getMediaProjection(Activity.RESULT_OK, grant);
            }
        } catch (Throwable t) {
            Log.e(TAG, "createProjection failed", t);
            return null;
        }
        if (projection != null) {
            try {
                projection.registerCallback(mProjectionCallback, mMain);
            } catch (Throwable t) {
                Log.w(TAG, "registerCallback on system projection failed", t);
            }
        }
        return projection;
    }

    private void onCaptureStarted() {
        if (sState != STATE_STARTING) {
            Log.w(TAG, "capture became ready while state=" + sState + ", discarding");
            final int state = sState;
            mWorker.post(new Runnable() {
                @Override
                public void run() {
                    if (mRecorder != null) {
                        mRecorder.stop();
                        mRecorder = null;
                    }
                }
            });
            if (state == STATE_IDLE) {
                // The session was aborted while the recorder was starting up.
                shutdownService();
            }
            // In STATE_SAVING the stopAndSave task queued behind this one exports
            // the clip and shuts the service down once it is written.
            return;
        }
        sState = STATE_RECORDING;
        if (mFloatController != null) {
            mFloatController.show(SystemClock.elapsedRealtime());
        }
        scheduleMaxDurationBackstop();
        registerInterruptReceiver();
        startCameraWatch();
        Log.d(TAG, "recording started");
    }

    // ------------------------------------------------------------- stop plumbing

    private void requestStop() {
        int state = sState;
        if (state == STATE_IDLE || state == STATE_SAVING) {
            return;
        }
        sState = STATE_SAVING;
        cancelMaxDurationBackstop();
        unregisterInterruptReceiver();
        stopCameraWatch();
        if (mFloatController != null) {
            mFloatController.showStatus("正在保存");
        }
        mWorker.post(new Runnable() {
            @Override
            public void run() {
                stopAndSave();
            }
        });
    }

    private void stopAndSave() {
        ScreenMediaRecorder recorder = mRecorder;
        mRecorder = null;
        File temp = recorder == null ? null : recorder.getOutputFile();
        // Stop the audio pipeline first so its encoder is flushed before the
        // projection is torn down; both files are final after this point.
        File audioFile = stopInternalAudio();
        boolean cleanStop = false;
        if (recorder != null) {
            cleanStop = recorder.stop();
        }
        unregisterProjectionCallback();
        RecordingStorageHelper.SaveResult result = null;
        if (cleanStop) {
            // Device audio captured? Merge it into the clip before exporting.
            if (temp != null && audioFile != null && audioFile.length() > 0L) {
                File muxed = new File(temp.getParentFile(),
                        temp.getName() + ".muxed");
                if (AvMuxer.mux(temp, audioFile, muxed)) {
                    Log.i(TAG, "device audio muxed into video: " + muxed.getName());
                    temp.delete();
                    temp = muxed;
                } else {
                    Log.w(TAG, "audio mux failed, keeping the silent video");
                }
                if (!audioFile.delete()) {
                    Log.w(TAG, "unable to delete temp audio " + audioFile);
                }
            }
            result = RecordingStorageHelper.save(RecordingService.this, temp);
        } else {
            Log.w(TAG, "recorder did not stop cleanly, temp clip dropped");
            if (audioFile != null && audioFile.exists() && !audioFile.delete()) {
                Log.w(TAG, "unable to delete temp audio " + audioFile);
            }
        }
        final RecordingStorageHelper.SaveResult saved = result;
        Handler main = mMain;
        if (main != null) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    onCaptureSaved(saved);
                }
            });
        }
    }

    private void onCaptureSaved(RecordingStorageHelper.SaveResult result) {
        boolean ok = result != null && result.isValid();
        sState = STATE_IDLE;
        if (ok) {
            sLastSavedFile = result.file;
            sLastSavedUri = result.shareUri;
            String message = getString(R.string.screen_record_has_saved_to_album);
            InfoToast.show(message);
            if (mFloatController != null) {
                mFloatController.showFinalMessage(message);
            }
            Log.d(TAG, "saved " + result.file + " (" + result.durationMs + " ms) uri=" + result.shareUri);
        } else {
            String message = getString(R.string.screen_record_save_video_failed);
            InfoToast.show(message);
            if (mFloatController != null) {
                mFloatController.showFinalMessage(message);
            }
            Log.w(TAG, "saving the recording failed");
        }
        scheduleShutdown();
    }

    private void failStart(int checkCode) {
        final int code = checkCode;
        Handler main = mMain;
        if (main == null) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                if (sState == STATE_SAVING) {
                    return;
                }
                sState = STATE_IDLE;
                if (mFloatController != null) {
                    mFloatController.hide();
                }
                int textRes = errorTextRes(code);
                String message = code == ERROR_CAPTURE_PERMISSION ? "无法获取录屏权限"
                        : textRes != 0 ? getString(textRes) : "录屏失败";
                InfoToast.show(message);
                shutdownService();
            }
        });
    }

    private void shutdownService() {
        cancelShutdown();
        if (mFloatController != null) {
            mFloatController.hide();
        }
        try {
            stopForeground(true);
        } catch (Throwable t) {
            Log.w(TAG, "stopForeground failed", t);
        }
        stopSelf();
    }

    private void scheduleShutdown() {
        Handler main = mMain;
        if (main == null) {
            shutdownService();
            return;
        }
        cancelShutdown();
        mShutdownTask = new Runnable() {
            @Override
            public void run() {
                mShutdownTask = null;
                shutdownService();
            }
        };
        main.postDelayed(mShutdownTask, SERVICE_SHUTDOWN_DELAY_MS);
    }

    private void cancelShutdown() {
        if (mShutdownTask != null && mMain != null) {
            mMain.removeCallbacks(mShutdownTask);
            mShutdownTask = null;
        }
    }

    private void unregisterProjectionCallback() {
        MediaProjection projection = mProjection;
        mProjection = null;
        if (projection != null) {
            try {
                projection.unregisterCallback(mProjectionCallback);
            } catch (Throwable t) {
                Log.w(TAG, "unable to unregister projection callback", t);
            }
        }
    }

    // --------------------------------------------------------------- notification

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.screen_record), NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(getString(R.string.screen_record));
        mNotificationManager.createNotificationChannel(channel);
    }

    private void startForegroundInternal() {
        Notification notification = buildNotification();
        startForeground(NOTIFICATION_ID, notification);
    }

    private Notification buildNotification() {
        Intent stopIntent = new Intent(this, RecordingService.class);
        stopIntent.setAction(ACTION_STOP_FROM_NOTIF);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent stopPendingIntent =
                PendingIntent.getService(this, 1, stopIntent, pendingFlags);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_quick_screen_record)
                .setContentTitle(getString(R.string.screen_record))
                .setOngoing(true)
                .addAction(R.drawable.screen_recording_red, NOTIFICATION_ACTION_STOP, stopPendingIntent);
        return builder.build();
    }

    // ------------------------------------------------------------ max duration

    private void scheduleMaxDurationBackstop() {
        cancelMaxDurationBackstop();
        if (MAX_DURATION_BACKSTOP_MS <= 0L) {
            return; // unlimited recording: no time-based stop
        }
        Handler main = mMain;
        if (main == null) {
            return;
        }
        mMaxDurationBackstop = new Runnable() {
            @Override
            public void run() {
                mMaxDurationBackstop = null;
                Log.d(TAG, "recording stopped by max-duration backstop");
                requestStop();
            }
        };
        main.postDelayed(mMaxDurationBackstop, MAX_DURATION_BACKSTOP_MS);
    }

    private void cancelMaxDurationBackstop() {
        if (mMaxDurationBackstop != null && mMain != null) {
            mMain.removeCallbacks(mMaxDurationBackstop);
            mMaxDurationBackstop = null;
        }
    }

    @Override
    public void onInfo(MediaRecorder mediaRecorder, int what, int extra) {
        Log.d(TAG, "media recorder info what=" + what + " extra=" + extra);
        if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
            Handler main = mMain;
            if (main != null) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        requestStop();
                    }
                });
            }
        }
    }

    // ------------------------------------------------------------- interruptions

    private void registerInterruptReceiver() {
        if (mInterruptReceiver != null) {
            return;
        }
        mInterruptReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) {
                    return;
                }
                String action = intent.getAction();
                Log.d(TAG, "record interrupted by " + action);
                requestStop();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SHUTDOWN);
        try {
            registerReceiver(mInterruptReceiver, filter);
        } catch (Throwable t) {
            Log.w(TAG, "unable to register interrupt receiver", t);
            mInterruptReceiver = null;
        }
    }

    private void unregisterInterruptReceiver() {
        if (mInterruptReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(mInterruptReceiver);
        } catch (Throwable t) {
            Log.w(TAG, "unable to unregister interrupt receiver", t);
        }
        mInterruptReceiver = null;
    }

    private void startCameraWatch() {
        if (mCameraWatch != null) {
            return;
        }
        mCameraWatch = CameraInUseMonitor.watch(this, new CameraInUseMonitor.Listener() {
            @Override
            public void onCameraUnavailable() {
                Handler main = mMain;
                if (main == null) {
                    return;
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (sState != STATE_RECORDING) {
                            return;
                        }
                        InfoToast.show(getString(R.string.interrupt_screen_record_when_open_camera));
                        requestStop();
                    }
                });
            }
        });
    }

    private void stopCameraWatch() {
        if (mCameraWatch != null) {
            mCameraWatch.stop();
            mCameraWatch = null;
        }
    }
}

