package cn.lanweb.server;


import cn.lanweb.app.R;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 服务端配置，与 Windows 端 lan_deploy_config.json 字段一致（路径改为安卓存储路径）。 */
public class ServerConfig {
    public static final int DEFAULT_PORT = 8899;
    public static final int MAX_SITES = 8;

    public static class Site {
        public String name = "";
        public String path = "";

        public Site() {
        }

        public Site(String name, String path) {
            this.name = name;
            this.path = path;
        }

        public Site copy() {
            return new Site(name, path);
        }
    }

    public int port = DEFAULT_PORT;
    public String ip = ""; // 空表示自动（优先 WLAN）
    public List<Site> sites = new ArrayList<Site>();
    public List<String> recent = new ArrayList<String>();
    public boolean readOnly = false;
    public boolean auth = false;
    public int authTtl = 0; // 0 仅本次 / 1 1 小时 / 2 今天
    public boolean upload = true;
    public String inbox = "";
    public boolean live = true;

    public ServerConfig copy() {
        ServerConfig c = new ServerConfig();
        c.port = port;
        c.ip = ip;
        c.readOnly = readOnly;
        c.auth = auth;
        c.authTtl = authTtl;
        c.upload = upload;
        c.inbox = inbox;
        c.live = live;
        for (Site s : sites) {
            c.sites.add(s.copy());
        }
        c.recent.addAll(recent);
        return c;
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("port", port);
            o.put("ip", ip == null ? "" : ip);
            JSONArray sa = new JSONArray();
            for (Site s : sites) {
                JSONObject so = new JSONObject();
                so.put("name", s.name);
                so.put("path", s.path);
                sa.put(so);
            }
            o.put("sites", sa);
            JSONArray ra = new JSONArray();
            for (String r : recent) {
                ra.put(r);
            }
            o.put("recent", ra);
            o.put("read_only", readOnly);
            o.put("auth", auth);
            o.put("auth_ttl", authTtl);
            o.put("upload", upload);
            o.put("inbox", inbox == null ? "" : inbox);
            o.put("live", live);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    public static ServerConfig fromJson(String text) {
        ServerConfig c = new ServerConfig();
        if (text == null || text.trim().isEmpty()) {
            return c;
        }
        try {
            JSONObject o = new JSONObject(text);
            int p = o.optInt("port", DEFAULT_PORT);
            c.port = p > 0 && p <= 65535 ? p : DEFAULT_PORT;
            c.ip = o.optString("ip", "");
            JSONArray sa = o.optJSONArray("sites");
            if (sa != null) {
                for (int i = 0; i < sa.length() && i < MAX_SITES; i++) {
                    JSONObject so = sa.optJSONObject(i);
                    if (so == null) {
                        continue;
                    }
                    String path = so.optString("path", "");
                    if (path.isEmpty()) {
                        continue;
                    }
                    String name = so.optString("name", "");
                    c.sites.add(new Site(name, path));
                }
            }
            JSONArray ra = o.optJSONArray("recent");
            if (ra != null) {
                for (int i = 0; i < ra.length() && c.recent.size() < 5; i++) {
                    String r = ra.optString(i, "");
                    if (!r.isEmpty() && !c.recent.contains(r)) {
                        c.recent.add(r);
                    }
                }
            }
            c.readOnly = o.optBoolean("read_only", false);
            c.auth = o.optBoolean("auth", false);
            c.authTtl = Math.max(0, Math.min(2, o.optInt("auth_ttl", 0)));
            c.upload = o.optBoolean("upload", true);
            c.inbox = o.optString("inbox", "");
            c.live = o.optBoolean("live", true);
        } catch (Exception ignored) {
        }
        return c;
    }
}