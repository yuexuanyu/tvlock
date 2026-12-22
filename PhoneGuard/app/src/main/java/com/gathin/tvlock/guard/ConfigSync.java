package com.gathin.tvlock.guard;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/**
 * 账号级统一配置同步。
 *
 * <h2>为什么要这个</h2>
 * 家长在电视、手机网页、手机 App 上改规则，应该是一份配置、处处生效。
 * 服务端 `account_config` 表存的就是这份配置，电视通过命令队列拿，
 * 手机通过 {@code /api/v1/config} 直接读写。
 *
 * <h2>认证</h2>
 * 手机端没有 Cookie，用登录返回的会话 token 放在 {@code X-Account-Token} 头里。
 *
 * <h2>同步方向</h2>
 * <ul>
 *   <li>启动时 {@link #pull}：把服务端配置拉下来覆盖本地（服务端为准）</li>
 *   <li>家长保存规则时 {@link #push}：本地改动写回服务端，服务端再推给电视</li>
 * </ul>
 */
public final class ConfigSync {

    private static final String TAG = "ConfigSync";
    private static final String PREFS = "guard";
    private static final String KEY_TOKEN = "account_token";
    private static final String KEY_USER = "account_user";
    private static final String KEY_LAST = "config_last_sync";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int TIMEOUT = 12000;

    private ConfigSync() {
    }

    /**
     * 会话过期专用异常：带 token 的请求收到 401 时抛出，用于上层触发登出。
     * 不带 token 的登录/注册请求收到 401（密码错）**不**抛，照常读 body 展示错误。
     */
    private static final class AuthExpiredException extends Exception {
        AuthExpiredException() {
            super("登录已过期，请重新登录");
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String token(Context ctx) {
        return prefs(ctx).getString(KEY_TOKEN, "");
    }

    public static String user(Context ctx) {
        return prefs(ctx).getString(KEY_USER, "");
    }

    public static boolean loggedIn(Context ctx) {
        return token(ctx).length() > 0;
    }

    public static String lastSync(Context ctx) {
        return prefs(ctx).getString(KEY_LAST, "尚未同步");
    }

    public static void logout(Context ctx) {
        // 2.9.69：必须连 kid_* 一起清。否则换账号登录后本地 child_id 还指向
        // 上一个账号的孩子，闯关请求会 403「孩子档案无效」，用户完全不知道为什么。
        prefs(ctx).edit().remove(KEY_TOKEN).remove(KEY_USER)
                .remove("kid_child_id").remove("kid_nickname")
                .remove("kid_avatar").remove("kid_grade")
                .remove("kid_checkin_day").remove("kid_checkin_done")
                .remove("kid_checkin_settled").remove("kid_checkin_flags")
                .apply();
    }

    // ── 2.9.68：闯关 + 排行榜 ──────────────────────────────
    public static String challengePost(Context ctx, String path, String json) throws Exception {
        try {
            return post(base(ctx) + path, json, token(ctx));
        } catch (AuthExpiredException e) {
            logout(ctx);
            throw e;
        }
    }

    public static String challengeGet(Context ctx, String path) throws Exception {
        try {
            return get(base(ctx) + path, token(ctx));
        } catch (AuthExpiredException e) {
            logout(ctx);
            throw e;
        }
    }

    /** 2.9.68：会员中心用 —— 拉取订阅状态（走 devices 接口，它带 subscription）。 */
    public static String getForMembership(Context ctx) throws Exception {
        try {
            return get(base(ctx) + "/api/v1/devices", token(ctx));
        } catch (AuthExpiredException e) {
            logout(ctx);
            throw e;
        }
    }

    static String serverBase(Context ctx) {
        return base(ctx);
    }

    private static String base(Context ctx) {
        String u = ServerAddr.ALLOW_OVERRIDE
                ? prefs(ctx).getString("server_url", "") : "";
        if (u == null || u.trim().isEmpty()) {
            u = GuardState.DEFAULT_SERVER;
        }
        return u.trim().endsWith("/") ? u.trim().substring(0, u.trim().length() - 1) : u.trim();
    }

    /**
     * 2.9.68：注册账号并保存会话。返回错误文案，成功返回 null。
     * 可选绑定码（电视扫码卡上的码），留空也能注册。
     */
    public static String register(Context ctx, String user, String pw, String code) {
        try {
            JSONObject req = new JSONObject();
            req.put("username", user);
            req.put("password", pw);
            req.put("code", code == null ? "" : code);
            String body = post(base(ctx) + "/api/v1/register", req.toString(), null);
            JSONObject r = new JSONObject(body);
            String tok = r.optString("token", "");
            if (tok.isEmpty()) {
                return r.optString("error", "注册失败");
            }
            prefs(ctx).edit()
                    .putString(KEY_TOKEN, tok)
                    .putString(KEY_USER, r.optString("account", user))
                    .apply();
            String warn = r.optString("warning", "");
            return warn.isEmpty() ? null : warn;   // 有警告也算成功
        } catch (Throwable e) {
            return e == null ? "注册失败" : e.getMessage();
        }
    }

    /** 登录并保存会话 token。返回错误文案，成功返回 null。 */
    public static String login(Context ctx, String user, String pw) {
        try {
            JSONObject req = new JSONObject();
            req.put("username", user);
            req.put("password", pw);
            String body = post(base(ctx) + "/api/v1/login", req.toString(), null);
            JSONObject r = new JSONObject(body);
            String tok = r.optString("token", "");
            if (tok.isEmpty()) {
                return r.optString("error", "登录失败");
            }
            prefs(ctx).edit()
                    .putString(KEY_TOKEN, tok)
                    .putString(KEY_USER, r.optString("account", user))
                    .apply();
            return null;
        } catch (Throwable e) {
            return shortReason(e);
        }
    }

    /** 拉服务端配置并覆盖本地。返回错误文案，成功返回 null。 */
    public static String pull(Context ctx) {
        String tok = token(ctx);
        if (tok.isEmpty()) {
            return "未登录";
        }
        try {
            String body = get(base(ctx) + "/api/v1/config", tok);
            JSONObject r = new JSONObject(body);
            if (!r.optBoolean("ok")) {
                return r.optString("error", "拉取失败");
            }
            JSONObject cfg = r.optJSONObject("config");
            if (cfg != null) {
                apply(ctx, cfg);
            }
            int devs = r.optJSONArray("devices") == null ? 0 : r.optJSONArray("devices").length();
            prefs(ctx).edit().putString(KEY_LAST,
                    stamp() + " 已同步（账号下 " + devs + " 台电视）").apply();
            return null;
        } catch (Throwable e) {
            return shortReason(e);
        }
    }

    /** 把本地改动写回服务端。patch 只带要改的字段。 */
    public static String push(Context ctx, JSONObject patch) {
        String tok = token(ctx);
        if (tok.isEmpty()) {
            return "未登录";
        }
        try {
            String body = post(base(ctx) + "/api/v1/config", patch.toString(), tok);
            JSONObject r = new JSONObject(body);
            if (!r.optBoolean("ok")) {
                return r.optString("error", "保存失败");
            }
            prefs(ctx).edit().putString(KEY_LAST, stamp() + " 已同步到云端").apply();
            return null;
        } catch (Throwable e) {
            return shortReason(e);
        }
    }

    /** 把服务端配置套到本地状态上。字段名与服务端 account_config 一致。 */
    /**
     * 应用服务端配置。
     *
     * <p>2.6.1 修「改了不生效」的结构性根因：旧版靠 `updated_at` 与本地 10 分钟
     * 时间窗做覆盖仲裁，而服务端从不写 `updated_at` → 启发式恒真、且只护 3/9 字段，
     * 一次 set_config 会「部分生效」产生两端不一致。现在改用服务端单调递增的
     * {@code rev} 做 last-write-wins：只有远程 rev 更新才**全量**应用 9 个键。
     * 兼容老信封：没有 rev 时退回旧 cfg 字典格式。
     */
    public static void apply(Context ctx, JSONObject envelope) {
        JSONObject cfg = envelope;
        long remoteRev = envelope.optLong("rev", -1L);
        if (envelope.has("cfg") && envelope.optJSONObject("cfg") != null) {
            cfg = envelope.optJSONObject("cfg");
        }
        if (remoteRev >= 0L && remoteRev <= GuardState.configRev(ctx)) {
            return;                       // 本地这份不比服务端旧，不覆盖
        }
        try {
            String g = cfg.optString("grade", "");
            if (!g.isEmpty()) {
                GuardState.setGrade(ctx, g);
                QuestionBank.setAppContext(ctx);
                QuestionBank.setGrade(g);
            }
            org.json.JSONArray subs = cfg.optJSONArray("subjects");
            if (subs != null) {
                java.util.Set<String> set = new java.util.HashSet<>();
                for (int i = 0; i < subs.length(); i++) {
                    String x = subs.optString(i, "");
                    if (!x.isEmpty()) {
                        set.add(x);
                    }
                }
                GuardState.setSubjects(ctx, set);
                QuestionBank.setSubjects(set);
            }
            if (cfg.has("watch_minutes")) {
                GuardState.setWatchMinutes(ctx, cfg.optInt("watch_minutes"));
            }
            if (cfg.has("questions_per_round")) {
                GuardState.setQuestionsPerRound(ctx, cfg.optInt("questions_per_round"));
            }
            if (cfg.has("rest_every_minutes")) {
                GuardState.setRestEveryMinutes(ctx, cfg.optInt("rest_every_minutes"));
            }
            if (cfg.has("rest_minutes")) {
                GuardState.setRestMinutes(ctx, cfg.optInt("rest_minutes"));
            }
            if (cfg.has("game_minutes_per")) {
                GuardState.setGameMinutesPer(ctx, cfg.optInt("game_minutes_per"));
            }
            if (cfg.has("game_questions_per")) {
                GuardState.setGameQuestionsPer(ctx, cfg.optInt("game_questions_per"));
            }
            if (cfg.has("game_control")) {
                GuardState.setGameControl(ctx, cfg.optBoolean("game_control"));
            }
            if (remoteRev >= 0L) {
                GuardState.setConfigRev(ctx, remoteRev);
            }
            // card-19102c7e：服务端账号可能存着测试期短值（3/2/1），一次新 rev 的下发
            // 会把本地刚迁移好的 45/5/30/10 又盖回去。套完服务端配置立刻再跑一次迁移，
            // 保证最终落点始终是交付默认。
            GuardState.applyDeliveryRules(ctx);
        } catch (Throwable e) {
            Log.w(TAG, "apply 失败", e);
        }
    }

    /** 把本地当前规则打包成 patch。 */
    public static JSONObject localPatch(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("grade", GuardState.grade(ctx));
            org.json.JSONArray subs = new org.json.JSONArray();
            for (String x : GuardState.subjects(ctx)) {
                subs.put(x);
            }
            o.put("subjects", subs);
            o.put("watch_minutes", GuardState.watchMinutes(ctx));
            o.put("questions_per_round", GuardState.questionsPerRound(ctx));
            o.put("rest_every_minutes", GuardState.restEveryMinutes(ctx));
            o.put("rest_minutes", GuardState.restMinutes(ctx));
            o.put("game_minutes_per", GuardState.gameMinutesPer(ctx));
            o.put("game_questions_per", GuardState.gameQuestionsPer(ctx));
            o.put("game_control", GuardState.gameControl(ctx));
        } catch (Throwable ignored) {
        }
        return o;
    }

    // ---------------------------------------------------------------- 网络

    private static String get(String url, String tok) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            c.setRequestProperty("X-Account-Token", tok);
            return readAll(c, tok != null && !tok.isEmpty());
        } finally {
            c.disconnect();
        }
    }

    private static String post(String url, String json, String tok) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            boolean authed = tok != null && !tok.isEmpty();
            if (authed) {
                c.setRequestProperty("X-Account-Token", tok);
            }
            OutputStream os = c.getOutputStream();
            try {
                os.write(json.getBytes(UTF8));
            } finally {
                os.close();
            }
            return readAll(c, authed);
        } finally {
            c.disconnect();
        }
    }

    /**
     * 读响应体。auth=true 且服务端回 401 时，抛 {@link AuthExpiredException}，
     * 由调用方决定是否登出；登录/注册（auth=false）的 401 是「密码错」，照常读 body。
     */
    private static String readAll(HttpURLConnection c, boolean auth) throws Exception {
        int code = c.getResponseCode();
        if (auth && code == 401) {
            throw new AuthExpiredException();
        }
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) {
            return "";
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), UTF8);
        } finally {
            in.close();
        }
    }

    private static String stamp() {
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(new java.util.Date());
    }

    private static String shortReason(Throwable e) {
        String m = e.getMessage();
        if (m == null) {
            m = e.getClass().getSimpleName();
        }
        return m.length() > 60 ? m.substring(0, 60) : m;
    }
}
