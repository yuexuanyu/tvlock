package com.gathin.tvlock.console;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 电视答题锁 · 手机端运维助手（2.1.16）。
 *
 * <p>以前的「手机端」只是浏览器打开 /home 的网页，不是能装到手机上的应用。
 * 这个是真正的 Android 手机 APK，专给售后/运维用，解决三件事：
 * <ol>
 *   <li>看设备清单（对着客户拍来的照片核对 8 位识别码）</li>
 *   <li>客户报识别码或发二维码链接 → 直接授权开通，不用兑换码</li>
 *   <li><b>在手机上选电视的最新版 APK → 一键发布，电视 30 秒内 OTA</b></li>
 * </ol>
 *
 * <p>安全：本机只存服务器地址和管理口令，<b>不内置任何签名密钥</b>。
 * APK 元数据的 HMAC 由服务端算，手机只负责上传文件。
 * 纯 Java + 系统 API，无第三方依赖，离线可编。
 */
public class MainActivity extends Activity {

    private static final String PREFS = "console";
    private static final String K_SERVER = "server";
    private static final String K_TOKEN = "token";
    private static final String DEFAULT_SERVER = "https://erazer-msfv41qq.tail77240e.ts.net";
    private static final int REQ_APK = 1001;

    private EditText serverEdit;
    private EditText tokenEdit;
    private EditText deviceEdit;
    private EditText daysEdit;
    private EditText codeEdit;
    private TextView logView;
    private final StringBuilder log = new StringBuilder();

    // 操作开始前在主线程抓一份输入快照，供后台网络线程使用
    private volatile String pendingDevice = "";
    private volatile String pendingDays = "30";
    private volatile String pendingCode = "";

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 从 prefs 读，避免后台线程直接碰 UI 控件（EditText 不是线程安全的）。 */
    private String server() {
        String s = prefs().getString(K_SERVER, DEFAULT_SERVER);
        return s == null || s.trim().isEmpty() ? DEFAULT_SERVER : s.trim().replaceAll("/+$", "");
    }

    private String token() {
        String t = prefs().getString(K_TOKEN, "");
        return t == null ? "" : t.trim();
    }

    /** 主线程调用：任何操作前先把当前输入存好，用户不点「保存」也不会用旧值。 */
    private void saveSettings() {
        String s = serverEdit.getText().toString().trim().replaceAll("/+$", "");
        String t = tokenEdit.getText().toString().trim();
        prefs().edit()
                .putString(K_SERVER, s.isEmpty() ? DEFAULT_SERVER : s)
                .putString(K_TOKEN, t)
                .apply();
    }

    /** 主线程调用：抓齐所有输入框的值。 */
    private void captureInputs() {
        saveSettings();
        pendingDevice = deviceEdit.getText().toString().trim();
        String d = daysEdit.getText().toString().trim();
        pendingDays = d.isEmpty() ? "30" : d;
        pendingCode = codeEdit.getText().toString().trim();
    }

    private void log(String line) {
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new java.util.Date());
        log.append("[").append(stamp).append("] ").append(line).append("\n");
        runOnUiThread(() -> {
            logView.setText(log.toString());
            // 让外层 ScrollView 滚到底，始终看到最新一条
            ViewParentHolder.post(logView, this);
        });
    }

    /** 把日志区滚到底（延迟到布局完成后）。 */
    private static final class ViewParentHolder {
        static void post(TextView v, Activity act) {
            v.post(() -> {
                ViewGroup parent = (ViewGroup) v.getParent();
                while (parent != null && !(parent instanceof ScrollView)) {
                    parent = (ViewGroup) parent.getParent();
                }
                if (parent != null) {
                    ((ScrollView) parent).fullScroll(ScrollView.FOCUS_DOWN);
                }
            });
        }
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    // ────────────────────────── UI ──────────────────────────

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
        title.setText("电视答题锁 · 运维助手");
        title.setTextSize(22);
        title.setTextColor(Color.parseColor("#16233B"));
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("手机上看设备 / 授权 / 给电视发布最新版");
        sub.setTextSize(14);
        sub.setTextColor(Color.parseColor("#66788F"));
        sub.setGravity(Gravity.CENTER_HORIZONTAL);
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        root.addView(section("连接设置"));
        serverEdit = addEdit(root, "服务器地址", prefs().getString(K_SERVER, DEFAULT_SERVER), false);
        tokenEdit = addEdit(root, "管理口令（TVLOCK_ADMIN_TOKEN）",
                prefs().getString(K_TOKEN, ""), true);
        root.addView(button("保存设置", v -> {
            captureInputs();
            log("已保存。服务器：" + server());
            toast("已保存");
        }));

        root.addView(section("① 给电视改造安装（手机当电脑用）"));
        root.addView(button("打开「给电视改造安装」", v ->
                startActivity(new android.content.Intent(this, TvDeployActivity.class))));

        root.addView(section("② 设备与授权"));
        deviceEdit = addEdit(root, "设备识别码 / 客户发来的二维码链接", "", false);
        daysEdit = addEdit(root, "开通天数（月30 / 季90 / 年365）", "30", false);
        daysEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        root.addView(button("刷新设备清单", v -> { captureInputs(); runAsync(this::listDevices); }));
        root.addView(button("给这台电视授权", v -> { captureInputs(); runAsync(this::grant); }));

        root.addView(section("② 给电视发布最新版（核心）"));
        codeEdit = addEdit(root, "版本号 code（自动从 APK 读取；留空即可）", "", false);
        codeEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        root.addView(button("选择电视 APK 并发布", v -> { captureInputs(); pickApk(); }));

        TextView hint = new TextView(this);
        hint.setText("发布后：电视 30 秒内收到，进「家长设置」点「立即更新」即可安装。\n"
                + "APK 元数据的签名由服务端计算，这个 App 里不放任何密钥。");
        hint.setTextSize(13);
        hint.setTextColor(Color.parseColor("#66788F"));
        hint.setPadding(0, dp(8), 0, dp(12));
        root.addView(hint);

        root.addView(section("版本"));
        root.addView(button("检查更新", v ->
                Updater.check(this, "console", BuildConfig.VERSION_CODE, false)));

        root.addView(section("运行日志"));
        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextColor(Color.parseColor("#233047"));
        logView.setBackgroundColor(Color.parseColor("#E9EEF7"));
        logView.setPadding(dp(12), dp(12), dp(12), dp(12));
        logView.setTextIsSelectable(true);
        root.addView(logView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));

        setContentView(scroll);
        log("就绪。先填管理口令并保存，然后就能刷新设备 / 发布 APK。");
        Updater.check(this, "console", BuildConfig.VERSION_CODE, true);
    }

    private TextView section(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(16);
        t.setTextColor(Color.parseColor("#1B4F9C"));
        t.setPadding(0, dp(16), 0, dp(6));
        return t;
    }

    private EditText addEdit(LinearLayout root, String label, String value, boolean password) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setTextColor(Color.parseColor("#66788F"));
        t.setPadding(0, dp(6), 0, 0);
        root.addView(t);
        EditText e = new EditText(this);
        e.setText(value);
        e.setTextSize(15);
        e.setSingleLine(true);
        if (password) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        root.addView(e, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(15);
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

    private void runAsync(Runnable r) {
        new Thread(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                log("✗ " + t.getClass().getSimpleName() + "：" + t.getMessage());
            }
        }, "console-net").start();
    }

    private boolean requireToken() {
        if (token().isEmpty()) {
            log("✗ 请先填管理口令并点「保存设置」。");
            toast("缺管理口令");
            return false;
        }
        return true;
    }

    // ────────────────────────── 网络 ──────────────────────────

    private String request(String path, String method, byte[] body,
                           String[] extraHeaders, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(server() + path).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("X-Admin-Token", token());
            c.setRequestProperty("User-Agent", "tvlock-console/1.0");
            if (extraHeaders != null) {
                for (int i = 0; i + 1 < extraHeaders.length; i += 2) {
                    c.setRequestProperty(extraHeaders[i], extraHeaders[i + 1]);
                }
            }
            if (body != null) {
                c.setDoOutput(true);
                if (extraHeaders == null || !has(extraHeaders, "Content-Type")) {
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                }
                if (body.length > 64 * 1024) {
                    c.setFixedLengthStreamingMode(body.length);
                }
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body);
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            String text = in == null ? "" : readAll(in);
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code + " " + text);
            }
            return text;
        } finally {
            c.disconnect();
        }
    }

    private static boolean has(String[] hs, String key) {
        for (int i = 0; i + 1 < hs.length; i += 2) {
            if (hs[i].equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) {
            o.write(b, 0, n);
        }
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    // ────────────────────────── 业务 ──────────────────────────

    private void listDevices() {
        if (!requireToken()) {
            return;
        }
        log("查询设备清单…");
        String s;
        try {
            s = request("/admin/subscription", "POST", new byte[0], null, 30000);
        } catch (Exception e) {
            log("✗ 查询失败：" + e.getMessage());
            return;
        }
        try {
            JSONObject j = new JSONObject(s);
            JSONArray devs = j.optJSONArray("devices");
            JSONArray accs = j.optJSONArray("accounts");
            log("账号 " + (accs == null ? 0 : accs.length())
                    + " 个，设备 " + (devs == null ? 0 : devs.length()) + " 台：");
            if (devs != null) {
                for (int i = 0; i < devs.length(); i++) {
                    JSONObject d = devs.getJSONObject(i);
                    log("  " + d.optString("short")
                            + "  " + (d.optBoolean("online") ? "在线" : "离线")
                            + "  " + (d.optBoolean("bound") ? "已绑定" : "未绑定")
                            + "  " + d.optString("state")
                            + "  剩 " + d.optInt("days_left") + " 天");
                }
            }
        } catch (Exception e) {
            log("返回解析失败：" + s.substring(0, Math.min(200, s.length())));
        }
    }

    private void grant() {
        if (!requireToken()) {
            return;
        }
        String input = pendingDevice;
        if (input.isEmpty()) {
            log("✗ 填设备识别码（电视扫码卡上的 8 位）或客户发来的二维码链接。");
            return;
        }
        String days = pendingDays;
        // 含 /q/ 说明是二维码链接，走 qr 参数；否则按短码/完整识别码走 device
        String body;
        try {
            if (input.contains("/q/")) {
                body = "qr=" + java.net.URLEncoder.encode(input, "UTF-8")
                        + "&days=" + java.net.URLEncoder.encode(days, "UTF-8");
            } else {
                body = "device=" + java.net.URLEncoder.encode(input, "UTF-8")
                        + "&days=" + java.net.URLEncoder.encode(days, "UTF-8");
            }
        } catch (Exception e) {
            log("✗ 参数编码失败：" + e.getMessage());
            return;
        }
        log("授权中… " + input + " / " + days + " 天");
        String s;
        try {
            s = request("/admin/grant", "POST",
                    body.getBytes(StandardCharsets.UTF_8), null, 30000);
        } catch (Exception e) {
            log("✗ 授权失败：" + e.getMessage());
            return;
        }
        try {
            JSONObject j = new JSONObject(s);
            JSONObject sub = j.optJSONObject("subscription");
            log("✓ 已开通设备 " + j.optString("device") + "，" + j.optInt("days") + " 天"
                    + (sub == null ? "" : "；状态 " + sub.optString("state")
                    + "，剩 " + sub.optInt("days_left") + " 天"));
            toast("授权成功");
        } catch (Exception e) {
            log("✓ " + s.substring(0, Math.min(200, s.length())));
        }
    }

    private void pickApk() {
        if (!requireToken()) {
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        // 用 */* 更保险：不少文件管理器不认 application/vnd.android.package-archive
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_APK);
        } catch (Exception e) {
            log("✗ 打不开文件选择器：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_APK || result != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        final String name = fileNameOf(uri);
        if (!name.toLowerCase(Locale.US).endsWith(".apk")) {
            log("✗ 选的文件不是 .apk：" + name);
            return;
        }
        captureInputs();   // 选文件期间用户可能改了 code，重新抓一次
        runAsync(() -> publish(uri, name));
    }

    private String fileNameOf(Uri uri) {
        String[] proj = {android.provider.OpenableColumns.DISPLAY_NAME};
        android.database.Cursor c = getContentResolver().query(uri, proj, null, null, null);
        if (c != null) {
            try {
                if (c.moveToFirst()) {
                    String n = c.getString(0);
                    if (n != null && !n.isEmpty()) {
                        return n;
                    }
                }
            } finally {
                c.close();
            }
        }
        String p = uri.getLastPathSegment();
        return p == null ? "KioskLauncher.apk" : p;
    }

    private void publish(Uri uri, String name) {
        try {
            byte[] data;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new IllegalStateException("读不到文件");
                }
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) {
                    o.write(b, 0, n);
                }
                data = o.toByteArray();
            }
            log("读到 " + name + "（" + (data.length / 1024) + " KB）");

            // 关键：versionCode 必须等于 APK 内部真实值。
            // 若随便猜一个数（比如从 2.2.0 算出 20200），电视装完 vc=44 后
            // 服务端仍挂着 20200，会永远提示「发现新版本」。
            // 用 PackageManager.getPackageArchiveInfo 直接读，100% 准确。
            File staged = new File(getFilesDir(), "staged.apk");
            String realVn = "";
            int realVc = 0;
            try {
                try (FileOutputStream fo = new FileOutputStream(staged)) {
                    fo.write(data);
                }
                PackageInfo pi = getPackageManager()
                        .getPackageArchiveInfo(staged.getAbsolutePath(), 0);
                if (pi != null) {
                    realVn = pi.versionName == null ? "" : pi.versionName;
                    realVc = pi.versionCode;
                }
            } catch (Throwable t) {
                log("! 读 APK 内建版本失败：" + t.getClass().getSimpleName()
                        + "，退回文件名解析");
            } finally {
                // 不留缓存文件
                //noinspection ResultOfMethodCallIgnored
                staged.delete();
            }

            String vn = realVn.isEmpty() ? versionNameFrom(name) : realVn;
            int autoVc = realVc > 0 ? realVc : codeFromVersion(vn);
            String manual = pendingCode;
            int vc;
            try {
                vc = manual.isEmpty() ? autoVc : Integer.parseInt(manual);
            } catch (NumberFormatException e) {
                vc = autoVc;
            }
            if (vn.isEmpty() || vc <= 0) {
                log("✗ 读不出版本号。请确认选的是电视的发布版 APK，"
                        + "或在上面手工填一个等于 APK 内建 versionCode 的数。");
                return;
            }
            log("APK 内建版本：v" + vn + "（code " + autoVc + "）"
                    + (realVc > 0 ? "" : " ← 从文件名推断，建议核对"));

            log("发布中… v" + vn + "（code " + vc + "），请稍等");
            String[] headers = {
                    "Content-Type", "application/vnd.android.package-archive",
                    "X-Apk-File", name,
                    "X-Apk-Name", vn,
                    "X-Apk-Code", String.valueOf(vc),
            };
            String s = request("/admin/publish-apk", "POST", data, headers, 180000);
            JSONObject j = new JSONObject(s);
            log("✓ 发布成功：" + j.optString("version_name")
                    + "（code " + j.optInt("version_code") + "）");
            log("  sha256 " + j.optString("sha256"));
            log("  下载地址 " + j.optString("url"));
            log("  电视 30 秒内会收到，进「家长设置」→「立即更新」即可安装。");
            toast("发布成功，等电视轮询");
        } catch (Throwable t) {
            log("✗ 发布失败：" + t.getClass().getSimpleName() + " " + t.getMessage());
            toast("发布失败，看日志");
        }
    }

    /** KioskLauncher-2.2.0.apk → 2.2.0。 */
    private static String versionNameFrom(String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d+\\.\\d+\\.\\d+)").matcher(name);
        return m.find() ? m.group(1) : "";
    }

    /** 2.2.0 → 20200（保证比真实 vc 大且随版本递增；用户可手工改）。 */
    private static int codeFromVersion(String vn) {
        String[] p = vn.split("\\.");
        try {
            int a = Integer.parseInt(p[0]);
            int b = p.length > 1 ? Integer.parseInt(p[1]) : 0;
            int c = p.length > 2 ? Integer.parseInt(p[2]) : 0;
            return a * 10000 + b * 100 + c;
        } catch (Exception e) {
            return 0;
        }
    }
}
