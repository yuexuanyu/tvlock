package com.gathin.tvlock.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;

/**
 * App 自更新（OTA）。
 *
 * <p>流程：查服务端 {@code /api/v1/app/latest?channel=} → 比 versionCode →
 * 有新版本就提示 → 下载 APK → 校验 → 拉起系统安装。
 *
 * <p><b>为什么不能静默装</b>：Android 限制，普通应用必须让用户点一次系统安装确认。
 * 要真正静默，只有 Device Owner 的 {@code installExistingPackage} 或系统签名。
 *
 * <p><b>安全（P0-4 修复）</b>：下载完成后、弹系统安装前，必须过三道校验 ——
 * ① 包名 == 当前已装应用（防止借更新通道装别的包）；
 * ② 签名证书 == 当前已装应用（证书锁定，防止换签名植入恶意代码）；
 * ③ 若服务端返回了 sha256，则文件哈希必须匹配（防下载被篡改 / MITM）。
 * 任一不过直接删包拒绝，绝不交给系统安装器。
 *
 * <p>渠道要分开（console / guard / tv），否则三个包会互相覆盖。
 */
public final class Updater {

    /** 服务端地址：与电视端、运维助手保持同一个。 */
    private static final String SERVER = ServerAddr.get();

    private Updater() {
    }

    /**
     * 检查更新。有新版本时弹对话框，用户点「立即更新」才下载。
     *
     * @param channel    console / guard
     * @param currentVc  当前 versionCode
     * @param silent     静默模式：已是最新时不提示
     */
    public static void check(Activity act, String channel, int currentVc, boolean silent) {
        new Thread(() -> {
            try {
                JSONObject j = fetch(channel);
                if (j == null) {
                    if (!silent) {
                        toast(act, "检查失败，稍后再试");
                    }
                    return;
                }
                int vc = j.optInt("version_code", 0);
                String vn = j.optString("version_name", "");
                String sha256 = j.optString("sha256", "");
                if (vc <= currentVc) {
                    // 3.9.22：家长反馈「点了检查更新没反应」——无更新也给明确提示
                    if (!silent) {
                        toast(act, "已是最新版本（" + currentVc + "），无需更新");
                    }
                    return;
                }
                String url = j.optString("url", "");
                final String fUrl = url, fVn = vn, fSha = sha256;
                act.runOnUiThread(() -> new AlertDialog.Builder(act)
                        .setTitle("发现新版本 " + vn)
                        .setMessage("当前版本比服务器上的旧，建议更新。\n下载完会校验安装包并弹出系统安装确认。")
                        .setPositiveButton("立即更新", (d, w) -> download(act, fUrl, fVn, fSha))
                        .setNegativeButton("以后再说", null)
                        .show());
            } catch (Exception e) {
                if (!silent) {
                    toast(act, "检查失败：" + e.getMessage());
                }
            }
        }, "ota-check").start();
    }

    /**
     * 2.3.3：后台静默检查 —— 发现有新版就发一条通知，家长点通知进来再决定装不装。
     *
     * <p>为什么不用对话框：App 一启动就弹「发现新版本」很烦，而且家长可能正急着改规则。
     * 通知栏留一条，点进去才走下载流程，这也符合我们「不打断」的一贯取舍。
     * 频控：6 小时内不重复提醒同一版本（存在 prefs，卸载才清）。
     */
    public static void checkQuiet(Context ctx, String channel, int currentVc) {
        Context app = ctx.getApplicationContext();
        android.content.SharedPreferences sp =
                app.getSharedPreferences("ota_quiet", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - sp.getLong("last_check", 0L) < 6L * 3600_000L) {
            return;
        }
        sp.edit().putLong("last_check", now).apply();
        new Thread(() -> {
            try {
                JSONObject j = fetch(channel);
                if (j == null) {
                    return;
                }
                int vc = j.optInt("version_code", 0);
                String vn = j.optString("version_name", "");
                if (vc <= currentVc) {
                    return;
                }
                // 同一版本只通知一次
                if (sp.getInt("notified_vc", 0) >= vc) {
                    return;
                }
                sp.edit().putInt("notified_vc", vc).apply();
                notifyUpdate(app, vn, vc);
            } catch (Throwable ignored) {
            }
        }, "ota-quiet").start();
    }

    private static void notifyUpdate(Context ctx, String vn, int vc) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            String ch = "ota_alert";
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel(
                        ch, "版本更新", android.app.NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(ctx, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra("ota_open", true);
            android.app.Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(ctx, ch)
                    : new android.app.Notification.Builder(ctx);
            b.setContentTitle("答题锁有新版本 " + vn)
                    .setContentText("点这里更新，装上才有最新的修复")
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setAutoCancel(true)
                    .setContentIntent(android.app.PendingIntent.getActivity(ctx, 21, open,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                    | android.app.PendingIntent.FLAG_IMMUTABLE));
            nm.notify(1010, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject fetch(String channel) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(
                    SERVER + "/api/v1/app/latest?channel=" + channel).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            if (c.getResponseCode() != 200) {
                return null;
            }
            // 完整读取响应体（不能只 read 一次，响应稍长会被截断导致 JSON 解析失败、
            // 检查更新静默失效）。
            byte[] body;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                body = bos.toByteArray();
            }
            if (body.length == 0) {
                return null;
            }
            return new JSONObject(new String(body, 0, body.length, "UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 下载 + 校验 + 拉起安装（2.3.2 重写）。
     *
     * <p>真机事故：22MB 的包走 Tailscale Funnel，实测下行只有 66KB/s，而旧版设了
     * {@code setReadTimeout(30000)}——一旦网络抖一下或者手机切到 4G，就超时失败，
     * 而且失败后什么都不留，用户只看到「更新失败」。现在改成：
     * <ul>
     *   <li>读超时 60 秒（慢链路容忍度翻倍）；</li>
     *   <li>断点续传：用 {@code Range} 从已下载长度接着下，最多重试 2 次；</li>
     *   <li>进度写进通知栏（旧版全程无反馈，像卡死）；</li>
     *   <li>失败原因分开报（HTTP / 超时 / 校验哪一项不过），不再统一「失败」。</li>
     * </ul>
     */
    /** 3.9.22：可见的下载进度对话框（通知栏进度之外，家长在页面上也能看到） */
    private static android.app.ProgressDialog progressDlg;

    private static void showProgress(Activity act) {
        act.runOnUiThread(() -> {
            try {
                dismissProgress();
                progressDlg = new android.app.ProgressDialog(act);
                progressDlg.setTitle("正在下载更新");
                progressDlg.setMessage("准备下载…");
                progressDlg.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
                progressDlg.setMax(100);
                progressDlg.setProgress(0);
                progressDlg.setCancelable(false);
                progressDlg.show();
            } catch (Throwable ignored) {
            }
        });
    }

    private static void updateProgress(Activity act, String text, int pct) {
        act.runOnUiThread(() -> {
            try {
                if (progressDlg != null && progressDlg.isShowing()) {
                    if (pct >= 0) {
                        progressDlg.setProgress(pct);
                    }
                    progressDlg.setMessage(text);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private static void dismissProgress() {
        try {
            if (progressDlg != null && progressDlg.isShowing()) {
                progressDlg.dismiss();
            }
        } catch (Throwable ignored) {
        }
        progressDlg = null;
    }

    private static void download(Activity act, String url, String vn, String sha256) {
        android.util.Log.i("OTA", "download start " + url);
        showProgress(act);
        new Thread(() -> {
            File out = new File(act.getCacheDir(), "update.apk");
            // 续传：上次下到一半的文件留着，接着下（换个版本号就删掉重来）
            File mark = new File(act.getCacheDir(), "update.apk.vn");
            String oldVn = readSmall(mark);
            if (!vn.equals(oldVn)) {
                if (out.exists() && !out.delete()) {
                    android.util.Log.w("OTA", "旧包删不掉，忽略");
                }
                // 2.4.5：换版本必须清掉旧分段，否则会被当成新版续传用
                File[] old = act.getCacheDir().listFiles(
                        (d, name) -> name.startsWith("update.apk.piece"));
                if (old != null) {
                    for (File p : old) {
                        //noinspection ResultOfMethodCallIgnored
                        p.delete();
                    }
                }
            }
            writeSmall(mark, vn);

            // 2.3.5：真机下载速度实测只有 28KB/s，22MB 要十几分钟。
            // 旧策略「重试 3 次」在半路断开时等于白下。现在改成：
            //   · 只要还有进展就无限续传（Range 从已有字节接着下）；
            //   · 连续 5 分钟毫无进展才放弃（而不是按次数）；
            //   · 每次重连都把「已下载多少」报出来，用户知道没卡死。
            String lastErr = null;
            long lastProgressAt = System.currentTimeMillis();
            // 合并前 update.apk 是 0，必须按已下载的小块字节数判断进展
            long lastSize = partialBytes(act);
            int attempt = 0;
            while (true) {
                try {
                    boolean ready = fetchOnce(act, url, out, attempt);
                    if (ready) {
                        android.util.Log.i("OTA", "download ok " + out.length() + " bytes");
                        lastErr = null;
                        break;
                    }
                    // 分段并发下有段失败：保留已下好的分段，下一轮只补失败的段。
                    // 用「分段文件总字节数」判断有没有进展，不能只看 update.apk
                    // （合并前它一直是 0，会被误判成 5 分钟零进展而放弃）。
                    long partial = partialBytes(act);
                    if (partial > lastSize) {
                        lastSize = partial;
                        lastProgressAt = System.currentTimeMillis();
                    } else if (System.currentTimeMillis() - lastProgressAt > 5L * 60_000L) {
                        lastErr = "分段反复下载失败，已放弃";
                        break;
                    }
                    attempt++;
                    notifyProgress(act, "部分分段失败，正在续传（第 " + attempt + " 次）", -1);
                    try {
                        Thread.sleep(Math.min(4000L, 1000L * attempt));
                    } catch (InterruptedException ignored) {
                    }
                    continue;
                } catch (Exception e) {
                    lastErr = e.getClass().getSimpleName() + ": " + e.getMessage();
                    long size = partialBytes(act);
                    android.util.Log.w("OTA", "attempt " + attempt + " 断开，已下 " + size, e);
                    if (size > lastSize) {
                        // 有进展：重置放弃计时，继续续传
                        lastSize = size;
                        lastProgressAt = System.currentTimeMillis();
                    } else if (System.currentTimeMillis() - lastProgressAt > 5L * 60_000L) {
                        break;                      // 5 分钟零进展才认输
                    }
                    attempt++;
                    notifyProgress(act, "网络不稳，已下 " + (size / 1048576) + "MB，"
                            + "正在续传（第 " + attempt + " 次）", -1);
                    try {
                        Thread.sleep(Math.min(8000L, 1500L * attempt));
                    } catch (InterruptedException ignored) {
                    }
                }
            }
            if (lastErr != null || !out.exists() || out.length() == 0) {
                act.runOnUiThread(() -> dismissProgress());
                notifyProgress(act, "下载失败，可稍后重试", -1);
                toast(act, "下载失败：" + (lastErr == null ? "没有拿到数据" : lastErr));
                return;
            }

            // P0-4：安装前校验，不过则删包拒绝。
            String verifyErr = verifyApk(out, act, sha256);
            if (verifyErr != null) {
                out.delete();
                android.util.Log.w("OTA", "verify failed: " + verifyErr);
                act.runOnUiThread(() -> dismissProgress());
                notifyProgress(act, "安装包校验失败", -1);
                toast(act, "安装包校验失败：" + verifyErr);
                return;
            }
            act.runOnUiThread(() -> {
                dismissProgress();
                new AlertDialog.Builder(act)
                        .setTitle("下载完成")
                        .setMessage("新版本 " + vn + " 已下载并校验通过，点「立即安装」即可安装。")
                        .setPositiveButton("立即安装", (d, w) -> install(act, out))
                        .setNegativeButton("稍后安装", null)
                        .show();
            });
        }, "ota-download").start();
    }

    /** 并发 worker 数：实测单连接 10~13KB/s，8 并发合计约 90KB/s。 */
    private static final int PARTS = 8;
    /**
     * 2.4.7：小块大小 256KB。
     * 之前切 8 大段（每段约 2.9MB），只要有一段撞上「单连接退化到 0.9KB/s」
     * 的慢速期，整包就被它拖死，重试还是同一条慢连接。
     * 现在切成 ~90 个小块，8 个 worker 从队列里抢：慢块自然被其他 worker
     * 的完成进度盖过去，不会阻塞全局；超时直接弃掉换连接重取。
     */
    private static final long PIECE = 64L * 1024L;

    /** 已下载的分段字节总数（合并前 update.apk 还是 0，靠它判断进展）。 */
    private static long partialBytes(Activity act) {
        long n = 0L;
        File dir = act.getCacheDir();
        File[] fs = dir.listFiles((d, name) -> name.startsWith("update.apk.piece"));
        if (fs != null) {
            for (File f : fs) {
                n += f.length();
            }
        }
        return n;
    }

    /**
     * 2.4.5：分块并发下载。
     *
     * <p>为什么不再单连接拖 23MB：实测这条 Funnel 链路是**单连接限速**
     * （单条 10~13KB/s，8 条并发合计 90KB/s，接近 8 倍），不是总带宽不够。
     * 单连接续传再多重试也突破不了，必须开多条连接同时取不同字节区间。
     *
     * <p>做法：先 HEAD 拿总长 → 切 PARTS 段 → 每段独立 Range 请求写到
     * {@code .partN} → 全部成功后按序合并到 {@code update.apk}。
     * 每段自己重试（最多 4 次），已有分段直接跳过 —— 断网/杀进程后能接着下。
     *
     * @return true 表示整包已就绪
     */
    private static boolean fetchOnce(Activity act, String url, File out, int attempt)
            throws Exception {
        long total = headLength(url);
        if (total <= 0L) {
            // 服务端不支持 HEAD/Content-Length：退回原来的单连接续传
            return fetchSingle(act, url, out, attempt);
        }
        File dir = out.getParentFile();
        int pieces = (int) ((total + PIECE - 1) / PIECE);
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(PARTS);
        final long[] doneBytes = {0L};
        final long t0 = System.currentTimeMillis();
        java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int w = 0; w < PARTS; w++) {
            futures.add(pool.submit(() -> {
                while (true) {
                    int idx = next.getAndIncrement();
                    if (idx >= pieces) {
                        return;
                    }
                    long from = (long) idx * PIECE;
                    long to = Math.min(total, from + PIECE) - 1;
                    fetchPiece(act, url, dir, idx, from, to,
                            total, doneBytes, t0);
                }
            }));
        }
        for (java.util.concurrent.Future<?> f : futures) {
            try {
                f.get();
            } catch (Exception ignored) {
            }
        }
        pool.shutdownNow();

        // 检查是否全部块齐全
        boolean allOk = true;
        for (int i = 0; i < pieces; i++) {
            long from = (long) i * PIECE;
            long need = Math.min(PIECE, total - from);
            File pc = new File(dir, "update.apk.piece" + i);
            if (!pc.exists() || pc.length() != need) {
                allOk = false;
            }
        }
        if (!allOk) {
            notifyProgress(act, "部分小块失败，正在续传", -1);
            return false;
        }
        // 合并分段 → update.apk
        try (FileOutputStream fo = new FileOutputStream(out, false)) {
            byte[] buf = new byte[65536];
            int pc = (int) ((total + PIECE - 1) / PIECE);
            for (int i = 0; i < pc; i++) {
                File part = new File(dir, "update.apk.piece" + i);
                if (!part.exists()) {
                    continue;
                }
                try (FileInputStream in = new FileInputStream(part)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fo.write(buf, 0, n);
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
        return out.length() == total;
    }

    /** 取服务端文件总长度；拿不到返回 -1。 */
    private static long headLength(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(20000);
        c.setRequestMethod("HEAD");
        try {
            int code = c.getResponseCode();
            if (code >= 400) {
                return -1L;
            }
            String len = c.getHeaderField("Content-Length");
            return len == null ? -1L : Long.parseLong(len.trim());
        } finally {
            c.disconnect();
        }
    }

    /** 下一段。已有完整分段直接跳过，失败最多重试 4 次。 */
    private static boolean fetchPiece(Activity act, String url, File dir, int idx,
                                     long from, long to, long total,
                                     long[] doneBytes, long t0) {
        long need = to - from + 1;
        File part = new File(dir, "update.apk.piece" + idx);
        if (part.exists() && part.length() == need) {
            synchronized (doneBytes) {
                doneBytes[0] += need;
            }
            return true;
        }
        for (int retry = 0; retry < 3; retry++) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(20000);
                // 30 秒读超时；配合 64KB 小块，正常速度 2~6 秒就能下完。
                // 极端退化期（实测 0.9KB/s）单块会超时，但由外层「有进展即续传」
                // 循环接管：已完成的块保留，只重取未完成的块，不会拖死整包。
                c.setReadTimeout(30_000);
                c.setRequestProperty("Range", "bytes=" + from + "-" + to);
                int code = c.getResponseCode();
                if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                    throw new IllegalStateException("HTTP " + code);
                }
                try (InputStream in = c.getInputStream();
                     java.io.RandomAccessFile raf = new java.io.RandomAccessFile(part, "rws")) {
                    raf.setLength(0);
                    byte[] b = new byte[65536];
                    long got = 0;
                    int n;
                    while (got < need && (n = in.read(b)) > 0) {
                        raf.write(b, 0, n);
                        got += n;
                        synchronized (doneBytes) {
                            doneBytes[0] += n;
                        }
                        long nowMs = System.currentTimeMillis();
                        // 由其中一个分段负责刷通知，避免 8 条连接互相覆盖
                        if (nowMs - lastPartNotify > 1500L) {
                            lastPartNotify = nowMs;
                            long d;
                            synchronized (doneBytes) {
                                d = doneBytes[0];
                            }
                            int pct = (int) (d * 100 / total);
                            long kbps = d / 1024L
                                    / Math.max(1L, (nowMs - t0) / 1000L);
                            notifyProgress(act, (d / 1048576) + " / "
                                    + (total / 1048576) + " MB（" + pct + "%）· "
                                    + kbps + "KB/s · " + PARTS + "路并发", pct);
                        }
                    }
                    if (got == need) {
                        return true;
                    }
                }
            } catch (Throwable t) {
                android.util.Log.w("OTA", "part" + idx + " retry " + retry, t);
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        return false;
    }

    private static volatile long lastPartNotify = 0L;

    /** 兜底：服务端不给长度时的单连接续传（原逻辑）。 */
    private static boolean fetchSingle(Activity act, String url, File out, int attempt)
            throws Exception {
        long have = out.exists() ? out.length() : 0L;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30_000);
        if (have > 0) {
            c.setRequestProperty("Range", "bytes=" + have + "-");
        }
        int code = c.getResponseCode();
        boolean resuming = (code == HttpURLConnection.HTTP_PARTIAL);
        if (code != HttpURLConnection.HTTP_OK && !resuming) {
            throw new IllegalStateException("HTTP " + code);
        }
        if (!resuming) {
            have = 0L;
        }
        try (InputStream in = c.getInputStream();
             FileOutputStream fo = new FileOutputStream(out, resuming)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) {
                fo.write(b, 0, n);
            }
        } finally {
            c.disconnect();
        }
        return true;
    }

    /** 下载进度挂在常驻通知之外的单条通知上（不占用答题锁那条）。 */
    private static void notifyProgress(Activity act, String text, int pct) {
        // 3.9.22：同步刷新页面上的可见进度条（通知栏之外）
        updateProgress(act, text, pct);
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) act.getSystemService(Activity.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            String ch = "ota";
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel(
                        ch, "应用更新", android.app.NotificationManager.IMPORTANCE_LOW));
            }
            android.app.Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(act, ch)
                    : new android.app.Notification.Builder(act);
            b.setContentTitle("答题锁更新").setContentText(text)
                    .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(pct >= 0)
                    .setOnlyAlertOnce(true);
            if (pct >= 0) {
                b.setProgress(100, pct, false);
            }
            nm.notify(1009, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static String readSmall(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(64, f.length())];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, "UTF-8").trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeSmall(File f, String s) {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(s.getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
    }

    /**
     * 校验下载的 APK：
     *  1) 包名必须等于当前已装应用（防止借更新通道装别的包）；
     *  2) 签名证书必须与已装应用一致（证书锁定，防止换签名植入恶意代码）；
     *  3) 若服务端给了 sha256，则文件哈希必须匹配（防下载被篡改 / MITM）。
     * 三项全过才允许弹出系统安装。
     */
    private static String verifyApk(File apk, Activity act, String expectSha256) {
        try {
            PackageManager pm = act.getPackageManager();
            String pkg = act.getPackageName();

            PackageInfo ai = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (ai == null || ai.packageName == null) {
                android.util.Log.w("OTA", "verify: cannot read apk");
                return "读不出安装包（下载不完整或文件损坏）";
            }
            if (!ai.packageName.equals(pkg)) {
                android.util.Log.w("OTA", "verify: package mismatch " + ai.packageName);
                return "包名不符（期望本应用）：" + ai.packageName;
            }
            PackageInfo ii = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            if (ii == null) {
                return "读不到已装应用的信息";
            }
            Signature[] a = signs(ai);
            Signature[] b = signs(ii);
            if (a == null || b == null || !sameSigners(a, b)) {
                android.util.Log.w("OTA", "verify: signature mismatch");
                return "签名不一致（不是我们发的包）";
            }
            if (expectSha256 != null && !expectSha256.isEmpty()
                    && !expectSha256.equalsIgnoreCase(sha256Of(apk))) {
                android.util.Log.w("OTA", "verify: sha256 mismatch");
                return "文件校验不一致（下载被截断或被改动，请重试）";
            }
            return null;
        } catch (Throwable t) {
            android.util.Log.w("OTA", "verify exception", t);
            return "校验异常：" + t.getClass().getSimpleName();
        }
    }

    /** 兼容 API 26~27 的 signatures 字段与 API 28+ 的 signingInfo。 */
    private static Signature[] signs(PackageInfo pi) {
        if (pi == null) {
            return null;
        }
        if (android.os.Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            return pi.signingInfo.getApkContentsSigners();
        }
        return pi.signatures;
    }

    /** 两个签名集合是否一致（用证书 SHA-256 比对，忽略排列与表示差异）。 */
    private static boolean sameSigners(Signature[] a, Signature[] b) {
        if (a == null || b == null || a.length == 0 || b.length == 0) {
            return false;
        }
        Set<String> sa = new HashSet<>();
        for (Signature s : a) {
            sa.add(shaHex(s.toByteArray()));
        }
        Set<String> sb = new HashSet<>();
        for (Signature s : b) {
            sb.add(shaHex(s.toByteArray()));
        }
        return sa.equals(sb);
    }

    private static String shaHex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) {
                sb.append(String.format("%02x", x));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String sha256Of(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) {
                sb.append(String.format("%02x", x));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static void install(Activity act, File apk) {
        try {
            Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    act, act.getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            android.util.Log.i("OTA", "install intent started");
        } catch (Throwable t) {
            android.util.Log.w("OTA", "install failed", t);
            toast(act, "拉起安装失败：" + t.getMessage());
        }
    }

    private static void toast(Activity act, String s) {
        act.runOnUiThread(() -> Toast.makeText(act, s, Toast.LENGTH_SHORT).show());
    }
}
