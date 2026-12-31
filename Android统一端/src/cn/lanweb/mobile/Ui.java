package cn.lanweb.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 统一的配色与控件工厂，界面美化集中在这里；深/浅色由 Ui.apply 切换 */
public class Ui {
    private static final int DARK_BG = 0xFF0B0F17;
    private static final int DARK_CARD = 0xFF151A24;
    private static final int DARK_CARD2 = 0xFF1B2130;
    private static final int DARK_LINE = 0xFF262D3D;
    private static final int DARK_TEXT = 0xFFE8ECF5;
    private static final int DARK_SUB = 0xFF8B94AA;
    private static final int DARK_DIM = 0xFF6D768C;
    private static final int DARK_ACCENT = 0xFF4880FF;
    private static final int DARK_ACCENT_DARK = 0xFF3A6FE0;
    private static final int DARK_GREEN = 0xFF34C77B;
    private static final int DARK_ORANGE = 0xFFFFA94D;

    private static final int LIGHT_BG = 0xFFF4F7FC;
    private static final int LIGHT_CARD = 0xFFFFFFFF;
    private static final int LIGHT_CARD2 = 0xFFF8FAFF;
    private static final int LIGHT_LINE = 0xFFE3E9F3;
    private static final int LIGHT_TEXT = 0xFF172033;
    private static final int LIGHT_SUB = 0xFF5D6980;
    private static final int LIGHT_DIM = 0xFF7A859A;
    private static final int LIGHT_ACCENT = 0xFF2F6BFF;
    private static final int LIGHT_ACCENT_DARK = 0xFF2458D8;
    private static final int LIGHT_GREEN = 0xFF1C9B63;
    private static final int LIGHT_ORANGE = 0xFFD97A14;

    public static int BG = DARK_BG;
    public static int CARD = DARK_CARD;
    public static int CARD2 = DARK_CARD2;
    public static int LINE = DARK_LINE;
    public static int TEXT = DARK_TEXT;
    public static int SUB = DARK_SUB;
    public static int DIM = DARK_DIM;
    public static int ACCENT = DARK_ACCENT;
    public static int ACCENT_DARK = DARK_ACCENT_DARK;
    public static int GREEN = DARK_GREEN;
    public static int ORANGE = DARK_ORANGE;

    /** 交互细节：深色用白色水波，浅色用深色水波 */
    public static int RIPPLE = 0x33FFFFFF;
    public static int RIPPLE_ONLY = 0x22FFFFFF;
    public static int SWITCH_OFF = 0xFF2A3244;
    public static int BAR_TRACK = 0xFF20283A;
    public static int SLIDER_TRACK = 0xFF262D3D;
    public static int LOADING_TRACK = 0x222E3A52;
    public static int ERROR = 0xFFFF6B6B;
    public static int ERROR_TEXT = 0xFFFF8A8A;
    public static int TAB_SELECTED = 0xFF9DBBFF;

    /** 在 Activity.onCreate 最早调用，后续所有新建控件都会读到当前主题 */
    public static void apply(Context c) {
        boolean light = Settings.light(c);
        BG = light ? LIGHT_BG : DARK_BG;
        CARD = light ? LIGHT_CARD : DARK_CARD;
        CARD2 = light ? LIGHT_CARD2 : DARK_CARD2;
        LINE = light ? LIGHT_LINE : DARK_LINE;
        TEXT = light ? LIGHT_TEXT : DARK_TEXT;
        SUB = light ? LIGHT_SUB : DARK_SUB;
        DIM = light ? LIGHT_DIM : DARK_DIM;
        ACCENT = light ? LIGHT_ACCENT : DARK_ACCENT;
        ACCENT_DARK = light ? LIGHT_ACCENT_DARK : DARK_ACCENT_DARK;
        GREEN = light ? LIGHT_GREEN : DARK_GREEN;
        ORANGE = light ? LIGHT_ORANGE : DARK_ORANGE;

        RIPPLE = light ? 0x14000000 : 0x33FFFFFF;
        RIPPLE_ONLY = light ? 0x0F000000 : 0x22FFFFFF;
        SWITCH_OFF = light ? 0xFFC9D3E3 : 0xFF2A3244;
        BAR_TRACK = light ? 0xFFE4EAF4 : 0xFF20283A;
        SLIDER_TRACK = light ? 0xFFD8E0EC : 0xFF262D3D;
        LOADING_TRACK = light ? 0x1A000000 : 0x222E3A52;
        ERROR = light ? 0xFFD64545 : 0xFFFF6B6B;
        ERROR_TEXT = light ? 0xFFC53030 : 0xFFFF8A8A;
        TAB_SELECTED = light ? 0xFF2F6BFF : 0xFF9DBBFF;
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    /** 从 Activity / ContextThemeWrapper 里取出宿主 Activity，弹窗抓背景图时用 */
    public static Activity activity(Context c) {
        Context cur = c;
        while (cur instanceof ContextWrapper) {
            if (cur instanceof Activity) {
                return (Activity) cur;
            }
            Context base = ((ContextWrapper) cur).getBaseContext();
            if (base == null || base == cur) {
                break;
            }
            cur = base;
        }
        return null;
    }

    /** 页面内容层始终透明，底色交给窗口：开光感是光晕，关掉是纯色 */
    public static int bg(Context c) {
        return Color.TRANSPARENT;
    }

    public static boolean aura(Context c) {
        return Settings.aura(c);
    }

    public static GradientDrawable round(Context c, int color, float radiusDp) {
        if (color == CARD) {
            return new GlassDrawable(c, CARD, radiusDp, false);
        }
        if (color == CARD2) {
            return new GlassDrawable(c, CARD2, radiusDp, true);
        }
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable roundStroke(Context c, int color, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable d = round(c, color, radiusDp);
        d.setStroke(dp(c, strokeDp), strokeColor);
        return d;
    }

    public static GradientDrawable gradient(Context c, int from, int to, float radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{from, to});
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static RippleDrawable ripple(Context c, GradientDrawable base) {
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), base, null);
    }

    /** 透明底的水波纹，用于列表行 */
    public static RippleDrawable rippleOnly() {
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE_ONLY), null, null);
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lpm(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams margin(LinearLayout.LayoutParams p, int l, int t, int r, int b) {
        p.setMargins(l, t, r, b);
        return p;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 0.7f)));
        return v;
    }

    public static int withAlpha(int color, float a) {
        int al = (int) (255 * Math.max(0f, Math.min(1f, a)));
        return (color & 0x00FFFFFF) | (al << 24);
    }

    /** 圆角的图标块，用于列表左侧的文件夹/文件标记 */
    public static TextView iconChip(Context c, String glyph, int color, int sizeDp, float radiusDp, float glyphSp) {
        TextView t = text(c, glyph, glyphSp, color, false);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(c, withAlpha(color, 0.15f), radiusDp));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return t;
    }

    /** 胶囊按钮：圆角 + 水波纹 */
    public static TextView pill(Context c, String label, int bg, int fg, float radiusDp) {
        TextView t = text(c, label, 12.5f, fg, true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(ripple(c, round(c, bg, radiusDp)));
        t.setPadding(dp(c, 11), dp(c, 6), dp(c, 11), dp(c, 6));
        return t;
    }
}

