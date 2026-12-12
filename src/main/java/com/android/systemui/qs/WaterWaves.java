package com.android.systemui.qs;

/** Small damped wave tank with reflecting walls; normalized coordinates and height. */
final class WaterWaves {
    private static final int COUNT = 33, LAST = COUNT - 1;
    private static final float STEP = 1f / 240f;
    private static final float SPEED = 1.25f;
    private static final float STIFFNESS = SPEED * SPEED * LAST * LAST;
    private final float[] height = new float[COUNT];
    private final float[] velocity = new float[COUNT];
    private final float[] nextVelocity = new float[COUNT];
    private long last = -1L;
    private boolean active;

    void step(long now) {
        if (last < 0L) { last = now; return; }
        if (now <= last) return;
        float elapsed = (now - last) / 1000f;
        last = now;
        if (!active) return;
        if (elapsed > 6f) { clear(); return; }
        float duration = Math.min(.12f, elapsed);
        if (elapsed > duration) {
            float decay = (float)Math.exp(-1.8f * (elapsed - duration));
            for (int i = 0; i < COUNT; i++) { height[i] *= decay; velocity[i] *= decay; }
        }
        int steps = Math.max(1, (int)Math.ceil(duration / STEP));
        float dt = duration / steps;
        for (int n = 0; n < steps; n++) {
            for (int i = 0; i < COUNT; i++) {
                float left = height[i == 0 ? 1 : i - 1];
                float right = height[i == LAST ? LAST - 1 : i + 1];
                float force = STIFFNESS * (left - 2f * height[i] + right);
                nextVelocity[i] = (velocity[i] + force * dt) / (1f + 2.1f * dt);
            }
            for (int i = 0; i < COUNT; i++) {
                velocity[i] = nextVelocity[i];
                height[i] += velocity[i] * dt;
            }
            normalize();
        }
    }

    void kick(float position, float strength) {
        if (!Float.isFinite(position) || !Float.isFinite(strength)) return;
        position = Math.max(0f, Math.min(1f, position));
        strength = Math.max(-1f, Math.min(1f, strength));
        if (Math.abs(strength) < .00001f) return;
        active = true;
        for (int i = 0; i < COUNT; i++) {
            float distance = (i / (float)LAST - position) / .085f;
            velocity[i] += strength * 7f * (float)Math.exp(-.5f * distance * distance);
        }
        normalize();
    }

    private void normalize() {
        float mean = .5f * (height[0] + height[LAST]);
        float meanVelocity = .5f * (velocity[0] + velocity[LAST]);
        for (int i = 1; i < LAST; i++) { mean += height[i]; meanVelocity += velocity[i]; }
        mean /= LAST;
        meanVelocity /= LAST;
        float peak = 0f, speed = 0f;
        for (int i = 0; i < COUNT; i++) {
            height[i] -= mean;
            velocity[i] -= meanVelocity;
            peak = Math.max(peak, Math.abs(height[i]));
            speed = Math.max(speed, Math.abs(velocity[i]));
        }
        float fit = Math.min(peak > .9f ? .9f / peak : 1f, speed > 8f ? 8f / speed : 1f);
        if (fit < 1f) {
            for (int i = 0; i < COUNT; i++) { height[i] *= fit; velocity[i] *= fit; }
        }
    }

    float sample(float u) { return interpolate(u, false); }
    float slope(float u) { return interpolate(u, true); }

    private float interpolate(float u, boolean derivative) {
        if (!Float.isFinite(u)) return 0f;
        float x = Math.max(0f, Math.min(1f, u)) * LAST;
        int i = Math.min(LAST - 1, (int)x);
        float t = x - i;
        float a = height[i], b = height[i + 1];
        float da = i == 0 ? 0f : (height[i + 1] - height[i - 1]) * .5f;
        float db = i + 1 == LAST ? 0f : (height[i + 2] - height[i]) * .5f;
        float c = 3f * (b - a) - 2f * da - db;
        float d = 2f * (a - b) + da + db;
        return derivative ? (da + t * (2f * c + 3f * t * d)) * LAST
                : a + t * (da + t * (c + t * d));
    }

    void reset() { clear(); last = -1L; }

    private void clear() {
        active = false;
        for (int i = 0; i < COUNT; i++) { height[i] = velocity[i] = nextVelocity[i] = 0f; }
    }
}
