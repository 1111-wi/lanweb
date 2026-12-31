package cn.lanweb.server;

import android.content.Context;
import android.content.SharedPreferences;

/** 外观与个性化设置（统一端：与客户端共用同一份偏好，切换模式后主题/背景/模糊保持一致） */
public class Settings {
    private static final String FILE = "lanweb_prefs";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean light(Context c) {
        return sp(c).getBoolean("light_mode", false);
    }

    public static void setLight(Context c, boolean v) {
        sp(c).edit().putBoolean("light_mode", v).apply();
    }

    public static boolean aura(Context c) {
        return sp(c).getBoolean("aura", true);
    }

    public static void setAura(Context c, boolean v) {
        sp(c).edit().putBoolean("aura", v).apply();
    }

    public static String background(Context c) {
        String p = sp(c).getString("bg_path", "");
        return p == null ? "" : p;
    }

    public static void setBackground(Context c, String path) {
        sp(c).edit().putString("bg_path", path == null ? "" : path).apply();
    }

    /** 玻璃卡片透明度：30–100 */
    public static int glassAlpha(Context c) {
        return Math.max(30, Math.min(100, sp(c).getInt("glass_alpha", 100)));
    }

    public static void setGlassAlpha(Context c, int v) {
        sp(c).edit().putInt("glass_alpha", Math.max(30, Math.min(100, v))).apply();
    }

    /** 自定义背景图模糊：0–24 */
    public static int blur(Context c) {
        return Math.max(0, Math.min(24, sp(c).getInt("bg_blur", 0)));
    }

    public static void setBlur(Context c, int v) {
        sp(c).edit().putInt("bg_blur", Math.max(0, Math.min(24, v))).apply();
    }

    /** 弹窗背景模糊：0–24，默认 12 */
    public static int dialogBlur(Context c) {
        return Math.max(0, Math.min(24, sp(c).getInt("dialog_blur", 12)));
    }

    public static void setDialogBlur(Context c, int v) {
        sp(c).edit().putInt("dialog_blur", Math.max(0, Math.min(24, v))).apply();
    }
}