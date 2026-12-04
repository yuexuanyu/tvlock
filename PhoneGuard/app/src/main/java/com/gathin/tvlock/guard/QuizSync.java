package com.gathin.tvlock.guard;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 在线题库同步（和电视端 QuestionSync 同一套协议）。
 *
 * <h2>为什么手机也走拉取</h2>
 * 题库放服务端一份，各端拉同一份 —— 加一道题不用重新发三个包。
 *
 * <h2>校验</h2>
 * 服务端下发的 JSON 形如 {@code {version, count, questions:[...], sig}}，
 * {@code sig = hex_lower(HMAC_SHA256(SECRET, canonical(questions)))}。
 * 手机端用同一套 canonical 序列化重算一遍，对不上就丢弃。
 * canonical 规则：对象键按字典序、无空格、字符串按 JSON 转义 —— 与服务端
 * {@code remote_server._canon} 逐字节一致。
 *
 * <h2>取数优先级</h2>
 * <ol>
 *   <li>{@code filesDir/questions-remote.json} —— 验签通过的远程题库</li>
 *   <li>{@link QuestionBank} 内置兜底</li>
 * </ol>
 */
public final class QuizSync {

    private static final String TAG = "QuizSync";
    private static final String CACHE_NAME = "questions-remote.json";
    private static final int MIN_QUESTIONS = 20;
    private static final long MIN_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** 与电视端 SignedJson.SECRET_HEX 一致。 */
    private static final String SECRET_HEX =
            // 开源说明：密钥由 gradle 注入，仓库里是占位符。
            BuildConfig.OTA_SECRET_HEX;

    private static final String PREFS = "guard";
    private static final String KEY_URL = "quiz_url";
    private static final String KEY_LAST_SYNC = "quiz_last_sync";
    private static final String KEY_ETAG = "quiz_etag";
    private static final String KEY_COUNT = "quiz_count";
    private static final String KEY_RESULT = "quiz_last_result";
    private static final String KEY_SIG_BAD = "quiz_sig_bad";

    private QuizSync() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 题库地址：优先取家长配置，没有就用默认。 */
    public static String url(Context ctx) {
        String u = prefs(ctx).getString(KEY_URL, "");
        return (u == null || u.trim().isEmpty()) ? GuardState.DEFAULT_QUIZ_URL : u.trim();
    }

    public static void setUrl(Context ctx, String u) {
        prefs(ctx).edit().putString(KEY_URL, u == null ? "" : u.trim()).apply();
    }

    public static String lastResult(Context ctx) {
        return prefs(ctx).getString(KEY_RESULT, "尚未同步");
    }

    /** 上次同步的题库签名是否没通过（降级使用中）。 */
    public static boolean sigBad(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SIG_BAD, false);
    }

    public static int remoteCount(Context ctx) {
        return prefs(ctx).getInt(KEY_COUNT, 0);
    }

    /** 异步拉取，立即返回。任何异常都吞掉，只记结果。 */
    public static void requestSync(final Context ctx, final boolean force) {
        requestSync(ctx, force, null);
    }

    /**
     * 4.4.10：带完成回调的异步拉取。回调在**主线程**执行，无论成功失败都会调一次。
     * 题库 4300+ 题下载可能超过 3.5 秒，原先 UI 靠 postDelayed(3500) 猜时间刷新，
     * 大包没下完就刷新导致「仍显示尚未同步」；改为同步真正结束后再回调刷新。
     */
    public static void requestSync(final Context ctx, final boolean force, final Runnable onDone) {
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    doSync(app, force);
                } catch (Throwable e) {
                    record(app, "失败：" + shortReason(e));
                } finally {
                    if (onDone != null) {
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(onDone);
                    }
                }
            }
        }, "quiz-sync");
        t.setDaemon(true);
        t.start();
    }

    private static void doSync(Context ctx, boolean force) {
        String url = url(ctx);
        if (url.isEmpty()) {
            record(ctx, "未配置题库地址");
            return;
        }
        SharedPreferences sp = prefs(ctx);
        long now = System.currentTimeMillis();
        long last = sp.getLong(KEY_LAST_SYNC, 0);
        if (!force && last > 0 && now - last < MIN_INTERVAL_MS) {
            return;
        }

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            String etag = sp.getString(KEY_ETAG, "");
            if (etag != null && !etag.isEmpty()) {
                conn.setRequestProperty("If-None-Match", etag);
            }
            int code = conn.getResponseCode();
            if (code == 304) {
                sp.edit().putLong(KEY_LAST_SYNC, now).putString(KEY_RESULT,
                        stamp(now) + " 无更新").apply();
                return;
            }
            if (code != 200) {
                record(ctx, "HTTP " + code);
                return;
            }
            String newEtag = conn.getHeaderField("ETag");
            byte[] body = readAll(conn);
            JSONObject env = new JSONObject(new String(body, UTF8));
            int version = env.optInt("version", 0);
            JSONArray qs = env.optJSONArray("questions");
            String sig = env.optString("sig", "");
            if (version <= 0 || qs == null || qs.length() < MIN_QUESTIONS) {
                record(ctx, "数据不合格（version=" + version + " 题数="
                        + (qs == null ? 0 : qs.length()) + "）");
                return;
            }
            // 2.6.1 安全修复：验签失败**必须拒绝**。
            // 旧版「降级使用」等于不验签 —— 同一 WiFi/DNS 劫持者可注入全对或空答案
            // 的题库，孩子一键通过，核心管控直接瓦解。与电视端 QuestionSync 对齐。
            String calc = hmacHex(canonical(qs));
            boolean sigBad = calc == null || !calc.equalsIgnoreCase(sig);
            if (sigBad) {
                Log.w(TAG, "题库签名不一致，拒绝使用。本地=" + calc + " 服务端=" + sig);
                record(ctx, "签名不一致，已拒绝（保留上一份有效缓存/内置题库）");
                return;                     // 不落盘、不 setRemote
            }
            // 校验通过才落盘：先写临时文件再原子替换
            File dir = ctx.getFilesDir();
            File tmp = new File(dir, CACHE_NAME + ".part");
            File dst = new File(dir, CACHE_NAME);
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(body);
            } finally {
                fos.close();
            }
            if (dst.exists() && !dst.delete()) {
                Log.w(TAG, "旧缓存删不掉，继续覆盖");
            }
            if (!tmp.renameTo(dst)) {
                record(ctx, "写缓存失败");
                return;
            }
            SharedPreferences.Editor ed = sp.edit()
                    .putLong(KEY_LAST_SYNC, now)
                    .putInt(KEY_COUNT, qs.length())
                    .putBoolean(KEY_SIG_BAD, false)
                    .putString(KEY_RESULT, stamp(now) + " 成功 " + qs.length() + " 题 v" + version);
            if (newEtag != null && !newEtag.isEmpty()) {
                ed.putString(KEY_ETAG, newEtag);
            }
            ed.apply();
            // 立刻把新题库推给正在跑的答题逻辑，不然要等下次服务重启才生效
            QuestionBank.setRemote(loadCached(ctx));
            Log.i(TAG, "题库同步成功：" + qs.length() + " 题 v" + version);
        } catch (Throwable e) {
            record(ctx, "失败：" + shortReason(e));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 读本地缓存并解析成题；没有或损坏返回 null。 */
    public static List<QuestionBank.Q> loadCached(Context ctx) {
        File f = new File(ctx.getFilesDir(), CACHE_NAME);
        if (!f.isFile()) {
            return null;
        }
        try {
            JSONObject env = new JSONObject(new String(readFile(f), UTF8));
            JSONArray qs = env.optJSONArray("questions");
            if (qs == null || qs.length() < MIN_QUESTIONS) {
                return null;
            }
            if (!hmacHex(canonical(qs)).equalsIgnoreCase(env.optString("sig", ""))) {
                Log.w(TAG, "缓存签名不一致，仍按降级使用");
            }
            List<QuestionBank.Q> out = new ArrayList<>();
            for (int i = 0; i < qs.length(); i++) {
                JSONObject o = qs.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String stem = o.optString("stem", "");
                JSONArray opt = o.optJSONArray("options");
                int ans = o.optInt("answer", -1);
                if (stem.isEmpty() || opt == null || opt.length() < 2
                        || ans < 0 || ans >= opt.length()) {
                    continue;
                }
                String[] arr = new String[opt.length()];
                for (int k = 0; k < opt.length(); k++) {
                    arr[k] = opt.optString(k, "");
                }
                out.add(new QuestionBank.Q(stem, arr, ans,
                        o.optString("grade", ""), o.optString("subject", ""),
                        o.optInt("order", 0),
                        o.optString("tip", o.optString("explanation", ""))));
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable e) {
            Log.w(TAG, "读缓存失败", e);
            return null;
        }
    }

    // ---------------------------------------------------------------- 签名

    /** 与服务端 _canon 逐字节一致的规范化序列化。 */
    static String canonical(Object v) {
        StringBuilder sb = new StringBuilder();
        canonTo(sb, v);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void canonTo(StringBuilder sb, Object v) {
        if (v == null || v == JSONObject.NULL) {
            sb.append("null");
        } else if (v instanceof Boolean) {
            sb.append(((Boolean) v) ? "true" : "false");
        } else if (v instanceof Integer || v instanceof Long) {
            sb.append(v.toString());
        } else if (v instanceof Number) {
            // 服务端只会发整数；出现小数说明数据异常，按原文输出让签名对不上
            sb.append(v.toString());
        } else if (v instanceof String) {
            quote(sb, (String) v);
        } else if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            sb.append('[');
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                canonTo(sb, a.opt(i));
            }
            sb.append(']');
        } else if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            TreeMap<String, Object> sorted = new TreeMap<>();
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                sorted.put(k, o.opt(k));
            }
            sb.append('{');
            boolean first = true;
            for (String k : sorted.keySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                quote(sb, k);
                sb.append(':');
                canonTo(sb, sorted.get(k));
            }
            sb.append('}');
        } else {
            quote(sb, String.valueOf(v));
        }
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    private static String hmacHex(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hexToBytes(SECRET_HEX), "HmacSHA256"));
            byte[] out = mac.doFinal(data.getBytes(UTF8));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Throwable e) {
            Log.w(TAG, "HMAC 失败", e);
            return null;
        }
    }

    private static byte[] hexToBytes(String hex) {
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    // ---------------------------------------------------------------- 工具

    private static byte[] readAll(HttpURLConnection conn) throws Exception {
        InputStream in = conn.getInputStream();
        String enc = conn.getContentEncoding();
        if (enc != null && enc.toLowerCase(Locale.US).contains("gzip")) {
            in = new GZIPInputStream(in);
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    private static byte[] readFile(File f) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            fis.close();
        }
    }

    private static String stamp(long ms) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(ms));
    }

    private static String shortReason(Throwable e) {
        String m = e.getMessage();
        if (m == null) {
            m = e.getClass().getSimpleName();
        }
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    private static void record(Context ctx, String msg) {
        Log.w(TAG, msg);
        prefs(ctx).edit().putString(KEY_RESULT, stamp(System.currentTimeMillis()) + " " + msg).apply();
    }
}
