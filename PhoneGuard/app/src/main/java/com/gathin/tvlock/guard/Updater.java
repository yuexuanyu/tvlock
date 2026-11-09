package com.gathin.tvlock.guard;

import android.app.Activity;
import android.app.AlertDialog;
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
    private static final String SERVER = "https://erazer-msfv41qq.tail77240e.ts.net";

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
                    // 2.2.4：没有更新就什么都不做（不弹 toast、不留痕迹）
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

    private static void download(Activity act, String url, String vn, String sha256) {
        android.util.Log.i("OTA", "download start " + url);
        new Thread(() -> {
            try {
                File out = new File(act.getCacheDir(), "update.apk");
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(30000);
                if (c.getResponseCode() != 200) {
                    toast(act, "下载失败：HTTP " + c.getResponseCode());
                    return;
                }
                try (InputStream in = c.getInputStream();
                     FileOutputStream fo = new FileOutputStream(out)) {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        fo.write(b, 0, n);
                    }
                }
                android.util.Log.i("OTA", "download ok " + out.length() + " bytes");

                // P0-4：安装前校验，不过则删包拒绝。
                if (!verifyApk(out, act, sha256)) {
                    out.delete();
                    android.util.Log.w("OTA", "verify failed, rejected update");
                    toast(act, "安装包校验失败，已拒绝更新");
                    return;
                }
                act.runOnUiThread(() -> install(act, out));
            } catch (Exception e) {
                android.util.Log.w("OTA", "download failed", e);
                toast(act, "下载失败：" + e.getMessage());
            }
        }, "ota-download").start();
    }

    /**
     * 校验下载的 APK：
     *  1) 包名必须等于当前已装应用（防止借更新通道装别的包）；
     *  2) 签名证书必须与已装应用一致（证书锁定，防止换签名植入恶意代码）；
     *  3) 若服务端给了 sha256，则文件哈希必须匹配（防下载被篡改 / MITM）。
     * 三项全过才允许弹出系统安装。
     */
    private static boolean verifyApk(File apk, Activity act, String expectSha256) {
        try {
            PackageManager pm = act.getPackageManager();
            String pkg = act.getPackageName();

            PackageInfo ai = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (ai == null || ai.packageName == null) {
                android.util.Log.w("OTA", "verify: cannot read apk");
                return false;
            }
            if (!ai.packageName.equals(pkg)) {
                android.util.Log.w("OTA", "verify: package mismatch " + ai.packageName);
                return false;
            }
            PackageInfo ii = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            if (ii == null) {
                return false;
            }
            Signature[] a = signs(ai);
            Signature[] b = signs(ii);
            if (a == null || b == null || !sameSigners(a, b)) {
                android.util.Log.w("OTA", "verify: signature mismatch");
                return false;
            }
            if (expectSha256 != null && !expectSha256.isEmpty()
                    && !expectSha256.equalsIgnoreCase(sha256Of(apk))) {
                android.util.Log.w("OTA", "verify: sha256 mismatch");
                return false;
            }
            return true;
        } catch (Throwable t) {
            android.util.Log.w("OTA", "verify exception", t);
            return false;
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
