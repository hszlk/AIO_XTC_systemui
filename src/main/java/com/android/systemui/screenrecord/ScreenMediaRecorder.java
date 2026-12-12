package com.android.systemui.screenrecord;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;

/**
 * VirtualDisplay + MediaRecorder VIDEO capture pipeline (no UI, no state
 * machine, no audio).
 *
 * <p>Same parameters as the vendor {@code screenrecord.f}
 * (ScreenMediaRecorder): H.264 in an MPEG-4 container written straight to a
 * temp {@code .mp4} (the platform does the video muxing), 30 fps, bitrate =
 * width * height * 30 * 0.5 and a 100 MB file-size cap.</p>
 *
 * <p><b>Audio is deliberately not recorded here.</b> The vendor records audio on
 * a second, independent pipeline ({@code screenrecord.e}) that encodes AAC into
 * its own mp4 file, then merges both files ({@code screenrecord.g}). Rebuild
 * follows the same split: {@link InternalAudioRecorder} produces the
 * audio-only mp4 and {@link AvMuxer} then merges it with this video-only mp4.
 * This is what makes "record the device playback sound" possible on the
 * Android 8.1 watch, whose MediaRecorder has no usable internal-audio source.</p>
 *
 * <p>Must be created and driven on the service worker thread: MediaRecorder
 * delivers callbacks on the looper of the thread that created it.</p>
 */
public class ScreenMediaRecorder {

    private static final String TAG = "ScreenMediaRecorder";

    private static final int VIDEO_FRAME_RATE = 30;
    private static final long MAX_FILE_SIZE_BYTES = 100L * 1024L * 1024L;
    private static final String VIRTUAL_DISPLAY_NAME = "Recording Display";

    private final Context mContext;

    private MediaProjection mProjection;
    private MediaRecorder mRecorder;
    private VirtualDisplay mVirtualDisplay;
    private Surface mSurface;
    private File mOutputFile;
    private boolean mStarted;

    public ScreenMediaRecorder(Context context) {
        mContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
    }

    /**
     * Prepares and starts the video capture. Call on the service worker thread.
     *
     * @param projection     projection obtained from MediaProjectionManager
     * @param onInfoListener forwarded MediaRecorder info callbacks (size cap)
     */
    public void start(MediaProjection projection, MediaRecorder.OnInfoListener onInfoListener)
            throws IOException {
        if (projection == null) {
            throw new IOException("media projection is null");
        }
        startRecording(projection, onInfoListener);
    }

    /** Starts a non-secure mirror using SystemUI's granted CAPTURE_VIDEO_OUTPUT. */
    void startSystemCapture(MediaRecorder.OnInfoListener onInfoListener) throws IOException {
        startRecording(null, onInfoListener);
    }

    private void startRecording(MediaProjection projection, MediaRecorder.OnInfoListener onInfoListener)
            throws IOException {
        mProjection = projection;
        File dir = RecordingStorageHelper.getCacheDir(mContext);
        if (dir == null) {
            throw new IOException("screen record cache dir is null");
        }
        mOutputFile = File.createTempFile("temp", RecordingStorageHelper.FILE_SUFFIX, dir);

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager windowManager =
                (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager == null || windowManager.getDefaultDisplay() == null) {
            throw new IOException("window manager/display unavailable");
        }
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        int width = metrics.widthPixels;
        int height = metrics.heightPixels;
        if (width <= 0 || height <= 0) {
            throw new IOException("invalid display size " + width + "x" + height);
        }

        MediaRecorder recorder = new MediaRecorder();
        mRecorder = recorder;
        recorder.setOnErrorListener(new MediaRecorder.OnErrorListener() {
            @Override
            public void onError(MediaRecorder mediaRecorder, int what, int extra) {
                Log.e(TAG, "media recorder error what=" + what + " extra=" + extra);
            }
        });
        try {
            // Video-only: audio is captured separately by InternalAudioRecorder.
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(width, height);
            recorder.setVideoFrameRate(VIDEO_FRAME_RATE);
            recorder.setCaptureRate(VIDEO_FRAME_RATE);
            recorder.setVideoEncodingBitRate(
                    (int) (width * (long) height * VIDEO_FRAME_RATE * 0.5d));
            // No time limit (user request); the size cap is the only automatic
            // stop condition besides a manual stop.
            recorder.setMaxFileSize(MAX_FILE_SIZE_BYTES);
            recorder.setOutputFile(mOutputFile.getAbsolutePath());
            recorder.prepare();
            mSurface = recorder.getSurface();
            int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR;
            if (projection != null) {
                mVirtualDisplay = projection.createVirtualDisplay(VIRTUAL_DISPLAY_NAME, width,
                        height, metrics.densityDpi, flags, mSurface, null, null);
            } else {
                DisplayManager displays = mContext.getSystemService(DisplayManager.class);
                if (displays != null) {
                    mVirtualDisplay = displays.createVirtualDisplay(VIRTUAL_DISPLAY_NAME, width,
                            height, metrics.densityDpi, mSurface, flags);
                }
            }
            if (mVirtualDisplay == null) {
                throw new IOException("unable to create the recording display");
            }
            recorder.setOnInfoListener(onInfoListener);
            recorder.start();
            mStarted = true;
            Log.d(TAG, "video recording started " + width + "x" + height
                    + (projection == null ? " (system display)" : " (MediaProjection)"));
        } catch (IOException | RuntimeException e) {
            releaseInternal(true);
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("unable to start media recorder", e);
        }
    }

    /**
     * Stops and releases the pipeline. Returns true when the recorder stopped
     * cleanly (i.e. the temp file should contain a valid video clip).
     */
    public boolean stop() {
        boolean cleanStop = false;
        if (mRecorder != null && mStarted) {
            try {
                mRecorder.stop();
                cleanStop = true;
            } catch (RuntimeException e) {
                Log.e(TAG, "stop media recorder failed", e);
            }
        }
        releaseInternal(true);
        Log.d(TAG, "video recording stopped clean=" + cleanStop + " file=" + mOutputFile);
        return cleanStop;
    }

    /** Temp output file, valid after {@link #start}. */
    public File getOutputFile() {
        return mOutputFile;
    }

    public boolean isStarted() {
        return mStarted;
    }

    private void releaseInternal(boolean stopProjection) {
        MediaRecorder recorder = mRecorder;
        mRecorder = null;
        mStarted = false;
        if (recorder != null) {
            try {
                recorder.setOnInfoListener(null);
                recorder.setOnErrorListener(null);
                recorder.reset();
            } catch (Throwable t) {
                Log.w(TAG, "unable to reset media recorder", t);
            }
            try {
                recorder.release();
            } catch (Throwable t) {
                Log.w(TAG, "unable to release media recorder", t);
            }
        }
        if (mVirtualDisplay != null) {
            try {
                mVirtualDisplay.release();
            } catch (Throwable t) {
                Log.w(TAG, "unable to release virtual display", t);
            }
            mVirtualDisplay = null;
        }
        if (mSurface != null) {
            try {
                mSurface.release();
            } catch (Throwable t) {
                Log.w(TAG, "unable to release surface", t);
            }
            mSurface = null;
        }
        MediaProjection projection = mProjection;
        mProjection = null;
        if (projection != null && stopProjection) {
            try {
                projection.stop();
            } catch (Throwable t) {
                Log.w(TAG, "unable to stop media projection", t);
            }
        }
    }
}
