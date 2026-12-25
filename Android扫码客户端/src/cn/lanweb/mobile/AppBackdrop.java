package cn.lanweb.mobile;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** 窗口底色：自定义图片（可叠加光晕/粒子）+ 深色压暗，保证字看得清 */
class AppBackdrop extends Drawable {
    private final Bitmap photo;
    private final AuraDrawable aura;
    private final Paint photoPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint scrim = new Paint();
    private final RectF dst = new RectF();
    private boolean active;
    private final Callback auraCallback = new Callback() {
        @Override
        public void invalidateDrawable(Drawable who) {
            invalidateSelf();
        }

        @Override
        public void scheduleDrawable(Drawable who, Runnable what, long when) {
            scheduleSelf(what, when);
        }

        @Override
        public void unscheduleDrawable(Drawable who, Runnable what) {
            unscheduleSelf(what);
        }
    };

    AppBackdrop(Context c) {
        photo = Background.load(c);
        boolean on = Settings.aura(c);
        boolean light = Settings.light(c);
        // 有自定义图时只叠一层透明光晕；没有图时沿用原来的渐变底
        aura = on ? new AuraDrawable(photo != null, light) : null;
        if (aura != null) {
            // 光晕是手动画进来的，不会自动拿到窗口回调，这里把它的重绘转给 AppBackdrop
            aura.setCallback(auraCallback);
        }
        scrim.setColor(light ? 0x66FFFFFF : 0x66000000);
    }

    @Override
    public void draw(Canvas canvas) {
        int w = getBounds().width();
        int h = getBounds().height();
        if (w <= 0 || h <= 0) {
            return;
        }
        // 先铺一层不透明底色，保证任何情况下都不会把上一帧留在窗口里
        canvas.drawColor(Ui.BG);
        if (photo != null) {
            float scale = Math.max(w / (float) photo.getWidth(), h / (float) photo.getHeight());
            float dw = photo.getWidth() * scale;
            float dh = photo.getHeight() * scale;
            float left = (w - dw) / 2f;
            float top = (h - dh) / 2f;
            dst.set(left, top, left + dw, top + dh);
            canvas.drawBitmap(photo, null, dst, photoPaint);
            canvas.drawRect(0, 0, w, h, scrim);
        }
        if (aura != null) {
            // 手动画进来的子 drawable 不会自动拿到窗口尺寸，必须显式铺满，
            // 否则 AuraDrawable.draw() 会因 bounds 为 0 直接返回，窗口背景变成空白，
            // 滚动时旧像素残留就会表现为鬼影/抽搐。
            aura.setBounds(0, 0, w, h);
            aura.draw(canvas);
            // 第一次真正画出来时再兜一次，避免窗口回调比 onResume 晚到导致不启动
            if (active) {
                aura.start();
            }
        }
    }

    void start() {
        active = true;
        if (aura != null) {
            aura.start();
        }
    }

    void stop() {
        active = false;
        if (aura != null) {
            aura.stop();
        }
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
