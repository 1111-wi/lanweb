package cn.lanweb.server.core;


import cn.lanweb.app.R;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

/**
 * 纯 Java 的局域网 HTTP 服务内核，协议与 Windows 服务端 v2.1.4 对齐：
 * 多站点、目录浏览、单页资源白名单、Range、gzip、ETag/304、目录穿越防护、
 * 访问口令（?k= / lan_key Cookie）、/__api/info、/__api/list、/__upload（流式 2GB + multipart）、
 * /__live SSE 热刷新、访问统计与运行日志。
 *
 * 不依赖 Android API，可在桌面 JVM 上直接做协议冒烟测试。
 */
public final class LanServerEngine {
    public static final String API_VERSION = "2.2.0";
    public static final String PLATFORM = "android";
    public static final long MAX_UPLOAD_BYTES = 2L * 1024L * 1024L * 1024L;
    public static final long MAX_MULTIPART_BYTES = 120L * 1024L * 1024L;
    public static final int MAX_SITES = 8;

    public static final class SiteSpec {
        public String name;
        public String path;

        public SiteSpec() {
        }

        public SiteSpec(String name, String path) {
            this.name = name;
            this.path = path;
        }
    }

    public static final class Options {
        public List<SiteSpec> sites = new ArrayList<SiteSpec>();
        public boolean readOnly;
        public boolean live;
        public boolean upload;
        public String inbox = "";
        public String authPin = "";
        public long authExpiresAt; // 毫秒时间戳；0 表示仅本次不过期
        public String authLabel = "仅本次";
        /** true 时由宿主（安卓端 FileObserver）负责监听文件变化，内核不再每 700ms 轮询目录。 */
        public boolean externalWatch;
    }

    public static final class LogEntry {
        public final String time;
        public final String level;
        public final String msg;

        LogEntry(String time, String level, String msg) {
            this.time = time;
            this.level = level;
            this.msg = msg;
        }
    }

    public static final class DeviceEntry {
        public final String ip;
        public final long count;
        public final String last;
        public final String agent;

        DeviceEntry(String ip, long count, String last, String agent) {
            this.ip = ip;
            this.count = count;
            this.last = last;
            this.agent = agent;
        }
    }

    private static final class AuthState {
        final String pin;
        final long expiresAt;
        final String label;

        AuthState(String pin, long expiresAt, String label) {
            this.pin = pin;
            this.expiresAt = expiresAt;
            this.label = label == null ? "" : label;
        }

        boolean alive() {
            return expiresAt <= 0 || System.currentTimeMillis() < expiresAt;
        }
    }

    private static final class Mount {
        String id;
        String name;
        File root;
        String entry;
        List<String> assets = new ArrayList<String>();
    }

    private static final class DevStat {
        long count;
        String last = "";
        String agent = "";
    }

    private static final class ReqInfo {
        String method;
        String path;
        String query;
        String range;
        String ims;
        boolean gzip;
        String cookie;
        String ua;
        Map<String, String> headers;
        long contentLength = -1;
        boolean chunked;
    }

    private static final class AuthCheck {
        final boolean ok;
        final boolean viaQuery;

        AuthCheck(boolean ok, boolean viaQuery) {
            this.ok = ok;
            this.viaQuery = viaQuery;
        }
    }

    private static final class Resp {
        int status;
        byte[] bytes;
        File file;
        long offset;
        long length;
        final List<String[]> headers = new ArrayList<String[]>();

        static Resp empty(int status) {
            Resp r = new Resp();
            r.status = status;
            return r;
        }

        static Resp body(int status, String mime, byte[] bytes) {
            Resp r = new Resp();
            r.status = status;
            r.bytes = bytes;
            r.addHeader("Content-Type", mime);
            r.addHeader("Cache-Control", "no-cache");
            return r;
        }

        static Resp html(int status, String text) {
            return body(status, "text/html; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
        }

        static Resp json(int status, String json) {
            return body(status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
        }

        static Resp error(int status, String msg) {
            return html(status, WebPages.errorPage(status, msg));
        }

        static Resp file(int status, String mime, File file, long offset, long length) {
            Resp r = new Resp();
            r.status = status;
            r.file = file;
            r.offset = offset;
            r.length = length;
            r.addHeader("Content-Type", mime);
            r.addHeader("Cache-Control", "no-cache");
            return r;
        }

        Resp addHeader(String k, String v) {
            headers.add(new String[]{k, v});
            return this;
        }

        long bodyLength() {
            if (file != null) {
                return length;
            }
            return bytes == null ? 0 : bytes.length;
        }

        boolean hasHeader(String name) {
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase(name)) {
                    return true;
                }
            }
            return false;
        }
    }

    private volatile boolean running;
    private volatile int port;
    private volatile long startedAt;
    private volatile boolean readOnly;
    private volatile boolean live;
    private volatile File uploadDir;
    private volatile AuthState auth;
    private volatile List<Mount> mounts = new ArrayList<Mount>();

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private Thread watchThread;
    private volatile boolean externalWatch;
    private volatile long lastExternalNotify;
    private ExecutorService pool;
    private final Set<Socket> openSockets = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final AtomicLong hits = new AtomicLong(0);
    private final AtomicLong rev = new AtomicLong(1);
    private final Map<String, DevStat> stats = new HashMap<String, DevStat>();
    private final List<LogEntry> logs = new ArrayList<LogEntry>();

    // ===================== 生命周期 =====================

    /** 启动服务；返回实际监听端口，失败返回 -1。若已在运行会先停止。 */
    public synchronized int start(Options opts, int portHint) {
        if (running) {
            stop();
        }
        if (portHint <= 0 || portHint > 65535) {
            portHint = 8899;
        }
        if (opts == null) {
            opts = new Options();
        }
        List<Mount> built = buildMounts(opts.sites);
        File upDir = null;
        if (opts.upload) {
            String inbox = opts.inbox == null ? "" : opts.inbox.trim();
            if (!inbox.isEmpty()) {
                upDir = new File(inbox);
            }
        }
        if (opts.readOnly && upDir != null) {
            if (!upDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                upDir.mkdirs();
            }
            File inboxCanon = canonical(upDir);
            boolean inside = false;
            for (Mount m : built) {
                File rootCanon = canonical(m.root);
                if (startsWithPath(inboxCanon, rootCanon)) {
                    inside = true;
                    break;
                }
            }
            if (inside) {
                log("warn", "接收目录位于发布目录内，只读模式下已暂停上传");
                upDir = null;
            }
        }
        if (upDir != null && !upDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            upDir.mkdirs();
        }

        ServerSocket ss = null;
        int chosen = -1;
        int maxPort = Math.min(65535, portHint + 19);
        for (int p = portHint; p <= maxPort; p++) {
            ServerSocket cand = null;
            try {
                cand = new ServerSocket();
                cand.setReuseAddress(true);
                cand.bind(new java.net.InetSocketAddress("0.0.0.0", p), 128);
                ss = cand;
                chosen = p;
                break;
            } catch (IOException e) {
                if (cand != null) {
                    try {
                        cand.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        if (ss == null) {
            log("error", "启动失败：端口被占用（已尝试 " + portHint + "–" + maxPort + "）");
            return -1;
        }

        this.mounts = built;
        this.readOnly = opts.readOnly;
        this.live = opts.live;
        this.uploadDir = upDir;
        String pin = opts.authPin == null ? "" : opts.authPin.trim();
        this.auth = pin.isEmpty() ? null : new AuthState(pin, opts.authExpiresAt, opts.authLabel);
        this.externalWatch = opts.externalWatch;
        this.lastExternalNotify = 0;
        this.serverSocket = ss;
        this.port = chosen;
        this.running = true;
        this.startedAt = System.currentTimeMillis();
        this.hits.set(0);
        this.rev.set(1);
        this.openSockets.clear();
        final int chosenPort = chosen;
        if (chosen != portHint) {
            log("warn", "端口 " + portHint + " 被占用，已改用 " + chosen);
        }
        pool = Executors.newCachedThreadPool();
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop(chosenPort);
            }
        }, "lanweb-accept-" + chosenPort);
        acceptThread.setDaemon(true);
        acceptThread.start();
        if (!externalWatch) {
            watchThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    watchLoop();
                }
            }, "lanweb-watch");
            watchThread.setDaemon(true);
            watchThread.start();
        } else {
            watchThread = null;
        }
        return chosen;
    }

    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        for (Socket s : new ArrayList<Socket>(openSockets)) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        openSockets.clear();
        if (pool != null) {
            pool.shutdownNow();
            try {
                pool.awaitTermination(1200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            pool = null;
        }
        joinQuietly(acceptThread, 1500);
        joinQuietly(watchThread, 1500);
        acceptThread = null;
        watchThread = null;
        auth = null;
        startedAt = 0;
        log("info", "服务已停止 · 端口已释放");
    }

    private static void joinQuietly(Thread t, long ms) {
        if (t == null) {
            return;
        }
        try {
            t.join(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void updateAuth(String pin, long expiresAt, String label) {
        String p = pin == null ? "" : pin.trim();
        auth = p.isEmpty() ? null : new AuthState(p, expiresAt, label);
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    public long getHits() {
        return hits.get();
    }

    public long getUptimeSeconds() {
        long s = startedAt;
        return s <= 0 ? 0 : Math.max(0, (System.currentTimeMillis() - s) / 1000L);
    }

    public String getAuthPin() {
        AuthState a = auth;
        return a == null ? "" : a.pin;
    }

    public String getAuthLabel() {
        AuthState a = auth;
        return a == null ? "" : a.label;
    }

    public boolean isAuthAlive() {
        AuthState a = auth;
        return a != null && a.alive();
    }

    public boolean isUploadActive() {
        return uploadDir != null;
    }

    // ===================== 日志与统计 =====================

    public void log(String level, String msg) {
        String lv = level == null ? "info" : level;
        if (!"info".equals(lv) && !"ok".equals(lv) && !"warn".equals(lv) && !"error".equals(lv)) {
            lv = "info";
        }
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (logs) {
            logs.add(new LogEntry(time, lv, msg == null ? "" : msg));
            if (logs.size() > 400) {
                logs.subList(0, logs.size() - 400).clear();
            }
        }
    }

    public List<LogEntry> getLogs() {
        synchronized (logs) {
            int from = Math.max(0, logs.size() - 160);
            return new ArrayList<LogEntry>(logs.subList(from, logs.size()));
        }
    }

    public void clearLogs() {
        synchronized (logs) {
            logs.clear();
        }
    }

    private void recordStat(String ip, String agent) {
        String a = agent == null ? "" : agent;
        if (a.length() > 46) {
            a = a.substring(0, 46);
        }
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (stats) {
            DevStat st = stats.get(ip);
            if (st == null) {
                st = new DevStat();
                stats.put(ip, st);
            }
            st.count++;
            st.last = time;
            if (!a.isEmpty()) {
                st.agent = a;
            }
        }
    }

    public List<DeviceEntry> getDevices() {
        List<DeviceEntry> out = new ArrayList<DeviceEntry>();
        synchronized (stats) {
            List<Map.Entry<String, DevStat>> rows = new ArrayList<Map.Entry<String, DevStat>>(stats.entrySet());
            Collections.sort(rows, new Comparator<Map.Entry<String, DevStat>>() {
                @Override
                public int compare(Map.Entry<String, DevStat> a, Map.Entry<String, DevStat> b) {
                    int c = Long.compare(b.getValue().count, a.getValue().count);
                    return c != 0 ? c : a.getKey().compareTo(b.getKey());
                }
            });
            int n = Math.min(50, rows.size());
            for (int i = 0; i < n; i++) {
                Map.Entry<String, DevStat> e = rows.get(i);
                out.add(new DeviceEntry(e.getKey(), e.getValue().count, e.getValue().last, e.getValue().agent));
            }
        }
        return out;
    }

    public void clearStats() {
        synchronized (stats) {
            stats.clear();
        }
    }

    // ===================== 站点与路径 =====================

    private static File canonical(File f) {
        try {
            return f.getCanonicalFile();
        } catch (IOException e) {
            return f.getAbsoluteFile();
        }
    }

    private static boolean startsWithPath(File child, File parent) {
        String c = canonical(child).getPath();
        String p = canonical(parent).getPath();
        return c.equals(p) || c.startsWith(p + File.separator);
    }

    private static List<Mount> buildMounts(List<SiteSpec> sites) {
        List<Mount> out = new ArrayList<Mount>();
        if (sites == null) {
            return out;
        }
        for (int i = 0; i < sites.size() && i < MAX_SITES; i++) {
            SiteSpec s = sites.get(i);
            if (s == null || s.path == null || s.path.trim().isEmpty()) {
                continue;
            }
            File p = new File(s.path.trim());
            if (!p.exists()) {
                continue;
            }
            File abs = p.getAbsoluteFile();
            Mount m = new Mount();
            m.id = "s" + (i + 1);
            m.name = s.name == null || s.name.trim().isEmpty() ? abs.getName() : s.name;
            if (abs.isDirectory()) {
                m.root = abs;
                m.entry = null;
            } else {
                File parent = abs.getParentFile();
                m.root = parent == null ? abs : parent;
                m.entry = abs.getName();
                m.assets = scanAssets(abs);
            }
            out.add(m);
        }
        return out;
    }

    private static List<String> scanAssets(File file) {
        List<String> out = new ArrayList<String>();
        String text;
        try {
            text = new String(readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return out;
        }
        String[] keys = {"src=\"", "href=\"", "src='", "href='"};
        for (String key : keys) {
            char quote = key.charAt(key.length() - 1);
            int from = 0;
            while (true) {
                int pos = text.indexOf(key, from);
                if (pos < 0) {
                    break;
                }
                int start = pos + key.length();
                int end = text.indexOf(quote, start);
                if (end < 0) {
                    break;
                }
                String raw = text.substring(start, end).trim();
                from = end + 1;
                if (!raw.isEmpty() && !raw.startsWith("http") && !raw.startsWith("//")
                        && !raw.startsWith("data:") && !raw.startsWith("#")
                        && !raw.startsWith("javascript:") && !raw.startsWith("mailto:")) {
                    String clean = raw;
                    while (clean.startsWith("./")) {
                        clean = clean.substring(2);
                    }
                    while (clean.startsWith("/")) {
                        clean = clean.substring(1);
                    }
                    int q = clean.indexOf('?');
                    int h = clean.indexOf('#');
                    int cut = -1;
                    if (q >= 0) {
                        cut = q;
                    }
                    if (h >= 0 && (cut < 0 || h < cut)) {
                        cut = h;
                    }
                    if (cut >= 0) {
                        clean = clean.substring(0, cut);
                    }
                    if (!clean.isEmpty() && !out.contains(clean)) {
                        out.add(clean);
                    }
                }
            }
        }
        return out;
    }

    private static byte[] readAllBytes(File file) throws IOException {
        FileInputStream fis = new FileInputStream(file);
        try {
            long len = file.length();
            if (len > Integer.MAX_VALUE - 8) {
                throw new IOException("file too large");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(32, len));
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try {
                fis.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static File resolvePath(File root, String rel) {
        String decoded = percentDecode(rel == null ? "" : rel);
        if (decoded.contains("..")) {
            return null;
        }
        File target = root;
        String trimmed = decoded;
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        for (String part : trimmed.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            target = new File(target, part);
        }
        File cr = canonical(root);
        File ct = canonical(target);
        String rp = cr.getPath();
        String tp = ct.getPath();
        if (tp.equals(rp) || tp.startsWith(rp + File.separator)) {
            return target;
        }
        return null;
    }

    private static boolean deleteTree(File f) {
        if (f == null || !f.exists()) {
            return false;
        }
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    if (!deleteTree(k)) {
                        return false;
                    }
                }
            }
        }
        return f.delete();
    }

    // ===================== HTTP 接入 =====================

    private void acceptLoop(int boundPort) {
        while (running) {
            final Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (IOException e) {
                if (running) {
                    // listener 被关闭或异常；结束循环
                }
                break;
            }
            if (!running) {
                closeQuietly(socket);
                break;
            }
            try {
                socket.setSoTimeout(60000);
                socket.setTcpNoDelay(true);
            } catch (IOException ignored) {
            }
            openSockets.add(socket);
            hits.incrementAndGet();
            final ExecutorService p = pool;
            if (p == null) {
                openSockets.remove(socket);
                closeQuietly(socket);
                continue;
            }
            try {
                p.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            handle(socket);
                        } catch (Throwable ignored) {
                        } finally {
                            openSockets.remove(socket);
                            closeQuietly(socket);
                        }
                    }
                });
            } catch (RejectedExecutionException e) {
                openSockets.remove(socket);
                closeQuietly(socket);
            }
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    private void handle(Socket socket) throws IOException {
        InputStream in = new BufferedInputStream(socket.getInputStream());
        OutputStream out = socket.getOutputStream();
        String reqLine = readLine(in, 8192);
        if (reqLine == null || reqLine.trim().isEmpty()) {
            return;
        }
        String[] parts = reqLine.split(" ");
        if (parts.length < 2) {
            return;
        }
        String method = parts[0].trim().toUpperCase(Locale.ROOT);
        String target = parts[1].trim();
        Map<String, String> headers = new HashMap<String, String>();
        for (int i = 0; i < 160; i++) {
            String line = readLine(in, 16384);
            if (line == null || line.isEmpty()) {
                break;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String v = line.substring(colon + 1).trim();
            String old = headers.get(k);
            if ("cookie".equals(k) && old != null && !old.isEmpty()) {
                headers.put(k, old + "; " + v);
            } else {
                headers.put(k, v);
            }
        }

        String ip = socket.getInetAddress() == null ? "unknown" : socket.getInetAddress().getHostAddress();
        if (ip != null && ip.startsWith("::ffff:")) {
            ip = ip.substring(7);
        }
        if ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip)) {
            ip = "127.0.0.1";
        }
        final String ua = headers.containsKey("user-agent") ? headers.get("user-agent") : "";
        recordStat(ip, ua);

        ReqInfo info = new ReqInfo();
        info.method = method;
        info.headers = headers;
        int qm = target.indexOf('?');
        String rawPath;
        if (qm >= 0) {
            rawPath = target.substring(0, qm);
            info.query = target.substring(qm + 1);
        } else {
            rawPath = target;
            info.query = "";
        }
        if (rawPath.startsWith("http://") || rawPath.startsWith("https://")) {
            int slash = rawPath.indexOf('/', rawPath.indexOf("://") + 3);
            rawPath = slash >= 0 ? rawPath.substring(slash) : "/";
        }
        info.path = percentDecode(rawPath);
        info.range = headers.get("range");
        info.ims = headers.get("if-none-match");
        String ae = headers.get("accept-encoding");
        info.gzip = ae != null && ae.toLowerCase(Locale.ROOT).contains("gzip");
        info.cookie = headers.get("cookie");
        info.ua = ua == null ? "" : ua;
        String te = headers.get("transfer-encoding");
        info.chunked = te != null && te.toLowerCase(Locale.ROOT).contains("chunked");
        String cl = headers.get("content-length");
        if (cl != null) {
            try {
                info.contentLength = Long.parseLong(cl.trim());
            } catch (NumberFormatException ignored) {
                info.contentLength = -1;
            }
        }

        AuthCheck ac = authOk(info);
        if (!ac.ok) {
            if (info.path.startsWith("/__api/")) {
                String reason = authExpired() ? "pin_expired" : "need_pin";
                sendResponse(out, Resp.json(401, "{\"ok\":false,\"error\":\"" + reason
                        + "\",\"platform\":\"" + PLATFORM + "\"}"));
                return;
            }
            AuthState cur = auth;
            sendResponse(out, Resp.html(200, WebPages.loginPage(info.path, authExpired(), cur == null ? "" : cur.label)));
            return;
        }

        String cookieHdr = null;
        if (ac.viaQuery) {
            AuthState cur = auth;
            if (cur != null) {
                cookieHdr = "lan_key=" + cur.pin + "; Path=/; SameSite=Lax; Max-Age=86400";
            }
        }

        if ("/__live".equals(info.path)) {
            handleLive(out, cookieHdr);
            return;
        }
        if ("/__upload".equals(info.path) || "/__upload/".equals(info.path)) {
            handleUpload(out, in, info, cookieHdr);
            return;
        }
        if ("/__api/fs".equals(info.path)) {
            Resp r = apiFs(info);
            if (cookieHdr != null) {
                r.addHeader("Set-Cookie", cookieHdr);
            }
            sendResponse(out, r);
            return;
        }
        if (!"GET".equals(info.method)) {
            Resp r = Resp.error(405, "只支持 GET / POST");
            if (cookieHdr != null) {
                r.addHeader("Set-Cookie", cookieHdr);
            }
            sendResponse(out, r);
            return;
        }
        Resp resp = dispatch(info);
        if (cookieHdr != null) {
            resp.addHeader("Set-Cookie", cookieHdr);
        }
        sendResponse(out, resp);
    }

    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        int count = 0;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                bos.write(b);
            }
            count++;
            if (count > max) {
                throw new IOException("line too long");
            }
        }
        if (b == -1 && bos.size() == 0) {
            return null;
        }
        return new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private AuthCheck authOk(ReqInfo info) {
        AuthState a = auth;
        if (a == null) {
            return new AuthCheck(true, false);
        }
        if (!a.alive()) {
            return new AuthCheck(false, false);
        }
        String k = queryParam(info.query, "k");
        String token = k;
        boolean viaQuery = k != null;
        if (token == null && info.cookie != null) {
            token = cookieValue(info.cookie, "lan_key");
        }
        boolean ok = token != null && token.equals(a.pin);
        return new AuthCheck(ok, ok && viaQuery);
    }

    private boolean authExpired() {
        AuthState a = auth;
        return a != null && !a.alive();
    }

    private static String queryParam(String q, String key) {
        if (q == null || q.isEmpty()) {
            return null;
        }
        for (String part : q.split("&")) {
            int eq = part.indexOf('=');
            String k = eq >= 0 ? part.substring(0, eq) : part;
            String v = eq >= 0 ? part.substring(eq + 1) : "";
            if (percentDecode(k).equals(key)) {
                return percentDecodeQuery(v);
            }
        }
        return null;
    }

    private static String cookieValue(String c, String key) {
        if (c == null) {
            return null;
        }
        for (String part : c.split(";")) {
            String t = part.trim();
            int eq = t.indexOf('=');
            if (eq > 0 && t.substring(0, eq).trim().equals(key)) {
                return t.substring(eq + 1).trim();
            }
        }
        return null;
    }

    private static int hexVal(int c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    /** 与 Rust percent_decode 一致：不把 + 当空格，用于路径与服务端生成值。 */
    static String percentDecode(String s) {
        if (s == null) {
            return "";
        }
        byte[] src = s.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(src.length);
        int i = 0;
        while (i < src.length) {
            if (src[i] == '%' && i + 2 < src.length) {
                int a = hexVal(src[i + 1] & 0xFF);
                int b = hexVal(src[i + 2] & 0xFF);
                if (a >= 0 && b >= 0) {
                    out.write((a << 4) | b);
                    i += 3;
                    continue;
                }
            }
            out.write(src[i] & 0xFF);
            i++;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 查询串按 application/x-www-form-urlencoded 解析：+ 视为空格（手机端 URLEncoder 会这样传目录名）。 */
    static String percentDecodeQuery(String s) {
        if (s == null) {
            return "";
        }
        return percentDecode(s.replace('+', ' '));
    }

    /** 上传相对路径：+ 视为空格，保留中文与子目录。 */
    static String percentDecodeUpload(String s) {
        if (s == null) {
            return "";
        }
        return percentDecode(s.replace('+', ' '));
    }

    private static String percentEncodePath(String s) {
        StringBuilder out = new StringBuilder();
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        for (byte raw : bytes) {
            int b = raw & 0xFF;
            if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || b == '.' || b == '~' || b == '/') {
                out.append((char) b);
            } else {
                out.append(String.format(Locale.US, "%%%02X", b));
            }
        }
        return out.toString();
    }

    // ===================== 响应输出 =====================

    private static String reason(int status) {
        switch (status) {
            case 200:
                return "OK";
            case 206:
                return "Partial Content";
            case 301:
                return "Moved Permanently";
            case 304:
                return "Not Modified";
            case 400:
                return "Bad Request";
            case 401:
                return "Unauthorized";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            case 413:
                return "Payload Too Large";
            case 500:
                return "Internal Server Error";
            default:
                return "OK";
        }
    }

    private static void sendResponse(OutputStream out, Resp resp) {
        try {
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(resp.status).append(' ').append(reason(resp.status)).append("\r\n");
            for (String[] h : resp.headers) {
                head.append(h[0]).append(": ").append(h[1]).append("\r\n");
            }
            if (!resp.hasHeader("Content-Length")) {
                head.append("Content-Length: ").append(resp.bodyLength()).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (resp.file != null) {
                FileInputStream fis = null;
                try {
                    fis = new FileInputStream(resp.file);
                    long toSkip = resp.offset;
                    while (toSkip > 0) {
                        long skipped = fis.skip(toSkip);
                        if (skipped <= 0) {
                            if (fis.read() < 0) {
                                break;
                            }
                            skipped = 1;
                        }
                        toSkip -= skipped;
                    }
                    byte[] buf = new byte[65536];
                    long remaining = resp.length;
                    while (remaining > 0) {
                        int want = (int) Math.min(buf.length, remaining);
                        int n = fis.read(buf, 0, want);
                        if (n <= 0) {
                            break;
                        }
                        out.write(buf, 0, n);
                        remaining -= n;
                    }
                } finally {
                    if (fis != null) {
                        try {
                            fis.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            } else if (resp.bytes != null) {
                out.write(resp.bytes);
            }
            out.flush();
        } catch (IOException ignored) {
        }
    }

    // ===================== SSE 热刷新 =====================

    private void handleLive(OutputStream out, String cookieHdr) {
        try {
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: close\r\n");
            if (cookieHdr != null) {
                head.append("Set-Cookie: ").append(cookieHdr).append("\r\n");
            }
            head.append("X-Accel-Buffering: no\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            long deadline = System.currentTimeMillis() + 240000L;
            long last = rev.get();
            long beat = System.currentTimeMillis();
            while (running && System.currentTimeMillis() < deadline) {
                long cur = rev.get();
                long now = System.currentTimeMillis();
                if (cur != last) {
                    last = cur;
                    out.write(("data: " + cur + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    beat = now;
                } else if (now - beat > 15000L) {
                    out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    beat = now;
                }
                Thread.sleep(200);
            }
        } catch (Throwable ignored) {
        }
    }

    // ===================== 上传 =====================

    private static final class FixedLengthInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        FixedLengthInputStream(InputStream in, long length) {
            this.in = in;
            this.remaining = Math.max(0, length);
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int b = in.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            if (len <= 0) {
                return 0;
            }
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }
    }

    private static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long chunkRemaining;
        private boolean eof;

        ChunkedInputStream(InputStream in) {
            this.in = in;
        }

        private void nextChunk() throws IOException {
            if (eof) {
                return;
            }
            String line = readLine(in, 4096);
            if (line == null) {
                eof = true;
                return;
            }
            int semi = line.indexOf(';');
            if (semi >= 0) {
                line = line.substring(0, semi);
            }
            line = line.trim();
            if (line.isEmpty()) {
                eof = true;
                return;
            }
            long size;
            try {
                size = Long.parseLong(line, 16);
            } catch (NumberFormatException e) {
                throw new IOException("bad chunk size");
            }
            if (size <= 0) {
                // consume trailers
                while (true) {
                    String t = readLine(in, 4096);
                    if (t == null || t.isEmpty()) {
                        break;
                    }
                }
                eof = true;
                chunkRemaining = 0;
                return;
            }
            chunkRemaining = size;
        }

        private void consumeCrlf() throws IOException {
            int a = in.read();
            if (a == '\r') {
                int b = in.read();
                if (b != '\n' && b >= 0) {
                    // 容忍异常结尾
                }
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len <= 0) {
                return 0;
            }
            if (chunkRemaining <= 0) {
                if (eof) {
                    return -1;
                }
                nextChunk();
                if (eof || chunkRemaining <= 0) {
                    return -1;
                }
            }
            int n = in.read(b, off, (int) Math.min(len, chunkRemaining));
            if (n < 0) {
                throw new EOFException("unexpected eof in chunk");
            }
            chunkRemaining -= n;
            if (chunkRemaining == 0) {
                consumeCrlf();
            }
            return n;
        }
    }

    private InputStream bodyStream(InputStream in, ReqInfo info) {
        if (info.chunked) {
            return new ChunkedInputStream(in);
        }
        if (info.contentLength >= 0) {
            return new FixedLengthInputStream(in, info.contentLength);
        }
        return in;
    }

    private void handleUpload(OutputStream out, InputStream in, ReqInfo info, String cookieHdr) {
        if (uploadDir == null) {
            String msg = readOnly ? "只读模式下接收目录不能位于发布目录内" : "未开启上传";
            Resp r = Resp.error(404, msg);
            if (cookieHdr != null) {
                r.addHeader("Set-Cookie", cookieHdr);
            }
            sendResponse(out, r);
            return;
        }
        if ("POST".equals(info.method)) {
            String ct = headerOf(info, "content-type");
            String rel = headerOf(info, "x-lan-rel-path");
            Resp resp;
            if (!ct.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) {
                resp = saveRawUpload(in, info, rel);
            } else {
                resp = saveMultipartUpload(in, info, ct);
            }
            if (cookieHdr != null) {
                resp.addHeader("Set-Cookie", cookieHdr);
            }
            sendResponse(out, resp);
            return;
        }
        Resp page = Resp.html(200, WebPages.uploadPageHtml());
        if (cookieHdr != null) {
            page.addHeader("Set-Cookie", cookieHdr);
        }
        sendResponse(out, page);
    }

    private static String headerOf(ReqInfo info, String name) {
        String v = info.headers.get(name);
        return v == null ? "" : v;
    }

    private Resp saveRawUpload(InputStream in, ReqInfo info, String rawName) {
        if (info.contentLength > MAX_UPLOAD_BYTES) {
            return Resp.json(413, "{\"ok\":false,\"error\":\"文件超过 2 GB 上限\"}");
        }
        File dir = uploadDir;
        if (dir == null) {
            return Resp.json(404, "{\"ok\":false,\"error\":\"未开启上传\"}");
        }
        String rel = safeRelPath(rawName);
        if (rel == null || rel.isEmpty()) {
            rel = "unnamed";
        }
        String parentRel = "";
        int slash = rel.lastIndexOf('/');
        String fileName = rel;
        if (slash >= 0) {
            parentRel = rel.substring(0, slash);
            fileName = rel.substring(slash + 1);
        }
        File parent = parentRel.isEmpty() ? dir : new File(dir, parentRel);
        if (!parent.exists() && !parent.mkdirs()) {
            return Resp.json(500, "{\"ok\":false,\"error\":\"无法创建接收目录\"}");
        }
        if (!parent.isDirectory()) {
            return Resp.json(500, "{\"ok\":false,\"error\":\"无法创建接收目录\"}");
        }
        if (fileName == null || fileName.isEmpty()) {
            fileName = "unnamed";
        }
        long stamp = System.nanoTime();
        String tmpName = ".lanweb-upload-" + Long.toHexString(stamp ^ (long) (Math.random() * Long.MAX_VALUE)) + "-" + stamp + ".part";
        File tmp = uniquePath(parent, tmpName);
        FileOutputStream fos = null;
        long written = 0;
        boolean overflow = false;
        boolean writeError = false;
        boolean readError = false;
        try {
            fos = new FileOutputStream(tmp);
            InputStream body = bodyStream(in, info);
            byte[] buf = new byte[65536];
            int n;
            while ((n = body.read(buf)) != -1) {
                if (n == 0) {
                    continue;
                }
                if (written + n > MAX_UPLOAD_BYTES) {
                    overflow = true;
                    break;
                }
                try {
                    fos.write(buf, 0, n);
                } catch (IOException we) {
                    writeError = true;
                    break;
                }
                written += n;
            }
            if (!overflow && !writeError) {
                try {
                    fos.flush();
                } catch (IOException fe) {
                    writeError = true;
                }
            }
        } catch (IOException re) {
            readError = true;
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (IOException ignored) {
                }
            }
        }
        if (overflow) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return Resp.json(413, "{\"ok\":false,\"error\":\"文件超过 2 GB 上限\"}");
        }
        if (readError) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return Resp.json(400, "{\"ok\":false,\"error\":\"上传中断\"}");
        }
        if (writeError) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return Resp.json(500, "{\"ok\":false,\"error\":\"写入文件失败\"}");
        }
        File dest = uniquePath(parent, fileName);
        if (!tmp.renameTo(dest)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return Resp.json(500, "{\"ok\":false,\"error\":\"保存文件失败\"}");
        }
        log("ok", "收到 1 个上传文件：" + rel);
        return Resp.json(200, "{\"ok\":true,\"files\":[" + jsonString(rel) + "],\"errors\":[],\"bytes\":" + written + "}");
    }

    private Resp saveMultipartUpload(InputStream in, ReqInfo info, String ct) {
        byte[] body;
        try {
            body = readBounded(bodyStream(in, info), MAX_MULTIPART_BYTES);
        } catch (IOException e) {
            return Resp.json(200, "{\"ok\":false}");
        }
        File dir = uploadDir;
        if (dir == null) {
            return Resp.json(404, "{\"ok\":false,\"error\":\"未开启上传\"}");
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        List<String[]> files = multipartFiles(ct, body);
        List<String> saved = new ArrayList<String>();
        List<String> errors = new ArrayList<String>();
        for (String[] f : files) {
            String safe = safeName(f[0]);
            File target = uniquePath(dir, safe);
            FileOutputStream fos = null;
            boolean ok = false;
            try {
                fos = new FileOutputStream(target);
                fos.write(f[1].getBytes(StandardCharsets.ISO_8859_1));
                fos.flush();
                ok = true;
            } catch (IOException e) {
                ok = false;
            } finally {
                if (fos != null) {
                    try {
                        fos.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            if (ok) {
                saved.add(safe);
            } else {
                errors.add(safe);
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
        }
        if (!saved.isEmpty()) {
            log("ok", "收到 " + saved.size() + " 个上传文件");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":").append(errors.isEmpty() ? "true" : "false").append(",\"files\":[");
        appendStringArray(sb, saved);
        sb.append("],\"errors\":[");
        appendStringArray(sb, errors);
        sb.append("]}");
        return Resp.json(200, sb.toString());
    }

    private static byte[] readBounded(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (n == 0) {
                continue;
            }
            int take = (int) Math.min(n, limit - total);
            if (take > 0) {
                bos.write(buf, 0, take);
                total += take;
            }
            if (total >= limit) {
                break;
            }
        }
        return bos.toByteArray();
    }

    /** 返回 [filename, rawBytesAsIso8859String] 列表；与 Rust multipart_files 一致。 */
    private static List<String[]> multipartFiles(String contentType, byte[] body) {
        List<String[]> out = new ArrayList<String[]>();
        String boundary = "";
        for (String p : contentType.split(";")) {
            String t = p.trim();
            if (t.startsWith("boundary=")) {
                boundary = t.substring("boundary=".length()).trim();
                if (boundary.length() >= 2 && boundary.startsWith("\"") && boundary.endsWith("\"")) {
                    boundary = boundary.substring(1, boundary.length() - 1);
                }
                break;
            }
        }
        if (boundary.isEmpty() || body.length == 0) {
            return out;
        }
        String text = new String(body, StandardCharsets.ISO_8859_1);
        String sep = "--" + boundary;
        int pos = 0;
        while (true) {
            int start = text.indexOf(sep, pos);
            if (start < 0) {
                break;
            }
            int abs = start + sep.length();
            if (abs + 2 <= body.length && body[abs] == '-' && body[abs + 1] == '-') {
                break;
            }
            int partStart = abs + 2;
            int hdrEnd = text.indexOf("\r\n\r\n", partStart);
            if (hdrEnd < 0) {
                break;
            }
            String headers = new String(body, partStart, hdrEnd - partStart, StandardCharsets.UTF_8);
            int dataStart = hdrEnd + 4;
            int next = text.indexOf(sep, dataStart);
            if (next < 0) {
                break;
            }
            int dataEnd = next;
            if (dataEnd >= dataStart + 2) {
                dataEnd -= 2;
            } else {
                dataEnd = dataStart;
            }
            String name = null;
            for (String line : headers.split("\r?\n")) {
                if (line.toLowerCase(Locale.ROOT).contains("filename=")) {
                    int idx = line.indexOf("filename=");
                    if (idx >= 0) {
                        String v = line.substring(idx + "filename=".length()).trim();
                        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                            v = v.substring(1, v.length() - 1);
                        }
                        if (!v.isEmpty()) {
                            name = v;
                        }
                    }
                    break;
                }
            }
            if (name != null) {
                byte[] data = new byte[Math.max(0, dataEnd - dataStart)];
                System.arraycopy(body, dataStart, data, 0, data.length);
                out.add(new String[]{name, new String(data, StandardCharsets.ISO_8859_1)});
            }
            pos = next;
        }
        return out;
    }

    private static String safeName(String name) {
        if (name == null) {
            return "unnamed";
        }
        String base = name;
        int s = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (s >= 0) {
            base = name.substring(s + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '<' || c == '>' || c == ':' || c == '"' || c == '|' || c == '?' || c == '*') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String trimmed = sb.toString().trim();
        int a = 0;
        int b = trimmed.length();
        while (a < b && trimmed.charAt(a) == '.') {
            a++;
        }
        while (b > a && trimmed.charAt(b - 1) == '.') {
            b--;
        }
        trimmed = trimmed.substring(a, b);
        return trimmed.isEmpty() ? "unnamed" : trimmed;
    }

    private static String safeRelPath(String raw) {
        String normalized = percentDecodeUpload(raw == null ? "" : raw).replace('\\', '/');
        List<String> parts = new ArrayList<String>();
        for (String seg : normalized.split("/", -1)) {
            String t = seg.trim();
            if (t.isEmpty() || ".".equals(t) || "..".equals(t)) {
                continue;
            }
            String cleaned = safeName(t);
            if (!cleaned.isEmpty()) {
                parts.add(cleaned);
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static File uniquePath(File dir, String name) {
        File p = new File(dir, name);
        if (!p.exists()) {
            return p;
        }
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            p = new File(dir, stem + " (" + i + ")" + ext);
            if (!p.exists()) {
                return p;
            }
        }
        return p;
    }

    // ===================== 文件服务 =====================

    private static String mimeOf(File path) {
        String name = path.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (ext.equals("html") || ext.equals("htm")) return "text/html; charset=utf-8";
        if (ext.equals("css")) return "text/css; charset=utf-8";
        if (ext.equals("js") || ext.equals("mjs")) return "text/javascript; charset=utf-8";
        if (ext.equals("json")) return "application/json; charset=utf-8";
        if (ext.equals("svg")) return "image/svg+xml";
        if (ext.equals("png")) return "image/png";
        if (ext.equals("jpg") || ext.equals("jpeg")) return "image/jpeg";
        if (ext.equals("gif")) return "image/gif";
        if (ext.equals("webp")) return "image/webp";
        if (ext.equals("ico")) return "image/x-icon";
        if (ext.equals("bmp")) return "image/bmp";
        if (ext.equals("woff")) return "font/woff";
        if (ext.equals("woff2")) return "font/woff2";
        if (ext.equals("ttf")) return "font/ttf";
        if (ext.equals("otf")) return "font/otf";
        if (ext.equals("mp4")) return "video/mp4";
        if (ext.equals("webm")) return "video/webm";
        if (ext.equals("mp3")) return "audio/mpeg";
        if (ext.equals("wav")) return "audio/wav";
        if (ext.equals("pdf")) return "application/pdf";
        if (ext.equals("txt") || ext.equals("md")) return "text/plain; charset=utf-8";
        if (ext.equals("xml")) return "application/xml; charset=utf-8";
        if (ext.equals("wasm")) return "application/wasm";
        return "application/octet-stream";
    }

    private static boolean isTexty(String mime) {
        return mime.startsWith("text/") || mime.contains("json") || mime.contains("javascript")
                || mime.contains("svg") || mime.contains("xml");
    }

    private static String injectBeforeBodyEnd(String html, String snippet) {
        String lower = html.toLowerCase(Locale.ROOT);
        int pos = lower.lastIndexOf("</body>");
        if (pos >= 0) {
            return html.substring(0, pos) + snippet + html.substring(pos);
        }
        return html + snippet;
    }

    private static String injectLive(String html, boolean enabled) {
        if (!enabled || html.contains("lan-live")) {
            return html;
        }
        String snippet = "<script>/*lan-live*/if(window.EventSource){var s=new EventSource('/__live');s.onmessage=function(){location.reload();};}</script>";
        return injectBeforeBodyEnd(html, snippet);
    }

    private static String injectUpload(String html, boolean enabled) {
        if (!enabled || html.contains("lan-upload-fab")) {
            return html;
        }
        return injectBeforeBodyEnd(html, WebPages.uploadFab());
    }

    private static long[] parseRange(String value, long len) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        if (!v.startsWith("bytes=")) {
            return null;
        }
        String spec = v.substring("bytes=".length());
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String a = spec.substring(0, dash);
        String b = spec.substring(dash + 1);
        try {
            if (a.isEmpty()) {
                long n = Long.parseLong(b);
                if (n == 0) {
                    return null;
                }
                return new long[]{Math.max(0, len - n), len - 1};
            }
            long start = Long.parseLong(a);
            if (start < 0 || start >= len) {
                return null;
            }
            long end = b.isEmpty() ? len - 1 : Math.min(len - 1, Long.parseLong(b));
            if (end < start) {
                return null;
            }
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static byte[] gzipBytes(byte[] data) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(64, data.length / 3));
            GZIPOutputStream gz = new GZIPOutputStream(bos, 16384);
            gz.write(data);
            gz.finish();
            gz.close();
            return bos.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private Resp serveFile(File path, ReqInfo info) {
        if (!path.isFile()) {
            return Resp.error(404, "文件不存在");
        }
        long len = path.length();
        long secs = path.lastModified() / 1000L;
        String suffix = (live ? "l" : "") + (uploadDir != null ? "u" : "");
        String etag = "\"" + Long.toHexString(secs) + "-" + Long.toHexString(len) + suffix + "\"";
        if (info.ims != null) {
            for (String t : info.ims.split(",")) {
                if (t.trim().equals(etag)) {
                    return Resp.empty(304).addHeader("ETag", etag).addHeader("Cache-Control", "no-cache");
                }
            }
        }
        String mime = mimeOf(path);
        Resp base = Resp.file(200, mime, path, 0, len);
        base.addHeader("ETag", etag);
        base.addHeader("Accept-Ranges", "bytes");

        if (len > 0 && info.range != null) {
            long[] r = parseRange(info.range, len);
            if (r != null) {
                base.status = 206;
                base.offset = r[0];
                base.length = r[1] - r[0] + 1;
                base.addHeader("Content-Range", "bytes " + r[0] + "-" + r[1] + "/" + len);
                return base;
            }
        }

        if (mime.startsWith("text/html") && len < 12L * 1024 * 1024) {
            try {
                String text = new String(readAllBytes(path), StandardCharsets.UTF_8);
                byte[] data = injectUpload(injectLive(text, live), uploadDir != null).getBytes(StandardCharsets.UTF_8);
                if (info.gzip && data.length > 1024) {
                    byte[] gz = gzipBytes(data);
                    if (gz != null && gz.length > 0) {
                        data = gz;
                        base.addHeader("Content-Encoding", "gzip");
                        base.addHeader("Vary", "Accept-Encoding");
                    }
                }
                base.file = null;
                base.offset = 0;
                base.length = 0;
                base.bytes = data;
                return base;
            } catch (IOException ignored) {
                // 退回直接文件流
            }
        }

        if (info.gzip && isTexty(mime) && len < 8L * 1024 * 1024) {
            try {
                byte[] gz = gzipBytes(readAllBytes(path));
                if (gz != null && gz.length > 0) {
                    base.addHeader("Content-Encoding", "gzip");
                    base.addHeader("Vary", "Accept-Encoding");
                    base.file = null;
                    base.offset = 0;
                    base.length = 0;
                    base.bytes = gz;
                    return base;
                }
            } catch (IOException ignored) {
            }
        }
        return base;
    }

    // ===================== 路由 =====================

    private Resp dispatch(ReqInfo info) {
        String path = info.path == null ? "" : info.path;
        if ("/__api/info".equals(path)) {
            return Resp.json(200, apiInfo());
        }
        if ("/__api/list".equals(path)) {
            return apiList(info);
        }
        if (mounts.isEmpty()) {
            return Resp.error(404, "还没有配置站点");
        }
        if (mounts.size() > 1) {
            if (path.isEmpty() || "/".equals(path)) {
                List<WebPages.MountInfo> infos = new ArrayList<WebPages.MountInfo>();
                for (Mount m : mounts) {
                    infos.add(new WebPages.MountInfo(m.id, m.name, m.root.getPath()));
                }
                return Resp.html(200, WebPages.landingPage(infos, uploadDir != null));
            }
            if (path.startsWith("/")) {
                String rest = path.substring(1);
                int slash = rest.indexOf('/');
                String id = slash >= 0 ? rest.substring(0, slash) : rest;
                String tail = slash >= 0 ? rest.substring(slash + 1) : "";
                for (Mount m : mounts) {
                    if (m.id.equals(id)) {
                        if (tail.isEmpty() && !path.endsWith("/")) {
                            return Resp.empty(301).addHeader("Location", "/" + id + "/");
                        }
                        return serveMount(m, "/" + tail, info);
                    }
                }
            }
            return Resp.error(404, "页面不存在");
        }
        return serveMount(mounts.get(0), path, info);
    }

    private Resp serveMount(Mount m, String path, ReqInfo info) {
        String prefix = mounts.size() > 1 ? "/" + m.id : "";
        String rel = path == null ? "" : path;
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        if (m.entry != null) {
            if (rel.isEmpty()) {
                File file = new File(m.root, m.entry);
                if (file.isFile()) {
                    return serveFile(file, info);
                }
            }
            String decoded = percentDecode(rel);
            boolean allowed = decoded.equals(m.entry) || m.assets.contains(decoded);
            if (!allowed) {
                return Resp.error(404, "单页站点只开放页面本身和它引用的资源");
            }
        }
        File target = resolvePath(m.root, rel);
        if (target == null) {
            return Resp.error(403, "禁止访问该路径");
        }
        if (target.isDirectory()) {
            File index = new File(target, "index.html");
            if (index.isFile()) {
                return serveFile(index, info);
            }
            List<WebPages.Row> entries = new ArrayList<WebPages.Row>();
            File[] list = target.listFiles();
            if (list != null) {
                for (File e : list) {
                    String name = e.getName();
                    if (name.startsWith(".")) {
                        continue;
                    }
                    entries.add(new WebPages.Row(name, e.isDirectory(), e.isFile() ? e.length() : 0));
                }
            }
            Collections.sort(entries, new Comparator<WebPages.Row>() {
                @Override
                public int compare(WebPages.Row a, WebPages.Row b) {
                    if (a.dir != b.dir) {
                        return a.dir ? -1 : 1;
                    }
                    return a.name.compareTo(b.name);
                }
            });
            File canonRoot = canonical(m.root);
            File canonTarget = canonical(target);
            String rp = canonRoot.getPath();
            String tp = canonTarget.getPath();
            String relDisp = "";
            if (tp.startsWith(rp)) {
                relDisp = tp.substring(rp.length());
                while (relDisp.startsWith(File.separator)) {
                    relDisp = relDisp.substring(File.separator.length());
                }
                relDisp = relDisp.replace('\\', '/');
                if (".".equals(relDisp)) {
                    relDisp = "";
                }
            }
            return Resp.html(200, WebPages.dirListing(prefix, relDisp, entries, uploadDir != null));
        }
        if (target.isFile()) {
            return serveFile(target, info);
        }
        return Resp.error(404, "页面不存在");
    }

    // ===================== JSON 接口 =====================

    private static String jsonString(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static void appendStringArray(StringBuilder sb, List<String> arr) {
        for (int i = 0; i < arr.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(jsonString(arr.get(i)));
        }
    }

    private String sitesJson() {
        boolean multi = mounts.size() > 1;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < mounts.size(); i++) {
            Mount m = mounts.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":").append(jsonString(m.id))
                    .append(",\"name\":").append(jsonString(m.name))
                    .append(",\"kind\":").append(jsonString(m.entry != null ? "page" : "folder"))
                    .append(",\"url\":").append(jsonString(multi ? "/" + m.id + "/" : "/"))
                    .append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    private String apiInfo() {
        return "{\"ok\":true,\"app\":\"LanWebDeploy\",\"api\":1,\"platform\":\"" + PLATFORM
                + "\",\"version\":" + jsonString(API_VERSION)
                + ",\"readOnly\":" + readOnly
                + ",\"upload\":" + (uploadDir != null)
                + ",\"manage\":" + (uploadDir != null && !readOnly)
                + ",\"features\":[\"fs\",\"resume\",\"search\"]"
                + ",\"multi\":" + (mounts.size() > 1)
                + ",\"sites\":" + sitesJson() + "}";
    }

    private Resp apiList(ReqInfo info) {
        if (mounts.isEmpty()) {
            return Resp.json(404, "{\"ok\":false,\"error\":\"no_site\"}");
        }
        String raw = queryParam(info.query, "p");
        if (raw == null) {
            raw = "";
        }
        raw = trimSlash(raw);
        Mount mount;
        String rel;
        if (mounts.size() > 1) {
            if (raw.isEmpty()) {
                return Resp.json(200, "{\"ok\":true,\"kind\":\"root\",\"sites\":" + sitesJson() + "}");
            }
            int slash = raw.indexOf('/');
            String id = slash >= 0 ? raw.substring(0, slash) : raw;
            String tail = slash >= 0 ? raw.substring(slash + 1) : "";
            Mount found = null;
            for (Mount m : mounts) {
                if (m.id.equals(id)) {
                    found = m;
                    break;
                }
            }
            if (found == null) {
                return Resp.json(404, "{\"ok\":false,\"error\":\"no_site\"}");
            }
            mount = found;
            rel = trimSlash(tail);
        } else {
            mount = mounts.get(0);
            rel = raw;
        }
        String prefix = mounts.size() > 1 ? "/" + mount.id + "/" : "/";
        String parentJson;
        if (rel.isEmpty()) {
            parentJson = "null";
        } else {
            int cut = rel.lastIndexOf('/');
            parentJson = jsonString(cut >= 0 ? rel.substring(0, cut) : "");
        }
        String siteKind = mount.entry != null ? "page" : "folder";
        if (mount.entry != null) {
            File entryFile = new File(mount.root, mount.entry);
            long size = entryFile.isFile() ? entryFile.length() : 0;
            long mtime = entryFile.isFile() ? entryFile.lastModified() / 1000L : 0;
            StringBuilder sb = new StringBuilder();
            sb.append("{\"ok\":true,\"kind\":\"page\",\"site\":{\"id\":").append(jsonString(mount.id))
                    .append(",\"name\":").append(jsonString(mount.name))
                    .append(",\"kind\":\"page\"},\"path\":\"\",\"prefix\":").append(jsonString(prefix))
                    .append(",\"parent\":null,\"entries\":[{\"name\":").append(jsonString(mount.entry))
                    .append(",\"dir\":false,\"size\":").append(size)
                    .append(",\"mtime\":").append(mtime)
                    .append(",\"url\":").append(jsonString(prefix + percentEncodePath(mount.entry)))
                    .append("}]}");
            return Resp.json(200, sb.toString());
        }
        File target = resolvePath(mount.root, rel);
        if (target == null) {
            return Resp.json(403, "{\"ok\":false,\"error\":\"forbidden\"}");
        }
        List<String[]> rows = new ArrayList<String[]>();
        // row: [name, dir("1"/"0"), size, mtime, url]
        if (target.isFile()) {
            File meta = target;
            rows.add(new String[]{meta.getName(), "0", String.valueOf(meta.length()),
                    String.valueOf(meta.lastModified() / 1000L), prefix + percentEncodePath(rel)});
        } else if (target.isDirectory()) {
            File[] list = target.listFiles();
            if (list != null) {
                for (File e : list) {
                    String name = e.getName();
                    if (name.startsWith(".")) {
                        continue;
                    }
                    boolean isDir = e.isDirectory();
                    String relFile = rel.isEmpty() ? name : rel + "/" + name;
                    String url = prefix + percentEncodePath(relFile) + (isDir ? "/" : "");
                    rows.add(new String[]{name, isDir ? "1" : "0", String.valueOf(isDir ? 0 : e.length()),
                            String.valueOf(e.lastModified() / 1000L), url});
                }
            }
        }
        Collections.sort(rows, new Comparator<String[]>() {
            @Override
            public int compare(String[] a, String[] b) {
                int d = b[1].compareTo(a[1]);
                return d != 0 ? d : a[0].compareTo(b[0]);
            }
        });
        StringBuilder entries = new StringBuilder("[");
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            if (i > 0) {
                entries.append(',');
            }
            entries.append("{\"name\":").append(jsonString(r[0]))
                    .append(",\"dir\":").append("1".equals(r[1]))
                    .append(",\"size\":").append(r[2])
                    .append(",\"mtime\":").append(r[3])
                    .append(",\"url\":").append(jsonString(r[4]))
                    .append('}');
        }
        entries.append(']');
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true,\"kind\":\"dir\",\"site\":{\"id\":").append(jsonString(mount.id))
                .append(",\"name\":").append(jsonString(mount.name))
                .append(",\"kind\":").append(jsonString(siteKind)).append("},\"path\":").append(jsonString(rel))
                .append(",\"prefix\":").append(jsonString(prefix))
                    .append(",\"manage\":").append(uploadDir != null && !readOnly)
                    .append(",\"parent\":").append(parentJson)
                .append(",\"entries\":").append(entries).append('}');
        return Resp.json(200, sb.toString());
    }

    private static String trimSlash(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && s.charAt(a) == '/') {
            a++;
        }
        while (b > a && s.charAt(b - 1) == '/') {
            b--;
        }
        return s.substring(a, b);
    }

    // ===================== 可选文件管理（仅在允许上传且非只读时开放） =====================

    private Resp apiFs(ReqInfo info) {
        if (uploadDir == null || readOnly) {
            return Resp.json(403, "{\"ok\":false,\"error\":\"manage_disabled\"}");
        }
        String op = queryParam(info.query, "op");
        String raw = trimSlash(queryParam(info.query, "p") == null ? "" : queryParam(info.query, "p"));
        if (op == null) {
            return Resp.json(400, "{\"ok\":false,\"error\":\"op_required\"}");
        }
        Mount mount;
        String rel;
        if (mounts.isEmpty()) {
            return Resp.json(404, "{\"ok\":false,\"error\":\"no_site\"}");
        }
        if (mounts.size() > 1) {
            int slash = raw.indexOf('/');
            String id = slash >= 0 ? raw.substring(0, slash) : raw;
            String tail = slash >= 0 ? raw.substring(slash + 1) : "";
            Mount found = null;
            for (Mount m : mounts) {
                if (m.id.equals(id)) {
                    found = m;
                    break;
                }
            }
            if (found == null) {
                return Resp.json(404, "{\"ok\":false,\"error\":\"no_site\"}");
            }
            mount = found;
            rel = trimSlash(tail);
        } else {
            mount = mounts.get(0);
            rel = raw;
        }
        if (mount.entry != null) {
            return Resp.json(403, "{\"ok\":false,\"error\":\"page_site\"}");
        }
        String name = queryParam(info.query, "name");
        if ("delete".equals(op)) {
            File target = resolvePath(mount.root, rel);
            if (target == null || rel.isEmpty()) {
                return Resp.json(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            }
            if (!deleteTree(target)) {
                return Resp.json(500, "{\"ok\":false,\"error\":\"delete_failed\"}");
            }
            rev.incrementAndGet();
            log("ok", "已删除：" + rel);
            return Resp.json(200, "{\"ok\":true}");
        }
        if (!validFsName(name)) {
            return Resp.json(400, "{\"ok\":false,\"error\":\"bad_name\"}");
        }
        if ("mkdir".equals(op)) {
            File dir = resolvePath(mount.root, rel);
            if (dir == null || !dir.isDirectory()) {
                return Resp.json(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            }
            File target = new File(dir, name);
            if (target.exists()) {
                return Resp.json(409, "{\"ok\":false,\"error\":\"exists\"}");
            }
            if (!target.mkdirs()) {
                return Resp.json(500, "{\"ok\":false,\"error\":\"mkdir_failed\"}");
            }
            rev.incrementAndGet();
            log("ok", "新建文件夹：" + (rel.isEmpty() ? name : rel + "/" + name));
            return Resp.json(200, "{\"ok\":true}");
        }
        if ("rename".equals(op)) {
            File target = resolvePath(mount.root, rel);
            if (target == null || rel.isEmpty() || !target.exists()) {
                return Resp.json(404, "{\"ok\":false,\"error\":\"not_found\"}");
            }
            File parent = target.getParentFile();
            if (parent == null) {
                return Resp.json(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            }
            File dest = new File(parent, name);
            if (dest.exists()) {
                return Resp.json(409, "{\"ok\":false,\"error\":\"exists\"}");
            }
            if (!target.renameTo(dest)) {
                return Resp.json(500, "{\"ok\":false,\"error\":\"rename_failed\"}");
            }
            rev.incrementAndGet();
            log("ok", "已重命名：" + rel + " → " + name);
            return Resp.json(200, "{\"ok\":true}");
        }
        return Resp.json(400, "{\"ok\":false,\"error\":\"bad_op\"}");
    }

    private static boolean validFsName(String name) {
        if (name == null) {
            return false;
        }
        String n = name.trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..") || n.startsWith(".")) {
            return false;
        }
        return n.indexOf('/') < 0 && n.indexOf('\\') < 0 && n.indexOf('\0') < 0
                && n.indexOf(':') < 0 && n.indexOf('*') < 0 && n.indexOf('?') < 0
                && n.indexOf('"') < 0 && n.indexOf('<') < 0 && n.indexOf('>') < 0 && n.indexOf('|') < 0;
    }

    // ===================== 文件监听（轮询兜底 / 宿主 FileObserver 通知） =====================

    /** 安卓宿主通过 FileObserver 检测到站点目录变化后调用：通知 SSE 页面刷新。 */
    public void notifyTreeChanged() {
        if (!running) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastExternalNotify < 250) {
            return;
        }
        lastExternalNotify = now;
        rev.incrementAndGet();
        log("info", "检测到文件变化，已通知页面刷新");
    }

    private void watchLoop() {
        String lastSig = treeSignature();
        long lastNotify = 0;
        while (running) {
            try {
                Thread.sleep(700);
            } catch (InterruptedException e) {
                break;
            }
            if (!running) {
                break;
            }
            String sig = treeSignature();
            if (!sig.equals(lastSig)) {
                lastSig = sig;
                long now = System.currentTimeMillis();
                if (now - lastNotify > 400) {
                    lastNotify = now;
                    rev.incrementAndGet();
                    log("info", "检测到文件变化，已通知页面刷新");
                }
            }
        }
    }

    private String treeSignature() {
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new HashSet<String>();
        int[] budget = new int[]{3000};
        List<Mount> ms = mounts;
        for (Mount m : ms) {
            String key = canonical(m.root).getPath();
            if (!seen.add(key)) {
                continue;
            }
            walkSignature(m.root, 0, sb, budget);
            if (budget[0] <= 0) {
                break;
            }
        }
        return sb.toString();
    }

    private static void walkSignature(File dir, int depth, StringBuilder sb, int[] budget) {
        if (depth > 8 || budget[0] <= 0) {
            return;
        }
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        List<File> files = new ArrayList<File>();
        for (File f : list) {
            if (f.getName().startsWith(".")) {
                continue;
            }
            files.add(f);
        }
        Collections.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File f : files) {
            if (budget[0] <= 0) {
                return;
            }
            budget[0]--;
            sb.append(f.getPath()).append('|').append(f.lastModified()).append('|').append(f.isDirectory() ? -1 : f.length()).append('\n');
            if (f.isDirectory()) {
                walkSignature(f, depth + 1, sb, budget);
            }
        }
    }
}