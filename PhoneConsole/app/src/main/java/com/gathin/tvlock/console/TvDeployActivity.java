package com.gathin.tvlock.console;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Typeface;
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
 * 「给电视装好知守电视端」—— 面向非技术用户的傻瓜界面。
 *
 * <p>用户不需要填任何东西：打开自动扫描，扫到的电视直接列成按钮，
 * 点一下就开始装（APK 已内置），装完自动完成授权/接管 HOME/停用原厂桌面。
 *
 * <p>唯一需要配合的一步：电视会弹「允许 USB 调试」，遥控器点一次允许。
 *
 * <p><b>2.2.6 界面重构</b>：与 {@code MainActivity} 共用 {@link ConsoleUi} 一套令牌。
 * 这一页的交互模型和主页不同 —— 主页是「表单 + 动作」，这一页是「等状态 + 选一个目标 + 看进度」，
 * 所以视觉上把「当前状态」提到最显眼的位置，日志降级为可折叠的次要信息。
 */
public class TvDeployActivity extends Activity {

    private static final int REQ_QR = 2002;

    private TextView statusView;        // 大号状态行（扫描中 / 找到 N 台 / 安装中 / 完成）
    private TextView statusDetail;      // 状态下面的补充一句
    private LinearLayout statusBox;     // 状态条容器（要动态换底色）
    private LinearLayout listBox;       // 设备列表
    private TextView logView;
    private LinearLayout logBody;
    private TextView logToggle;
    private TextView logPreview;
    private ScrollView logScroll;
    private Button rescanBtn;
    private Button qrBtn;
    private final StringBuilder log = new StringBuilder();
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ConsoleUi.applyWindow(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(ConsoleUi.BG);
        scroll.setFillViewport(true);

        LinearLayout root = ConsoleUi.page(this);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        buildHeader(root);
        buildStatusCard(root);
        buildDeviceListCard(root);
        buildActionsCard(root);
        buildLogCard(root);

        setContentView(scroll);
        autoScan();
    }

    private void buildHeader(LinearLayout root) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(ConsoleUi.pageTitle(this, "给电视装知守电视端"));

        TextView sub = new TextView(this);
        sub.setText("手机和电视连同一个 WiFi，点一下自动装好");
        sub.setTextSize(ConsoleUi.T_SUB);
        sub.setTextColor(ConsoleUi.SUB);
        sub.setPadding(0, ConsoleUi.dp(this, ConsoleUi.S1), 0, 0);
        txt.addView(sub);
        bar.addView(txt, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 返回：原来只能靠系统返回键，从主页点进来的用户经常以为卡住了
        Button back = ConsoleUi.textButton(this, "返回", v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ConsoleUi.dp(this, 40)));

        root.addView(bar);

        TextView ver = new TextView(this);
        ver.setText("内置电视版本 " + embeddedVersion());
        ver.setTextSize(ConsoleUi.T_CAP);
        ver.setTextColor(ConsoleUi.FAINT);
        ver.setPadding(0, ConsoleUi.dp(this, ConsoleUi.S2), 0, ConsoleUi.dp(this, ConsoleUi.S3));
        root.addView(ver);
    }

    /**
     * 状态条 —— 这一页最重要的信息。
     *
     * <p>原来状态是一行 15sp 的居中蓝字，和下面一堆按钮、日志混在一起，
     * 用户在客户家里隔半米看手机，最想知道的就是「现在到底什么情况」。
     * 现在给它独立卡片 + 5 种语义底色（进行中/成功/失败/待选/警告）。
     */
    private void buildStatusCard(LinearLayout root) {
        statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setPadding(ConsoleUi.dp(this, ConsoleUi.S4), ConsoleUi.dp(this, ConsoleUi.S3),
                ConsoleUi.dp(this, ConsoleUi.S4), ConsoleUi.dp(this, ConsoleUi.S3));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = ConsoleUi.dp(this, ConsoleUi.S3);
        statusBox.setLayoutParams(blp);

        statusView = new TextView(this);
        statusView.setTextSize(ConsoleUi.T_H2);
        statusView.setTypeface(Typeface.DEFAULT_BOLD);
        statusView.setIncludeFontPadding(false);
        statusBox.addView(statusView);

        statusDetail = new TextView(this);
        statusDetail.setTextSize(ConsoleUi.T_SUB);
        statusDetail.setLineSpacing(ConsoleUi.dp(this, 3), 1f);
        statusDetail.setPadding(0, ConsoleUi.dp(this, ConsoleUi.S1), 0, 0);
        statusBox.addView(statusDetail);

        root.addView(statusBox);
        setStatus("正在扫描局域网…", "通常 3~5 秒出结果", State.BUSY);
    }

    /** 设备列表卡片。列表为空时卡片本身承载「为什么没找到」的排查清单。 */
    private void buildDeviceListCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(listBox);
        root.addView(card);
    }

    private void buildActionsCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);
        card.addView(ConsoleUi.cardTitle(this, "找不到你的电视？"));
        card.addView(ConsoleUi.cardSub(this,
                "确认电视已开机、和手机连的是同一个 WiFi，并且打开了 ADB 调试。"));
        rescanBtn = ConsoleUi.secondary(this, "重新扫描", v -> autoScan());
        card.addView(rescanBtn);
        qrBtn = ConsoleUi.outline(this, "识别客户发来的二维码照片", v -> pickQr());
        card.addView(qrBtn);
        root.addView(card);
    }

    private void buildLogCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ConsoleUi.cardTitle(this, "安装过程"));

        logPreview = new TextView(this);
        logPreview.setTextSize(ConsoleUi.T_CAP);
        logPreview.setTextColor(ConsoleUi.LOG_DIM);
        logPreview.setSingleLine(true);
        logPreview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        plp.leftMargin = ConsoleUi.dp(this, ConsoleUi.S2);
        head.addView(logPreview, plp);

        logToggle = ConsoleUi.textButton(this, "展开", v ->
                setLogExpanded(logBody.getVisibility() != View.VISIBLE));
        head.addView(logToggle);
        card.addView(head);

        logBody = new LinearLayout(this);
        logBody.setOrientation(LinearLayout.VERTICAL);
        logBody.setVisibility(View.GONE);

        logScroll = new ScrollView(this);
        logScroll.setBackground(ConsoleUi.logPad(this));
        logView = ConsoleUi.logText(this);
        logScroll.addView(logView, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ConsoleUi.dp(this, 220));
        slp.topMargin = ConsoleUi.dp(this, ConsoleUi.S3);
        logBody.addView(logScroll, slp);

        card.addView(logBody);
        root.addView(card);
    }

    private void setLogExpanded(boolean on) {
        logBody.setVisibility(on ? View.VISIBLE : View.GONE);
        logToggle.setText(on ? "收起" : "展开");
        if (on) {
            logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
        }
    }

    // ────────────────────────── 状态条语义 ──────────────────────────

    private enum State { BUSY, OK, FAIL, IDLE, WARN }

    /**
     * 统一切换状态条。颜色 + 图标双编码，色觉障碍用户在灰度下也能凭 ✓/✗/! 分辨。
     */
    private void setStatus(String main, String detail, State s) {
        int bg;
        int fg;
        String icon;
        switch (s) {
            case OK:
                bg = ConsoleUi.GOOD_SOFT;
                fg = ConsoleUi.GOOD;
                icon = "\u2713 ";
                break;
            case FAIL:
                bg = ConsoleUi.DANGER_SOFT;
                fg = ConsoleUi.DANGER_TXT;
                icon = "\u2717 ";
                break;
            case WARN:
                bg = ConsoleUi.WARN_SOFT;
                fg = ConsoleUi.WARN_TXT;
                icon = "\u26A0 ";
                break;
            case BUSY:
            case IDLE:
            default:
                bg = ConsoleUi.PRIMARY_SOFT;
                fg = ConsoleUi.PRIMARY_DK;
                icon = "";
                break;
        }
        statusBox.setBackground(ConsoleUi.round(this, bg, ConsoleUi.R_MD));
        statusView.setText(icon + main);
        statusView.setTextColor(fg);
        statusDetail.setText(detail);
        statusDetail.setTextColor(ConsoleUi.SUB);
        statusDetail.setVisibility(detail == null || detail.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ────────────────────────── 扫描 ──────────────────────────

    private void autoScan() {
        if (busy) {
            return;
        }
        // 2.9.x：置位 busy 守卫。旧实现只「检查」不「置位」，扫描路径不纳入
        // setActionsEnabled，用户连点会并发跑出多份 scan 线程互相覆盖列表。
        busy = true;
        setActionsEnabled(false);
        setStatus("正在扫描局域网…", "通常 3~5 秒出结果", State.BUSY);
        listBox.removeAllViews();
        log("扫描局域网…");
        new Thread(() -> {
            try {
                List<LanScanner.Hit> hits = LanScanner.scan(null);
                runOnUiThread(() -> renderList(hits));
            } finally {
                busy = false;
                runOnUiThread(() -> setActionsEnabled(true));
            }
        }, "lan-scan").start();
    }

    private void renderList(List<LanScanner.Hit> hits) {
        listBox.removeAllViews();
        if (hits.isEmpty()) {
            setStatus("没找到电视", "按下面的三步检查后再扫一次", State.FAIL);
            listBox.addView(checklistItem("1", "手机和电视连的是同一个 WiFi",
                    "容易误连成访客网络，访客网络通常隔离设备"));
            listBox.addView(checklistItem("2", "电视已打开 ADB 调试",
                    "设置 → 账号与安全 → ADB 调试"));
            listBox.addView(checklistItem("3", "电视已开机且没在投屏或休眠", ""));
            log("✗ 没扫到设备");
            return;
        }
        setStatus("找到 " + hits.size() + " 台电视", "点下面任意一台开始安装", State.OK);
        for (LanScanner.Hit h : hits) {
            listBox.addView(deviceRow(h));
            log("  " + h.ip + (h.isOurTv ? "（知守电视端）" : ""));
        }
    }

    /**
     * 一台电视一行：IP 用等宽字体（运维要照着念/对），右侧徽标区分「已装 / 未装」。
     *
     * <p>原来整行是一个灰蓝底 Button，文字里塞 emoji「📺」——emoji 在不同 ROM 上
     * 尺寸和基线都不一致，而且「已装知守电视端」和普通设备只靠底色深浅区分，色弱用户分不出。
     */
    private View deviceRow(final LanScanner.Hit h) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(ConsoleUi.pressable(this,
                ConsoleUi.roundStroke(this, ConsoleUi.CARD,
                        h.isOurTv ? ConsoleUi.GOOD : ConsoleUi.LINE, 1, ConsoleUi.R_MD),
                ConsoleUi.R_MD));
        int p = ConsoleUi.dp(this, ConsoleUi.S3);
        row.setPadding(p, p, p, p);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ConsoleUi.dp(this, 64));
        rlp.bottomMargin = ConsoleUi.dp(this, ConsoleUi.S2);
        row.setLayoutParams(rlp);

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView ip = new TextView(this);
        ip.setText(h.ip);
        ip.setTextSize(ConsoleUi.T_BODY);
        ip.setTextColor(ConsoleUi.INK);
        ip.setTypeface(Typeface.MONOSPACE);
        txt.addView(ip);

        TextView meta = new TextView(this);
        meta.setText(h.isOurTv
                ? "已装知守电视端" + (h.model.isEmpty() ? "" : " · " + h.model)
                : "开了调试的设备，未装知守电视端");
        meta.setTextSize(ConsoleUi.T_CAP);
        meta.setTextColor(h.isOurTv ? ConsoleUi.GOOD : ConsoleUi.SUB);
        meta.setPadding(0, ConsoleUi.dp(this, 2), 0, 0);
        txt.addView(meta);
        row.addView(txt, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView go = ConsoleUi.badge(this, h.isOurTv ? "重装" : "安装",
                h.isOurTv ? ConsoleUi.GOOD : ConsoleUi.PRIMARY_DK,
                h.isOurTv ? ConsoleUi.GOOD_SOFT : ConsoleUi.PRIMARY_SOFT);
        row.addView(go);

        final String ipStr = h.ip;
        row.setOnClickListener(v -> deploy(ipStr));
        row.setClickable(true);
        return row;
    }

    /** 排查清单的一行：序号圆点 + 标题 + 说明。 */
    private View checklistItem(String no, String title, String desc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = ConsoleUi.dp(this, ConsoleUi.S3);
        row.setLayoutParams(rlp);

        TextView n = new TextView(this);
        n.setText(no);
        n.setTextSize(ConsoleUi.T_CAP);
        n.setTextColor(ConsoleUi.SUB);
        n.setGravity(Gravity.CENTER);
        n.setBackground(ConsoleUi.round(this, ConsoleUi.NEUTRAL_SOFT, 20));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ConsoleUi.dp(this, 22), ConsoleUi.dp(this, 22));
        nlp.rightMargin = ConsoleUi.dp(this, ConsoleUi.S2);
        row.addView(n, nlp);

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(ConsoleUi.T_SUB);
        t.setTextColor(ConsoleUi.INK);
        txt.addView(t);
        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(desc);
            d.setTextSize(ConsoleUi.T_CAP);
            d.setTextColor(ConsoleUi.SUB);
            d.setPadding(0, ConsoleUi.dp(this, 2), 0, 0);
            txt.addView(d);
        }
        row.addView(txt, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // ────────────────────────── 安装 ──────────────────────────

    private void deploy(String ip) {
        if (busy) {
            return;
        }
        busy = true;
        setActionsEnabled(false);
        listBox.removeAllViews();
        setStatus("正在安装到 " + ip, "全程不要锁屏；电视弹「允许 USB 调试」时请用遥控器点允许",
                State.BUSY);
        setLogExpanded(true);   // 安装过程用户会盯着看，这里主动展开

        new Thread(() -> {
            AdbClient adb = new AdbClient();
            try {
                File apk = extractApk();
                log("连接 " + ip + " …");
                KeyPair kp = AdbClient.loadOrCreateKey(this);
                adb.connect(ip, 5555, kp,
                        () -> {
                            log("⚠ 电视上弹了「允许 USB 调试」，请用遥控器点「允许」");
                            runOnUiThread(() -> setStatus("等待电视授权调试",
                                    "电视上弹出「允许 USB 调试」→ 用遥控器点「允许」", State.WARN));
                        });
                log("✓ 已连接：" + adb.shell("getprop ro.product.model").trim());
                boolean ok = DeployFlow.run(adb, apk, this::log);
                if (ok) {
                    runOnUiThread(() -> setStatus("装好了",
                            "电视已可以正常使用，知守电视端已在运行", State.OK));
                    log("===== 完成，电视已可以正常使用 =====");
                } else {
                    runOnUiThread(() -> setStatus("安装有失败项",
                            "展开下面的「安装过程」看哪一步失败", State.FAIL));
                    log("===== 有步骤失败，看上面日志 =====");
                }
            } catch (Exception e) {
                runOnUiThread(() -> setStatus("连接失败",
                        "常见原因：电视没开 ADB、不在同一 WiFi、或没点「允许调试」", State.FAIL));
                log("✗ " + e.getClass().getSimpleName() + " " + e.getMessage());
                log("  常见原因：电视没开 ADB、手机和电视不在同一 WiFi、"
                        + "或电视上没点「允许调试」");
            } finally {
                adb.close();
                busy = false;
                runOnUiThread(() -> setActionsEnabled(true));
            }
        }, "deploy").start();
    }

    /** 安装期间禁用所有会打网络的按钮，避免重复触发装两遍。 */
    private void setActionsEnabled(boolean on) {
        ConsoleUi.setEnabled(this, rescanBtn, on);
        ConsoleUi.setEnabled(this, qrBtn, on);
        rescanBtn.setText(on ? "重新扫描" : "安装中…");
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
        setStatus("正在识别二维码…", "本地识别，不上传任何图片", State.BUSY);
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
                runOnUiThread(() -> setStatus("识别到了二维码",
                        text.length() > 60 ? text.substring(0, 60) + "…" : text, State.OK));
            } catch (Exception e) {
                log("✗ 没识别到二维码");
                runOnUiThread(() -> setStatus("没识别到二维码",
                        "换一张更清晰、二维码占满画面的照片再试", State.FAIL));
            }
        }, "qr").start();
    }

    private void log(String s) {
        String t = "[" + new java.text.SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new java.util.Date()) + "] " + s + "\n";
        // StringBuilder 被 UI 线程与多个后台线程同时 append，必须同步，否则并发
        // toString/append 会丢行或抛 StringIndexOutOfBounds。
        synchronized (log) {
            log.append(t);
        }
        runOnUiThread(() -> {
            if (logView == null) {
                return;
            }
            final String snapshot;
            synchronized (log) {
                snapshot = log.toString();
            }
            logView.setText(ConsoleUi.colorize(snapshot));
            logPreview.setText(s);
            logPreview.setTextColor(s.startsWith("\u2717") ? ConsoleUi.LOG_ERR : ConsoleUi.LOG_DIM);
            if (logScroll.getVisibility() == View.VISIBLE) {
                logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
            }
        });
    }
}
