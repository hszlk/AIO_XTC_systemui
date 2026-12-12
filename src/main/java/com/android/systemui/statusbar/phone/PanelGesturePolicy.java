package com.android.systemui.statusbar.phone;

/** Device-specific trigger rules; panel height and animation remain shared. */
public abstract class PanelGesturePolicy {
    public static PanelGesturePolicy forSdk(int sdk) {
        return sdk >= 30 ? new W5() : new W4();
    }

    public abstract float minimumFlingVelocity(float density);

    public abstract boolean interceptPanel(float dx, float dy, int slop, boolean animating);

    public abstract boolean startPanel(float dx, float dy, int slop, boolean startedClosed);

    public boolean openOnRelease(boolean startedClosed, boolean dragged, float fraction,
            float speed, float velocityY, float minimumFlingVelocity) {
        return speed < minimumFlingVelocity ? fraction > 0.9f : velocityY > 0f;
    }

    public boolean closeOnShortUpwardDrag(boolean startedClosed, float dy,
            int slop, int panelHeight) {
        return false;
    }

    public abstract boolean releaseScrollOnIntercept(float dy, int slop, boolean canScrollDown);

    public abstract boolean releaseScrollOnMove(float downY, int bottom,
            boolean stayedAtStart, boolean canScrollDown, float dy, int slop);

    private static final class W4 extends PanelGesturePolicy {
        @Override
        public float minimumFlingVelocity(float density) {
            return 250f * density;
        }

        @Override
        public boolean interceptPanel(float dx, float dy, int slop, boolean animating) {
            return (dy < -slop && -dy > 0.8f * Math.abs(dx))
                    || (animating && Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx));
        }

        @Override
        public boolean startPanel(float dx, float dy, int slop, boolean startedClosed) {
            if (startedClosed) {
                return dy > slop;
            }
            if (dy < 0f) {
                return interceptPanel(dx, dy, slop, false);
            }
            return dy > slop && dy > Math.abs(dx);
        }

        @Override
        public boolean openOnRelease(boolean startedClosed, boolean dragged, float fraction,
                float speed, float velocityY, float minimumFlingVelocity) {
            if (startedClosed) {
                return dragged && (Math.abs(velocityY) >= minimumFlingVelocity
                        ? velocityY > 0f : fraction >= 0.22f);
            }
            return super.openOnRelease(false, dragged, fraction, speed, velocityY,
                    minimumFlingVelocity);
        }

        @Override
        public boolean closeOnShortUpwardDrag(boolean startedClosed, float dy,
                int slop, int panelHeight) {
            return !startedClosed && -dy >= Math.max(slop, 0.05f * panelHeight);
        }

        @Override
        public boolean releaseScrollOnIntercept(float dy, int slop, boolean canScrollDown) {
            return dy < -slop && !canScrollDown;
        }

        @Override
        public boolean releaseScrollOnMove(float downY, int bottom,
                boolean stayedAtStart, boolean canScrollDown, float dy, int slop) {
            return dy < -slop && (!canScrollDown || downY > bottom * 0.82f);
        }
    }

    private static final class W5 extends PanelGesturePolicy {
        @Override
        public float minimumFlingVelocity(float density) {
            return 250f;
        }

        @Override
        public boolean interceptPanel(float dx, float dy, int slop, boolean animating) {
            return dy < -slop || (animating && Math.abs(dy) > slop
                    && Math.abs(dy) > Math.abs(dx));
        }

        @Override
        public boolean startPanel(float dx, float dy, int slop, boolean startedClosed) {
            return Math.abs(dy) > slop
                    && (startedClosed || dy < 0f || Math.abs(dy) > Math.abs(dx));
        }

        @Override
        public boolean releaseScrollOnIntercept(float dy, int slop, boolean canScrollDown) {
            // Short pages may never enter ScrollView.onTouchEvent on Android 11.
            return dy < -slop && !canScrollDown;
        }

        @Override
        public boolean releaseScrollOnMove(float downY, int bottom,
                boolean stayedAtStart, boolean canScrollDown, float dy, int slop) {
            // Scroll real content first, then close from any starting position.
            return dy < -slop && !canScrollDown;
        }
    }
}
