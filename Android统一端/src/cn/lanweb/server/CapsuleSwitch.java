package cn.lanweb.server;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** 胶囊开关：轨道颜色渐变 + 白色圆点滑动，点击交给外层卡片处理 */
public class CapsuleSwitch extends View {
    public interface OnChange {
        void onChanged(boolean on);
    }

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private boolean on;
    private float pos;
    private ValueAnimator anim;
    private OnChange listener;

    public CapsuleSwitch(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        thumb.setColor(0xFFFFFFFF);
        setClickable(false);
        setFocusable(false);
    }

    public void setOnChangeListener(OnChange l) {
        listener = l;
    }

    public boolean isOn() {
        return on;
    }

    public void setOn(boolean v, boolean animate) {
        float target = v ? 1f : 0f;
        if (on == v && Math.abs(pos - target) < 0.001f) {
            return;
        }
        on = v;
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        if (!animate) {
            pos = target;
            invalidate();
            return;
        }
        anim = ValueAnimator.ofFloat(pos, target);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator(1.7f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                pos = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        anim.start();
    }

    public void toggle() {
        setOn(!on, true);
        if (listener != null) {
            listener.onChanged(on);
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = Math.round(46 * density);
        int h = Math.round(26 * density);
        setMeasuredDimension(resolveSize(w, widthSpec), resolveSize(h, heightSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float r = h / 2f;
        track.setColor(blend(Ui.SWITCH_OFF, Ui.ACCENT, pos));
        canvas.drawRoundRect(0, 0, w, h, r, r, track);

        float pad = h * 0.16f;
        float tr = h / 2f - pad;
        float cx = pad + tr + pos * (w - pad * 2 - tr * 2);
        canvas.drawCircle(cx, h / 2f, tr, thumb);
    }

    private static int blend(int a, int b, float t) {
        float k = Math.max(0f, Math.min(1f, t));
        int aa = (a >>> 24) & 0xFF, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int ca = (int) (aa + (ba - aa) * k);
        int cr = (int) (ar + (br - ar) * k);
        int cg = (int) (ag + (bg - ag) * k);
        int cb = (int) (ab + (bb - ab) * k);
        return (ca << 24) | (cr << 16) | (cg << 8) | cb;
    }
}
