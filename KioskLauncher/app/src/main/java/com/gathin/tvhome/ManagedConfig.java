package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import com.gathin.tvhome.sync.SignedJson;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;

/**
 * 2.1.4 OTA 路径 A：服务端下发的「托管配置包」。
 *
 * <h3>为什么需要它</h3>
 * 普通第三方应用（非系统签名 / 非 device owner / 非 root）**做不到静默安装 APK**，
 * 所以「改代码要上门」这件事没法靠 APK 自动升级解决。但绝大多数迭代其实是改配置：
 * 阈值、年级学期、学习进度、题库源。把这些做成服务端下发，就能**免上门**。
 *
 * <h3>通道</h3>
 * 电视每 30 秒轮询一次 {@code /api/v1/poll}，服务端在响应里带
 * {@code resource: {version, payload, sig}}。这里验签通过就写入 {@code gate_cfg}，
 * 复用家长设置那套读取逻辑（{@link GateState#loadConfig()}），零侵入。
 *
 * <h3>安全</h3>
 * <ul>
 *   <li><b>验签</b>：payload 用与题库同一套共享密钥做 HMAC-SHA256（{@link SignedJson}），
 *       隧道/公网侧被劫持也塞不进伪造规则。</li>
 *   <li><b>只升不降</b>：{@code version} 必须大于本地已应用版本，防止重放旧包回滚到
 *       有问题的配置。运维要回滚也得用一个更大的版本号。</li>
 *   <li><b>白名单 + 范围校验</b>：只认下面 9 个键，且数值必须在合法区间内 ——
 *       发错一个键不至于把闸门弄成「看 0 分钟就弹题」。</li>
 * </ul>
 *
 * <h3>语义</h3>
 * 托管配置是**覆盖式**的：发布后会把家长在电视上设的同名项盖掉一次。
 * 家长之后在电视上再改仍然有效（托管包只在版本变化时推一次），所以不会「家长改不动」。
 */
public final class ManagedConfig {

    private ManagedConfig() {
    }

    private static final String PREFS = "gate_managed";
    private static final String K_VERSION = "version";
    private static final String K_LAST_ERR = "last_err";
    private static final String K_LAST_OK_MS = "last_ok_ms";

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 已应用的托管配置版本（0 = 从没应用过）。 */
    public static int appliedVersion(Context ctx) {
        return prefs(ctx).getInt(K_VERSION, 0);
    }

    public static String lastError(Context ctx) {
        return prefs(ctx).getString(K_LAST_ERR, "");
    }

    public static long lastOkMs(Context ctx) {
        return prefs(ctx).getLong(K_LAST_OK_MS, 0L);
    }

    /**
     * 应用一份托管配置。
     *
     * @return true = 真的写入了新配置，调用方应当 {@code GateState.refresh()}
     */
    public static synchronized boolean apply(Context ctx, JSONObject res) {
        if (res == null) {
            return false;
        }
        int ver = res.optInt("version", 0);
        if (ver <= 0) {
            return false;
        }
        int local = appliedVersion(ctx);
        if (ver <= local) {
            return false;   // 只升不降：防重放旧包回滚
        }
        JSONObject payload = res.optJSONObject("payload");
        String sig = res.optString("sig", "");
        if (payload == null || sig.isEmpty()) {
            prefs(ctx).edit().putString(K_LAST_ERR, "缺 payload/sig").apply();
            return false;
        }
        try {
            byte[] canon = SignedJson.canonicalBytes(toNative(payload));
            if (!SignedJson.verify(SignedJson.SECRET, canon, sig)) {
                prefs(ctx).edit().putString(K_LAST_ERR, "验签失败 v=" + ver).apply();
                android.util.Log.w("GateDiag", "RESOURCE sig rejected v=" + ver);
                return false;
            }
        } catch (Throwable t) {
            prefs(ctx).edit()
                    .putString(K_LAST_ERR, "验签异常 " + t.getClass().getSimpleName())
                    .apply();
            android.util.Log.w("GateDiag", "RESOURCE verify failed", t);
            return false;
        }

        // 验签通过：写 gate_cfg，与家长设置同一份存储，现有读取逻辑全部生效。
        SharedPreferences cfg = ctx.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE);
        SharedPreferences.Editor e = cfg.edit();
        int keys = 0;
        keys += putInt(e, payload, "watch_minutes", 1, 600);
        keys += putInt(e, payload, "questions_per_round",
                GateState.MIN_QUESTIONS_PER_ROUND, GateState.MAX_QUESTIONS_PER_ROUND);
        keys += putInt(e, payload, "rest_every_minutes", 0, 600);
        keys += putInt(e, payload, "rest_minutes", 0, 240);
        keys += putInt(e, payload, "learned_order",
                GateState.MIN_LEARNED_ORDER, GateState.MAX_LEARNED_ORDER);
        keys += putString(e, payload, "grade");
        keys += putString(e, payload, "term");
        keys += putString(e, payload, "bank_source");
        keys += putString(e, payload, "quiz_url");
        e.apply();

        prefs(ctx).edit()
                .putInt(K_VERSION, ver)
                .putLong(K_LAST_OK_MS, System.currentTimeMillis())
                .remove(K_LAST_ERR)
                .apply();
        android.util.Log.i("GateDiag", "RESOURCE applied v=" + ver + " keys=" + keys);
        return true;
    }

    private static int putInt(SharedPreferences.Editor e, JSONObject a, String key, int lo, int hi) {
        if (!a.has(key)) {
            return 0;
        }
        int v = a.optInt(key, Integer.MIN_VALUE);
        if (v < lo || v > hi) {
            android.util.Log.w("GateDiag", "RESOURCE 忽略越界 " + key + "=" + v);
            return 0;
        }
        e.putInt(key, v);
        return 1;
    }

    private static int putString(SharedPreferences.Editor e, JSONObject a, String key) {
        if (!a.has(key)) {
            return 0;
        }
        String v = a.optString(key, "");
        e.putString(key, v);
        return 1;
    }

    /** JSONObject → SignedJson 要的 native 结构（键自然序，与 Java/Python 两端一致）。
     *  2.1.6 起也供 {@link ApkUpdater} 验 APK 元数据，所以放开为 public。 */
    public static Object toNative(Object o) {
        if (o == null || o == JSONObject.NULL) {
            return null;
        }
        if (o instanceof JSONObject) {
            JSONObject jo = (JSONObject) o;
            TreeMap<String, Object> m = new TreeMap<>();
            Iterator<String> it = jo.keys();
            while (it.hasNext()) {
                String k = it.next();
                m.put(k, toNative(jo.opt(k)));
            }
            return m;
        }
        if (o instanceof JSONArray) {
            JSONArray ja = (JSONArray) o;
            List<Object> list = new ArrayList<>(ja.length());
            for (int i = 0; i < ja.length(); i++) {
                list.add(toNative(ja.opt(i)));
            }
            return list;
        }
        if (o instanceof Number) {
            return ((Number) o).longValue();
        }
        if (o instanceof Boolean || o instanceof String) {
            return o;
        }
        return String.valueOf(o);
    }
}
