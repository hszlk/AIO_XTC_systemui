package com.android.systemui.qs;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;

/** A clipped liquid level driven by reflected waves, gravity and level changes. */
final class WaterFill {
    private static final float CHANGE_EPSILON = .0001f;
    private static final int SEGMENTS = 16;

    private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHighlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mSurface = new Path();
    private final Path mBody = new Path();
    private float mFraction = Float.NaN;
    private final WaterWaves mWaves = new WaterWaves();
    private float mTilt;
    private long mLastLevel;
    private float mDragPosition = .5f;
    private float mRenderMeniscus, mRenderTilt, mRenderWaveScale, mRenderIdle, mRenderPhase;

    WaterFill() {
        mHighlight.setStyle(Paint.Style.STROKE);
        mHighlight.setStrokeCap(Paint.Cap.ROUND);
        mHighlight.setStrokeJoin(Paint.Join.ROUND);
    }

    /** The fraction always sets the real level; animation only bends its surface. */
    boolean draw(Canvas canvas, RectF bounds, Path clip, float fraction, int color) {
        if (bounds.isEmpty()) {
            reset();
            return false;
        }
        fraction = clampFraction(fraction);
        long now = SystemClock.uptimeMillis();
        mWaves.step(now);
        if (Float.isNaN(mFraction)) {
            mFraction = fraction;
        } else if (Math.abs(fraction - mFraction) > CHANGE_EPSILON) {
            float delta = fraction - mFraction;
            float seconds = Math.max(.02f, Math.min(.25f, (now - mLastLevel) / 1000f));
            float speed = Math.abs(delta) / seconds;
            float kick = Math.copySign(Math.min(.9f,
                    Math.abs(delta) * 2f + Math.min(3f, speed) * .055f), delta);
            mWaves.kick(mDragPosition, kick);
            mFraction = fraction;
        }
        mLastLevel = now;
        // Exact endpoints never show a false empty space or a residual drop.
        if (fraction <= 0f || fraction >= 1f) {
            mWaves.reset();
            if (fraction >= 1f) {
                int saved = canvas.save();
                try {
                    canvas.clipPath(clip);
                    mFill.setColor(color);
                    canvas.drawRect(bounds, mFill);
                } finally {
                    canvas.restoreToCount(saved);
                }
            }
            return false;
        }

        float width = bounds.width(), height = bounds.height();
        float size = Math.min(width, height);
        float level = bounds.bottom - height * fraction;
        float room = Math.min(level - bounds.top, bounds.bottom - level);
        float meniscus = Math.min(size * .055f, room * .28f);
        float posture = Math.min(size * .34f, room * .5f) * mTilt;
        float waveScale = Math.min(size * .32f, room * .65f);
        // Barely moving at rest. Acceleration/drag supplies the visible energy.
        float idleAmplitude = Math.min(size * .003f, room * .008f);
        float travelPhase = (now % 12000L) * (float)(2.0 * Math.PI / 6000.0);
        float maximumWave = 0f;
        for (int i = 0; i <= 64; i++) {
            maximumWave = Math.max(maximumWave, Math.abs(mWaves.sample(i / 64f)));
        }
        float maximum = meniscus * (2f / 3f) + Math.abs(posture)
                + maximumWave * waveScale + idleAmplitude * 1.6f;
        float fit = maximum > room * .90f ? room * .90f / maximum : 1f;
        mRenderMeniscus = meniscus * fit;
        mRenderTilt = posture * fit;
        mRenderWaveScale = waveScale * fit;
        mRenderIdle = idleAmplitude * fit;
        mRenderPhase = travelPhase;

        // Cubic Hermite segments form a smooth continuous edge without allocations.
        mSurface.rewind();
        float u = 0f;
        float y = level + renderOffset(u);
        float slope = renderSlope(u);
        mSurface.moveTo(bounds.left, y);
        for (int i = 1; i <= SEGMENTS; i++) {
            float nextU = i / (float)SEGMENTS;
            float nextY = level + renderOffset(nextU);
            float nextSlope = renderSlope(nextU);
            float step = 1f / SEGMENTS;
            float x = bounds.left + width * u;
            float nextX = bounds.left + width * nextU;
            mSurface.cubicTo(x + width * step / 3f,
                    y + slope * step / 3f,
                    nextX - width * step / 3f,
                    nextY - nextSlope * step / 3f,
                    nextX, nextY);
            u = nextU;
            y = nextY;
            slope = nextSlope;
        }
        mBody.set(mSurface);
        mBody.lineTo(bounds.right, bounds.bottom);
        mBody.lineTo(bounds.left, bounds.bottom);
        mBody.close();

        int saved = canvas.save();
        try {
            canvas.clipPath(clip);
            mFill.setColor(color);
            canvas.drawPath(mBody, mFill);
            // Pale blue follows the same surface and remains clipped to the cup.
            int alpha = Math.round((color >>> 24) * .55f);
            mHighlight.setColor((alpha << 24) | 0x00C9EEFF);
            mHighlight.setStrokeWidth(Math.max(.7f, Math.min(1.4f, size * .022f)));
            canvas.drawPath(mSurface, mHighlight);
        } finally {
            canvas.restoreToCount(saved);
        }
        return true;
    }

    void reset() {
        mFraction = Float.NaN;
        mWaves.reset();
        mTilt = 0f;
        mLastLevel = 0L;
        mDragPosition = .5f;
    }

    void onMotion(float tilt, float impulse) {
        if (Float.isFinite(tilt)) mTilt = Math.max(-1f, Math.min(1f, tilt));
        if (!Float.isFinite(impulse) || Math.abs(impulse) < .002f) return;
        mWaves.step(SystemClock.uptimeMillis());
        // A horizontal acceleration pushes one wall; the packet travels and reflects.
        mWaves.kick(impulse > 0f ? .12f : .88f, Math.min(.85f, Math.abs(impulse)));
    }

    void onDrag(float across, float verticalFraction) {
        if (Float.isFinite(across)) mDragPosition = clampFraction(across);
        if (!Float.isFinite(verticalFraction) || Math.abs(verticalFraction) < .0005f) return;
        mWaves.step(SystemClock.uptimeMillis());
        mWaves.kick(mDragPosition, Math.max(-.7f, Math.min(.7f, verticalFraction * 2.5f)));
    }

    private float renderOffset(float u) {
        float x = 2f * u - 1f;
        return mRenderMeniscus * (1f / 3f - x * x) + mRenderTilt * x
                + mWaves.sample(u) * mRenderWaveScale
                + travelingOffset(u, mRenderIdle, mRenderPhase);
    }

    private float renderSlope(float u) {
        return -4f * mRenderMeniscus * (2f * u - 1f) + 2f * mRenderTilt
                + mWaves.slope(u) * mRenderWaveScale
                + travelingSlope(u, mRenderIdle, mRenderPhase);
    }

    static float clampFraction(float fraction) {
        return Float.isNaN(fraction) ? 0f : Math.max(0f, Math.min(1f, fraction));
    }

    /** Positive screen Y at the center makes the edges rise like a cup meniscus. */
    static float surfaceOffset(float u, float meniscus, float tilt, float wave) {
        float x = 2f * u - 1f;
        // Every term integrates to zero: bending cannot replace the requested level.
        return meniscus * (1f / 3f - x * x) + tilt * x
                + wave * (float)Math.sin(2f * Math.PI * u);
    }

    static float travelingOffset(float u, float amplitude, float phase) {
        return amplitude * ((float)Math.sin(2f * Math.PI * u - phase)
                + .6f * (float)Math.sin(4f * Math.PI * u + phase * 2f));
    }

    private static float travelingSlope(float u, float amplitude, float phase) {
        return amplitude * (2f * (float)Math.PI * (float)Math.cos(2f * Math.PI * u - phase)
                + 2.4f * (float)Math.PI * (float)Math.cos(4f * Math.PI * u + phase * 2f));
    }

    private static float surfaceSlope(float u, float meniscus, float tilt, float wave) {
        return -4f * meniscus * (2f * u - 1f) + 2f * tilt
                + wave * (float)(2f * Math.PI * Math.cos(2f * Math.PI * u));
    }
}
