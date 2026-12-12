package com.android.systemui.qs;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;
import android.view.View;

/** Visible-only, low-rate posture and slosh input for liquid level pills. */
final class WaterMotion implements SensorEventListener, DisplayManager.DisplayListener {
    private static final int SAMPLE_US = 50_000;
    private static final long FRAME_MS = 50L;
    private static final long IMPULSE_MS = 120L;
    private static final float TILT_EPSILON = .018f;
    private static final float SHAKE_THRESHOLD = .18f;
    private static final float GYRO_THRESHOLD = .45f;

    private final View mHost;
    private final WaterFill mFill;
    private final Runnable mChanged;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private SensorManager mSensors;
    private DisplayManager mDisplays;
    private Sensor mAccelerometer;
    private Sensor mGyroscope;
    private boolean mServicesResolved;
    private boolean mSensorsResolved;
    private boolean mRequested;
    private boolean mDisplayListening;
    private boolean mAccelerometerAttempted;
    private boolean mGyroscopeAttempted;
    private boolean mAccelerometerRegistered;
    private boolean mGyroscopeRegistered;
    private boolean mHaveGravity;
    private int mDisplayId = Display.DEFAULT_DISPLAY;
    private int mRotation = Surface.ROTATION_0;
    private float mGravityX;
    private float mGravityY;
    private float mGravityZ;
    private float mScreenGravityX;
    private float mScreenGravityY;
    private float mTilt;
    private float mSentTilt;
    private float mPendingImpulse;
    private long mAccelerometerNs;
    private long mLastDispatchMs;
    private long mLastImpulseMs;

    WaterMotion(View host, WaterFill fill) {
        this(host, fill, host::postInvalidateOnAnimation);
    }

    WaterMotion(View host, WaterFill fill, Runnable changed) {
        mHost = host;
        mFill = fill;
        mChanged = changed;
    }

    /** The owning view supplies attachment/visibility and partial-fill changes. */
    void setVisible(boolean visible) {
        mRequested = visible;
        updateListening();
    }

    private boolean hostVisible() {
        return mRequested && mHost.isAttachedToWindow() && mHost.isShown()
                && mHost.getWindowVisibility() == View.VISIBLE;
    }

    private void resolveServices() {
        if (mServicesResolved) return;
        mServicesResolved = true;
        Context context = mHost.getContext();
        try {
            mSensors = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        } catch (RuntimeException ignored) { }
        try {
            mDisplays = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        } catch (RuntimeException ignored) { }
    }

    private void resolveSensors() {
        if (mSensorsResolved || mSensors == null) return;
        mSensorsResolved = true;
        try {
            mAccelerometer = mSensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        } catch (RuntimeException ignored) { }
        try {
            mGyroscope = mSensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        } catch (RuntimeException ignored) { }
    }

    private Display hostDisplay() {
        Display display = mHost.getDisplay();
        if (display == null && mDisplays != null) {
            try {
                display = mDisplays.getDisplay(mDisplayId);
            } catch (RuntimeException ignored) { }
        }
        return display;
    }

    private void updateListening() {
        if (!hostVisible()) {
            stopSensors();
            if (mDisplayListening && mDisplays != null) {
                try {
                    mDisplays.unregisterDisplayListener(this);
                } catch (RuntimeException ignored) { }
            }
            mDisplayListening = false;
            return;
        }
        resolveServices();
        Display display = hostDisplay();
        if (display != null) {
            mDisplayId = display.getDisplayId();
            mRotation = display.getRotation();
        }
        if (!mDisplayListening && mDisplays != null) {
            try {
                mDisplays.registerDisplayListener(this, mHandler);
                mDisplayListening = true;
            } catch (RuntimeException ignored) { }
        }
        // Unknown, dozing, suspended and off displays never request sensor samples.
        if (display == null || display.getState() != Display.STATE_ON) {
            stopSensors();
            return;
        }
        resolveSensors();
        // Gyroscope input is optional; accelerometer posture remains useful alone.
        if (!mAccelerometerAttempted && mAccelerometer != null) {
            mAccelerometerAttempted = true;
            try {
                mAccelerometerRegistered = mSensors.registerListener(this,
                        mAccelerometer, SAMPLE_US, mHandler);
            } catch (RuntimeException ignored) { }
        }
        if (!mGyroscopeAttempted && mGyroscope != null) {
            mGyroscopeAttempted = true;
            try {
                mGyroscopeRegistered = mSensors.registerListener(this,
                        mGyroscope, SAMPLE_US, mHandler);
            } catch (RuntimeException ignored) { }
        }
    }

    private void stopSensors() {
        boolean hadMotion = mHaveGravity || mTilt != 0f || mPendingImpulse != 0f;
        if ((mAccelerometerRegistered || mGyroscopeRegistered) && mSensors != null) {
            try {
                mSensors.unregisterListener(this);
            } catch (RuntimeException ignored) { }
        }
        mAccelerometerRegistered = false;
        mGyroscopeRegistered = false;
        mAccelerometerAttempted = false;
        mGyroscopeAttempted = false;
        mHaveGravity = false;
        mAccelerometerNs = 0L;
        mLastDispatchMs = 0L;
        mLastImpulseMs = 0L;
        mPendingImpulse = 0f;
        mGravityX = mGravityY = mGravityZ = 0f;
        mScreenGravityX = mScreenGravityY = 0f;
        mTilt = mSentTilt = 0f;
        if (hadMotion) mFill.onMotion(0f, 0f);
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!hostVisible()) {
            updateListening();
            return;
        }
        if (!mAccelerometerRegistered && !mGyroscopeRegistered) return;
        Display display = hostDisplay();
        if (display == null || display.getState() != Display.STATE_ON) {
            updateListening();
            return;
        }
        mRotation = display.getRotation();
        if (event.values.length < 3) return;
        float x = event.values[0], y = event.values[1], z = event.values[2];
        if (!finite(x) || !finite(y) || !finite(z)) return;
        long now = SystemClock.uptimeMillis();
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ACCELEROMETER && mAccelerometerRegistered) {
            onAccelerometer(x, y, z, event.timestamp, now);
        } else if (type == Sensor.TYPE_GYROSCOPE && mGyroscopeRegistered) {
            onGyroscope(x, y, z, now);
        }
        dispatch(now);
    }

    private void onAccelerometer(float x, float y, float z, long timestamp, long now) {
        boolean first = !mHaveGravity;
        if (first || timestamp <= mAccelerometerNs
                || timestamp - mAccelerometerNs > 1_000_000_000L) {
            mGravityX = x;
            mGravityY = y;
            mGravityZ = z;
            mHaveGravity = true;
            first = true;
        } else {
            float seconds = Math.min(.2f, (timestamp - mAccelerometerNs) * 1e-9f);
            float blend = seconds / (.24f + seconds);
            mGravityX += (x - mGravityX) * blend;
            mGravityY += (y - mGravityY) * blend;
            mGravityZ += (z - mGravityZ) * blend;
        }
        mAccelerometerNs = timestamp;
        mScreenGravityX = screenX(mGravityX, mGravityY);
        mScreenGravityY = screenY(mGravityX, mGravityY);
        float planar = hypot(mScreenGravityX, mScreenGravityY);
        float magnitude = hypot(planar, mGravityZ);
        float target = 0f;
        if (magnitude > 3f) {
            // Fade out roll when face-up/down, where the in-plane direction is noise.
            float posture = clamp((planar / magnitude - .12f) / .2f, 0f, 1f);
            float denominator = Math.max(2.2f, hypot(mScreenGravityY, mGravityZ));
            // Android sensor Y points upward; canvas Y points downward.
            target = clamp(mScreenGravityX / denominator, -1f, 1f) * posture;
        }
        mTilt += (target - mTilt) * (first ? 1f : .4f);
        if (!first) {
            float linearX = x - mGravityX;
            float linearY = y - mGravityY;
            float linearZ = z - mGravityZ;
            float residual = hypot(hypot(linearX, linearY), linearZ);
            if (residual > SHAKE_THRESHOLD) {
                float across = screenX(linearX, linearY);
                float direction = across;
                if (Math.abs(direction) < .025f) direction = screenY(linearX, linearY) * .35f;
                if (Math.abs(direction) < .025f) direction = linearZ * .2f;
                if (Math.abs(direction) >= .025f) {
                    float impulse = Math.min(.85f, (residual - SHAKE_THRESHOLD) * .16f);
                    queueImpulse(direction < 0f ? -impulse : impulse, now);
                }
            }
        }
    }

    private void onGyroscope(float x, float y, float z, long now) {
        if (!mHaveGravity) return;
        float gx = screenX(x, y), gy = screenY(x, y);
        float magnitude = hypot(hypot(mScreenGravityX, mScreenGravityY), mGravityZ);
        if (magnitude < 3f) return;
        // Project angular velocity perpendicular to gravity: yaw cannot stir water.
        float ux = mScreenGravityX / magnitude;
        float uy = mScreenGravityY / magnitude;
        float uz = mGravityZ / magnitude;
        float yaw = gx * ux + gy * uy + z * uz;
        float px = gx - yaw * ux;
        float py = gy - yaw * uy;
        float pz = z - yaw * uz;
        float speed = hypot(hypot(px, py), pz);
        if (speed <= GYRO_THRESHOLD) return;
        float direction = py + pz * .7f;
        if (Math.abs(direction) < .12f) direction = px * .4f;
        if (Math.abs(direction) < .12f) return;
        float impulse = Math.min(.5f, (speed - GYRO_THRESHOLD) * .18f);
        queueImpulse(direction < 0f ? -impulse : impulse, now);
    }

    private void queueImpulse(float impulse, long now) {
        if (Math.abs(impulse) < .008f || now - mLastImpulseMs < IMPULSE_MS) return;
        mPendingImpulse = clamp(mPendingImpulse + impulse, -.85f, .85f);
        mLastImpulseMs = now;
    }

    private void dispatch(long now) {
        if (now - mLastDispatchMs < FRAME_MS) return;
        if (Math.abs(mTilt - mSentTilt) < TILT_EPSILON
                && Math.abs(mPendingImpulse) < .008f) return;
        mFill.onMotion(mTilt, mPendingImpulse);
        mSentTilt = mTilt;
        mPendingImpulse = 0f;
        mLastDispatchMs = now;
        mChanged.run();
    }

    private float screenX(float x, float y) {
        switch (mRotation) {
            case Surface.ROTATION_90: return -y;
            case Surface.ROTATION_180: return -x;
            case Surface.ROTATION_270: return y;
            default: return x;
        }
    }

    private float screenY(float x, float y) {
        switch (mRotation) {
            case Surface.ROTATION_90: return x;
            case Surface.ROTATION_180: return -y;
            case Surface.ROTATION_270: return -x;
            default: return y;
        }
    }

    private static float hypot(float x, float y) {
        return (float) Math.sqrt(x * x + y * y);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    @Override public void onDisplayAdded(int displayId) { updateListening(); }
    @Override public void onDisplayRemoved(int displayId) {
        if (displayId == mDisplayId) updateListening();
    }
    @Override public void onDisplayChanged(int displayId) {
        if (displayId == mDisplayId) {
            updateListening();
            Display display = hostDisplay();
            if (hostVisible() && display != null && display.getState() == Display.STATE_ON) {
                mChanged.run();
            }
        }
    }
}
