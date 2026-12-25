package cn.lanweb.server;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 自绘弹窗：圆角卡片，跟随 Ui 深浅色调色板，替代系统 AlertDialog */
public class AppDialog {
    public interface Pick {
        void onPick(int index);
    }

    public interface Ok {
        void onOk();
    }

    public interface IntPick {
        void onPick(int value);
    }

    /** 返回 true 表示关闭弹窗，false 表示留在弹窗里继续修改 */
    public interface TextPick {
        boolean onText(String value);
    }

    /** 单选列表 */
    public static Dialog choice(Context c, String title, String[] items, int checked, Pick pick) {
        LinearLayout card = card(c);
        card.addView(title(c, title));

        LinearLayout box = Ui.column(c);
        ScrollView sv = new ScrollView(c);
        sv.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, itemHeight(c, items.length, 58)));

        Dialog d = shell(c, card);
        for (int i = 0; i < items.length; i++) {
            if (i > 0) {
                box.addView(divider(c));
            }
            final int idx = i;
            LinearLayout row = Ui.row(c);
            row.setBackground(Ui.rippleOnly());
            row.setPadding(Ui.dp(c, 6), Ui.dp(c, 14), Ui.dp(c, 6), Ui.dp(c, 14));
            TextView t = Ui.text(c, items[i], 14.5f,
                    i == checked ? Ui.ACCENT : Ui.TEXT, i == checked);
            row.addView(t, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (i == checked) {
                row.addView(Ui.text(c, "✓", 15, Ui.ACCENT, true));
            }
            row.setOnClickListener(v -> {
                d.dismiss();
                pick.onPick(idx);
            });
            box.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        card.addView(cancel(c, d), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return d;
    }

    /** 带副标题的列表，用于扫描结果 */
    public static Dialog list(Context c, String title, String[] items, String[] subs, Pick pick) {
        LinearLayout card = card(c);
        card.addView(title(c, title));

        LinearLayout box = Ui.column(c);
        ScrollView sv = new ScrollView(c);
        sv.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, itemHeight(c, items.length, 68)));

        Dialog d = shell(c, card);
        for (int i = 0; i < items.length; i++) {
            if (i > 0) {
                box.addView(divider(c));
            }
            final int idx = i;
            LinearLayout row = Ui.row(c);
            row.setBackground(Ui.rippleOnly());
            row.setPadding(Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 12));

            LinearLayout col = Ui.column(c);
            col.addView(Ui.text(c, items[i], 14.5f, Ui.TEXT, true));
            if (subs != null && i < subs.length && subs[i] != null && !subs[i].isEmpty()) {
                TextView s = Ui.text(c, subs[i], 11, Ui.DIM, false);
                s.setPadding(0, Ui.dp(c, 3), 0, 0);
                col.addView(s);
            }
            row.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(Ui.text(c, "›", 20, Ui.DIM, false));

            row.setOnClickListener(v -> {
                d.dismiss();
                pick.onPick(idx);
            });
            box.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        card.addView(cancel(c, d), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return d;
    }

    /** 图片预览确认框：用于换背景前先看效果 */
    public static Dialog imagePreview(Context c, String title, String message, Bitmap bitmap,
                                      String cancelText, String okText, Ok ok) {
        LinearLayout card = card(c);
        card.addView(title(c, title));

        if (message != null && !message.isEmpty()) {
            TextView msg = Ui.text(c, message, 12.5f, Ui.SUB, false);
            msg.setLineSpacing(Ui.dp(c, 2), 1f);
            msg.setPadding(0, 0, 0, Ui.dp(c, 12));
            card.addView(msg);
        }

        ImageView image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(Ui.round(c, Ui.CARD2, 14));
        image.setClipToOutline(true);
        image.setImageBitmap(bitmap);
        int imageHeight = Math.min(Ui.dp(c, 250),
                (int) (c.getResources().getDisplayMetrics().heightPixels * 0.42f));
        imageHeight = Math.max(imageHeight, Ui.dp(c, 140));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, imageHeight);
        ip.bottomMargin = Ui.dp(c, 2);
        card.addView(image, ip);
        card.addView(divider(c));

        Dialog d = shell(c, card);
        LinearLayout buttons = Ui.row(c);
        TextView no = Ui.text(c, cancelText, 14, Ui.SUB, false);
        no.setGravity(Gravity.CENTER);
        no.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        no.setBackground(Ui.rippleOnly());
        no.setOnClickListener(v -> d.dismiss());
        buttons.addView(no, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView yes = Ui.text(c, okText, 14, Ui.ACCENT, true);
        yes.setGravity(Gravity.CENTER);
        yes.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        yes.setBackground(Ui.rippleOnly());
        yes.setOnClickListener(v -> {
            d.dismiss();
            ok.onOk();
        });
        buttons.addView(yes, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        d.setOnDismissListener(dialog -> {
            image.setImageBitmap(null);
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        });
        return d;
    }

    /** 确认框 */
    public static Dialog confirm(Context c, String title, String message, String okText, Ok ok) {
        return confirm(c, title, message, "取消", okText, ok);
    }

    /** 确认框，可自定义取消按钮文案 */
    public static Dialog confirm(Context c, String title, String message,
                                 String cancelText, String okText, Ok ok) {
        LinearLayout card = card(c);
        card.addView(title(c, title));

        TextView msg = Ui.text(c, message, 13, Ui.SUB, false);
        msg.setLineSpacing(Ui.dp(c, 3), 1f);
        msg.setPadding(0, 0, 0, Ui.dp(c, 16));
        card.addView(msg);
        card.addView(divider(c));

        Dialog d = shell(c, card);
        LinearLayout buttons = Ui.row(c);
        TextView no = Ui.text(c, cancelText, 14, Ui.SUB, false);
        no.setGravity(Gravity.CENTER);
        no.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        no.setBackground(Ui.rippleOnly());
        no.setOnClickListener(v -> d.dismiss());
        buttons.addView(no, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView yes = Ui.text(c, okText, 14, Ui.ACCENT, true);
        yes.setGravity(Gravity.CENTER);
        yes.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        yes.setBackground(Ui.rippleOnly());
        yes.setOnClickListener(v -> {
            d.dismiss();
            ok.onOk();
        });
        buttons.addView(yes, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return d;
    }

    /** 单行输入框：密码/口令、名称等；回调返回 false 时弹窗保持打开 */
    public static Dialog input(Context c, String title, String message, String hint,
                               int inputType, String okText, TextPick pick) {
        LinearLayout card = card(c);
        card.addView(title(c, title));

        if (message != null && !message.isEmpty()) {
            TextView msg = Ui.text(c, message, 13, Ui.SUB, false);
            msg.setLineSpacing(Ui.dp(c, 3), 1f);
            msg.setPadding(0, 0, 0, Ui.dp(c, 10));
            card.addView(msg);
        }

        EditText input = new EditText(c);
        input.setHint(hint == null ? "" : hint);
        input.setSingleLine(true);
        input.setInputType(inputType);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.DIM);
        input.setTextSize(16);
        input.setSelectAllOnFocus(true);
        input.setBackground(Ui.roundStroke(c, Ui.CARD2, 12, Ui.LINE, 1));
        input.setPadding(Ui.dp(c, 14), Ui.dp(c, 11), Ui.dp(c, 14), Ui.dp(c, 11));
        card.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(divider(c));

        Dialog d = shell(c, card);
        LinearLayout buttons = Ui.row(c);
        TextView no = Ui.text(c, "取消", 14, Ui.SUB, false);
        no.setGravity(Gravity.CENTER);
        no.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        no.setBackground(Ui.rippleOnly());
        no.setOnClickListener(v -> d.dismiss());
        buttons.addView(no, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView yes = Ui.text(c, okText, 14, Ui.ACCENT, true);
        yes.setGravity(Gravity.CENTER);
        yes.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        yes.setBackground(Ui.rippleOnly());
        yes.setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (pick == null || pick.onText(value)) {
                d.dismiss();
            }
        });
        buttons.addView(yes, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (d.getWindow() != null) {
            d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        d.setOnShowListener(v -> input.requestFocus());
        input.requestFocus();
        return d;
    }

    /** 自定义滑杆：用于玻璃透明度、背景模糊等连续值 */
    public static Dialog slider(Context c, String title, int min, int max, int step,
                                int value, String suffix, IntPick pick) {
        LinearLayout card = card(c);
        LinearLayout head = Ui.row(c);
        TextView t = Ui.text(c, title, 16, Ui.TEXT, true);
        head.addView(t, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView val = Ui.text(c, value + suffix, 14, Ui.ACCENT, true);
        head.addView(val);
        head.setPadding(0, 0, 0, Ui.dp(c, 8));
        card.addView(head);

        Slider slider = new Slider(c, min, max, step, value);
        slider.setOnChange(v -> val.setText(v + suffix));
        card.addView(slider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 46)));

        LinearLayout marks = Ui.row(c);
        TextView lo = Ui.text(c, min + suffix, 10, Ui.DIM, false);
        TextView hi = Ui.text(c, max + suffix, 10, Ui.DIM, false);
        hi.setGravity(Gravity.END);
        marks.addView(lo, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        marks.addView(hi, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        marks.setPadding(0, 0, 0, Ui.dp(c, 8));
        card.addView(marks);
        card.addView(divider(c));

        Dialog d = shell(c, card);
        LinearLayout buttons = Ui.row(c);
        TextView no = Ui.text(c, "取消", 14, Ui.SUB, false);
        no.setGravity(Gravity.CENTER);
        no.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        no.setBackground(Ui.rippleOnly());
        no.setOnClickListener(v -> d.dismiss());
        buttons.addView(no, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView yes = Ui.text(c, "确定", 14, Ui.ACCENT, true);
        yes.setGravity(Gravity.CENTER);
        yes.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 12));
        yes.setBackground(Ui.rippleOnly());
        yes.setOnClickListener(v -> {
            int result = slider.getValue();
            d.dismiss();
            if (pick != null) {
                pick.onPick(result);
            }
        });
        buttons.addView(yes, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return d;
    }

    // ===================== 内部 =====================

    private static LinearLayout card(Context c) {
        LinearLayout card = Ui.column(c);
        card.setBackground(Ui.round(c, Ui.CARD, 20));
        int p = Ui.dp(c, 20);
        card.setPadding(p, Ui.dp(c, 18), p, Ui.dp(c, 8));
        return card;
    }

    private static TextView title(Context c, String s) {
        TextView t = Ui.text(c, s, 16, Ui.TEXT, true);
        t.setPadding(0, 0, 0, Ui.dp(c, 12));
        return t;
    }

    private static TextView cancel(Context c, Dialog d) {
        TextView t = Ui.text(c, "取消", 14, Ui.SUB, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 10));
        t.setBackground(Ui.rippleOnly());
        t.setOnClickListener(v -> d.dismiss());
        return t;
    }

    private static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 0.7f)));
        lp.leftMargin = Ui.dp(c, 4);
        lp.rightMargin = Ui.dp(c, 4);
        v.setLayoutParams(lp);
        return v;
    }

    private static int itemHeight(Context c, int n, int rowDp) {
        if (n <= 0) {
            return ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        return Math.min(n * Ui.dp(c, rowDp), Ui.dp(c, 360));
    }

    private static Dialog shell(Context c, LinearLayout card) {
        Dialog d = new Dialog(c);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        int width = Math.min(
                c.getResources().getDisplayMetrics().widthPixels - Ui.dp(c, 48),
                Ui.dp(c, 420));
        FrameLayout root = DialogBlur.wrap(c, card, Math.max(width, Ui.dp(c, 260)));
        d.setContentView(root);
        DialogBlur.applyWindow(d, c);

        // 弹窗窗口现在是全屏的，点卡片外的模糊区域由根容器负责收起
        root.setOnClickListener(v -> d.dismiss());
        d.setCanceledOnTouchOutside(true);
        return d;
    }

    /** 简单自绘滑杆：圆角轨道 + 主题色已选段 + 白色圆点 */
    private static class Slider extends View {
        interface OnChange {
            void onChanged(int value);
        }

        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int min;
        private final int max;
        private final int step;
        private final float trackH;
        private final float thumbR;
        private final float side;
        private int value;
        private OnChange listener;

        Slider(Context c, int min, int max, int step, int value) {
            super(c);
            this.min = min;
            this.max = Math.max(min + 1, max);
            this.step = Math.max(1, step);
            this.value = clamp(value);
            trackH = Ui.dp(c, 4);
            thumbR = Ui.dp(c, 9);
            side = thumbR + Ui.dp(c, 5);
            track.setColor(Ui.SLIDER_TRACK);
            fill.setColor(Ui.ACCENT);
            thumb.setColor(0xFFFFFFFF);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Ui.dp(c, 2));
            ring.setColor(Ui.ACCENT);
            setFocusable(true);
        }

        void setOnChange(OnChange l) {
            listener = l;
        }

        int getValue() {
            return value;
        }

        private int clamp(int v) {
            v = Math.max(min, Math.min(max, v));
            int steps = Math.round((v - min) / (float) step);
            return Math.max(min, Math.min(max, min + steps * step));
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int h = Ui.dp(getContext(), 46);
            setMeasuredDimension(resolveSize(Ui.dp(getContext(), 220), widthSpec),
                    resolveSize(h, heightSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= side * 2) {
                return;
            }
            float y = h / 2f;
            float left = side;
            float right = w - side;
            float t = (value - min) / (float) (max - min);
            float x = left + (right - left) * t;

            rect.set(left, y - trackH / 2f, right, y + trackH / 2f);
            canvas.drawRoundRect(rect, trackH / 2f, trackH / 2f, track);
            rect.right = x;
            canvas.drawRoundRect(rect, trackH / 2f, trackH / 2f, fill);

            thumb.setColor(0x33FFFFFF);
            canvas.drawCircle(x, y, thumbR + Ui.dp(getContext(), 4), thumb);
            thumb.setColor(0xFFFFFFFF);
            canvas.drawCircle(x, y, thumbR - Ui.dp(getContext(), 1), thumb);
            canvas.drawCircle(x, y, thumbR - Ui.dp(getContext(), 1), ring);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    setPressed(true);
                    update(e.getX());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    update(e.getX());
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setPressed(false);
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        performClick();
                    }
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        private void update(float x) {
            float w = getWidth();
            float left = side;
            float right = w - side;
            if (right <= left) {
                return;
            }
            float t = Math.max(0f, Math.min(1f, (x - left) / (right - left)));
            int next = clamp(min + Math.round(t * (max - min)));
            if (next != value) {
                value = next;
                invalidate();
                if (listener != null) {
                    listener.onChanged(value);
                }
            }
        }
    }
}
