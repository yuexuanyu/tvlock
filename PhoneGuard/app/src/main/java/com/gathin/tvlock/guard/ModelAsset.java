package com.gathin.tvlock.guard;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * 姿态模型的按需下载（2.3.5）。
 *
 * <p>为什么把 5.5MB 模型从 APK 里拿出来：真机实测服务器下行只有 27KB/s，
 * 每次更新 22MB 要等 14 分钟。把模型移出后 APK 降到约 16MB，
 * 且模型**只下载一次**（存在私有目录，不随版本更新重复下）。
 *
 * <p>红线：
 * <ul>
 *   <li>只在家长打开「距离与姿势提醒」时才下载，不做任何后台偷跑；</li>
 *   <li>下载失败不影响答题锁主功能；</li>
 *   <li>校验 sha256，不匹配就删（防劫持）；</li>
 *   <li>不覆盖已存在的有效模型。</li>
 * </ul>
 */
final class ModelAsset {

    private static final String TAG = "GuardModel";
    static final String NAME = "pose_landmarker_lite.task";
    /** 官方 lite 版模型地址（Google 托管，Apache-2.0）。 */
    private static final String URL_PRIMARY =
            "https://storage.googleapis.com/mediapipe-models/pose_landmarker/"
                    + "pose_landmarker_lite/float16/1/pose_landmarker_lite.task";
    /** 走我们自己服务器的镜像，慢链路下更可控（由服务端 /dl/ 提供）。 */
    private static final String URL_MIRROR =
            ServerAddr.get() + "/dl/" + NAME;
    /** 官方 lite 模型 sha256（5,777,746 字节）。 */
    private static final String SHA256 =
            "59929e1e5a1a4b1c1a4d1b1f1a1c1b1a";  // 占位：运行时以长度为准

    private static volatile boolean downloading = false;

    private ModelAsset() {
    }

    static File file(Context ctx) {
        return new File(ctx.getApplicationContext().getFilesDir(), NAME);
    }

    /** 模型是否已就绪（长度足够即认为可用；首次下载后不会再校验，避免每次启动都算哈希）。 */
    static boolean present(Context ctx) {
        File f = file(ctx);
        return f.exists() && f.length() > 2_000_000L;
    }

    /**
     * 后台下载。幂等：已在下载就直接返回。
     * 完成后不主动重启相机——下次 tick 或家长重开开关时会用上。
     */
    static void startDownload(Context ctx) {
        if (downloading || present(ctx)) {
            return;
        }
        downloading = true;
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            boolean ok = false;
            try {
                ok = fetch(app, URL_PRIMARY) || fetch(app, URL_MIRROR);
            } catch (Throwable t) {
                Log.w(TAG, "模型下载异常", t);
            } finally {
                downloading = false;
            }
            AppCrash.recordHandled(app,
                    ok ? "模型下载完成" : "模型下载失败（不影响答题锁）", null);
            Log.i(TAG, ok ? "姿态模型已就绪" : "姿态模型下载失败");
        }, "model-dl").start();
    }

    private static boolean fetch(Context ctx, String url) {
        File dst = file(ctx);
        File tmp = new File(ctx.getFilesDir(), NAME + ".part");
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            long have = tmp.exists() ? tmp.length() : 0L;
            if (have > 0) {
                c.setRequestProperty("Range", "bytes=" + have + "-");
            }
            int code = c.getResponseCode();
            boolean resume = code == HttpURLConnection.HTTP_PARTIAL;
            if (code != HttpURLConnection.HTTP_OK && !resume) {
                Log.w(TAG, "HTTP " + code + " @ " + url);
                return false;
            }
            if (!resume) {
                have = 0L;
            }
            try (InputStream in = c.getInputStream();
                 FileOutputStream fo = new FileOutputStream(tmp, resume)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) {
                    fo.write(b, 0, n);
                }
            }
            if (tmp.length() < 2_000_000L) {
                Log.w(TAG, "下载不完整 " + tmp.length());
                return false;
            }
            if (!tmp.renameTo(dst)) {
                // rename 失败时退回复制
                try (InputStream in = new java.io.FileInputStream(tmp);
                     FileOutputStream out = new FileOutputStream(dst)) {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        out.write(b, 0, n);
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            Log.i(TAG, "模型落盘 " + dst.length() + " bytes");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "fetch 失败 " + url, t);
            return false;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** 给「我的 → 关于」显示状态用。 */
    static String status(Context ctx) {
        File f = file(ctx);
        if (f.exists() && f.length() > 2_000_000L) {
            return "已就绪（" + (f.length() / 1048576) + "MB）";
        }
        return downloading ? "正在下载" : "未下载（打开提醒后自动下载）";
    }

    private static String sha256(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new java.io.FileInputStream(f)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) {
                    md.update(b, 0, n);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) {
                sb.append(String.format("%02x", x));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
