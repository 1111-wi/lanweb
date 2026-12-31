package cn.lanweb.mobile;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;

import java.util.Random;

/**
 * 沉浸光感背景：深色底 + 三团缓慢漂移的光晕 + 56 颗上浮的小光点。
 * 卡片的半透明玻璃层压在上面，光会从缝里透出来；关闭特效时整个类不会被用到。
 * 用 scheduleSelf 自己节流到约 25fps，避免为了一点缓慢移动把整屏按 60fps 重绘。
 */
public class AuraDrawable extends Drawable {
    private final Paint base = new Paint();
    private final Paint blob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint();
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();

    private static final int DOTS = 56;
    private float[] dotX, dotY, dotR, dotV, dotP;

    private LinearGradient bgGrad;
    private LinearGradient sheenGrad;
    private RadialGradient g1, g2, g3;
    private int w, h;
    private final long t0 = SystemClock.uptimeMillis();
    private boolean running;
    private boolean scheduled;
    private final boolean transparent;
    private final boolean light;

    public AuraDrawable() {
        this(false, false);
    }

    /** transparentBase=true 时不画自己的深色渐变，只把光晕和粒子叠在自定义背景上 */
    public AuraDrawable(boolean transparentBase) {
        this(transparentBase, false);
    }

    public AuraDrawable(boolean transparentBase, boolean light) {
        transparent = transparentBase;
        this.light = light;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            scheduled = false;
            invalidateSelf();
            if (running) {
                startTicker();
            }
        }
    };

    @Override
    public void draw(Canvas canvas) {
        int width = getBounds().width();
        int height = getBounds().height();
        if (width <= 0 || height <= 0) {
            return;
        }
        if (width != w || height != h) {
            build(width, height);
        }
        if (!transparent) {
            canvas.drawRect(0, 0, w, h, base);
        }

        float t = ((SystemClock.uptimeMillis() - t0) % 26000L) / 26000f * 6.2831855f;
        float r = Math.max(w, h) * 0.62f;
        drawBlob(canvas, g1, w * (0.20f + 0.10f * (float) Math.sin(t)), h * (0.14f + 0.07f * (float) Math.cos(t * 0.8f)));
        drawBlob(canvas, g2, w * (0.86f + 0.07f * (float) Math.cos(t * 0.6f)), h * (0.34f + 0.09f * (float) Math.sin(t * 0.9f)));
        drawBlob(canvas, g3, w * (0.44f + 0.14f * (float) Math.sin(t * 0.7f + 2f)), h * (0.94f + 0.04f * (float) Math.cos(t)));

        float sec = (SystemClock.uptimeMillis() - t0) / 1000f;
        drawParticles(canvas, sec);

        // 左上到右下的薄薄一层高光，玻璃的“反光”靠它
        canvas.drawRect(0, 0, w, h, sheen);
        if (r <= 0) {
            return;
        }
    }

    /** 缓慢上浮的小光点，玻璃后面有一点“空气感” */
    private void drawParticles(Canvas canvas, float sec) {
        if (dotX == null) {
            return;
        }
        float min = Math.min(w, h);
        for (int i = 0; i < dotX.length; i++) {
            float x = (dotX[i] + 0.018f * (float) Math.sin(sec * 0.18f + dotP[i])) * w;
            float y = dotY[i] - sec * dotV[i];
            y = y - (float) Math.floor(y);
            float radius = Math.max(1f, dotR[i] * min);
            int alpha = 0x20 + (int) (0x40 * (0.5f + 0.5f * (float) Math.sin(sec * 0.6f + dotP[i])));
            dotPaint.setColor((alpha << 24) | (light ? 0x002F5BD6 : 0x00D8E6FF));
            canvas.drawCircle(x, y * h, radius, dotPaint);
        }
    }

    private void drawBlob(Canvas canvas, RadialGradient g, float cx, float cy) {
        if (g == null) {
            return;
        }
        m.setTranslate(cx, cy);
        g.setLocalMatrix(m);
        blob.setShader(g);
        canvas.drawCircle(cx, cy, Math.max(w, h) * 0.62f, blob);
    }

    private void build(int width, int height) {
        w = width;
        h = height;
        if (light) {
            bgGrad = new LinearGradient(0, 0, w * 0.35f, h,
                    new int[]{0xFFF8FAFF, 0xFFF1F5FD, 0xFFE9F0FA},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        } else {
            bgGrad = new LinearGradient(0, 0, w * 0.35f, h,
                    new int[]{0xFF0C1220, 0xFF0B0F17, 0xFF090C12},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        }
        base.setShader(bgGrad);

        float r = Math.max(w, h) * 0.62f;
        if (light) {
            g1 = new RadialGradient(0, 0, r,
                    new int[]{0x33477FFF, 0x1A477FFF, 0x00F4F8FF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
            g2 = new RadialGradient(0, 0, r,
                    new int[]{0x2A5B3BFF, 0x125B3BFF, 0x00F4F8FF},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
            g3 = new RadialGradient(0, 0, r,
                    new int[]{0x2422C7FF, 0x0E22C7FF, 0x00F4F8FF},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        } else {
            g1 = new RadialGradient(0, 0, r,
                    new int[]{0x66477FFF, 0x26477FFF, 0x000B0F17},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
            g2 = new RadialGradient(0, 0, r,
                    new int[]{0x505B3BFF, 0x205B3BFF, 0x000B0F17},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
            g3 = new RadialGradient(0, 0, r,
                    new int[]{0x3C22C7FF, 0x1822C7FF, 0x000B0F17},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        }

        if (light) {
            sheenGrad = new LinearGradient(0, 0, w, h * 0.9f,
                    new int[]{0x0C000000, 0x00000000, 0x00000000},
                    new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP);
        } else {
            sheenGrad = new LinearGradient(0, 0, w, h * 0.9f,
                    new int[]{0x12FFFFFF, 0x00FFFFFF, 0x00000000},
                    new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP);
        }
        sheen.setShader(sheenGrad);

        Random rnd = new Random(20261203L);
        dotX = new float[DOTS];
        dotY = new float[DOTS];
        dotR = new float[DOTS];
        dotV = new float[DOTS];
        dotP = new float[DOTS];
        for (int i = 0; i < DOTS; i++) {
            dotX[i] = rnd.nextFloat();
            dotY[i] = rnd.nextFloat();
            dotR[i] = 0.0020f + 0.0045f * rnd.nextFloat();
            dotV[i] = 0.004f + 0.012f * rnd.nextFloat();
            dotP[i] = rnd.nextFloat() * 6.2831855f;
        }
    }

    @Override
    public void setAlpha(int alpha) {
        base.setAlpha(alpha);
        blob.setAlpha(alpha);
        sheen.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        base.setColorFilter(cf);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }

    public void start() {
        running = true;
        startTicker();
    }

    public void stop() {
        running = false;
        scheduled = false;
        unscheduleSelf(tick);
    }

    /** 背景在 onCreate 里设置时窗口还没挂上，等 onResume 再排第一帧 */
    private void startTicker() {
        if (!running || scheduled || getCallback() == null) {
            return;
        }
        scheduled = true;
        scheduleSelf(tick, SystemClock.uptimeMillis() + 40);
    }
}
