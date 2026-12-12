package com.android.systemui.screenrecord;

import android.annotation.TargetApi;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * Records the DEVICE playback audio while the screen is being recorded and
 * writes it as a standalone AAC-in-MP4 file (one {@code audio/mp4a-latm} track),
 * ready to be merged with the video track by {@link AvMuxer}.
 *
 * <p>This mirrors the vendor pipeline {@code screenrecord.e}
 * (ScreenInternalAudioRecorder) + {@code screenrecord.g}
 * (ScreenRecordingMuxer): the audio is captured on its own {@link AudioRecord},
 * encoded with a {@link MediaCodec} AAC-LC encoder and written by a private
 * {@link MediaMuxer}. The recording service then muxes the two mp4 files
 * without re-encoding.</p>
 *
 * <h3>Two capture paths</h3>
 * <ul>
 *   <li><b>Android 10+ (SDK 29+ / W5)</b>: public
 *       {@link AudioPlaybackCaptureConfiguration} against the recording
 *       {@link MediaProjection}, matching {@code USAGE_MEDIA / GAME / UNKNOWN},
 *       fed to {@link AudioRecord.Builder#setAudioPlaybackCaptureConfig}.</li>
 *   <li><b>Android 8.1 (SDK 27 / W4)</b>: there is no playback-capture API, so
 *       the loopback mixer is opened directly with the hidden audio source
 *       {@code REMOTE_SUBMIX} (numeric constant 8, no hidden-API static
 *       reference). SystemUI is platform-signed and runs as
 *       {@code android.uid.system}, which is what makes this work on the
 *       vendor audio policy. If the device/audio-policy refuses, the capture
 *       open returns null and the caller degrades to a SILENT recording
 *       (logged, never a crash).</li>
 * </ul>
 *
 * <p>{@link ScreenRecordingAudioSource#MIC_AND_INTERNAL} additionally opens the
 * microphone and mixes it into the internal stream with a 1.4x gain (the vendor
 * ratio). Optional paths are independent: if internal audio fails but the mic
 * works, the mic-only stream is kept, and vice versa.</p>
 *
 * <p>All calls must happen on the service worker thread; {@link #start} blocks
 * until the codec/records are running and {@link #stop()} joins the capture
 * thread. Nothing here touches the UI thread.</p>
 */
final class InternalAudioRecorder {

    private static final String TAG = "InternalAudioRecorder";

    private static final int SAMPLE_RATE = 44100;
    private static final int CHANNEL_MASK = AudioFormat.CHANNEL_IN_MONO;
    private static final int CHANNEL_COUNT = 1;
    private static final int ENCODING = AudioFormat.ENCODING_PCM_16BIT;
    private static final int AAC_BITRATE = 196000; // vendor value
    private static final int BYTES_PER_SAMPLE = 2;
    private static final int MIN_BUFFER_BYTES = 8192;

    /** MediaRecorder.AudioSource.REMOTE_SUBMIX (hidden constant, numeric copy). */
    private static final int AUDIO_SOURCE_REMOTE_SUBMIX = 8;
    /** MediaRecorder.AudioSource.MIC (public constant, numeric copy for symmetry). */
    private static final int AUDIO_SOURCE_MIC = 1;

    private static final float MIC_MIX_GAIN = 1.4f;

    private static final long DEQUEUE_TIMEOUT_US = 10_000L;
    private static final long STOP_JOIN_TIMEOUT_MS = 3_000L;
    private static final String MIME_TYPE_AAC = "audio/mp4a-latm";

    private final File mOutputFile;
    private final Object mReleaseLock = new Object();

    private AudioRecord mInternalRecord;
    private AudioRecord mMicrophoneRecord;

    private MediaCodec mEncoder;
    private MediaMuxer mMuxer;
    private Thread mCaptureThread;
    private int mMuxerTrackIndex = -1;
    private boolean mMuxerStarted;
    private volatile boolean mRunning;
    private boolean mFailed;
    private long mPcmBytesWritten;
    private long mPresentationTimeUs;

    InternalAudioRecorder(File outputFile) {
        mOutputFile = outputFile;
    }

    File getFile() {
        return mOutputFile;
    }

    /**
     * Opens the requested audio sources, configures the AAC encoder and starts
     * the capture thread.
     *
     * @return true when at least one audio source is actually recording; false
     *         means "no audio available" and the caller must continue with a
     *         silent video (degraded mode).
     */
    boolean start(Context context, MediaProjection projection,
            ScreenRecordingAudioSource source) {
        if (source == null
                || (!source.usesInternalAudio() && !source.usesMicrophone())) {
            return false;
        }
        if (mOutputFile == null) {
            Log.w(TAG, "start: no output file configured");
            return false;
        }
        boolean wantInternal = source.usesInternalAudio();
        boolean wantMicrophone = source.usesMicrophone();
        int bufferSize = computeBufferSize();

        if (wantInternal) {
            mInternalRecord = createInternalRecord(projection, bufferSize);
            if (mInternalRecord == null) {
                wantInternal = false;
                Log.w(TAG, "internal audio capture unavailable on SDK "
                        + Build.VERSION.SDK_INT
                        + " (REMOTE_SUBMIX/playback-capture open failed); "
                        + "continuing with the remaining audio sources");
            }
        }
        if (wantMicrophone) {
            mMicrophoneRecord = createMicrophoneRecord(bufferSize);
            if (mMicrophoneRecord == null) {
                wantMicrophone = false;
                Log.w(TAG, "microphone capture unavailable; "
                        + "continuing with the remaining audio sources");
            }
        }
        if (!wantInternal && !wantMicrophone) {
            Log.w(TAG, "no usable audio source: recording will be SILENT (degraded)");
            releaseRecordsQuietly();
            return false;
        }

        try {
            mEncoder = createEncoder(bufferSize);
        } catch (Throwable t) {
            Log.w(TAG, "AAC encoder unavailable, recording will be SILENT (degraded): " + t);
            releaseRecordsQuietly();
            return false;
        }

        try {
            if (mInternalRecord != null) {
                mInternalRecord.startRecording();
                if (mInternalRecord.getRecordingState()
                        != AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IllegalStateException("internal audio did not start");
                }
            }
            if (mMicrophoneRecord != null) {
                mMicrophoneRecord.startRecording();
                if (mMicrophoneRecord.getRecordingState()
                        != AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IllegalStateException("microphone audio did not start");
                }
            }
            mEncoder.start();
        } catch (Throwable t) {
            Log.w(TAG, "unable to start audio capture, recording will be SILENT (degraded): "
                    + t);
            releaseAllQuietly();
            return false;
        }

        mRunning = true;
        mCaptureThread = new Thread(new Runnable() {
            @Override
            public void run() {
                captureLoop();
            }
        }, "screenrecord-audio");
        mCaptureThread.start();
        Log.i(TAG, "audio capture started: internal=" + (mInternalRecord != null)
                + " mic=" + (mMicrophoneRecord != null)
                + " sdk=" + Build.VERSION.SDK_INT + " file=" + mOutputFile.getName());
        return true;
    }

    /**
     * Stops the capture thread and finalizes the mp4.
     *
     * @return the audio-only mp4 when it contains a usable audio track, else null
     *         (the caller then keeps the silent video).
     */
    File stop() {
        mRunning = false;
        Thread thread = mCaptureThread;
        mCaptureThread = null;
        if (thread != null) {
            try {
                thread.join(STOP_JOIN_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        // The capture thread releases codec/muxer/records; do it again defensively
        // so a stuck thread can never leak an AudioRecord.
        releaseAllQuietly();

        if (mFailed) {
            Log.w(TAG, "audio capture failed; dropping " + mOutputFile);
            deleteQuietly(mOutputFile);
            return null;
        }
        if (mOutputFile == null || !mOutputFile.exists() || mOutputFile.length() <= 0L) {
            Log.w(TAG, "no audio data captured; recording stays silent");
            deleteQuietly(mOutputFile);
            return null;
        }
        if (!hasAudioTrack(mOutputFile)) {
            Log.w(TAG, "captured file has no AAC track; recording stays silent");
            deleteQuietly(mOutputFile);
            return null;
        }
        return mOutputFile;
    }

    // --------------------------------------------------------------- capture

    private int computeBufferSize() {
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_MASK, ENCODING);
        if (min <= 0) {
            min = MIN_BUFFER_BYTES;
        }
        return Math.max(min * 2, MIN_BUFFER_BYTES);
    }

    /** Opens the device-playback loopback (playback capture on 29+, submix on 27). */
    private AudioRecord createInternalRecord(MediaProjection projection, int bufferSize) {
        if (Build.VERSION.SDK_INT >= 29) {
            AudioRecord playback = createPlaybackCaptureRecord(projection, bufferSize);
            if (playback != null) {
                return playback;
            }
            Log.w(TAG, "playback capture unavailable, trying REMOTE_SUBMIX loopback");
        }
        return createRemoteSubmixRecord(bufferSize);
    }

    @TargetApi(29)
    private AudioRecord createPlaybackCaptureRecord(MediaProjection projection, int bufferSize) {
        if (projection == null) {
            Log.w(TAG, "playback capture skipped: no MediaProjection");
            return null;
        }
        try {
            AudioPlaybackCaptureConfiguration config =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();
            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(ENCODING)
                    .setChannelMask(CHANNEL_MASK)
                    .build();
            AudioRecord record = new AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                Log.w(TAG, "playback capture AudioRecord not initialized");
                return null;
            }
            Log.i(TAG, "using AudioPlaybackCapture (SDK " + Build.VERSION.SDK_INT + ")");
            return record;
        } catch (Throwable t) {
            Log.w(TAG, "AudioPlaybackCapture open failed: " + t);
            return null;
        }
    }

    private AudioRecord createRemoteSubmixRecord(int bufferSize) {
        try {
            AudioRecord record = new AudioRecord(AUDIO_SOURCE_REMOTE_SUBMIX, SAMPLE_RATE,
                    CHANNEL_MASK, ENCODING, bufferSize);
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                Log.w(TAG, "REMOTE_SUBMIX AudioRecord not initialized "
                        + "(audio policy may not expose a remote submix device)");
                return null;
            }
            Log.i(TAG, "using REMOTE_SUBMIX loopback (SDK " + Build.VERSION.SDK_INT + ")");
            return record;
        } catch (Throwable t) {
            Log.w(TAG, "REMOTE_SUBMIX open failed: " + t);
            return null;
        }
    }

    private AudioRecord createMicrophoneRecord(int bufferSize) {
        try {
            AudioRecord record = new AudioRecord(AUDIO_SOURCE_MIC, SAMPLE_RATE,
                    CHANNEL_MASK, ENCODING, bufferSize);
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                return null;
            }
            return record;
        } catch (Throwable t) {
            Log.w(TAG, "microphone AudioRecord open failed: " + t);
            return null;
        }
    }

    private MediaCodec createEncoder(int bufferSize) throws Exception {
        MediaCodec encoder = MediaCodec.createEncoderByType(MIME_TYPE_AAC);
        MediaFormat format = MediaFormat.createAudioFormat(MIME_TYPE_AAC, SAMPLE_RATE,
                CHANNEL_COUNT);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(bufferSize, 16384));
        format.setInteger(MediaFormat.KEY_PCM_ENCODING, ENCODING);
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        return encoder;
    }

    /**
     * Capture/encode/mux loop. Runs on its own thread until {@link #stop()}.
     * Mutual exclusion: {@link #stop()} only sets the volatile flag and joins.
     */
    private void captureLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioRecord internal = mInternalRecord;
        AudioRecord microphone = mMicrophoneRecord;
        int chunkShorts = Math.max(SAMPLE_RATE / 10, 1024); // ~100 ms
        short[] internalBuffer = internal != null ? new short[chunkShorts] : null;
        short[] microphoneBuffer = microphone != null ? new short[chunkShorts] : null;
        byte[] pcm = new byte[chunkShorts * BYTES_PER_SAMPLE];
        try {
            while (mRunning) {
                int pcmBytes;
                if (internalBuffer != null && microphoneBuffer != null) {
                    int internalShorts = internal.read(internalBuffer, 0, internalBuffer.length);
                    int microphoneShorts = microphone.read(microphoneBuffer, 0,
                            microphoneBuffer.length);
                    if (internalShorts < 0 && microphoneShorts < 0) {
                        Log.w(TAG, "both audio reads failed");
                        break;
                    }
                    pcmBytes = mixToPcm(internalBuffer, Math.max(0, internalShorts),
                            microphoneBuffer, Math.max(0, microphoneShorts), pcm);
                } else if (internalBuffer != null) {
                    pcmBytes = internal.read(pcm, 0, pcm.length);
                } else if (microphoneBuffer != null) {
                    pcmBytes = microphone.read(pcm, 0, pcm.length);
                } else {
                    break;
                }
                if (pcmBytes < 0) {
                    Log.w(TAG, "audio read error " + pcmBytes);
                    break;
                }
                if (pcmBytes > 0) {
                    feedEncoder(pcm, pcmBytes);
                }
            }
        } catch (Throwable t) {
            mFailed = true;
            Log.e(TAG, "audio capture loop failed", t);
        } finally {
            try {
                signalEndOfStream();
            } catch (Throwable t) {
                Log.w(TAG, "unable to signal encoder end of stream: " + t);
            }
            releaseAllQuietly();
            Log.d(TAG, "audio capture thread finished, bytes=" + mPcmBytesWritten);
        }
    }

    /**
     * Mixes internal playback audio with microphone audio.
     *
     * @return number of valid PCM bytes in {@code out} (mono 16-bit LE)
     */
    private static int mixToPcm(short[] internal, int internalCount, short[] microphone,
            int microphoneCount, byte[] out) {
        int samples = Math.max(internalCount, microphoneCount);
        if (samples <= 0) {
            return 0;
        }
        int maxSamples = out.length / BYTES_PER_SAMPLE;
        if (samples > maxSamples) {
            samples = maxSamples;
        }
        for (int i = 0; i < samples; i++) {
            int internalSample = i < internalCount ? internal[i] : 0;
            int microphoneSample = i < microphoneCount
                    ? (int) (microphone[i] * MIC_MIX_GAIN) : 0;
            int mixed = internalSample + microphoneSample;
            if (mixed > Short.MAX_VALUE) {
                mixed = Short.MAX_VALUE;
            } else if (mixed < Short.MIN_VALUE) {
                mixed = Short.MIN_VALUE;
            }
            int offset = i * BYTES_PER_SAMPLE;
            out[offset] = (byte) (mixed & 0xFF);
            out[offset + 1] = (byte) ((mixed >> 8) & 0xFF);
        }
        return samples * BYTES_PER_SAMPLE;
    }

    private void feedEncoder(byte[] pcm, int length) {
        MediaCodec encoder = mEncoder;
        if (encoder == null) {
            return;
        }
        int offset = 0;
        int starvationRetries = 0;
        while (offset < length) {
            int inputIndex = encoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
            if (inputIndex < 0) {
                drainEncoder(false);
                if (++starvationRetries > 200) {
                    Log.w(TAG, "encoder input starved, dropping " + (length - offset)
                            + " PCM bytes");
                    return;
                }
                continue;
            }
            starvationRetries = 0;
            ByteBuffer inputBuffer = encoder.getInputBuffer(inputIndex);
            if (inputBuffer == null) {
                return;
            }
            inputBuffer.clear();
            int size = Math.min(length - offset, inputBuffer.remaining());
            if (size <= 0) {
                return;
            }
            inputBuffer.put(pcm, offset, size);
            encoder.queueInputBuffer(inputIndex, 0, size, mPresentationTimeUs, 0);
            mPcmBytesWritten += size;
            mPresentationTimeUs = mPcmBytesWritten * 1_000_000L
                    / (BYTES_PER_SAMPLE * (long) CHANNEL_COUNT * SAMPLE_RATE);
            offset += size;
            drainEncoder(false);
        }
    }

    private void signalEndOfStream() {
        MediaCodec encoder = mEncoder;
        if (encoder == null) {
            return;
        }
        try {
            int inputIndex = encoder.dequeueInputBuffer(100_000L);
            if (inputIndex >= 0) {
                encoder.queueInputBuffer(inputIndex, 0, 0, mPresentationTimeUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }
            long deadline = System.currentTimeMillis() + 2_000L;
            while (System.currentTimeMillis() < deadline) {
                if (drainEncoder(true)) {
                    return;
                }
                Thread.sleep(5L);
            }
        } catch (Throwable t) {
            Log.w(TAG, "signalEndOfStream failed: " + t);
        }
    }

    /**
     * Drains encoder output into the muxer. When {@code endOfStream} is true,
     * keeps pulling until the encoder reports the END_OF_STREAM flag.
     *
     * @return true when the end-of-stream flag was seen
     */
    private boolean drainEncoder(boolean endOfStream) {
        MediaCodec encoder = mEncoder;
        if (encoder == null) {
            return true;
        }
        MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
        for (int attempts = 0; attempts < 64; attempts++) {
            int outputIndex = encoder.dequeueOutputBuffer(bufferInfo,
                    endOfStream ? DEQUEUE_TIMEOUT_US : 0L);
            if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (endOfStream) {
                    continue;
                }
                return false;
            }
            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                startMuxer(encoder.getOutputFormat());
                continue;
            }
            if (outputIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                continue;
            }
            if (outputIndex < 0) {
                return false;
            }
            ByteBuffer outputBuffer = encoder.getOutputBuffer(outputIndex);
            boolean configData = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            if (outputBuffer != null && bufferInfo.size > 0 && !configData && mMuxerStarted) {
                outputBuffer.position(bufferInfo.offset);
                outputBuffer.limit(bufferInfo.offset + bufferInfo.size);
                try {
                    mMuxer.writeSampleData(mMuxerTrackIndex, outputBuffer, bufferInfo);
                } catch (Throwable t) {
                    Log.w(TAG, "muxer write failed: " + t);
                }
            }
            boolean end = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            encoder.releaseOutputBuffer(outputIndex, false);
            if (end) {
                return true;
            }
        }
        return false;
    }

    private void startMuxer(MediaFormat outputFormat) {
        synchronized (mReleaseLock) {
            if (mMuxerStarted) {
                return;
            }
            try {
                mMuxer = new MediaMuxer(mOutputFile.getAbsolutePath(),
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                mMuxerTrackIndex = mMuxer.addTrack(outputFormat);
                mMuxer.start();
                mMuxerStarted = true;
                Log.d(TAG, "audio muxer started: " + outputFormat);
            } catch (Throwable t) {
                mFailed = true;
                Log.e(TAG, "unable to start audio muxer", t);
            }
        }
    }

    // --------------------------------------------------------------- cleanup

    private void releaseAllQuietly() {
        synchronized (mReleaseLock) {
            releaseEncoderAndMuxerLocked();
            releaseRecordsQuietly();
        }
    }

    private void releaseEncoderAndMuxerLocked() {
        MediaCodec encoder = mEncoder;
        mEncoder = null;
        if (encoder != null) {
            try {
                encoder.stop();
            } catch (Throwable ignored) {
                // encoder may not have been started
            }
            try {
                encoder.release();
            } catch (Throwable ignored) {
                // nothing to do
            }
        }
        MediaMuxer muxer = mMuxer;
        mMuxer = null;
        if (muxer != null) {
            try {
                if (mMuxerStarted) {
                    muxer.stop();
                }
            } catch (Throwable t) {
                Log.w(TAG, "unable to stop audio muxer: " + t);
            }
            try {
                muxer.release();
            } catch (Throwable ignored) {
                // nothing to do
            }
        }
        mMuxerStarted = false;
        mMuxerTrackIndex = -1;
    }

    private void releaseRecordsQuietly() {
        synchronized (mReleaseLock) {
            AudioRecord internal = mInternalRecord;
            mInternalRecord = null;
            releaseRecord(internal);
            AudioRecord microphone = mMicrophoneRecord;
            mMicrophoneRecord = null;
            releaseRecord(microphone);
        }
    }

    private static void releaseRecord(AudioRecord record) {
        if (record == null) {
            return;
        }
        try {
            if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                record.stop();
            }
        } catch (Throwable ignored) {
            // nothing to do
        }
        try {
            record.release();
        } catch (Throwable ignored) {
            // nothing to do
        }
    }

    /** Verifies the written file is a readable mp4 containing an audio track. */
    private static boolean hasAudioTrack(File file) {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "unable to verify audio track: " + t);
            return false;
        } finally {
            try {
                extractor.release();
            } catch (Throwable ignored) {
                // nothing to do
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists() && !file.delete()) {
            Log.w(TAG, "unable to delete " + file);
        }
    }
}
