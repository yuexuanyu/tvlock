package com.gathin.tvhome;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;

import com.gathin.tvhome.sync.SignedJson;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * 2.1.6 OTA 路径 B：服务端下发 APK 更新，家长在「家长设置」里点一次完成安装。
 *
 * <h3>为什么必须「点一次」</h3>
 * 普通第三方应用（非系统签名 / 非 device owner / 非 root）拿不到 {@code INSTALL_PACKAGES}，
 * {@link PackageInstaller#commit} 之后系统一定会弹安装确认框。这不是没做好，是 Android 的权限模型。
 *
 * <h3>安全链条（任何一步不过都不装，旧版本继续管控）</h3>
 * <ol>
 *   <li><b>元数据验签</b>：versionCode / versionName / url / sha256 / size 由服务端用共享密钥
 *       做 HMAC-SHA256，电视验签通过才认 —— 防止隧道被劫持后指向别的 APK。</li>
 *   <li><b>只升不降</b>：versionCode 必须大于当前安装版本，防重放旧包回滚到有洞的版本。</li>
 *   <li><b>下载后校验 sha256</b>：与签名里的值逐字节比对，防止下载过程中被替换/截断。</li>
 *   <li><b>系统安装确认</b>：最后一步由家长在电视上点「安装」。孩子看不到入口（入口在家长 PIN 之后）。</li>
 * </ol>
 *
 * <h3>已知代价</h3>
 * 安装瞬间进程会被杀、无障碍服务会解绑几秒，装完由 {@code BootReceiver}/{@code ServiceRepair}
 * 自恢复。签名不一致会触发卸载重装（清数据），所以服务端发布前必须确认用的是同一把 keystore。
 */
public final class ApkUpdater {

    private ApkUpdater() {
    }

    private static final String PREFS = "gate_apk";
    private static final String K_VC = "pending_vc";
    private static final String K_VN = "pending_vn";
    private static final String K_URL = "pending_url";
    private static final String K_SHA = "pending_sha";
    private static final String K_SIZE = "pending_size";
    private static final String K_ERR = "last_err";
    private static final String K_LAST_CHECK = "last_check_ms";
    private static final String FILE_NAME = "update.apk";
    private static final int TIMEOUT_MS = 20000;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 待更新版本号；0 = 没有。 */
    public static int pendingVersionCode(Context ctx) {
        return prefs(ctx).getInt(K_VC, 0);
    }

    public static String pendingVersionName(Context ctx) {
        return prefs(ctx).getString(K_VN, "");
    }

    public static String lastError(Context ctx) {
        return prefs(ctx).getString(K_ERR, "");
    }

    /** 有比当前安装版本更高的待更新包。 */
    public static boolean hasUpdate(Context ctx) {
        return pendingVersionCode(ctx) > BuildConfig.VERSION_CODE;
    }

    /**
     * poll 收到 {@code apk} 元数据时调用：验签 + 只认更高版本，通过就记下待更新信息。
     *
     * @return true 表示记录了一份可用的新版本
     */
    public static synchronized boolean onMeta(Context ctx, JSONObject meta) {
        if (meta == null) {
            return false;
        }
        int vc = meta.optInt("version_code", 0);
        String vn = meta.optString("version_name", "");
        String url = meta.optString("url", "");
        String sha = meta.optString("sha256", "");
        String sig = meta.optString("sig", "");
        long size = meta.optLong("size", 0L);
        if (vc <= 0 || url.isEmpty() || sha.isEmpty() || sig.isEmpty()) {
            return false;
        }
        if (vc <= BuildConfig.VERSION_CODE) {
            return false;   // 已经不比当前新，忽略（也顺手挡住重放旧包）
        }
        if (!url.toLowerCase(java.util.Locale.US).startsWith("https://")) {
            prefs(ctx).edit().putString(K_ERR, "更新地址不是 https，已拒绝").apply();
            android.util.Log.w("GateDiag", "APK_UPDATE rejected non-https url");
            return false;
        }
        try {
            JSONObject payload = new JSONObject();
            payload.put("version_code", vc);
            payload.put("version_name", vn);
            payload.put("url", url);
            payload.put("sha256", sha);
            payload.put("size", size);
            byte[] canon = SignedJson.canonicalBytes(ManagedConfig.toNative(payload));
            if (!SignedJson.verify(SignedJson.SECRET, canon, sig)) {
                prefs(ctx).edit().putString(K_ERR, "更新元数据验签失败 v=" + vc).apply();
                android.util.Log.w("GateDiag", "APK_UPDATE sig rejected v=" + vc);
                return false;
            }
        } catch (Throwable t) {
            prefs(ctx).edit()
                    .putString(K_ERR, "更新元数据异常 " + t.getClass().getSimpleName())
                    .apply();
            return false;
        }
        prefs(ctx).edit()
                .putInt(K_VC, vc)
                .putString(K_VN, vn)
                .putString(K_URL, url)
                .putString(K_SHA, sha)
                .putLong(K_SIZE, size)
                .putLong(K_LAST_CHECK, System.currentTimeMillis())
                .remove(K_ERR)
                .apply();
        android.util.Log.i("GateDiag", "APK_UPDATE available v=" + vc + " (" + vn + ")");
        return true;
    }

    /**
     * 家长点「立即更新」后调用：后台下载 → 校验 sha256 → 拉起系统安装确认。
     *
     * @param onState 主线程回调，用于更新界面文案（可为 null）
     */
    public static void startUpdate(final Activity act, final Callback onState) {
        final Context app = act.getApplicationContext();
        final int vc = pendingVersionCode(app);
        final String url = prefs(app).getString(K_URL, "");
        final String want = prefs(app).getString(K_SHA, "");
        if (vc <= BuildConfig.VERSION_CODE || url.isEmpty() || want.isEmpty()) {
            post(act, onState, "没有可用的更新包");
            return;
        }
        post(act, onState, "正在下载 v" + pendingVersionName(app) + " …");
        new Thread(() -> {
            File out = new File(app.getFilesDir(), FILE_NAME);
            try {
                String got = download(url, out);
                if (!want.equalsIgnoreCase(got)) {
                    prefs(app).edit().putString(K_ERR, "下载校验失败").apply();
                    post(act, onState, "下载文件校验失败，已中止（旧版本继续可用）");
                    return;
                }
                post(act, onState, "校验通过，正在打开系统安装…");
                final File apk = out;
                act.runOnUiThread(() -> {
                    String err = install(act, apk);
                    if (err != null) {
                        prefs(app).edit().putString(K_ERR, err).apply();
                        post(act, onState, "无法打开安装：" + err);
                    }
                });
            } catch (Throwable t) {
                prefs(app).edit()
                        .putString(K_ERR, t.getClass().getSimpleName())
                        .apply();
                post(act, onState, "下载失败：" + t.getClass().getSimpleName() + "（旧版本继续可用）");
            }
        }, "apk-download").start();
    }

    public interface Callback {
        void onState(String text);
    }

    private static void post(Activity act, final Callback cb, final String text) {
        if (cb == null) {
            return;
        }
        act.runOnUiThread(() -> cb.onState(text));
    }

    /** 下载到私有目录，返回实际 sha256（小写 hex）。 */
    private static String download(String url, File out) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setInstanceFollowRedirects(true);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = c.getInputStream();
             OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                md.update(buf, 0, n);
            }
        } finally {
            c.disconnect();
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format(java.util.Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    /**
     * 用 PackageInstaller 提交安装。返回 null 表示已提交（系统会弹确认框），否则是错误原因。
     *
     * <p>不用 FileProvider + ACTION_VIEW：PackageInstaller 不需要把文件暴露给别的 app，
     * 也不会因为 URI 授权问题在电视上静默失败。
     */
    /**
     * 2.2.1：Context 版安装，供局域网安装服务（{@link InstallServer}）调用。
     *
     * <p>与 {@link #install(Activity, File)} 同一套 FileProvider + InstallStart 路径，
     * 只是换成 application context + FLAG_ACTIVITY_NEW_TASK —— 后台线程/Servic 也能拉起系统安装器。
     * 仍然需要用户在电视上点一次「继续安装」（系统限制，无法静默）。
     */
    public static String installFromContext(android.content.Context ctx, File apk) {
        // 2.6.1 安全修复：LAN 安装通道旧版收任意 ≤32MB APK 直接拉起系统安装器，
        // 无包名/签名校验。补三道：包名必须是本应用、签名证书与已装一致、文件非空。
        if (apk == null || !apk.isFile() || apk.length() < 100 * 1024L) {
            return "安装包为空或过小";
        }
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            android.content.pm.PackageInfo pi = pm.getPackageArchiveInfo(
                    apk.getAbsolutePath(), android.content.pm.PackageManager.GET_SIGNATURES);
            if (pi == null || !ctx.getPackageName().equals(pi.packageName)) {
                return "包名不符：" + (pi == null ? "读不出" : pi.packageName);
            }
            android.content.pm.PackageInfo cur = pm.getPackageInfo(ctx.getPackageName(),
                    android.content.pm.PackageManager.GET_SIGNATURES);
            android.content.pm.Signature[] a = pi.signatures;
            android.content.pm.Signature[] b = cur.signatures;
            boolean same = a != null && b != null && a.length > 0 && b.length > 0
                    && android.text.TextUtils.equals(
                            java.util.Arrays.toString(a), java.util.Arrays.toString(b));
            if (!same) {
                return "签名证书不一致，拒绝安装";
            }
        } catch (Throwable t) {
            return "安装包校验失败：" + t.getClass().getSimpleName();
        }
        try {
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    ctx, ctx.getPackageName() + ".fileprovider", apk);
            android.content.Intent view = new android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(view);
            android.util.Log.i("GateDiag", "INSTALL launcher started");
            return null;
        } catch (Throwable t) {
            android.util.Log.w("GateDiag", "INSTALL failed", t);
            return t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    private static String install(Activity act, File apk) {
        // 首选：FileProvider + ACTION_VIEW（落到 com.android.packageinstaller/.InstallStart）。
        // 为什么不用 PackageInstaller：这台小米电视的 packageinstaller 没有匹配
        // CONFIRM_INSTALL 的 Activity，commit 后系统拉不起确认界面（实测
        // ActivityNotFoundException）。而 InstallStart 只要求调用者声明
        // REQUEST_INSTALL_PACKAGES —— 本应用已声明且 appops 为 allow。
        try {
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    act, act.getPackageName() + ".fileprovider", apk);
            Intent view = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(view);
            android.util.Log.i("GateDiag", "APK_UPDATE installer via FileProvider");
            return null;
        } catch (Throwable t) {
            android.util.Log.w("GateDiag", "APK_UPDATE FileProvider 失败，退回 PackageInstaller", t);
        }
        // 兜底：PackageInstaller session（部分机型上 CONFIRM_INSTALL 可用）
        PackageInstaller pi = act.getPackageManager().getPackageInstaller();
        try {
            PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setAppPackageName(act.getPackageName());
            int id = pi.createSession(p);
            PackageInstaller.Session s = pi.openSession(id);
            try {
                try (FileInputStream in = new FileInputStream(apk);
                     OutputStream out = s.openWrite("base.apk", 0, apk.length())) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    s.fsync(out);
                }
                Intent result = new Intent(act, UpdateResultReceiver.class)
                        .putExtra("session", id);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    // API 31+ 要求显式声明可变性；低版本没有这个常量语义，别传
                    flags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent cb = PendingIntent.getBroadcast(act, id, result, flags);
                // commit 必须在 session 关闭之前调用
                s.commit(cb.getIntentSender());
            } finally {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
            android.util.Log.i("GateDiag", "APK_UPDATE commit session=" + id);
            return null;
        } catch (Throwable t) {
            android.util.Log.w("GateDiag", "APK_UPDATE install failed", t);
            return t.getClass().getSimpleName() + "：" + t.getMessage();
        }
    }
}
