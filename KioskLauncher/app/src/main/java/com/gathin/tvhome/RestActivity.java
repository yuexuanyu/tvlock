package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * RestActivity —— 用眼休息（对外叫"用眼时长管理与休息提醒"，不叫护眼、不承诺防近视）。
 *
 * 三段式，按 20-20-20 的思路设计：
 *   ① 转场（10 秒）：画面变暗 + 大字"到时间啦，先站起来"，作用是打断刚才的剧情
 *   ② 引导：放预生成语音，屏幕上跟着节拍显示"数到二十"
 *   ③ 远眺倒计时：只显示剩余时间和"往窗外看"，结束要他自己按确定
 *
 * 刻意不放"放松动画"陪看：那等于换个东西继续盯着屏幕，休息就不成立了。
 *
 * g32 修复：totalMs 原来写成 Math.max(60L, restMinutes) * 60_000 —— rest_minutes
 * 是"分钟"，结果被硬抬成至少 60 分钟；BACK 又被吞掉，孩子被锁在休息页一小时，
 * 视频 App 看着就像"闪退"。另外三段计时器只存了第三段，页面被销毁后前两段
 * 还在回调已死的 Activity。
 */
public class RestActivity extends Activity {

    /** 闸门靠它判断要不要重复拉起休息页。 */
    public static volatile boolean alive;

    /**
     * g36：休息正在进行中（还没做完、也没被家长放行）。
     *
     * <p>和 {@link #alive} 的区别只有一个字：**时机**。{@code alive} 在 {@code onPause()}
     * 就置 false，而 {@code onPause()} 正是「Home 键已经生效、桌面已经在前面」的那一刻；
     * 用 {@code alive} 去拦 Home 键会晚一步。{@code blocking} 一直为真，直到休息真正结束
     * （{@link #showDone()} 的确定）、家长放行、或页面销毁。
     *
     * <p>跨进程不需要（无障碍服务与 Activity 同进程），volatile 只是给读侧一个可见性保证。
     */
    public static volatile boolean blocking;

    // 2.0.0：颜色统一走 Design 令牌（值与原 Color.rgb 完全一致，零视觉变更）。
    private static final int BG = Design.REST_BG;
    private static final int TEXT = Design.REST_TEXT;
    private static final int DIM = Design.REST_DIM;
    private static final int KEY_BG = Design.REST_KEY;
    private static final int KEY_FOCUS = Design.FOCUS;
    /** ① + ② 固定 34 秒，③ 是总时长扣掉这段。 */
    private static final long INTRO_MS = 34_000L;
    /** 口令框弹起后的去抖窗口：窗口内的首个按键不计入校验，防止误触即锁。 */
    private static final long DEBOUNCE_MS = 400L;

    private LinearLayout root;
    private TextView big;
    private TextView small;
    /** g36：常驻底部的「家长放行（输入口令）」，各阶段都在，随时能点。 */
    private TextView parentBtn;
    private MediaPlayer player;
    private final List<CountDownTimer> timers = new ArrayList<>();
    private int phase;
    private long totalMs;
    private boolean restDone;
    /** 2.2.12：本页是「今天的时间用完了」而不是用眼休息（同一套布局与口令流程，两种语义）。 */
    public static final String EXTRA_DAYOVER = "dayover";
    /** 3.9.16：本页是「滚动窗口看满了」——第三种语义，家长放行 = 临时放行 10 分钟。 */
    public static final String EXTRA_WINDOW_LOCK = "window_lock";
    /** 3.9.18：本页是「不在家长允许的时段里」——第四种语义，家长放行 = 临时放行 30 分钟。 */
    public static final String EXTRA_SCHEDULE_LOCK = "schedule_lock";
    private boolean dayOver;
    private boolean windowLock;
    private boolean scheduleLock;
    /** 口令框刚弹起的 400ms 内吞掉首个按键：孩子/遥控器误触一个数字不该直接锁死。 */
    private long pinFirstIgnoreUntil = 0L;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        alive = true;
        // g36：先立 blocking 再干活。Home 键拦截（HomeKeyService）读的就是它，
        // 晚一行设置就有一段窗口是「休息页已经在画、Home 键还能跑」。
        blocking = true;
        GateState gate = GateState.get(this);
        gate.refresh();
        dayOver = getIntent().getBooleanExtra(EXTRA_DAYOVER, false);
        windowLock = getIntent().getBooleanExtra(EXTRA_WINDOW_LOCK, false);
        scheduleLock = getIntent().getBooleanExtra(EXTRA_SCHEDULE_LOCK, false);
        if (!dayOver && !windowLock && !scheduleLock && !gate.restDue()) {
            // 休息时长设成 0 / 休息周期设成 0 都表示关掉：别弹一个做不完的休息页。
            gate.releaseRest();
            blocking = false;
            finish();
            return;
        }
        // restMinutes 的单位是分钟；下限 1 分钟（③④ 段共 34 秒，不能出现负倒计时）。
        totalMs = (dayOver || windowLock || scheduleLock) ? 0L
                : Math.max(60_000L, (long) gate.restMinutes() * 60_000L);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Design.round(this, BG, 16));
        // 2.3.3 适配：56dp 是为 1080p 定的；720p / 小屏电视上四周各 56dp 会把
        // 「休息好了 / 家长放行」两个按钮挤到屏幕外。按真实宽高的较小维度取 4%。
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int pad = Math.max(dp(20), Math.min(dp(56),
                (int) (Math.min(dm.widthPixels, dm.heightPixels) * 0.04f)));
        root.setPadding(pad, pad, pad, pad);
        setContentView(root);
        // g40：半透明窗口下不再改系统 insets（HIDE_NAVIGATION/IMMERSIVE 会触发底层仍可见窗口
        // 的 SurfaceView 重建，反而把播放器重初始化）；主题的 windowFullscreen 已隐藏状态栏。
        // 休息页最多挂 10 分钟，加 KEEP_SCREEN_ON 防止屏保/息屏把底层视频压到 onStop。
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        big = new TextView(this);
        big.setTextColor(TEXT);
        big.setTextSize(64);
        big.setTypeface(Typeface.DEFAULT_BOLD);
        big.setGravity(Gravity.CENTER);
        root.addView(big, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        small = new TextView(this);
        small.setTextColor(DIM);
        small.setTextSize(28);
        small.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(24);
        root.addView(small, sp);

        if (!dayOver && !windowLock && !scheduleLock) {
            playGuide();
        }
        // g36：常驻底部的「家长放行（输入口令）」。
        // 用户原话：「休息眼睛的界面有家长放行按钮 点击输入口令可以继续看」——
        // 所以它必须从第 ① 段就存在，而不是等到倒计时结束才出现；权限上也不该比
        // 「做完休息」苛刻：家长当场就有权把这一轮取消掉。
        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        parentBtn = new TextView(this);
        parentBtn.setText("家长放行（输入口令）");
        parentBtn.setTextColor(TEXT);
        parentBtn.setTextSize(28);
        parentBtn.setGravity(Gravity.CENTER);
        parentBtn.setFocusable(true);
        parentBtn.setClickable(true);
        parentBtn.setBackground(Design.round(this, KEY_BG, 16));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = dp(18);
        parentBtn.setLayoutParams(pp);
        parentBtn.setOnFocusChangeListener(
                (v, focused) -> v.setBackground(Design.round(this, focused ? KEY_FOCUS : KEY_BG, 16)));
        parentBtn.setOnClickListener(v -> askParentPin());
        root.addView(parentBtn);
        // 休息页上唯一可聚焦的常驻控件就是它：给上焦点，遥控器一进来就能按。
        // 慢盒子上 post 可能跑在布局之前，补一次延迟重试。
        root.post(() -> {
            if (!parentBtn.requestFocus()) {
                root.postDelayed(parentBtn::requestFocus, 200L);
            }
        });
        if (dayOver) {
            // 2.2.12：日限页——大字说明「今天用完了」，不跑休息倒计时；
            // 家长放行 = 手动加 30 分钟额度（跨天自动清零），而不是取消这一轮休息。
            big.setText("今天的时间用完了");
            small.setText("明天再来吧　·　家长可以放行 30 分钟");
            parentBtn.setText("家长放行（再加 30 分钟）");
            Log.i("GateDiag", "DAYOVER page shown today=" + gate.todayWatchedMinutes()
                    + "min limit=" + gate.dailyLimitMinutes() + "min");
        } else if (windowLock) {
            // 3.9.16：滚动窗口页——说明「最近 N 小时看满 M 分钟」，家长放行 = 临时放行 10 分钟。
            big.setText("看的时间到啦");
            long recoverAt = gate.windowRecoverAt();
            long waitMin = recoverAt > 0 ? Math.max(1L, (recoverAt - System.currentTimeMillis()) / 60_000L) : 0L;
            small.setText(waitMin > 0
                    ? "约 " + waitMin + " 分钟后能看　·　家长可以临时放行 10 分钟"
                    : "家长可以临时放行 10 分钟");
            parentBtn.setText("家长放行（临时 10 分钟）");
            Log.i("GateDiag", "WINDOW page shown used=" + (gate.windowUsedMs() / 60_000L) + "min"
                    + " limit=" + gate.windowMinutes() + "min window=" + gate.windowHours() + "h"
                    + " recoverIn=" + waitMin + "min");
        } else if (scheduleLock) {
            // 3.9.18：时段锁页——说明「现在不是家长允许的时间」，家长放行 = 临时放行 30 分钟。
            big.setText("现在是休息时间");
            long nextAt = gate.nextAllowedAt();
            long waitMin = nextAt > 0
                    ? Math.max(1L, (nextAt - System.currentTimeMillis()) / 60_000L) : 0L;
            small.setText(waitMin > 0
                    ? "约 " + waitMin + " 分钟后能看　·　家长可以临时放行 30 分钟"
                    : "家长可以临时放行 30 分钟");
            parentBtn.setText("家长放行（临时 30 分钟）");
            Log.i("GateDiag", "SCHEDULE page shown day=" + gate.scheduleDayIndex()
                    + " nextIn=" + waitMin + "min");
        } else {
            startPhase1();
        }
    }

    /**
     * g39：家长放行 —— 与「进家长设置」的口令屏**完全同一套交互**。
     *
     * <p>真机 logcat（2026-11-05 17:01–17:05）证实：g38 把它做成「选数字 → 再按屏幕
     * 上的「确定」」，而 ParentSettingsActivity 是「点数字立即校验」；家长按遥控器
     * 确定键落在数字格上，只是把数字记下来、从不提交，于是「输入了今天的数字不能
     * 退出休息」。AlertDialog 的 setNegativeButton 按钮栏在电视上还抢焦点。
     *
     * <p>现在：日期口令（默认）**点一个数字立即校验** —— 今天 11/5 算出来是 7，
     * 遥控器移到 7 按确定键就放行，一步完成（2.1.4 起屏上只显示当前时间 HH:mm，不显示规则）。
     * 家长自设多位固定口令时才逐位
     * 累积 ● 并按「确定」提交。两条路径都走 GateState.pinMatches()，限流全复用。
     */
    private void askParentPin() {
        try {
            final GateState gate = GateState.get(this);
            // 3.9.17：免打扰统一放行（与手机端 4.1.7 同语义）——家长刚设了免打扰，
            // 再让他输一遍口令才能关掉眼前这一页，等于把刚给的授权又收回一次。
            if (gate.paused()) {
                Log.i("GateDiag", "REST parent release auto (paused) dayOver=" + dayOver
                        + " windowLock=" + windowLock);
                if (dayOver) {
                    gate.addDailyGrantMs(30L * 60_000L);
                } else if (windowLock) {
                    gate.tempReleaseWindow(10);
                } else if (scheduleLock) {
                    gate.tempReleaseWindow(30);
                } else {
                    gate.releaseRest();
                }
                restDone = true;
                blocking = false;
                cancelTimers();
                finish();
                return;
            }
            if (gate.pinLocked()) {
                hint("口令已锁定，请等 " + lockLeft(gate) + " 后再试");
                return;
            }
            final boolean fixed = gate.hasFixedPin();
            final StringBuilder buf = new StringBuilder();
            final List<TextView> keys = new ArrayList<>();
            final TextView echo = new TextView(this);
            echo.setTextColor(TEXT);
            echo.setTextSize(34);
            echo.setGravity(Gravity.CENTER);
            echo.setMinHeight(dp(56));
            // 2.1.4：日期口令模式下这行显示实时 24 小时制时间（不显示规则/算式/答案）；
            // 自设固定口令模式下留空给 ● 回显用，不能挂时钟。
            if (fixed) {
                echo.setText("");
            } else {
                PinClock.attach(echo);
            }
            final TextView tip = new TextView(this);
            tip.setTextColor(DIM);
            tip.setTextSize(22);
            tip.setGravity(Gravity.CENTER);
            tip.setText(fixed ? "输入自设口令后按「确定」" : "按数字键输口令，输满自动确认");

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(Design.round(this, BG, 16));
            box.setPadding(dp(24), dp(20), dp(24), dp(20));
            box.addView(echo);
            box.addView(tip);

            // 刻意不设 setNegativeButton / setPositiveButton：AlertDialog 的系统按钮栏
            // 在电视遥控器上会抢焦点（g38 实测「按了数字没反应」的第二个原因）。
            final AlertDialog dialog = new AlertDialog.Builder(this)
                    .setTitle("家长放行")
                    .setView(box)
                    .create();

            final TextView[] firstKey = new TextView[1];
            String[][] layout = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}};
            for (String[] rowKeys : layout) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rp.topMargin = dp(10);
                row.setLayoutParams(rp);
                for (String key : rowKeys) {
                    final int digit = Integer.parseInt(key);
                    TextView k = padKey(key);
                    k.setId(View.generateViewId());
                    k.setOnClickListener(v -> onPinKey(gate, fixed, digit, buf, echo, tip, dialog));
                    if (firstKey[0] == null) {
                        firstKey[0] = k;
                    }
                    keys.add(k);
                    row.addView(k, new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
                box.addView(row);
            }
            LinearLayout zeroRow = new LinearLayout(this);
            zeroRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams zp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            zp.topMargin = dp(10);
            zeroRow.setLayoutParams(zp);
            zeroRow.addView(new View(this),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView zero = padKey("0");
            zero.setId(View.generateViewId());
            zero.setOnClickListener(v -> onPinKey(gate, fixed, 0, buf, echo, tip, dialog));
            keys.add(zero);
            zeroRow.addView(zero, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            zeroRow.addView(new View(this),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            box.addView(zeroRow);

            // 日期口令一个数字就够：不要「确定」「清除」，也不要 ● 密码框误导家长。
            TextView clear = null;
            TextView ok = null;
            TextView cancel = padKey("取消");
            cancel.setTextSize(24);
            cancel.setId(View.generateViewId());
            cancel.setOnClickListener(v -> dialog.dismiss());
            if (fixed) {
                clear = padKey("清除");
                clear.setTextSize(24);
                clear.setId(View.generateViewId());
                clear.setOnClickListener(v -> {
                    buf.setLength(0);
                    echo.setText("");
                });
                ok = padKey("确定");
                ok.setTextSize(24);
                ok.setId(View.generateViewId());
                ok.setOnClickListener(v -> submitPin(gate, dialog, buf.toString(), tip, echo, buf, fixed));
            }
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ap.topMargin = dp(16);
            actions.setLayoutParams(ap);
            if (clear != null) actions.addView(clear, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (ok != null) actions.addView(ok, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            actions.addView(cancel, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            box.addView(actions);

            // 显式焦点链：三行左右/上下相接，最底行接 0，0 接动作行。
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 3; c++) {
                    TextView cur = keys.get(r * 3 + c);
                    if (c > 0) {
                        cur.setNextFocusLeftId(keys.get(r * 3 + c - 1).getId());
                        keys.get(r * 3 + c - 1).setNextFocusRightId(cur.getId());
                    }
                    if (r < 2) {
                        TextView below = keys.get((r + 1) * 3 + c);
                        cur.setNextFocusDownId(below.getId());
                        below.setNextFocusUpId(cur.getId());
                    }
                }
            }
            keys.get(6).setNextFocusDownId(zero.getId());
            keys.get(7).setNextFocusDownId(zero.getId());
            keys.get(8).setNextFocusDownId(zero.getId());
            zero.setNextFocusUpId(keys.get(7).getId());
            final TextView firstAction = (clear != null) ? clear : ((ok != null) ? ok : cancel);
            zero.setNextFocusDownId(firstAction.getId());
            firstAction.setNextFocusUpId(zero.getId());

            dialog.setOnShowListener(d -> {
                Log.i("GateDiag", "REST pin dialog shown");
                // 口令框刚弹起的 400ms 内吞掉首个按键：孩子/遥控器误触一个数字不该直接锁死。
                pinFirstIgnoreUntil = SystemClock.uptimeMillis() + DEBOUNCE_MS;
                boolean okFocus = firstKey[0] != null && firstKey[0].requestFocus();
                if (!okFocus) {
                    firstAction.requestFocus();
                }
            });
            dialog.show();
        } catch (Throwable t) {
            AppCrash.record(this, "家长放行弹口令框", t);
            Log.w("GateDiag", "REST parent pin dialog fail reason=" + t);
            hint("口令框打不开，请让家长在手机上放行");
        }
    }

    /** g39：九宫格一次点击 = 一次校验（日期口令），与管理端口令屏完全一致。 */
    private void onPinKey(GateState gate, boolean fixed, int digit,
                          StringBuilder buf, TextView echo, TextView tip,
                          AlertDialog dialog) {
        // 刚弹框的窗口内，首个误触数字直接吞掉，不计入校验/失败（防止误触即锁）。
        if (SystemClock.uptimeMillis() < pinFirstIgnoreUntil) {
            Log.i("GateDiag", "REST pin key debounce ignore digit=" + digit);
            return;
        }
        if (gate.pinLocked()) {
            dialog.dismiss();
            hint("口令已锁定，请等 " + lockLeft(gate) + " 后再试");
            return;
        }
        if (fixed) {
            if (buf.length() < 8) {
                buf.append(digit);
                echo.setText(dots(buf.length()));
            }
            return;
        }
        Log.i("GateDiag", "REST pin key=" + digit + " mode=date");
        // 2.4.0：口令＝「时 + 分」之和倒过来，可能是 1 位也可能是 2 位，
        // 所以按位累积：完整命中 → 放行；仍是前缀 → 等第二位；否则立即判错锁定。
        if (buf.length() >= 2) {
            buf.setLength(0);
        }
        buf.append(digit);
        String typed = buf.toString();
        boolean exact;
        boolean prefix;
        try {
            exact = gate.pinExact(typed);
            prefix = gate.pinPrefix(typed);
        } catch (RuntimeException e) {
            AppCrash.record(this, "家长放行口令校验", e);
            exact = false;
            prefix = false;
        }
        if (exact) {
            buf.setLength(0);
            submitPin(gate, dialog, typed, tip, echo, buf, fixed);
            return;
        }
        if (prefix) {
            tip.setText(dots(buf.length()) + "　继续输入");
            return;
        }
        buf.setLength(0);
        submitPin(gate, dialog, typed, tip, echo, buf, fixed);
    }

    /** 提交一次口令：先判锁定、再校验、失败记账并报剩余次数（全部复用 GateState 的限流）。 */
    private void submitPin(GateState gate, AlertDialog dialog, String input, TextView tip,
                           TextView echo, StringBuilder buf, boolean fixed) {
        if (gate.pinLocked()) {
            dialog.dismiss();
            hint("口令已锁定，请等 " + lockLeft(gate) + " 后再试");
            return;
        }
        boolean matched = false;
        try {
            matched = gate.pinMatches(input);
        } catch (RuntimeException e) {
            AppCrash.record(this, "家长放行口令校验", e);
        }
        if (matched) {
            Log.i("GateDiag", "REST parent release ok (parent pin)");
            dialog.dismiss();
            if (dayOver) {
                // 2.2.12：日限页放行 = 加 30 分钟额度，然后直接关页回原来的片。
                gate.addDailyGrantMs(30L * 60_000L);
                Log.i("GateDiag", "DAYOVER grant +30min -> left="
                        + (gate.dailyLeftMs() / 60_000L) + "min");
                restDone = true;
                blocking = false;
                cancelTimers();
                finish();
                return;
            }
            if (scheduleLock) {
                // 3.9.18：时段锁页放行 = 临时放行 30 分钟（同样记在窗口的临时放行账上），
                // 然后关页回原来那一片。30 分钟够家长看完手头这一集，又不至于把整晚放开。
                gate.tempReleaseWindow(30);
                Log.i("GateDiag", "SCHEDULE temp release +30min");
                restDone = true;
                blocking = false;
                cancelTimers();
                finish();
                return;
            }
            if (windowLock) {
                // 3.9.16：滚动窗口页放行 = 临时放行 10 分钟，然后关页回原来的片。
                gate.tempReleaseWindow(10);
                Log.i("GateDiag", "WINDOW temp release +10min until="
                        + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                        .format(new java.util.Date(gate.windowReleaseUntil())));
                restDone = true;
                blocking = false;
                cancelTimers();
                finish();
                return;
            }
            gate.releaseRest();
            restDone = true;
            blocking = false;
            cancelTimers();
            // g44：家长验证通过后顺手选免打扰时长，选完再关页。
            PauseChooser.show(this, root, gate, this::finish);
            return;
        }
        gate.notePinFail();
        Log.i("GateDiag", "REST pin reject mode=" + (fixed ? "fixed" : "date")
                + " left=" + gate.pinFailsLeft());
        buf.setLength(0);
        // 2.1.4：失败后把时间行重新挂回实时时钟；固定口令模式仍留空给 ● 回显。
        if (fixed) {
            echo.setText("");
        } else {
            PinClock.attach(echo);
        }
        if (gate.pinLocked()) {
            // 真实规则是 PIN_FAIL_CAP=1、锁定 = watchMinutes 分钟；旧文案「连错 5 次 / 10 分钟」是错的。
            tip.setText("口令不对，已锁定 " + gate.pinLockMinutes() + " 分钟");
        } else {
            tip.setText("口令不对，还能再试 " + gate.pinFailsLeft() + " 次");
        }
    }

    /** 九宫格上的一格（TextView 而不是 Button：电视上默认 Button 的焦点态几乎看不见）。 */
    private TextView padKey(String label) {
        TextView k = new TextView(this);
        k.setText(label);
        k.setTextColor(TEXT);
        k.setTextSize(30);
        k.setGravity(Gravity.CENTER);
        k.setFocusable(true);
        k.setClickable(true);
        k.setPadding(0, dp(14), 0, dp(14));
        k.setBackground(Design.round(this, KEY_BG, 16));
        k.setOnFocusChangeListener((v, focused) -> v.setBackground(Design.round(this, focused ? KEY_FOCUS : KEY_BG, 16)));
        return k;
    }

    /** 口令回显：一位一个 ●（不显示数字，防止孩子站在旁边看着记）。 */
    private String dots(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append('●');
        }
        return sb.toString();
    }

    /** 锁定剩余时间 → "09:58"。 */
    private String lockLeft(GateState gate) {
        int s = Math.max(0, gate.pinLockSecondsLeft());
        return String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    /** 屏上一行提示（不依赖 Toast：不少电视盒子没有通知服务，Toast 根本不显示）。 */
    private void hint(String s) {
        try {
            if (small != null) {
                small.setTextColor(Design.WARN);
                small.setText(s);
            }
        } catch (RuntimeException ignored) {
            // 提示画不出来不影响放行流程本身
        }
    }

    private void playGuide() {
        try {
            android.content.res.AssetFileDescriptor fd = getAssets().openFd("rest_guide.mp3");
            player = new MediaPlayer();
            player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            fd.close();
            player.prepare();
            player.start();
        } catch (Exception missing) {
            player = null;   // 没音频也能走完，只是安静一点
        }
    }

    /** 所有段统一登记，onDestroy 时全部取消，绝不让计时器回调已销毁的 Activity。 */
    private CountDownTimer keep(CountDownTimer t) {
        timers.add(t);
        return t;
    }

    /** 页面已经结束就不再改 UI：三段计时器是异步的，销毁后回调必须哑掉。 */
    private boolean gone() {
        return isFinishing() || isDestroyed();
    }

    private void cancelTimers() {
        for (CountDownTimer t : timers) {
            t.cancel();
        }
        timers.clear();
    }

    /** ① 转场 10 秒 */
    private void startPhase1() {
        phase = 1;
        big.setText("到时间啦");
        small.setText("先站起来，离开沙发");
        keep(new CountDownTimer(10_000L, 1_000L) {
            @Override
            public void onTick(long left) {
                if (!gone()) small.setText("先站起来，离开沙发　" + (left / 1000L));
            }

            @Override
            public void onFinish() {
                if (!gone()) startPhase2();
            }
        }).start();
    }

    /** ② 引导 + 节拍：跟着数二十下 */
    private void startPhase2() {
        phase = 2;
        big.setText("走到窗边");
        keep(new CountDownTimer(24_000L, 1_000L) {
            private int n = 0;

            @Override
            public void onTick(long left) {
                if (gone()) return;
                n++;
                // g41：与新的引导音对齐——音频是 3 组「一…八」共 24 拍，屏幕也跟着数到 24。
                small.setText("看着六米以外的地方，跟着节拍数　" + n + " / 24");
            }

            @Override
            public void onFinish() {
                if (!gone()) startPhase3();
            }
        }).start();
    }

    /** ③ 远眺倒计时，结束要孩子自己按确定 */
    private void startPhase3() {
        phase = 3;
        big.setText("眼睛休息中");
        keep(new CountDownTimer(Math.max(1_000L, totalMs - INTRO_MS), 1_000L) {
            @Override
            public void onTick(long left) {
                if (gone()) return;
                long m = left / 60_000L;
                long s = (left % 60_000L) / 1000L;
                small.setText(String.format("还差 %d:%02d　别急着坐回屏幕前", m, s));
            }

            @Override
            public void onFinish() {
                if (!gone()) showDone();
            }
        }).start();
    }

    private void showDone() {
        phase = 4;
        big.setText("休息好了");
        small.setText("按确定回去看电视");
        TextView go = new TextView(this);
        go.setText("确定");
        go.setTextColor(TEXT);
        go.setTextSize(34);
        go.setGravity(Gravity.CENTER);
        go.setFocusable(true);
        go.setBackground(Design.round(this, Design.SELECTED, 16));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gp.topMargin = dp(40);
        go.setLayoutParams(gp);
        go.setOnClickListener(v -> {
            restDone = true;
            // g36：休息真的做完了 —— 解除 Home 键拦截。必须在这里解，不能等 onPause
            // （onPause 是"已经离开了"的结果，那时再解就来不及拦下这一下按键）。
            blocking = false;
            GateState.get(this).releaseRest();
            finish();
        });
        // 放在「家长放行」上方：确定是主操作，别让它被常驻按钮挤到屏外
        int at = parentBtn == null ? root.getChildCount() : root.indexOfChild(parentBtn);
        root.addView(go, at, gp);
        // 单次 post 在慢盒子上经常跑在布局之前（requestFocus 返回 false），补一次延迟重试
        root.post(() -> {
            if (!go.requestFocus()) {
                root.postDelayed(go::requestFocus, 200L);
            }
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // g44：只吞「返回 + 媒体键」。g41 无条件 return true 会让 ViewRootImpl 跳过焦点搜索，
        // 休息页的「家长放行」按钮就点不动了（用户实测「禁按键把答题界面也禁止了」）。
        // 方向键在窗口内由视图树消费，本来就不会透给下面的播放器；会漏的是 MediaSession 媒体键。
        int k = event.getKeyCode();
        if (k == KeyEvent.KEYCODE_BACK || isMediaKey(k)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** g44：媒体键会被 MediaSession 送给下面的播放器（快进/暂停），必须吞掉；
     *  方向键/确认键不能吞，否则 ViewRootImpl 跳过焦点搜索，页面就「点不动」了。 */
    private static boolean isMediaKey(int k) {
        return k == KeyEvent.KEYCODE_MEDIA_PLAY
                || k == KeyEvent.KEYCODE_MEDIA_PAUSE
                || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || k == KeyEvent.KEYCODE_MEDIA_STOP
                || k == KeyEvent.KEYCODE_MEDIA_NEXT
                || k == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || k == KeyEvent.KEYCODE_MEDIA_REWIND
                || k == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD
                || k == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD;
    }


    @Override
    protected void onPause() {
        super.onPause();
        // 暂停时计时继续跑（休息时长不该因为被短暂盖住就白算），只注销前台标志。
        alive = false;
        if (!restDone) {
            GateState.get(this).restScreenClosed();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        alive = true;
    }

    @Override
    protected void onDestroy() {
        alive = false;
        // g36：页面没了就别再拦 Home 键（正常结束/家长放行都已经置过 false，这里是兜底：
        // 进程被回收、系统强行销毁时不会留下一个永远为真的 blocking）。
        blocking = false;
        cancelTimers();
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }

    @Override
    public void finish() {
        // g37：休息结束（做完 / 家长放行）后回到孩子刚才看的应用，而不是退回我们的桌面。
        // 三处 finish() 调用（showDone 确定、家长放行、onDestroy 兜底）统一走这里。
        try {
            GateState.get(this).resumePreviousApp(this);
        } catch (Throwable ignored) {
            // 回访失败也不能阻断关页流程
        }
        super.finish();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
