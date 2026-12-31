package cn.lanweb.mobile;

import android.net.Uri;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/** 一个服务端的连接信息（电脑服务端或安卓服务端） */
public class Cfg {
    public static final int DEFAULT_PORT = 8897;
    public static final String PLATFORM_WINDOWS = "windows";
    public static final String PLATFORM_ANDROID = "android";

    public String host = "";
    public int port = DEFAULT_PORT;
    public String pin = "";
    public String label = "";
    /** 服务端平台：windows / android，旧版服务端为空时按电脑处理 */
    public String platform = "";

    public Cfg() {
    }

    public Cfg(String host, int port, String pin, String label) {
        this(host, port, pin, label, "");
    }

    public Cfg(String host, int port, String pin, String label, String platform) {
        this.host = host;
        this.port = port;
        this.pin = pin == null ? "" : pin;
        this.platform = platform == null ? "" : platform;
        this.label = label == null || label.isEmpty() ? host : label;
    }

    public boolean isAndroid() {
        return PLATFORM_ANDROID.equalsIgnoreCase(platform);
    }

    /** 服务端在界面里的称呼：电脑 / 安卓设备 */
    public String kindName() {
        return isAndroid() ? "安卓设备" : "电脑";
    }

    /** 最近连接等列表里的图标 */
    public String kindIcon() {
        return isAndroid() ? "📱" : "🖥";
    }

    public static String labelFor(String host, String platform) {
        String kind = PLATFORM_ANDROID.equalsIgnoreCase(platform) ? "安卓设备" : "电脑";
        return kind + " " + host;
    }

    public String base() {
        return "http://" + host + ":" + port;
    }

    public String display() {
        return host + ":" + port;
    }

    /** 把口令拼进查询串 */
    public String url(String path) {
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        String u = base() + path;
        if (pin != null && !pin.isEmpty()) {
            u += (path.contains("?") ? "&" : "?") + "k=" + enc(pin);
        }
        return u;
    }

    public static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    /** 支持 http://ip:port/?k=xxx、ip:port、ip 三种写法 */
    public static Cfg parse(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (!s.contains("://")) {
            s = "http://" + s;
        }
        Uri u;
        try {
            u = Uri.parse(s);
        } catch (Exception e) {
            return null;
        }
        String h = u.getHost();
        if (h == null || h.isEmpty()) {
            return null;
        }
        int p = u.getPort() > 0 ? u.getPort() : DEFAULT_PORT;
        String pin = "";
        try {
            String k = u.getQueryParameter("k");
            if (k != null) {
                pin = k;
            }
        } catch (Exception ignored) {
        }
        return new Cfg(h, p, pin, h);
    }

    public String toJson() {
        return "{\"host\":\"" + esc(host) + "\",\"port\":" + port + ",\"pin\":\"" + esc(pin)
                + "\",\"label\":\"" + esc(label) + "\",\"platform\":\"" + esc(platform) + "\"}";
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
