package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * RemoteAgent —— 2.1.0 的「家长不在家也能管」通道。
 *
 * <h3>为什么是出站轮询</h3>
 * 电视在家庭宽带 NAT 后面，没有公网 IP；手机在外面主动连电视是连不上的。
 * 所以方向反过来：<b>电视主动去连服务器</b>，每 30 秒问一句「有我的指令吗」，
 * 顺手把状态报上去。这样不需要公网 IP、不需要端口映射、不需要家长配路由器，
 * 也不需要和电视在同一个 WiFi。这也是所有家用摄像头/智能门锁在做的事。
 *
 * <h3>为什么不是长连接</h3>
 * 长连接（WebSocket/MQTT）实时性好，但电视熄屏/待机会断、重连逻辑复杂、服务端并发要求高。
 * 30 秒轮询对「家长在外面改个规则」完全够用；「强制停止观看」要求快，所以服务端可以返回
 * {@code next_poll_ms} 让电视临时加快节奏（见 {@link #pollOnce}）。
 *
 * <h3>安全</h3>
 * <ul>
 *   <li><b>设备身份</b>：首次启用时在电视上生成一对 ECDSA P-256 密钥，私钥只存 app 私有目录；
 *       每个请求用私钥签名，服务器用注册时上报的公钥验签。服务器不存任何设备私钥。</li>
 *   <li><b>传输</b>：非 https 且不是内网地址的服务器地址一律拒绝（见 {@link #isAcceptableUrl}），
 *       避免把观看记录和口令挂在明文上。</li>
 *   <li><b>不配服务器就完全不联网</b>：{@link #enabled} 为 false 时本类不建线程、不发请求，
 *       行为与 2.0.0 完全一致。绝不出现「假装在线」。</li>
 * </ul>
 *
 * <h3>命令</h3>
 * 与 {@code GateCommandReceiver} 的语义完全一致，不发明第二套：{@code set_config} /
 * {@code pause} / {@code force_rest} / {@code release}。
 */
public final class RemoteAgent {

    private RemoteAgent() {
    }

    private static final String PREFS = "gate_remote";
    private static final String K_SERVER = "server";
    private static final String K_DEVICE = "device_id";
    private static final String K_PRIV = "priv_pkcs8";
    private static final String K_PUB = "pub_spki";
    private static final String K_CODE = "bind_code";
    private static final String K_LAST_OK = "last_ok_ms";
    private static final String K_LAST_ERR = "last_err";
    /** 2.1.12：服务端下发的订阅状态，只用于显示提醒，客户端绝不据此拦截任何本地功能。 */
    private static final String K_SUB_STATE = "sub_state";
    private static final String K_SUB_DAYS = "sub_days_left";
    private static final String K_SUB_NOTICE = "sub_notice";
    /** 2.1.14：服务端下发的扫码令牌（拼成 https://…/q/xxx），电视端画成二维码。 */
    private static final String K_QR_URL = "qr_url";
    /**
     * 出厂内置的远程服务器地址（2.1.1 起）。
     *
     * <p>这是交付方自托管的看护服务器，走 Tailscale Funnel 公网可达（有效公网证书，HTTPS 直连）。
     * 出厂即开启远程通道——家长只需在服务器网页上用电视显示的绑定码配对，不必在电视上手动填地址。
     * <b>要换服务器，只改这一行重新打包即可。</b>
     */
    private static final String DEFAULT_REMOTE_SERVER = ServerAddr.get();
    /** 用户主动关闭远程通道后写入；下次启动 start() 会据此跳过，不会被内置默认地址「复活」。 */
    private static final String K_USER_DISABLED = "user_disabled";

    /** 空闲轮询间隔。服务端可通过 next_poll_ms 临时改快（最快 5 秒）。 */
    private static final long IDLE_POLL_MS = 30_000L;
    private static final long MIN_POLL_MS = 5_000L;
    /** 单次请求超时。电视 CPU 慢，别给太短。 */
    private static final int HTTP_TIMEOUT_MS = 12_000;

    private static ScheduledExecutorService exec;
    private static volatile long nextPollMs = IDLE_POLL_MS;

    // ────────────────────────── 开关与配置 ──────────────────────────

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 是否已配置服务器（= 远程通道开启）。出厂内置默认服务器，故默认即开启。 */
    public static boolean enabled(Context ctx) {
        // 用户主动关闭后才算关；否则一直开（内置服务器地址永远可用，家长只需在网页配对）
        return !prefs(ctx).getBoolean(K_USER_DISABLED, false);
    }

    public static String serverUrl(Context ctx) {
        if (!ServerAddr.ALLOW_OVERRIDE) {
            // 交付版地址固定：历史 prefs 里可能残留旧域名，一律忽略，防止被改写指向别处。
            return DEFAULT_REMOTE_SERVER;
        }
        String s = prefs(ctx).getString(K_SERVER, "");
        return s.isEmpty() ? DEFAULT_REMOTE_SERVER : s;
    }

    /** 电视上显示给家长的 6 位绑定码；还没注册成功时为空。 */
    public static String bindCode(Context ctx) {
        return prefs(ctx).getString(K_CODE, "");
    }

    public static long lastOkMs(Context ctx) {
        return prefs(ctx).getLong(K_LAST_OK, 0L);
    }

    public static String lastError(Context ctx) {
        return prefs(ctx).getString(K_LAST_ERR, "");
    }

    /** 2.1.12：订阅状态（只显示，不拦截）。 */
    public static String subState(Context ctx) {
        return prefs(ctx).getString(K_SUB_STATE, "");
    }

    public static int subDaysLeft(Context ctx) {
        return prefs(ctx).getInt(K_SUB_DAYS, 0);
    }

    /** HUD 行尾短尾：不弹窗、不响铃、孩子无感。有效且不临期时返回空串。
     *  这是「三触点提醒」之一，另一处是家长设置里的远程看护卡。 */
    public static String subShortNote(Context ctx) {
        String st = subState(ctx);
        int d = subDaysLeft(ctx);
        if ("active".equals(st) && d <= 15 && d > 0) {
            return "　　· 远程看护 " + d + " 天后到期";
        }
        if ("grace".equals(st)) {
            return "　　· 远程看护已到期，宽限期内";
        }
        if ("expired".equals(st) || "free".equals(st) || "disabled".equals(st)) {
            return "　　· 远程看护暂不可用";
        }
        return "";
    }

    /** 设备识别码（16 位 hex）。覆盖安装不会变，客户可拍照/口头报给售后。 */
    public static String deviceId(Context ctx) {
        return prefs(ctx).getString(K_DEVICE, "");
    }

    /** 屏上显示的短码：前 8 位，XXXX-XXXX。售后凭这 8 位就能授权。 */
    public static String deviceShortCode(Context ctx) {
        String id = deviceId(ctx);
        if (id.length() < 8) {
            return "";
        }
        return (id.substring(0, 4) + "-" + id.substring(4, 8)).toUpperCase(java.util.Locale.US);
    }

    /** 2.1.14：扫码链接（家长扫 → 直接进管理端；售后扫 → 直接授权）。 */
    public static String qrUrl(Context ctx) {
        return prefs(ctx).getString(K_QR_URL, "");
    }

    /** 家长设置里显示的完整订阅描述（可能为空串）。 */
    public static String subFullNote(Context ctx) {
        return prefs(ctx).getString(K_SUB_NOTICE, "");
    }

    /**
     * 服务器地址是否可接受：https 一律可以；http 只允许内网/本机地址。
     *
     * <p>为什么这么卡：远程通道会把「今天看了多久、当前在放什么、家长口令」都传上去。
     * 走明文 http 等于把这些挂在小区的公共 WiFi 上。内网例外是为了让用户能先在
     * 自己电脑上把服务端跑起来试通，再去买域名上 https。
     */
    static boolean isAcceptableUrl(String url) {
        if (url == null) {
            return false;
        }
        String u = url.trim().toLowerCase(java.util.Locale.US);
        if (u.startsWith("https://")) {
            return true;
        }
        if (!u.startsWith("http://")) {
            return false;
        }
        String host = u.substring(7);
        int slash = host.indexOf('/');
        if (slash >= 0) {
            host = host.substring(0, slash);
        }
        int colon = host.indexOf(':');
        if (colon >= 0) {
            host = host.substring(0, colon);
        }
        return host.equals("localhost") || host.equals("127.0.0.1")
                || host.startsWith("192.168.") || host.startsWith("10.")
                || host.matches("172\\.(1[6-9]|2[0-9]|3[01])\\..*");
    }

    /**
     * 配置服务器并启用。会生成设备密钥（已有则复用），然后立刻跑一次轮询去注册。
     *
     * @return 空串表示成功；否则是中文错误原因
     */
    public static String configure(Context ctx, String serverUrl) {
        String url = serverUrl == null ? "" : serverUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (!ServerAddr.ALLOW_OVERRIDE && !DEFAULT_REMOTE_SERVER.equals(url)) {
            return "服务器地址已固定，不能修改";
        }
        if (!isAcceptableUrl(url)) {
            return "服务器地址必须是 https://（内网可用 http://192.168.x.x）";
        }
        ensureIdentity(ctx);
        prefs(ctx).edit().putString(K_SERVER, url).remove(K_LAST_ERR).remove(K_USER_DISABLED).apply();
        start(ctx);
        pollSoon(ctx);
        android.util.Log.i("GateDiag", "REMOTE enabled server=" + url);
        return "";
    }

    /** 关闭远程通道：清掉服务器地址并打禁用标记（密钥与绑定码保留，重新开启不用重新绑定）。 */
    public static void disable(Context ctx) {
        prefs(ctx).edit().putBoolean(K_USER_DISABLED, true).remove(K_SERVER).apply();
        stop();
        android.util.Log.i("GateDiag", "REMOTE disabled");
    }

    /** 重新开启远程通道（用户先 disable 后又想开）：清掉禁用标记并用内置服务器。 */
    public static void enableDefault(Context ctx) {
        prefs(ctx).edit().remove(K_USER_DISABLED).apply();
        start(ctx);
        pollSoon(ctx);
        android.util.Log.i("GateDiag", "REMOTE re-enabled with default server");
    }

    private static void ensureIdentity(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p.getString(K_PRIV, "").isEmpty()) {
            try {
                KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
                kpg.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair kp = kpg.generateKeyPair();
                String priv = Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded());
                String pub = Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());
                String id = randomHex(16);
                p.edit()
                        .putString(K_PRIV, priv)
                        .putString(K_PUB, pub)
                        .putString(K_DEVICE, id)
                        .apply();
            } catch (Exception e) {
                android.util.Log.e("GateDiag", "REMOTE 生成设备密钥失败", e);
            }
        }
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new java.security.SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte v : b) {
            sb.append(String.format(java.util.Locale.US, "%02x", v));
        }
        return sb.toString();
    }

    // ────────────────────────── 轮询线程 ──────────────────────────

    /** 幂等：GateService.onCreate 每次都调，只有第一条会真正建线程。 */
    public static synchronized void start(Context ctx) {
        if (prefs(ctx).getBoolean(K_USER_DISABLED, false)) {
            return;
        }
        if (exec != null) {
            return;
        }
        // 出厂内置服务器即开启：先把设备密钥生成好，否则首轮 poll 因缺 device_id/priv 直接 return，
        // 电视永远不会注册、永远拿不到绑定码。
        ensureIdentity(ctx);
        final Context app = ctx.getApplicationContext();
        exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "remote-agent");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleWithFixedDelay(() -> {
            try {
                pollOnce(app);
            } catch (Throwable t) {
                // 任何异常都不能把这条线程弄死——远程通道断了不能影响本地管控
                android.util.Log.w("GateDiag", "REMOTE poll failed", t);
            }
        }, 3, 5, TimeUnit.SECONDS);
        android.util.Log.i("GateDiag", "REMOTE agent started");
    }

    public static synchronized void stop() {
        if (exec != null) {
            exec.shutdownNow();
            exec = null;
            android.util.Log.i("GateDiag", "REMOTE agent stopped");
        }
    }

    /** 配置刚改完时想立刻跑一次，不必等下一个周期。 */
    private static void pollSoon(final Context app) {
        if (exec == null) {
            return;
        }
        exec.execute(() -> {
            try {
                pollOnce(app);
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * 一次轮询：上报状态 → 拿回命令 → 执行。
     *
     * <p>调度用的是固定 5 秒节拍 + 自己判断「还没到点就跳过」，而不是 scheduleAtFixedRate(30s)：
     * 因为服务端可以要求加快节奏（next_poll_ms），固定节拍才能让「加快」立刻生效。
     */
    private static void pollOnce(Context app) {
        long now = System.currentTimeMillis();
        long last = prefs(app).getLong("last_poll_ms", 0L);
        if (last > 0 && now - last < nextPollMs) {
            return;
        }
        prefs(app).edit().putLong("last_poll_ms", now).apply();

        String server = serverUrl(app);
        if (server.isEmpty()) {
            return;
        }
        SharedPreferences p = prefs(app);
        String deviceId = p.getString(K_DEVICE, "");
        String privB64 = p.getString(K_PRIV, "");
        if (deviceId.isEmpty() || privB64.isEmpty()) {
            return;
        }

        String body;
        try {
            body = buildStatus(app).toString();
        } catch (Exception e) {
            return;
        }
        String ts = String.valueOf(now);
        String sig;
        try {
            sig = sign(privB64, deviceId + "|" + ts + "|" + sha256Hex(body));
        } catch (Exception e) {
            android.util.Log.w("GateDiag", "REMOTE 签名失败", e);
            return;
        }

        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/api/v1/poll").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(HTTP_TIMEOUT_MS);
            c.setReadTimeout(HTTP_TIMEOUT_MS);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("X-Device-Id", deviceId);
            c.setRequestProperty("X-Device-Ts", ts);
            c.setRequestProperty("X-Device-Sig", sig);
            // 首次上报公钥（服务端幂等存储）；之后服务端已有就不看这个头
            c.setRequestProperty("X-Device-Pub", p.getString(K_PUB, ""));

            try (OutputStream os = c.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code != 200) {
                p.edit().putString(K_LAST_ERR, "HTTP " + code).apply();
                return;
            }
            String resp = readAll(c.getInputStream());
            JSONObject json = new JSONObject(resp);

            String bind = json.optString("bind_code", "");
            if (!bind.isEmpty() && !bind.equals(p.getString(K_CODE, ""))) {
                p.edit().putString(K_CODE, bind).apply();
                android.util.Log.i("GateDiag", "REMOTE bind_code=" + bind);
            }
            // 2.1.4 OTA 路径 A：托管配置包（阈值/年级学期/题库源等）。
            // 验签通过才写 gate_cfg，写成功后立刻让闸门与题库重读 —— 不必等重启、更不必上门。
            JSONObject res = json.optJSONObject("resource");
            if (res != null && ManagedConfig.apply(app, res)) {
                try {
                    GateState.get(app).refresh();
                    com.gathin.tvhome.Questions.reload();
                } catch (Throwable t) {
                    android.util.Log.w("GateDiag", "RESOURCE reload failed", t);
                }
            }
            // 2.1.12：订阅状态存本地，供家长设置/桌面显示提醒。绝不据此拦截本地功能。
            JSONObject qr = json.optJSONObject("qr");
            if (qr != null) {
                p.edit().putString(K_QR_URL, qr.optString("url", "")).apply();
            }

            JSONObject sub = json.optJSONObject("subscription");
            if (sub != null) {
                p.edit()
                        .putString(K_SUB_STATE, sub.optString("state", ""))
                        .putInt(K_SUB_DAYS, sub.optInt("days_left", 0))
                        .putString(K_SUB_NOTICE, sub.optString("notice", ""))
                        .apply();
            }

            // 2.1.6 OTA 路径 B：只「登记」新版本，不自动装。
            // 真正安装由家长在家长设置里点一次确认（普通应用无法静默安装）。
            JSONObject apkMeta = json.optJSONObject("apk");
            if (apkMeta != null) {
                ApkUpdater.onMeta(app, apkMeta);
            }
            long nxt = json.optLong("next_poll_ms", IDLE_POLL_MS);
            nextPollMs = Math.max(MIN_POLL_MS, Math.min(IDLE_POLL_MS, nxt));
            p.edit().putLong(K_LAST_OK, now).remove(K_LAST_ERR).apply();

            JSONArray cmds = json.optJSONArray("commands");
            if (cmds != null) {
                for (int i = 0; i < cmds.length(); i++) {
                    JSONObject cmd = cmds.optJSONObject(i);
                    if (cmd != null) {
                        applyCommand(app, cmd);
                    }
                }
            }
        } catch (Exception e) {
            p.edit().putString(K_LAST_ERR, e.getClass().getSimpleName()).apply();
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 512 * 1024) {
                break;   // 防御：服务端异常返回超大内容时不要吃满内存
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String sign(String privB64, String data) throws Exception {
        PrivateKey key = KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privB64)));
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(key);
        s.update(data.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.sign());
    }

    private static String sha256Hex(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(String.format(java.util.Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    // ────────────────────────── 状态上报 ──────────────────────────

    /**
     * 上报给云端的状态。字段刻意扁平、名字直白——手机页直接渲染，不做二次翻译。
     */
    static JSONObject buildStatus(Context ctx) throws Exception {
        GateState g = GateState.get(ctx);
        g.refresh();
        JSONObject o = new JSONObject();
        o.put("version", BuildConfig.VERSION_NAME);
        o.put("ts", System.currentTimeMillis());
        o.put("clock_trusted", TrustedClock.trusted());
        o.put("clock_skewed", TrustedClock.skewed());

        JSONObject gate = new JSONObject();
        gate.put("watch_minutes", g.watchMinutesValue());
        gate.put("questions_per_round", g.questionsPerRound());
        gate.put("rest_every_minutes", g.restEveryMinutes());
        gate.put("rest_minutes", g.restMinutes());
        gate.put("grade", g.grade());
        gate.put("bank_source", g.bankSource());
        gate.put("paused", g.paused());
        gate.put("pause_left_minutes", g.pauseLeftMinutes());
        gate.put("stars", g.stars());
        gate.put("free_passes", g.freePasses());
        gate.put("force_rest_pending", g.forceRestPending());
        o.put("gate", gate);

        JSONObject today = new JSONObject();
        today.put("watched_minutes", g.todayWatchedMinutes());
        today.put("quiz_left_minutes", Math.max(0, g.watchMinutesValue() - g.watchedMinutes()));
        today.put("rest_left_minutes", g.restEveryMinutes() > 0
                ? Math.max(0, g.restEveryMinutes() - g.restWatchedMinutes()) : -1);
        JSONArray subjects = g.todaySubjectStats();
        int answered = 0;
        int wrong = 0;
        for (int i = 0; i < subjects.length(); i++) {
            JSONObject s = subjects.getJSONObject(i);
            answered += s.optInt("answered");
            wrong += s.optInt("wrong");
        }
        today.put("answered", answered);
        today.put("correct", Math.max(0, answered - wrong));
        // 2.1.3：主动求助单独列，不混进 answered/wrong（家长在外面也要能看出
        // 「孩子是真不会」还是「题目超前没学过」）
        int[] sk = StatsStore.skipToday(ctx);
        today.put("skip_unknown", sk[0]);
        today.put("skip_not_learned", sk[1]);
        o.put("today", today);
        int[] sk30 = StatsStore.skipRange(ctx, 30);
        o.put("skip_30d_unknown", sk30[0]);
        o.put("skip_30d_not_learned", sk30[1]);

        // 7/30 天明细：手机页的趋势图与周报直接用这一份，避免两端算法不一致
        o.put("history", StatsStore.lastDays(ctx, 30));
        o.put("week_report", StatsStore.weekReport(ctx));
        // 2.1.12：把本机看到的订阅态回传，运维台可直接看到哪台到期
        o.put("sub_status", subState(ctx));
        return o;
    }

    // ────────────────────────── 命令执行 ──────────────────────────

    /**
     * 执行一条云端命令。必须在主线程执行——{@code force_rest} 要 startActivity，
     * 而且 GateState 的 prefs 写入与界面读取在同一进程，串到主线程最稳。
     */
    private static void applyCommand(final Context app, final JSONObject cmd) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            String op = cmd.optString("op", "");
            JSONObject args = cmd.optJSONObject("args");
            try {
                GateState g = GateState.get(app);
                if ("set_config".equals(op)) {
                    applyConfig(app, args);
                    g.refresh();
                } else if ("pause".equals(op)) {
                    int min = args == null ? 60 : args.optInt("minutes", 60);
                    g.setPauseMinutes(min);
                } else if ("force_rest".equals(op)) {
                    int min = args == null ? 10 : args.optInt("minutes", 10);
                    forceRestNow(app, g, min);
                } else if ("release".equals(op)) {
                    g.release();
                    g.releaseRest();
                    android.util.Log.i("GateDiag", "REMOTE release");
                } else {
                    android.util.Log.w("GateDiag", "REMOTE 未知命令 " + op);
                    return;
                }
                android.util.Log.i("GateDiag", "REMOTE exec " + op + " ok");
            } catch (Throwable t) {
                android.util.Log.w("GateDiag", "REMOTE exec " + op + " failed", t);
            }
        });
    }

    /**
     * 改规则。键名与取值范围和 {@code GateCommandReceiver} 完全一致，
     * 这样「广播改」与「手机改」落到同一份 prefs、同一套校验，不会出现两种行为。
     */
    private static void applyConfig(Context app, JSONObject args) {
        if (args == null) {
            return;
        }
        SharedPreferences cfg = app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE);
        SharedPreferences.Editor e = cfg.edit();
        putInt(e, args, "watch_minutes", 1, 600);
        putInt(e, args, "questions_per_round",
                GateState.MIN_QUESTIONS_PER_ROUND, GateState.MAX_QUESTIONS_PER_ROUND);
        putInt(e, args, "rest_minutes", 0, 240);
        putInt(e, args, "rest_every_minutes", 0, 600);
        putInt(e, args, "extra_cap", 0, 10);
        putString(e, args, "grade");
        putString(e, args, "bank_source");
        e.apply();
        GateState.get(app).refresh();
        android.util.Log.i("GateDiag", "REMOTE set_config applied");
    }

    private static void putInt(SharedPreferences.Editor e, JSONObject a, String key, int lo, int hi) {
        if (!a.has(key)) {
            return;
        }
        int v = a.optInt(key, -1);
        if (v >= lo && v <= hi) {
            e.putInt(key, v);
        }
    }

    private static void putString(SharedPreferences.Editor e, JSONObject a, String key) {
        String v = a.optString(key, "");
        if (!v.isEmpty()) {
            e.putString(key, v);
        }
    }

    /**
     * 强制停止观看：挂一次强制休息 + 立刻把休息页拉起来。
     *
     * <p>为什么不依赖 GateService 的 tick 去拉：tick 的休息分支有「答题优先」「away」
     * 等一串前置条件，家长在手机上按了按钮却要等半分钟才生效，体感就是「这功能没用」。
     * 这里直接 startActivity，和 tick 拉的是同一个 RestActivity、同一个 task 规则，
     * 所以结束后回原播放位置的行为完全一致。
     */
    private static void forceRestNow(Context app, GateState g, int minutes) {
        g.forceRest(minutes);
        android.content.Intent i = new android.content.Intent(app, RestActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // 2.9.x：改走 GateService.postFullScreen（fullScreenIntent 合法通道）。
        // 旧实现直接 app.startActivity(i)，孩子在第三方 App 时后台启动被静默丢弃，
        // 家长按「强制休息」无反应。fullScreenIntent 走 HIGH 通知渠道能顶起休息页。
        GateService.postFullScreen(app, "该休息眼睛了", "家长发起了强制休息", i, GateService.NOTI_REST);
    }
}
