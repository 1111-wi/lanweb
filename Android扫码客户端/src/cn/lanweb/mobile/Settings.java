package cn.lanweb.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/** 本地设置，全部存在 SharedPreferences 里 */
public class Settings {
    private static final String FILE = "lanweb_prefs";

    public static final String SORT_NAME = "name";
    public static final String SORT_TIME = "time";
    public static final String SORT_SIZE = "size";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static int threads(Context c) {
        return Math.max(1, Math.min(3, sp(c).getInt("threads", 2)));
    }

    public static void setThreads(Context c, int n) {
        sp(c).edit().putInt("threads", Math.max(1, Math.min(3, n))).apply();
    }

    /** 深/浅色模式：默认深色，true 为浅色 */
    public static boolean light(Context c) {
        return sp(c).getBoolean("light_mode", false);
    }

    public static void setLight(Context c, boolean v) {
        sp(c).edit().putBoolean("light_mode", v).apply();
    }

    /** 沉浸光感特效：玻璃卡片 + 缓慢流动的光晕 */
    public static boolean aura(Context c) {
        return sp(c).getBoolean("aura", true);
    }

    public static void setAura(Context c, boolean v) {
        sp(c).edit().putBoolean("aura", v).apply();
    }

    /** 自定义应用背景的图片路径，空表示用默认底色 */
    public static String background(Context c) {
        String p = sp(c).getString("bg_path", "");
        return p == null ? "" : p;
    }

    public static void setBackground(Context c, String path) {
        sp(c).edit().putString("bg_path", path == null ? "" : path).apply();
    }

    /** 玻璃卡片透明度：30–100，100 为默认 */
    public static int glassAlpha(Context c) {
        return Math.max(30, Math.min(100, sp(c).getInt("glass_alpha", 100)));
    }

    public static void setGlassAlpha(Context c, int v) {
        sp(c).edit().putInt("glass_alpha", Math.max(30, Math.min(100, v))).apply();
    }

    /** 自定义背景图的模糊强度：0 关闭，最大 24 */
    public static int blur(Context c) {
        return Math.max(0, Math.min(24, sp(c).getInt("bg_blur", 0)));
    }

    public static void setBlur(Context c, int v) {
        sp(c).edit().putInt("bg_blur", Math.max(0, Math.min(24, v))).apply();
    }

    /** 弹窗背景模糊强度：0 关闭，默认 12，最大 24 */
    public static int dialogBlur(Context c) {
        return Math.max(0, Math.min(24, sp(c).getInt("dialog_blur", 12)));
    }

    public static void setDialogBlur(Context c, int v) {
        sp(c).edit().putInt("dialog_blur", Math.max(0, Math.min(24, v))).apply();
    }

    /** 单个文件切成几段同时下；1 表示关掉多线程 */
    public static int parts(Context c) {
        return Math.max(1, Math.min(8, sp(c).getInt("parts", 4)));
    }

    public static void setParts(Context c, int n) {
        sp(c).edit().putInt("parts", Math.max(1, Math.min(8, n))).apply();
    }

    public static boolean wifiOnly(Context c) {
        return sp(c).getBoolean("wifiOnly", false);
    }

    public static void setWifiOnly(Context c, boolean v) {
        sp(c).edit().putBoolean("wifiOnly", v).apply();
    }

    public static boolean siteFolder(Context c) {
        return sp(c).getBoolean("siteFolder", true);
    }

    public static void setSiteFolder(Context c, boolean v) {
        sp(c).edit().putBoolean("siteFolder", v).apply();
    }

    /** 下载保存时在站点目录下再按日期建一层 */
    public static boolean dateFolder(Context c) {
        return sp(c).getBoolean("dateFolder", false);
    }

    public static void setDateFolder(Context c, boolean v) {
        sp(c).edit().putBoolean("dateFolder", v).apply();
    }

    public static String sort(Context c) {
        return sp(c).getString("sort", SORT_NAME);
    }

    public static void setSort(Context c, String v) {
        sp(c).edit().putString("sort", v).apply();
    }

    public static boolean bigFont(Context c) {
        return sp(c).getBoolean("bigFont", false);
    }

    public static void setBigFont(Context c, boolean v) {
        sp(c).edit().putBoolean("bigFont", v).apply();
    }

    /** 文件列表是否显示文件大小和修改时间 */
    public static boolean fileDetails(Context c) {
        return sp(c).getBoolean("fileDetails", true);
    }

    public static void setFileDetails(Context c, boolean v) {
        sp(c).edit().putBoolean("fileDetails", v).apply();
    }

    /** 最近连接是否保存访问口令 */
    public static boolean rememberPin(Context c) {
        return sp(c).getBoolean("rememberPin", true);
    }

    public static void setRememberPin(Context c, boolean v) {
        sp(c).edit().putBoolean("rememberPin", v).apply();
    }

    public static boolean doneToast(Context c) {
        return sp(c).getBoolean("doneToast", true);
    }

    public static void setDoneToast(Context c, boolean v) {
        sp(c).edit().putBoolean("doneToast", v).apply();
    }

    /** 当前是否有可用的 Wi-Fi 或以太网，用于局域网扫描 */
    public static boolean onWifi(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return true;
            }
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities cap = cm.getNetworkCapabilities(n);
                if (cap != null && (cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }
}
