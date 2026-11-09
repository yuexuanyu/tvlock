package com.gathin.tvhome;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 局域网安装服务（8098）—— 让手机 App 直接把新版 APK 推给电视。
 *
 * <h3>为什么不走 ADB</h3>
 * 手机端要实现完整 ADB 协议（CNXN/AUTH/RSA 签名 + sync push），首次还得用遥控器在电视上
 * 点「允许 USB 调试」。而电视本来就有局域网能力，加一个只收 APK 的小服务，
 * 手机扫到 IP 就能推包，效果一样但可靠得多，也不需要用户开调试。
 *
 * <h3>为什么单独开一个端口，而不是挂在 8099</h3>
 * 8099 的 {@link LanServer} 用 {@code BufferedReader} 按字符读 body，二进制 APK 会在
 * 解码阶段被破坏（无效 UTF-8 序列变成替换字符）。改它风险大（配置/题库接口都在上面），
 * 所以这里用独立的 ServerSocket + 纯字节读取，互不影响。
 *
 * <h3>安全</h3>
 * 必须带电视「家长设置」里那串管理口令（{@code ?t=}），与 8099 共用同一个 token。
 * 只接受 POST /install，大小上限 32MB，落盘后立刻调用系统安装器（仍需用户在电视上确认）。
 */
public class InstallServer {

    public static final int PORT = 8098;

    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_HEADER = 16 * 1024;

    private final Context app;
    private ServerSocket listener;
    private volatile boolean running;

    public InstallServer(Context app) {
        this.app = app.getApplicationContext();
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        Thread t = new Thread(this::loop, "gate-install");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        running = false;
        try {
            if (listener != null) {
                listener.close();
            }
        } catch (Exception ignored) {
        }
    }

    private void loop() {
        try {
            listener = new ServerSocket(PORT);
            while (running) {
                try (Socket s = listener.accept()) {
                    handle(s);
                } catch (Exception perRequest) {
                    // 单次请求失败不影响服务
                }
            }
        } catch (Exception e) {
            android.util.Log.w("GateDiag", "INSTALL server stopped", e);
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(30000);
            InputStream in = s.getInputStream();

            // ── 读 HTTP 头：逐字节读到 \r\n\r\n（不能用 Reader，二进制会坏）──
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int p3 = 0, p2 = 0, p1 = 0, b;
            while ((b = in.read()) != -1) {
                head.write(b);
                if (p3 == '\r' && p2 == '\n' && p1 == '\r' && b == '\n') {
                    break;
                }
                p3 = p2;
                p2 = p1;
                p1 = b;
                if (head.size() > MAX_HEADER) {
                    respond(s, 431, "{\"error\":\"header too large\"}");
                    return;
                }
            }
            String header = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] lines = header.split("\r\n");
            if (lines.length == 0) {
                respond(s, 400, "{\"error\":\"bad request\"}");
                return;
            }
            String[] first = lines[0].split(" ");
            String method = first.length > 0 ? first[0] : "";
            String path = first.length > 1 ? first[1] : "/";

            int len = 0;
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i].toLowerCase(Locale.ROOT);
                if (l.startsWith("content-length:")) {
                    try {
                        len = Integer.parseInt(lines[i].substring(lines[i].indexOf(':') + 1).trim());
                    } catch (NumberFormatException ignored) {
                        len = 0;
                    }
                }
            }

            String clean = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
            if (!"/install".equals(clean) || !"POST".equals(method)) {
                respond(s, 404, "{\"error\":\"not found\"}");
                return;
            }
            if (!GateState.get(app).adminToken().equals(queryToken(path))) {
                respond(s, 401, "{\"error\":\"口令不对\"}");
                return;
            }
            if (len <= 0 || len > MAX_BYTES) {
                respond(s, 400, "{\"error\":\"size\"}");
                return;
            }

            // ── 读 body 到文件 ──
            File out = new File(app.getFilesDir(), "lan-install.apk");
            byte[] buf = new byte[65536];
            int left = len;
            try (FileOutputStream fo = new FileOutputStream(out)) {
                while (left > 0) {
                    int n = in.read(buf, 0, Math.min(buf.length, left));
                    if (n <= 0) {
                        break;
                    }
                    fo.write(buf, 0, n);
                    left -= n;
                }
            }
            if (left > 0) {
                respond(s, 400, "{\"error\":\"incomplete\"}");
                return;
            }
            android.util.Log.i("GateDiag", "INSTALL received " + (len / 1024) + " KB");

            String err = ApkUpdater.installFromContext(app, out);
            if (err != null) {
                respond(s, 500, "{\"error\":\"" + err.replace("\"", "'") + "\"}");
                return;
            }
            respond(s, 200, "{\"ok\":true,\"bytes\":" + len + "}");
        } catch (Exception e) {
            try {
                respond(s, 500, "{\"error\":\"server\"}");
            } catch (Exception ignored) {
            }
        }
    }

    private static String queryToken(String path) {
        int q = path.indexOf("?t=");
        if (q < 0) {
            q = path.indexOf("&t=");
        }
        if (q < 0) {
            return "";
        }
        String v = path.substring(q + 3);
        int amp = v.indexOf('&');
        return amp > 0 ? v.substring(0, amp) : v;
    }

    private static void respond(Socket s, int code, String json) {
        try {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "ERR") + "\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(head.getBytes(StandardCharsets.ISO_8859_1));
            os.write(body);
            os.flush();
        } catch (Exception ignored) {
        }
    }
}
