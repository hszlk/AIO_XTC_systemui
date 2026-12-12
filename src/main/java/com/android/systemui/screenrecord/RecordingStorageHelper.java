package com.android.systemui.screenrecord;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * File-system side of screen recording: temp cache directory, space checks,
 * final export to the public gallery and FileProvider sharing.
 *
 * <h3>Two export branches (vendor {@code ScreenMediaRecorderEx} logic)</h3>
 * <ul>
 *   <li><b>API 29+ (W5 / Android 11)</b>: insert a row into
 *       {@link android.provider.MediaStore.Video.Media#EXTERNAL_CONTENT_URI}
 *       with {@code _display_name / mime_type / date_added / datetaken /
 *       relative_path = DCIM/Video}, then copy the temp file into the returned
 *       {@code content://} uri. No direct file access, no media scanner.</li>
 *   <li><b>API 27 (W4 / Android 8.1)</b>: copy straight to
 *       {@code Environment.getExternalStoragePublicDirectory(DCIM)/Video/<name>}
 *       and index it with {@link MediaScannerConnection#scanFile}.</li>
 * </ul>
 *
 * <p>In both branches a second copy is written into {@code cache/leak/} - the
 * only root declared by {@code res/xml/fileprovider.xml} - so the finished clip
 * can be shared through the existing {@code com.android.systemui.fileprovider}
 * authority.</p>
 *
 * <p>File name rule (vendor {@code screenrecord.f}): {@code screenrecord} +
 * {@code System.currentTimeMillis()} + {@code .mp4}.</p>
 *
 * <p>Vendor temp layout is kept: {@code getExternalCacheDir()/ScreenRecord}.
 * No cloud component, no vendor album database and no telemetry is involved.</p>
 */
public final class RecordingStorageHelper {

    private static final String TAG = "RecordingStorage";

    /** Free space required before a recording may start (vendor default: 100 MB). */
    public static final long STORAGE_REQUIRED_MB = 100L;

    /** Vendor file name rule: "screenrecord" + currentTimeMillis() + ".mp4". */
    public static final String FILE_NAME_PREFIX = "screenrecord";
    public static final String FILE_SUFFIX = ".mp4";
    public static final String MIME_TYPE = "video/mp4";

    /** Authority declared in AndroidManifest.xml for androidx FileProvider. */
    public static final String FILE_PROVIDER_AUTHORITY = "com.android.systemui.fileprovider";

    private static final String CACHE_SUBDIR = "ScreenRecord";
    /** Gallery sub-directory under DCIM (user spec: recordings go to DCIM/Video). */
    private static final String ALBUM_SUBDIR = "Video";
    /**
     * Share-root of the declared FileProvider: res/xml/fileprovider declares
     * exactly {@code <cache-path name="leak" path="leak/"/>}.
     */
    private static final String SHARE_SUBDIR = "leak";
    private static final int COPY_BUFFER = 8 * 1024;

    // MediaStore column names used by the vendor library (literal on purpose:
    // identical to the vendor ContentValues keys and safe on every API level).
    private static final String COLUMN_DISPLAY_NAME = "_display_name";
    private static final String COLUMN_MIME_TYPE = "mime_type";
    private static final String COLUMN_DATE_ADDED = "date_added";
    private static final String COLUMN_DATE_TAKEN = "datetaken";
    private static final String COLUMN_RELATIVE_PATH = "relative_path";

    /** Result of exporting a finished recording. */
    public static final class SaveResult {
        /** Saved clip (gallery copy when it has a file path, else cache copy). */
        public final File file;
        /** MediaStore content uri (API 29+) or file:// uri (API 27); null on failure. */
        public final Uri albumUri;
        /** content:// uri backed by the declared FileProvider; may be null. */
        public final Uri shareUri;
        /** Clip duration reported by MediaMetadataRetriever, in milliseconds. */
        public final long durationMs;

        SaveResult(File file, Uri albumUri, Uri shareUri, long durationMs) {
            this.file = file;
            this.albumUri = albumUri;
            this.shareUri = shareUri;
            this.durationMs = durationMs;
        }

        public boolean isValid() {
            if (durationMs <= 0L) {
                return false;
            }
            if (albumUri != null) {
                return true;
            }
            return file != null && file.exists() && file.length() > 0L;
        }
    }

    private RecordingStorageHelper() {
    }

    /** Temp directory: external cache / ScreenRecord (created on demand). */
    public static File getCacheDir(Context context) {
        File base = context.getExternalCacheDir();
        if (base == null) {
            base = context.getCacheDir();
        }
        if (base == null) {
            return null;
        }
        File dir = new File(base, CACHE_SUBDIR);
        if (dir.isDirectory()) {
            return dir;
        }
        return dir.mkdirs() || dir.isDirectory() ? dir : null;
    }

    /** Deletes leftovers of previous (interrupted) sessions. */
    public static void cleanup(Context context) {
        File dir = getCacheDir(context);
        if (dir == null) {
            return;
        }
        File[] stale = dir.listFiles();
        if (stale == null) {
            return;
        }
        for (File file : stale) {
            if (!file.delete()) {
                Log.w(TAG, "cleanup: unable to delete " + file);
            }
        }
    }

    /** True when the cache volume has at least {@link #STORAGE_REQUIRED_MB} free. */
    public static boolean hasEnoughSpace(Context context) {
        File dir = getCacheDir(context);
        if (dir == null) {
            return false;
        }
        try {
            StatFs statFs = new StatFs(dir.getAbsolutePath());
            long availableBytes = statFs.getAvailableBlocksLong() * statFs.getBlockSizeLong();
            return availableBytes >= STORAGE_REQUIRED_MB * 1024L * 1024L;
        } catch (Throwable t) {
            Log.w(TAG, "hasEnoughSpace: unable to stat " + dir, t);
            // Fail open: a stat failure must not permanently disable recording.
            return true;
        }
    }

    /** Reads the clip duration; returns 0 when the file is not a playable mp4. */
    public static long readDurationMs(File file) {
        if (file == null || !file.exists()) {
            return 0L;
        }
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            String value = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (value == null) {
                return 0L;
            }
            return Long.parseLong(value);
        } catch (Throwable t) {
            Log.w(TAG, "readDurationMs: " + file, t);
            return 0L;
        } finally {
            try {
                retriever.release();
            } catch (Throwable ignored) {
                // nothing to do
            }
        }
    }

    // ------------------------------------------------------- vendor two-branch save

    /**
     * Vendor {@code ScreenMediaRecorderEx.saveVideoToDCIM}: publishes the finished
     * clip to the gallery.
     *
     * @param subdir      sub-directory under DCIM (empty/null = DCIM root)
     * @param source      finished mp4 in the app cache
     * @param displayName file name shown in the gallery (vendor rule:
     *                    {@code screenrecord<millis>.mp4})
     * @param mimeType    {@code video/mp4}
     * @param timeMs      capture time (milliseconds); stored as seconds like vendor
     * @return MediaStore content uri (API 29+) or file:// uri (API 27)
     */
    public static Uri saveVideoToDCIM(Context context, String subdir, File source,
            String displayName, String mimeType, long timeMs) throws IOException {
        if (context == null || source == null || !source.exists()) {
            throw new IOException("invalid source for saveVideoToDCIM");
        }
        if (Build.VERSION.SDK_INT >= 29) {
            return saveThroughMediaStore(context, subdir, source, displayName, mimeType, timeMs);
        }
        return saveThroughDcimFile(context, subdir, source, displayName, mimeType);
    }

    /** API 29+: MediaStore insert + stream copy (vendor branch). */
    private static Uri saveThroughMediaStore(Context context, String subdir, File source,
            String displayName, String mimeType, long timeMs) throws IOException {
        String relativePath = Environment.DIRECTORY_DCIM;
        if (!TextUtils.isEmpty(subdir)) {
            relativePath = relativePath + File.separator + subdir;
        }
        ContentValues values = new ContentValues();
        values.put(COLUMN_DISPLAY_NAME, displayName);
        values.put(COLUMN_MIME_TYPE, mimeType);
        long seconds = timeMs / 1000L;
        values.put(COLUMN_DATE_ADDED, seconds);
        values.put(COLUMN_DATE_TAKEN, seconds);
        values.put(COLUMN_RELATIVE_PATH, relativePath);

        ContentResolver resolver = context.getContentResolver();
        Uri uri;
        try {
            uri = resolver.insert(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        } catch (Throwable t) {
            throw new IOException("MediaStore insert failed", t);
        }
        if (uri == null) {
            throw new IOException("MediaStore insert returned null");
        }
        OutputStream out = null;
        try {
            out = resolver.openOutputStream(uri, "w");
            if (out == null) {
                throw new FileNotFoundException("openOutputStream returned null for " + uri);
            }
            copy(source, out);
            out.flush();
            if (out instanceof FileOutputStream) {
                ((FileOutputStream) out).getFD().sync();
            }
            Log.i(TAG, "saved through MediaStore: " + uri + " (" + displayName + ")");
            return uri;
        } catch (IOException e) {
            deleteMediaStoreEntry(resolver, uri);
            throw e;
        } catch (Throwable t) {
            deleteMediaStoreEntry(resolver, uri);
            throw new IOException("MediaStore copy failed", t);
        } finally {
            closeQuietly(out);
        }
    }

    private static void deleteMediaStoreEntry(ContentResolver resolver, Uri uri) {
        try {
            int deleted = resolver.delete(uri, null, null);
            Log.w(TAG, "rolled back MediaStore entry " + uri + " rows=" + deleted);
        } catch (Throwable t) {
            Log.w(TAG, "unable to roll back MediaStore entry " + uri, t);
        }
    }

    /** API 27: direct DCIM copy + media scanner (vendor branch). */
    private static Uri saveThroughDcimFile(Context context, String subdir, File source,
            String displayName, String mimeType) throws IOException {
        File base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM);
        File dir = TextUtils.isEmpty(subdir) ? base : new File(base, subdir);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("unable to create " + dir);
        }
        File target = new File(dir, displayName);
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(target);
            copy(source, out);
            out.flush();
            out.getFD().sync();
        } catch (IOException e) {
            closeQuietly(out);
            if (target.exists() && !target.delete()) {
                Log.w(TAG, "unable to remove partial " + target);
            }
            throw e;
        } finally {
            closeQuietly(out);
        }
        MediaScannerConnection.scanFile(context, new String[]{target.getAbsolutePath()},
                new String[]{mimeType}, null);
        Log.i(TAG, "saved to DCIM: " + target);
        return Uri.fromFile(target);
    }

    // ------------------------------------------------------------------- export

    /**
     * Exports a finished temp recording: gallery copy (two-branch vendor
     * logic), {@code cache/leak/} share copy and FileProvider uri, then removes
     * the temp file. Returns null when the clip is not a valid recording.
     */
    public static SaveResult save(Context context, File temp) {
        if (temp == null || !temp.exists() || temp.length() <= 0) {
            Log.w(TAG, "save: empty temp file, nothing to save");
            return null;
        }
        long durationMs = readDurationMs(temp);
        if (durationMs <= 0) {
            Log.w(TAG, "save: invalid duration, dropping " + temp);
            return null;
        }

        long now = System.currentTimeMillis();
        String displayName = FILE_NAME_PREFIX + now + FILE_SUFFIX;

        // 1) Gallery copy: MediaStore on API 29+, DCIM + scanner below that.
        Uri albumUri = null;
        try {
            albumUri = saveVideoToDCIM(context, ALBUM_SUBDIR, temp, displayName, MIME_TYPE, now);
        } catch (Throwable t) {
            Log.w(TAG, "save: gallery export failed, keeping cache copy only", t);
        }

        // 2) Share copy under cache/leak/ (the only root FileProvider exposes).
        File cacheCopy = copyToShareDir(context, temp, displayName);
        Uri shareUri = null;
        if (cacheCopy != null) {
            try {
                shareUri = FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY,
                        cacheCopy);
            } catch (Throwable t) {
                Log.w(TAG, "save: unable to build FileProvider uri", t);
            }
        }

        File resultFile = null;
        if (albumUri != null && "file".equals(albumUri.getScheme())) {
            resultFile = new File(albumUri.getPath());
        }
        if (resultFile == null) {
            resultFile = cacheCopy;
        }
        if (resultFile == null) {
            // Nothing copied: keep the temp clip as the session result.
            resultFile = temp;
        }

        if (!temp.equals(resultFile) && !temp.delete()) {
            Log.w(TAG, "save: unable to delete temp " + temp);
        }
        Log.d(TAG, "save: result=" + resultFile + " albumUri=" + albumUri
                + " shareUri=" + shareUri + " durationMs=" + durationMs);
        return new SaveResult(resultFile, albumUri, shareUri, durationMs);
    }

    /** Share directory exposed by the FileProvider ({@code cache/leak/}). */
    public static File getShareDir(Context context) {
        File cache = context.getCacheDir();
        if (cache == null) {
            return null;
        }
        File dir = new File(cache, SHARE_SUBDIR);
        if (dir.isDirectory()) {
            return dir;
        }
        return dir.mkdirs() || dir.isDirectory() ? dir : null;
    }

    private static File copyToShareDir(Context context, File source, String displayName) {
        File shareDir = getShareDir(context);
        if (shareDir == null) {
            Log.w(TAG, "no FileProvider share dir");
            return null;
        }
        File target = new File(shareDir, displayName);
        return copyFile(source, target) ? target : null;
    }

    // ------------------------------------------------------------------ helpers

    private static void copy(File source, OutputStream out) throws IOException {
        InputStream in = new FileInputStream(source);
        try {
            byte[] buffer = new byte[COPY_BUFFER];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        } finally {
            closeQuietly(in);
        }
    }

    private static boolean copyFile(File source, File target) {
        if (source == null || target == null) {
            return false;
        }
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new FileInputStream(source);
            out = new FileOutputStream(target);
            byte[] buffer = new byte[COPY_BUFFER];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            out.flush();
            return true;
        } catch (IOException e) {
            Log.w(TAG, "copyFile: " + source + " -> " + target, e);
            if (target.exists() && !target.delete()) {
                Log.w(TAG, "copyFile: unable to remove partial " + target);
            }
            return false;
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }
}
