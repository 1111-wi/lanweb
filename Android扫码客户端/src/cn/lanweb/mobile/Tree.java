package cn.lanweb.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/** 递归遍历电脑端目录，供「整文件夹下载」使用 */
public class Tree {
    public static class Item {
        public final String url;
        public final String relDir;
        public final String name;

        public Item(String url, String relDir, String name) {
            this.url = url == null ? "" : url;
            this.relDir = relDir == null ? "" : relDir;
            this.name = name == null ? "file" : name;
        }
    }

    public static void walk(Cfg cfg, String listParam, String relDir, List<Item> out, int maxFiles) throws Exception {
        walk(cfg, listParam, relDir, out, maxFiles, 0);
    }

    private static void walk(Cfg cfg, String p, String relDir, List<Item> out, int maxFiles, int depth) throws Exception {
        if (depth > 16 || out.size() >= maxFiles) {
            return;
        }
        JSONObject j = Http.getJson(cfg, "/__api/list?p=" + Cfg.enc(p));
        JSONArray arr = j.optJSONArray("entries");
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String name = o.optString("name", "");
            if (name.isEmpty()) {
                continue;
            }
            if (o.optBoolean("dir", false)) {
                walk(cfg, p + "/" + name, join(relDir, name), out, maxFiles, depth + 1);
            } else {
                out.add(new Item(o.optString("url", ""), relDir, name));
            }
            if (out.size() >= maxFiles) {
                return;
            }
        }
    }

    private static String join(String dir, String name) {
        return dir == null || dir.isEmpty() ? name : dir + "/" + name;
    }
}
