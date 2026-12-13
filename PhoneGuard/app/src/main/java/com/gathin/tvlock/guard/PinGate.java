package com.gathin.tvlock.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 家长口令门禁 —— 全应用唯一的家长身份入口。
 *
 * <p><b>权威规则（docs/知识库-电视知守.md §三，与电视端同一套）：</b>
 * <ul>
 *   <li>口令 = 24 小时制「小时 + 分钟」之和，<b>把这个和的数字倒过来输入</b>
 *       （07:42 → 49 → 94；09:07 → 16 → 61；16:34 → 50 → 05；00:09 → 9 → 9）。</li>
 *   <li>屏上只显示实时 HH:mm，<b>不显示规则、不显示算式、不显示答案</b>（红线第 10 条）。</li>
 *   <li><b>没有「确定」按钮</b>：输入串完整命中口令即通过；仍是口令前缀就等下一位；
 *       一旦不可能是任何口令的前缀，立刻判错并锁定（不给孩子「多试几位」的机会）。</li>
 *   <li><b>试错只有 1 次机会</b>（PIN_FAIL_CAP = 1），输错立即锁定（红线第 12 条）。</li>
 *   <li>锁定时长 = 观看阈值分钟数（默认 10 分钟），不是 30 秒。</li>
 *   <li>时间源 TrustedClock（HTTP Date 校时），改系统时间不算数。</li>
 *   <li>不暴露「还能试几次」，锁定时只给倒计时。</li>
 * </ul>
 *
 * <p>2.2.12：去掉「自定义多位口令」，与电视端完全对齐成时间动态口令 + 0~9 数字键盘。
 * 之前手机端允许家长设 4~6 位固定口令，等于把「每分钟变一次」这条防线去掉了；
 * 现在固定口令只剩迁移残留，统一清除（见 {@link GuardState#clearLegacyPin}）。
 */
public final class PinGate {

    private static final String TAG = "PinGate";

    /** 2.7.5：口令卡当前是否真的在显示（供门禁自愈判断）。 */
    public static boolean isShowing() {
        AlertDialog d = current;
        return d != null && d.isShowing();
    }

    private PinGate() {
    }

    /** 锁定态配色（柔红，和知守的柔色系一致，不用刺眼的正红）。 */
    private static final int LOCK_BG = Color.parseColor("#FFF0F2");
    private static final int LOCK_LINE = Color.parseColor("#FFD3D9");

    /** ● 回显：只给位数，不给任何正确性反馈。 */
    private static String dots(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append('●');
        }
        return b.toString();
    }

    /**
     * 当前正在显示的口令卡。存在的唯一目的：让宿主（MainActivity）在离开页面时
     * 主动收掉它 —— 口令卡是 TYPE_APPLICATION_OVERLAY 窗口，不随 Activity 生命周期
     * 消失，家长按 Home 去用别的 App 时，这张卡会**浮在所有应用上面**。
     */
    private static AlertDialog current;

    /**
     * 2.9.18：横屏时用 ScrollView 包住口令卡内容，避免数字键被挤出屏幕。
     * 竖屏内容本来放得下，直接返回原 view，不多套一层。
     */
    private static android.view.View wrapScroll(android.content.Context ctx, android.view.View child) {
        // 2.9.22：**横屏不再套 ScrollView**。
        // 真机事故：横屏套 ScrollView 后，家长点数字键却触发了"返回"（onCancel），
        // 造成"点一个数字就回到放松眼睛、反复弹口令卡"的死循环 ——
        // ScrollView 的内容高度超过可视区，点击坐标落到了被滚动错位的"返回"按钮上。
        // 现在直接返回 box，靠 setLayout 限高 + 数字键压缩来适配横屏。
        return child;
    }

    /** 2.9.31：当前口令卡的取消回调，供外部 closeIfShowing 时复位调用方状态。 */
    private static volatile Runnable currentOnCancel;

    /**
     * 关掉当前口令卡。
     * 2.9.31：外部强制关闭（如 MainActivity 去系统设置）时也要触发 onCancel，
     * 否则调用方（如 RestOverlay 的 pinAsking）永远复位不了，之后点"家长放行"被吞。
     */
    public static void closeIfShowing() {
        AlertDialog d = current;
        Runnable cancel = currentOnCancel;
        current = null;
        currentOnCancel = null;
        if (d != null) {
            try {
                if (d.isShowing()) {
                    d.dismiss();
                }
            } catch (Throwable ignored) {
            }
        }
        if (cancel != null) {
            try {
                cancel.run();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void verify(Context ctx, Runnable onOk) {
        verify(ctx, onOk, null);
    }

    /**
     * @param onCancel 按返回键关掉口令卡之后要做什么。传 null 表示这张卡不允许退出
     *                 （纯门禁场景）。传回调则允许返回键退出，并执行该回调。
     */
    public static void verify(Context ctx, Runnable onOk, Runnable onCancel) {
        // 4.1.7：家长豁免期（免打扰）内，所有家长验证一律直接放行，不再弹 PIN。
        // 覆盖：答题页「家长免答题」、护眼「家长放行」、姿势遮挡放行、进家长端。
        // 一处拦截，全部生效——之前只做了「重进家长端免 PIN」，漏了答题/护眼，
        // 家长在免打扰期内答错/休息还是被要求输口令，这是不对的。
        if (GuardState.pausedUntil(ctx) > GuardState.now()) {
            android.util.Log.i("PinGate", "家长豁免期内，跳过口令验证直接放行");
            if (onOk != null) {
                try {
                    onOk.run();
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        // 4.x：本进程已通过任意一处家长验证 → 一律直接放行，不再弹 PIN。
        // 一处拦截覆盖所有验证点（答题页免答题、护眼放行、姿势遮挡、休息页、
        // 窗口锁、进家长端）。跳出去改权限再回来、连续进出都不再验证；
        // 只有进程被杀重启（parentVerified 归零）才恢复 PIN。安全权衡已告知用户。
        if (GuardState.isParentVerified(ctx)) {
            android.util.Log.i("PinGate", "本进程家长已验证，直接放行");
            if (onOk != null) {
                try {
                    onOk.run();
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        currentOnCancel = onCancel;      // 2.9.31：记录取消回调
        final boolean isActivity = ctx instanceof Activity;
        // 先用可信时间校一次，避免家长看到的 HH:mm 与系统时间不一致时算错。
        TrustedClock.syncAsync(ctx);

        // 口令基准锚定在打开卡片的这一刻：家长看到屏上是 21:17，就按 83 算，
        // 边看边算输到一半跨分钟也不会被判错（锚点 2 分钟后自动失效，退回实时）。
        final long pinBase = GuardState.now();

        final int pad = Ui.dp(ctx, 22);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(ctx, 20), pad, Ui.dp(ctx, 10));
        box.setBackground(Ui.round(Ui.CARD, 24, ctx));

        // ── 品牌行：左「知守」右「家长验证」 ──
        LinearLayout brandRow = new LinearLayout(ctx);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView brand = new TextView(ctx);
        brand.setText("知守儿童端");
        brand.setTextSize(12);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(Ui.PRIMARY);
        brand.setLetterSpacing(0.12f);
        brandRow.addView(brand, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView role = new TextView(ctx);
        role.setText("家长验证");
        role.setTextSize(12);
        role.setTextColor(Ui.SUB);
        brandRow.addView(role, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(brandRow);

        // ── 主面板：实时时间大字（只给时间，不给规则） ──
        LinearLayout plate = new LinearLayout(ctx);
        plate.setOrientation(LinearLayout.VERTICAL);
        plate.setGravity(Gravity.CENTER);
        plate.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 16), Ui.dp(ctx, 16), Ui.dp(ctx, 16));
        plate.setBackground(Ui.round(Ui.SOFT, 20, ctx));
        LinearLayout.LayoutParams plateLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plateLp.topMargin = Ui.dp(ctx, 14);
        box.addView(plate, plateLp);

        // 2.3.9：手机上**不显示时间**。
        // 用户原话：「家长管控那里，不需要显示那个时间，手机上就可以直接看到」——
        // 手机本身在状态栏就有时间，卡片里再放一个大时钟既占地方又像「说明书」。
        // 这里只留一个静默的输入区，口令规则不在界面上（知识库红线第 10 条不变）。
        final TextView clock = new TextView(ctx);
        clock.setVisibility(android.view.View.GONE);
        plate.addView(clock);

        final TextView plateSub = new TextView(ctx);
        plateSub.setText("输入口令");
        plateSub.setTextSize(13);
        plateSub.setTextColor(Ui.SUB);
        plateSub.setGravity(Gravity.CENTER);
        plateSub.setPadding(0, Ui.dp(ctx, 4), 0, 0);
        plate.addView(plateSub);

        // 2.4.0：口令可能 1 位也可能 2 位，所以必须回显「已经输入了几位」——
        // 否则家长按完第一位看不到任何反应，以为没点上，接着乱按就被锁。
        // 只回显 ●（位数），不给任何对错反馈。
        final TextView echo = new TextView(ctx);
        echo.setText("");
        echo.setTextSize(22);
        echo.setTypeface(Typeface.DEFAULT_BOLD);
        echo.setTextColor(Ui.INK);
        echo.setGravity(Gravity.CENTER);
        echo.setLetterSpacing(0.3f);
        echo.setMinHeight(Ui.dp(ctx, 26));
        plate.addView(echo);

        // Dialog 引用：让「返回」按钮能主动 dismiss（声明必须在使用之前）
        final AlertDialog[] dlgRef = new AlertDialog[1];

        // ── 状态行（正常时空白 / 输错 / 锁定倒计时） ──
        final TextView tip = new TextView(ctx);
        tip.setText("");
        tip.setTextSize(13);
        tip.setTextColor(Ui.SUB);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, Ui.dp(ctx, 10), 0, Ui.dp(ctx, 4));
        box.addView(tip);

        // ── 数字键盘：0~9，按下一个即校验（没有「确定」） ──
        final List<TextView> keys = new ArrayList<>();
        String[][] rows = new String[][]{
                {"1", "2", "3", "4", "5"},
                {"6", "7", "8", "9", "0"},
        };
        for (String[] row : rows) {
            LinearLayout line = new LinearLayout(ctx);
            line.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lineLp.topMargin = Ui.dp(ctx, 6);
            box.addView(line, lineLp);
            for (final String d : row) {
                TextView k = new TextView(ctx);
                k.setText(d);
                k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
                k.setTypeface(Typeface.DEFAULT_BOLD);
                k.setTextColor(Ui.INK);
                k.setGravity(Gravity.CENTER);
                k.setBackground(Ui.round(Ui.SOFT, 14, ctx));
                k.setClickable(true);
                k.setFocusable(true);
                // 2.9.30：横屏判断改用 Display.getRotation()。
                // 真机坑：MIUI 固定 wm size 恒竖屏，getDisplayMetrics().widthPixels>heightPixels
                // 在横屏时仍返回 false，导致键盘按竖屏高度(62dp)画在横屏上挤压窗口。
                // 只有 getRotation()==ROTATION_90/270 才可靠（与 QuizOverlay.isLandscape 同源）。
                boolean landNow = isLandscape(ctx);
                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(
                        0, Ui.dp(ctx, landNow ? 48 : 62), 1f);
                kLp.setMargins(Ui.dp(ctx, 4), 0, Ui.dp(ctx, 4), 0);
                line.addView(k, kLp);
                keys.add(k);
            }
        }

        // 2.4.2：给一个**始终可用**的「返回」出口。
        // 用户反馈「家长口令打错了，会卡在一个固定页面，啥也干不了」——
        // 旧版刻意不给取消按钮（怕白屏），但输错即锁后倒计时几分钟内整个界面
        // 键盘全禁用、没有任何可点的东西，家长就像被卡死。
        // 现在：返回 = 关掉这张卡 + 执行 onCancel（MainActivity 会回到中性占位页，
        // 不是白屏）。锁定状态不因此解除，下次进来仍要等倒计时，安全口径不变。
        TextView back = new TextView(ctx);
        back.setText("返回");
        back.setTextSize(13);
        back.setTextColor(Ui.SUB);
        back.setGravity(Gravity.CENTER);
        back.setPadding(0, Ui.dp(ctx, 10), 0, Ui.dp(ctx, 4));
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(v -> {
            if (onCancel != null) {
                try {
                    onCancel.run();
                } catch (Throwable ignored) {
                }
            }
            if (dlgRef[0] != null && dlgRef[0].isShowing()) {
                dlgRef[0].dismiss();
            }
        });
        box.addView(back);

        // Dialog 引用：让「返回」按钮能主动 dismiss
        // ── 构建 Dialog（无标题栏，圆角卡片自带视觉） ──
        //
        // 2.4.0 关键修复：**一律用 Application 上下文 + 悬浮窗类型**，不再把口令卡挂成
        // Activity 的子窗口。真机踩到的 bug：答题页（QuizActivity）放行后 onOk → finish()，
        // 而 dismiss() 的淡出动画还没走完，Activity 一去销毁，这个子窗口就变成了「幽灵窗口」
        // —— 卡面停在原地、时钟不再走、点哪都没反应，家长的原话正是
        // 「我输入正确的密码后没反应了」。窗口独立之后，dismiss 就是真的消失。
        final Context appCtx = ctx.getApplicationContext();
        final boolean overlay = Settings.canDrawOverlays(ctx);
        final AlertDialog.Builder builder = overlay
                ? new AlertDialog.Builder(appCtx, android.R.style.Theme_Material_Light_Dialog_Alert)
                : (isActivity ? new AlertDialog.Builder(ctx)
                              : new AlertDialog.Builder(ctx,
                                    android.R.style.Theme_Material_Light_Dialog_Alert));
        final AlertDialog dlg = builder
                .setView(wrapScroll(ctx, box))
                .setCancelable(true)
                .create();
        // 窗口类型必须在 show() 之前设好，否则 show() 会因缺少 window token 抛 BadTokenException。
        if (overlay && dlg.getWindow() != null) {
            dlg.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        }
        dlgRef[0] = dlg;
        // 2.6.7 真机修复：overlay 窗口在部分场景（休息页/答题页自身也是 overlay、
        // 或应用进程不在前台）会 show 失败且不抛异常，界面就停在占位页上，
        // 家长看到的是「知守 / 家长验证中…」永久不动（真机截图复现）。
        // 这里 show 之后显式校验，失败就退回「Activity 内建 dialog」重试一次。
        boolean shown;
        try {
            dlg.show();
            // 2.7.0：show() 刚返回时窗口可能还没完成 attach，getWindowToken() 仍为 null
            // ——这属于**时序误判**，真机上表现为「明明弹出来了却报不可见、然后自己关掉」。
            // 先看 isShowing（这个是同步的），token 校验挪到 300ms 后再做。
            shown = dlg.isShowing();
        } catch (Throwable t) {
            Log.w(TAG, "口令卡 overlay show 失败", t);
            shown = false;
        }
        if (shown) {
            final AlertDialog d0 = dlg;
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    boolean real = d0.isShowing() && d0.getWindow() != null
                            && d0.getWindow().getDecorView().getWindowToken() != null;
                    if (!real) {
                        Log.w(TAG, "口令卡 300ms 后仍不可见");
                        if (onCancel != null) {
                            onCancel.run();
                        }
                    } else {
                        Log.i(TAG, "口令卡 overlay 已正常显示");
                    }
                } catch (Throwable ignored) {
                }
            }, 300L);
        }
        if (!shown) {
            Log.w(TAG, "口令卡 overlay 不可见，退回 Activity dialog");
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {
            }
            // 注意：不能拿同一个 box 再 new 一个 AlertDialog —— View 已经挂在
            // 上一个 dialog 的窗口上，重复 setView 会抛 IllegalStateException。
            // 正确做法：告诉调用方"这次没弹出来"，让它回退到 Activity 自己的门禁。
            if (onCancel != null) {
                onCancel.run();          // 让上层恢复到一个可用界面，而不是卡住
            }
        } else {
            current = dlg;
        }
        dlg.setOnDismissListener(d -> {
            if (current == dlg) {
                current = null;
            }
        });
        // 关掉淡入淡出：动画期间 Activity 若被 finish，窗口移除会被打断 → 幽灵卡。
        dlg.setOnCancelListener(d -> {
            if (dlg.isShowing()) {
                dlg.dismiss();
            }
            if (onCancel != null) {
                onCancel.run();
            }
        });
        if (dlg.getWindow() != null) {
            dlg.getWindow().setWindowAnimations(0);
        }
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // 2.9.18：横屏时限制口令卡高度。
            // 真机事故：横屏（屏幕高 1200）下口令卡内容高达 2478，
            // 数字键被挤出屏幕外，家长填完口令后"啥也动不了"。
            // 现在按屏幕可用高度的 85% 设上限，内容超出时用 ScrollView 滚动。
            int sw = ctx.getResources().getDisplayMetrics().widthPixels;
            int sh = ctx.getResources().getDisplayMetrics().heightPixels;
            int w = (int) (sw * 0.90f);
            boolean land = sw > sh;
            int h = land ? (int) (sh * 0.85f) : ViewGroup.LayoutParams.WRAP_CONTENT;
            dlg.getWindow().setLayout(w, h);
        }

        // ── 锁定态渲染：整块转柔红 + 键盘失效 + 大字倒计时 ──
        final boolean[] locked = {GuardState.pinLockLeftMs(ctx) > 0};
        final Runnable renderLock = new Runnable() {
            @Override
            public void run() {
                long left = GuardState.pinLockLeftMs(ctx);
                if (left > 0) {
                    locked[0] = true;
                    plate.setBackground(Ui.roundStroke(LOCK_BG, LOCK_LINE, 1, 20, ctx));
                    clock.setTextColor(Ui.BAD_TXT);
                    plateSub.setTextColor(Ui.BAD_TXT);
                    tip.setTextColor(Ui.BAD_TXT);
                    tip.setTypeface(Typeface.DEFAULT_BOLD);
                    tip.setText(lockText(left));
                    echo.setTextColor(Ui.BAD_TXT);
                    for (TextView k : keys) {
                        if (k.isEnabled()) {
                            k.setEnabled(false);
                            k.setAlpha(0.35f);
                        }
                    }
                } else {
                    boolean was = locked[0];
                    locked[0] = false;
                    plate.setBackground(Ui.round(Ui.SOFT, 20, ctx));
                    clock.setTextColor(Ui.INK);
                    plateSub.setTextColor(Ui.SUB);
                    tip.setTypeface(Typeface.DEFAULT);
                    tip.setTextColor(Ui.SUB);
                    tip.setText("");
                    echo.setTextColor(Ui.INK);
                    if (was) {
                        for (TextView k : keys) {
                            if (!k.isEnabled()) {
                                k.setEnabled(true);
                                k.setAlpha(1f);
                            }
                        }
                    }
                }
            }
        };
        renderLock.run();

        // ── 提交：按位累积 ────────────────────────────────────────
        // 2.4.1 规则（去前导零后答案可能是 1 位或 2 位）：
        //   完整命中且没有更长的候选 → 立即放行
        //   完整命中但还存在更长的候选（如 1 与 18）→ 等 900ms 看还有没有下一位
        //   仍是某个候选的前缀 → 等
        //   否则立即判错（PIN_FAIL_CAP=1，一次即锁）
        final StringBuilder typed = new StringBuilder();
        final Handler ui = new Handler(Looper.getMainLooper());
        final Runnable[] pendingAccept = new Runnable[1];
        final class Submit {
            void accept() {
                typed.setLength(0);
                echo.setText("");
                GuardState.clearPinFails(ctx);
                // 4.x：PIN 验证成功 → 置位进程级信任，之后全 App 不再弹 PIN。
                GuardState.markParentVerified(ctx);
                // 先让窗口真正消失，再执行调用方的动作（可能会 finish() 当前 Activity）。
                // 顺序反过来就是那个「输对了没反应」的 bug。
                dlg.dismiss();
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    if (onOk != null) {
                        onOk.run();
                    }
                }, 60L);
            }

            void run(String digit) {
                if (GuardState.pinLockLeftMs(ctx) > 0) {
                    renderLock.run();
                    return;
                }
                if (pendingAccept[0] != null) {
                    ui.removeCallbacks(pendingAccept[0]);
                    pendingAccept[0] = null;
                }
                if (typed.length() >= 2) {
                    typed.setLength(0);
                }
                typed.append(digit);
                final String t = typed.toString();
                if (GuardState.pinExact(t, pinBase)) {
                    if (GuardState.pinHasLonger(t, pinBase)) {
                        echo.setText(dots(typed.length()));
                        Runnable r = () -> {
                            if (typed.toString().equals(t)) {
                                accept();
                            }
                        };
                        pendingAccept[0] = r;
                        ui.postDelayed(r, 900L);
                    } else {
                        accept();
                    }
                    return;
                }
                if (GuardState.pinPrefix(t, pinBase)) {
                    echo.setText(dots(typed.length()));
                    return;
                }
                typed.setLength(0);
                echo.setText("");
                GuardState.notePinFail(ctx);
                // 2.2.8：不报剩余次数、不报锁定时长。真实规则是「1 次机会」，
                // 说「还能试 N 次」= 当面把防线说破（知识库红线第 12 条）。
                Toast.makeText(ctx, "口令不对", Toast.LENGTH_SHORT).show();
                renderLock.run();
            }
        }
        final Submit submit = new Submit();
        for (final TextView k : keys) {
            k.setOnClickListener(v -> {
                if (locked[0]) {
                    renderLock.run();
                    return;
                }
                submit.run(k.getText().toString());
            });
        }

        // ── 每秒刷新时钟 + 锁定倒计时；归零自动解锁键盘 ──
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!dlg.isShowing()) {
                    return;
                }
                clock.setText(GuardState.pinClock());
                renderLock.run();
                h.postDelayed(this, 1000);
            }
        };
        h.postDelayed(tick, 1000);
    }

    /**
     * 锁定提示：给「等 X 分 Y 秒」，不给「还能试几次」。
     * 不足 1 分钟时精确到秒，家长不用猜。
     */
    private static String lockText(long leftMs) {
        long total = Math.max(0L, leftMs) / 1000L;
        long m = total / 60L;
        long s = total % 60L;
        if (m >= 1L) {
            return "口令锁定中，等 " + m + " 分 " + s + " 秒再试";
        }
        return "口令锁定中，等 " + s + " 秒再试";
    }

    /**
     * 2.9.30：横屏判定，与 {@link QuizOverlay#isLandscape} 同源。
     * MIUI 固定 wm size 恒竖屏，getDisplayMetrics().widthPixels>heightPixels
     * 在横屏下仍为 false；只有 Display.getRotation() 报 ROTATION_90/270 才可靠。
     */
    private static boolean isLandscape(Context app) {
        try {
            android.view.WindowManager wm =
                    (android.view.WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            android.view.Display d = wm == null ? null : wm.getDefaultDisplay();
            if (d != null) {
                int rot = d.getRotation();
                return rot == android.view.Surface.ROTATION_90
                        || rot == android.view.Surface.ROTATION_270;
            }
        } catch (Throwable ignored) {
        }
        try {
            return app.getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        } catch (Throwable ignored) {
        }
        return false;
    }
}
