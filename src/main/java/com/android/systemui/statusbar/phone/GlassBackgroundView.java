package com.android.systemui.statusbar.phone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import com.android.systemui.qs.PanelAppearance;

/**
 * Full-bleed panel backdrop. A transparent live background needs no drawn bitmap.
 */
public class GlassBackgroundView extends View {

    private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix mMatrix = new Matrix();
    private Bitmap mFrame;
    private final Paint mFallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RadialGradient mFallbackGradient;

    public GlassBackgroundView(Context context) {
        this(context, null);
    }

    public GlassBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setFrame(Bitmap bitmap) {
        // The lens worker may still be reading this same frame.
        mFrame = bitmap;
        updateMatrix();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateMatrix();
        if (w > 0 && h > 0) {
            float radius = (float) Math.sqrt((double) (w * w + h * h)) * 0.5f;
            mFallbackGradient = new RadialGradient(w * 0.5f, h * 0.5f, radius,
                    new int[]{0xE6262B31, 0xE61A1E22, 0xEE0B0D0F},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            mFallbackPaint.setShader(mFallbackGradient);
        }
    }

    private void updateMatrix() {
        mMatrix.reset();
        if (mFrame == null || getWidth() == 0 || getHeight() == 0) {
            return;
        }
        float bw = mFrame.getWidth();
        float bh = mFrame.getHeight();
        float scale = Math.max(getWidth() / bw, getHeight() / bh);
        float dx = (getWidth() - bw * scale) * 0.5f;
        float dy = (getHeight() - bh * scale) * 0.5f;
        mMatrix.setScale(scale, scale);
        mMatrix.postTranslate(dx, dy);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        PanelAppearance appearance = PanelAppearance.get(getContext());
        if (mFrame != null) {
            canvas.drawBitmap(mFrame, mMatrix, mPaint);
        } else if (appearance.backgroundBlurred()) {
            if (mFallbackPaint.getShader() != null) {
                canvas.drawRect(0f, 0f, getWidth(), getHeight(), mFallbackPaint);
            }
        }
        canvas.drawColor(appearance.backgroundTint());
    }
}
