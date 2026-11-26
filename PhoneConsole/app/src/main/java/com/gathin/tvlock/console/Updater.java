package com.gathin.tvlock.console;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * App 自更新（OTA）。
 *
 * <p>流程：查服务端 {@code /api/v1/app/latest?channel=} → 比 versionCode →
 * 有新版本就提示 → 下载 APK → 拉起系统安装。
 *
 * <p><b>为什么不能静默装</b>：Android 限制，普通应用必须让用户点一次系统安装确认。
 * 要真正静默，只有 Device Owner 的 {@code installExistingPackage} 或系统签名。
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
                if (vc <= currentVc) {
                    // 2.2.4：没有更新就什么都不做（不弹 toast、不留痕迹）
                    return;
                }
                String url = j.optString("url", "");
                act.runOnUiThread(() -> new AlertDialog.Builder(act)
                        .setTitle("发现新版本 " + vn)
                        .setMessage("当前版本比服务器上的旧，建议更新。\n下载完会弹出系统安装确认。")
                        .setPositiveButton("立即更新", (d, w) -> download(act, url, vn))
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
            try (InputStream in = c.getInputStream()) {
                // 2.9.x：循环读到 EOF。旧实现只 read 一次 4096 字节，latest 响应若超过
                // 4KB（多字段/长 URL）会被截断，JSONObject 解析失败误报「检查失败」。
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0) {
                    bos.write(b, 0, n);
                }
                return new JSONObject(new String(bos.toByteArray(), "UTF-8"));
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void download(Activity act, String url, String vn) {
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
                act.runOnUiThread(() -> install(act, out));
            } catch (Exception e) {
                android.util.Log.w("OTA", "download failed", e);
                toast(act, "下载失败：" + e.getMessage());
            }
        }, "ota-download").start();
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
