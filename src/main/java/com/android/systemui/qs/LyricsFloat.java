package com.android.systemui.qs;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * "Desktop lyrics" style floating caption: colored text with a contrasting outline
 * (karaoke style), no background. Long-press (~450ms) starts a drag; a plain
 * tap hides it. The text is clamped to the screen.
 */
public final class LyricsFloat {

    private static WindowManager sWm;
    private static LyricView sView;
    private static boolean sShowing;

    private LyricsFloat() {
    }

    public static boolean isShowing() {
        return sShowing;
    }

    public static void toggle(Context context) {
        if (sShowing) {
            hide();
        } else {
            show(context);
        }
    }

    public static void show(Context context) {
        if (sShowing) {
            return;
        }
        Context app = context.getApplicationContext();
        sWm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        if (sWm == null) {
            return;
        }
        LyricView text = new LyricView(app, false);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 40;
        lp.y = 120;
        lp.setTitle("XTCLyrics");
        text.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) ->
                view.post(() -> {
                    if (sView != view) return;
                    int x = clampX(view, lp.x);
                    int y = clampY(view, lp.y);
                    if (x != lp.x || y != lp.y) {
                        lp.x = x;
                        lp.y = y;
                        sWm.updateViewLayout(view, lp);
                    }
                }));
        text.setOnTouchListener(new View.OnTouchListener() {
            private float mDownRawX, mDownRawY;
            private int mStartX, mStartY;
            private boolean mMoved;
            private Runnable mDragStart = new Runnable() {
                @Override
                public void run() {
                    mMoved = true; // long-press arms the drag
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        mDownRawX = event.getRawX();
                        mDownRawY = event.getRawY();
                        mStartX = lp.x;
                        mStartY = lp.y;
                        mMoved = false;
                        v.postDelayed(mDragStart, 450L);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (!mMoved) {
                            return true; // not armed yet: plain scroll under it
                        }
                        lp.x = clampX(v, mStartX + Math.round(event.getRawX() - mDownRawX));
                        lp.y = clampY(v, mStartY + Math.round(event.getRawY() - mDownRawY));
                        try {
                            sWm.updateViewLayout(v, lp);
                        } catch (Throwable ignored) {
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        v.removeCallbacks(mDragStart);
                        if (!mMoved) {
                            hide(); // a plain tap hides the caption
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.removeCallbacks(mDragStart);
                        return true;
                    default:
                        return true;
                }
            }
        });
        try {
            sWm.addView(text, lp);
            sView = text;
            sShowing = true;
        } catch (Throwable ignored) {
        }
    }

    public static void hide() {
        if (sView != null && sWm != null) {
            try {
                sWm.removeView(sView);
            } catch (Throwable ignored) {
            }
        }
        sView = null;
        sShowing = false;
    }

    private static int clampX(View view, int x) {
        int screenW = view.getResources().getDisplayMetrics().widthPixels;
        int w = Math.min(view.getWidth(), screenW);
        return Math.max(0, Math.min(x, screenW - w));
    }

    private static int clampY(View view, int y) {
        int screenH = view.getResources().getDisplayMetrics().heightPixels;
        int bottom = Math.round(8f * view.getResources().getDisplayMetrics().density);
        return Math.max(0, Math.min(y, screenH - view.getHeight() - bottom));
    }

    /** Live text: current lyric line (title fallback when no lrc exists). */
    public static void updateText(String line) {
        if (sView != null && line != null) {
            sView.setText(line);
        }
    }

    static void refreshStyle() {
        if (sView != null) sView.applyStyle(PanelAppearance.get(sView.getContext()));
    }

    static final class LyricView extends View {
        private final TextPaint mFill = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics mFm = new Paint.FontMetrics();
        private final boolean mPreview;
        private String mText = "歌词";
        private String mDisplayText = mText;

        LyricView(Context c, boolean preview) {
            super(c);
            mPreview = preview;
            if (preview) mText = "歌词预览";
            mFill.setTypeface(Typeface.DEFAULT_BOLD);
            mStroke.setTypeface(Typeface.DEFAULT_BOLD);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeJoin(Paint.Join.ROUND);
            mStroke.setStrokeCap(Paint.Cap.ROUND);
            applyStyle(PanelAppearance.get(c));
        }

        void applyStyle(PanelAppearance appearance) {
            float sizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                    appearance.lyricSize, getResources().getDisplayMetrics());
            mFill.setColor(appearance.lyricColor);
            mFill.setTextSize(sizePx);
            mStroke.setColor(Color.luminance(appearance.lyricColor) > 0.17f
                    ? Color.BLACK : Color.WHITE);
            mStroke.setTextSize(sizePx);
            mStroke.setStrokeWidth(sizePx * 0.32f);
            mFill.getFontMetrics(mFm);
            requestLayout();
            invalidate();
        }

        void setText(String t) {
            if (t == null || t.equals(mText)) {
                return;
            }
            mText = t;
            requestLayout();
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int naturalWidth = (int) Math.ceil(mFill.measureText(mText) + mStroke.getStrokeWidth());
            int width = resolveSize(Math.min(naturalWidth,
                    getResources().getDisplayMetrics().widthPixels), wSpec);
            mDisplayText = TextUtils.ellipsize(mText, mFill,
                    Math.max(0f, width - mStroke.getStrokeWidth()), TextUtils.TruncateAt.END)
                    .toString();
            int h = (int) Math.ceil(mFm.bottom - mFm.top + mStroke.getStrokeWidth());
            setMeasuredDimension(width, resolveSize(h, hSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float baseline = getHeight() * 0.5f - (mFm.ascent + mFm.descent) * 0.5f;
            float x = mPreview ? (getWidth() - mFill.measureText(mDisplayText)) * 0.5f
                    : mStroke.getStrokeWidth() * 0.5f;
            canvas.drawText(mDisplayText, x, baseline, mStroke);
            canvas.drawText(mDisplayText, x, baseline, mFill);
        }
    }
}
