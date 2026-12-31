package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 上传方式选择层：从右下角上传按钮处圆形展开，中央提供「上传文件 / 上传图片」两个圆形入口。
 * 不依赖 Dialog，直接盖在浏览页内容上，返回键和点空白处都可以收起。
 */
public class UploadChoice {
    private static final class State {
        float cx;
        float cy;
        boolean closing;
    }

    public static FrameLayout show(final Activity a, final View anchor, final ViewGroup host,
                                   final Runnable onFile, final Runnable onImage) {
        final FrameLayout overlay = new FrameLayout(a);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.setContentDescription("选择上传方式");

        // 先把页面缩略图抓下来，再盖遮罩，否则会把遮罩自己也抓进去
        final Bitmap blur = DialogBlur.backdrop(a);
        if (blur != null) {
            overlay.setBackgroundColor(Color.TRANSPARENT);
            final ImageView bg = new ImageView(a);
            bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            bg.setImageBitmap(blur);
            overlay.addView(bg, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View scrim = new View(a);
            scrim.setBackgroundColor(DialogBlur.SCRIM);
            overlay.addView(scrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    bg.setImageBitmap(null);
                    if (!blur.isRecycled()) {
                        blur.recycle();
                    }
                }
            });
        } else {
            overlay.setBackgroundColor(Ui.withAlpha(0xFF000000, 0.58f));
        }

        final State state = new State();
        overlay.setTag(state);

        host.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final LinearLayout card = Ui.column(a);
        card.setBackground(Ui.roundStroke(a, Ui.CARD, 24, Ui.LINE, 1));
        card.setElevation(Ui.dp(a, 16));
        card.setPadding(Ui.dp(a, 20), Ui.dp(a, 18), Ui.dp(a, 20), Ui.dp(a, 20));
        card.setClickable(true);

        TextView title = Ui.text(a, "上传到服务端", 18, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        card.addView(title, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView subtitle = Ui.text(a, "选择一种方式", 11.5f, Ui.DIM, false);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, Ui.dp(a, 4), 0, 0);
        card.addView(subtitle, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = Ui.row(a);
        actions.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = Ui.dp(a, 18);
        card.addView(actions, alp);

        LinearLayout file = action(a, R.drawable.ic_upload, "上传文件", "文件 / 文件夹",
                0xFF5B8CFF, 0xFF3C6BF0, overlay, onFile);
        actions.addView(file, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout image = action(a, R.drawable.ic_image, "上传图片", "照片 / 视频",
                0xFF2FB7A3, 0xFF168F82, overlay, onImage);
        actions.addView(image, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        int width = Math.min(Ui.dp(a, 300),
                a.getResources().getDisplayMetrics().widthPixels - Ui.dp(a, 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        lp.rightMargin = Ui.dp(a, 18);
        lp.bottomMargin = Ui.dp(a, 92);
        overlay.addView(card, lp);

        overlay.setOnClickListener(v -> dismiss(overlay));
        card.setOnClickListener(v -> {
            // 吃掉卡片空白处点击，避免穿透到遮罩
        });

        overlay.post(() -> {
            int[] ap = new int[2];
            int[] op = new int[2];
            anchor.getLocationOnScreen(ap);
            overlay.getLocationOnScreen(op);
            state.cx = ap[0] - op[0] + anchor.getWidth() / 2f;
            state.cy = ap[1] - op[1] + anchor.getHeight() / 2f;

            if (Build.VERSION.SDK_INT >= 21) {
                float radius = (float) Math.hypot(overlay.getWidth(), overlay.getHeight());
                android.animation.Animator reveal = android.view.ViewAnimationUtils
                        .createCircularReveal(overlay, (int) state.cx, (int) state.cy, 0f, radius);
                reveal.setDuration(240);
                reveal.setInterpolator(new DecelerateInterpolator());
                reveal.start();
            }

            card.setPivotX(card.getWidth());
            card.setPivotY(card.getHeight());
            card.setScaleX(0.32f);
            card.setScaleY(0.32f);
            card.setAlpha(0f);
            card.setTranslationX(state.cx - (card.getLeft() + card.getWidth()));
            card.setTranslationY(state.cy - (card.getTop() + card.getHeight()));
            card.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationX(0f)
                    .translationY(0f)
                    .setDuration(230)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        });

        return overlay;
    }

    public static void dismiss(FrameLayout overlay) {
        if (overlay == null || overlay.getParent() == null) {
            return;
        }
        Object tag = overlay.getTag();
        final State state = tag instanceof State ? (State) tag : new State();
        if (state.closing) {
            return;
        }
        state.closing = true;
        overlay.setClickable(false);
        overlay.setEnabled(false);

        final View card = overlay.getChildCount() > 0
                ? overlay.getChildAt(overlay.getChildCount() - 1) : null;
        if (card != null) {
            card.animate()
                    .alpha(0f)
                    .scaleX(0.3f)
                    .scaleY(0.3f)
                    .setDuration(170)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }

        if (Build.VERSION.SDK_INT >= 21 && state.cx > 0 && state.cy > 0) {
            float radius = (float) Math.hypot(overlay.getWidth(), overlay.getHeight());
            android.animation.Animator reveal = android.view.ViewAnimationUtils
                    .createCircularReveal(overlay, (int) state.cx, (int) state.cy, radius, 0f);
            reveal.setDuration(210);
            reveal.setInterpolator(new DecelerateInterpolator());
            reveal.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    remove(overlay);
                }
            });
            reveal.start();
        } else {
            overlay.postDelayed(() -> remove(overlay), 180);
        }
    }

    private static void remove(FrameLayout overlay) {
        if (overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
    }

    private static LinearLayout action(final Activity a, int iconRes, String label, String sub,
                                       int from, int to, final FrameLayout overlay,
                                       final Runnable action) {
        LinearLayout col = Ui.column(a);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setBackground(Ui.rippleOnly());
        col.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4));

        FrameLayout circle = new FrameLayout(a);
        circle.setBackground(Ui.ripple(a, Ui.gradient(a, from, to, 36)));
        circle.setElevation(Ui.dp(a, 5));
        circle.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        circle.setClipToOutline(true);
        col.addView(circle, Ui.lp(Ui.dp(a, 72), Ui.dp(a, 72)));

        ImageView icon = new ImageView(a);
        icon.setImageResource(iconRes);
        icon.setColorFilter(Color.WHITE);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                Ui.dp(a, 30), Ui.dp(a, 30), Gravity.CENTER);
        circle.addView(icon, ilp);

        TextView name = Ui.text(a, label, 13.5f, Ui.TEXT, true);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, Ui.dp(a, 10), 0, 0);
        col.addView(name, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = Ui.text(a, sub, 10.5f, Ui.DIM, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Ui.dp(a, 2), 0, 0);
        col.addView(hint, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        View.OnClickListener click = v -> {
            dismiss(overlay);
            if (action != null) {
                action.run();
            }
        };
        col.setOnClickListener(click);
        circle.setOnClickListener(click);
        name.setOnClickListener(click);
        hint.setOnClickListener(click);
        return col;
    }
}
