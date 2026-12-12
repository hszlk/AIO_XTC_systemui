package com.android.systemui.qs;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.text.TextUtils;
import android.util.Log;

import java.util.Collections;
import java.util.List;

/** One cached track and one worker; stale or queued track lookups are discarded. */
final class LyricsLoader {
    interface Callback {
        void onLoaded(List<LrcUtil.Line> lines);
    }

    interface Source {
        List<LrcUtil.Line> load(String title, String artist, String embedded, String netEaseId);
    }

    private final Handler mMain;
    private final Source mSource;
    private HandlerThread mThread;
    private Handler mWorker;
    private int mGeneration;
    private String mTitle;
    private String mArtist;
    private String mEmbedded;
    private String mNetEaseId;
    private List<LrcUtil.Line> mCached;
    private Callback mCallback;

    LyricsLoader(Handler main) {
        this(main, new Source() {
            @Override
            public List<LrcUtil.Line> load(String title, String artist, String embedded,
                    String netEaseId) {
                List<LrcUtil.Line> lines = LrcUtil.parse(embedded);
                if (lines.isEmpty() && netEaseId != null) {
                    lines = LrcUtil.findNetEaseCache(netEaseId);
                }
                if (lines.isEmpty()) {
                    String combined = TextUtils.isEmpty(artist) ? title : artist + " - " + title;
                    lines = LrcUtil.findForTitle(title, combined);
                }
                return lines;
            }
        });
    }

    LyricsLoader(Handler main, Source source) {
        mMain = main;
        mSource = source;
    }

    // Called only on the main thread, and only while floating lyrics are needed.
    void request(final String title, final String artist, final String embedded,
            final String netEaseId, Callback callback) {
        mCallback = callback;
        if (TextUtils.equals(title, mTitle) && TextUtils.equals(artist, mArtist)
                && TextUtils.equals(embedded, mEmbedded)
                && TextUtils.equals(netEaseId, mNetEaseId)) {
            if (mCached != null) {
                callback.onLoaded(mCached);
            }
            return;
        }
        mTitle = title;
        mArtist = artist;
        mEmbedded = embedded;
        mNetEaseId = netEaseId;
        mCached = null;
        callback.onLoaded(Collections.<LrcUtil.Line>emptyList());
        final int generation = ++mGeneration;
        if (mWorker == null) {
            mThread = new HandlerThread("nowplaying-lyrics", Process.THREAD_PRIORITY_BACKGROUND);
            mThread.start();
            mWorker = new Handler(mThread.getLooper());
        }
        mWorker.removeCallbacksAndMessages(null);
        mWorker.post(new Runnable() {
            @Override
            public void run() {
                List<LrcUtil.Line> loaded;
                try {
                    loaded = mSource.load(title, artist, embedded, netEaseId);
                } catch (Throwable error) {
                    Log.w("NowPlaying", "lyrics lookup failed", error);
                    loaded = Collections.emptyList();
                }
                final List<LrcUtil.Line> result = loaded;
                mMain.post(new Runnable() {
                    @Override
                    public void run() {
                        if (generation == mGeneration) {
                            mCached = result;
                            mCallback.onLoaded(result);
                        }
                    }
                });
            }
        });
    }

    void clear() {
        ++mGeneration;
        mTitle = null;
        mArtist = null;
        mEmbedded = null;
        mNetEaseId = null;
        mCached = null;
        mCallback = null;
        if (mWorker != null) {
            mWorker.removeCallbacksAndMessages(null);
        }
    }

    void close() {
        clear();
        if (mThread != null) {
            mThread.quitSafely();
            mThread = null;
            mWorker = null;
        }
    }
}
