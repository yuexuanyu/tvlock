package com.gathin.tvlock.guard;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/**
 * 监护人知情同意（P0-2 儿童个人信息合规）。
 *
 * <h2>为什么需要</h2>
 * 应用会处理儿童个人信息（设备使用情况、应用使用时长、游戏识别、答题记录、账号绑定关系）。
 * 依据《个人信息保护法》第 31 条与《儿童个人信息网络保护规定》，处理不满十四周岁未成年人
 * 个人信息必须取得监护人「明示同意」并留存记录。本类负责：
 * <ul>
 *   <li>拉取服务端隐私政策摘要（{@code GET /api/v1/privacy}，公开接口）；</li>
 *   <li>本地留存监护人同意记录（版本 + 时间 + 方式），这是设备侧合规留痕；</li>
 *   <li>若已登录，再把同意同步到服务端（{@code POST /api/v1/consent}），便于账号级审计。</li>
 * </ul>
 *
 * <h2>版本演进</h2>
 * 隐私政策更新（服务端 {@code PRIVACY_VERSION} 变化）后，本地未同步到该版本即视为「需要重新同意」。
 * 离线时退化为内置兜底文本与兜底版本号，保证首启一定能弹、且记录不丢。
 */
public final class ConsentSync {

    private static final String PREFS = "guard_consent";
    private static final String KEY_VERSION = "version";
    private static final String KEY_TS = "ts";
    private static final String KEY_METHOD = "method";
    private static final String METHOD = "app_first_launch";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int TIMEOUT = 12000;

    /** 与服务端 PRIVACY_VERSION、docs/40 对齐；联网取不到时用于兜底记录。 */
    static final String FALLBACK_VERSION = "2026-11-09";

    /** 兜底隐私摘要（与服务端 PRIVACY_TEXT / docs/40 口径一致）。联网成功优先用服务端文本。 */
    static final String FALLBACK_TEXT =
            "本应用用于帮助家长引导孩子健康使用手机/电视。\n\n"
            + "我们收集的个人信息：\n"
            + "· 设备使用情况与时长、被识别为游戏的应用及使用时长；\n"
            + "· 孩子的答题记录与学习进度（仅学习类数据）；\n"
            + "· 您登录后产生的账号、设备绑定关系与配置。\n\n"
            + "我们如何保护：数据默认仅保存在本设备；登录后配置经加密通道同步到您本人的账号；"
            + "服务端不主动共享给第三方。\n\n"
            + "您的权利：作为监护人，您可以随时查看、更正或删除相关数据，并注销账号"
            + "（服务端「账号注销」会级联删除该账号下全部儿童数据）。\n\n"
            + "数据存储期限：未登录时数据仅留在本机；登录后的数据在您注销前保留，注销后立即删除。\n\n"
            + "本应用仅以「家长侧载安装」方式交付，不上架应用商店。";

    private ConsentSync() {
    }

    /** 本地已记录的同意版本；未记录返回空串。 */
    public static String localVersion(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_VERSION, "");
    }

    /** 是否本地尚未记录任何同意（首启必弹）。 */
    public static boolean needsConsent(Context ctx) {
        return localVersion(ctx).isEmpty();
    }

    /**
     * 拉取服务端隐私政策。返回 {@code [version, text]}，失败返回 null（调用方用兜底）。
     * 该接口公开、无需登录。
     */
    public static String[] fetchPrivacy(Context ctx) {
        try {
            String resp = httpGet(ConfigSync.serverBase(ctx) + "/api/v1/privacy");
            JSONObject r = new JSONObject(resp);
            if (!r.optBoolean("ok")) {
                return null;
            }
            return new String[]{r.optString("version", FALLBACK_VERSION),
                    r.optString("text", FALLBACK_TEXT)};
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 记录监护人同意：本地必定写入；若已登录则同步到服务端（尽力而为，失败不影响本地留痕）。
     */
    public static void record(Context ctx, String version) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_VERSION, version)
                .putLong(KEY_TS, System.currentTimeMillis())
                .putString(KEY_METHOD, METHOD)
                .apply();
        String tok = ConfigSync.token(ctx);
        if (!tok.isEmpty()) {
            try {
                JSONObject b = new JSONObject();
                b.put("version", version);
                b.put("method", METHOD);
                httpPost(ConfigSync.serverBase(ctx) + "/api/v1/consent", b.toString(), tok);
            } catch (Throwable ignored) {
                // 服务端同步失败不影响本地合规留痕；下次登录/同步时可补
            }
        }
    }

    /**
     * 已同意过的情况下，联网核对版本；若服务端版本已更新而本地未同步，则清除本地记录，
     * 下次冷启动重新弹窗征求同意（本次不阻塞）。
     */
    public static void refreshIfStale(Context ctx) {
        String local = localVersion(ctx);
        if (local.isEmpty()) {
            return;
        }
        try {
            String[] p = fetchPrivacy(ctx);
            if (p != null && !p[0].equals(local)) {
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().remove(KEY_VERSION).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) {
                return "";
            }
            return readAll(in);
        } finally {
            c.disconnect();
        }
    }

    private static String httpPost(String url, String json, String tok) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("X-Account-Token", tok);
            java.io.OutputStream os = c.getOutputStream();
            try {
                os.write(json.getBytes(UTF8));
            } finally {
                os.close();
            }
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) {
                return "";
            }
            return readAll(in);
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        in.close();
        return new String(bos.toByteArray(), UTF8);
    }
}
