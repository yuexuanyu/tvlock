package com.gathin.tvlock.console;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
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
 * 知守运维端 · 手机端运维助手（2.1.16）。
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
 *
 * <p><b>2.2.6 界面重构</b>：所有颜色/字号/间距/圆角收口到 {@link ConsoleUi}，
 * 原来「标题 + 一列全宽按钮 + 220dp 死高日志框」改成「分组卡片 + 四级按钮权重 +
 * 可折叠日志」。布局规则见 {@code docs/57-手机端运维助手-UI重构规格.md}。
 */
public class MainActivity extends Activity {

    private static final String PREFS = "console";
    private static final String K_SERVER = "server";
    private static final String K_TOKEN = "token";
    private static final String DEFAULT_SERVER = ServerAddr.get();
    private static final int REQ_APK = 1001;

    private EditText serverEdit;
    private EditText tokenEdit;
    private EditText deviceEdit;
    private EditText daysEdit;
    private EditText codeEdit;
    private TextView logView;
    private final StringBuilder log = new StringBuilder();

    // 2.9.69 老师看板：把状态视图提升为字段，供 renderSummary 使用
    private TextView boardStat;
    private LinearLayout boardList;

    // ── 2.2.6 新增的界面状态 ──
    private ScrollView logScroll;          // 日志自身的滚动容器（不再滚动整页）
    private LinearLayout logBody;          // 日志正文容器，折叠时 GONE
    private TextView logPreview;           // 折叠时显示最后一行
    private TextView logToggle;
    private LinearLayout settingsBody;     // 连接设置正文，折叠时 GONE
    private TextView settingsToggle;
    private TextView settingsSummary;      // 「已配置 · 口令 ✓」一行摘要
    private TextView connBadge;            // 页头右上角的状态徽标
    private Button[] dayChips;             // 30 / 90 / 365 快捷天数
    private Button grantBtn;
    private Button publishBtn;
    private Button refreshBtn;

    /**
     * 耗时操作的互斥锁（2.2.6）。
     *
     * <p>为什么必须有：/admin/grant 是<b>累加</b>语义，弱网下用户看不到任何反馈就会再点一次，
     * 两次请求都成功 → 客户白白多得 30 天订阅，是真金白银的损失。
     * 改造前一个连接中、一个已成功的请求会并发跑完，界面上没有任何迹象。
     *
     * <p>用 volatile 而不是 synchronized 块：这里只需要「同一时刻只放一个人进去」，
     * 抢锁失败的一方应当<b>立刻返回</b>并提示，而不是排队等第二个请求打出去。
     */
    private volatile boolean busy;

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
        refreshConnState();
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
        // StringBuilder 被 UI 线程与多个后台线程同时读写（部署/扫描/授权/发布回调），
        // 必须同步：先同步追加，再到 UI 线程里同步快照，避免 append 与 toString 并发
        // 导致丢行或 StringIndexOutOfBounds。
        synchronized (log) {
            log.append("[").append(stamp).append("] ").append(line).append("\n");
        }
        final boolean failed = line.startsWith("\u2717");     // ✗
        runOnUiThread(() -> {
            if (logView == null) {
                return;
            }
            final String snapshot;
            synchronized (log) {
                snapshot = log.toString();
            }
            logView.setText(ConsoleUi.colorize(snapshot));
            logPreview.setText(lastLine(snapshot));
            logPreview.setTextColor(failed ? ConsoleUi.LOG_ERR : ConsoleUi.LOG_DIM);
            // 失败一定要被看见：折叠着就自动展开。成功的例行输出不打扰用户。
            if (failed) {
                setLogExpanded(true);
            }
            if (logScroll.getVisibility() == View.VISIBLE) {
                logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
            }
        });
    }

    /** 日志最后一条（去掉时间戳前缀），给折叠态做一行预览。 */
    private String lastLine(String all) {
        int end = all.lastIndexOf('\n');
        if (end <= 0) {
            return "";
        }
        int start = all.lastIndexOf('\n', end - 1);
        String s = all.substring(start + 1, end);
        int brace = s.indexOf(']');
        return brace >= 0 ? s.substring(brace + 1).trim() : s.trim();
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    // ────────────────────────── UI ──────────────────────────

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
        buildDeployCard(root);      // ① 装机（低频，装机当天用）
        buildGrantCard(root);       // ② 授权（最高频，主按钮在这）
        buildPublishCard(root);     // ③ 发布（核心，影响面最大）
        buildSettingsCard(root);    // 连接设置（填一次就不管 → 折叠 + 沉底）
        buildLogCard(root);         // 运行日志（按需看 → 折叠，出错自动展开）
        buildTeacherBoard(root);
        buildFooter(root);

        setContentView(scroll);

        refreshConnState();
        // 首次使用（还没存口令）自动展开连接设置，否则用户找不到从哪开始
        if (token().isEmpty()) {
            setSettingsExpanded(true);
        }

        log("就绪。先填管理口令并保存，然后就能刷新设备 / 发布 APK。");
        Updater.check(this, "console", BuildConfig.VERSION_CODE, true);
    }

    /** 页头：标题 + 定位说明 + 右上角连接状态徽标。 */
    private void buildHeader(LinearLayout root) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(ConsoleUi.pageTitle(this, "运维助手"));

        TextView sub = new TextView(this);
        sub.setText("知守运维端 · 手机端");
        sub.setTextSize(ConsoleUi.T_SUB);
        sub.setTextColor(ConsoleUi.SUB);
        sub.setPadding(0, ConsoleUi.dp(this, ConsoleUi.S1), 0, 0);
        txt.addView(sub);
        row.addView(txt, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        connBadge = ConsoleUi.badge(this, "\u2014", ConsoleUi.SUB, ConsoleUi.NEUTRAL_SOFT);
        row.addView(connBadge);

        root.addView(row);
    }

    /** ① 给电视改造安装 —— 跨页面跳转，用最低权重（描边按钮）。 */
    private void buildDeployCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);
        card.addView(ConsoleUi.cardTitle(this, "① 给电视改造安装"));
        card.addView(ConsoleUi.cardSub(this,
                "装知守电视端、授权、接管 HOME 键、替换原厂桌面。手机和电视连同一个 WiFi，点一下自动完成。"));
        card.addView(ConsoleUi.outline(this, "打开安装向导", v ->
                startActivity(new Intent(this, TvDeployActivity.class))));
        root.addView(card);
    }

    /** ② 设备与授权 —— 最高频的动作，给主按钮。 */
    private void buildGrantCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);
        card.addView(ConsoleUi.cardTitle(this, "② 设备与授权"));
        card.addView(ConsoleUi.cardSub(this,
                "填电视开机页上的 8 位识别码，或直接粘贴客户发来的二维码链接。"));

        LinearLayout dev = ConsoleUi.field(this,
                "设备识别码 / 二维码链接", "例如 3F9A2C71", "", 0);
        deviceEdit = (EditText) dev.getChildAt(1);
        card.addView(dev);

        // 天数：数字输入框是唯一真值来源，胶囊只是快捷写入，用户仍可手填任意天数
        TextView dayLabel = new TextView(this);
        dayLabel.setText("开通天数");
        dayLabel.setTextSize(ConsoleUi.T_SUB);
        dayLabel.setTextColor(ConsoleUi.SUB);
        dayLabel.setPadding(0, ConsoleUi.dp(this, ConsoleUi.S3), 0, 0);
        card.addView(dayLabel);

        LinearLayout chips = ConsoleUi.row(this, ConsoleUi.S2);
        String[] presets = {"30", "90", "365"};
        dayChips = new Button[presets.length];
        for (int i = 0; i < presets.length; i++) {
            final String days = presets[i];
            Button b = ConsoleUi.chip(this, days + " 天", v -> {
                daysEdit.setText(days);
                syncDayChips();
            });
            dayChips[i] = b;
            chips.addView(b, ConsoleUi.slot(this, i == 0));
        }
        card.addView(chips);

        daysEdit = ConsoleUi.input(this, "30", "30", ConsoleUi.INPUT_NUMBER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ConsoleUi.dp(this, ConsoleUi.TOUCH));
        dlp.topMargin = ConsoleUi.dp(this, ConsoleUi.S2);
        card.addView(daysEdit, dlp);
        // 手填天数时同步胶囊高亮（不拦截输入）
        daysEdit.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                syncDayChips();
            }
        });

        LinearLayout acts = ConsoleUi.row(this, ConsoleUi.S4);
        refreshBtn = ConsoleUi.secondary(this, "刷新设备清单", v -> {
            captureInputs();
            runGuarded("刷新设备清单", this::listDevices);
        });
        grantBtn = ConsoleUi.primary(this, "给这台电视授权", v -> {
            captureInputs();
            // 必须走 runGuarded：/admin/grant 是累加语义，连点两次 = 客户多拿 30 天
            runGuarded("授权", this::grant);
        });
        // 2.9.58：真机截图发现「给这台电视授权」在等宽两列里被压成两行、下半截被裁掉。
        // 改为**纵向两行**：主操作独占整行，次要操作在下面一行。窄屏/大字体都不会再截断。
        acts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ConsoleUi.dp(this, ConsoleUi.TOUCH));
        grantBtn.setLayoutParams(gp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ConsoleUi.dp(this, ConsoleUi.TOUCH));
        rp.topMargin = ConsoleUi.dp(this, ConsoleUi.S2);
        refreshBtn.setLayoutParams(rp);
        acts.addView(grantBtn);     // 主操作在上
        acts.addView(refreshBtn);
        card.addView(acts);

        root.addView(card);
        syncDayChips();
    }

    /** ③ 发布新版 —— 会影响所有在线电视，主按钮 + 发布前二次确认。 */
    private void buildPublishCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);
        card.addView(ConsoleUi.cardTitle(this, "③ 给电视发布新版"));
        card.addView(ConsoleUi.cardSub(this,
                "选一个 APK 上传到服务器，电视 30 秒内会收到更新提示。"
                        + "版本号自动从 APK 内读取，一般不用填。"));

        LinearLayout code = ConsoleUi.field(this, "版本号 code（可选，留空自动读取）",
                "留空即可", "", ConsoleUi.INPUT_NUMBER);
        codeEdit = (EditText) code.getChildAt(1);
        card.addView(code);

        publishBtn = ConsoleUi.primary(this, "选择 APK 并发布", v -> {
            captureInputs();
            pickApk();
        });
        card.addView(publishBtn);

        // 影响面提示：这条是这个页面唯一会「一改全变」的动作，必须写在按钮下方而不是藏进帮助
        TextView warn = new TextView(this);
        warn.setText("影响范围：所有在线电视。发布后进「家长设置 → 立即更新」即可安装。");
        warn.setTextSize(ConsoleUi.T_CAP);
        warn.setTextColor(ConsoleUi.WARN_TXT);
        warn.setBackground(ConsoleUi.round(this, ConsoleUi.WARN_SOFT, 8));
        warn.setPadding(ConsoleUi.dp(this, ConsoleUi.S3), ConsoleUi.dp(this, ConsoleUi.S2),
                ConsoleUi.dp(this, ConsoleUi.S3), ConsoleUi.dp(this, ConsoleUi.S2));
        warn.setLineSpacing(ConsoleUi.dp(this, 3), 1f);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = ConsoleUi.dp(this, ConsoleUi.S3);
        card.addView(warn, wlp);

        root.addView(card);
    }

    /**
     * 连接设置 —— 「填一次就不管」的部分。
     *
     * <p>默认折叠，只留一行摘要（服务器 + 口令是否已配），沉到页面下方。
     * 原因是它每装一台机器只用一次，却占了原来首屏最贵的位置；
     * 但也不能藏进菜单：首次使用必须一眼能找到，所以「口令为空时自动展开」。
     */
    private void buildSettingsCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(ConsoleUi.cardTitle(this, "连接设置"));
        settingsSummary = new TextView(this);
        settingsSummary.setTextSize(ConsoleUi.T_CAP);
        settingsSummary.setTextColor(ConsoleUi.SUB);
        settingsSummary.setPadding(0, ConsoleUi.dp(this, ConsoleUi.S1), 0, 0);
        txt.addView(settingsSummary);
        head.addView(txt, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        settingsToggle = ConsoleUi.textButton(this, "展开", v -> toggleSettings());
        head.addView(settingsToggle);
        card.addView(head);

        settingsBody = new LinearLayout(this);
        settingsBody.setOrientation(LinearLayout.VERTICAL);
        settingsBody.setVisibility(View.GONE);

        // 服务器地址：交付版 ServerAddr.ALLOW_OVERRIDE=false，这里如实做成只读展示，
        // 避免「界面上写着不能改、其实改得动」这种自相矛盾（见规格文档 §6 发现 1）。
        if (ServerAddr.ALLOW_OVERRIDE) {
            LinearLayout f1 = ConsoleUi.field(this, "服务器地址", DEFAULT_SERVER,
                    prefs().getString(K_SERVER, DEFAULT_SERVER), ConsoleUi.INPUT_TEXT);
            serverEdit = (EditText) f1.getChildAt(1);
            settingsBody.addView(f1);
        } else {
            serverEdit = ConsoleUi.input(this, DEFAULT_SERVER, server(), ConsoleUi.INPUT_TEXT);
            settingsBody.addView(readonlyField("服务器地址（交付版固定）", server()));
        }

        LinearLayout f2 = ConsoleUi.field(this, "管理口令（TVLOCK_ADMIN_TOKEN）",
                "服务端设定的口令", prefs().getString(K_TOKEN, ""), ConsoleUi.INPUT_PASSWORD);
        tokenEdit = (EditText) f2.getChildAt(1);
        settingsBody.addView(f2);

        settingsBody.addView(ConsoleUi.secondary(this, "保存设置", v -> {
            captureInputs();
            log("已保存。服务器：" + server());
            toast("已保存");
            setSettingsExpanded(false);
        }));

        card.addView(settingsBody);
        root.addView(card);
    }

    /** 只读展示字段（服务器地址在交付版不可改）。 */
    private View readonlyField(String label, String value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = ConsoleUi.dp(this, ConsoleUi.S3);
        box.setLayoutParams(blp);

        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(ConsoleUi.T_SUB);
        t.setTextColor(ConsoleUi.SUB);
        box.addView(t);

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(ConsoleUi.T_SUB);
        v.setTextColor(ConsoleUi.INK);
        v.setTypeface(Typeface.MONOSPACE);
        v.setBackground(ConsoleUi.round(this, ConsoleUi.NEUTRAL_SOFT, ConsoleUi.R_SM));
        v.setPadding(ConsoleUi.dp(this, ConsoleUi.S3), ConsoleUi.dp(this, ConsoleUi.S3),
                ConsoleUi.dp(this, ConsoleUi.S3), ConsoleUi.dp(this, ConsoleUi.S3));
        v.setTextIsSelectable(true);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = ConsoleUi.dp(this, ConsoleUi.S2);
        box.addView(v, vlp);
        return box;
    }

    /**
     * 运行日志 —— 不占死屏的关键：折叠成一行摘要，出错自动展开。
     *
     * <p>原来是 220dp 固定高度的浅灰框，永远占着首屏下方；真实使用中它 90% 时间是空的，
     * 而真正需要看的时候又只能看 8 行。现在折叠态只占一行，展开态给 200dp 并自带滚动。
     */
    private void buildLogCard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView title = ConsoleUi.cardTitle(this, "运行日志");
        head.addView(title);

        logPreview = new TextView(this);
        logPreview.setTextSize(ConsoleUi.T_CAP);
        logPreview.setTextColor(ConsoleUi.LOG_DIM);
        logPreview.setSingleLine(true);
        logPreview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        plp.leftMargin = ConsoleUi.dp(this, ConsoleUi.S2);
        head.addView(logPreview, plp);

        logToggle = ConsoleUi.textButton(this, "展开", v -> toggleLog());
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
                ViewGroup.LayoutParams.MATCH_PARENT, ConsoleUi.dp(this, 200));
        slp.topMargin = ConsoleUi.dp(this, ConsoleUi.S3);
        logBody.addView(logScroll, slp);

        Button clear = ConsoleUi.textButton(this, "清空日志", v -> {
            log.setLength(0);
            logView.setText("");
            logPreview.setText("");
            log("日志已清空。");
        });
        LinearLayout row = ConsoleUi.row(this, ConsoleUi.S1);
        row.setGravity(android.view.Gravity.END);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ConsoleUi.dp(this, 40));
        clear.setLayoutParams(clp);
        row.addView(clear);
        logBody.addView(row);

        card.addView(logBody);
        root.addView(card);
    }

    /** 页脚：版本号 + 检查更新（低频，文字按钮，不抢视觉）。 */
    // ────────────────────────── 2.9.69 老师看板 ──────────────────────────

    /**
     * 老师看板：让老师/运维在手机上直接看班级与答题汇总。
     * 数据来自服务端 teacher/* 接口，与电视端后台页同源。
     */
    private void buildTeacherBoard(LinearLayout root) {
        LinearLayout card = ConsoleUi.card(this);
        card.addView(ConsoleUi.cardTitle(this, "老师看板（班级与答题汇总）"));
        card.addView(ConsoleUi.note(this, "点「加载」看当前班级每个孩子闯关数与正确率", 2));

        boardStat = ConsoleUi.note(this, "尚未加载", 0);
        card.addView(boardStat);

        boardList = new LinearLayout(this);
        boardList.setOrientation(LinearLayout.VERTICAL);
        card.addView(boardList);

        Button load = ConsoleUi.primary(this, "加载班级数据", v ->
                loadTeacherBoard());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ConsoleUi.dp(this, 46));
        lp.topMargin = ConsoleUi.dp(this, 8);
        card.addView(load, lp);

        root.addView(card);
    }

    private void loadTeacherBoard() {
        if (boardStat == null) {
            return;
        }
        if (!requireToken()) {
            boardStat.setText("请先填写服务器地址与管理口令");
            return;
        }
        boardStat.setText("加载中…");
        boardList.removeAllViews();
        runGuarded("teacher/summary", () -> {
            try {
                final String body = request("/api/v1/teacher/summary",
                        "GET", null, null, 15000);
                runOnUiThread(() -> renderSummary(body));
            } catch (Throwable t) {
                final String msg = t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : ": " + t.getMessage());
                runOnUiThread(() -> boardStat.setText("加载失败（" + msg + "）"));
            }
        });
    }

    /** 渲染老师看板返回的数据。 */
    private void renderSummary(final String body) {
        runOnUiThread(() -> {
            try {
                JSONObject o = new JSONObject(body);
                JSONArray students = o.optJSONArray("students");
                if (students == null) {
                    boardStat.setText("暂无班级数据（先生成班级码）");
                    return;
                }
                    StringBuilder sb = new StringBuilder();
                    sb.append("共 ").append(students.length()).append(" 个孩子\n");
                    double sumAcc = 0;
                    int sumLv = 0;
                    for (int i = 0; i < students.length(); i++) {
                        JSONObject st = students.optJSONObject(i);
                        if (st == null) {
                            continue;
                        }
                        int lv = st.optInt("levels", 0);
                        int acc = st.optInt("accuracy", 0);
                        sumLv += lv;
                        sumAcc += acc;
                        String name = st.optString("nickname", "—");
                        String subject = st.optString("subject", "");
                        String line = (i + 1) + ". " + name + "（" + subject + "）"
                                + "  闯关 " + lv + " 关  正确率 "
                                + (acc / 100.0) + "%";
                        row(boardList, line, i < students.length() - 1);
                        sb.append(line).append("\n");
                    }
                    if (students.length() > 0) {
                        sb.append("\n平均闯关 ")
                                .append(String.format(Locale.US, "%.1f", sumLv / (double) students.length()))
                                .append(" 关 · 平均正确率 ")
                                .append(String.format(Locale.US, "%.1f%%",
                                        sumAcc / (double) students.length() / 100.0));
                    }
                    boardStat.setText(sb.toString());
                } catch (Exception e) {
                    boardStat.setText("解析失败：" + e.getClass().getSimpleName());
                }
            });
    }

    private void row(LinearLayout parent, String text, boolean last) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(ConsoleUi.T_CAP);
        t.setTextColor(ConsoleUi.INK);
        t.setPadding(ConsoleUi.dp(this, 6), ConsoleUi.dp(this, 8),
                ConsoleUi.dp(this, 6), last ? ConsoleUi.dp(this, 10) : ConsoleUi.dp(this, 8));
        if (!last) {
            t.setBackground(ConsoleUi.roundStroke(this, ConsoleUi.CARD,
                    ConsoleUi.LINE, 1, 8));
        }
        parent.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void buildFooter(LinearLayout root) {
        LinearLayout row = ConsoleUi.row(this, ConsoleUi.S2);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView ver = new TextView(this);
        ver.setText("运维助手 " + BuildConfig.VERSION_NAME
                + "（code " + BuildConfig.VERSION_CODE + "）");
        ver.setTextSize(ConsoleUi.T_CAP);
        ver.setTextColor(ConsoleUi.FAINT);
        row.addView(ver, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button check = ConsoleUi.textButton(this, "检查更新", v ->
                Updater.check(this, "console", BuildConfig.VERSION_CODE, false));
        row.addView(check, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ConsoleUi.dp(this, 40)));

        root.addView(row);
    }

    // ────────────────────────── 折叠 / 状态同步 ──────────────────────────

    private void toggleSettings() {
        setSettingsExpanded(settingsBody.getVisibility() != View.VISIBLE);
    }

    private void setSettingsExpanded(boolean on) {
        settingsBody.setVisibility(on ? View.VISIBLE : View.GONE);
        settingsToggle.setText(on ? "收起" : "展开");
    }

    private void toggleLog() {
        setLogExpanded(logBody.getVisibility() != View.VISIBLE);
    }

    private void setLogExpanded(boolean on) {
        if (logBody == null) {
            return;
        }
        logBody.setVisibility(on ? View.VISIBLE : View.GONE);
        logToggle.setText(on ? "收起" : "展开");
        if (on) {
            logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
        }
    }

    /** 胶囊选中态与 daysEdit 实际值保持一致（手填 45 天时三个胶囊都不亮）。 */
    private void syncDayChips() {
        if (dayChips == null || daysEdit == null) {
            return;
        }
        String cur = daysEdit.getText().toString().trim();
        String[] presets = {"30", "90", "365"};
        for (int i = 0; i < dayChips.length; i++) {
            ConsoleUi.setChipSelected(this, dayChips[i], presets[i].equals(cur));
        }
    }

    /**
     * 刷新页头徽标与连接设置摘要。
     *
     * <p>把「口令配好没有」做成常驻可见的状态，是因为改造前它只体现在日志里：
     * 用户点「刷新设备」失败后得去翻日志才知道是缺口令，而这个失败本可以提前看见。
     */
    private void refreshConnState() {
        boolean hasToken = !token().isEmpty();
        if (connBadge != null) {
            connBadge.setText(hasToken ? "已配置" : "未配置口令");
            connBadge.setTextColor(hasToken ? ConsoleUi.GOOD : ConsoleUi.WARN_TXT);
            connBadge.setBackground(ConsoleUi.round(this,
                    hasToken ? ConsoleUi.GOOD_SOFT : ConsoleUi.WARN_SOFT, 6));
        }
        if (settingsSummary != null) {
            settingsSummary.setText(hasToken ? "已配置 · 口令 ✓" : "还没填管理口令，点右侧展开");
            settingsSummary.setTextColor(hasToken ? ConsoleUi.SUB : ConsoleUi.WARN_TXT);
        }
    }

    private int dp(int v) {
        return ConsoleUi.dp(this, v);
    }

    /**
     * 抢互斥锁并跑一个后台任务。
     *
     * <p>三点纪律：
     * <ol>
     *   <li>抢不到锁就<b>当场拒绝</b>（toast + 日志），不排队——排队等于把重复请求原样打给服务端；</li>
     *   <li>锁的获取与释放在<b>主线程</b>完成，保证按钮状态与 {@code busy} 永不撕裂；</li>
     *   <li>无论成功失败都在 finally 里放锁，避免一次异常把整个 App 锁死。</li>
     * </ol>
     *
     * @param label 写进日志的动作名，同时决定按钮的禁用范围
     */
    private void runGuarded(String label, Runnable r) {
        if (busy) {
            log("✗ 上一个操作还没结束（" + label + "），请等它完成。");
            toast("正在处理，请稍候");
            return;
        }
        busy = true;
        setActionsEnabled(false);
        log("开始：" + label);
        new Thread(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                log("✗ " + t.getClass().getSimpleName() + "：" + t.getMessage());
            } finally {
                runOnUiThread(() -> {
                    busy = false;
                    setActionsEnabled(true);
                });
            }
        }, "console-net").start();
    }

    /** 统一启停所有会打网络的按钮。禁用时降低不透明度，让「现在别点」在视觉上成立。 */
    private void setActionsEnabled(boolean on) {
        if (grantBtn != null) {
            ConsoleUi.setEnabled(this, grantBtn, on);
        }
        if (refreshBtn != null) {
            ConsoleUi.setEnabled(this, refreshBtn, on);
        }
        if (publishBtn != null) {
            ConsoleUi.setEnabled(this, publishBtn, on);
        }
        if (publishBtn != null) {
            publishBtn.setText(on ? "选择 APK 并发布" : "发布中…");
        }
        if (grantBtn != null) {
            grantBtn.setText(on ? "给这台电视授权" : "处理中…");
        }
        if (refreshBtn != null) {
            refreshBtn.setText(on ? "刷新设备清单" : "查询中…");
        }
    }

    // 注意：这里刻意没有保留无锁的 runAsync()。
    // 改造前所有操作都走它，谁都能在弱网下连点两次「授权」→ 服务端累加两次订阅（真实亏钱）。
    // 唯一入口是 runGuarded()，需要后台任务时请用它。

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

    /**
     * 2.9.56：授权防重入。弱网下连点两次，服务端是**累加**语义
     * （base=max(grant_until,now) 再 +days），客户会白得双倍天数。
     *
     * <p>与 {@link #busy} 的分工（两道防线，不重复）：
     * <ul>
     *   <li>{@code busy} = 界面层的全局互斥：任何一个网络动作在跑，所有相关按钮都禁用、点了变灰；</li>
     *   <li>{@code granting} = 业务方法自身的守卫：即使将来有人绕过按钮直接调 {@code grant()}，
     *       或按钮禁用逻辑被改坏，这里仍然挡住第二次请求。</li>
     * </ul>
     * 必须 {@code volatile}：写在后台线程、读在主线程，缺了它 JVM 允许读到陈旧值，
     * 守卫在真机上就可能偶发失效 —— 而这正是本守卫存在的唯一意义。
     */
    private volatile boolean granting;

    private void grant() {
        if (granting) {
            log("上次授权还没完成，请稍等…");
            return;
        }
        if (!requireToken()) {
            return;
        }
        granting = true;
        try {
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
        } finally {
            granting = false;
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
        confirmPublish(uri, name);
    }

    /**
     * 发布前二次确认（2.2.6 新增）。
     *
     * <p>改造前选完文件就直接开传：一个误触会把半成品推给<b>所有</b>在线电视，
     * 而这是 App 里唯一「影响面覆盖全部客户设备、且不容易撤回」的动作。
     * 这里把版本号、文件名、影响面一次性摆出来，确认按钮用危险色，
     * 与「刷新设备清单」这类只读动作在视觉上彻底分开。
     */
    private void confirmPublish(Uri uri, String name) {
        new AlertDialog.Builder(this)
                .setTitle("确认发布到所有电视？")
                .setMessage("文件：" + name
                        + "\n版本号：" + (pendingCode.isEmpty() ? "自动从 APK 读取" : pendingCode)
                        + "\n\n发布会替换服务器上的当前版本，"
                        + "所有在线电视 30 秒内都会收到更新提示。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认发布", (d, w) -> {
                    log("发布：" + name);
                    runGuarded("发布 APK", () -> publish(uri, name));
                })
                .show();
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
                    // 2.9.56：**发布前必须校验包名**。
                    // 旧版只校验扩展名和大小，把运维助手自己的 APK（或任意 .apk）
                    // 选进来也会"发布成功"，然后所有电视 OTA 到一个装不上的包。
                    if (!"com.ts.launcher".equals(pi.packageName)) {
                        log("✗ 这不是电视端的 APK（包名 " + pi.packageName
                                + "，应为 com.ts.launcher）。已中止发布。");
                        toast("选错包了：这是 " + pi.packageName);
                        return;
                    }
                    realVn = pi.versionName == null ? "" : pi.versionName;
                    realVc = pi.versionCode;
                } else {
                    log("✗ 读不出 APK 信息（文件可能损坏或不是 APK）。已中止发布。");
                    return;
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
