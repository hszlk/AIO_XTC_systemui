package com.android.systemui.qs;

final class SliderGesture {
    private SliderGesture() {}

    static boolean vertical(float dx, float dy, int slop) {
        return Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.25f;
    }

    static boolean left(float dx, float dy, int slop) {
        return dx < -slop * 2f && -dx > Math.abs(dy) * 1.35f;
    }

    static boolean inAdjustLane(float x, float center, float width) {
        return width > 0f && Math.abs(x - center) <= width * 0.32f;
    }
}
