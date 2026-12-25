package cn.lanweb.mobile;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 自绘加载弹窗：玻璃卡片 + 自转弧线，替代系统 ProgressDialog */
public class AppLoading {
    private final Dialog dialog;
    private final Spinner spinner;
    private final TextView message;

    public AppLoading(Context c) {
        LinearLayout card = Ui.row(c);
        card.setBackground(Ui.round(c, Ui.CARD, 20));
        int p = Ui.dp(c, 20);
        card.setPadding(p, Ui.dp(c, 18), p, Ui.dp(c, 18));

        spinner = new Spinner(c);
        card.addView(spinner, Ui.lp(Ui.dp(c, 42), Ui.dp(c, 42)));

        LinearLayout col = Ui.column(c);
        col.addView(Ui.text(c, "请稍候", 11, Ui.DIM, false));
        message = Ui.text(c, "加载中…", 14, Ui.TEXT, false);
        message.setPadding(0, Ui.dp(c, 3), 0, 0);
        col.addView(message);
        LinearLayout.LayoutParams lp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = Ui.dp(c, 16);
        card.addView(col, lp);

        dialog = new Dialog(c);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        int width = Math.min(
                c.getResources().getDisplayMetrics().widthPixels - Ui.dp(c, 80),
                Ui.dp(c, 320));
        FrameLayout root = DialogBlur.wrap(c, card, Math.max(width, Ui.dp(c, 260)));
        dialog.setContentView(root);
        DialogBlur.applyWindow(dialog, c);
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
    }

    public void setMessage(String s) {
        message.setText(s == null ? "" : s);
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public void show() {
        if (!dialog.isShowing()) {
            dialog.show();
        }
    }

    public void dismiss() {
        spinner.stop();
        if (dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    /** 自绘旋转弧线：细轨道 + 两段带透明度的弧，像系统加载圈但跟着主题走 */
    private static class Spinner extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float stroke;
        private float angle;
        private long last;
        private boolean running;

        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!running) {
                    return;
                }
                long now = SystemClock.uptimeMillis();
                if (last == 0) {
                    last = now;
                }
                float dt = Math.min(64f, now - last);
                last = now;
                angle = (angle + dt * 0.32f) % 360f;
                invalidate();
                postOnAnimation(this);
            }
        };

        Spinner(Context c) {
            super(c);
            setWillNotDraw(false);
            stroke = Math.max(1f, Ui.dp(c, 3));
            track.setStyle(Paint.Style.STROKE);
            track.setStrokeWidth(stroke);
            track.setColor(Ui.LOADING_TRACK);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeWidth(stroke);
            arc.setStrokeCap(Paint.Cap.ROUND);
            arc.setColor(Ui.ACCENT);
        }

        void start() {
            if (running) {
                return;
            }
            running = true;
            last = 0;
            postOnAnimation(tick);
        }

        void stop() {
            running = false;
            removeCallbacks(tick);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            start();
        }

        @Override
        protected void onDetachedFromWindow() {
            stop();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int s = Ui.dp(getContext(), 42);
            setMeasuredDimension(resolveSize(s, widthSpec), resolveSize(s, heightSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float cx = w / 2f;
            float cy = h / 2f;
            float r = Math.min(w, h) / 2f - stroke;
            if (r <= 0) {
                return;
            }
            rect.set(cx - r, cy - r, cx + r, cy + r);
            canvas.drawCircle(cx, cy, r, track);

            arc.setAlpha(72);
            canvas.drawArc(rect, angle + 108f, 160f, false, arc);
            arc.setAlpha(255);
            canvas.drawArc(rect, angle, 92f, false, arc);
        }
    }
}
