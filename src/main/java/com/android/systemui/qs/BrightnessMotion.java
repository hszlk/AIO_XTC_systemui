package com.android.systemui.qs;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.Display;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;

final class BrightnessMotion implements SensorEventListener, Choreographer.FrameCallback {
    private final View owner;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ArrayList<Rect> targets = new ArrayList<>();
    private final int[] origin = new int[2], pos = new int[2];
    private final Rect viewport = new Rect();
    private SensorManager sensors;
    private ViewGroup host;
    private View sprite;
    private boolean listening, inverted, played;
    private float lastUp = Float.NaN;
    private long since, frame;
    private int hits, lastHit;
    private float x, y, vx, vy, radius;

    BrightnessMotion(View owner) { this.owner = owner; }

    void listen(boolean enabled) {
        if (!enabled) {
            if (listening) sensors.unregisterListener(this);
            listening = inverted = false;
            played = false;
            since = 0;
            lastUp = Float.NaN;
            stop();
        } else if (!listening) {
            sensors = (SensorManager)owner.getContext().getSystemService(Context.SENSOR_SERVICE);
            if (sensors == null) return;
            int first = Build.VERSION.SDK_INT < 30 ? Sensor.TYPE_ACCELEROMETER : Sensor.TYPE_GRAVITY;
            Sensor s = sensors.getDefaultSensor(first);
            if (s == null) s = sensors.getDefaultSensor(first == Sensor.TYPE_GRAVITY
                    ? Sensor.TYPE_ACCELEROMETER : Sensor.TYPE_GRAVITY);
            listening = s != null && sensors.registerListener(this, s, 40_000, owner.getHandler());
        }
    }

    static float vertical(float x, float y, int rotation) {
        switch (rotation) {
            case Surface.ROTATION_90: return -x;
            case Surface.ROTATION_180: return -y;
            case Surface.ROTATION_270: return x;
            default: return y;
        }
    }

    @Override public void onSensorChanged(SensorEvent event) {
        Display d = owner.getDisplay();
        if (!listening) return;
        lastUp = vertical(event.values[0], event.values[1],
                d == null ? Surface.ROTATION_0 : d.getRotation());
        updateTilt(lastUp, event.timestamp);
    }

    void updateTilt(float up, long timestamp) {
        if (up < -6.5f) {
            if (since == 0) since = timestamp;
            if (timestamp - since >= 160_000_000L) inverted = true;
        } else if (up > -4.5f) {
            since = 0;
            inverted = false;
        } else if (!inverted) {
            since = 0;
        }
    }
    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    void raised(ViewGroup root, View foreground, int before, int level, int max) {
        if (before < 0 || before >= max || level != max || played || host != null) return;
        if (!inverted && since != 0 && SystemClock.elapsedRealtimeNanos()-since >= 160_000_000L)
            inverted = true;
        if (Log.isLoggable("BrightnessMotion", Log.DEBUG))
            Log.d("BrightnessMotion","maximum inverted="+inverted+" axis="+lastUp
                    +" listening="+listening+" shown="+(root!=null && root.isShown()));
        if (!inverted || root == null || !root.isShown() || !root.getLocalVisibleRect(viewport)) return;
        root.getLocationInWindow(origin);
        targets.clear();
        collect(foreground == null ? owner : foreground);
        if (targets.isEmpty()) return;
        host = root;
        played = true;
        int w = viewport.width(), h = viewport.height();
        radius = Math.max(3f, Math.min(w, h) * .044f);
        Rect best = null;
        // A clipped bottom row must not bounce the sprite back outside the window.
        for (int i=targets.size()-1; i>=0; i--) {
            Rect r=targets.get(i);
            if (r.bottom > h*.78f || r.width() < radius*2) targets.remove(i);
        }
        for (Rect r : targets) {
            if (best == null || r.bottom > best.bottom || (r.bottom == best.bottom
                    && Math.abs(r.centerX()-w*.56f)<Math.abs(best.centerX()-w*.56f))) best=r;
        }
        x = best == null ? w*.55f : best.centerX();
        y = h + radius * 1.5f;
        vx = 0; vy = -h*.42f; hits = 0; lastHit = -1; frame = 0;
        int side = 2 * (int)Math.ceil(radius*1.5f);
        sprite = new View(root.getContext()) {
            @Override protected void onDraw(Canvas c) { drawMark(c, getWidth()*.5f); }
        };
        sprite.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(sprite, new ViewGroup.LayoutParams(side, side));
        positionSprite(side*.5f);
        if (Log.isLoggable("BrightnessMotion", Log.DEBUG))
            Log.d("BrightnessMotion","start bounds="+viewport+" targets="+targets.size());
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void positionSprite(float half) {
        sprite.setTranslationX(viewport.left+x-half-sprite.getLeft());
        sprite.setTranslationY(viewport.top+y-half-sprite.getTop());
        sprite.setRotation((x+y)*.22f);
    }

    private void collect(View v) {
        if (!v.isShown()) return;
        if (v instanceof LiquidGlass.Host || v instanceof BoostBallView) {
            Rect r = new Rect();
            if (v instanceof LiquidGlass.Host ? ((LiquidGlass.Host)v).getGlassSurface().visibleBounds(r)
                    : v.getLocalVisibleRect(r)) {
                v.getLocationInWindow(pos);
                r.offset(pos[0]-origin[0],pos[1]-origin[1]);
                if (r.intersect(viewport)) {
                    r.offset(-viewport.left,-viewport.top);
                    targets.add(r);
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)v;
            for (int i=0;i<group.getChildCount();i++) collect(group.getChildAt(i));
        }
    }

    @Override public void doFrame(long now) {
        if (host == null) return;
        float dt = frame == 0 ? 0f : Math.min(.05f, (now-frame)*1e-9f);
        frame = now;
        int h=viewport.height(), w=viewport.width();
        float oldY = y;
        vy -= h*1.65f*dt; y += vy*dt; x += vx*dt;
        if (vy < 0 && hits < 2) {
            int hit=-1;
            for (int i=0;i<targets.size();i++) {
                Rect r=targets.get(i);
                if (i!=lastHit && x >= r.left+radius && x <= r.right-radius
                        && oldY-radius >= r.bottom && y-radius <= r.bottom
                        && (hit<0 || r.bottom>targets.get(hit).bottom)) hit=i;
            }
            if (hit>=0) {
                y=targets.get(hit).bottom+radius;
                vy=Math.min(-vy*.48f,h*.46f);
                vx=(x>w*.5f ? -1f : 1f)*w*.46f;
                lastHit=hit; hits++;
            }
        }
        if (y < -radius*2 || x < -radius*2 || x > w+radius*2 || !host.isShown()) {
            stop();
            return;
        }
        positionSprite((float)Math.ceil(radius*1.5f));
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void stop() {
        if (host == null) return;
        Choreographer.getInstance().removeFrameCallback(this);
        host.removeView(sprite);
        sprite=null;
        host=null;
        targets.clear();
    }

    private void drawMark(Canvas c, float half) {
        paint.setColor(0xffffc33b);
        paint.setStrokeWidth(radius*.21f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        c.save(); c.translate(half,half);
        for (int i=0;i<8;i++) {
            c.drawLine(0,radius*.95f,0,radius*1.26f,paint);
            c.rotate(45f);
        }
        c.drawCircle(0,0,radius*.7f,paint);
        c.restore();
    }
}
