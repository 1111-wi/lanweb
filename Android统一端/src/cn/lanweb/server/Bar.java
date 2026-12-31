package cn.lanweb.server;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** 圆角进度条：一条圆角轨道 + 一段圆角填充，可显示未知总量的来回滑动 */
public class Bar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private float progress = 0f;
    private int trackColor = Ui.BAR_TRACK;
    private int fillColor = Ui.ACCENT;
    private float radiusDp = 99f;
    private boolean sliding = false;
    private long slideStart = 0;

    public Bar(Context c) {
        super(c);
    }

    public Bar setColors(int track, int fill) {
        this.trackColor = track;
        this.fillColor = fill;
        invalidate();
        return this;
    }

    public Bar setProgress(float p) {
        this.progress = Math.max(0f, Math.min(1f, p));
        invalidate();
        return this;
    }

    public Bar setSliding(boolean on) {
        if (sliding == on) {
            return this;
        }
        sliding = on;
        slideStart = System.currentTimeMillis();
        invalidate();
        return this;
    }

    public Bar setRadiusDp(float dp) {
        this.radiusDp = dp;
        return this;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float r = Math.min(h / 2f, Ui.dp(getContext(), radiusDp));
        box.set(0, 0, w, h);

        paint.setColor(trackColor);
        canvas.drawRoundRect(box, r, r, paint);

        if (sliding) {
            float phase = (System.currentTimeMillis() - slideStart) % 1400L / 1400f;
            float seg = w * 0.32f;
            float x = -seg + phase * (w + seg);
            float left = Math.max(0, x);
            float right = Math.min(w, x + seg);
            if (right > left) {
                box.set(left, 0, right, h);
                paint.setColor(fillColor);
                canvas.drawRoundRect(box, r, r, paint);
            }
            postInvalidateOnAnimation();
            return;
        }

        if (progress > 0f) {
            box.set(0, 0, Math.max(r * 2, w * progress), h);
            paint.setColor(fillColor);
            canvas.drawRoundRect(box, r, r, paint);
        }
    }
}
