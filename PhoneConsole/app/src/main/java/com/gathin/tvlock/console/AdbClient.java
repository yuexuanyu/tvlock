package com.gathin.tvlock.console;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.zip.CRC32;

/**
 * 手机端 ADB over TCP 客户端（纯 Java，无第三方依赖）。
 *
 * <p>为什么必须自己实现：要把电视改造成和 {@code deploy.sh} 完全一样，需要
 * {@code pm disable-user}（停用原厂桌面）、{@code settings put secure}（无障碍/通知监听）、
 * {@code appops set}（授权）这些 <b>shell 级</b>操作，局域网 HTTP 接口做不到，只有 ADB 能给。
 *
 * <p>协议要点（都已按 AOSP 的 adb 实现对齐）：
 * <ul>
 *   <li>消息头 24 字节：command/arg0/arg1/data_length/data_crc32/magic，全部小端，magic = ~command</li>
 *   <li>握手：CNXN → 设备回 AUTH(TOKEN) → 本机回 AUTH(SIGNATURE) → 失败再回 AUTH(RSAPUBLICKEY)，
 *       此时电视会弹「允许 USB 调试」，用户点允许后设备回 CNXN</li>
 *   <li>命令：OPEN("shell:xxx\0") / OPEN("sync:\0")，数据用 WRTE，流控用 OKAY/CLSE</li>
 *   <li>文件推送：sync 通道内部再套一层 "SEND/DATA/DONE + 小端长度"，每步等 4 字节 "OKAY"</li>
 * </ul>
 *
 * <p>RSA 公钥格式是 adb 特有的（不是 SPKI）：{@code u32 len_mod | mod(小端) | u32 len_exp | exp(小端)}，
 * 再 base64 并附 " 用户名"。这一步写错就会一直「未授权」。
 */
public class AdbClient {

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;

    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSAPUBLICKEY = 3;

    private static final int MAX_DATA = 256 * 1024;

    private Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private int nextLocalId = 1;
    private String deviceModel = "";

    public String deviceModel() {
        return deviceModel;
    }

    public boolean isConnected() {
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    // ────────────────────────── 连接与握手 ──────────────────────────

    /**
     * 连接并完成 ADB 握手。
     *
     * @param onNeedAuth 需要用户在电视上点「允许调试」时回调（UI 提示用）
     */
    public void connect(String host, int port, KeyPair kp, Runnable onNeedAuth) throws Exception {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 8000);
        socket.setSoTimeout(20000);
        in = new DataInputStream(socket.getInputStream());
        out = socket.getOutputStream();

        send(A_CNXN, 0x01000000, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));

        // 2.9.x：握手改为带截止时间的显式循环。旧实现内层 while(true) 只认 CNXN，
        // 用户点「拒绝」或设备重复 AUTH 挑战时会死读，空转到 60s SocketTimeoutException
        // 才炸；且超时报的是原始异常，用户看不懂。
        long deadline = System.currentTimeMillis() + 60_000L;
        while (System.currentTimeMillis() < deadline) {
            Msg m;
            try {
                m = read();
            } catch (java.net.SocketTimeoutException timeout) {
                // 20s 内没数据：继续等到 60s deadline（用户可能还没在电视上点允许）
                continue;
            }
            if (m.cmd == A_CNXN) {
                // 已授权（本机公钥被电视记住）
                socket.setSoTimeout(20000);
                return;
            }
            if (m.cmd == A_AUTH && m.arg0 == AUTH_TOKEN) {
                // 先用私钥签名
                byte[] sig = sign(kp.getPrivate(), m.data);
                send(A_AUTH, AUTH_SIGNATURE, 0, sig);

                Msg m2;
                try {
                    m2 = read();
                } catch (java.net.SocketTimeoutException timeout) {
                    continue;
                }
                if (m2.cmd == A_CNXN) {
                    socket.setSoTimeout(20000);
                    return;
                }
                if (m2.cmd == A_AUTH && m2.arg0 == AUTH_TOKEN) {
                    // 签名不被认可 → 上报公钥，电视会弹窗
                    if (onNeedAuth != null) {
                        onNeedAuth.run();
                    }
                    send(A_AUTH, AUTH_RSAPUBLICKEY, 0, adbPublicKey((RSAPublicKey) kp.getPublic()));
                    // 等用户在电视上点「允许」，最长到 deadline；期间处理「拒绝/重复挑战」
                    while (System.currentTimeMillis() < deadline) {
                        Msg m3;
                        try {
                            m3 = read();
                        } catch (java.net.SocketTimeoutException timeout) {
                            continue;
                        }
                        if (m3.cmd == A_CNXN) {
                            socket.setSoTimeout(20000);
                            return;
                        }
                        if (m3.cmd == A_AUTH && m3.arg0 == AUTH_TOKEN) {
                            // 设备再次挑战：用户可能点了「拒绝」或公钥未被记住，重发公钥继续等
                            if (onNeedAuth != null) {
                                onNeedAuth.run();
                            }
                            send(A_AUTH, AUTH_RSAPUBLICKEY, 0,
                                    adbPublicKey((RSAPublicKey) kp.getPublic()));
                        }
                    }
                    break;
                }
            }
        }
        socket.setSoTimeout(20000);
        throw new Exception("电视未授权：请在电视上点「允许调试」，若点了「拒绝」请重新连接");
    }

    /** 生成（或复用）本机 ADB 密钥对。首次连接电视会弹授权框，之后记住。 */
    public static KeyPair loadOrCreateKey(android.content.Context ctx) throws Exception {
        android.content.SharedPreferences p =
                ctx.getSharedPreferences("adb_key", android.content.Context.MODE_PRIVATE);
        String priv = p.getString("priv", "");
        String pub = p.getString("pub", "");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (!priv.isEmpty() && !pub.isEmpty()) {
            try {
                return new KeyPair(
                        kf.generatePublic(new X509EncodedKeySpec(Base64.decode(pub, Base64.NO_WRAP))),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(priv, Base64.NO_WRAP))));
            } catch (Exception ignored) {
                // 损坏就重新生成
            }
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        p.edit()
                .putString("priv", Base64.encodeToString(kp.getPrivate().getEncoded(), Base64.NO_WRAP))
                .putString("pub", Base64.encodeToString(kp.getPublic().getEncoded(), Base64.NO_WRAP))
                .apply();
        return kp;
    }

    // ────────────────────────── shell ──────────────────────────

    /** 执行一条 shell 命令，返回合并后的输出（stdout+stderr）。 */
    public String shell(String cmd) throws Exception {
        int id = nextId();
        send(A_OPEN, id, 0, ("shell:" + cmd + "\0").getBytes(StandardCharsets.UTF_8));

        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int remote = -1;
        while (true) {
            Msg m = readFor(id);
            if (m.cmd == A_OKAY) {
                if (remote < 0) {
                    remote = m.arg0;
                }
            } else if (m.cmd == A_WRTE) {
                buf.write(m.data);
                send(A_OKAY, m.arg0, id, null);
            } else if (m.cmd == A_CLSE) {
                break;
            }
        }
        return buf.toString("UTF-8");
    }

    /** 只看命令是否成功（退出码）。 */
    public boolean shellOk(String cmd) {
        try {
            String r = shell(cmd + " ; echo EXIT=$?");
            return r.contains("EXIT=0");
        } catch (Exception e) {
            return false;
        }
    }

    // ────────────────────────── 文件推送 ──────────────────────────

    /** 用 sync 协议把本地文件推到设备（adb push 的等价实现）。 */
    public void push(File local, String remote) throws Exception {
        int id = nextId();
        send(A_OPEN, id, 0, "sync:\0".getBytes(StandardCharsets.UTF_8));

        // 等 ADB 层 OKAY，拿到 remote id
        int remoteId = -1;
        while (remoteId < 0) {
            Msg m = readFor(id);
            if (m.cmd == A_OKAY) {
                remoteId = m.arg0;
            } else if (m.cmd == A_CLSE) {
                throw new Exception("sync 通道被关闭");
            }
        }

        // SEND <len> <path>
        byte[] pathBytes = remote.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        s.write("SEND".getBytes(StandardCharsets.US_ASCII));
        writeIntLE(s, pathBytes.length);
        s.write(pathBytes);
        writeSync(id, remoteId, s.toByteArray());
        readSyncOkay(id);

        // DATA <len> <bytes>
        try (InputStream is = new FileInputStream(local)) {
            byte[] b = new byte[64 * 1024];
            int n;
            while ((n = is.read(b)) > 0) {
                ByteArrayOutputStream d = new ByteArrayOutputStream(n + 8);
                d.write("DATA".getBytes(StandardCharsets.US_ASCII));
                writeIntLE(d, n);
                d.write(b, 0, n);
                writeSync(id, remoteId, d.toByteArray());
                readSyncOkay(id);
            }
        }

        // DONE <mtime>
        ByteArrayOutputStream done = new ByteArrayOutputStream(8);
        done.write("DONE".getBytes(StandardCharsets.US_ASCII));
        writeIntLE(done, (int) (local.lastModified() / 1000));
        writeSync(id, remoteId, done.toByteArray());
        readSyncOkay(id);

        send(A_CLSE, remoteId, id, null);
    }

    private void writeSync(int id, int remote, byte[] payload) throws Exception {
        // ADB 方向约定：客户端发出的 WRTE，arg0 = 设备侧 id（remote），arg1 = 本地 id。
        // 写反了设备会把数据投到错误通道，sync 解析器报 "missing in ID_SEND_V1"。
        send(A_WRTE, remote, id, payload);
    }

    /** 读 sync 层的 4 字节 "OKAY"（它包在 ADB WRTE 消息里）。 */
    private void readSyncOkay(int id) throws Exception {
        while (true) {
            Msg m = readFor(id);
            if (m.cmd == A_OKAY) {
                continue;
            }
            if (m.cmd == A_WRTE) {
                String tag = new String(m.data, 0, Math.min(4, m.data.length),
                        StandardCharsets.US_ASCII);
                send(A_OKAY, m.arg0, id, null);
                if ("OKAY".equals(tag)) {
                    return;
                }
                if ("FAIL".equals(tag)) {
                    throw new Exception("push 失败：" + new String(m.data, StandardCharsets.UTF_8));
                }
                return;
            }
            if (m.cmd == A_CLSE) {
                throw new Exception("sync 通道关闭");
            }
        }
    }

    public void close() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (Exception ignored) {
        }
        socket = null;
    }

    /**
     * 用 shell + base64 分块写文件，替代 sync 通道。
     *
     * <p>实测这台小米电视的 sync 通道会吞掉 SEND 响应（readSyncOkay 20 秒超时），
     * 而 shell 通道稳定可用。所以改用：把 APK 分块转 base64，逐块 echo 追加到临时文件，
     * 最后 `base64 -d` 还原。慢一点（约 10 秒 / 1MB），但可靠。
     *
     * <p>2.9.x：改为流式分块读文件，不再把整个 APK 一次性读进内存再 base64（旧实现
     * 大 APK 时 byte[] + base64 字符串双份驻留，几十 MB 的包在低内存手机上 OOM）。
     * 校验改用 `stat -c %s` 精确比对字节数，去掉对 `ls -l` 英文 locale 与字符串包含的依赖。
     */
    public void pushViaShell(File local, String remote) throws Exception {
        final long total = local.length();
        final String tmp = "/data/local/tmp/.tvlock.b64";
        shell("rm -f " + tmp);
        final int chunkRaw = 45 * 1024; // base64 输出约 60KB/块，与旧 chunk 一致
        final byte[] raw = new byte[chunkRaw];
        try (InputStream is = new FileInputStream(local)) {
            int n;
            while ((n = is.read(raw)) > 0) {
                String b64 = Base64.encodeToString(raw, 0, n, Base64.NO_WRAP);
                for (int i = 0; i < b64.length(); i += 60000) {
                    String part = b64.substring(i, Math.min(b64.length(), i + 60000));
                    String r = shell("echo -n '" + part + "' >> " + tmp);
                    if (r != null && r.toLowerCase().contains("no space")) {
                        throw new Exception("电视存储空间不足");
                    }
                }
            }
        }
        shell("base64 -d " + tmp + " > " + remote);
        shell("rm -f " + tmp);
        String size = shell("stat -c %s " + remote).trim();
        try {
            if (Long.parseLong(size) != total) {
                throw new Exception("写入校验失败，期望 " + total + " 字节，实际 " + size);
            }
        } catch (NumberFormatException nfe) {
            throw new Exception("写入校验失败，无法读取目标大小：" + size);
        }
    }

    // ────────────────────────── 协议底层 ──────────────────────────

    private int nextId() {
        return nextLocalId++;
    }

    private static final class Msg {
        int cmd;
        int arg0;
        int arg1;
        byte[] data;
    }

    private void send(int cmd, int arg0, int arg1, byte[] data) throws Exception {
        int len = data == null ? 0 : data.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream(24 + len);
        writeIntLE(o, cmd);
        writeIntLE(o, arg0);
        writeIntLE(o, arg1);
        writeIntLE(o, len);
        writeIntLE(o, crc32(data));
        writeIntLE(o, ~cmd);
        if (len > 0) {
            o.write(data);
        }
        out.write(o.toByteArray());
        out.flush();
    }

    /**
     * 只返回属于指定通道的消息。
     *
     * <p>不加过滤会串包：上一条 shell 的 CLSE 会被下一条 push 读到，误判成「sync 通道关闭」；
     * 反过来 push 的 OKAY 也会被 shell 当成自己的输出。ADB 消息里 arg0 是设备侧 id、
     * arg1 是客户端侧 id（就是我们发 OPEN 时用的 local-id）。
     */
    private Msg readFor(int localId) throws Exception {
        while (true) {
            Msg m = read();
            if ((m.cmd == A_OKAY || m.cmd == A_WRTE || m.cmd == A_CLSE)
                    && m.arg1 != localId) {
                continue;
            }
            return m;
        }
    }

    private Msg read() throws Exception {
        byte[] h = new byte[24];
        in.readFully(h);
        Msg m = new Msg();
        m.cmd = readIntLE(h, 0);
        m.arg0 = readIntLE(h, 4);
        m.arg1 = readIntLE(h, 8);
        int len = readIntLE(h, 12);
        int magic = readIntLE(h, 20);
        if ((magic ^ m.cmd) != 0xFFFFFFFF) {
            throw new Exception("ADB 协议校验失败（magic 不匹配）");
        }
        if (len < 0 || len > MAX_DATA * 4) {
            throw new Exception("ADB 数据长度异常：" + len);
        }
        if (len > 0) {
            m.data = new byte[len];
            in.readFully(m.data);
        } else {
            m.data = new byte[0];
        }
        return m;
    }

    private static void writeIntLE(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >>> 8) & 0xFF);
        o.write((v >>> 16) & 0xFF);
        o.write((v >>> 24) & 0xFF);
    }

    private static int readIntLE(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static int crc32(byte[] data) {
        if (data == null || data.length == 0) {
            return 0;
        }
        CRC32 c = new CRC32();
        c.update(data);
        return (int) c.getValue();
    }

    private static byte[] sign(PrivateKey key, byte[] token) throws Exception {
        Signature s = Signature.getInstance("SHA1withRSA");
        s.initSign(key);
        s.update(token);
        return s.sign();
    }

    /** adb 特有的公钥编码：u32 len_mod | mod(小端) | u32 len_exp | exp(小端) + " 用户名"。 */
    private static byte[] adbPublicKey(RSAPublicKey key) throws Exception {
        byte[] mod = trimLeadingZeros(key.getModulus().toByteArray());
        byte[] exp = trimLeadingZeros(key.getPublicExponent().toByteArray());
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        writeIntLE(o, mod.length);
        writeReversed(o, mod);
        writeIntLE(o, exp.length);
        writeReversed(o, exp);
        String b64 = Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
        return (b64 + " tvlock-console").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] trimLeadingZeros(byte[] b) {
        int i = 0;
        while (i < b.length - 1 && b[i] == 0) {
            i++;
        }
        byte[] r = new byte[b.length - i];
        System.arraycopy(b, i, r, 0, r.length);
        return r;
    }

    private static void writeReversed(ByteArrayOutputStream o, byte[] b) {
        for (int i = b.length - 1; i >= 0; i--) {
            o.write(b[i]);
        }
    }
}
