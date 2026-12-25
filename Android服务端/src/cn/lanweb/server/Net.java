package cn.lanweb.server;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/** 网卡地址枚举：优先 WLAN / 热点，其次以太网，再其他，最后 127.0.0.1。 */
public final class Net {
    public static final class Addr {
        public final String ip;
        public final String iface;
        public final String label;

        Addr(String ip, String iface, String label) {
            this.ip = ip;
            this.iface = iface;
            this.label = label;
        }
    }

    private Net() {
    }

    public static List<Addr> list() {
        List<Addr> out = new ArrayList<Addr>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis != null) {
                while (nis.hasMoreElements()) {
                    NetworkInterface ni = nis.nextElement();
                    try {
                        if (!ni.isUp()) {
                            continue;
                        }
                    } catch (Exception ignored) {
                    }
                    String ifName = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.ROOT);
                    // 跳过蜂窝数据、VPN 与虚拟网卡：这些地址不是局域网可访问地址
                    if (ifName.startsWith("rmnet") || ifName.startsWith("ccmni") || ifName.startsWith("pdp")
                            || ifName.startsWith("tun") || ifName.startsWith("ppp") || ifName.startsWith("dummy")) {
                        continue;
                    }
                    Enumeration<InetAddress> addrs = ni.getInetAddresses();
                    while (addrs != null && addrs.hasMoreElements()) {
                        InetAddress a = addrs.nextElement();
                        if (!(a instanceof Inet4Address)) {
                            continue;
                        }
                        if (a.isLoopbackAddress() || a.isLinkLocalAddress()) {
                            continue;
                        }
                        String ip = a.getHostAddress();
                        String name = ni.getName() == null ? "网络" : ni.getName();
                        if (ip == null || ip.isEmpty()) {
                            continue;
                        }
                        boolean dup = false;
                        for (Addr e : out) {
                            if (e.ip.equals(ip)) {
                                dup = true;
                                break;
                            }
                        }
                        if (!dup) {
                            out.add(new Addr(ip, name, ip + " · " + name));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(out, new Comparator<Addr>() {
            @Override
            public int compare(Addr a, Addr b) {
                int sa = score(a.iface);
                int sb = score(b.iface);
                return sa != sb ? sa - sb : a.label.compareTo(b.label);
            }
        });
        out.add(new Addr("127.0.0.1", "loopback", "127.0.0.1 · 本机"));
        return out;
    }

    private static int score(String iface) {
        String n = iface == null ? "" : iface.toLowerCase(Locale.ROOT);
        if (n.contains("wlan") || n.contains("wifi")) {
            return 0;
        }
        if (n.contains("swlan") || n.equals("ap0") || n.startsWith("ap")) {
            return 1;
        }
        if (n.contains("eth")) {
            return 2;
        }
        if (n.contains("rmnet") || n.contains("ccmni") || n.contains("usb") || n.contains("tun")) {
            return 5;
        }
        return 3;
    }

    public static String pick(List<Addr> addrs, String selected) {
        if (addrs == null || addrs.isEmpty()) {
            return "127.0.0.1";
        }
        if (selected != null && !selected.isEmpty()) {
            for (Addr a : addrs) {
                if (a.ip.equals(selected)) {
                    return a.ip;
                }
            }
        }
        for (Addr a : addrs) {
            if (!"127.0.0.1".equals(a.ip)) {
                return a.ip;
            }
        }
        return "127.0.0.1";
    }

    public static String labelOf(List<Addr> addrs, String ip) {
        if (addrs != null && ip != null) {
            for (Addr a : addrs) {
                if (a.ip.equals(ip)) {
                    return a.label;
                }
            }
        }
        return ip == null ? "" : ip;
    }

    public static boolean hasLan(List<Addr> addrs) {
        if (addrs == null) {
            return false;
        }
        for (Addr a : addrs) {
            if (!"127.0.0.1".equals(a.ip)) {
                return true;
            }
        }
        return false;
    }
}