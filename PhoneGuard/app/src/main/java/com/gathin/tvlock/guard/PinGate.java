package com.gathin.tvlock.guard;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 家长口令校验门（统一三处弹窗：MainActivity / RestOverlay / QuizOverlay）。
 *
 * <h3>输入即校验</h3>
 * 与电视端「点一个数字立即校验」一致 —— 去掉了「确定 / 进入」那一下多余点击：
 * <ul>
 *   <li>动态时间口令是 1 位 → 输够 1 位立即校验；</li>
 *   <li>自定义口令（4~6 位）→ 输够配置长度立即校验。</li>
 * </ul>
 * 用 {@link InputFilter.LengthFilter} 卡住输入上限，输不进多余字符。
 *
 * <h3>窗口类型</h3>
 * 若 {@code ctx} 是 {@link android.app.Activity} 用普通 {@link AlertDialog.Builder}；
 * 否则（ApplicationContext，来自 QuizOverlay / RestOverlay 的悬浮窗路径）用
 * {@code Theme_Material_Light_Dialog_Alert} 主题 + {@code TYPE_APPLICATION_OVERLAY} 窗口类型，
 * 否则部分 Android 版本会 BadTokenException（与 RestOverlay.askPin 原做法一致）。
 */
public final class PinGate {

    private PinGate() {
    }

    /**
     * 弹出家长口令校验框；校验通过后调用 {@code onOk}。
     *
     * @param ctx  若是 Activity 用普通 Builder，否则用 overlay 主题 + 窗口类型
     * @param onOk 校验通过后的回调（在 UI 线程执行）
     */
    public static void verify(Context ctx, Runnable onOk) {
        // 2.2.8：静默校时（30 分钟内不重复）。口令与锁定时长都用可信时间算，
        // 否则孩子把手机时间调成和屏上一致就能过。
        TrustedClock.syncAsync(ctx);
        boolean isActivity = ctx instanceof android.app.Activity;
        boolean custom = GuardState.hasParentPin(ctx);
        // 自定义口令：needLen = 配置长度；否则动态口令恒为 1 位
        int needLen = custom ? GuardState.parentPin(ctx).length() : 1;

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 18), Ui.dp(ctx, 24), Ui.dp(ctx, 6));

        // ── 时钟框：动态口令模式下显示，自定义口令模式隐藏 ──
        LinearLayout clockBox = new LinearLayout(ctx);
        clockBox.setOrientation(LinearLayout.VERTICAL);
        clockBox.setGravity(Gravity.CENTER);
        clockBox.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14), Ui.dp(ctx, 16), Ui.dp(ctx, 14));
        clockBox.setBackground(Ui.round(Ui.SOFT, 20, ctx));
        clockBox.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView clock = new TextView(ctx);
        clock.setText(GuardState.pinClock());
        clock.setTextSize(48);
        clock.setTypeface(Typeface.DEFAULT_BOLD);
        clock.setGravity(Gravity.CENTER);
        clock.setTextColor(Ui.INK);
        clockBox.addView(clock);

        // 2.2.8：屏上只显示时间，不印任何规则 / 算式 / 提示语。
        // 知识库红线第 10 条 —— 口令屏印着算法等于把钥匙递给孩子（2.1.4 起全部删掉）。
        // 家长忘了规则怎么办：走 MainActivity「口令规则说明」，那里只指向交付卡，不在屏上复述。
        box.addView(clockBox);

        TextView tip = new TextView(ctx);
        tip.setText(custom ? "请输入家长口令" : "输入一位数字");
        tip.setTextSize(13);
        tip.setTextColor(Ui.SUB);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, Ui.dp(ctx, 12), 0, Ui.dp(ctx, 8));
        box.addView(tip);

        final EditText input = new EditText(ctx);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setGravity(Gravity.CENTER);
        input.setTextSize(30);
        input.setSingleLine(true);
        input.setBackground(Ui.roundStroke(Ui.SOFT, Ui.SOFT_LINE, 1, 14, ctx));
        input.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12));
        // 卡住输入上限：多输不进，输够即校验
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(needLen)});
        if (custom) {
            input.setHint("家长口令（" + needLen + " 位）");
        }
        box.addView(input);

        // 自定义口令模式：不显示时钟，提示已是「请输入家长口令」
        if (custom) {
            clockBox.setVisibility(View.GONE);
        }

        // 初始化锁定态：来自当前 pin_lock_until（已处于锁定期时禁用输入 + 倒计时）
        final boolean[] locked = {GuardState.pinLockLeftMs(ctx) > 0};
        if (locked[0]) {
            tip.setText(lockText(GuardState.pinLockLeftMs(ctx)));
            tip.setTextColor(Ui.BAD_TXT);
            input.setEnabled(false);
        }

        // ── 构建 Dialog ──
        final AlertDialog.Builder builder;
        if (isActivity) {
            builder = new AlertDialog.Builder(ctx);
        } else {
            builder = new AlertDialog.Builder(ctx,
                    android.R.style.Theme_Material_Light_Dialog_Alert);
        }
        final AlertDialog dlg = builder
                .setTitle("家长验证")
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消", null)
                .create();
        // 非 Activity 路径（QuizOverlay / RestOverlay 的 ApplicationContext）必须在 show() 之前
        // 设好窗口类型，否则 show() 会因缺少 window token 抛 BadTokenException 崩溃。
        if (!isActivity && dlg.getWindow() != null) {
            dlg.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        }
        dlg.show();
        if (dlg.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Ui.SUB);
        }

        // ── 提交逻辑：校验 + 限速 ──
        final Runnable submit = new Runnable() {
            @Override
            public void run() {
                long left = GuardState.pinLockLeftMs(ctx);
                if (left > 0) {
                    Toast.makeText(ctx, "口令锁定中，稍后再试", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (GuardState.checkPin(ctx, input.getText().toString())) {
                    GuardState.clearPinFails(ctx);
                    dlg.dismiss();
                    if (onOk != null) {
                        onOk.run();
                    }
                } else {
                    GuardState.notePinFail(ctx);
                    input.setText("");
                    // 2.2.8：不报剩余次数、不报锁定时长。真实规则是「1 次机会」，
                    // 说「还能试 N 次」= 当面把防线说破（知识库红线第 12 条）。
                    Toast.makeText(ctx, "口令不对", Toast.LENGTH_SHORT).show();
                    if (GuardState.pinLockLeftMs(ctx) > 0) {
                        locked[0] = true;
                        input.setEnabled(false);
                        tip.setTextColor(Ui.BAD_TXT);
                    }
                }
            }
        };

        // ── 输入即时校验：输够位数立即校验，省掉「确定/进入」那一下 ──
        final TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (locked[0]) {
                    return;
                }
                if (s.length() >= needLen) {
                    input.removeTextChangedListener(this);
                    submit.run();
                    // 校验失败会把字段清空，弹窗还在就重新挂上 watcher 继续等下一次输够
                    if (dlg.isShowing()) {
                        input.addTextChangedListener(this);
                    }
                }
            }
        };
        input.addTextChangedListener(watcher);

        // ── 每秒刷新时钟 + 锁定倒计时；归零自动解锁输入框 ──
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!dlg.isShowing()) {
                    return;
                }
                clock.setText(GuardState.pinClock());
                long left = GuardState.pinLockLeftMs(ctx);
                if (left > 0) {
                    locked[0] = true;
                    if (input.isEnabled()) {
                        input.setEnabled(false);
                        tip.setTextColor(Ui.BAD_TXT);
                    }
                    tip.setText(lockText(left));
                } else if (locked[0]) {
                    locked[0] = false;
                    input.setEnabled(true);
                    tip.setText(custom ? "请输入家长口令" : "输入一位数字");
                    tip.setTextColor(Ui.SUB);
                }
                h.postDelayed(this, 1000);
            }
        };
        h.postDelayed(tick, 1000);
        dlg.setOnDismissListener(d -> h.removeCallbacks(tick));
    }

    /**
     * 锁定倒计时文案。
     *
     * <p>2.2.8 起锁定时长 = 观看阈值（默认 15 分钟、下限 10 分钟）。
     * 直接写「等 900 秒」家长没有体感，所以超过 1 分钟按「X 分 Y 秒」显示。
     */
    private static String lockText(long leftMs) {
        long sec = Math.max(1L, (leftMs + 999L) / 1000L);
        if (sec < 60L) {
            return "口令锁定中，等 " + sec + " 秒再试";
        }
        return "口令锁定中，等 " + (sec / 60L) + " 分 " + (sec % 60L) + " 秒再试";
    }
}
