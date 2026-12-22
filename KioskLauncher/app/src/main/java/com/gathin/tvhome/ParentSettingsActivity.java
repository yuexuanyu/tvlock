package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/**
 * ParentSettingsActivity —— 电视上的家长管理入口（"家长设置"磁贴）。
 *
 * 家长要求"电视和手机两边都能改"，所以这里是一个真的管理屏：
 * 先过口令（0-9 九宫格，**只认 1 位数字，点下立即确认**），
 * 进去后能改：看几分钟出题、答对几道、休息节奏、学到第几单元，还能看今天的数据、薄弱点、手机管理地址。
 *
 * 口令规则（2.1.2，规则只写在交付说明里给家长，屏上不印）：
 *  - 出厂/重置后默认：24 小时制「小时 + 分钟」之和倒过来输入（取网络可信时间，
 *    如 16:34 → 16+34=50 → 按 0；09:07 → 9+7=16 → 按 6），每分钟变化；
 *  - 口令为动态口令（「时 + 分」之和倒序），不再有固定口令；
 *  - 只有 1 次机会：输错一次立即锁定，锁定 = 「看几分钟出题」阈值（默认 10 分钟）。
 *
 * g33 加固（针对用户实测「家长管控不能用 打不开」）：
 *  1. 整个启动过程包 try/catch：任何异常都不再是"点了没反应"，而是把异常类名和消息
 *     直接画在屏幕上，同时用 AppCrash 写 logcat（tag=GateCrash）+ 外部文件。
 *  2. put() 不再"发广播后立刻 refresh"——广播是异步的，那样读回的一定是旧值，
 *     旋钮看起来没生效。改成同进程直接写同一份 prefs，同步生效；广播通道仍保留给手机端/ADB。
 *  3. 口令提示按真实模式生成。以前 fixed 模式但没设口令时提示"去手机端设置"，
 *     家长照着做永远进不来（实际会退回日期算法）——现在直接把日期算法说清楚。
 *  4. 新增"诊断"区：口令模式、题库题数、今日分钟、最近一次崩溃、上次同步结果、版本号。
 *     家长只需要念一行文字，不用再接 USB。
 */
public class ParentSettingsActivity extends Activity {

    private static final String TAG = "GateDiag";

    // 2.0.0：颜色统一走 Design 令牌（值与原 Color.rgb 完全一致，零视觉变更）。
    private static final int BG = Design.BG;
    private static final int CARD = Design.SURFACE;
    private static final int FOCUS = Design.FOCUS;
    private static final int TEXT = Design.TEXT;
    private static final int DIM = Design.TEXT_DIM;
    private static final int WARN = Design.WARN;

    /** g35：原厂桌面包名。与 deploy.sh 的 STOCK_HOME 默认值一致；停用后普通 App 无法启用。 */
    private static final String STOCK_HOME = "com.mitv.tvhome";

    // ---- g35 P1-6R：规则页「恢复默认阈值」 ----
    /** 出厂默认值，与 GateState 的字段默认值 / deploy.sh 写回的值保持同一套数字（现场正式默认 45/10）。 */
    private static final int DEFAULT_WATCH_MINUTES = 45;
    private static final int DEFAULT_QUESTIONS_PER_ROUND = 5;
    /** card-19102c7e：休息节奏同样要写回交付默认，只写前两项会让设备上残留测试值。 */
    private static final int DEFAULT_REST_EVERY_MINUTES = 30;
    private static final int DEFAULT_REST_MINUTES = 10;
    /** 待确认态的有效窗口：5 秒内再点一次才执行。 */
    private static final long RESET_CONFIRM_MS = 5_000L;
    private static final String RESET_LABEL = "恢复默认阈值";
    private static final String RESET_CONFIRM_LABEL = "再点一次确认复位";

    private GateState gate;
    private LinearLayout root;
    private boolean unlocked;
    private int pinPick = -1;
    /** 2.4.0：口令可能是 1 位也可能是 2 位，所以要在屏上累积已输入的位。 */
    private final StringBuilder pinBuf = new StringBuilder();
    /** 已输入位的 ● 回显（密码框观感，不透露任何规则）。 */
    private TextView pinEcho;
    private final List<TextView> pinViews = new ArrayList<>();
    /**
     * 2.5.4：「确认」键。口令<b>只有</b>按下它才会被判定/提交。
     *
     * <p>为什么单独一个字段：{@link #requestFocusWithRetry} 三级都失败时要有个能退的控件，
     * 旧版传 null，焦点就落在屏幕第一个可聚焦控件 = 「1」号格（又一次误触的入口）。
     */
    private TextView pinConfirm;
    /**
     * 2.5.4：即时提示行（红字）。输入/删除/确认的反馈只 setText 这一行，
     * <b>不整屏重画</b>——重画会把家长刚挪好的焦点抢回「1」号格。
     */
    private TextView pinErrorLine;
    /** 诊断区全文，供"写入日志"按钮用。 */
    private String diagText = "";

    // ---- g34：口令屏的失败反馈 ----
    // 用户实测「家长管控不能用 打不开」，真因就在这里：旧版 confirmPin() 失败分支是
    // `gate.notePinFail(); renderPin();` —— 不带任何提示原地重画一模一样的屏。
    // 而连错 5 次后 notePinFail() 会写 pin_lock_until，锁定期间 confirmPin() 第一句
    // 直接把按键吞掉 → 家长连点 10 分钟毫无反应，观感就是"打不开"。
    /** 上一次输错/锁定的提示，空串表示没有。 */
    private String pinError = "";
    /** 锁定倒计时的节拍器（只在锁定期跑，每秒重画一次）。 */
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    /** 防重入：onResume 会重复调 renderPin()，不加这个闸会每秒叠一条 Runnable 把屏刷爆。 */
    private boolean pinTickOn;
    /**
     * 锁定倒计时那一行（g34）。抽屉式增量刷新用：每秒只 setText 这一行，
     * 绝不整屏 renderPin()——整屏重画 10 分钟 600 次，老盒子上会闪，而且
     * `root.post(pinViews.get(0).requestFocus())` 会把焦点每秒抢回「0」号格，
     * 家长想用方向键挪都挪不动。
     */
    private TextView lockLine;

    // ---- g35 P1-6R：规则页的「恢复默认阈值」 ----
    /**
     * 复位按钮本身（每次 renderRules 重建，所以持有引用而不是靠 findViewById——
     * 这个页面没有 id 体系，所有控件都是代码 new 出来的）。
     */
    private TextView resetBtn;
    /**
     * 二次确认的时间戳（{@link SystemClock#elapsedRealtime()}，0 = 未进入待确认态）。
     *
     * <p>为什么不用 AlertDialog：遥控器焦点在对话框上很容易丢，本项目已经在弹窗焦点上栽过
     * （原厂桌面提示框那次）。做成同屏两态，焦点一直留在按钮上，按一次变文案、再按一次执行。
     *
     * <p>为什么用 elapsedRealtime 而不是 currentTimeMillis：家长能改系统时间，而且改时间
     * 本来就不该影响一个 5 秒的确认窗口。
     */
    private long resetArmUntilMs;

    /**
     * 锁定期每秒走一次（g34）。**只更新 lockLine 这一行，绝不整屏重画**。
     *
     * 约定：进来先把自己标记成"已消费"（pinTickOn=false），末尾再决定要不要续挂一条。
     * 全程同步跑在主线程，所以"同一时刻最多一条链"是成立的，不需要额外锁。
     */
    private final Runnable pinTick = new Runnable() {
        @Override
        public void run() {
            pinTickOn = false; // 本条已消费，下面决定要不要续挂
            if (gate == null) {
                return;
            }
            try {
                if (!gate.pinLocked()) {
                    // 锁到点了：明确告诉家长"可以再试了"，而不是让屏幕自己悄悄变了样
                    pinError = "可以再试了";
                    lockLine = null;
                    renderPin();
                    return;
                }
                if (lockLine != null) {
                    lockLine.setText(lockText());
                }
                if (!pinTickOn) {
                    pinTickOn = true;
                    ui.postDelayed(this, 1000L);
                }
            } catch (Throwable t) {
                // 更新失败就停掉节拍，别让异常每秒刷一次
                pinTickOn = false;
                AppCrash.record(ParentSettingsActivity.this, "口令锁定倒计时", t);
            }
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // P0-2 合规闸门：监护人知情同意（首次 / 隐私政策随 APK 更新后必弹），通过后才进口令门禁。
        if (ConsentGate.needsConsent(this)) {
            showConsentDialog();
            return;
        }
        AppCrash.install(this);
        // 先把窗口底色铺上，万一后面任何一步炸了，屏幕也不会是白的或者一片黑。
        try {
            getWindow().getDecorView().setBackgroundColor(BG);
        } catch (RuntimeException ignored) {
        }
        try {
            gate = GateState.get(this);
            // g32：服务还没 tick 的新进程里，不主动读配置会拿默认 PIN/默认值，家长输对也进不来。
            gate.refresh();
            newRoot();
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE);
            // 3.9.17：免打扰统一放行（与手机端 4.1.5/4.1.7 同语义）——家长刚在别的入口
            // 设过免打扰，紧接着要进家长端看设置，不该再被要一次口令；到期自动恢复。
            if (gate.paused()) {
                gate.markEntered();
                unlocked = true;
                renderDash();
            } else {
                long cd = gate.enterCooldownLeft();
                if (cd > 0) {
                    renderCooldown(cd);
                } else {
                    renderPin();
                }
            }
        } catch (Throwable t) {
            AppCrash.record(this, "家长设置启动", t);
            renderError(t);
        }
    }

    /**
     * 首启监护人知情同意弹窗（P0-2）。展示内置隐私摘要，家长明确点「同意并继续」才记录放行；
     * 不同意则直接退出家长设置（未获监护人同意不得配置会处理儿童个人信息的锁）。
     */
    private void showConsentDialog() {
        try {
            getWindow().getDecorView().setBackgroundColor(BG);
        } catch (RuntimeException ignored) {
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("家长知情同意")
                .setMessage(ConsentGate.FALLBACK_TEXT)
                .setCancelable(false)
                .setPositiveButton("同意并继续", (d, w) -> {
                    ConsentGate.record(ParentSettingsActivity.this, ConsentGate.FALLBACK_VERSION);
                    recreate();
                })
                .setNegativeButton("不同意并退出", (d, w) -> finish())
                .show();
    }

    /**
     * g35：整页套 ScrollView。
     *
     * <p>为什么必须套：规则页现在有 5 个旋钮 + 薄弱点 + 手机管理地址 + 授权状态 + 授权按钮 +
     * 诊断区 + 诊断写入 + 恢复默认阈值 + 返回桌面 + 回到系统桌面 + （本轮新增）科目选择 +
     * 进入系统设置。裸 LinearLayout 装不下 1080p 一屏，落在屏外的控件**既看不见也滚不到**，
     * 焦点移过去画面也不跟 —— 家长看到的就是「配置不好用」「页尾的按钮按不到」。
     *
     * <p>ScrollView 自己不抢焦点（{@code setFocusable(false)}），焦点仍然交给内部控件；
     * 原生滚动会在控件获焦时自动把它带进视野，不要自己写 setOnKeyListener 处理上下键。
     */
    private void newRoot() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int pad = dp(26);
        root.setPadding(pad, pad, pad, pad);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        sv.setFocusable(false);
        sv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        sv.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);
    }

    /** 兜底错误屏：任何异常都变成看得见的中文 + 异常类型，而不是"打不开"。 */
    private void renderError(Throwable t) {
        try {
            renderGen++;   // g35：换页即换代（同 renderPin）
            newRoot();
            head("家长设置启动失败");
            noteColored("这不是电视的问题，是程序里的一个异常。请把这一屏拍照发给开发，或念一下下面这行。",
                    WARN);
            String detail = t.getClass().getName()
                    + (t.getMessage() == null ? "" : "：" + t.getMessage());
            noteColored(detail, TEXT);
            TextView retry = btn("重试");
            retry.setOnClickListener(v -> recreate());
            root.addView(retry);
            TextView close = btn("退出，回桌面");
            close.setOnClickListener(v -> finish());
            root.addView(close);
            root.addView(btn("复制诊断信息到日志"));
            TextView logBtn = (TextView) root.getChildAt(root.getChildCount() - 1);
            logBtn.setOnClickListener(v -> dumpDiag("异常屏"));
            root.post(retry::requestFocus);
        } catch (Throwable fatal) {
            // 连错误屏都画不出来，只能退出，但至少日志里有一条
            AppCrash.record(this, "家长设置错误屏也失败", fatal);
            finish();
        }
    }

    /** 冷却页：不给输入，只能返回。 */
    private void renderCooldown(long ms) {
        root.removeAllViews();
        int sec = (int) ((ms + 999) / 1000);
        note("家长设置");
        noteColored("刚进入过，请 " + sec + " 秒后再试。", WARN);
        note("这是为了防止孩子在你离开后马上进来改配置。");
        android.widget.Button back = new android.widget.Button(this);
        back.setText("返回桌面");
        back.setOnClickListener(v -> finish());
        root.addView(back);
    }

    private void renderPin() {
        // g35：换页即换代，上一屏还没走完的焦点梯子会自己作废，不会来抢这一屏的焦点
        renderGen++;
        unlocked = false;
        pinPick = -1;
        pinBuf.setLength(0);
        pinEcho = null;
        pinViews.clear();
        pinConfirm = null;
        pinErrorLine = null;
        lockLine = null; // 旧的那一行跟着 removeAllViews 一起没了，引用必须同步清掉
        root.removeAllViews();
        head("家长设置　请输入口令");
        // 2.1.4：口令页显示当前时间（24 小时制 HH:mm，实时走），但**不显示规则**。
        // 用户原话：「输入密码的页面要显示当前时间 24小时制 但不能显示规则」。
        // 规则只写在装机交付卡里给家长；孩子站在电视前只看到一行时间，不知道拿它做什么。
        TextView clock = new TextView(this);
        clock.setTextColor(TEXT);
        clock.setTextSize(36);
        clock.setTypeface(Typeface.DEFAULT_BOLD);
        clock.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        clock.setLayoutParams(clp);
        root.addView(clock);
        PinClock.attach(clock);
        // 2.4.0：已输入位用 ● 回显。口令可能 1~2 位，家长按完第 1 位看不到东西
        // 会以为「电视没反应」，接着乱按第二位就被锁 —— 这一行只回显位数，不透露规则。
        pinEcho = new TextView(this);
        pinEcho.setTextColor(TEXT);
        pinEcho.setTextSize(30);
        pinEcho.setGravity(Gravity.CENTER);
        pinEcho.setMinHeight(dp(44));
        root.addView(pinEcho);
        // g34：输错必须有反馈。2.5.4 起这一行是**常驻**控件（pinErrorLine），
        // 输入/删除/确认只 setText 它，不整屏重画——整屏重画会把焦点抢回「1」号格。
        pinErrorLine = new TextView(this);
        pinErrorLine.setTextColor(WARN);
        pinErrorLine.setTextSize(20);
        pinErrorLine.setGravity(Gravity.CENTER);
        pinErrorLine.setMinHeight(dp(28));
        pinErrorLine.setText(pinError == null ? "" : pinError);
        root.addView(pinErrorLine);
        // 2.1.2：屏上一律不给任何口令线索。用户原话：「第一是有了提示」「输错密码还会提示
        //   密码说明 这个不能看到 家长自己知道就行」。以前这里会印「现在 11 点（取个位）」
        //   和「尚未设置固定口令，当前使用日期口令」，等于把算法递到孩子面前。
        //   规则只写在装机交付说明里给家长，不进电视屏。
        //
        // 但**操作方式必须讲清楚**：方向键只挪焦点，数字键只累积，按「确认」才提交。
        // 2.5.4 之前这里写的是「输满即自动确认（没有确定键）」——方向键误触落在哪一格
        // 就等于替家长提交了那一位，PIN_FAIL_CAP=1 一错就锁 watchMinutes 分钟（真机 146 分钟）。
        noteColored("先用方向键选中数字，按「确认」提交；移动焦点不会提交。只有 1 次机会。", WARN);
        note("输错会锁定 " + gate.pinLockMinutes() + " 分钟，期间不能再试。");
        // 2.4.0：口令改为「时间动态口令」，两端都不再保存固定口令，
        // 所以不再有「在手机端重置」这条路 —— 写清真实兜底，别给家长假希望。
        note("口令规则印在装机交付卡上。忘记规则：看交付卡，或联系售后上门处理。");
        // g36：口令键盘改成九宫格（3 列），不再排「两行五个」。
        // 用户原话：「弄成九宫格，不要弄两行，比较难选」——两行五个时，从最左挪到最右要跨 4 格，
        // 遥控器上就是四次多按的风险。1-9 按 3×3 排，0 单独占第四行中间
        // （日期口令可能是 0，不能为了凑九格把它丢掉）。
        String[][] rows = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}};
        // 2.5.4：九个数字格先按顺序收集，最后统一连显式焦点邻居表（见 pinSlot(i) 与 PinPad.grid()）。
        TextView[] digits = new TextView[10];
        for (String[] row : rows) {
            LinearLayout line = row();
            for (String k : row) {
                TextView t = btn(k);
                LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                kp.leftMargin = dp(5);
                kp.rightMargin = dp(5);
                t.setLayoutParams(kp);
                t.setGravity(Gravity.CENTER);
                final int digit = Integer.parseInt(k);
                // 2.5.4 修「误触即锁」：数字格按下只**追加一位**，不再直接校验提交。
                // 3.9.14：给数字格打 tag，dispatchKeyEvent 在确认键 UP 时按焦点格取值。
                // 电视遥控器没有数字键，"方向键挪到数字格 + 确认"是家长输口令的唯一路径。
                t.setTag(Integer.valueOf(digit));
                t.setOnClickListener(v -> typePin(digit));
                line.addView(t);
                pinViews.add(t);
                digits[PinPad.indexOf(k)] = t;
            }
            root.addView(line);
        }
        // 第四行：0 居中，左右各留一个等宽空位，保证它正对中间那一列
        LinearLayout zeroLine = row();
        for (int i = 0; i < 3; i++) {
            if (i == 1) {
                TextView zero = btn("0");
                LinearLayout.LayoutParams zp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                zp.leftMargin = dp(5);
                zp.rightMargin = dp(5);
                zero.setLayoutParams(zp);
                zero.setGravity(Gravity.CENTER);
                zero.setOnClickListener(v -> typePin(0));
                zeroLine.addView(zero);
                pinViews.add(zero);
                digits[PinPad.indexOf("0")] = zero;
            } else {
                View gap = new View(this);
                LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                gp.leftMargin = dp(5);
                gp.rightMargin = dp(5);
                gap.setLayoutParams(gp);
                gap.setFocusable(false);
                zeroLine.addView(gap);
            }
        }
        root.addView(zeroLine);
        // 2.5.4：确认 / 删除行。这是「误触即锁」的修复核心——把「提交」从数字格上摘下来，
        // 单独做成一个必须真的选中并按下 CENTER 才会执行的控件。
        // 以前屏上写着「输满即自动确认（没有确定键）」，方向键误触落在哪一格就等于替家长
        // 提交了那一位，PIN_FAIL_CAP=1 一错就锁 watchMinutes 分钟。现在数字只累积，确认才判定。
        TextView del = btn("删除");
        del.setTag("del");   // 3.9.14：dispatchKeyEvent 按焦点识别删除格
        TextView ok = btn("确认");
        ok.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout actions = row();
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dlp.leftMargin = dp(5);
        dlp.rightMargin = dp(5);
        del.setLayoutParams(dlp);
        del.setGravity(Gravity.CENTER);
        del.setOnClickListener(v -> backspacePin());
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        olp.leftMargin = dp(5);
        olp.rightMargin = dp(5);
        ok.setLayoutParams(olp);
        ok.setGravity(Gravity.CENTER);
        ok.setOnClickListener(v -> submitPin());
        // 两个控件等分整行，中间夹一个不可聚焦的空位，遥控器左右移动才不别扭
        actions.addView(del);
        View actionGap = new View(this);
        actionGap.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actionGap.setFocusable(false);
        actions.addView(actionGap);
        actions.addView(ok);
        root.addView(actions);
        pinConfirm = ok;
        // 2.5.4：显式焦点邻居表（旧版一个都没设，方向键靠平台几何搜索猜邻居）。
        // 有了它，「方向键 = 只挪焦点」是确定行为：DPAD 走焦点系统，不会触发任何 onClick。
        PinPad.Neighbors nb = PinPad.grid();
        for (int i = 0; i < 10; i++) {
            TextView t = digits[i];
            if (t == null) {
                continue;
            }
            if (nb.left(i) >= 0) t.setNextFocusLeftId(digits[nb.left(i)].getId());
            if (nb.right(i) >= 0) t.setNextFocusRightId(digits[nb.right(i)].getId());
            if (nb.up(i) >= 0) t.setNextFocusUpId(digits[nb.up(i)].getId());
            if (nb.down(i) >= 0) t.setNextFocusDownId(digits[nb.down(i)].getId());
        }
        // 0 往下进确认行；确认/删除往上回 0
        digits[9].setNextFocusDownId(del.getId());
        del.setNextFocusUpId(digits[9].getId());
        ok.setNextFocusUpId(digits[9].getId());
        // g34：锁定行自己持引用（lockLine），节拍器只 setText 这一行，不整屏重画。
        if (gate.pinLocked()) {
            lockLine = new TextView(this);
            lockLine.setText(lockText());
            lockLine.setTextColor(WARN);
            lockLine.setTextSize(20);
            LinearLayout.LayoutParams lkl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lkl.topMargin = dp(8);
            lockLine.setLayoutParams(lkl);
            root.addView(lockLine);
        }
        note("按遥控器「返回」退出");
        // g35：root 绝不能自己可聚焦。旧版 root.setFocusableInTouchMode(true) 让 root 成了
        // 一个「可聚焦控件」，重画后只靠 post 里 pinViews.get(0).requestFocus() 抢焦点；
        // 一旦 post 跑在布局之前、或那时 pinViews 还是空的，屏幕上就没有任何 View 持有焦点，
        // 遥控器按什么都没反应 —— 家长看到的就是「第二次进去点不动」。
        root.setFocusable(false);
        // g35：单次 post 只是「赌布局已完成」。改成 0/120/400ms 三级梯子：首选「1」号格（九宫格左上），
        // 失败退 focusFirst()，三级都失败才落 PS focus giveup（见 requestFocusWithRetry）。
        requestFocusWithRetry("pin", () -> pinViews.isEmpty() ? null : pinViews.get(0), pinConfirm);
        // g34：这一段只负责「起 / 停」每秒节拍，不再靠 renderPin() 来刷数字。
        // 锁定期进来时若已有一条链在跑（pinTickOn == true），就不再挂第二条。
        if (gate.pinLocked()) {
            if (!pinTickOn) {
                pinTickOn = true;
                ui.postDelayed(pinTick, 1000L);
            }
        } else {
            pinTickOn = false;
            ui.removeCallbacks(pinTick);
        }
    }

    /** 锁定行文案（g34）：节拍器每秒只换这一行的数字。2.1.2：不再说"输错太多次"（实际只错 1 次）。 */
    private String lockText() {
        return "已锁定，请等 " + pinLockClock() + " 后再试";
    }

    /**
     * 锁定剩余时间 → 「3 分 05 秒」。
     *
     * <p>2.5.3 真机修复：旧版格式化成 "07:43"，而文案是「请等 07:43 后再试」——
     * 家长会读成「等到 7 点 43 分」，实测在电视上就是这么理解的。
     * 改成明确的中文时长，不给猜的空间。
     */
    private String pinLockClock() {
        int s = Math.max(0, gate.pinLockSecondsLeft());
        int m = s / 60, sec = s % 60;
        return m > 0 ? (m + " 分 " + (sec < 10 ? "0" + sec : String.valueOf(sec)) + " 秒")
                : (sec + " 秒");
    }

    /**
     * 2.5.4：<b>只追加一位，绝不提交</b>。
     *
     * <p>这是「误触即锁」的修复口径。旧版 {@code appendPin()} 每按一位就直接拿去
     * {@code pinExact/pinPrefix} 判定，判错就 {@code notePinFail()}；而数字格是可聚焦的
     * clickable、又没有显式焦点邻居表，遥控器 CENTER 落在哪个格子上就等于替家长提交了那一位。
     * {@code PIN_FAIL_CAP=1} 之下，一次误触就锁 {@code watchMinutes} 分钟（真机复现 146 分钟）。
     *
     * <p>现在这里<b>不碰</b> {@code gate}：锁没锁、对不对都留给 {@link #submitPin()}。
     * 锁定期间也不重画整屏（重画会把家长刚挪好的焦点抢回「1」号格）。
     */
    private void typePin(int digit) {
        if (gate.pinLocked()) {
            // g34：锁定期间按键也要"响一声"，否则和"电视坏了"分不出来；
            // 但只改这一行文案，不整屏重画（见上面焦点被抢的说明）。
            pinError = "已锁定，请等下面倒计时结束再试（只有 1 次机会）";
            refreshPinErrorLine("已锁定，请等下面倒计时结束再试（只有 1 次机会）");
            return;
        }
        pinPick = digit;
        // 2 位封顶：口令最长就是「时+分之和倒过来」两位，再多按一位说明家长按多了，
        // 旧版的「超了就从空开始」会悄悄吞掉正确的第一位；这里改成「满了就不再收」。
        if (pinBuf.length() >= 2) {
            pinError = "最多 2 位，按「删除」改；要提交请按「确认」";
            refreshPinErrorLine(pinError);
            return;
        }
        pinBuf.append((char) ('0' + digit));
        pinError = "";
        if (pinEcho != null) {
            pinEcho.setText(dots(pinBuf.length()));
        }
        refreshPinErrorLine("");
    }

    /** 2.5.4：删掉最后一位（删光了就是「清空」）。同样不提交。 */
    private void backspacePin() {
        if (pinBuf.length() > 0) {
            pinBuf.setLength(pinBuf.length() - 1);
        }
        pinError = "";
        if (pinEcho != null) {
            pinEcho.setText(dots(pinBuf.length()));
        }
        refreshPinErrorLine("");
    }

    /**
     * 2.5.4：轻量刷新提示行，<b>不整屏重画</b>。
     *
     * <p>为什么不能直接 {@code renderPin()}：重画会 {@code removeAllViews()} 重建十个新控件，
     * 焦点靠 {@link #requestFocusWithRetry} 的梯子重新抢，失败时 {@link #focusFirst()} 会把焦点
     * 甩到屏幕第一个可聚焦控件——正是「1」号格。家长刚用方向键挪到「确认」，一句提示就把他
     * 送回「1」，下一次 CENTER 就是又一次误触。
     */
    private void refreshPinErrorLine(String text) {
        if (pinErrorLine != null) {
            pinErrorLine.setText(text == null ? "" : text);
        }
    }

    /**
     * 2.5.4：<b>唯一</b>的口令判定入口 —— 只有「确认」键会走到这里。
     *
     * <p>旧版 {@code appendPin()} 的判定逻辑原样搬过来（口径不变）：
     * <ul>
     *   <li>输入串完整命中某个候选 → 通过；</li>
     *   <li>仍能作为某候选的前缀 → 提示「还要一位」，继续等下一位；</li>
     *   <li>不再可能是任何候选的前缀 → 判错并 {@code notePinFail()}（PIN_FAIL_CAP=1 → 锁定）。</li>
     * </ul>
     * 差别只在「什么时候执行」：现在是家长主动按确认，而不是每按一位就赌一次。
     */
    private void submitPin() {
        if (gate.pinLocked()) {
            pinError = "已锁定，请等下面倒计时结束再试（只有 1 次机会）";
            refreshPinErrorLine(pinError);
            return;
        }
        if (pinBuf.length() == 0) {
            pinError = "请先按数字键输入口令，再按「确认」";
            refreshPinErrorLine(pinError);
            return;
        }
        String typed = pinBuf.toString();
        boolean exact;
        boolean prefix;
        try {
            exact = gate.pinExact(typed);
            prefix = gate.pinPrefix(typed);
        } catch (RuntimeException e) {
            AppCrash.record(this, "口令校验", e);
            refreshPinErrorLine("口令校验出错：" + e.getClass().getSimpleName());
            return;
        }
        if (exact) {
            gate.clearPinFails();
            gate.markEntered();   // 记一次进入，1 分钟内不能再进
            pinError = ""; // g34：进得去就清掉上一次的红字
            unlocked = true;
            // g34：进规则页之后不能让倒计时还在后台跑（lockLine 也没了）
            ui.removeCallbacksAndMessages(null);
            pinTickOn = false;
            lockLine = null;
            pinErrorLine = null;
            try {
                renderDash();
            } catch (Throwable t) {
                AppCrash.record(this, "家长设置渲染规则页", t);
                renderError(t);
            }
            return;
        }
        if (prefix) {
            // 还要第 2 位：清红字，保留 ● 回显，停在这一屏（不重画，焦点不动）
            pinError = "还要再输入一位，然后按「确认」";
            refreshPinErrorLine(pinError);
            return;
        }
        gate.notePinFail();
        pinBuf.setLength(0);
        if (pinEcho != null) {
            pinEcho.setText(dots(0));
        }
        // 2.1.2：PIN_FAIL_CAP=1，第一次错就会锁定，且锁定时长是 watchMinutes 分钟
        if (gate.pinLocked()) {
            pinError = "口令不对，已锁定 " + gate.pinLockMinutes() + " 分钟（只有 1 次机会）";
        } else {
            pinError = "口令不对，还能再试 " + gate.pinFailsLeft() + " 次";
        }
        renderPin();
    }

    /** ● 回显：只给位数，不给任何正确性反馈。 */
    private String dots(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append('●');
        }
        return b.toString();
    }

    private void renderRules() {
        renderGen++;   // g35：换页即换代（同 renderPin）
        gate.refresh();
        root.removeAllViews();
        screen = SCREEN_RULES;
        // g36：标题与「保存并返回桌面」并成一行，保存固定放**右上角**。
        // 用户原话：「把那个改完了返回桌面放到最最最容易点的地方，比如说可以一直往右移就可以移到保存按钮，
        // 然后别的几个选项放到下面」。
        // 做法：每个 stepper 的「＋」都 setNextFocusRightId(saveViewId)，所以从任意一行按右就直接跳到保存；
        // 保存按「下」回到第一个 stepper，不会一出页面就掉进页尾。
        // 旧版保存在页尾，配合后面越加越多的按钮，家长要按十几次下才能存上 —— 那才是「不好用」的主因。
        LinearLayout titleRow = row();
        TextView title = new TextView(this);
        title.setText("家长设置");
        title.setTextColor(TEXT);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(title);
        TextView done = btn("保存并返回桌面");
        done.setGravity(Gravity.CENTER);
        done.setTextSize(22);
        done.setId(View.generateViewId());
        saveViewId = done.getId();
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                dp(240), ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = dp(12);
        done.setLayoutParams(dlp);
        done.setOnClickListener(v -> finish());
        titleRow.addView(done);
        root.addView(titleRow);

        // g37：从规则页回到首页看板（统计 + 手机管理地址二维码）。
        TextView backDash = btn("← 返回统计看板");
        backDash.setTextSize(22);
        backDash.setOnClickListener(v -> renderDash());
        root.addView(backDash);

        note("今天已看 " + gate.todayWatchedMinutes() + " 分钟　题库 " + safeCount() + " 题");
        firstStepFocusId = 0;
        stepper("每看多少分钟出题", gate.watchMinutesValue(), 1, 240, 5, v -> put("watch_minutes", v));
        stepper("要答对几道题", gate.questionsPerRound(), 1, 20, 1, v -> put("questions_per_round", v));
        stepper("每看多少分钟休息", gate.restEveryMinutes(), 0, 240, 5, v -> put("rest_every_minutes", v));
        stepper("休息多少分钟", gate.restMinutes(), 0, 120, 1, v -> put("rest_minutes", v));
        // 2.2.12（借鉴 StudyOnTV「每天最多看」）：总量闸。0 = 不限，步进 15 分钟。
        // 与上面「每看多少分钟出题」是两本账：那个管节奏（弹不弹），这个管总量（还能不能看）。
        stepper("每天最多看（0=不限）", gate.dailyLimitMinutes(), 0, 720, 15,
                v -> put("daily_limit_minutes", v));

        // ---- 3.9.16：滚动窗口观看时长限制（最近 X 小时内最多看 M 分钟） ----
        // 与上面「每天最多看」是两本账：那个按自然日重置，孩子熬到第二天就绕过去了；
        // 这个按最近 X 小时的滑动窗口算，看满就硬锁，要等最早那几分钟滑出窗口才自动解锁。
        LinearLayout winHead = row();
        winHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView winLabel = new TextView(this);
        winLabel.setText("滚动窗口限制");
        winLabel.setTextColor(TEXT);
        winLabel.setTextSize(21);
        winLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        winHead.addView(winLabel);
        TextView winSw = btn(gate.windowLimitOn() ? "已开启" : "已关闭");
        winSw.setId(View.generateViewId());
        winSw.setGravity(Gravity.CENTER);
        winSw.setLayoutParams(new LinearLayout.LayoutParams(
                dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
        winSw.setOnClickListener(v -> {
            put("window_limit_on", gate.windowLimitOn() ? "false" : "true");
            renderRules();
        });
        winHead.addView(winSw);
        root.addView(winHead);
        stepper("窗口小时数（最近 N 小时）", gate.windowHours(), 1, 24, 1,
                v -> put("window_hours", v));
        stepper("窗口内最多看（分钟）", gate.windowMinutes(), 1, 1440, 5,
                v -> put("window_minutes", v));
        note("最近 " + gate.windowHours() + " 小时已看 " + (gate.windowUsedMs() / 60_000L)
                + " 分钟　上限 " + gate.windowMinutes() + " 分钟"
                + (gate.windowLimitOn() ? "" : "（未开启）"));

        // ---- 3.9.18：时段控制 + 节假日识别（与手机端 3.9.4/3.9.5 同语义） ----
        // 手机上是 7×48 的格子墙；电视用遥控器点 336 个格子不现实，所以这里给
        // 「开关 + 两档模式 + 三个模板 + 工作日/周末起止小时」，写的还是同一张 336 格表。
        LinearLayout schHead = row();
        schHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView schLabel = new TextView(this);
        schLabel.setText("时段控制");
        schLabel.setTextColor(TEXT);
        schLabel.setTextSize(21);
        schLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        schHead.addView(schLabel);
        TextView schSw = btn(gate.scheduleOn() ? "已开启" : "已关闭");
        schSw.setId(View.generateViewId());
        schSw.setGravity(Gravity.CENTER);
        schSw.setLayoutParams(new LinearLayout.LayoutParams(
                dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
        schSw.setOnClickListener(v -> {
            gate.setScheduleOn(!gate.scheduleOn());
            renderRules();
        });
        schHead.addView(schSw);
        root.addView(schHead);

        LinearLayout modeRow = row();
        String[] modeLabels = {"允许时段外锁定", "允许时段外自由", "仅时段内需答题锁"};
        for (int i = 0; i < 3; i++) {
            final int mv = i;
            TextView mb = btn(modeLabels[i]);
            mb.setTextSize(20);
            mb.setId(View.generateViewId());
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mp.leftMargin = dp(4);
            mp.rightMargin = dp(4);
            mb.setLayoutParams(mp);
            if (gate.scheduleMode() == mv) {
                mb.setText("● " + modeLabels[i]);
            }
            mb.setOnClickListener(v -> {
                gate.setScheduleMode(mv);
                renderRules();
            });
            modeRow.addView(mb);
        }
        root.addView(modeRow);

        note("常用时段模板（按下即生效）");
        LinearLayout tplRow = row();
        String[] tplLabels = {"睡觉 22:00–06:30", "上学 周一~五", "全部允许"};
        for (int i = 0; i < tplLabels.length; i++) {
            final int ti = i;
            TextView tb = btn(tplLabels[i]);
            tb.setTextSize(19);
            tb.setId(View.generateViewId());
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tp.leftMargin = dp(4);
            tp.rightMargin = dp(4);
            tb.setLayoutParams(tp);
            tb.setOnClickListener(v -> {
                if (ti == 0) {
                    gate.applySleepTemplate();
                } else if (ti == 1) {
                    gate.applySchoolTemplate();
                } else {
                    gate.applyAllAllowed();
                }
                gate.setScheduleOn(true);
                Log.i("GateDiag", "SCHEDULE template applied idx=" + ti);
                renderRules();
            });
            tplRow.addView(tb);
        }
        root.addView(tplRow);

        final int[] wd = {gate.scheduleWdayStart(), gate.scheduleWdayEnd()};
        final int[] we = {gate.scheduleWendStart(), gate.scheduleWendEnd()};
        stepper("工作日允许（起，0–23 时）", wd[0], 0, 23, 1, v -> wd[0] = v);
        stepper("工作日允许（止，0–23 时）", wd[1], 0, 23, 1, v -> wd[1] = v);
        stepper("周末允许（起，0–23 时）", we[0], 0, 23, 1, v -> we[0] = v);
        stepper("周末允许（止，0–23 时）", we[1], 0, 23, 1, v -> we[1] = v);
        TextView winApply = btn("按上面的起止时间生效");
        winApply.setId(View.generateViewId());
        winApply.setTextSize(21);
        LinearLayout.LayoutParams wa = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wa.topMargin = dp(10);
        winApply.setLayoutParams(wa);
        winApply.setOnClickListener(v -> {
            gate.applyWindowTemplate(wd[0], wd[1], we[0], we[1]);
            gate.setScheduleOn(true);
            Log.i("GateDiag", "SCHEDULE window applied wd=" + wd[0] + "-" + wd[1]
                    + " we=" + we[0] + "-" + we[1]);
            renderRules();
        });
        root.addView(winApply);

        LinearLayout holHead = row();
        holHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView holLabel = new TextView(this);
        holLabel.setText("节假日按周末规则");
        holLabel.setTextColor(TEXT);
        holLabel.setTextSize(21);
        holLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        holHead.addView(holLabel);
        TextView holSw = btn(gate.holidayAsWeekend() ? "已开启" : "已关闭");
        holSw.setId(View.generateViewId());
        holSw.setGravity(Gravity.CENTER);
        holSw.setLayoutParams(new LinearLayout.LayoutParams(
                dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
        holSw.setOnClickListener(v -> {
            gate.setHolidayAsWeekend(!gate.holidayAsWeekend());
            renderRules();
        });
        holHead.addView(holSw);
        root.addView(holHead);

        TextView holFill = btn("按 " + TrustedClock.yearHint() + " 年国务院安排填好");
        holFill.setId(View.generateViewId());
        holFill.setTextSize(20);
        LinearLayout.LayoutParams hf = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hf.topMargin = dp(8);
        holFill.setLayoutParams(hf);
        holFill.setOnClickListener(v -> {
            gate.fillHolidayTable(TrustedClock.yearHint());
            Log.i("GateDiag", "SCHEDULE holiday table filled year=" + TrustedClock.yearHint());
            renderRules();
        });
        root.addView(holFill);

        note("时段：" + (gate.scheduleOn()
                ? (gate.allowedNow() ? "现在是允许时段" : "现在不在允许时段（已锁）")
                        + "　下一段 " + nextAllowedText(gate)
                : "未开启")
                + "　节假日 " + gate.holidayDayCount() + " 天 / 调休 " + gate.makeupWorkdayCount() + " 天");
        // 3.9.19：学习记忆与加练欠账的诊断行——家长能一眼看出「为什么今天出的题和昨天不同」。
        note("学习记忆：已记录 " + gate.questionMasteryCount() + " 道题　加练欠账 "
                + gate.debtLeft() + " 道");
        // g32：下限 1。题库最小 order=1，设成 0 会把所有题过滤掉 → 答题页白屏死锁。
        // g42：学习进度改为按日期自动推算（用户要求不让家长选），这里只显示、不提供修改。
        note("学习进度：第 " + gate.learnedOrder() + " 单元（按日期自动，出题范围 "
                + gate.learnedOrderFloor() + "–" + gate.learnedOrder() + " 单元）");

        // g46：年级家长选；上下册按日期自动（GateState.term()）。
        note("年级（当前 " + gate.term() + "，学期按日期自动）");
        LinearLayout gradeRow = row();
        for (String gname : new String[]{"一年级", "二年级", "三年级", "四年级", "五年级", "六年级"}) {
            TextView gb = btn(gname);
            gb.setTextSize(20);
            gb.setId(View.generateViewId());
            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            gp.leftMargin = dp(4);
            gp.rightMargin = dp(4);
            gb.setLayoutParams(gp);
            if (gname.equals(gate.grade())) {
                gb.setSelected(true);
                gb.setText("● " + gname);
            }
            gb.setOnClickListener(v -> {
                put("grade", gname);
                renderRules();
            });
            gradeRow.addView(gb);
        }
        root.addView(gradeRow);

        // g46：题库来源——系统默认 / 我导入的 / 两者都用。
        note("题库来源");
        LinearLayout srcRow = row();
        String[] srcKeys = {"all", "system", "user"};
        String[] srcLabels = {"全部", "系统默认", "我导入的"};
        for (int i = 0; i < srcKeys.length; i++) {
            final String sk = srcKeys[i];
            TextView sb = btn(srcLabels[i]);
            sb.setTextSize(20);
            sb.setId(View.generateViewId());
            LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            sp2.leftMargin = dp(4);
            sp2.rightMargin = dp(4);
            sb.setLayoutParams(sp2);
            if (sk.equals(gate.bankSource())) {
                sb.setText("● " + srcLabels[i]);
            }
            sb.setOnClickListener(v -> {
                gate.setBankSource(sk);
                renderRules();
            });
            srcRow.addView(sb);
        }
        root.addView(srcRow);

        // ---- g35 新增：练习题科目选择（数学 / 语文 / 英语） ----
        // 用户原话「练习题可以选择类型 数学语文英语这样的类型」。
        // 数据链路早就通了：GateState.loadConfig() 读 gate_cfg 的 subjects（逗号分隔）→
        // GateState.subjects() 返回 JSONArray → Questions.subjectMatches() 用它过滤。
        // 缺的只是家长端这个开关，这里补上。全不选 = 不限制（subjectMatches 遇空数组返回 true），
        // 所以「全部关掉」不会把答题页抽成空白，这是安全的兜底，不用额外拦。
        note("练习题科目（不选＝不限）");
        LinearLayout subRow = row();
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        for (String sub : new String[]{"数学", "语文", "英语"}) {
            subRow.addView(subjectChip(sub));
        }
        root.addView(subRow);

        TextView weak = new TextView(this);
        weak.setText("薄弱知识点：" + weakText());
        weak.setTextColor(DIM);
        weak.setTextSize(20);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wp.topMargin = dp(14);
        weak.setLayoutParams(wp);
        root.addView(weak);

        // g2.0：授权码入口从看板主按钮收进规则页（售后才用，不该占家长日常动线）。
        TextView otpEntry = btn("授权码（售后 / 临时授权）");
        otpEntry.setTextSize(22);
        otpEntry.setId(View.generateViewId());
        LinearLayout.LayoutParams oep = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oep.topMargin = dp(12);
        otpEntry.setLayoutParams(oep);
        otpEntry.setOnClickListener(v -> renderOtp());
        root.addView(otpEntry);

        // g37：手机管理地址 + 二维码已移到首页看板（renderDash），这里不再重复。

        // ---- 授权（g33 试用）已于 2.1.0 下线 ----
        // 为什么：交付方式是上门/远程安装，装机时人就在现场，卡试用再让家长付费只会
        // 消耗信任；真正的付费点改成「远程看护」这项持续服务（docs/24）。
        // LicenseManager 里 DISABLED=true 是唯一开关，类与 prefs 全部保留以便回滚。
        // 这里不再渲染任何授权行，家长看不到「试用/激活」这套东西。

        // ---- 诊断区（g33 新增）：家长念一行，问题就定位一半 ----
        buildDiag();
        noteColored("—— 诊断（出问题时把下面几行念给开发）——", DIM);
        noteColored(diagText, DIM);

        TextView dump = btn("把诊断写入日志（供远程排查）");
        dump.setOnClickListener(v -> dumpDiag("家长点按"));
        root.addView(dump);

        // ---- g35 P1-6R：本地「恢复默认阈值」 ----
        // 现场真实链路：部署时口令提示那步直接回车跳过复位 → accumulated 一路涨到 638 分钟、
        // quiz_pending 永远为真 → 之后每次点应用都弹答题页（也就把那次的答题页崩溃反复引爆）。
        // 而 ADB 复位要 --es token，日期模式（默认）下 storedPin 是空的，家长手上没有任何能过
        // token 的东西，想拿口令又得先过口令屏 —— 死循环。
        // 这个按钮绕开整条死循环：**能走到这一屏就说明已经过口令了**，所以这里不做任何
        // token/PIN 校验，也不做成广播命令（广播是 exported 的，那才是需要鉴权的地方）。
        resetBtn = btn(RESET_LABEL);
        resetBtn.setOnClickListener(v -> onResetTap());
        root.addView(resetBtn);
        // 每次重画（含 onResume 从后台回来）都把「待确认」态清掉：新按钮是全新对象，
        // 文案本来就是 RESET_LABEL，但 resetArmUntilMs 是 Activity 的字段，不清会带着上次的
        // 时间戳过去 —— 那样家长下次按**第一下**就直接复位了，等于二次确认失效。
        resetArmUntilMs = 0L;

        // g36：原来的「改完了，返回桌面」在页尾，现在提到右上角（上面 titleRow 里那个 done）。
        // 这里只补方向关系：保存按「下」回到第一个设置项，避免一进页面就掉到页尾。
        if (firstStepFocusId != 0) {
            done.setNextFocusDownId(firstStepFocusId);
        }
        // g35：用户要求「需要添加进入正常桌面的地方」。
        // 应用内只能做到「拉起」——原厂桌面被 pm disable-user 停用后，普通 App 没有 pm enable
        // 的权限，所以停用状态下这里必然失败，用对话框指路到电脑上的脚本。
        // g35：用户要求「家长控制里要能进系统设置」。
        // 直接拉起系统的「设置」首页（ACTION_SETTINGS），家长进去后能改网络、显示、账号等。
        // 加 try/catch：个别盒子把 Settings 首页裁掉了，起不来不能让整页崩。
        TextView toSys = btn("进入系统设置");
        toSys.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                Log.i(TAG, "PS system settings ok");
            } catch (Throwable t) {
                Log.w(TAG, "PS system settings fail reason=" + t);
                noteColored("这台电视没开放系统设置入口。", WARN);
            }
        });
        root.addView(toSys);

        TextView toStock = btn("回到系统桌面（临时）");
        toStock.setOnClickListener(v -> goStockHome());
        root.addView(toStock);

        // g35：渲染结束必须让某个控件真正持有焦点，并留下证据（第二次进去点不动的根因就在这）。
        // 焦点放在「页面上第一个可聚焦控件」（第一个 stepper 的减号），而不是页尾的 done ——
        // 规则页是长页，聚焦页尾会让家长一进来就看不到上面的设置项。
        // 三级重试 + 全失败才退到 done，不再是一次 post 赌运气。
        root.setFocusable(false);
        requestFocusWithRetry("rules", null, done);
    }

    /**
     * g37：首页看板（进口令后先到这里）。先展示今天的统计数据，再给一个「配置」按钮
     * 进入现在的规则/科目/授权/诊断页。手机管理地址与二维码也放这，家长一进来就能扫码。
     */
    /** 2.2.0：趋势图窗口（7 或 30 天），点按钮切换后重渲染看板。 */
    private int trendDays = 7;

    private void renderDash() {
        screen = SCREEN_DASH;
        renderGen++;
        gate.refresh();
        root.removeAllViews();
        // g36：标题与「返回桌面」并成一行，返回桌面固定放右上角。
        LinearLayout titleRow = row();
        TextView title = new TextView(this);
        title.setText("家长设置");
        title.setTextColor(TEXT);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(title);
        TextView exit = btn("返回桌面");
        exit.setTextSize(22);
        exit.setId(View.generateViewId());
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.leftMargin = dp(12);
        exit.setLayoutParams(elp);
        exit.setOnClickListener(v -> finish());
        titleRow.addView(exit);
        root.addView(titleRow);

        // g46：顶部两个入口并成一行、文字精简（用户要求「按钮放到一行上不用解释」）。
        LinearLayout topRow = row();
        TextView pause = btn(gate.paused()
                ? ("免打扰 · 剩 " + gate.pauseLeftMinutes() + " 分")
                : "免打扰");
        pause.setTextSize(24);
        pause.setId(View.generateViewId());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        plp.topMargin = dp(12);
        pause.setLayoutParams(plp);
        pause.setOnClickListener(v -> renderPause());
        topRow.addView(pause);
        TextView cfg = btn("规则配置");
        cfg.setTextSize(24);
        cfg.setId(View.generateViewId());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.topMargin = dp(12);
        clp.leftMargin = dp(12);
        cfg.setLayoutParams(clp);
        cfg.setOnClickListener(v -> renderRules());
        topRow.addView(cfg);
        root.addView(topRow);

        // g41：今天的数据改成图表（横向双色条：答对绿 / 答错红），不再是一行挤在一起的字。
        org.json.JSONArray stats = gate.todaySubjectStats();
        int totalAnswered = 0;
        int totalWrong = 0;
        for (int i = 0; i < stats.length(); i++) {
            try {
                org.json.JSONObject o = stats.getJSONObject(i);
                totalAnswered += o.optInt("answered", 0);
                totalWrong += o.optInt("wrong", 0);
            } catch (org.json.JSONException ignored) {
            }
        }
        TextView head = new TextView(this);
        head.setText("今天已看 " + gate.todayWatchedMinutes() + " 分钟　·　做题 " + totalAnswered
                + " 道，答对 " + Math.max(0, totalAnswered - totalWrong) + " 道，答错 " + totalWrong + " 道");
        head.setTextColor(TEXT);
        head.setTextSize(24);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(14);
        head.setLayoutParams(hp);
        root.addView(head);

        // 2.1.3：「我不会 / 没学过」单独列一块，绝不与上面的「做题 / 答对 / 答错」混口径。
        // 家长真正需要的是区分「孩子真不会」和「题目超前没学过」——后者要调年级/单元，
        // 前者才需要补知识点。混进答错会让两条建议都指错方向。
        int[] sk = StatsStore.skipToday(this);
        TextView skipBox = new TextView(this);
        skipBox.setText("主动求助（今天）　我不会 " + sk[0] + " 次　·　没学过 " + sk[1] + " 次"
                + (sk[1] >= 3 ? "\n没学过偏多，题目可能超前进度，可在「规则配置」里把年级调低一档" : ""));
        skipBox.setTextColor(TEXT);
        skipBox.setTextSize(22);
        skipBox.setLineSpacing(dp(6), 1f);
        skipBox.setPadding(dp(18), dp(14), dp(18), dp(14));
        skipBox.setBackground(Design.round(this, Design.SURFACE, Design.R_MD));
        LinearLayout.LayoutParams skp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        skp.topMargin = dp(12);
        skipBox.setLayoutParams(skp);
        root.addView(skipBox);

        SubjectChart chart = new SubjectChart(this, stats);
        LinearLayout.LayoutParams chp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(SubjectChart.heightDp(stats.length())));
        chp.topMargin = dp(8);
        chart.setLayoutParams(chp);
        root.addView(chart);

        // g2.0 / 2.2.0：趋势图，7 天与 30 天可切（用户要求「留 7/30 天明细做趋势」）。
        org.json.JSONArray trend = StatsStore.lastDays(this, trendDays);
        if (trend.length() > 0) {
            LinearLayout trendHead = row();
            TextView th = new TextView(this);
            th.setText("最近 " + trend.length() + " 天观看时长（分钟）");
            th.setTextColor(DIM);
            th.setTextSize(20);
            th.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            trendHead.addView(th);
            TextView t7 = btn("7 天");
            t7.setTextSize(20);
            t7.setId(View.generateViewId());
            LinearLayout.LayoutParams t7p = new LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT);
            t7.setLayoutParams(t7p);
            t7.setOnClickListener(v -> {
                trendDays = 7;
                renderDash();
            });
            trendHead.addView(t7);
            TextView t30 = btn("30 天");
            t30.setTextSize(20);
            t30.setId(View.generateViewId());
            LinearLayout.LayoutParams t30p = new LinearLayout.LayoutParams(dp(130), ViewGroup.LayoutParams.WRAP_CONTENT);
            t30p.leftMargin = dp(10);
            t30.setLayoutParams(t30p);
            t30.setOnClickListener(v -> {
                trendDays = 30;
                renderDash();
            });
            trendHead.addView(t30);
            LinearLayout.LayoutParams thp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            thp.topMargin = dp(14);
            trendHead.setLayoutParams(thp);
            root.addView(trendHead);

            TrendChart tc = new TrendChart(this, trend);
            LinearLayout.LayoutParams tcp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(TrendChart.heightDp()));
            tcp.topMargin = dp(6);
            tc.setLayoutParams(tcp);
            root.addView(tc);
            note(StatsStore.weeklyText(this));
        }

        // 2.2.0：上周学习周报。用户原话「每周日自动出学习周报，这比再改十版 UI 值钱得多」。
        // 不跑定时任务（电视可能关着），打开看板时按当前日期算上周区间即可。
        TextView report = new TextView(this);
        report.setText(StatsStore.weekReport(this));
        report.setTextColor(TEXT);
        report.setTextSize(22);
        report.setLineSpacing(dp(6), 1f);
        report.setPadding(dp(18), dp(14), dp(18), dp(14));
        report.setBackground(Design.round(this, Design.SURFACE, Design.R_MD));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(14);
        report.setLayoutParams(rp);
        root.addView(report);

        // 2.1.14：扫码卡放最上面 —— 家长/售后一眼就能扫，不用再找绑定码、记地址。
        buildScanCard();

        // 2.1.0：远程看护状态（家长不在家也能看/改/停的那条通道）
        buildRemoteCard();

        // 2.1.6：OTA 更新卡。入口在家长 PIN 之后 —— 孩子看不到，也就没法点着玩。
        buildUpdateCard();

        // 手机管理地址 + 二维码（右侧；g41 起二维码缩小到 240dp）
        buildAddressCard();

        requestFocusWithRetry("dash", null, cfg);
    }

    /**
     * g2.0：最近 N 天观看时长柱状图。每根柱子下方标 MM-DD，高度按最大值归一化。
     */
    private static final class TrendChart extends View {
        private final org.json.JSONArray days;
        private final android.graphics.Paint p =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF bar = new android.graphics.RectF();
        private final float d;

        TrendChart(Context c, org.json.JSONArray arr) {
            super(c);
            days = arr;
            d = c.getResources().getDisplayMetrics().density;
        }

        static int heightDp() {
            return 150;
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            if (days == null || days.length() == 0) {
                return;
            }
            int max = 1;
            for (int i = 0; i < days.length(); i++) {
                try {
                    max = Math.max(max, days.getJSONObject(i).optInt("watch"));
                } catch (org.json.JSONException ignored) {
                }
            }
            float w = getWidth();
            float h = getHeight();
            float slot = w / days.length();
            float baseY = h - 22 * d;
            for (int i = 0; i < days.length(); i++) {
                int v = 0;
                String day = "";
                try {
                    org.json.JSONObject o = days.getJSONObject(i);
                    v = o.optInt("watch");
                    day = o.optString("day");
                } catch (org.json.JSONException ignored) {
                }
                float bh = Math.max(v > 0 ? 3 * d : 0, (baseY - 8 * d) * v / (float) max);
                float left = i * slot + slot * 0.22f;
                float right = i * slot + slot * 0.78f;
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(v > 0 ? Design.FOCUS : Design.SURFACE_3);
                bar.set(left, baseY - bh, right, baseY);
                cv.drawRoundRect(bar, 4 * d, 4 * d, p);
                p.setColor(Design.TEXT_DIM);
                p.setTextSize(13 * d);
                p.setTextAlign(android.graphics.Paint.Align.CENTER);
                cv.drawText(day.length() >= 10 ? day.substring(5) : day, (left + right) / 2f, h - 5 * d, p);
            }
        }
    }

    /**
     * g41：家长看板的答题数据图表——每个科目一条横向双色条（答对绿 / 答错红），
     * 右侧标「答对 / 总题数」。不引第三方图表库，直接 Canvas 画，电视上一眼能看出强弱科。
     */
    private static final class SubjectChart extends View {
        private final org.json.JSONArray stats;
        private final android.graphics.Paint p =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF bar = new android.graphics.RectF();
        private final float d;

        SubjectChart(Context c, org.json.JSONArray s) {
            super(c);
            stats = s;
            d = c.getResources().getDisplayMetrics().density;
        }

        /** 需要的高度（dp）：每科一行 56dp + 上下留白。 */
        static int heightDp(int rows) {
            return 56 * Math.max(1, rows) + 24;
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            if (stats == null || stats.length() == 0) {
                return;
            }
            int max = 1;
            for (int i = 0; i < stats.length(); i++) {
                try {
                    max = Math.max(max, stats.getJSONObject(i).optInt("answered", 0));
                } catch (org.json.JSONException ignored) {
                }
            }
            float rowH = 56 * d;
            float labelW = 100 * d;
            float numW = 128 * d;
            float trackL = labelW;
            float trackR = Math.max(trackL + 40 * d, getWidth() - numW);
            float trackW = trackR - trackL;
            for (int i = 0; i < stats.length(); i++) {
                String subject = "";
                int answered = 0;
                int wrong = 0;
                try {
                    org.json.JSONObject o = stats.getJSONObject(i);
                    subject = o.optString("subject", "");
                    answered = o.optInt("answered", 0);
                    wrong = o.optInt("wrong", 0);
                } catch (org.json.JSONException ignored) {
                }
                int right = Math.max(0, answered - wrong);
                float cy = 12 * d + i * rowH + (rowH - 12 * d) / 2f;

                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(Design.TEXT);
                p.setTextSize(20 * d);
                p.setTextAlign(android.graphics.Paint.Align.LEFT);
                cv.drawText(subject, 0, cy + 7 * d, p);

                p.setColor(Design.SURFACE_2);
                bar.set(trackL, cy - 9 * d, trackR, cy + 9 * d);
                cv.drawRoundRect(bar, 9 * d, 9 * d, p);

                float wRight = answered <= 0 ? 0 : trackW * right / (float) max;
                if (wRight > 0) {
                    p.setColor(Design.SUCCESS);
                    bar.set(trackL, cy - 9 * d, trackL + wRight, cy + 9 * d);
                    cv.drawRoundRect(bar, 9 * d, 9 * d, p);
                }
                float wWrong = answered <= 0 ? 0 : trackW * wrong / (float) max;
                if (wWrong > 0) {
                    p.setColor(Design.DANGER);
                    bar.set(trackL + wRight, cy - 9 * d, trackL + wRight + wWrong, cy + 9 * d);
                    cv.drawRoundRect(bar, 9 * d, 9 * d, p);
                }

                p.setColor(Design.TEXT_DIM);
                p.setTextSize(18 * d);
                p.setTextAlign(android.graphics.Paint.Align.RIGHT);
                cv.drawText(right + " / " + answered, getWidth(), cy + 6 * d, p);
            }
        }
    }


    /**
     * g47：授权码屏——显示 8 位机器码与本小时 4 位授权码（生成器），并支持输入验证。
     * 验证通过后按「1 小时授权」处理：直接开 60 分钟免打扰（这小时不弹题、不弹休息）。
     */
    private void renderOtp() {
        screen = SCREEN_OTP;
        renderGen++;
        gate.refresh();
        root.removeAllViews();

        LinearLayout titleRow = row();
        TextView title = new TextView(this);
        title.setText("授权码");
        title.setTextColor(TEXT);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(title);
        TextView back = btn("← 返回看板");
        back.setTextSize(22);
        back.setId(View.generateViewId());
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT));
        back.setOnClickListener(v -> renderDash());
        titleRow.addView(back);
        root.addView(titleRow);

        TextView mcLabel = new TextView(this);
        mcLabel.setText("机器码（8 位，报给售后）");
        mcLabel.setTextColor(DIM);
        mcLabel.setTextSize(20);
        mcLabel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams mlp = (LinearLayout.LayoutParams) mcLabel.getLayoutParams();
        mlp.topMargin = dp(16);
        root.addView(mcLabel);

        TextView mc = new TextView(this);
        mc.setText(OtpLicense.machineCode(this));
        mc.setTextColor(TEXT);
        mc.setTextSize(48);
        mc.setGravity(Gravity.CENTER);
        mc.setLetterSpacing(0.18f);
        root.addView(mc);

        // g48：电视上不再显示授权码——生成器只在售后手里（tools/gen_otp.py）。
        // 之前把「本小时授权码」印在屏上，等于家长自己就能给自己授权，授权形同虚设。
        TextView hint2 = new TextView(this);
        hint2.setText("把上面 8 位机器码报给售后，换回 4 位授权码（1 小时内有效）");
        hint2.setTextColor(DIM);
        hint2.setTextSize(20);
        hint2.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp2.topMargin = dp(14);
        hint2.setLayoutParams(clp2);
        root.addView(hint2);

        final TextView inputView = new TextView(this);
        inputView.setText("输入授权码：____");
        inputView.setTextColor(TEXT);
        inputView.setTextSize(24);
        inputView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(18);
        inputView.setLayoutParams(ilp);
        root.addView(inputView);

        final StringBuilder buf = new StringBuilder();
        LinearLayout keysRow = row();
        for (int i = 0; i <= 9; i++) {
            final int d = i;
            TextView k = btn(String.valueOf(i));
            k.setTextSize(26);
            k.setId(View.generateViewId());
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            kp.leftMargin = dp(5);
            kp.rightMargin = dp(5);
            k.setLayoutParams(kp);
            k.setOnClickListener(v -> {
                if (buf.length() >= 4) {
                    buf.setLength(0);
                }
                buf.append(d);
                inputView.setText("输入授权码：" + buf);
                if (buf.length() == 4) {
                    boolean ok = OtpLicense.verify(this, buf.toString());
                    android.util.Log.i("GateDiag", "OTP verify len=4 ok=" + ok);
                    if (ok) {
                        gate.setPauseMinutes(60);
                        inputView.setText("授权成功：1 小时内不弹题（剩 "
                                + OtpLicense.minutesLeft() + " 分钟）");
                        buf.setLength(0);
                    } else {
                        inputView.setText("授权码不对或已过期（本小时有效，请向售后要新的）");
                        buf.setLength(0);
                    }
                }
            });
            keysRow.addView(k);
        }
        root.addView(keysRow);

        requestFocusWithRetry("otp", null, back);
    }

    /**
     * g43：免打扰时长选择屏。5 个固定档位 + 关闭 + 返回；选完立刻生效并回显剩余时间。
     */
    private void renderPause() {
        screen = SCREEN_PAUSE;
        renderGen++;
        gate.refresh();
        root.removeAllViews();
        LinearLayout titleRow = row();
        TextView title = new TextView(this);
        title.setText("免打扰");
        title.setTextColor(TEXT);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(title);
        TextView back = btn("← 返回看板");
        back.setTextSize(22);
        back.setId(View.generateViewId());
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT));
        back.setOnClickListener(v -> renderDash());
        titleRow.addView(back);
        root.addView(titleRow);

        note(gate.paused()
                ? ("正在免打扰，还剩 " + gate.pauseLeftMinutes() + " 分钟；这期间不弹题、不弹休息，也不计时。")
                : "选一个时长：这期间不弹题、不弹休息，也不计时。适合家长自己看片。");

        int[] mins = {30, 60, 180, 360, 1440};
        String[] labels = {"30 分钟", "1 小时", "3 小时", "6 小时", "一整天"};
        TextView first = null;
        for (int i = 0; i < mins.length; i++) {
            final int m = mins[i];
            TextView b = btn(labels[i]);
            b.setTextSize(24);
            b.setId(View.generateViewId());
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(10);
            b.setLayoutParams(bp);
            b.setOnClickListener(v -> {
                gate.setPauseMinutes(m);
                renderPause();
            });
            root.addView(b);
            if (first == null) first = b;
        }
        TextView off = btn("关闭免打扰（恢复正常管控）");
        off.setTextSize(24);
        off.setId(View.generateViewId());
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        op.topMargin = dp(16);
        off.setLayoutParams(op);
        off.setOnClickListener(v -> {
            gate.setPauseMinutes(0);
            renderPause();
        });
        root.addView(off);

        requestFocusWithRetry("pause", null, first != null ? first : back);
    }

    /** g37：手机管理地址卡——左侧地址/提示/版本号，右侧二维码（扫码即进手机管理页）。 */
    /**
     * 2.1.0：远程看护状态卡。
     *
     * <p>为什么要在电视上显示绑定码：家长第一次用手机绑定时，需要一个只有站在电视前
     * 才能看到的短码——这就是「配对」的全部安全边界。绑定码由服务端下发、10 分钟有效，
     * 所以它过期后这里会显示「已绑定」或旧码，重新配对由手机页发起。
     */
    /**
     * 2.1.14：扫码卡。一个二维码，两种人扫：
     * <ul>
     *   <li>家长扫 → 直接进管理端（不用输地址、不用输 6 位绑定码、不用登录）</li>
     *   <li>售后扫（或客户拍照发过去）→ 直接给这台电视开通天数，不用兑换码</li>
     * </ul>
     * 二维码内容由服务端签发（HMAC 防伪造，24 小时有效），客户端只负责画出来。
     */
    private void buildScanCard() {
        String url = RemoteAgent.qrUrl(this);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setPadding(dp(18), dp(14), dp(18), dp(14));
        card.setBackground(Design.round(this, Design.SURFACE, Design.R_MD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        card.setLayoutParams(lp);

        android.widget.ImageView iv = new android.widget.ImageView(this);
        android.graphics.Bitmap bm = QrBitmap.encode(url, dp(190));
        if (bm != null) {
            iv.setImageBitmap(bm);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(190), dp(190));
            ip.rightMargin = dp(18);
            iv.setLayoutParams(ip);
            card.addView(iv);
        }

        TextView txt = new TextView(this);
        txt.setTextColor(TEXT);
        txt.setTextSize(20);
        txt.setLineSpacing(dp(5), 1f);
        String shortCode = RemoteAgent.deviceShortCode(this);
        String idLine = shortCode.isEmpty() ? "" : "设备识别码：" + shortCode + "\n";
        if (url.isEmpty()) {
            txt.setText(idLine + "扫码功能准备中\n电视联网后这里会出现二维码。");
        } else {
            txt.setText("手机扫这个码，直接进管理端\n"
                    + "不用输地址、不用输绑定码\n"
                    + "——\n"
                    + "售后扫码，或把这张图拍照发过去\n"
                    + "就能直接开通，不用兑换码\n"
                    + "——\n"
                    + idLine + "照片不清楚就报这 8 位识别码");
        }
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        txt.setLayoutParams(tp);
        card.addView(txt);
        root.addView(card);
    }

    private void buildRemoteCard() {
        boolean on = RemoteAgent.enabled(this);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(12), dp(18), dp(12));
        card.setBackground(Design.round(this, Design.SURFACE, Design.R_MD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        card.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(on ? "远程看护：已开启" : "远程看护：未开启");
        title.setTextColor(on ? Design.SUCCESS : DIM);
        title.setTextSize(22);
        card.addView(title);

        TextView body = new TextView(this);
        body.setTextSize(20);
        body.setTextColor(DIM);
        body.setLineSpacing(dp(4), 1f);
        if (!on) {
            body.setText("远程看护已关闭。开启后家长不在家也能看状态、改规则、一键停止观看。");
        } else {
            String code = RemoteAgent.bindCode(this);
            long ok = RemoteAgent.lastOkMs(this);
            StringBuilder sb = new StringBuilder();
            sb.append("服务器：").append(RemoteAgent.serverUrl(this)).append("\n");
            if (!code.isEmpty()) {
                sb.append("绑定码：").append(code).append("（手机端输入此码配对）").append("\n");
            } else if (ok > 0) {
                sb.append("绑定码：已绑定，请在手机端管理").append("\n");
            } else {
                sb.append("绑定码：（正在连接服务器…）").append("\n");
            }
            sb.append("最近同步：").append(ok <= 0 ? "还没成功过"
                    : android.text.format.DateFormat.format("MM-dd HH:mm", ok));
            String err = RemoteAgent.lastError(this);
            if (!err.isEmpty()) {
                sb.append("　错误：").append(err);
            }
            // 2.1.12：订阅状态与到期提醒（只显示，不影响任何本地功能）
            String subNote = RemoteAgent.subFullNote(this);
            if (!subNote.isEmpty()) {
                sb.append("\n").append(subNote);
                sb.append("\n到期只停远程看护，电视本地管控一直免费；续费请在家看护网页输入兑换码。");
            }
            body.setText(sb.toString());
        }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(6);
        body.setLayoutParams(bp);
        card.addView(body);
        root.addView(card);
    }

    /**
     * 2.1.6：OTA 更新卡。
     *
     * <p>为什么放在家长看板而不是桌面弹窗：安装 APK 需要家长在系统确认框上点一次，
     * 而这个入口必须**在孩子看不到的地方** —— 否则孩子能自己点安装、在安装空窗期看电视。
     * 家长进这一屏要先过口令，天然就是一道门。
     */
    private void buildUpdateCard() {
        boolean has = ApkUpdater.hasUpdate(this);
        String err = ApkUpdater.lastError(this);
        TextView card = new TextView(this);
        card.setTextColor(TEXT);
        card.setTextSize(22);
        card.setLineSpacing(dp(6), 1f);
        card.setPadding(dp(18), dp(14), dp(18), dp(14));
        card.setBackground(Design.round(this,
                has ? Design.AMBER_BG : Design.SURFACE, Design.R_MD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        card.setLayoutParams(lp);
        if (has) {
            card.setText("发现新版本 v" + ApkUpdater.pendingVersionName(this)
                    + "（当前 v" + BuildConfig.VERSION_NAME + "）\n"
                    + "点下面按钮下载，下载完系统会再弹一次安装确认。");
        } else {
            card.setText("版本 v" + BuildConfig.VERSION_NAME + "　·　已是最新"
                    + (err.isEmpty() ? "" : "\n上次更新：" + err));
        }
        root.addView(card);

        if (!has) {
            return;
        }
        final TextView go = btn("立即更新到 v" + ApkUpdater.pendingVersionName(this));
        go.setTextSize(24);
        go.setId(View.generateViewId());
        go.setOnClickListener(v -> {
            go.setEnabled(false);
            go.setText("正在处理…");
            ApkUpdater.startUpdate(this, text -> {
                go.setText(text);
                // 失败时把按钮放回可点，让家长能重试；成功提交后系统会接管
                if (text.contains("失败") || text.contains("中止") || text.contains("无法")) {
                    go.setEnabled(true);
                    go.setText("重试更新");
                }
            });
        });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gp.topMargin = dp(8);
        go.setLayoutParams(gp);
        root.addView(go);
    }

    private void buildAddressCard() {
        String url = gate.adminUrl();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(16);
        card.setLayoutParams(cardLp);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView addr = new TextView(this);
        addr.setText("手机管理地址：" + url);
        addr.setTextColor(TEXT);
        addr.setTextSize(18);
        addr.setFocusable(false);
        left.addView(addr);
        TextView tip = new TextView(this);
        tip.setText("手机连同一 WiFi，用浏览器扫码进入即可改规则、导题库、看记录");
        tip.setTextColor(DIM);
        tip.setTextSize(18);
        left.addView(tip);
        TextView ver = new TextView(this);
        ver.setText("版本 " + BuildConfig.VERSION_NAME);
        ver.setTextColor(DIM);
        ver.setTextSize(18);
        left.addView(ver);
        card.addView(left);

        Bitmap qr = QrBitmap.encode(url, 240);
        if (qr != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(qr);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setAdjustViewBounds(true);
            iv.setFocusable(false);
            LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(dp(240), dp(240));
            qp.leftMargin = dp(16);
            iv.setLayoutParams(qp);
            card.addView(iv);
        }
        root.addView(card);
    }

    /**
     * g35 P1-6R：「恢复默认阈值」的点击入口（同屏两态二次确认）。
     *
     * <p>第一下：按钮文案变成「再点一次确认复位」，{@link #RESET_CONFIRM_MS} 内有效。
     * 第二下（窗口内）：真的复位。窗口过期或页面重画：自动复原，什么都不做。
     *
     * <p>为什么不做成一次点击就执行：这个按钮会把累计时长清零，而清零点一下就等于
     * 「这次不用答题了」—— 遥控器方向键很容易多按一下，孩子也可能够得着。
     */
    private void onResetTap() {
        try {
            long now = SystemClock.elapsedRealtime();
            if (resetArmUntilMs == 0L || now > resetArmUntilMs) {
                armReset(now);
                return;
            }
            doLocalReset();
        } catch (Throwable t) {
            resetArmUntilMs = 0L;
            AppCrash.record(this, "恢复默认阈值", t);
            Log.w(TAG, "CFG local reset fail reason=" + t);
            toastSafe("复位失败，已写入日志");
        }
    }

    /** 进入「待确认」态：改文案 + 起一个 5 秒后自动复原的定时（不整屏重画，焦点留在按钮上）。 */
    private void armReset(long now) {
        resetArmUntilMs = now + RESET_CONFIRM_MS;
        final long armedUntil = resetArmUntilMs;
        final TextView b = resetBtn;
        if (b == null) {
            return;
        }
        b.setText(RESET_CONFIRM_LABEL);
        b.postDelayed(() -> {
            // 三种情况都不该再动按钮：
            //   1) 已经执行过（doLocalReset 把 resetArmUntilMs 清成 0）；
            //   2) 又 armed 了一轮（时间戳变了）；
            //   3) 页面已重画（resetBtn 换了对象，这个 b 已经不在屏上了）。
            if (resetArmUntilMs != armedUntil) {
                return;
            }
            resetArmUntilMs = 0L;
            try {
                if (b == resetBtn) {
                    b.setText(RESET_LABEL);
                }
            } catch (RuntimeException ignored) {
                // 视图已销毁，文案复原不了也不影响什么
            }
        }, RESET_CONFIRM_MS + 100L);
        Log.i(TAG, "PS reset armed until_ms=" + armedUntil);
    }

    /**
     * g35 P1-6R：真的复位。全部走 {@link GateState} 的公开入口，不在 Activity 里另开 prefs 路径。
     *
     * <p>顺序是有讲究的，不能换：
     * <ol>
     *   <li><b>先删覆盖层</b> —— {@code loadConfig()} 读完 {@code gate_cfg} 之后还会读
     *       {@code files/gate.json}，同名项由覆盖层说了算。设备上留着这个文件，写 prefs 等于白写，
     *       家长点完按钮会看到数字没变（{@code deploy.sh} 的 {@code [核]} 步骤就是被这件事坑过）。</li>
     *   <li>再写 {@code watch_minutes} / {@code questions_per_round}。</li>
     *   <li>最后 {@code release()} 清累计 + 清 {@code quiz_pending} / 各种门闩，并落盘。</li>
     * </ol>
     */
    private void doLocalReset() {
        resetArmUntilMs = 0L;
        boolean overlayBefore = false;
        boolean overlayAfter = false;
        try {
            overlayBefore = gate.overlayActiveFile();
            gate.clearOverlayFile();
            // 走既有的 put()：写 gate_cfg + gate.refresh()，和 stepper 改值是同一条路径
            put("watch_minutes", DEFAULT_WATCH_MINUTES);
            put("questions_per_round", DEFAULT_QUESTIONS_PER_ROUND);
            // card-19102c7e：休息节奏也要写回，否则设备上残留的测试值（每 2 分钟休 1 分钟）
            // 会一直盖住新默认，家长点完复位会看到数字没变。
            put("rest_every_minutes", DEFAULT_REST_EVERY_MINUTES);
            put("rest_minutes", DEFAULT_REST_MINUTES);
            overlayAfter = gate.overlayActiveFile();
        } catch (Throwable t) {
            AppCrash.record(this, "恢复默认阈值：写配置", t);
        }
        try {
            // 用 release() 而不是自己拼 prefs：它就是「答对达标」走的那条路 ——
            // 时钟归零、quizing=false、quizPending=false、restPending=false、
            // clearOverlayLatches()、persist()。语义正好是「当作刚答完一轮重新计时」，
            // 所以不会立刻把答题页再弹出来（时钟归零 → tickAndCheckDue() 不 due）。
            gate.release();
            // today_ms 是另一本账（rollDay 按天累加），release() 不清它，
            // 不清的话屏上「今天已看 N 分钟」还是旧数字，家长会以为按钮没生效。
            gate.resetTodayMinutes();
            gate.refresh();
        } catch (Throwable t) {
            AppCrash.record(this, "恢复默认阈值：清零", t);
        }
        // 日志只报**回读值**，不报我以为写进去的值：回读不对就是没生效，得让日志自己说出来。
        // 格式与 deploy.sh 的 grep 习惯保持一致（key=value 空格分隔）。
        Log.i(TAG, "CFG local reset watch_minutes=" + gate.watchMinutesValue()
                + " questions_per_round=" + gate.questionsPerRound()
                + " rest_every_minutes=" + gate.restEveryMinutes()
                + " rest_minutes=" + gate.restMinutes()
                + " accumulated=" + gate.accumulatedMs()
                + " overlay=" + overlayAfter);
        Log.i(TAG, "CFG local reset overlay_before=" + overlayBefore
                + " overlay_after=" + overlayAfter
                + " today_minutes=" + gate.todayMinutes());
        try {
            // 就地重画：家长必须当场看见「今天已看 0 分钟」和两个旋钮变成 45 / 5，
            // 不能让他退出去再进来才发现没变。重画会把 resetArmUntilMs 清 0，二次确认态一并复原。
            renderRules();
        } catch (Throwable t) {
            AppCrash.record(this, "恢复默认阈值：重画规则页", t);
        }
        toastSafe("已恢复默认：" + DEFAULT_WATCH_MINUTES + " 分钟 / "
                + DEFAULT_QUESTIONS_PER_ROUND + " 道 / "
                + "每 " + DEFAULT_REST_EVERY_MINUTES + " 分钟休 "
                + DEFAULT_REST_MINUTES + " 分钟 / 累计清零");
    }

    /** g35：Toast 在电视盒子上经常根本不显示（没有通知服务），所以整段吞异常，绝不因为提示崩掉。 */
    private void toastSafe(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
            // 没有 Toast 也不影响复位本身
        }
    }

    /**
     * g35：焦点重试阶梯的梯级（毫秒）。
     *
     * <p>0ms 那一级走 {@code post()}（排在当前这轮布局之后），120/400ms 走 {@code postDelayed()}。
     * 为什么需要三级：单次 {@code post} 只是「赌布局已经完成」—— 老盒子（MiTV-MFTR0 这种）
     * 从 removeAllViews() 到真正完成测量/布局可能跨两个 frame，第一次 requestFocus() 必然返回
     * false；只重试一次等于把 50% 概率当成 100%。
     */
    private static final long[] FOCUS_RETRY_MS = {0L, 120L, 400L};

    /**
     * g35：渲染代号。每次 renderPin/renderRules/renderError 都 +1，焦点梯子每一步都核对它，
     * 一旦页面被重画就立刻停手 —— 否则上一屏的梯子会在 400ms 后把焦点从**新**页面抢走。
     */
    private int renderGen;

    /** g35：首选控件（可能为空：比如 pinViews 还没建好）。每次尝试都重新取，不缓存旧对象。 */
    private interface FocusPick {
        View pick();
    }

    /** g36：「保存并返回桌面」的 id，stepper 的 ＋ 靠它实现「一直往右就跳到保存」。 */
    private int saveViewId;
    /** g36：第一个 stepper 的「−」id，保存按钮按「下」回到设置项。 */
    private int firstStepFocusId;
    /** g37：首页看板(DASH) / 规则配置页(RULES) 两种屏，BACK 与 onResume 据此导航。 */
    private static final int SCREEN_DASH = 0;
    private static final int SCREEN_RULES = 1;
    /** g43：免打扰时长选择屏。 */
    private static final int SCREEN_PAUSE = 2;
    /** g47：授权码生成/输入屏。 */
    private static final int SCREEN_OTP = 3;
    private int screen = SCREEN_DASH;

    /**
     * g35：把焦点装上去，最多试 {@link #FOCUS_RETRY_MS} 三级。
     *
     * <p>每一级都是「首选控件 requestFocus() 成功就停，失败就 {@link #focusFirst()}」；
     * 三级都失败才落 {@code PS focus giveup}，并最后试一次 {@code fallback}（页尾按钮，
     * 至少让家长还能退出去）。
     *
     * @param where    日志用的位置名（"pin" / "rules"），会拼出 {@code PS render <where> focus=}
     * @param pick     首选控件提供者，可为 null（表示直接用 focusFirst）
     * @param fallback 放弃前的最后选择，可为 null
     */
    private void requestFocusWithRetry(String where, FocusPick pick, View fallback) {
        if (root == null) {
            return;
        }
        retryFocusStep(where, pick, fallback, 0, renderGen);
    }

    private void retryFocusStep(String where, FocusPick pick, View fallback, int step, int gen) {
        if (step >= FOCUS_RETRY_MS.length || root == null) {
            return;
        }
        final Runnable attempt = () -> {
            // 页面已经被重画过：这一级作废，别去抢新页面的焦点
            if (gen != renderGen || isFinishing()) {
                return;
            }
            boolean ok = false;
            try {
                View p = pick == null ? null : pick.pick();
                ok = p != null && p.requestFocus();
                if (!ok) {
                    ok = focusFirst();
                }
            } catch (Throwable t) {
                AppCrash.record(this, "焦点重试 " + where, t);
            }
            if (step == 0) {
                // 保留 g35 早期那行日志的原文格式（文档/QA 的 grep 断言按它写的）
                Log.i(TAG, "PS render " + where + " focus=" + focusName());
            }
            if (ok) {
                Log.i(TAG, "PS focus ok where=" + where + " step=" + step + " focus=" + focusName());
                return;
            }
            Log.w(TAG, "PS focus retry where=" + where + " step=" + step + " focus=" + focusName());
            if (step + 1 < FOCUS_RETRY_MS.length) {
                retryFocusStep(where, pick, fallback, step + 1, gen);
                return;
            }
            // 三级都失败：最后退到页尾按钮，能退出去总比一动不动强
            boolean rescued = false;
            try {
                rescued = fallback != null && fallback.requestFocus();
            } catch (Throwable ignored) {
                // fallback 也可能已销毁，不影响结论
            }
            Log.w(TAG, "PS focus giveup where=" + where
                    + (rescued ? " 已退到页尾按钮" : "") + " focus=" + focusName());
        };
        if (FOCUS_RETRY_MS[step] <= 0L) {
            root.post(attempt);
        } else {
            root.postDelayed(attempt, FOCUS_RETRY_MS[step]);
        }
    }

    /**
     * g35：把焦点交给「屏幕上第一个真正可聚焦的子孙」，找不到就明确写日志。
     *
     * <p>为什么要它：{@code onResume()} 每次都重画（{@link #renderPin()} / {@link #renderRules()}），
     * 旧版只靠 {@code root.post(() -> pinViews.get(0).requestFocus())} 抢焦点 —— 一旦 post 跑在
     * 布局之前、或者那时集合还是空的，屏幕上就没有任何 View 持有焦点，遥控器按什么都没反应，
     * 家长看到的就是「第二次进去点不动」。
     *
     * @return 真的拿到了焦点返回 true
     */
    private boolean focusFirst() {
        try {
            View v = findFocusable(root);
            if (v != null) {
                return v.requestFocus();
            }
            Log.w(TAG, "PS focusFirst: 没有可聚焦子 View");
        } catch (Throwable t) {
            AppCrash.record(this, "focusFirst", t);
            Log.w(TAG, "PS focusFirst 异常：" + t.getMessage());
        }
        return false;
    }

    /** 深度优先找第一个 VISIBLE 且 focusable 的后代；root 自己不算。 */
    private View findFocusable(View v) {
        if (v == null) {
            return null;
        }
        if (v != root) {
            if (v.getVisibility() != View.VISIBLE) {
                return null;
            }
            if (v.isFocusable()) {
                return v;
            }
        }
        if (!(v instanceof ViewGroup)) {
            return null;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View found = findFocusable(g.getChildAt(i));
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** 当前焦点落在哪个类上（日志用）。没有焦点时返回 "null"，别返回空串——空串和"没打印"分不清。 */
    private String focusName() {
        try {
            View f = getCurrentFocus();
            return f == null ? "null" : f.getClass().getSimpleName();
        } catch (RuntimeException e) {
            return "err";
        }
    }

    /**
     * g35：临时回原厂桌面。用户原话：「需要添加进入正常桌面的地方」。
     *
     * <p>能做到的只有「拉起」：原厂桌面被 {@code pm disable-user} 停用后，普通 App 没有
     * {@code pm enable} 的权限，所以停用状态下这里必然 ActivityNotFoundException。
     * 失败不是异常，是预期分支 —— 用遥控器可操作的对话框把家长指到电脑上的脚本。
     */
    private void goStockHome() {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            i.setPackage(STOCK_HOME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            Log.i(TAG, "PS stock home ok pkg=" + STOCK_HOME);
            finish();
        } catch (Throwable t) {
            Log.w(TAG, "PS stock home fail pkg=" + STOCK_HOME + " reason=" + t);
            showStockHomeTip();
        }
    }

    /** 原厂桌面拉不起来时的指路对话框（遥控器可操作：创建后主动把焦点放到按钮上）。 */
    private void showStockHomeTip() {
        try {
            final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
                    .setTitle("原厂桌面已被停用")
                    .setMessage("程序没有权限把停用的桌面重新启用。\n\n"
                            + "请到电脑上双击 scripts/回原厂桌面.command；\n"
                            + "改完再双击 scripts/回答题锁桌面.command 回来。")
                    .setPositiveButton("知道了", null)
                    .create();
            d.setOnShowListener(x -> {
                try {
                    android.widget.Button b =
                            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
                    if (b != null) {
                        b.setFocusable(true);
                        b.requestFocus();
                    }
                } catch (Throwable ignored) {
                    // 焦点设不上不影响"能看见"，不再往下抛
                }
                Log.i(TAG, "PS stock home tip shown");
            });
            d.show();
        } catch (Throwable t) {
            // 对话框都弹不出来：退化成屏上一行红字，至少家长看得到
            AppCrash.record(this, "回原厂桌面提示", t);
            Log.w(TAG, "PS stock home tip fail reason=" + t);
            noteColored("原厂桌面已被停用。请到电脑上双击 scripts/回原厂桌面.command。", WARN);
        }
    }

    private int safeCount() {
        try {
            return Questions.all(this).size();
        } catch (Throwable t) {
            AppCrash.record(this, "读题库", t);
            return -1;
        }
    }

    private void buildDiag() {
        StringBuilder sb = new StringBuilder();
        sb.append("版本 ").append(versionName());
        sb.append("　口令模式 ").append(gate.pinModeName())
                .append(gate.hasFixedPin() ? "（已设）" : "（未设，用日期算法）");
        sb.append('\n').append("题库 ").append(safeCount()).append(" 题");
        sb.append("　今日 ").append(gate.todayMinutes()).append(" 分钟");
        sb.append('\n').append("开机宽限期 ").append(gate.inBootGrace() ? "内" : "已过");
        String crash = AppCrash.lastSummary();
        if (crash.isEmpty()) {
            String fromFile = AppCrash.readFile(this);
            if (!fromFile.isEmpty()) {
                int nl = fromFile.indexOf('\n');
                crash = nl > 0 ? fromFile.substring(0, nl) : fromFile;
            }
        }
        sb.append('\n').append("最近崩溃 ").append(crash.isEmpty() ? "无" : crash);
        diagText = sb.toString();
    }

    private void dumpDiag(String reason) {
        try {
            buildDiag();
            Log.i(TAG, "===== 家长设置诊断（" + reason + "）=====");
            for (String line : diagText.split("\n")) {
                Log.i(TAG, "  " + line);
            }
            Log.i(TAG, "===== 诊断结束 =====");
            noteColored("已写入日志：adb logcat -d -s " + TAG, DIM);
        } catch (Throwable t) {
            AppCrash.record(this, "写诊断日志", t);
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private String weakText() {
        try {
            org.json.JSONArray w = gate.weakPoints();
            if (w.length() == 0) {
                return "暂无";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < w.length() && i < 4; i++) {
                org.json.JSONObject o = w.optJSONObject(i);
                if (o != null) {
                    sb.append(o.optString("knowledge")).append("(错").append(o.optInt("wrong")).append(") ");
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "读取失败";
        }
    }

    /**
     * 改配置。
     *
     * g33：不再「发广播后立刻 refresh」。sendBroadcast 是异步派发，
     * 紧随其后的 refresh() 读到的必然是旧值，等于把刚写进去的值又覆盖回内存，
     * 家长会觉得"改了没生效"。这里同进程直接写同一份 prefs，同步生效。
     * 广播通道（GateCommandReceiver）继续保留给手机管理端和 ADB，不受影响。
     */
    /** g46：年级是字符串，需要一个 String 重载。 */
    private void put(String key, String value) {
        try {
            getSharedPreferences("gate_cfg", Context.MODE_PRIVATE)
                    .edit().putString(key, value).commit();
            gate.refresh();
        } catch (RuntimeException e) {
            AppCrash.record(this, "写配置 " + key, e);
        }
    }

    private void put(String key, int value) {
        try {
            getSharedPreferences("gate_cfg", Context.MODE_PRIVATE)
                    .edit().putInt(key, value).commit();
            gate.refresh();
        } catch (RuntimeException e) {
            AppCrash.record(this, "写配置 " + key, e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从后台回来时配置可能已被手机端改过，重新画一遍当前屏。
        try {
            gate.refresh();
            // g34：离开过再回来，锁定可能早就过了；别让上一轮的"已锁定"红字挂在那儿误导人。
            if (!gate.pinLocked()) {
                pinError = "";
            }
            // g34：重画之前先把倒计时节拍清干净，否则每回一次前台就多挂一条链，
            // 几条链同时 setText 同一行会跳秒，屏幕也会闪。
            ui.removeCallbacksAndMessages(null);
            pinTickOn = false;
            if (unlocked) {
                if (screen == SCREEN_RULES) renderRules();
                else renderDash();
            } else {
                renderPin();
            }
        } catch (Throwable t) {
            AppCrash.record(this, "家长设置 onResume", t);
            renderError(t);
        }
    }

    @Override
    protected void onDestroy() {
        // g34：activity 没了还留着 postDelayed 的 Runnable，下一次跑起来会往已销毁的视图 setText。
        try {
            ui.removeCallbacksAndMessages(null);
            pinTickOn = false;
            lockLine = null;
        } catch (RuntimeException ignored) {
        }
        super.onDestroy();
    }

    private interface OnSet {
        void set(int v);
    }

    /** 3.9.18：把「下一个允许时段」格式化成 HH:mm 给状态行用。 */
    private String nextAllowedText(GateState g) {
        try {
            long at = g.nextAllowedAt();
            if (at <= 0L) {
                return "—";
            }
            java.text.SimpleDateFormat f =
                    new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA);
            return f.format(new java.util.Date(at));
        } catch (RuntimeException e) {
            return "—";
        }
    }

    private void stepper(String label, int value, int min, int max, int step, OnSet on) {
        final int[] cur = {value};
        LinearLayout line = row();
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(TEXT);
        // g36：整体压缩一档。旧版 24/26 号字 + 70dp 按钮 + 10dp 行距，五个旋钮就吃掉大半屏，
        // 后面还要塞科目、授权、诊断、系统设置，家长必须一路猛按「下」。
        t.setTextSize(21);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        line.addView(t);
        TextView val = new TextView(this);
        val.setText(String.valueOf(cur[0]));
        val.setTextColor(TEXT);
        val.setTextSize(22);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setGravity(Gravity.CENTER);
        val.setLayoutParams(new LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView minus = btn("−");
        minus.setId(View.generateViewId());
        minus.setGravity(Gravity.CENTER);
        minus.setLayoutParams(new LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView plus = btn("＋");
        plus.setId(View.generateViewId());
        plus.setGravity(Gravity.CENTER);
        plus.setLayoutParams(new LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
        // g36：长按连续跳。用户原话「如果长摁的话可以连续跳，现在必须是一下一下摁」。
        mountRepeat(minus, () -> {
            cur[0] = clamp(cur[0] - step, min, max);
            val.setText(String.valueOf(cur[0]));
            on.set(cur[0]);
        });
        mountRepeat(plus, () -> {
            cur[0] = clamp(cur[0] + step, min, max);
            val.setText(String.valueOf(cur[0]));
            on.set(cur[0]);
        });
        if (firstStepFocusId == 0) {
            firstStepFocusId = minus.getId();
        }
        // g36：从「＋」按右直接跳到右上角的「保存并返回桌面」。
        if (saveViewId != 0) {
            plus.setNextFocusRightId(saveViewId);
        }
        line.addView(minus);
        line.addView(val);
        line.addView(plus);
        root.addView(line);
    }

    /** 长按开始连续跳动前的等待（毫秒）：太短会把「按一下」误判成按住。 */
    private static final long REPEAT_START_MS = 360L;
    /** 连续跳动的间隔（毫秒）。150ms 约合每秒 6~7 格，5→120 大约按 3 秒。 */
    private static final long REPEAT_STEP_MS = 150L;

    /**
     * g36：让一个按钮支持「点一下走一格、按住连续走」。
     *
     * <p>为什么自己接管 DOWN/UP 而不靠 {@code getRepeatCount()}：部分电视盒子/遥控器的长按
     * 根本不产生重复事件（repeatCount 恒为 0），只信它等于「长按没反应」。这里在 DOWN 时挂一条
     * 延时链，UP 时收尾：按住超过 {@link #REPEAT_START_MS} 就连续走，提前抬起就当一次普通点击。
     *
     * <p>必须把 DOWN 也 `return true`：否则系统会再合成一次 click，短按会跳两格。
     */
    private void mountRepeat(TextView v, Runnable step) {
        v.setFocusable(true);
        v.setClickable(true);
        // 触摸/鼠标路径：普通点击
        v.setOnClickListener(x -> step.run());
        final boolean[] held = {false};
        final Runnable[] loop = new Runnable[1];
        loop[0] = () -> {
            if (!held[0]) {
                return;
            }
            step.run();
            ui.postDelayed(loop[0], REPEAT_STEP_MS);
        };
        v.setOnKeyListener((view, code, ev) -> {
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER
                    && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                return false;
            }
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                if (!held[0]) {
                    held[0] = true;
                    ui.postDelayed(loop[0], REPEAT_START_MS);
                }
                return true;
            }
            if (ev.getAction() == KeyEvent.ACTION_UP) {
                boolean wasHeld = held[0];
                held[0] = false;
                ui.removeCallbacks(loop[0]);
                if (wasHeld) {
                    step.run();   // 短按：抬起时走一格
                }
                return true;
            }
            return false;
        });
        v.setOnFocusChangeListener((view, f) -> {
            if (!f) {
                // 焦点被移走时必须停链，否则会继续改一个已经不在手上的值
                held[0] = false;
                ui.removeCallbacks(loop[0]);
            }
            view.setBackground(paint(f ? FOCUS : CARD));
        });
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        line.setLayoutParams(lp);
        return line;
    }

    private void head(String s) {
        TextView h = new TextView(this);
        h.setText(s);
        h.setTextColor(TEXT);
        h.setTextSize(28);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(h);
    }

    private void note(String s) {
        noteColored(s, DIM);
    }

    private void noteColored(String s, int color) {
        TextView n = new TextView(this);
        n.setText(s);
        n.setTextColor(color);
        n.setTextSize(18);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(5);
        n.setLayoutParams(p);
        root.addView(n);
    }

    private TextView btn(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(TEXT);
        t.setTextSize(22);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(paint(CARD));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(5);
        t.setLayoutParams(p);
        t.setOnFocusChangeListener((v, f) -> t.setBackground(paint(f ? FOCUS : CARD)));
        return t;
    }

    private GradientDrawable paint(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(12));
        return d;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (unlocked) {
                    if (screen == SCREEN_RULES || screen == SCREEN_PAUSE || screen == SCREEN_OTP) renderDash();
                    else finish();
                } else {
                    finish();
                }
                return true;
            }
            // 遥控器数字键直接输入，不用方向键挪格子（老人机遥控器方向键很费劲）。
            // 2.5.4：数字键只**追加一位**，不再像旧版那样直接 appendPin()→判定→可能锁定。
            // 提交一律走「确认」键（或确认格上的 CENTER），这样误按数字键不会一按即锁。
            if (!unlocked) {
                int code = event.getKeyCode();
                // 3.9.14 修「电视遥控器输不了口令」：
                // ACTION_DOWN 阶段为防误触吞掉了数字格上的 CENTER，导致 View 收不到 DOWN、
                // 于是 UP 时 performClick 不触发——数字格上按确认毫无反应。而电视遥控器没有
                // 数字键，「方向键挪到数字格 + 确认」是家长输口令的唯一路径。这里在 UP 时
                // 直接按当前焦点格的 tag 自己处理：数字格=追加一位，删除格=退格；确认格无
                // tag，放行给系统 OnClick 去 submitPin（那条路径 DOWN 没被吞，能正常点击）。
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    android.view.View foc = getCurrentFocus();
                    Object tag = foc == null ? null : foc.getTag();
                    if (tag instanceof Integer) {
                        typePin((Integer) tag);
                        return true;
                    }
                    if ("del".equals(tag)) {
                        backspacePin();
                        return true;
                    }
                    // 焦点在确认格：不拦，继续往下走 super，让 OnClick 提交。
                }
                int d = PinPad.digitOf(code,
                        KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0);
                if (d >= 0) {
                    typePin(d);
                    return true;
                }
                // 数字键盘的 ENTER 也当作「确认」——有些遥控器/键盘只有它。
                if (event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    submitPin();
                    return true;
                }
                if (event.getKeyCode() == KeyEvent.KEYCODE_DEL) {
                    backspacePin();
                    return true;
                }
            }
        } else if (event.getAction() == KeyEvent.ACTION_DOWN && !unlocked) {
            // 2.5.4「误触即锁」的最后一道闸：CENTER/ENTER 只有在焦点**真的停在「确认」键上**时
            // 才交回给系统（由它的 OnClickListener 执行 submitPin）。焦点落在数字格时直接吞掉、
            // 退化成「追加这一位」——数字格上的 CENTER 是「选中这个数字」，绝不是「提交口令」。
            //
            // 为什么 ACTION_DOWN 也要拦：旧版数字格是 clickable 的普通 View，
            // 系统在 KEY_UP 时 performClick()，但只要按住不放/连点、或上游有 View 自己消费了
            // DOWN，UP 就可能不再经过我们的判定。DOWN 先拦一道，UP 时焦点仍在确认键才会放行。
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                // DOWN 只「拦」不「交」：焦点不在确认键上就吞掉，绝不在按下瞬间提交。
                // 按下判提交会踩遥控器长按/自动重复（系统会连发 ACTION_DOWN），
                // 在 PIN_FAIL_CAP=1 下连发一次就多记一次错。
                if (!isConfirmFocused()) {
                    return true;   // 吞掉：不提交、不记账、不锁
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * 2.5.4：焦点是不是停在「确认」键上。
     *
     * <p>这是 {@link #dispatchKeyEvent} 判断「这一下 CENTER 算不算提交」的唯一依据。
     * 用 {@code pinConfirm.isFocused()} 而不是自己记账：焦点可能被系统、页面重画、
     * 无障碍服务改掉，只有 View 自己最清楚。
     */
    private boolean isConfirmFocused() {
        return pinConfirm != null && pinConfirm.isFocused();
    }

    // ---- g35：练习题科目选择 ----

    /**
     * 当前生效的科目白名单（来自 GateState.subjects()）。
     *
     * <p>为什么从 GateState 读而不是直接读 prefs：{@code loadConfig()} 会先读
     * {@code gate_cfg}，最后再让 {@code files/gate.json} 覆盖层盖一遍。直接读 prefs 会和
     * 实际生效值不一致，家长会看到"我明明选了数学，出的还是英语"。
     */
    private List<String> currentSubjects() {
        List<String> out = new ArrayList<>();
        try {
            org.json.JSONArray a = gate.subjects();
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    String s = a.optString(i);
                    if (s != null && !s.trim().isEmpty()) {
                        out.add(s.trim());
                    }
                }
            }
        } catch (Throwable ignored) {
            // 读不出来就当不限，别让家长设置页整页失败
        }
        return out;
    }

    /**
     * 写科目白名单：逗号分隔字符串，与 {@code GateState.loadConfig()} 的解析格式一致。
     *
     * <p>空串的语义是"不限"——{@code subjectMatches(null/空数组)} 返回 true，
     * 所以「三个都不选」不会把题目过滤光，这是刻意保留的安全兜底。
     */
    private void toggleSubject(String sub, boolean on) {
        try {
            List<String> cur = currentSubjects();
            cur.remove(sub);
            if (on) {
                cur.add(sub);
            }
            StringBuilder sb = new StringBuilder();
            for (String one : cur) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(one);
            }
            String value = sb.toString();
            getSharedPreferences("gate_cfg", Context.MODE_PRIVATE)
                    .edit().putString("subjects", value).commit();
            gate.refresh();
            Log.i(TAG, "CFG subjects=" + (value.isEmpty() ? "(不限)" : value));
        } catch (Throwable t) {
            AppCrash.record(this, "写科目", t);
            Log.w(TAG, "CFG subjects fail reason=" + t);
        }
    }

    /**
     * 一颗科目芯片。用实心/空心圆点表示选中态，遥控器按 OK 切换。
     *
     * <p>注意布局参数必须自己设：{@link #btn(String)} 默认是 MATCH_PARENT 宽，
     * 直接塞进横向 LinearLayout 会把后面两颗挤没。
     */
    private TextView subjectChip(final String sub) {
        final TextView chip = btn(sub);
        final boolean[] on = {currentSubjects().contains(sub)};
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(150), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(12);
        lp.topMargin = 0;
        chip.setLayoutParams(lp);
        chip.setGravity(Gravity.CENTER);
        chip.setText(on[0] ? "● " + sub : "○ " + sub);
        chip.setOnClickListener(v -> {
            on[0] = !on[0];
            chip.setText(on[0] ? "● " + sub : "○ " + sub);
            toggleSubject(sub, on[0]);
        });
        return chip;
    }

    /**
     * g35：窗口拿回焦点时的最后一道兜底。
     *
     * <p>现场症状是"第二次进去点不动"：{@code onResume()} 每次重画，焦点梯子如果整体落空，
     * 屏幕上就没有任何 View 持有焦点，遥控器按什么都在空转。这里在窗口真正获得焦点后
     * 再补一次 {@link #focusFirst()}，并留下 {@code PS refocus on window focus} 证据。
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || root == null) {
            return;
        }
        try {
            if (getCurrentFocus() == null) {
                Log.i(TAG, "PS refocus on window focus");
                focusFirst();
            }
        } catch (Throwable t) {
            AppCrash.record(this, "onWindowFocusChanged 补焦点", t);
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
