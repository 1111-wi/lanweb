package cn.lanweb.server;


import cn.lanweb.app.R;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import cn.lanweb.server.core.LanServerEngine;

/**
 * 安卓服务端全局控制器：配置、HTTP 内核生命周期、口令、mDNS、前台服务通知、
 * 唤醒锁、访问记录导出。服务由 {@link ServerService} 保活。
 */
public final class ServerController {
    public static final String VERSION_NAME = "2.0.0";
    public static final String CHANNEL_ID = "lanweb_server";
    public static final int NOTIF_ID = 0x4C57;

    private static final String PREFS = "lanweb_server_state";
    private static final String K_CONFIG = "config";
    private static final String K_RUNNING = "running";
    private static final String MDNS_SERVICE_NAME = "局域网文件服务";

    public interface Listener {
        void onServerChanged();
    }

    private static ServerController INSTANCE;

    public static synchronized ServerController get(Context c) {
        if (INSTANCE == null) {
            INSTANCE = new ServerController(c.getApplicationContext());
        }
        return INSTANCE;
    }

    private final Context app;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LanServerEngine engine = new LanServerEngine();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private final SecureRandom rnd = new SecureRandom();

    private ServerConfig config;
    private List<Net.Addr> addrs = new ArrayList<Net.Addr>();
    private boolean desiredRunning;
    private String status = "就绪";
    private String authPin = "";
    private long authExpiresAt;
    private String authLabel = "仅本次";
    private int activePort;
    private boolean mdnsOk;
    private String mdnsName = "";
    private NsdManager nsd;
    private NsdManager.RegistrationListener nsdListener;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;
    private SiteWatcher watcher;

    private ServerController(Context context) {
        app = context;
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        refreshNetworkInternal();
        String saved = prefs.getString(K_CONFIG, null);
        if (saved == null) {
            config = Storage.defaultConfig(app);
            saveConfig();
        } else {
            config = ServerConfig.fromJson(saved);
            if (config.port <= 0 || config.port > 65535) {
                config.port = ServerConfig.DEFAULT_PORT;
            }
            if (config.inbox == null || config.inbox.trim().isEmpty()) {
                config.inbox = Storage.inboxDir(Storage.workspace(app)).getAbsolutePath();
            }
            migrateWorkspaceIfNeeded();
        }
        activePort = config.port;
        desiredRunning = prefs.getBoolean(K_RUNNING, false);
        authLabel = ttlLabel(config.authTtl);
        engine.log("ok", "后端已就绪 · Android 服务端 v" + VERSION_NAME);
        if (!Net.hasLan(addrs)) {
            engine.log("warn", "未检测到局域网 IP，请确认已连接 Wi-Fi 或热点");
        }
    }

    // ===================== 配置与存储 =====================

    private void saveConfig() {
        prefs.edit().putString(K_CONFIG, config.toJson()).apply();
    }

    private void migrateWorkspaceIfNeeded() {
        if (!Storage.canWriteShared(app)) {
            return;
        }
        File oldRoot = Storage.fallbackRoot(app);
        String oldPrefix = oldRoot.getAbsolutePath();
        boolean needs = false;
        for (ServerConfig.Site s : config.sites) {
            if (s.path != null && s.path.startsWith(oldPrefix)) {
                needs = true;
                break;
            }
        }
        if (!needs && config.inbox != null && config.inbox.startsWith(oldPrefix)) {
            needs = true;
        }
        for (String r : config.recent) {
            if (r != null && r.startsWith(oldPrefix)) {
                needs = true;
            }
        }
        if (!needs) {
            return;
        }
        File newRoot = Storage.sharedRoot();
        if (!Storage.prepareWorkspace(newRoot)) {
            return;
        }
        String newPrefix = newRoot.getAbsolutePath();
        for (ServerConfig.Site s : config.sites) {
            if (s.path != null && s.path.startsWith(oldPrefix)) {
                s.path = newPrefix + s.path.substring(oldPrefix.length());
            }
        }
        if (config.inbox != null && config.inbox.startsWith(oldPrefix)) {
            config.inbox = newPrefix + config.inbox.substring(oldPrefix.length());
        }
        for (int i = 0; i < config.recent.size(); i++) {
            String r = config.recent.get(i);
            if (r != null && r.startsWith(oldPrefix)) {
                config.recent.set(i, newPrefix + r.substring(oldPrefix.length()));
            }
        }
        saveConfig();
        engine.log("ok", "工作目录已迁移到共享存储：" + newPrefix);
    }

    public synchronized ServerConfig getConfig() {
        return config.copy();
    }

    public synchronized List<Net.Addr> getAddrs() {
        return new ArrayList<Net.Addr>(addrs);
    }

    private void refreshNetworkInternal() {
        addrs = Net.list();
    }

    public synchronized void refreshNetwork() {
        boolean before = Net.hasLan(addrs);
        String oldIp = currentIp();
        refreshNetworkInternal();
        String newIp = currentIp();
        boolean after = Net.hasLan(addrs);
        if (!before && after) {
            engine.log("ok", "已检测到局域网 IP：" + newIp);
        } else if (before && !newIp.equals(oldIp)) {
            engine.log("info", "网络地址已变化：" + oldIp + " → " + newIp);
        }
        notifyListeners();
    }

    public synchronized String currentIp() {
        return Net.pick(addrs, config.ip);
    }

    public synchronized String currentIpLabel() {
        return Net.labelOf(addrs, currentIp());
    }

    public synchronized String baseUrl() {
        int p = engine.isRunning() ? engine.getPort() : config.port;
        return "http://" + currentIp() + ":" + p + "/";
    }

    public synchronized String accessUrl() {
        String base = baseUrl();
        if (engine.isRunning() && config.auth && authAliveInternal() && !authPin.isEmpty()) {
            return base + "?k=" + authPin;
        }
        return base;
    }

    public synchronized boolean isRunning() {
        return engine.isRunning();
    }

    public synchronized boolean isDesiredRunning() {
        return desiredRunning;
    }

    public synchronized int getPort() {
        return engine.isRunning() ? engine.getPort() : config.port;
    }

    public synchronized String getStatus() {
        return status;
    }

    public synchronized String getAuthPin() {
        return authPin;
    }

    public synchronized String getAuthLabel() {
        return authLabel;
    }

    public synchronized long getAuthExpiresAt() {
        return authExpiresAt;
    }

    /** 用户授予「所有文件访问权限」后调用：把应用专属目录里的默认工作区迁移到共享存储。 */
    public synchronized void onStoragePermissionChanged() {
        if (!Storage.canWriteShared(app)) {
            return;
        }
        String before = config.toJson();
        migrateWorkspaceIfNeeded();
        String after = config.toJson();
        if (!before.equals(after)) {
            notifyListeners();
            if (engine.isRunning() || desiredRunning) {
                ServerService.requestRestart(app);
            }
        }
    }

    public synchronized String setInbox(String path) {
        if (path == null || path.trim().isEmpty()) {
            status = "路径不存在";
            return status;
        }
        File f = new File(path.trim());
        if (!f.exists() || !f.isDirectory()) {
            status = "请选择文件夹";
            return status;
        }
        config.inbox = f.getAbsolutePath();
        status = "接收目录已更新";
        engine.log("info", "接收目录已改为：" + config.inbox);
        applyAndMaybeRestart(true);
        return status;
    }

    public synchronized int getAuthTtl() {
        return config.authTtl;
    }

    private boolean authAliveInternal() {
        return !authPin.isEmpty() && (authExpiresAt <= 0 || System.currentTimeMillis() < authExpiresAt);
    }

    public synchronized boolean isAuthAlive() {
        return engine.isRunning() && config.auth && authAliveInternal();
    }

    public synchronized boolean isMdnsOk() {
        return mdnsOk;
    }

    public synchronized String getMdnsName() {
        return mdnsName;
    }

    // ===================== 口令 =====================

    private String randomPin() {
        return String.format(Locale.US, "%06d", rnd.nextInt(1000000));
    }

    public static String ttlLabel(int ttl) {
        if (ttl == 1) {
            return "1 小时";
        }
        if (ttl == 2) {
            return "今天";
        }
        return "仅本次";
    }

    private static long ttlExpiry(int ttl) {
        long now = System.currentTimeMillis();
        if (ttl == 1) {
            return now + 3600000L;
        }
        if (ttl == 2) {
            Calendar cal = Calendar.getInstance();
            Calendar target = (Calendar) cal.clone();
            target.set(Calendar.HOUR_OF_DAY, 23);
            target.set(Calendar.MINUTE, 59);
            target.set(Calendar.SECOND, 59);
            target.set(Calendar.MILLISECOND, 999);
            long delta = target.getTimeInMillis() - now + 1;
            return now + Math.max(60000L, delta);
        }
        return 0L;
    }

    // ===================== 启停与重载 =====================

    private LanServerEngine.Options buildOptions() {
        LanServerEngine.Options o = new LanServerEngine.Options();
        for (ServerConfig.Site s : config.sites) {
            o.sites.add(new LanServerEngine.SiteSpec(s.name, s.path));
        }
        o.readOnly = config.readOnly;
        o.live = config.live;
        o.upload = config.upload;
        o.inbox = config.inbox;
        o.externalWatch = true;
        if (config.auth) {
            o.authPin = authPin;
            o.authExpiresAt = authExpiresAt;
            o.authLabel = authLabel;
        } else {
            o.authPin = "";
            o.authExpiresAt = 0;
            o.authLabel = ttlLabel(config.authTtl);
        }
        return o;
    }

    public synchronized boolean doStart() {
        refreshNetworkInternal();
        boolean any = false;
        for (ServerConfig.Site s : config.sites) {
            if (s.path != null && new File(s.path).exists()) {
                any = true;
                break;
            }
        }
        if (!any) {
            status = "请先添加要发布的网页";
            engine.log("error", "请先添加要发布的网页");
            desiredRunning = false;
            prefs.edit().putBoolean(K_RUNNING, false).apply();
            notifyListeners();
            return false;
        }
        if (engine.isRunning()) {
            stopWatcher();
            unregisterMdns();
            releaseLocks();
            engine.stop();
        }
        if (config.auth) {
            if (authPin == null || authPin.isEmpty()) {
                authPin = randomPin();
            }
            authLabel = ttlLabel(config.authTtl);
            authExpiresAt = ttlExpiry(config.authTtl);
        }
        int chosen = engine.start(buildOptions(), config.port);
        if (chosen < 0) {
            status = "启动失败：端口被占用";
            desiredRunning = false;
            prefs.edit().putBoolean(K_RUNNING, false).apply();
            notifyListeners();
            return false;
        }
        if (chosen != config.port) {
            config.port = chosen;
            saveConfig();
        }
        activePort = chosen;
        status = "服务已启动";
        desiredRunning = true;
        prefs.edit().putBoolean(K_RUNNING, true).apply();
        acquireLocks();
        if (config.live) {
            startWatcher();
        }
        engine.log("ok", "服务已启动 · http://" + currentIp() + ":" + chosen + "/");
        if (config.live) {
            engine.log("info", "目录热刷新使用 FileObserver 文件监听（不再轮询扫描目录）");
        }
        if (config.auth) {
            engine.log("warn", "已开启访问口令：" + authPin);
        }
        registerMdnsDelayed(chosen);
        notifyListeners();
        return true;
    }

    public synchronized void doStop() {
        stopWatcher();
        unregisterMdns();
        releaseLocks();
        boolean was = engine.isRunning();
        engine.stop();
        activePort = config.port;
        desiredRunning = false;
        prefs.edit().putBoolean(K_RUNNING, false).apply();
        if (was) {
            status = "服务已停止";
        }
        notifyListeners();
    }

    /** 服务设置变化后由前台服务调用：运行中则重启，未运行则保持停止。 */
    public synchronized boolean restartIfRunning() {
        if (!engine.isRunning()) {
            return false;
        }
        stopWatcher();
        unregisterMdns();
        releaseLocks();
        engine.stop();
        return doStart();
    }

    /** FileObserver 递归监听站点目录；变更后通知引擎刷新 SSE。 */
    private void startWatcher() {
        stopWatcher();
        List<File> roots = new ArrayList<File>();
        for (ServerConfig.Site s : config.sites) {
            if (s.path != null && !s.path.trim().isEmpty()) {
                File f = new File(s.path);
                if (f.exists()) {
                    roots.add(f);
                }
            }
        }
        if (roots.isEmpty()) {
            return;
        }
        watcher = new SiteWatcher(roots, new SiteWatcher.Callback() {
            @Override
            public void onChanged() {
                engine.notifyTreeChanged();
            }
        });
        watcher.start();
    }

    private void stopWatcher() {
        if (watcher != null) {
            watcher.stop();
            watcher = null;
        }
    }

    private void applyAndMaybeRestart(boolean restartIfRunning) {
        saveConfig();
        notifyListeners();
        if (restartIfRunning && (engine.isRunning() || desiredRunning)) {
            ServerService.requestRestart(app);
        }
    }

    public synchronized boolean updatePort(int port) {
        if (port <= 0 || port > 65535) {
            return false;
        }
        if (config.port == port) {
            return true;
        }
        config.port = port;
        engine.log("info", "端口已改为 " + port);
        applyAndMaybeRestart(true);
        return true;
    }

    public synchronized void selectIp(String ip) {
        config.ip = ip == null ? "" : ip;
        saveConfig();
        engine.log("info", "访问 IP 已切换为 " + currentIp());
        notifyListeners();
        if (engine.isRunning()) {
            ServerService.requestRefresh(app);
        }
    }

    public synchronized void setToggle(String key, boolean on) {
        if ("read_only".equals(key)) {
            config.readOnly = on;
        } else if ("live".equals(key)) {
            config.live = on;
        } else if ("upload".equals(key)) {
            config.upload = on;
        } else if ("auth".equals(key)) {
            config.auth = on;
            if (on && (authPin == null || authPin.isEmpty())) {
                authPin = randomPin();
            }
        }
        applyAndMaybeRestart(true);
    }

    public synchronized void setAuthTtl(int ttl) {
        int t = Math.max(0, Math.min(2, ttl));
        config.authTtl = t;
        authLabel = ttlLabel(t);
        engine.log("info", "访问口令有效期：" + authLabel);
        applyAndMaybeRestart(true);
    }

    public synchronized void regenPin() {
        authPin = randomPin();
        authLabel = ttlLabel(config.authTtl);
        authExpiresAt = ttlExpiry(config.authTtl);
        if (engine.isRunning() && config.auth) {
            engine.updateAuth(authPin, authExpiresAt, authLabel);
            ServerService.requestRefresh(app);
        }
        engine.log("warn", "已重新生成访问口令：" + authPin);
        status = "已重新生成口令";
        saveConfig();
        notifyListeners();
    }

    public synchronized String addSite(String path) {
        if (path == null || path.trim().isEmpty()) {
            status = "路径不存在";
            return status;
        }
        File f = new File(path.trim());
        if (!f.exists()) {
            status = "路径不存在";
            engine.log("error", "路径不存在");
            notifyListeners();
            return status;
        }
        String abs = f.getAbsolutePath();
        for (ServerConfig.Site s : config.sites) {
            if (abs.equals(s.path)) {
                status = "该站点已在列表中";
                notifyListeners();
                return status;
            }
        }
        if (config.sites.size() >= ServerConfig.MAX_SITES) {
            status = "最多 8 个站点";
            notifyListeners();
            return status;
        }
        String name = f.getName();
        if (name == null || name.isEmpty()) {
            name = "未命名站点";
        } else if (!f.isDirectory()) {
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                name = name.substring(0, dot);
            }
        }
        config.sites.add(new ServerConfig.Site(name, abs));
        config.recent.remove(abs);
        config.recent.add(0, abs);
        while (config.recent.size() > 5) {
            config.recent.remove(config.recent.size() - 1);
        }
        status = "站点已添加";
        engine.log("ok", "已添加站点：" + abs);
        applyAndMaybeRestart(true);
        return status;
    }

    public synchronized void removeSite(int index) {
        if (index < 0 || index >= config.sites.size()) {
            return;
        }
        ServerConfig.Site removed = config.sites.remove(index);
        status = "已移除站点";
        engine.log("info", "已移除站点：" + (removed.name == null ? removed.path : removed.name));
        applyAndMaybeRestart(true);
    }

    public synchronized void clearLogs() {
        engine.clearLogs();
        notifyListeners();
    }

    public synchronized void clearStats() {
        engine.clearStats();
        notifyListeners();
    }

    // ===================== 分享 HTML 导入为站点 / 日志导出 =====================

    /** 系统分享进来的 HTML：复制到工作区「站点/分享导入」并添加为单页站点。 */
    public synchronized String addSharedHtml(Uri uri, String suggestedName) {
        if (uri == null) {
            return "没有收到文件";
        }
        String name = suggestedName;
        try {
            android.database.Cursor c = app.getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        String dn = c.getString(0);
                        if (dn != null && !dn.trim().isEmpty()) {
                            name = dn;
                        }
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.trim().isEmpty()) {
            name = "分享页面.html";
        }
        name = new File(name).getName().replaceAll("[\\\\/:*?\"<>|]", "_");
        String lower = name.toLowerCase(Locale.US);
        if (!lower.endsWith(".html") && !lower.endsWith(".htm")) {
            return "只能分享 HTML 文件";
        }
        if (config.sites.size() >= ServerConfig.MAX_SITES) {
            return "最多 8 个站点";
        }
        File root = Storage.workspace(app);
        File dir = new File(Storage.sitesDir(root), "分享导入");
        if (!dir.exists() && !dir.mkdirs()) {
            return "无法创建导入目录";
        }
        File out = new File(dir, name);
        if (out.exists()) {
            String base = lower.endsWith(".html") ? name.substring(0, name.length() - 5)
                    : name.substring(0, name.length() - 4);
            String ext = lower.endsWith(".html") ? ".html" : ".htm";
            int n = 2;
            while (out.exists()) {
                out = new File(dir, base + " (" + n + ")" + ext);
                n++;
            }
        }
        java.io.InputStream in = null;
        FileOutputStream fos = null;
        try {
            in = app.getContentResolver().openInputStream(uri);
            if (in == null) {
                return "无法读取分享的文件";
            }
            fos = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 50L * 1024L * 1024L) {
                    return "HTML 文件过大（上限 50 MB）";
                }
                fos.write(buf, 0, n);
            }
            fos.flush();
        } catch (Throwable e) {
            return "导入失败：" + e.getMessage();
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (fos != null) fos.close();
            } catch (Exception ignored) {
            }
        }
        engine.log("ok", "收到分享的 HTML：" + out.getName());
        return addSite(out.getAbsolutePath());
    }

    private String saveExport(String name, String mime, byte[] data, String shownKind) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/局域网文件服务");
                Uri uri = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    OutputStream os = app.getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(data);
                        os.flush();
                        os.close();
                        return "下载/局域网文件服务/" + name;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "局域网文件服务");
        File out = new File(dir, name);
        try {
            if ((dir.exists() || dir.mkdirs()) && writeFile(out, data)) {
                return out.getAbsolutePath();
            }
        } catch (Throwable ignored) {
        }
        File base = app.getExternalFilesDir(null);
        File fallbackDir = new File(base == null ? app.getFilesDir() : base, "导出");
        File fallback = new File(fallbackDir, name);
        try {
            if ((fallbackDir.exists() || fallbackDir.mkdirs()) && writeFile(fallback, data)) {
                return fallback.getAbsolutePath();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 导出运行日志为 UTF-8 文本，便于真机排查问题。 */
    public synchronized String exportLogsText() {
        List<LanServerEngine.LogEntry> logs = engine.getLogs();
        StringBuilder sb = new StringBuilder();
        sb.append("局域网文件服务 · Android 服务端 v").append(VERSION_NAME).append(" 运行日志\r\n");
        sb.append("导出时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()))
                .append("\r\n\r\n");
        for (LanServerEngine.LogEntry e : logs) {
            if (e == null) {
                continue;
            }
            sb.append('[').append(e.time == null ? "--:--:--" : e.time).append("] [")
                    .append(e.level == null ? "info" : e.level).append("] ")
                    .append(e.msg == null ? "" : e.msg).append("\r\n");
        }
        byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "运行日志-" + stamp + ".txt";
        String saved = saveExport(name, "text/plain", data, "运行日志");
        if (saved != null) {
            engine.log("ok", "运行日志已导出：" + saved);
        }
        return saved;
    }

    // ===================== 访问记录导出 =====================

    private static String csvCell(String s) {
        if (s == null) {
            return "";
        }
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    public synchronized String exportCsv() {
        List<LanServerEngine.DeviceEntry> devices = engine.getDevices();
        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append("IP,请求次数,最近访问,客户端\r\n");
        for (LanServerEngine.DeviceEntry d : devices) {
            sb.append(csvCell(d.ip)).append(',').append(d.count).append(',')
                    .append(csvCell(d.last)).append(',').append(csvCell(d.agent)).append("\r\n");
        }
        byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "访问记录-" + stamp + ".csv";
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/局域网文件服务");
                Uri uri = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    OutputStream os = app.getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(data);
                        os.flush();
                        os.close();
                        String shown = "下载/局域网文件服务/" + name;
                        engine.log("ok", "访问记录已导出：" + shown);
                        return shown;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "局域网文件服务");
        File out = new File(dir, name);
        try {
            if ((dir.exists() || dir.mkdirs()) && writeFile(out, data)) {
                String shown = out.getAbsolutePath();
                engine.log("ok", "访问记录已导出：" + shown);
                return shown;
            }
        } catch (Throwable ignored) {
        }
        File base = app.getExternalFilesDir(null);
        File fallbackDir = new File(base == null ? app.getFilesDir() : base, "导出");
        File fallback = new File(fallbackDir, name);
        try {
            if ((fallbackDir.exists() || fallbackDir.mkdirs()) && writeFile(fallback, data)) {
                String shown = fallback.getAbsolutePath();
                engine.log("ok", "访问记录已导出：" + shown);
                return shown;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean writeFile(File f, byte[] data) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f);
            fos.write(data);
            fos.flush();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ===================== mDNS =====================

    private void registerMdnsDelayed(final int port) {
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!engine.isRunning() || engine.getPort() != port) {
                    return;
                }
                registerMdnsNow(port);
            }
        }, 300);
    }

    private void registerMdnsNow(int port) {
        NsdManager manager;
        try {
            manager = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
        } catch (Throwable t) {
            manager = null;
        }
        if (manager == null) {
            engine.log("warn", "mDNS 不可用，仍可通过 IP 地址访问");
            return;
        }
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(MDNS_SERVICE_NAME);
        info.setServiceType("_http._tcp.");
        info.setPort(port);
        final NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo serviceInfo) {
                synchronized (ServerController.this) {
                    if (nsdListener != this) {
                        return;
                    }
                    mdnsOk = true;
                    mdnsName = serviceInfo == null ? MDNS_SERVICE_NAME : serviceInfo.getServiceName();
                }
                engine.log("ok", "mDNS 已广播：" + getMdnsName() + " · _http._tcp");
                notifyListeners();
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                synchronized (ServerController.this) {
                    if (nsdListener != this) {
                        return;
                    }
                    mdnsOk = false;
                    mdnsName = "";
                }
                engine.log("warn", "mDNS 广播失败（错误码 " + errorCode + "）");
                notifyListeners();
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo serviceInfo) {
            }

            @Override
            public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
            }
        };
        synchronized (this) {
            nsd = manager;
            nsdListener = listener;
            mdnsOk = false;
            mdnsName = "";
        }
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Throwable t) {
            synchronized (this) {
                if (nsdListener == listener) {
                    nsdListener = null;
                    nsd = null;
                }
            }
            engine.log("warn", "mDNS 广播失败：" + t.getClass().getSimpleName());
        }
    }

    private synchronized void unregisterMdns() {
        NsdManager manager = nsd;
        NsdManager.RegistrationListener listener = nsdListener;
        nsd = null;
        nsdListener = null;
        mdnsOk = false;
        mdnsName = "";
        if (manager != null && listener != null) {
            try {
                manager.unregisterService(listener);
            } catch (Throwable ignored) {
            }
        }
    }

    // ===================== 唤醒锁 =====================

    private void acquireLocks() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lanweb:server");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire();
            }
        } catch (Throwable ignored) {
        }
        try {
            WifiManager wm = (WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                if (wifiLock == null) {
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lanweb:server:wifi");
                    wifiLock.setReferenceCounted(false);
                }
                if (!wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
                if (multicastLock == null) {
                    multicastLock = wm.createMulticastLock("lanweb:mdns");
                    multicastLock.setReferenceCounted(false);
                }
                if (!multicastLock.isHeld()) {
                    multicastLock.acquire();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    // ===================== 内核数据与通知 =====================

    public LanServerEngine engine() {
        return engine;
    }

    public synchronized long getHits() {
        return engine.getHits();
    }

    public synchronized long getUptime() {
        return engine.getUptimeSeconds();
    }

    public String notificationText() {
        if (!engine.isRunning()) {
            return "正在启动…";
        }
        String base = baseUrl();
        int p = engine.getPort();
        return "运行中 · " + base + " · 端口 " + p + (config.auth ? " · 已开启访问口令" : "");
    }

    public static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "局域网文件服务",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("服务运行状态与停止按钮");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    // ===================== 监听 =====================

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) {
            listeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void notifyListeners() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatchListeners();
        } else {
            main.post(new Runnable() {
                @Override
                public void run() {
                    dispatchListeners();
                }
            });
        }
    }

    private void dispatchListeners() {
        for (Listener l : listeners) {
            try {
                l.onServerChanged();
            } catch (Throwable ignored) {
            }
        }
    }
}
