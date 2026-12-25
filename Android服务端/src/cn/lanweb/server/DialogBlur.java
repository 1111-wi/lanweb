package cn.lanweb.server;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 弹窗背景模糊：抓一张当前页面的缩略图，做盒式模糊后铺在弹窗后面。
 * 强度来自设置里的「弹窗模糊」，0 表示关闭，只保留原来的压暗遮罩。
 */
final class DialogBlur {
    static final int SCRIM = 0x5E000000;
    private static final float CAPTURE_SCALE = 0.25f;

    private DialogBlur() {
    }

    /** 把弹窗卡片包进全屏容器：模糊图 + 压暗层 + 居中的卡片 */
    static FrameLayout wrap(Context c, View card, int widthPx) {
        FrameLayout root = new FrameLayout(c);
        root.setClipChildren(false);

        final Bitmap photo = backdrop(c);
        if (photo != null) {
            final ImageView bg = new ImageView(c);
            bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            bg.setImageBitmap(photo);
            root.addView(bg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            View scrim = new View(c);
            scrim.setBackgroundColor(SCRIM);
            root.addView(scrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    bg.setImageBitmap(null);
                    if (!photo.isRecycled()) {
                        photo.recycle();
                    }
                }
            });
        } else {
            View scrim = new View(c);
            scrim.setBackgroundColor(SCRIM);
            root.addView(scrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(widthPx,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(card, lp);
        card.setElevation(Ui.dp(c, 16));
        // 吃掉卡片上的空白点击，避免穿透到外面的遮罩
        card.setClickable(true);
        card.setOnClickListener(v -> {
        });

        root.setClickable(true);
        return root;
    }

    /** 弹窗改成全屏窗口，模糊图才能铺满整个页面 */
    static void applyWindow(Dialog d, Context c) {
        Window w = d.getWindow();
        if (w == null) {
            return;
        }
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setDimAmount(0.22f);
        w.setGravity(Gravity.CENTER);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** 只生成模糊背景，不修改设置；没有 Activity、强度为 0 或页面还没布局时返回 null */
    static Bitmap backdrop(Context c) {
        Activity a = Ui.activity(c);
        if (a == null) {
            return null;
        }
        int strength = Settings.dialogBlur(c);
        if (strength <= 0) {
            return null;
        }
        View decor = a.getWindow() == null ? null : a.getWindow().getDecorView();
        if (decor == null) {
            return null;
        }
        int w = decor.getWidth();
        int h = decor.getHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }

        int sw = Math.max(1, Math.round(w * CAPTURE_SCALE));
        int sh = Math.max(1, Math.round(h * CAPTURE_SCALE));
        Bitmap small = null;
        try {
            small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(small);
            canvas.scale(sw / (float) w, sh / (float) h);
            // 页面背景本身可能是透明的，先铺主题底色，避免截出黑/透明图
            small.eraseColor(Ui.BG);
            decor.draw(canvas);
        } catch (Throwable t) {
            if (small != null) {
                small.recycle();
            }
            return null;
        }

        // 0–24 档映射到缩略图上的 0–12px；在 1/4 缩放下约等于全屏 0–48px
        int radius = Math.max(1, Math.round(strength * 0.5f));
        return blur(small, radius);
    }

    private static Bitmap blur(Bitmap src, int radius) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w < 2 || h < 2 || radius <= 0) {
            return src;
        }
        try {
            int[] px = new int[w * h];
            int[] tmp = new int[w * h];
            src.getPixels(px, 0, w, 0, 0, w, h);
            // 两遍盒式模糊，边缘更柔和，也不会像单遍那样有明显的方块感
            blurH(px, tmp, w, h, radius);
            blurV(tmp, px, w, h, radius);
            blurH(px, tmp, w, h, radius);
            blurV(tmp, px, w, h, radius);

            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            src.recycle();
            return out;
        } catch (Throwable t) {
            // 内存不够时直接退回未模糊的缩略图，至少不闪退
            return src;
        }
    }

    private static void blurH(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[row + clamp(i, 0, w - 1)];
                a += (p >>> 24) & 0xFF;
                rr += (p >> 16) & 0xFF;
                gg += (p >> 8) & 0xFF;
                bb += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                out[row + x] = ((a / div) << 24) | ((rr / div) << 16)
                        | ((gg / div) << 8) | (bb / div);
                int add = in[row + clamp(x + r + 1, 0, w - 1)];
                int sub = in[row + clamp(x - r, 0, w - 1)];
                a += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                rr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static void blurV(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[clamp(i, 0, h - 1) * w + x];
                a += (p >>> 24) & 0xFF;
                rr += (p >> 16) & 0xFF;
                gg += (p >> 8) & 0xFF;
                bb += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = ((a / div) << 24) | ((rr / div) << 16)
                        | ((gg / div) << 8) | (bb / div);
                int add = in[clamp(y + r + 1, 0, h - 1) * w + x];
                int sub = in[clamp(y - r, 0, h - 1) * w + x];
                a += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                rr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }
}
