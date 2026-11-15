package com.gathin.tvlock.guard;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/**
 * 手机端远程通道：每 30 秒向服务端报一次状态，顺手取回待执行命令。
 *
 * <h2>为什么要它</h2>
 * 电视在客厅，家长在公司也能暂停、强制休息、改规则。手机是孩子的随身设备，
 * 更需要这条通道 —— 否则「同一个账号统一管控」只覆盖了电视。
 *
 * <h2>和电视的区别</h2>
 * 电视用 ECDSA 设备密钥验签，手机没有那套绑定流程，直接用账号会话 token。
 * 服务端给手机分配一个伪设备号 {@code phone:<account_id>} 复用命令队列。
 *
 * <h2>支持的命令</h2>
 * <ul>
 *   <li>{@code set_config} —— 改规则（同时会覆盖本地）</li>
 *   <li>{@code pause} —— 免打扰 N 分钟</li>
 *   <li>{@code force_rest} —— 立刻弹护眼休息</li>
 *   <li>{@code release} —— 临时放行一轮</li>
 * </ul>
 */
public final class RemoteSync {

    private static final String TAG = "RemoteSync";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int TIMEOUT = 12000;

    private RemoteSync() {
    }

    /** 上报状态 + 取命令。返回服务端下发的配置（可能为空），失败返回 null。 */
    public static JSONObject poll(Context ctx) {
        String tok = ConfigSync.token(ctx);
        if (tok.isEmpty()) {
            return null;
        }
        try {
            JSONObject body = new JSONObject();
            body.put("status", snapshot(ctx));
            String resp = post(ConfigSync.serverBase(ctx) + "/api/v1/phone/poll",
                    body.toString(), tok);
            JSONObject r = new JSONObject(resp);
            if (!r.optBoolean("ok")) {
                return null;
            }
            // 2.6.1：只有服务端确认把崩溃写入 append-only 历史表才清本地记录。
            // 旧版只要 ok:true 就 drain，而服务端当时用 INSERT OR REPLACE 覆盖快照，
            // 下一次心跳会把崩溃抹掉 —— 这正是 only_crash=1 长期 0 条的根因。
            if (AppCrash.pending(ctx).length() > 0 && r.optBoolean("crash_ack", false)) {
                AppCrash.drain(ctx);
            }
            JSONObject cfg = r.optJSONObject("config");
            // 2.6.1：poll 返回的配置要真正应用（旧版两处调用方都丢弃返回值，
            // 导致网页端改规则手机永远收不到）。按 rev 做 LWW，见 ConfigSync.apply。
            if (cfg != null) {
                ConfigSync.apply(ctx, cfg);
            }
            JSONArray cmds = r.optJSONArray("commands");
            if (cmds != null) {
                for (int i = 0; i < cmds.length(); i++) {
                    JSONObject c = cmds.optJSONObject(i);
                    if (c != null) {
                        handle(ctx, c.optString("op", ""), c.optJSONObject("args"));
                    }
                }
            }
            return cfg;
        } catch (Throwable e) {
            Log.w(TAG, "poll 失败: " + e);
            return null;
        }
    }

    private static void handle(Context ctx, String op, JSONObject args) {
        if (op == null) {
            return;
        }
        try {
            switch (op) {
                case "set_config":
                    if (args != null) {
                        ConfigSync.apply(ctx, args);
                    }
                    break;
                case "pause": {
                    int m = args == null ? 30 : args.optInt("minutes", 30);
                    GuardState.pauseFor(ctx, Math.max(1, m));
                    break;
                }
                case "force_rest":
                    RestOverlay.show(ctx);
                    break;
                case "release":
                    GuardState.releaseRound(ctx);
                    break;
                default:
                    Log.w(TAG, "未知命令 " + op);
            }
            Log.i(TAG, "已执行远程命令: " + op);
        } catch (Throwable e) {
            Log.w(TAG, "执行命令失败 " + op, e);
        }
    }

    /** 拉账号下的设备清单（电视 + 本机状态 + 订阅状态）。失败返回 null。 */
    public static JSONObject fetchDevices(Context ctx) {
        String tok = ConfigSync.token(ctx);
        if (tok.isEmpty()) {
            return null;
        }
        try {
            return new JSONObject(get(ConfigSync.serverBase(ctx) + "/api/v1/devices", tok));
        } catch (Throwable e) {
            Log.w(TAG, "fetchDevices 失败: " + e);
            return null;
        }
    }

    /** 给某台设备下命令。成功返回 null，失败返回错误文案。 */
    public static String sendCmd(Context ctx, String device, String op, JSONObject args) {
        String tok = ConfigSync.token(ctx);
        if (tok.isEmpty()) {
            return "未登录";
        }
        try {
            JSONObject body = new JSONObject();
            body.put("device", device);
            body.put("op", op);
            body.put("args", args == null ? new JSONObject() : args);
            JSONObject r = new JSONObject(post(ConfigSync.serverBase(ctx) + "/api/v1/cmd",
                    body.toString(), tok));
            if (!r.optBoolean("ok")) {
                return r.optString("error", "下发失败");
            }
            return null;
        } catch (Throwable e) {
            return String.valueOf(e);
        }
    }

    /** 上报给管理端看的状态快照。 */
    public static JSONObject snapshot(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", GuardState.enabled(ctx));
            o.put("paused", GuardState.paused(ctx));
            o.put("used_minutes", GuardState.usedMs(ctx) / 60000L);
            o.put("today_minutes", GuardState.todayMs(ctx) / 60000L);
            o.put("rounds_today", GuardState.todayAnswered(ctx));
            o.put("left_minutes", GuardState.leftMs(ctx) / 60000L);
            o.put("game_debt", GuardState.gameDebt(ctx));
            o.put("grade", GuardState.grade(ctx));
            o.put("quiz_bank", QuestionBank.poolSize());
            o.put("ts", System.currentTimeMillis() / 1000L);
            // 2.3.3：把上次留下的崩溃栈随状态一起报上去。服务端存进 phone_status，
            // 开发端可以从 /admin/phone-status 拉取，不需要连手机。
            String crash = AppCrash.pending(ctx);
            if (!crash.isEmpty()) {
                o.put("crash", crash);
            }
            o.put("heartbeat_ago_s", GuardState.heartbeatAgoMs(ctx) / 1000L);
            o.put("cam_on", GuardState.camOn(ctx));
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static String get(String url, String tok) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            c.setRequestProperty("X-Account-Token", tok);
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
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
            c.setRequestProperty("X-Account-Token", tok);
            OutputStream os = c.getOutputStream();
            try {
                os.write(json.getBytes(UTF8));
            } finally {
                os.close();
            }
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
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
        } finally {
            c.disconnect();
        }
    }
}
