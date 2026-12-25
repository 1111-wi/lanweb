package cn.lanweb.mobile;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 扫描同一局域网里运行「局域网文件服务」的电脑。
 *
 * <p>优先走 mDNS：电脑端启动服务后会广播 _http._tcp，能直接拿到实际 IP 和端口，
 * 不依赖默认端口，也不需要对整个网段逐个试探。mDNS 被路由器屏蔽或系统不支持时，
 * 再退回最近连接、端口范围和 /24 网段扫描。</p>
 */
public class LanScan {
    public static class Server {
        public final Cfg cfg;
        public final String version;
        public final boolean needPin;
        public final long rttMs;
        public final String via;

        Server(Cfg cfg, String version, boolean needPin) {
            this(cfg, version, needPin, 0, "");
        }

        Server(Cfg cfg, String version, boolean needPin, long rttMs, String via) {
            this.cfg = cfg;
            this.version = version == null ? "" : version;
            this.needPin = needPin;
            this.rttMs = rttMs;
            this.via = via == null ? "" : via;
        }
    }

    public interface Callback {
        void onDone(List<Server> servers);
    }

    /** 扫描阶段进度提示（主线程回调） */
    public interface Progress {
        void onProgress(String text);
    }

    private static final String SCAN_PREF = "lanweb_scan";
    private static final String KEY_LAST = "last_results";

    private static final int PROBE_CONNECT_MS = 1100;
    private static final int PROBE_READ_MS = 1400;
    private static final int SWEEP_THREADS = 64;
    private static final long SWEEP_TIMEOUT_MS = 6500;
    private static final long MDNS_TIMEOUT_MS = 2600;
    private static final long MDNS_RESOLVE_MS = 1800;
    private static final int PORT_RANGE_START = 8897;
    private static final int PORT_RANGE_END = 8917;

    public static void scan(Context context, Callback cb) {
        scanWithProgress(context, null, cb);
    }

    public static void scanWithProgress(Context context, Progress progress, Callback cb) {
        final Context app = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            List<Server> found;
            try {
                found = scanNow(app, progress == null ? null : text -> main.post(() -> progress.onProgress(text)));
            } catch (Throwable t) {
                found = new ArrayList<>();
            }
            final List<Server> out = found;
            saveCache(app, out);
            main.post(() -> cb.onDone(out));
        }, "lanweb-scan").start();
    }

    /** 保存最近一次扫描结果，应用重启后仍可查看 / 快速连接 */
    public static void saveCache(Context c, List<Server> servers) {
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            if (servers != null) {
                for (Server s : servers) {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("host", s.cfg.host);
                    o.put("port", s.cfg.port);
                    o.put("label", s.cfg.label);
                    o.put("platform", s.cfg.platform);
                    o.put("version", s.version);
                    o.put("needPin", s.needPin);
                    o.put("rtt", s.rttMs);
                    o.put("via", s.via);
                    arr.put(o);
                }
            }
            c.getSharedPreferences(SCAN_PREF, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST, arr.toString())
                    .putLong("time", System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static List<Server> loadCache(Context c) {
        List<Server> out = new ArrayList<>();
        try {
            String raw = c.getSharedPreferences(SCAN_PREF, Context.MODE_PRIVATE).getString(KEY_LAST, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String host = o.optString("host", "");
                if (!validHost(host)) {
                    continue;
                }
                int port = o.optInt("port", Cfg.DEFAULT_PORT);
                String platform = o.optString("platform", "");
                Cfg cfg = new Cfg(host, port, "", o.optString("label", Cfg.labelFor(host, platform)), platform);
                out.add(new Server(cfg, o.optString("version", ""), o.optBoolean("needPin", false),
                        o.optLong("rtt", 0), o.optString("via", "")));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static List<Server> scanNow(Context c, Progress progress) {
        List<Cfg> recent = Recent.load(c);
        List<String> prefixes = localPrefixes(c);
        Map<String, Server> found = new LinkedHashMap<>();

        if (progress != null) {
            progress.onProgress("第 1/4 步：正在通过 mDNS 发现服务端…");
        }
        // 1) mDNS 是首选：能拿到电脑实际使用的端口（包括 8897 被占用后顺延的端口）。
        boolean mdnsFound = scanMdns(c, found);

        if (progress != null) {
            progress.onProgress(mdnsFound ? "mDNS 发现 " + found.size() + " 个，正在确认版本…" : "第 2/4 步：正在探测最近连接的设备…");
        }

        // 2) mDNS 没找到时，最近连接通常是最可能的电脑，先快速试它自己的端口和默认端口。
        if (!mdnsFound) {
            for (Cfg cfg : recent) {
                if (!validHost(cfg.host)) {
                    continue;
                }
                probeInto(found, cfg.host, cfg.port);
                if (cfg.port != Cfg.DEFAULT_PORT) {
                    probeInto(found, cfg.host, Cfg.DEFAULT_PORT);
                }
            }
        }

        // mDNS 已经找到时不再全网段扫，避免等待；结果已包含所有广播该服务的电脑。
        if (!mdnsFound && found.isEmpty()) {
            if (progress != null) {
                progress.onProgress("第 3/4 步：正在探测最近连接的设备端口范围…");
            }
            // 电脑端换过端口但手机还记得这台电脑：只在它的地址上试一小段端口。
            scanRecentPortRange(recent, found);
        }

        if (!mdnsFound && found.isEmpty()) {
            if (progress != null) {
                progress.onProgress("第 4/4 步：正在扫描局域网网段（约 6 秒）…");
            }
            for (String prefix : prefixes) {
                scanSubnet(prefix, Cfg.DEFAULT_PORT, found);
            }
        }

        if (!mdnsFound && found.isEmpty()) {
            Set<Integer> ports = new LinkedHashSet<>();
            for (Cfg cfg : recent) {
                if (cfg.port > 0 && cfg.port < 65536) {
                    ports.add(cfg.port);
                }
            }
            ports.add(8899);
            ports.add(8080);
            for (int port : ports) {
                if (port == Cfg.DEFAULT_PORT) {
                    continue;
                }
                for (String prefix : prefixes) {
                    scanSubnet(prefix, port, found);
                }
                if (!found.isEmpty()) {
                    break;
                }
            }
        }

        List<Server> list = new ArrayList<>(found.values());
        Collections.sort(list, (a, b) -> {
            int cmp = compareIp(a.cfg.host, b.cfg.host);
            return cmp != 0 ? cmp : Integer.compare(a.cfg.port, b.cfg.port);
        });
        return list;
    }

    /**
     * 用 Android 的 NSD（mDNS/DNS-SD）找 _http._tcp 服务，再逐个访问 /__api/info 确认。
     * 不按中文实例名过滤，避免不同厂商的 mDNS 实现把中文名解码坏；最终以 app 字段为准。
     */
    private static boolean scanMdns(Context c, Map<String, Server> out) {
        NsdManager nsd;
        try {
            nsd = (NsdManager) c.getSystemService(Context.NSD_SERVICE);
        } catch (Throwable t) {
            return false;
        }
        if (nsd == null) {
            return false;
        }

        WifiManager wm = null;
        WifiManager.MulticastLock lock = null;
        try {
            wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                lock = wm.createMulticastLock("lanweb-mdns");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        } catch (Throwable ignored) {
            // 没有 multicast 权限或厂商限制时仍继续，mDNS 可能仍可用。
        }

        final List<NsdServiceInfo> services = Collections.synchronizedList(new ArrayList<>());
        final Set<String> seen = Collections.synchronizedSet(new HashSet<>());
        final CountDownLatch failed = new CountDownLatch(1);

        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String serviceType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                try {
                    String name = info.getServiceName();
                    if (name == null) {
                        return;
                    }
                    synchronized (services) {
                        if (services.size() >= 12 && !looksLikeOurService(name)) {
                            return;
                        }
                        if (!seen.add(name)) {
                            return;
                        }
                        services.add(info);
                    }
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onServiceLost(NsdServiceInfo info) {
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                failed.countDown();
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }
        };

        boolean started = false;
        try {
            nsd.discoverServices("_http._tcp.", NsdManager.PROTOCOL_DNS_SD, listener);
            started = true;
            failed.await(MDNS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        } finally {
            if (started) {
                try {
                    nsd.stopServiceDiscovery(listener);
                } catch (Throwable ignored) {
                }
            }
        }

        List<NsdServiceInfo> snapshot;
        synchronized (services) {
            snapshot = new ArrayList<>(services);
        }
        if (snapshot.isEmpty()) {
            release(lock);
            return false;
        }

        final Map<String, Server> mdns = Collections.synchronizedMap(new LinkedHashMap<>());
        final CountDownLatch resolved = new CountDownLatch(snapshot.size());
        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "lanweb-mdns-probe");
            t.setDaemon(true);
            return t;
        });

        for (NsdServiceInfo info : snapshot) {
            try {
                nsd.resolveService(info, new NsdManager.ResolveListener() {
                    @Override
                    public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                        resolved.countDown();
                    }

                    @Override
                    public void onServiceResolved(NsdServiceInfo serviceInfo) {
                        try {
                            InetAddress addr = serviceInfo.getHost();
                            int port = serviceInfo.getPort();
                            if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()
                                    || addr.isLinkLocalAddress() || port <= 0 || port > 65535) {
                                resolved.countDown();
                                return;
                            }
                            final String host = addr.getHostAddress();
                            try {
                                pool.execute(() -> {
                                    try {
                                        Server s = probe(host, port);
                                        if (s != null) {
                                            mdns.put(host + ":" + port, s);
                                        }
                                    } finally {
                                        resolved.countDown();
                                    }
                                });
                            } catch (RejectedExecutionException e) {
                                resolved.countDown();
                            }
                        } catch (Throwable t) {
                            resolved.countDown();
                        }
                    }
                });
            } catch (Throwable t) {
                resolved.countDown();
            }
        }

        try {
            resolved.await(MDNS_RESOLVE_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
            try {
                pool.awaitTermination(600, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            release(lock);
        }

        synchronized (out) {
            out.putAll(mdns);
        }
        return !mdns.isEmpty();
    }

    private static void release(WifiManager.MulticastLock lock) {
        try {
            if (lock != null && lock.isHeld()) {
                lock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean looksLikeOurService(String name) {
        if (name == null) {
            return false;
        }
        String low = name.toLowerCase(Locale.ROOT);
        return name.contains("局域网文件服务")
                || low.contains("lan file service")
                || low.contains("lanweb");
    }

    private static void scanRecentPortRange(List<Cfg> recent, Map<String, Server> out) {
        if (recent.isEmpty()) {
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(16, r -> {
            Thread t = new Thread(r, "lanweb-port-range");
            t.setDaemon(true);
            return t;
        });
        CompletionService<Server> cs = new ExecutorCompletionService<>(pool);
        int count = 0;
        for (Cfg cfg : recent) {
            if (!validHost(cfg.host)) {
                continue;
            }
            for (int port = PORT_RANGE_START; port <= PORT_RANGE_END; port++) {
                if (port == cfg.port) {
                    continue;
                }
                final String host = cfg.host;
                final int p = port;
                cs.submit(() -> probe(host, p));
                count++;
            }
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2800);
        try {
            for (int i = 0; i < count; i++) {
                long remain = deadline - System.nanoTime();
                if (remain <= 0) {
                    break;
                }
                Future<Server> f = cs.poll(remain, TimeUnit.NANOSECONDS);
                if (f == null) {
                    break;
                }
                try {
                    Server s = f.get();
                    if (s != null) {
                        out.put(s.cfg.host + ":" + s.cfg.port, s);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void scanSubnet(String prefix, int port, Map<String, Server> out) {
        ExecutorService pool = Executors.newFixedThreadPool(SWEEP_THREADS, r -> {
            Thread t = new Thread(r, "lanweb-probe");
            t.setDaemon(true);
            return t;
        });
        CompletionService<Server> cs = new ExecutorCompletionService<>(pool);
        int count = 0;
        for (int i = 1; i <= 254; i++) {
            final String host = prefix + i;
            cs.submit(() -> probe(host, port));
            count++;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SWEEP_TIMEOUT_MS);
        try {
            for (int i = 0; i < count; i++) {
                long remain = deadline - System.nanoTime();
                if (remain <= 0) {
                    break;
                }
                Future<Server> f = cs.poll(remain, TimeUnit.NANOSECONDS);
                if (f == null) {
                    break;
                }
                try {
                    Server s = f.get();
                    if (s != null) {
                        out.put(s.cfg.host + ":" + s.cfg.port, s);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void probeInto(Map<String, Server> out, String host, int port) {
        if (!validHost(host) || port <= 0 || port > 65535) {
            return;
        }
        Server s = probe(host, port);
        if (s != null) {
            out.put(host + ":" + port, s);
        }
    }

    private static Server probe(String host, int port) {
        HttpURLConnection con = null;
        long t0 = System.nanoTime();
        try {
            con = Http.open("http://" + host + ":" + port + "/__api/info",
                    PROBE_CONNECT_MS, PROBE_READ_MS);
            con.setRequestProperty("Connection", "close");
            con.setUseCaches(false);
            int code = con.getResponseCode();
            if (code == 200) {
                JSONObject j = new JSONObject(read(con.getInputStream()));
                if (!"LanWebDeploy".equals(j.optString("app"))) {
                    return null;
                }
                String platform = j.optString("platform", "");
                long rtt = Math.max(1, (System.nanoTime() - t0) / 1000000L);
                return new Server(new Cfg(host, port, "", Cfg.labelFor(host, platform), platform),
                        j.optString("version", ""), false, rtt, "mDNS");
            }
            if (code == 401) {
                String body = read(con.getErrorStream());
                if (body.contains("need_pin") || body.contains("pin_expired")) {
                    String platform = "";
                    try {
                        platform = new JSONObject(body).optString("platform", "");
                    } catch (Throwable ignored) {
                    }
                    long rtt = Math.max(1, (System.nanoTime() - t0) / 1000000L);
                    return new Server(new Cfg(host, port, "", Cfg.labelFor(host, platform), platform), "", true, rtt, "mDNS");
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (con != null) {
                con.disconnect();
            }
        }
    }

    private static String read(InputStream in) {
        if (in == null) {
            return "";
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0 && total < 8192) {
                bos.write(buf, 0, n);
                total += n;
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 取出所有 Wi-Fi / 以太网 IPv4 的 /24 前缀，不再只取第一个网络。
     * 这样 VPN、双网卡、手机热点等场景不会把真正能连电脑的网段漏掉。
     */
    private static List<String> localPrefixes(Context c) {
        LinkedHashSet<String> prefixes = new LinkedHashSet<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities cap = cm.getNetworkCapabilities(n);
                    if (cap == null) {
                        continue;
                    }
                    if (!cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            && !cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                        continue;
                    }
                    LinkProperties lp = cm.getLinkProperties(n);
                    if (lp == null) {
                        continue;
                    }
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress a = la.getAddress();
                        if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                            String prefix = prefixOf(a.getHostAddress());
                            if (prefix != null) {
                                prefixes.add(prefix);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<>(prefixes);
    }

    private static String prefixOf(String ip) {
        if (ip == null) {
            return null;
        }
        String[] parts = ip.split("\\.");
        if (parts.length != 4) {
            return null;
        }
        return parts[0] + "." + parts[1] + "." + parts[2] + ".";
    }

    private static boolean validHost(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        try {
            for (String part : parts) {
                int n = Integer.parseInt(part);
                if (n < 0 || n > 255) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int compareIp(String a, String b) {
        String[] x = a == null ? new String[0] : a.split("\\.");
        String[] y = b == null ? new String[0] : b.split("\\.");
        for (int i = 0; i < 4; i++) {
            int xi = i < x.length ? parseInt(x[i]) : 0;
            int yi = i < y.length ? parseInt(y[i]) : 0;
            if (xi != yi) {
                return Integer.compare(xi, yi);
            }
        }
        return 0;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }
}
