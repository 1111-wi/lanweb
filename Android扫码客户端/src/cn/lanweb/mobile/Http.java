package cn.lanweb.mobile;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/** 与电脑端对话的最小 HTTP 封装 */
public class Http {
    public static final String UA = "LanWebDeploy-Android/1.0";

    public static class ApiException extends Exception {
        public final int status;
        public final String code;

        public ApiException(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }
    }

    static HttpURLConnection open(String url, int connectMs, int readMs) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(connectMs);
        con.setReadTimeout(readMs);
        con.setRequestProperty("User-Agent", UA);
        con.setInstanceFollowRedirects(true);
        return con;
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    public static JSONObject getJson(Cfg c, String path) throws IOException, ApiException {
        HttpURLConnection con = open(c.url(path), 7000, 20000);
        try {
            int code = con.getResponseCode();
            if (code == 200) {
                return new JSONObject(readAll(con.getInputStream()));
            }
            String body = readBody(con, code);
            if (code == 401) {
                throw new ApiException(401, errOf(body, "need_pin"));
            }
            throw new ApiException(code, errOf(body, "http_" + code));
        } catch (org.json.JSONException e) {
            throw new IOException("返回内容不是有效数据");
        } finally {
            con.disconnect();
        }
    }

    /** 查询电脑端当前是否实际开启了上传（只读模式下也可能被关闭）。 */
    public static boolean uploadEnabled(Cfg c) throws IOException, ApiException {
        return getJson(c, "/__api/info").optBoolean("upload", false);
    }

    /** 可选文件管理：op = mkdir / rename / delete；需要在服务端开启上传且非只读。 */
    public static JSONObject fsOp(Cfg c, String op, String rel, String name) throws IOException, ApiException {
        String path = "/__api/fs?op=" + Cfg.enc(op) + "&p=" + Cfg.enc(rel == null ? "" : rel);
        if (name != null) {
            path += "&name=" + Cfg.enc(name);
        }
        return getJson(c, path);
    }

    private static String readBody(HttpURLConnection con, int code) {
        try {
            InputStream es = con.getErrorStream();
            return es == null ? "" : readAll(es);
        } catch (Exception e) {
            return "";
        }
    }

    private static String errOf(String body, String def) {
        try {
            JSONObject j = new JSONObject(body);
            String e = j.optString("error", "");
            if (!e.isEmpty()) {
                return e;
            }
        } catch (Exception ignored) {
        }
        return def;
    }

    /** 下载进度回调；cancelled() 返回 true 时立刻中断并抛 IOException("已取消") */
    public interface Progress {
        void onStart(long total);

        void onBytes(long read);

        boolean cancelled();
    }

    public static void download(Cfg c, String path, OutputStream out) throws IOException, ApiException {
        download(c, path, out, null);
    }

    public static void download(Cfg c, String path, OutputStream out, Progress p) throws IOException, ApiException {
        HttpURLConnection con = open(c.url(path), 8000, 30000);
        try {
            int code = con.getResponseCode();
            if (code != 200) {
                throw new ApiException(code, code == 401 ? "need_pin" : "http_" + code);
            }
            long total = -1;
            try {
                total = con.getContentLengthLong();
            } catch (Throwable ignored) {
            }
            if (p != null) {
                p.onStart(total);
            }
            InputStream in = con.getInputStream();
            byte[] buf = new byte[65536];
            int n;
            long read = 0;
            while ((n = in.read(buf)) > 0) {
                if (p != null && p.cancelled()) {
                    throw new IOException("已取消");
                }
                out.write(buf, 0, n);
                read += n;
                if (p != null) {
                    p.onBytes(read);
                }
            }
            out.flush();
        } finally {
            con.disconnect();
        }
    }

    /**
     * 原始二进制上传单个文件；relativeName 是相对接收目录的路径，
     * 例如“照片/2026/a.jpg”，电脑端会按这个层级创建文件夹。
     */
    public static JSONObject upload(Cfg c, String relativeName, String mime, InputStream in, long size)
            throws IOException, ApiException {
        return upload(c, relativeName, mime, in, size, null);
    }

    /** 带进度回调的上传；取消时直接抛 IOException("已取消")。 */
    public static JSONObject upload(Cfg c, String relativeName, String mime, InputStream in, long size,
                                    Progress p) throws IOException, ApiException {
        String encoded = URLEncoder.encode(relativeName.replace('\\', '/'), "UTF-8");

        HttpURLConnection con = open(c.url("/__upload"), 8000, 1800000);
        try {
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", mime);
            con.setRequestProperty("X-Lan-Rel-Path", encoded);
            if (size >= 0) {
                con.setFixedLengthStreamingMode(size);
            } else {
                con.setChunkedStreamingMode(65536);
            }
            if (p != null) {
                p.onStart(size);
            }
            OutputStream out = con.getOutputStream();
            byte[] buf = new byte[65536];
            int n;
            long read = 0;
            while ((n = in.read(buf)) > 0) {
                if (p != null && p.cancelled()) {
                    throw new IOException("已取消");
                }
                out.write(buf, 0, n);
                read += n;
                if (p != null) {
                    p.onBytes(read);
                }
            }
            out.flush();
            out.close();
            if (p != null && p.cancelled()) {
                throw new IOException("已取消");
            }
            int code = con.getResponseCode();
            String body = code == 200 ? readAll(con.getInputStream()) : readBody(con, code);
            if (code == 401) {
                throw new ApiException(401, "need_pin");
            }
            if (code != 200) {
                throw new ApiException(code, errOf(body, "http_" + code));
            }
            return new JSONObject(body);
        } catch (org.json.JSONException e) {
            throw new IOException("上传结果无法解析");
        } finally {
            con.disconnect();
        }
    }

    public static String mimeOf(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html";
        if (n.endsWith(".css")) return "text/css";
        if (n.endsWith(".js")) return "text/javascript";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".mp4") || n.endsWith(".m4v")) return "video/mp4";
        if (n.endsWith(".mov") || n.endsWith(".qt")) return "video/quicktime";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".txt") || n.endsWith(".md")) return "text/plain";
        if (n.endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    public static String human(long size) {
        if (size < 1024) return size + " B";
        double k = size / 1024.0;
        if (k < 1024) return String.format("%.1f KB", k);
        double m = k / 1024.0;
        if (m < 1024) return String.format("%.1f MB", m);
        return String.format("%.2f GB", m / 1024.0);
    }
}
