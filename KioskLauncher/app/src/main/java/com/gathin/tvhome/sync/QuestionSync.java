package com.gathin.tvhome.sync;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * QuestionSync —— 在线题库（版本化签名拉取 + 本地缓存 + 内置兜底）。
 *
 * <h2>为什么是「电视主动 pull」</h2>
 * 电视在用户家里，没有公网 IP、IP 会漂移、ADB 每次重启自动关；只能由电视主动向云端拉，
 * 不能反过来推。拉取只在后台线程做，{@link com.gathin.tvhome.Questions#all} 的调用方
 * 永远不会因网络卡住或抛异常。
 *
 * <h2>取数优先级由 {@link com.gathin.tvhome.Questions#all} 负责</h2>
 * <ol>
 *   <li>{@code filesDir/questions-remote.json} —— 远程签名题库，必须同时满足
 *       「JSON 可解析 / version(int)&gt;0 / questions 数组长度 &ge; 20 / sig 验签通过」；
 *       任一不满足视为无效并删除该文件。</li>
 *   <li>{@code filesDir/questions_user.json} —— 家长经 LanServer 导入的题库（完整快照）。</li>
 *   <li>{@code assets/questions.json} —— 内置兜底，永远可用。</li>
 * </ol>
 *
 * <h2>拉取规则</h2>
 * <ul>
 *   <li>URL 取自 {@code gate_cfg} 的 {@code quiz_url}，空 = 功能关闭（默认关闭，交付时不联网）。</li>
 *   <li>{@link HttpURLConnection}，connect 8s / read 15s，{@code Accept-Encoding: gzip}，
 *       支持 {@code If-None-Match}（ETag 存 prefs，304 直接跳过）。</li>
 *   <li>成功先写临时文件再原子 rename；校验通过才替换，失败保留旧文件。</li>
 *   <li>限频：两次拉取间隔 &ge; 6 小时（prefs {@code last_sync_ms}），{@code force=true} 可绕过。</li>
 * </ul>
 *
 * <p>签名格式见 {@link SignedJson}：{@code sig = hex_lower(HMAC_SHA256(SECRET, canonicalBytes(questions)))}。
 */
public final class QuestionSync {

    private static final String TAG = "QuestionSync";

    /** 远程题库缓存文件名（位于 filesDir 下）。 */
    private static final String REMOTE_NAME = "questions-remote.json";
    /** 远程题库视为有效的最小题数。 */
    private static final int MIN_REMOTE_QUESTIONS = 20;
    /** 两次自动拉取的最小间隔：6 小时。 */
    private static final long MIN_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 15000;

    private static final String PREFS = "quiz_sync";
    private static final String KEY_LAST_SYNC_MS = "last_sync_ms";
    private static final String KEY_ETAG = "etag";
    private static final String KEY_LAST_RESULT = "last_sync_result";
    private static final String KEY_REMOTE_COUNT = "remote_count";

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private QuestionSync() {
    }

    // ---------------------------------------------------------------- 公开 API

    /**
     * 异步拉取远程题库，立即返回。{@code force=true} 忽略 6 小时限频与 ETag 缓存。
     * 网络、解析、落盘全部在后台线程；任何异常都被吞掉并写进 {@link #lastSyncResult}。
     */
    public static void requestSync(Context ctx, final boolean force) {
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    doSync(app, force);
                } catch (RuntimeException e) {
                    record(app, "失败：" + shortReason(e));
                }
            }
        }, "quiz-sync");
        t.setDaemon(true);
        t.start();
    }

    /** 当前有效远程题库的题数（验签通过才计数）；0 表示没有可用远程题库。 */
    public static int remoteQuestionCount(Context ctx) {
        JSONArray qs = loadRemoteQuestions(ctx);
        int n = qs == null ? 0 : qs.length();
        SharedPreferences sp = syncPrefs(ctx);
        if (sp.getInt(KEY_REMOTE_COUNT, -1) != n) {
            sp.edit().putInt(KEY_REMOTE_COUNT, n).apply();
        }
        return n;
    }

    /** 上次同步结果的中文一句话，例如「上次同步：2026-11-05 10:12 成功 320 题」。 */
    public static String lastSyncResult(Context ctx) {
        return syncPrefs(ctx).getString(KEY_LAST_RESULT, "尚未同步");
    }

    /**
     * 读取并验签远程题库，返回 {@code questions} 数组；无效返回 {@code null} 并删除坏文件。
     *
     * <p>供 {@link com.gathin.tvhome.Questions#all} 调用。必须 public（跨包）。
     * 只读本地缓存，<b>不发网络请求</b>，因此不会阻塞 {@code Questions.all()}。
     */
    public static JSONArray loadRemoteQuestions(Context ctx) {
        File f = remoteFile(ctx);
        if (f == null || !f.isFile()) {
            return null;
        }
        String text = readText(f);
        JSONArray qs = verifyEnvelope(text);
        if (qs == null) {
            if (f.exists() && f.delete()) {
                Log.i(TAG, "无效远程题库已删除：" + f.getName());
            }
            return null;
        }
        return qs;
    }

    // ---------------------------------------------------------------- 同步实现

    private static void doSync(Context ctx, boolean force) {
        SharedPreferences cfg = ctx.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE);
        String url = cfg.getString("quiz_url", "");
        if (url == null || url.trim().isEmpty()) {
            // 功能关闭：不写 last_sync_ms，配好 quiz_url 后立刻可用。
            Log.i(TAG, "quiz_url 未配置，在线题库关闭");
            return;
        }

        SharedPreferences sp = syncPrefs(ctx);
        long now = System.currentTimeMillis();
        long last = sp.getLong(KEY_LAST_SYNC_MS, 0L);
        if (!force && last > 0L && now - last < MIN_INTERVAL_MS) {
            // 自愈：上次同步失败、且本地没有验签通过的远程题库时，忽略 6 小时限频立即重试。
            // 现场缺陷：广播/同步失败也会写 last_sync_ms，导致服务端密钥轮换修好后
            // 电视仍被限频卡 6 小时，题库一直停在内置旧库甚至 bank=0。
            // 只有"已经有一份可用远程题库"时才保持限频，成功后再也不频繁联网。
            if (remoteQuestionCount(ctx) > 0) {
                Log.i(TAG, "距上次同步不足 6 小时，跳过");
                return;
            }
            Log.i(TAG, "上次失败且无可用远程题库，忽略限频立即重试");
        }

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url.trim()).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            conn.setRequestProperty("User-Agent", "KioskLauncher-QuestionSync/1");
            String etag = sp.getString(KEY_ETAG, "");
            if (!force && !etag.isEmpty()) {
                conn.setRequestProperty("If-None-Match", etag);
            }

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                markAttempt(ctx, now);
                record(ctx, "题库无更新（304）");
                return;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                markAttempt(ctx, now);
                record(ctx, "失败：HTTP " + code);
                return;
            }

            String newEtag = conn.getHeaderField("ETag");
            byte[] body = readBody(conn);
            String text = new String(body, UTF8);
            JSONArray qs = verifyEnvelope(text);
            if (qs == null) {
                markAttempt(ctx, now);
                record(ctx, "失败：签名或格式校验不通过，已丢弃");
                return;
            }

            if (!installAtomically(ctx, body)) {
                markAttempt(ctx, now);
                record(ctx, "失败：写入远程题库失败");
                return;
            }

            SharedPreferences.Editor e = sp.edit();
            if (newEtag != null && !newEtag.isEmpty()) {
                e.putString(KEY_ETAG, newEtag);
            }
            e.putInt(KEY_REMOTE_COUNT, qs.length());
            e.apply();

            markAttempt(ctx, now);
            record(ctx, "成功 " + qs.length() + " 题（version " + versionOf(text) + "）");
            // 让 Questions.all() 下一次重新加载，立即用上新题库。
            com.gathin.tvhome.Questions.reload();
        } catch (Exception e) {
            markAttempt(ctx, now);
            record(ctx, "失败：" + shortReason(e));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * 先写临时文件再替换；<b>失败时保留旧文件</b>，绝不因一次写入失败把可用旧题库弄丢。
     *
     * <p>Android（POSIX）上同目录 {@code rename} 对已存在目标是原子替换，优先走这条；
     * 只有它失败时才退到「备份旧文件 → 替换 → 失败回滚」。
     */
    private static boolean installAtomically(Context ctx, byte[] data) {
        File dir = ctx.getFilesDir();
        if (dir == null) {
            return false;
        }
        File tmp = new File(dir, REMOTE_NAME + ".tmp");
        File dst = new File(dir, REMOTE_NAME);
        if (!writeAll(tmp, data)) {
            deleteQuiet(tmp);
            return false;
        }
        // ① POSIX 原子替换（Android 正常路径）
        if (tmp.renameTo(dst)) {
            return true;
        }
        // ② 回退：备份旧文件再替换，失败回滚
        File bak = new File(dir, REMOTE_NAME + ".bak");
        deleteQuiet(bak);
        boolean hadOld = dst.exists() && dst.renameTo(bak);
        if (tmp.renameTo(dst)) {
            deleteQuiet(bak);
            return true;
        }
        if (hadOld) {
            bak.renameTo(dst);   // 回滚，旧文件仍在
        }
        deleteQuiet(tmp);
        return false;
    }

    // ---------------------------------------------------------------- 验签

    /**
     * 校验 envelope：version&gt;0、questions 长度&ge;20、sig=HMAC(canonical(questions))。
     * 返回 questions 数组或 null。
     */
    private static JSONArray verifyEnvelope(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        try {
            JSONObject env = new JSONObject(text);
            if (env.optInt("version", 0) <= 0) {
                return null;
            }
            JSONArray qs = env.optJSONArray("questions");
            if (qs == null || qs.length() < MIN_REMOTE_QUESTIONS) {
                return null;
            }
            String sig = env.optString("sig", "");
            if (sig.isEmpty()) {
                return null;
            }
            byte[] canonical = SignedJson.canonicalBytes(toNative(qs));
            return SignedJson.verify(SignedJson.SECRET, canonical, sig) ? qs : null;
        } catch (Exception bad) {
            Log.w(TAG, "远程题库解析失败", bad);
            return null;
        }
    }

    /**
     * org.json 结构 → {@link SignedJson} 能吃的 native 结构。
     * JSONObject → TreeMap（键自然序）、JSONArray → ArrayList、整数 → Long、
     * 非整数 Number 保留（由 SignedJson 判为非法）、JSONObject.NULL → null。
     */
    private static Object toNative(Object o) {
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
            Number n = (Number) o;
            double d = n.doubleValue();
            if (Double.isFinite(d) && d == Math.rint(d)
                    && d >= (double) Long.MIN_VALUE && d <= (double) Long.MAX_VALUE) {
                return (long) d;
            }
            return n;
        }
        if (o instanceof Boolean || o instanceof String) {
            return o;
        }
        return String.valueOf(o);
    }

    // ---------------------------------------------------------------- 工具

    private static SharedPreferences syncPrefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static File remoteFile(Context ctx) {
        File dir = ctx.getFilesDir();
        return dir == null ? null : new File(dir, REMOTE_NAME);
    }

    private static void markAttempt(Context ctx, long nowMs) {
        syncPrefs(ctx).edit().putLong(KEY_LAST_SYNC_MS, nowMs).apply();
    }

    private static void record(Context ctx, String msg) {
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date());
        String line = "上次同步：" + ts + " " + msg;
        syncPrefs(ctx).edit().putString(KEY_LAST_RESULT, line).apply();
        Log.i(TAG, line);
    }

    private static int versionOf(String text) {
        try {
            return new JSONObject(text).optInt("version", 0);
        } catch (Exception e) {
            return 0;
        }
    }

    private static byte[] readBody(HttpURLConnection conn) throws Exception {
        InputStream in = conn.getInputStream();
        String enc = conn.getContentEncoding();
        if (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip")) {
            in = new GZIPInputStream(in);
        }
        try {
            return readAll(in);
        } finally {
            closeQuiet(in);
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String readText(File f) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            return new String(readAll(in), UTF8);
        } catch (Exception e) {
            return null;
        } finally {
            closeQuiet(in);
        }
    }

    private static boolean writeAll(File f, byte[] data) {
        OutputStream out = null;
        try {
            out = new FileOutputStream(f);
            out.write(data);
            out.flush();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            closeQuiet(out);
        }
    }

    private static void deleteQuiet(File f) {
        try {
            if (f != null && f.exists()) {
                f.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private static void closeQuiet(Closeable c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }

    private static String shortReason(Exception e) {
        if (e instanceof java.net.SocketTimeoutException) {
            return "连接超时";
        }
        if (e instanceof java.net.ConnectException) {
            return "连不上服务器";
        }
        if (e instanceof java.net.UnknownHostException) {
            return "域名解析失败";
        }
        String m = e.getMessage();
        if (m == null || m.isEmpty()) {
            return e.getClass().getSimpleName();
        }
        return m.length() > 48 ? m.substring(0, 48) : m;
    }
}
