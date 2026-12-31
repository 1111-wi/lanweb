package cn.lanweb.mobile;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 最近连接过 5 台电脑 */
public class Recent {
    private static final String PREF = "lan_web_deploy";
    private static final String KEY = "recent";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static List<Cfg> load(Context c) {
        List<Cfg> out = new ArrayList<>();
        try {
            String raw = sp(c).getString(KEY, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Cfg cfg = new Cfg();
                cfg.host = o.optString("host", "");
                cfg.port = o.optInt("port", Cfg.DEFAULT_PORT);
                cfg.pin = o.optString("pin", "");
                cfg.label = o.optString("label", cfg.host);
                cfg.platform = o.optString("platform", "");
                if (!cfg.platform.isEmpty()) {
                    cfg.label = Cfg.labelFor(cfg.host, cfg.platform);
                }
                if (!cfg.host.isEmpty()) {
                    out.add(cfg);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void add(Context c, Cfg cfg) {
        List<Cfg> list = load(c);
        List<Cfg> next = new ArrayList<>();
        next.add(cfg);
        for (Cfg x : list) {
            if (!(x.host.equals(cfg.host) && x.port == cfg.port) && next.size() < 5) {
                next.add(x);
            }
        }
        JSONArray arr = new JSONArray();
        for (Cfg x : next) {
            try {
                JSONObject o = new JSONObject(x.toJson());
                if (!Settings.rememberPin(c)) {
                    o.put("pin", "");
                }
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        sp(c).edit().putString(KEY, arr.toString()).apply();
    }

    /** 只清掉已保存的口令，保留最近连接地址 */
    public static void dropPins(Context c) {
        List<Cfg> list = load(c);
        JSONArray arr = new JSONArray();
        for (Cfg x : list) {
            x.pin = "";
            try {
                arr.put(new JSONObject(x.toJson()));
            } catch (Exception ignored) {
            }
        }
        sp(c).edit().putString(KEY, arr.toString()).apply();
    }

    public static void clear(Context c) {
        sp(c).edit().remove(KEY).apply();
    }
}
