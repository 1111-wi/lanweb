package cn.lanweb.mobile;


import cn.lanweb.app.R;
/** 目录参数拼装：多站点时 /__api/list 的 p 必须是「站点id/子目录」，单站点就是「子目录」 */
public class Paths {
    /** 把 prefix（如 /s1/）规整成站点内路径前缀（如 s1/）；单站点返回空串 */
    public static String sitePrefix(String prefix) {
        String p = prefix == null ? "/" : prefix.trim();
        if (p.isEmpty()) {
            return "";
        }
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        if (!p.endsWith("/")) {
            p = p + "/";
        }
        return p.equals("/") ? "" : p;
    }

    /** rel 是相对站点根的路径，可带或不带前导斜杠 */
    public static String listParam(String prefix, String rel) {
        String base = sitePrefix(prefix);
        String r = rel == null ? "" : rel.trim();
        while (r.startsWith("/")) {
            r = r.substring(1);
        }
        if (r.isEmpty()) {
            return base.isEmpty() ? "" : base.substring(0, base.length() - 1);
        }
        return base + r;
    }
}
