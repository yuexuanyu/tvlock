package com.gathin.tvlock.guard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 儿童闯关首页（2.9.68）。
 *
 * <p>孩子在这里取名字、挑头像、选年级和科目开始闯关，查看排行榜。
 * <b>关键约束</b>：闯关进行中，原有强制知守不生效（{@link ChallengeGate}），
 * 但护眼检测与休息计时照常进行。
 *
 * <p>成绩由服务端权威判分（本题选项洗牌、答案只在服务端），客户端不能伪造。
 */
public class KidsHomeActivity extends Activity {

    private static final String[] EMOJIS = {
            "🦊", "🐼", "🐯", "🐨", "🦁", "🐸", "🐵", "🐰",
            "🐻", "🐶", "🐱", "🦄", "🐲", "🐧", "🦉", "🐢"
    };
    private static final String[] AVATAR_IDS = {
            "fox_01", "panda_02", "tiger_03", "koala_04", "lion_05", "frog_06",
            "monkey_07", "rabbit_08", "bear_09", "dog_10", "cat_11", "unicorn_12",
            "dragon_13", "penguin_14", "owl_15", "turtle_16"
    };
    private static final String[] GRADES = {
            "一年级", "二年级", "三年级", "四年级", "五年级", "六年级"
    };
    private static final String[] SUBJECTS = {"数学", "语文", "英语"};

    private LinearLayout root;
    // 2.9.70：悬浮底栏 + 老师关卡分组
    private FrameLayout frame;
    private ScrollView sv;
    private LinearLayout dockBar;
    private TextView pendingTitle;
    private TextView doneTitle;
    private LinearLayout doneBox;
    private LinearLayout practiceBox;
    /** 4.1.1：科目卡行单独持有，切科目时只重画这一行，不再重建整页导致老师关卡闪一下。 */
    private LinearLayout subRow;
    private int childId;
    private android.app.AlertDialog pickDlg;  // 4.1.0 书写测试选科目弹窗
    private String nickname;
    private String avatarId;
    private String grade;
    private String subject = "数学";
    /** 已闯关数 / 星数（从服务端拉取，用于英雄区数据条）。 */
    private int levelsNow = 0;
    /** 3.9.0：今日练习进度（记忆曲线每天每科 10 题）。 */
    private int dailyLeft = 0;
    private int dailyDone = 0;
    private TextView todayLine;
    /** 4.1.3：「今日还差」数字 View，切换科目时先用本地缓存秒变，不等网络。 */
    private TextView todayLeftNum;
    /** 4.1.3：按日期缓存每科今日剩余题数，切科目/离线秒显。 */
    private String todayKey() {
        String day = new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date());
        return "kid_daily_left_" + subject + "_" + day;
    }
    private int readDailyCache(int fallback) {
        try {
            android.content.SharedPreferences p = getSharedPreferences("guard", MODE_PRIVATE);
            String day = new java.text.SimpleDateFormat("yyyy-MM-dd",
                    java.util.Locale.US).format(new java.util.Date());
            String k = "kid_daily_cached_day";
            if (day.equals(p.getString(k, ""))) {
                return p.getInt(todayKey(), fallback);
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }
    private void writeDailyCache(int left) {
        try {
            android.content.SharedPreferences p = getSharedPreferences("guard", MODE_PRIVATE);
            String day = new java.text.SimpleDateFormat("yyyy-MM-dd",
                    java.util.Locale.US).format(new java.util.Date());
            p.edit().putString("kid_daily_cached_day", day)
                    .putInt(todayKey(), left).apply();
        } catch (Throwable ignored) {
        }
    }
    /** 3.9.0：绑了老师 → 科目/年级由老师定，孩子不能自己改。 */
    private boolean boundToTeacher = false;
    private String teacherName = "";
    private int starsNow = 0;
    /** 工具模式：今日打卡状态。 */
    private final boolean[] todayFlags = new boolean[4];
    private int todayDone = 0;
    /** 当天已经结算过星星的任务数，防重复保存刷星。 */
    private int starsSettledToday = 0;
    /** 4.4.10：登录状态条构建时的登录态。家长在账号 tab 登录后返回本页，
     *  onResume 若发现登录态变了就重建 UI，否则顶部红条一直不刷新。 */
    private boolean loginStripState = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 2.9.69：手机锁竖屏；平板(sw600dp)允许横屏走专用布局
        try {
            if (getResources().getBoolean(R.bool.allow_landscape)) {
                setRequestedOrientation(android.content.pm.ActivityInfo
                        .SCREEN_ORIENTATION_UNSPECIFIED);
            }
        } catch (Throwable ignored) {
        }
        setTitle("闯关打卡");
        // 2.9.70：外层 FrameLayout —— 上层的 ScrollView 装滚动内容，
        // 底部悬浮条单独挂在 FrameLayout 上（gravity=BOTTOM），不随内容滚动。
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Ui.BG);
        sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        frame.addView(sv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // 3.9.33 平板/横屏：内容限宽居中，手机竖屏不受影响
        setContentView(KidsUi.isWide(this) ? KidsUi.adaptiveFrame(this, frame) : frame);

        loadProfile();
        buildUi();
        refreshProgress();
        refreshPractices();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 4.4.10：家长在账号 tab 登录后返回，登录态已变 → 重建整页让顶部状态条刷新
        // （addLoginStrip 只在 buildUi 时读一次，原先要 force-stop 重启才显示已登录）。
        if (ConfigSync.loggedIn(this) != loginStripState) {
            loadProfile();
            buildUi();
            refreshProgress();
            refreshPractices();
        }
        // 2.9.68：闯关首页也属于"闯关场景"——孩子在这里取名字、选科目、看排行，
        // 都是学习行为，不该被强制知守打断。真机实测：不豁免时 QuizActivity
        // 会直接盖住闯关首页，孩子根本进不去。
        // 护眼检测与休息计时**不受影响**（ChallengeGate 只跳过知守与观看计时）。
        ChallengeGate.onEnter();
    }

    @Override
    protected void onPause() {
        // 离开闯关首页时，若游戏页也没在前台，则退出闯关态、恢复所有管控。
        // 游戏页自己会在 onResume 里再置位，不会互相干扰。
        ChallengeGate.onExit();
        super.onPause();
    }

    private void loadProfile() {
        android.content.SharedPreferences p =
                getSharedPreferences("guard", MODE_PRIVATE);
        childId = p.getInt("kid_child_id", 0);
        nickname = p.getString("kid_nickname", "");
        avatarId = p.getString("kid_avatar", AVATAR_IDS[0]);
        grade = p.getString("kid_grade", GRADES[0]);
        subject = p.getString("kid_subject", SUBJECTS[0]);
        // 工具模式：今日打卡按日期保存，隔天自动清零
        String day = new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date());
        if (day.equals(p.getString("kid_checkin_day", ""))) {
            todayDone = p.getInt("kid_checkin_done", 0);
            starsSettledToday = p.getInt("kid_checkin_settled", 0);
            String flags = p.getString("kid_checkin_flags", "");
            for (int i = 0; i < todayFlags.length && i < flags.length(); i++) {
                todayFlags[i] = flags.charAt(i) == '1';
            }
        }
    }

    private void saveProfile() {
        getSharedPreferences("guard", MODE_PRIVATE).edit()
                .putInt("kid_child_id", childId)
                .putString("kid_nickname", nickname)
                .putString("kid_avatar", avatarId)
                .putString("kid_grade", grade)
                .putString("kid_subject", subject)
                .putString("kid_checkin_day", new java.text.SimpleDateFormat("yyyy-MM-dd",
                        java.util.Locale.US).format(new java.util.Date()))
                .putInt("kid_checkin_done", todayDone)
                .putInt("kid_checkin_settled", starsSettledToday)
                .putString("kid_checkin_flags", flagsString())
                .apply();
    }

    private String flagsString() {
        StringBuilder sb = new StringBuilder();
        for (boolean b : todayFlags) sb.append(b ? '1' : '0');
        return sb.toString();
    }

    /**
     * 登录状态条：家长入口前置到首屏。
     *
     * <p>用户反馈"登录注册藏得深、开始要的功能还得用户找"——
     * 以前要 闯关页→家长模式→输口令→我的 四层才能登录。
     * 这里在首屏直接显示：未登录→醒目的"家长登录/注册"按钮；
     * 已登录→显示账号名（轻量，不打扰孩子）。
     */
    private void addLoginStrip(boolean toolMode) {
        boolean logged = ConfigSync.loggedIn(this);
        loginStripState = logged;  // 4.4.10：记录本次构建的登录态，onResume 比对
        // 3.9.25：整行改成「账号信息 + 右侧⚙️小圆按钮」。家长入口不再悬浮在
        // frame 右上角（会压住英雄卡片的圆角/光晕），而是并进这条状态栏，好看且不挡角。
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(KidsUi.dp(this, 12), KidsUi.dp(this, 8),
                KidsUi.dp(this, 8), KidsUi.dp(this, 8));
        bar.setBackground(Ui.round(logged ? 0xFFF0F6FF : 0xFFFFE9E9, 12, this));

        TextView txt = new TextView(this);
        txt.setTextSize(toolMode ? 13 : 14);
        txt.setTextColor(logged ? KidsUi.MUTED : KidsUi.BAD_TXT);
        txt.setText(logged ? "👤 已登录：" + ConfigSync.user(this)
                : "⚠️ 家长请先登录账号（成绩和排行榜需要）");
        txt.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!logged) {
            txt.setOnClickListener(v -> showDirectLoginDialog());
        }
        bar.addView(txt);

        TextView gear = new TextView(this);
        gear.setText("⚙️");
        gear.setTextSize(18);
        gear.setGravity(Gravity.CENTER);
        int gs = KidsUi.dp(this, 36);
        gear.setBackground(Ui.round(KidsUi.INK, 18, this));
        gear.setTextColor(Color.WHITE);
        gear.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class)));
        bar.addView(gear, new LinearLayout.LayoutParams(gs, gs));

        root.addView(bar);
    }

    /** 从闯关页直接登录/注册（跳过家长模式口令，家长在自己的设备上操作）。 */
    private void showDirectLoginDialog() {
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle("家长登录 / 注册");
        b.setMessage("闯关成绩、排行榜需要账号。\n孩子闯关不用登录，家长登录是为了保存进度。");
        b.setPositiveButton("登录", (d, w) -> {
            // 复用 MainActivity 的登录逻辑（通过 Intent 带参数让它直接弹登录框）
            Intent it = new Intent(this, MainActivity.class);
            it.putExtra("direct_login", true);
            startActivity(it);
        });
        b.setNeutralButton("注册", (d, w) -> {
            Intent it = new Intent(this, MainActivity.class);
            it.putExtra("direct_register", true);
            startActivity(it);
        });
        b.setNegativeButton("稍后", null);
        b.show();
    }

    /** 4-6 年级 = 工具模式；1-3 年级 = 游戏模式。 */
    private boolean isToolMode() {
        // 调试：debug tool 强制工具模式（方便真机验证，普通用户无入口）
        if ("tool".equals(getIntent().getStringExtra("debug"))) return true;
        for (int i = 4; i < GRADES.length; i++) {
            if (GRADES[i].equals(grade)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 工具模式首页（大孩子）：安静的打卡清单 + 时间轴，
     * 借鉴「小橘子的学习工作台」——连续打卡/今日完成/星星三个数字、孩子自己勾。
     */
    private void buildToolUi() {
        // 0) 登录状态条
        addLoginStrip(true);

        // 顶部：简洁身份条（不是天空英雄区）
        TextView head = new TextView(this);
        head.setText((nickname.isEmpty() ? "同学" : nickname) + " · " + grade);
        head.setTextSize(22);
        head.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.setTextColor(KidsUi.INK);
        head.setPadding(0, 0, 0, Ui.dp(this, 6));
        root.addView(head);
        TextView slogan = new TextView(this);
        slogan.setText("自己的计划，自己掌控");
        slogan.setTextSize(14);
        slogan.setTextColor(KidsUi.MUTED);
        slogan.setPadding(0, 0, 0, Ui.dp(this, 16));
        root.addView(slogan);

        // 三个数字（连续打卡 / 今日完成 / 星星）
        LinearLayout stat = KidsUi.statStrip(this, new String[][]{
                {String.valueOf(levelsNow), "📅 连续打卡"},
                {String.valueOf(todayDone), "✅ 今日完成"},
                {String.valueOf(starsNow), "⭐ 星星"}
        });
        root.addView(stat);

        // 宠物陪伴入口（docs/76）：大孩子模式也有自己的伙伴，位置在数据条下方。
        Button petEntry = KidsUi.softPill(this, "🐾 我的宠物 · 陪它长大", 52,
                v -> startActivity(new Intent(this, PetActivity.class)));
        LinearLayout.LayoutParams pelp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
        pelp.topMargin = KidsUi.dp(this, 14);
        petEntry.setLayoutParams(pelp);
        root.addView(petEntry);

        // 今日必做清单（4 项，孩子自己勾）
        TextView t = new TextView(this);
        t.setText("今天要处理");
        t.setTextSize(17);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setTextColor(KidsUi.INK);
        t.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 8));
        root.addView(t);

        final String[] TASKS = {"语文打卡（悦读 20 分钟）", "数学口算（5-8 分钟）",
                "英语听读（10-12 分钟）", "运动 + 自理（20 分钟）"};
        for (int i = 0; i < TASKS.length; i++) {
            final int idx = i;
            Button task = KidsUi.softPill(this, (todayFlags[idx] ? "✓ " : "○ ") + TASKS[i],
                    56, v -> {
                        todayFlags[idx] = !todayFlags[idx];
                        saveProfile();
                        rebuildToolTaskList();
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, KidsUi.dp(this, 56));
            lp.bottomMargin = Ui.dp(this, 8);
            root.addView(task, lp);
        }

        // 保存今日打卡
        Button save = KidsUi.pillButton(this, "保存今日打卡 ★", 60, v -> {
            // 2.9.69：同一天反复保存只能拿一次星（原来每点一次都 +done*2，
            // 孩子连点10次就刷到几十颗星）。只补"比上次已结算更多的差额"。
            int done = 0;
            for (boolean b : todayFlags) if (b) done++;
            int gain = Math.max(0, done - starsSettledToday) * 2;
            starsSettledToday = done;
            todayDone = done;
            starsNow += gain;
            saveProfile();
            Toast.makeText(this, gain > 0
                            ? ("已保存今日打卡 · +" + gain + "★")
                            : "今日打卡已保存（没有新增星星）",
                    Toast.LENGTH_SHORT).show();
            buildUi();
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, KidsUi.dp(this, 60));
        slp.topMargin = Ui.dp(this, 12);
        root.addView(save, slp);

        // 一天时间轴（可折叠，借鉴参考图）
        TextView tl = new TextView(this);
        tl.setText("一天的时间轴\n16:30 运动户外 → 19:30 语文阅读 → 21:00 睡觉\n"
                + "保睡眠 · 保户外 · 保情绪");
        tl.setTextSize(13);
        tl.setTextColor(KidsUi.MUTED);
        tl.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 10));
        root.addView(tl);

        // 底部入口：横排一行，避免纵向堆叠把「家长模式」埋到屏幕外
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 20));
        // 3.9.23：家长入口移到右上角 ⚙️，工具模式底部只留 闯关/排行 两项
        Button b1 = KidsUi.softPill(this, "🚀 闯关", 48, v -> syncProfileAndStart());
        Button b2 = KidsUi.softPill(this, "🏆 排行", 48, v ->
                startActivity(new Intent(this, KidsRankActivity.class)));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                0, KidsUi.dp(this, 48), 1f);
        dlp.rightMargin = Ui.dp(this, 6);
        b1.setLayoutParams(dlp);
        b2.setLayoutParams(new LinearLayout.LayoutParams(
                0, KidsUi.dp(this, 48), 1f));
        dock.addView(b1);
        dock.addView(b2);
        root.addView(dock);
    }

    /** 工具模式：重绘今日任务清单（勾选状态变化）。 */
    private void rebuildToolTaskList() {
        buildUi();
    }

    private void buildUi() {
        root.removeAllViews();
        root.setBackgroundColor(KidsUi.PAGE);

        // 2.9.69：年龄分档 —— 小(1-3年级)游戏模式，大(4-6年级)工具模式。
        // 参考另一位家长做的「小橘子的学习工作台」：大孩子要"自己的计划、自己勾"，
        // 不要被当小孩哄。两套模式共用同一个主体首页（都是闯关打卡，不是回到家长验证）。
        if (isToolMode()) {
            buildToolUi();
            return;
        }

        // 0) 登录状态条（家长入口前置，不用钻四层）
        addLoginStrip(false);

        // ① 英雄区（天空渐变 + 星星 + 头像）
        String name = nickname.isEmpty() ? "小朋友，你好！" : nickname + "，欢迎回来！";
        String sub = nickname.isEmpty()
                ? "先取个名字、挑个头像吧（不要用真实姓名哦）"
                : "今天也要加油哦 ✨";
        View hero = KidsUi.heroCard(this, emojiOf(avatarId), name, sub, 150);
        root.addView(hero, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, KidsUi.dp(this, 150)));

        // ② 悬浮数据条（压在英雄区下沿）
        LinearLayout stat = KidsUi.statStrip(this, new String[][]{
                {dailyLeft > 0 ? String.valueOf(dailyLeft) : "✓", "📚 今日还差"},
                {String.valueOf(starsNow), "⭐ 星级"},
                {starsNow >= 5 ? "达人" : "新手", "🏅 称号"}
        });
        // 4.1.3：记住「今日还差」数字 View，切科目时先用本地缓存秒变（不等网络）
        try {
            todayLeftNum = (TextView) ((LinearLayout) stat.getChildAt(0)).getChildAt(0);
        } catch (Throwable ignored) {
            todayLeftNum = null;
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = KidsUi.dp(this, 12);
        slp.rightMargin = KidsUi.dp(this, 12);
        slp.topMargin = -KidsUi.dp(this, 26);
        root.addView(stat, slp);

        // ②-b 宠物陪伴入口（docs/76）：我的宠物在长大，摸摸它/陪聊/护眼打卡。
        // 放在数据条和科目卡之间——孩子一进来就看到自己的伙伴，强化"陪着学"的感觉。
        Button petEntry = KidsUi.softPill(this, "🐾 我的宠物 · 陪它长大", 52,
                v -> startActivity(new Intent(this, PetActivity.class)));
        LinearLayout.LayoutParams pelp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
        pelp.topMargin = KidsUi.dp(this, 14);
        pelp.leftMargin = KidsUi.dp(this, 12);
        pelp.rightMargin = KidsUi.dp(this, 12);
        petEntry.setLayoutParams(pelp);
        root.addView(petEntry);

        // ③ 科目卡（彩色卡片，不是按钮）
        TextView sh = new TextView(this);
        // 4.1.2：绑了老师也能自己选普通闯关科目（老师关卡是额外布置的，不影响自由闯关）
        sh.setText("选择科目");
        sh.setTextSize(17);
        sh.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        sh.setTextColor(KidsUi.INK);
        sh.setPadding(0, KidsUi.dp(this, 16), 0, KidsUi.dp(this, 8));
        root.addView(sh);

        subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        fillSubjectRow();
        root.addView(subRow);

        // ④ 巨型 CTA
        Button start = KidsUi.pillButton(this, "🚀 出发闯关", 68, v -> {
            // 2.9.69：先进地图选关，而不是直接开始（闯关感）
            if (!ConfigSync.loggedIn(this)) {
                // 首次使用黑盒：原来这句「请家长先在家长模式里登录」是给家长看的术语，
                // 孩子看不懂、又以为是按钮坏了。改成孩子能听懂的话，并指给孩子看
                // 首页顶栏那张可点的登录卡（showDirectLoginDialog，无需输口令）。
                // 安全口径不变：没登录账号依然不能闯关（服务端成绩/排行榜需要账号）。
                Toast.makeText(this, "要让爸爸妈妈先登录账号，才能闯关哦～\n"
                        + "把手机给爸爸妈妈，点上面的「家长请先登录」来登录吧。",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (nickname.isEmpty()) {
                showProfileDialog();
                return;
            }
            startActivity(new Intent(this, ChallengeMapActivity.class));
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, KidsUi.dp(this, 68));
        clp.topMargin = KidsUi.dp(this, 18);
        root.addView(start, clp);

        // 4.1.2：书写测试入口已去掉（书写题已混入正常闯关，孩子正常玩就能遇到手写的题）

        // ⑤ 老师布置的关卡 —— 2.9.70 拆成「待完成 / 已完成」两组
        // 原来所有关卡混在一列里，孩子要自己找哪些还没做；分开后先看到该做的。
        TextView ph = new TextView(this);
        ph.setText("📌 老师布置的关卡");
        ph.setTextSize(17);
        ph.setTextColor(KidsUi.INK);
        ph.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        ph.setPadding(0, KidsUi.dp(this, 20), 0, KidsUi.dp(this, 6));
        root.addView(ph);
        // 待完成区（带小标题）
        pendingTitle = sectionLabel(this, "🔜 待完成", KidsUi.INK);
        root.addView(pendingTitle);
        practiceBox = new LinearLayout(this);
        practiceBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(practiceBox);
        // 已完成区（小标题 + 列表）
        doneTitle = sectionLabel(this, "✅ 已完成", KidsUi.MUTED);
        doneTitle.setVisibility(android.view.View.GONE);
        root.addView(doneTitle);
        doneBox = new LinearLayout(this);
        doneBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(doneBox);

        // ⑥ 底部入口：档案 / 我的老师 / 家长 —— 2.9.70 改为真正悬浮在屏幕底部
        buildFloatingDock();
    }

    /** 2.9.70：老师关卡空态提示。 */
    private void addPracticeHint(android.content.Context ctx, LinearLayout box, String text) {
        TextView none = new TextView(ctx);
        none.setText(text);
        none.setTextSize(13);
        none.setTextColor(Ui.SUB);
        none.setPadding(0, KidsUi.dp(this, 6), 0, KidsUi.dp(this, 6));
        box.addView(none);
    }

    /** 2.9.70：小节标题（如「🔜 待完成」）。 */
    private TextView sectionLabel(android.content.Context ctx, String text, int color) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(15);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setTextColor(color);
        t.setPadding(0, KidsUi.dp(this, 12), 0, KidsUi.dp(this, 6));
        return t;
    }

    /**
     * 2.9.70：底部悬浮入口。
     *
     * <p>用户原话："档案、我的家长这几个选项应该悬浮在下面，不应排在老师布置的关卡下面"。
     * 原来三个按钮排在页面最底部，关卡一多就被推到屏幕外，孩子要翻很久才能找到。
     * 现在用 ScrollView 内 padding + 底部一个独立的固定条：Scroll 的内容区留出
     * dock 的高度，dock 本身用 layout_gravity=BOTTOM 贴在屏幕底边。
     */
    private void buildFloatingDock() {
        // 修复重复叠加：buildUi 会被多次调用（切科目/切年级/刷新档案），
        // 先把上一次挂在 frame 上的旧 dockBar 摘掉，再创建新的。
        if (dockBar != null && dockBar.getParent() != null) {
            ((ViewGroup) dockBar.getParent()).removeView(dockBar);
        }
        // 让内容区底部留出 dock 的高度，避免最后一项被悬浮条盖住
        if (root != null) {
            root.setPadding(root.getPaddingLeft(), root.getPaddingTop(),
                    root.getPaddingRight(), KidsUi.dp(this, 96));
        }
        dockBar = new LinearLayout(this);
        dockBar.setOrientation(LinearLayout.HORIZONTAL);
        dockBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        dockBar.setPadding(Ui.dp(this, 12), Ui.dp(this, 10),
                Ui.dp(this, 12), Ui.dp(this, 10));
        dockBar.setBackground(Ui.round(KidsUi.PANEL_BG, 0, this));
        // 一条上边阴影线，区分悬浮条与内容
        dockBar.setElevation(Ui.dp(this, 6));

        Button gb1 = KidsUi.softPill(this, "👤 档案", 48, v -> showProfileDialog());
        // 3.9.25：「我的老师」改「班级」——绑了老师就显示班级号（code_title），
        // 没绑显示「班级」，点进去还是绑定/查看班级的对话框。
        String cls = boundToTeacher && !teacherName.isEmpty() ? teacherName : "班级";
        if (cls.length() > 10) cls = cls.substring(0, 10);
        Button gb2 = KidsUi.softPill(this, "🏫 " + cls, 48,
                v -> showBindTeacherDialog());
        Button gb3 = KidsUi.softPill(this, "🏆 排行榜", 48, v ->
                startActivity(new Intent(this, KidsRankActivity.class)));
        // 3.9.23：家长入口从底部移到右上角 ⚙️，底部只留 3 项（更清爽、家长入口更直观）
        dockBar.addView(gb1, dockParams(0, 3));
        dockBar.addView(gb2, dockParams(1, 3));
        dockBar.addView(gb3, dockParams(2, 3));

        if (frame != null) {
            // 修复 3.9.8 启动崩溃：dockBar 必须挂在 FrameLayout（与 sv 同级、gravity=BOTTOM），
            // 不能挂进 ScrollView —— ScrollView 只能有一个直接 child，挂进去会抛
            // IllegalStateException: ScrollView can host only one direct child。
            FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            dp.gravity = android.view.Gravity.BOTTOM;
            frame.addView(dockBar, dp);
        }
    }

    /** index=第几个，total=底部按钮总数（3.9.23 起底部 3 项）。 */
    private LinearLayout.LayoutParams dockParams(int index, int total) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, KidsUi.dp(this, 48), 1f);
        lp.rightMargin = index < total - 1 ? Ui.dp(this, 6) : 0;
        return lp;
    }

    /** 4.1.1：填充科目卡行（buildUi 与切科目共用）。 */
    private void fillSubjectRow() {
        if (subRow == null) return;
        subRow.removeAllViews();
        final String[] SUB_EMOJI = {"🔢", "📖", "🔤"};
        for (int i = 0; i < SUBJECTS.length; i++) {
            final String s2 = SUBJECTS[i];
            View card = KidsUi.subjectCard(this, i, SUB_EMOJI[i], s2,
                    s2.equals(subject), 96, v -> {
                        // 4.1.2：普通闯关科目始终可自选，绑了老师也一样（老师关卡在下方单独进）
                        subject = s2;
                        saveProfile();
                        // 4.1.3：先用本地缓存把「今日还差」秒变，再静默后台刷新，
                        // 不再连发 2 次 refreshProgress（原来点击1次+rebuild里1次=8个串行请求）。
                        int cached = readDailyCache(-1);
                        if (cached >= 0 && todayLeftNum != null) {
                            todayLeftNum.setText(cached > 0 ? String.valueOf(cached) : "✓");
                        }
                        rebuildSubjectRow();   // 内部只调用一次 refreshProgress
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, KidsUi.dp(this, 96), 1f);
            lp.rightMargin = KidsUi.dp(this, 8);
            subRow.addView(card, lp);
        }
    }

    /** 4.1.1：切科目只重画科目卡选中态 + 进度文字，绝不重建整页/重拉老师关卡。
     *  原先这里调 buildUi()+refreshPractices()——buildUi 会清空整页（老师任务区先消失），
     *  refreshPractices 又异步重拉（老师任务再闪回来），用户看到"切换科目时老师任务闪一下"。
     *  老师关卡是账号级的，跟当前科目无关，切科目根本不需要动它。 */
    private void rebuildSubjectRow() {
        fillSubjectRow();
        refreshProgress();   // 4.1.3：只在这里刷新一次（原来点击回调里还多一次）
    }

    /** 把档案同步到服务端，成功后进入闯关页。 */
    private void syncProfileAndStart() {
        Toast.makeText(this, "准备中…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                JSONObject req = new JSONObject();
                req.put("child_id", childId);
                req.put("nickname", nickname);
                req.put("avatar_id", avatarId);
                req.put("grade", grade);
                // 合规 P0：是否上榜由家长在家长模式显式授权，不再替孩子默认公开。
                req.put("leaderboard_opt_in", GuardState.leaderboardOptIn(this));
                String resp = ConfigSync.challengePost(this,
                        "/api/v1/child/profile", req.toString());
                JSONObject o = new JSONObject(resp);
                JSONObject c = o.optJSONObject("child");
                // 4.1.8：本地 childId 失效/属于别的账号时服务端回 403 且无 child，
                // 原来静默用旧 id 进闯关 → 成绩记到无效档案、闯关数永远 0。
                // 去掉 child_id 重建当前账号的档案再进。
                if (c == null && o.has("error") && childId > 0) {
                    req.put("child_id", 0);
                    resp = ConfigSync.challengePost(this, "/api/v1/child/profile",
                            req.toString());
                    o = new JSONObject(resp);
                    c = o.optJSONObject("child");
                }
                if (c != null) {
                    childId = c.optInt("child_id", childId);
                }
                final int cid = childId;
                runOnUiThread(() -> {
                    saveProfile();
                    Intent it = new Intent(this, ChallengeGameActivity.class);
                    it.putExtra("child_id", cid);
                    it.putExtra("subject", subject);
                    it.putExtra("grade", grade);
                    startActivity(it);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "同步失败：" + msg,
                        Toast.LENGTH_LONG).show());
            }
        }, "kid-sync").start();
    }

    /** 3.9.14：进老师关卡。child_id 用指派记录里的权威值（practices/mine 只返回
     *  属于本账号的孩子），不用本地可能失效的 kid_child_id——后者曾导致
     *  challenge/start 403、闯关页秒退。 */
    private void enterPractice(final int pid, final String subj, final int assignCid) {
        int cid = assignCid > 0 ? assignCid : childId;
        if (cid <= 0) {
            Toast.makeText(this, "请先设置好孩子档案再进关卡", Toast.LENGTH_LONG).show();
            return;
        }
        // 顺手把权威 child_id 回写本地，供其他入口使用。
        childId = cid;
        saveProfile();
        Intent it = new Intent(this, ChallengeGameActivity.class);
        it.putExtra("child_id", cid);
        it.putExtra("subject", subj);
        it.putExtra("grade", grade);
        it.putExtra("practice_id", pid);
        startActivity(it);
    }

    /** 绑定老师：输入老师给的 8 位班级码。 */
    private void showBindTeacherDialog() {
        if (childId <= 0) {
            Toast.makeText(this, "请先设置好名字并闯一次关", Toast.LENGTH_SHORT).show();
            return;
        }
        android.widget.EditText codeEd = new android.widget.EditText(this);
        codeEd.setHint("8 位班级码");
        codeEd.setSingleLine(true);
        { android.app.AlertDialog _tk = new android.app.AlertDialog.Builder(this)
                .setTitle("绑定老师")
                .setMessage("输入老师给你的班级码，老师就能看到你的答题情况、给你布置练习。")
                .setView(codeEd)
                .setPositiveButton("绑定", (d, w) -> {
                    String code = codeEd.getText().toString().trim().toUpperCase();
                    if (code.isEmpty()) {
                        Toast.makeText(this, "请输入班级码", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new Thread(() -> {
                        try {
                            org.json.JSONObject req = new org.json.JSONObject();
                            req.put("code", code);
                            req.put("child_id", childId);
                            String resp = ConfigSync.challengePost(this,
                                    "/api/v1/teacher/bind", req.toString());
                            org.json.JSONObject o = new org.json.JSONObject(resp);
                            final String msg = o.optBoolean("ok")
                                    ? ("已绑定老师：" + o.optString("teacher"))
                                    : ("失败：" + o.optString("error"));
                            runOnUiThread(() -> Toast.makeText(this, msg,
                                    Toast.LENGTH_LONG).show());
                        } catch (Exception e) {
                            final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                            runOnUiThread(() -> Toast.makeText(this, "失败：" + msg,
                                    Toast.LENGTH_LONG).show());
                        }
                    }, "bind-teacher").start();
                })
                .setNegativeButton("取消", null)
                .create();
ThemeKit.apply(_tk, this); _tk.show(); }
    }

    private void showProfileDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);

        final EditText nameEd = new EditText(this);
        nameEd.setHint("取个名字（1-12 字，别用真名）");
        nameEd.setText(nickname);
        nameEd.setSingleLine(true);
        box.addView(nameEd);

        TextView avTitle = new TextView(this);
        avTitle.setText("① 挑个头像");
        avTitle.setTextSize(14);
        avTitle.setTextColor(Ui.SUB);
        box.addView(avTitle);

        // 3.9.25：头像/年级改为多行网格 + 分区标题 + 滚动容器。
        // 原来 16 个头像挤一行、6 个年级挤一行，每格太窄"啥也看不到"。
        final int[] chosen = {Math.max(0, indexOfAvatar(avatarId))};
        final android.widget.TextView[] avatarViews = new android.widget.TextView[EMOJIS.length];
        LinearLayout avatars = new LinearLayout(this);
        avatars.setOrientation(LinearLayout.VERTICAL);
        final int AV_COLS = 4;
        for (int row = 0; row < (EMOJIS.length + AV_COLS - 1) / AV_COLS; row++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < AV_COLS; col++) {
                final int idx = row * AV_COLS + col;
                if (idx >= EMOJIS.length) break;
                TextView e = new TextView(this);
                avatarViews[idx] = e;
                e.setText(EMOJIS[idx]);
                e.setTextSize(30);
                e.setGravity(Gravity.CENTER);
                e.setBackground(Ui.round(idx == chosen[0] ? Ui.PRIMARY : Ui.SOFT, 12, this));
                e.setOnClickListener(v -> {
                    chosen[0] = idx;
                    for (int j = 0; j < avatarViews.length; j++) {
                        avatarViews[j].setBackground(
                                Ui.round(j == idx ? Ui.PRIMARY : Ui.SOFT, 12, this));
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1f);
                lp.rightMargin = Ui.dp(this, 6);
                lp.bottomMargin = Ui.dp(this, 6);
                line.addView(e, lp);
            }
            avatars.addView(line, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        box.addView(avatars);

        TextView gTitle = new TextView(this);
        gTitle.setText("② 选择年级");
        gTitle.setTextSize(15);
        gTitle.setTextColor(Ui.PRIMARY);
        gTitle.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        box.addView(gTitle);
        final Button[] gradeViews = new Button[GRADES.length];
        LinearLayout grades = new LinearLayout(this);
        grades.setOrientation(LinearLayout.VERTICAL);
        final int G_COLS = 3;
        for (int row = 0; row < (GRADES.length + G_COLS - 1) / G_COLS; row++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < G_COLS; col++) {
                final int idx = row * G_COLS + col;
                if (idx >= GRADES.length) break;
                boolean sel = grade.equals(GRADES[idx]);
                Button b = Ui.chip(this, GRADES[idx], sel, null);
                gradeViews[idx] = b;
                b.setTag(sel ? "sel" : "");
                b.setOnClickListener(v -> {
                    for (int k = 0; k < gradeViews.length; k++) {
                        boolean me = (k == idx);
                        gradeViews[k].setTag(me ? "sel" : "");
                        gradeViews[k].setBackground(Ui.round(me ? Ui.PRIMARY : Ui.SOFT, 12, this));
                        gradeViews[k].setTextColor(me ? android.graphics.Color.WHITE : Ui.INK);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f);
                lp.rightMargin = Ui.dp(this, 6);
                lp.bottomMargin = Ui.dp(this, 6);
                line.addView(b, lp);
            }
            grades.addView(line, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        box.addView(grades);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);

        { android.app.AlertDialog _tk = new android.app.AlertDialog.Builder(this)
                .setTitle("我的档案")
                .setView(scroll)
                // 4.1.8：名字没填不能保存、也不能直接关掉对话框。
                // 原来 setPositiveButton(listener) 点完自动 dismiss，空名 Toast 后 return
                // 对话框已经关了 → 家长看到"没填名字就直接保存/关闭"。
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
            ThemeKit.apply(_tk, this);
            _tk.setOnShowListener(d -> {
                android.widget.Button saveBtn = _tk.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
                if (saveBtn == null) {
                    return;
                }
                saveBtn.setOnClickListener(v -> {
                    String n = nameEd.getText().toString().trim();
                    if (n.isEmpty()) {
                        nameEd.setError("要取个名字才能保存哦（1-12 字，别用真名）");
                        nameEd.requestFocus();
                        return;                 // 关键：不 dismiss，留在弹窗里填名字
                    }
                    nickname = n;
                    avatarId = AVATAR_IDS[chosen[0]];
                    // 3.9.25：年级改成网格后遍历按钮数组（原来遍历 LinearLayout 子项会拿到"行"容器）。
                    for (int i = 0; i < gradeViews.length; i++) {
                        if ("sel".equals(gradeViews[i].getTag())) {
                            grade = GRADES[i];
                            break;
                        }
                    }
                    saveProfile();
                    _tk.dismiss();
                    // 2.9.69：游戏化后已无 helloView，直接重建 UI 刷新名字/头像。
                    buildUi();
                    Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                    // 2.9.69：改名/换年级必须同步到服务端，否则排行榜和老师端
                    // 看到的还是旧名字（原来只有点"出发闯关"才顺带同步）。
                    syncProfileToServer();
                });
            });
            _tk.show();
        }
    }

    /**
     * 把本地档案同步到服务端（后台线程，失败只断言不影响本地）。
     * 老师端/排行榜都读服务端的 child_profiles，不同步就会看到旧名字。
     */
    private void syncProfileToServer() {
        if (!ConfigSync.loggedIn(this) || nickname.isEmpty()) {
            return;
        }
        new Thread(() -> {
            try {
                org.json.JSONObject req = new org.json.JSONObject();
                req.put("child_id", childId);
                req.put("nickname", nickname);
                req.put("avatar_id", avatarId);
                req.put("grade", grade);
                // 合规 P0：是否上榜由家长在家长模式显式授权，不再替孩子默认公开。
                req.put("leaderboard_opt_in", GuardState.leaderboardOptIn(this));
                String resp = ConfigSync.challengePost(this, "/api/v1/child/profile",
                        req.toString());
                org.json.JSONObject o = new org.json.JSONObject(resp);
                org.json.JSONObject c = o.optJSONObject("child");
                // 4.1.8：本地 kid_child_id 可能是上一个账号/已失效的档案 id，
                // 服务端会回 403「无权修改这个档案」且没有 child 字段 → 之前静默吞掉，
                // 结果当前账号根本没建档，闯关成绩记到无效 child 上、榜单永远空。
                // 这种情况去掉 child_id 重建一份属于当前账号的档案。
                if (c == null && o.has("error") && childId > 0) {
                    req.put("child_id", 0);
                    resp = ConfigSync.challengePost(this, "/api/v1/child/profile",
                            req.toString());
                    o = new org.json.JSONObject(resp);
                    c = o.optJSONObject("child");
                }
                if (c != null) {
                    final int cid = c.optInt("child_id", childId);
                    if (cid != childId && cid > 0) {
                        childId = cid;
                        runOnUiThread(this::saveProfile);
                    }
                }
            } catch (Throwable ignored) {
                // 网络失败不影响本地保存，下次点"出发闯关"还会再同步
            }
        }, "sync-profile").start();
    }

    private int indexOfAvatar(String id) {
        for (int i = 0; i < AVATAR_IDS.length; i++) {
            if (AVATAR_IDS[i].equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private String emojiOf(String id) {
        int i = indexOfAvatar(id);
        return i >= 0 ? EMOJIS[i] : "🌟";
    }

    /** 拉取老师布置的关卡，显示待完成列表。 */
    private void refreshPractices() {
        new Thread(() -> {
            String json = "";
            try {
                json = ConfigSync.challengeGet(this, "/api/v1/practices/mine");
            } catch (Exception ignored) {
            }
            final String data = json;
            runOnUiThread(() -> {
                // 2.9.69：工具模式没有 practiceBox（老师布置区块），异步回调可能
                // 在工具模式下回来 —— 必须判空，否则 NPE 闪退。
                if (practiceBox == null || doneBox == null) {
                    return;
                }
                practiceBox.removeAllViews();
                doneBox.removeAllViews();
                if (doneTitle != null) {
                    doneTitle.setVisibility(android.view.View.GONE);
                }
                if (pendingTitle != null) {
                    pendingTitle.setVisibility(android.view.View.VISIBLE);
                }
                if (data.isEmpty()) {
                    addPracticeHint(this, practiceBox, "还没有老师布置的关卡");
                    return;
                }
                try {
                    org.json.JSONObject o = new org.json.JSONObject(data);
                    org.json.JSONArray arr = o.optJSONArray("practices");
                    if (arr == null || arr.length() == 0) {
                        addPracticeHint(this, practiceBox, "还没有老师布置的关卡");
                        return;
                    }
                    int pending = 0, done = 0;
                    for (int i = 0; i < arr.length(); i++) {
                        final org.json.JSONObject it = arr.optJSONObject(i);
                        if (it == null) continue;
                        final int pid = it.optInt("id", 0);
                        final String st = it.optString("status", "pending");
                        boolean isDone = "done".equals(st);
                        String label = (isDone ? "✅ " : "📌 ")
                                + it.optString("title", "老师布置")
                                + " · " + it.optString("subject", "");
                        // 3.9.14：老师关卡按钮先同步档案再进。本地 kid_child_id 可能是
                        // 旧值（服务端重启/换账号后失效），直接带进去会被 challenge/start
                        // 以 403「孩子档案无效」拒绝、页面秒退。同步后取服务端回写的
                        // child_id 才是可靠的。
                        final String subj = it.optString("subject", subject);
                        // 3.9.14：用指派记录里的 child_id（服务端权威），不用本地可能失效的 kid_child_id。
                        final int assignCid = it.optInt("child_id", childId);
                        Button b = Ui.ghost(this, label, v -> enterPractice(pid, subj, assignCid));
                        if (isDone) {
                            done++;
                            doneBox.addView(b);
                        } else {
                            pending++;
                            practiceBox.addView(b);
                        }
                    }
                    if (pending == 0) {
                        addPracticeHint(this, practiceBox, "都做完啦，可以去闯关啦 🎉");
                    }
                    // 2.9.70：有已完成项才显示「已完成」小节
                    if (done > 0 && doneTitle != null) {
                        doneTitle.setVisibility(android.view.View.VISIBLE);
                    }
                } catch (Exception e) {
                    addPracticeHint(this, practiceBox, "（关卡加载失败）");
                }
            });
        }, "kid-practices").start();
    }

    private void refreshProgress() {
        new Thread(() -> {
            String txt = "";
            try {
                String resp = ConfigSync.challengeGet(this, "/api/v1/leaderboard/me");
                JSONObject o = new JSONObject(resp);
                JSONArray arr = o.optJSONArray("entries");
                int levels = 0;
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject e = arr.optJSONObject(i);
                        if (e != null && grade.equals(e.optString("grade"))
                                && subject.equals(e.optString("subject"))) {
                            levels = e.optInt("levels", 0);
                        }
                    }
                }
                txt = "已闯 " + levels + " 关 · 当前科目 " + subject;
            } catch (Exception ignored) {
                txt = "当前科目 " + subject;
            }
            // 2.9.69：从地图汇总真实星星数（原来 starsNow 只有工具模式打卡才加，
            // 游戏模式闯关得的星一颗都不算，首页"⭐星级"恒为 0）
            try {
                org.json.JSONObject req = new org.json.JSONObject();
                String mapResp = ConfigSync.challengeGet(this,
                        "/api/v1/challenge/map?child_id=" + childId
                                + "&subject=" + java.net.URLEncoder.encode(subject, "UTF-8"));
                org.json.JSONObject mo = new org.json.JSONObject(mapResp);
                org.json.JSONArray chs = mo.optJSONArray("chapters");
                int totalStars = 0;
                if (chs != null) {
                    for (int i = 0; i < chs.length(); i++) {
                        org.json.JSONObject ch = chs.optJSONObject(i);
                        org.json.JSONArray lvs = ch == null ? null : ch.optJSONArray("levels");
                        if (lvs == null) continue;
                        for (int j = 0; j < lvs.length(); j++) {
                            org.json.JSONObject lv = lvs.optJSONObject(j);
                            if (lv != null) totalStars += lv.optInt("stars", 0);
                        }
                    }
                }
                starsNow = totalStars;
            } catch (Throwable ignored) {
            }
            // 3.9.0：有没有绑老师（决定科目谁说了算）
            try {
                String tResp = ConfigSync.challengeGet(this,
                        "/api/v1/teacher/mine?child_id=" + childId);
                JSONObject t = new JSONObject(tResp);
                boundToTeacher = t.optBoolean("bound", false);
                teacherName = t.optString("teacher", "老师");
            } catch (Throwable ignored) {
            }
            // 3.9.0：今天还差几题（记忆曲线）
            try {
                String dResp = ConfigSync.challengeGet(this,
                        "/api/v1/challenge/daily?child_id=" + childId
                                + "&subject=" + java.net.URLEncoder.encode(subject, "UTF-8"));
                JSONObject d = new JSONObject(dResp);
                dailyLeft = d.optInt("left", 0);
                dailyDone = d.optInt("answered", 0);
                writeDailyCache(dailyLeft);   // 4.1.3：缓存，供下次切科目秒显
            } catch (Throwable ignored) {
            }
            final String t = txt;
            final boolean gotLevels = txt.startsWith("已闯 ");
            final String numStr = gotLevels && txt.indexOf(" 关") > 3
                    ? txt.substring(3, txt.indexOf(" 关")) : "";
            // 2.9.68：游戏化首页已用 statStrip 取代 progressView，
            // 旧代码在这里调用 progressView.setText() 会 NPE（progressView 从未初始化）。
            // 改为把已闯关数写回字段并只做一次轻量刷新，不重建整页。
            runOnUiThread(() -> {
                if (isToolMode() || gotLevels) {
                    buildUi();          // 让今日进度/星数反映到界面
                }
                if (gotLevels && !numStr.isEmpty()) {
                    try {
                        levelsNow = Integer.parseInt(numStr);
                    } catch (Throwable ignored) {
                    }
                }
                android.util.Log.i("Guard", "闯关进度: " + t);
            });
        }, "kid-progress").start();
    }
}
