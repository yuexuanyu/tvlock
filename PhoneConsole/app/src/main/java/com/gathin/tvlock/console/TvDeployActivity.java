package com.gathin.tvlock.console;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.KeyPair;
import java.util.List;
import java.util.Locale;

/**
 * 「给电视装好答题锁」—— 面向非技术用户的傻瓜界面。
 *
 * <p>用户不需要填任何东西：打开自动扫描，扫到的电视直接列成按钮，
 * 点一下就开始装（APK 已内置），装完自动完成授权/接管 HOME/停用原厂桌面。
 *
 * <p>唯一需要配合的一步：电视会弹「允许 USB 调试」，遥控器点一次允许。
 */
public class TvDeployActivity extends Activity {

    private static final int REQ_QR = 2002;

    private TextView statusView;
    private LinearLayout listBox;
    private TextView logView;
    private Button rescanBtn;
    private final StringBuilder log = new StringBuilder();
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#F5F7FB"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("给电视装好答题锁");
        title.setTextSize(22);
        title.setTextColor(Color.parseColor("#16233B"));
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("手机和电视连同一个 WiFi，点一下就能装好：\n"
                + "安装、授权、接管 HOME 键、替换原厂桌面，全部自动完成。");
        sub.setTextSize(13);
        sub.setTextColor(Color.parseColor("#66788F"));
        sub.setGravity(Gravity.CENTER_HORIZONTAL);
        sub.setLineSpacing(dp(3), 1f);
        sub.setPadding(0, dp(6), 0, dp(12));
        root.addView(sub);

        TextView ver = new TextView(this);
        ver.setText("内置电视版本：" + embeddedVersion());
        ver.setTextSize(12);
        ver.setTextColor(Color.parseColor("#7A8CA6"));
        ver.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(ver);

        statusView = new TextView(this);
        statusView.setText("正在扫描局域网…");
        statusView.setTextSize(15);
        statusView.setTextColor(Color.parseColor("#1B4F9C"));
        statusView.setGravity(Gravity.CENTER_HORIZONTAL);
        statusView.setPadding(0, dp(18), 0, dp(10));
        root.addView(statusView);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rescanBtn = button("重新扫描", v -> autoScan());
        root.addView(rescanBtn);

        root.addView(button("识别客户发来的二维码照片", v -> pickQr()));

        TextView logTitle = new TextView(this);
        logTitle.setText("安装过程");
        logTitle.setTextSize(15);
        logTitle.setTextColor(Color.parseColor("#1B4F9C"));
        logTitle.setPadding(0, dp(16), 0, dp(6));
        root.addView(logTitle);

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTextColor(Color.parseColor("#233047"));
        logView.setBackgroundColor(Color.parseColor("#E9EEF7"));
        logView.setPadding(dp(10), dp(10), dp(10), dp(10));
        logView.setTextIsSelectable(true);
        root.addView(logView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));

        setContentView(scroll);
        autoScan();
    }

    private void autoScan() {
        if (busy) {
            return;
        }
        statusView.setText("正在扫描局域网…");
        statusView.setTextColor(Color.parseColor("#1B4F9C"));
        listBox.removeAllViews();
        log("扫描局域网…");
        new Thread(() -> {
            List<LanScanner.Hit> hits = LanScanner.scan(null);
            runOnUiThread(() -> renderList(hits));
        }, "lan-scan").start();
    }

    private void renderList(List<LanScanner.Hit> hits) {
        listBox.removeAllViews();
        if (hits.isEmpty()) {
            statusView.setText("没找到电视");
            statusView.setTextColor(Color.parseColor("#C0392B"));
            TextView tip = new TextView(this);
            tip.setText("请检查：\n① 手机和电视连的是同一个 WiFi（别连访客网络）\n"
                    + "② 电视「设置 → 账号与安全 → ADB 调试」已打开\n"
                    + "③ 电视已开机，没在投屏或休眠");
            tip.setTextSize(13);
            tip.setTextColor(Color.parseColor("#7A8CA6"));
            tip.setLineSpacing(dp(3), 1f);
            tip.setPadding(dp(4), dp(8), dp(4), dp(8));
            listBox.addView(tip);
            log("✗ 没扫到设备");
            return;
        }
        statusView.setText("找到 " + hits.size() + " 台，点一下就装");
        statusView.setTextColor(Color.parseColor("#1B7F4B"));
        for (LanScanner.Hit h : hits) {
            Button b = new Button(this);
            b.setText(h.isOurTv ? "📺 " + h.ip + "　（已装答题锁）" : "📺 " + h.ip);
            b.setTextSize(15);
            b.setAllCaps(false);
            b.setBackgroundColor(h.isOurTv
                    ? Color.parseColor("#DDF3E6") : Color.parseColor("#E4EDFA"));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
            lp.bottomMargin = dp(8);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> deploy(h.ip));
            listBox.addView(b);
            log("  " + h.ip + (h.isOurTv ? "（答题锁电视）" : ""));
        }
    }

    private void deploy(String ip) {
        if (busy) {
            return;
        }
        busy = true;
        rescanBtn.setEnabled(false);
        listBox.removeAllViews();
        statusView.setText("正在安装到 " + ip + " …");
        statusView.setTextColor(Color.parseColor("#1B4F9C"));

        new Thread(() -> {
            AdbClient adb = new AdbClient();
            try {
                File apk = extractApk();
                log("连接 " + ip + " …");
                KeyPair kp = AdbClient.loadOrCreateKey(this);
                adb.connect(ip, 5555, kp,
                        () -> log("⚠ 电视上弹了「允许 USB 调试」，请用遥控器点「允许」"));
                log("✓ 已连接：" + adb.shell("getprop ro.product.model").trim());
                boolean ok = DeployFlow.run(adb, apk, this::log);
                if (ok) {
                    statusView.setText("装好了");
                    statusView.setTextColor(Color.parseColor("#1B7F4B"));
                    log("===== 完成，电视已可以正常使用 =====");
                } else {
                    statusView.setText("安装有失败项");
                    statusView.setTextColor(Color.parseColor("#C0392B"));
                    log("===== 有步骤失败，看上面日志 =====");
                }
            } catch (Exception e) {
                statusView.setText("连接失败");
                statusView.setTextColor(Color.parseColor("#C0392B"));
                log("✗ " + e.getClass().getSimpleName() + " " + e.getMessage());
                log("  常见原因：电视没开 ADB、手机和电视不在同一 WiFi、"
                        + "或电视上没点「允许调试」");
            } finally {
                adb.close();
                busy = false;
                runOnUiThread(() -> rescanBtn.setEnabled(true));
            }
        }, "deploy").start();
    }

    private File extractApk() throws Exception {
        File f = new File(getCacheDir(), "tv.apk");
        try (InputStream in = getAssets().open("tv.apk");
             FileOutputStream out = new FileOutputStream(f)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
            }
        }
        return f;
    }

    private String embeddedVersion() {
        File f = new File(getCacheDir(), "ver.apk");
        try (InputStream in = getAssets().open("tv.apk");
             FileOutputStream out = new FileOutputStream(f)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
            }
        } catch (Exception e) {
            return "未知";
        }
        try {
            PackageInfo pi = getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
            return pi == null ? "未知" : pi.versionName + "（" + pi.versionCode + "）";
        } catch (Exception e) {
            return "未知";
        } finally {
            f.delete();
        }
    }

    private void pickQr() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        startActivityForResult(i, REQ_QR);
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_QR || result != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        new Thread(() -> {
            try {
                Bitmap bmp = MediaStore.Images.Media.getBitmap(getContentResolver(), uri);
                int w = bmp.getWidth();
                int h = bmp.getHeight();
                int[] px = new int[w * h];
                bmp.getPixels(px, 0, w, 0, 0, w, h);
                String text = new MultiFormatReader()
                        .decode(new BinaryBitmap(new HybridBinarizer(
                                new RGBLuminanceSource(w, h, px))))
                        .getText();
                log("识别到：" + text);
            } catch (Exception e) {
                log("✗ 没识别到二维码");
            }
        }, "qr").start();
    }

    private void log(String s) {
        String t = "[" + new java.text.SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new java.util.Date()) + "] " + s + "\n";
        log.append(t);
        runOnUiThread(() -> {
            logView.setText(log.toString());
            logView.post(() -> {
                ViewGroup p = (ViewGroup) logView.getParent();
                while (p != null && !(p instanceof ScrollView)) {
                    p = (ViewGroup) p.getParent();
                }
                if (p != null) {
                    ((ScrollView) p).fullScroll(ScrollView.FOCUS_DOWN);
                }
            });
        });
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(8);
        b.setLayoutParams(p);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
