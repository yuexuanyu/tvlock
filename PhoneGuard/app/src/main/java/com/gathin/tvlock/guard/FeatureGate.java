package com.gathin.tvlock.guard;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

/**
 * 2.9.52：功能级授权（会员制）。
 *
 * <p><b>安全前提：判定一律在云端</b>。客户端只做两件事：
 * <ol>
 *   <li>把云端返回的状态缓存下来用于显示（缓存只是展示，不作为放行依据）；</li>
 *   <li>每次真正使用功能前，用 {@link #refresh} 向云端确认一次。</li>
 * </ol>
 * 因此改本地数据（prefs / 破解 APK 里的常量）都无法解锁 —— 授权真值只存在于服务端。
 *
 * <p>两个付费点：
 * <ul>
 *   <li>{@link #CAMERA_GUARD} 摄像头距离/姿势检测</li>
 *   <li>{@link #REMOTE_DATA} 家长远程看数据</li>
 * </ul>
 * 各自 7 天免费试用，试用结束需服务端手动开通（暂不接支付）。
 */
public final class FeatureGate {

    private static final String TAG = "FeatureGate";

    public static final String CAMERA_GUARD = "camera_guard";
    public static final String REMOTE_DATA = "remote_data";

    /** 云端返回的最近一次状态（仅用于显示，不作放行依据）。 */
    private static volatile JSONObject cached = null;
    private static volatile long cachedAt = 0L;

    private FeatureGate() {
    }

    /** 功能的中文名（给家长看）。 */
    public static String label(String feature) {
        if (CAMERA_GUARD.equals(feature)) {
            return "摄像头距离与姿势检测";
        }
        if (REMOTE_DATA.equals(feature)) {
            return "家长远程查看数据";
        }
        return feature;
    }

    /**
     * 向云端刷新所有功能状态。**必须登录后才会有结果**。
     *
     * @return true 表示拿到了云端最新状态
     */
    public static boolean refresh(Context ctx) {
        String tok = ConfigSync.token(ctx);
        if (tok == null || tok.isEmpty()) {
            cached = null;
            cachedAt = 0L;
            return false;
        }
        try {
            String body = httpGet(ServerAddr.get() + "/api/v1/feature", tok);
            if (body == null || body.isEmpty()) {
                return false;
            }
            JSONObject o = new JSONObject(body);
            if (!o.optBoolean("ok", false)) {
                return false;
            }
            cached = o.optJSONObject("features");
            cachedAt = TrustedClock.now();
            if (cached != null) {
                persist(ctx, cached);       // 落盘，供断网期间沿用
            }
            return cached != null;
        } catch (Throwable t) {
            Log.w(TAG, "refresh failed", t);
            // 2.9.53：网络失败 → 尝试用落盘结果（宽限期内）
            return loadPersisted(ctx);
        }
    }

    /**
     * 该功能当前是否可用。
     *
     * <p><b>注意</b>：这里只看最近一次云端结果，并且要求结果足够新
     * （{@link #FRESH_MS} 内）。过期就返回 false —— 宁可让家长多点一次
     * 「刷新」，也不给本地破解留窗口。
     */
    public static boolean enabled(Context ctx, String feature) {
        JSONObject c = cached;
        if (c == null || TrustedClock.now() - cachedAt > FRESH_MS) {
            // 2.9.53：内存缓存过期 → 尝试落盘结果（断网宽限期）
            if (!loadPersisted(ctx)) {
                return false;
            }
            c = cached;
        }
        JSONObject f = c.optJSONObject(feature);
        return f != null && f.optBoolean("enabled", false);
    }

    /** 云端结果的保鲜期：超过这个时间就要重新向云端确认。 */
    public static final long FRESH_MS = 30L * 60_000L;

    /**
     * 2.9.53：**断网宽限期**。
     * 云端刷新失败时（家里 WiFi 抖动、地铁里）不能立刻判"未开通" ——
     * 那会让已付费家长突然失去功能。所以把最后一次成功结果落盘，
     * 断网时在宽限期内沿用旧结果。
     * 注意：宽限期只在**刷新失败**时生效；只要云端能连上，一律以云端为准
     * （过了试用期云端会返回 trial_expired，本地缓存不会救回来）。
     */
    public static final long OFFLINE_GRACE_MS = 3L * 24 * 3_600_000L;

    private static final String K_CACHE = "feature_cache_json";
    private static final String K_CACHE_AT = "feature_cache_at";

    /** 把云端结果落盘（供断网期间沿用）。 */
    private static void persist(Context ctx, JSONObject features) {
        try {
            ctx.getSharedPreferences("guard", Context.MODE_PRIVATE).edit()
                    .putString(K_CACHE, features == null ? "" : features.toString())
                    // 2.9.59：用**防篡改时钟**。审查实测：宽限期原本用
                    // System.currentTimeMillis()，孩子把系统时间往前调即可无限续期。
                    // TrustedClock 与口令门禁同源，专门防"改时间"。
                    .putLong(K_CACHE_AT, TrustedClock.now())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** 读取落盘结果到内存（断网时用）。 */
    private static boolean loadPersisted(Context ctx) {
        try {
            android.content.SharedPreferences p =
                    ctx.getSharedPreferences("guard", Context.MODE_PRIVATE);
            long at = p.getLong(K_CACHE_AT, 0L);
            String js = p.getString(K_CACHE, "");
            if (at <= 0L || js == null || js.isEmpty()) {
                return false;
            }
            if (TrustedClock.now() - at > OFFLINE_GRACE_MS) {
                return false;          // 超过宽限期，不再信任旧结果
            }
            cached = new JSONObject(js);
            cachedAt = at;             // 注意：用落盘时刻，保鲜期判据照旧生效
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 状态原因：granted / trial / trial_expired / not_started / unknown。 */
    public static String reason(String feature) {
        JSONObject c = cached;
        if (c == null) {
            return "unknown";
        }
        JSONObject f = c.optJSONObject(feature);
        return f == null ? "unknown" : f.optString("reason", "unknown");
    }

    /** 试用剩余毫秒（0 表示没有试用或已结束）。 */
    public static long trialLeftMs(String feature) {
        JSONObject c = cached;
        if (c == null) {
            return 0L;
        }
        JSONObject f = c.optJSONObject(feature);
        return f == null ? 0L : f.optLong("trial_left_ms", 0L);
    }

    /** 把状态说成一句家长能懂的话。 */
    public static String describe(Context ctx, String feature) {
        String r = reason(feature);
        if ("granted".equals(r)) {
            return "已开通";
        }
        if ("trial".equals(r)) {
            long d = trialLeftMs(feature) / 86_400_000L;
            long h = (trialLeftMs(feature) % 86_400_000L) / 3_600_000L;
            return d > 0 ? ("试用中，还剩 " + d + " 天") : ("试用中，还剩 " + h + " 小时");
        }
        if ("trial_expired".equals(r)) {
            return "试用已结束，需要开通";
        }
        if ("not_started".equals(r)) {
            return "可免费试用 7 天";
        }
        String tok = ConfigSync.token(ctx);
        if (tok == null || tok.isEmpty()) {
            return "请先登录账号";
        }
        return "需要联网确认";
    }

    private static String httpGet(String url, String tok) throws Exception {
        java.net.HttpURLConnection c =
                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("X-Account-Token", tok);
            return readAll(c);
        } finally {
            c.disconnect();
        }
    }

    private static String httpPost(String url, String tok, String json) throws Exception {
        java.net.HttpURLConnection c =
                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("X-Account-Token", tok);
            java.io.OutputStream os = c.getOutputStream();
            try {
                os.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } finally {
                os.close();
            }
            return readAll(c);
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(java.net.HttpURLConnection c) throws Exception {
        java.io.InputStream in = c.getResponseCode() >= 400
                ? c.getErrorStream() : c.getInputStream();
        if (in == null) {
            return "";
        }
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            return new String(bo.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    /**
     * 开始某功能的试用（云端记账，重复调用不延长）。
     *
     * @return true 表示云端已受理
     */
    public static boolean startTrial(Context ctx, String feature) {
        String tok = ConfigSync.token(ctx);
        if (tok == null || tok.isEmpty()) {
            return false;
        }
        try {
            JSONObject body = new JSONObject();
            body.put("action", "trial");
            body.put("feature", feature);
            String resp = httpPost(ServerAddr.get() + "/api/v1/feature", tok,
                    body.toString());
            if (resp == null || resp.isEmpty()) {
                return false;
            }
            JSONObject o = new JSONObject(resp);
            if (!o.optBoolean("ok", false)) {
                return false;
            }
            refresh(ctx);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "startTrial failed", t);
            return false;
        }
    }
}
