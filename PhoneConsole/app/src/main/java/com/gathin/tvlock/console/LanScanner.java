package com.gathin.tvlock.console;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 局域网扫描：找出开着 ADB（5555）或我们管理端（8099）的电视。
 *
 * <p>为什么不用 mDNS：这台小米电视的 adbd 不广播 `_adb._tcp`，手机端等不到服务发现，
 * 只能主动扫端口。254 个地址 × 40 并发 × 250ms 超时，实测 3~5 秒扫完。
 *
 * <p>优先认 8099：那是电视上我们自己的管理端，能确认「这是装了知守电视端的电视」，
 * 而不只是「某台开了调试的设备」。
 */
public final class LanScanner {

    private LanScanner() {
    }

    /** 本机在 192.168 / 10 / 172.16-31 网段的前缀，如 "192.168.3."。 */
    public static String localPrefix() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) {
                        continue;
                    }
                    String ip = a.getHostAddress();
                    if (ip.startsWith("192.168.") || ip.startsWith("10.")
                            || ip.startsWith("172.16.") || ip.startsWith("172.17.")
                            || ip.startsWith("172.18.") || ip.startsWith("172.19.")
                            || ip.startsWith("172.2") || ip.startsWith("172.30.")
                            || ip.startsWith("172.31.")) {
                        return ip.substring(0, ip.lastIndexOf('.') + 1);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static final class Hit {
        public final String ip;
        public final boolean isOurTv;   // 8099 上是我们自己的管理端
        public final String model;      // 能拿到机型就带上

        Hit(String ip, boolean isOurTv, String model) {
            this.ip = ip;
            this.isOurTv = isOurTv;
            this.model = model;
        }

        @Override
        public String toString() {
            if (isOurTv) {
                return ip + "　✅ 知守电视端" + (model.isEmpty() ? "" : "（" + model + "）");
            }
            return ip + "　（开了调试的设备）";
        }
    }

    /**
     * 扫描并返回结果：装了知守电视端的电视排在前面。
     *
     * @param onProgress 每扫完一批回调一次（已扫数量），可为 null
     */
    public static List<Hit> scan(Progress onProgress) {
        List<Hit> out = new ArrayList<>();
        String prefix = localPrefix();
        if (prefix == null) {
            return out;
        }
        ExecutorService pool = Executors.newFixedThreadPool(40);
        List<Future<Hit>> futures = new ArrayList<>();
        for (int i = 1; i <= 254; i++) {
            final String ip = prefix + i;
            futures.add(pool.submit(() -> probe(ip)));
        }
        int done = 0;
        for (Future<Hit> f : futures) {
            try {
                Hit h = f.get(3, TimeUnit.SECONDS);
                if (h != null) {
                    out.add(h);
                }
            } catch (Exception ignored) {
            }
            done++;
            if (onProgress != null && done % 32 == 0) {
                onProgress.onProgress(done);
            }
        }
        pool.shutdownNow();
        // 我们自己的电视优先
        Collections.sort(out, (a, b) -> Boolean.compare(b.isOurTv, a.isOurTv));
        return out;
    }

    public interface Progress {
        void onProgress(int scanned);
    }

    private static Hit probe(String ip) {
        boolean adb = portOpen(ip, 5555, 250);
        boolean ours = false;
        if (adb) {
            ours = isOurTv(ip);
        } else if (portOpen(ip, 8099, 250)) {
            // 没开 ADB 但开着我们的管理端，也列出来（提示用户去开 ADB）
            ours = isOurTv(ip);
            if (!ours) {
                return null;
            }
            return new Hit(ip, true, modelOf(ip));
        }
        return adb ? new Hit(ip, ours, modelOf(ip)) : null;
    }

    private static boolean portOpen(String ip, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 访问 8099 根路径，看标题是不是包含「知守」。 */
    private static boolean isOurTv(String ip) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                    new java.net.URL("http://" + ip + ":8099/").openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(1200);
            try (java.io.InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n = in.read(buf);
                if (n <= 0) {
                    return false;
                }
                String s = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                return s.contains("知守");
            }
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 从电视端管理页的 &lt;meta name="tv-model"&gt; 里取机型名。
     * 电视端在缺口令的根页面里注入这个 meta，手机扫描时就能在列表里显示机型，
     * 帮运维区分多台同网段电视。拿不到（旧版电视端）返回空串，UI 不显示。
     */
    private static String modelOf(String ip) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                    new java.net.URL("http://" + ip + ":8099/").openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(1200);
            try (java.io.InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n = in.read(buf);
                if (n <= 0) {
                    return "";
                }
                String s = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                int i = s.indexOf("tv-model");
                if (i < 0) {
                    return "";
                }
                int q1 = s.indexOf('"', i);
                if (q1 < 0) {
                    return "";
                }
                int q2 = s.indexOf('"', q1 + 1);
                if (q2 < 0) {
                    return "";
                }
                String v = s.substring(q1 + 1, q2);
                // 转义还原（电视端 esc() 只转义 5 个字符）
                return v.replace("&amp;", "&").replace("&quot;", "\"")
                        .replace("&lt;", "<").replace("&gt;", ">");
            }
        } catch (Exception e) {
            return "";
        }
    }
}
