package com.gathin.tvlock.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 家长口令门禁 —— 全应用唯一的家长身份入口。
 *
 * <p><b>权威规则（docs/知识库-电视答题锁.md §三）：</b>
 * <ul>
 *   <li>动态口令 = 24 小时制「小时 + 分钟」之和的个位（16:34 → 0，09:07 → 6）。</li>
 *   <li>屏上只显示实时 HH:mm，<b>不显示规则、不显示算式、不显示答案</b>（红线第 10 条）。</li>
 *   <li>只认 1 位数字，按下即校验；自定义口令（4~6 位）→ 输够配置长度立即校验。</li>
 *   <li><b>试错只有 1 次机会</b>（PIN_FAIL_CAP = 1），输错立即锁定（红线第 12 条）。</li>
 *   <li>锁定时长 = 观看阈值分钟数（默认 10 分钟），不是 30 秒。</li>
 *   <li>时间源 TrustedClock（HTTP Date 校时），改系统时间不算数。</li>
 *   <li>不暴露「还能试几次」，锁定时只给倒计时。</li>
 * </ul>
 *
 * <p>2.2.11 视觉重做：不再是系统默认 AlertDialog 白板，改为品牌化卡片
 * （顶部品牌行 + 时间/口令主面板 + 状态行 + 药丸输入框 + 文字取消），
 * 锁定态整块转红并给大字倒计时，输入框降透明并禁用，孩子一看就知道「现在进不去」。
 */
public final class PinGate {

    private PinGate() {
    }

    /** 锁定态配色（柔红，和答题锁的柔色系一致，不用刺眼的正红）。 */
    private static final int LOCK_BG = Color.parseColor("#FFF0F2");
    private static final int LOCK_LINE = Color.parseColor("#FFD3D9");

    public static void verify(Context ctx, Runnable onOk) {
        final boolean isActivity = ctx instanceof Activity;
        final boolean custom = GuardState.hasParentPin(ctx);
        final int needLen = custom ? GuardState.parentPin(ctx).length() : 1;
        // 先用可信时间校一次，避免家长看到的 HH:mm 与系统时间不一致时算错（2.2.8 起）。
        TrustedClock.syncAsync(ctx);

        final int pad = Ui.dp(ctx, 22);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(ctx, 20), pad, Ui.dp(ctx, 8));
        box.setBackground(Ui.round(Ui.CARD, 24, ctx));

        // ── 品牌行：左「答题锁」右「家长验证」 ──
        LinearLayout brandRow = new LinearLayout(ctx);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView brand = new TextView(ctx);
        brand.setText("答题锁");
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

        // ── 主面板：动态口令显示大字时间；自定义口令显示「家长口令」 ──
        LinearLayout plate = new LinearLayout(ctx);
        plate.setOrientation(LinearLayout.VERTICAL);
        plate.setGravity(Gravity.CENTER);
        plate.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 18), Ui.dp(ctx, 16), Ui.dp(ctx, 18));
        plate.setBackground(Ui.round(Ui.SOFT, 20, ctx));
        LinearLayout.LayoutParams plateLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plateLp.topMargin = Ui.dp(ctx, 16);
        box.addView(plate, plateLp);

        final TextView clock = new TextView(ctx);
        clock.setGravity(Gravity.CENTER);
        clock.setTypeface(Typeface.DEFAULT_BOLD);
        clock.setTextColor(Ui.INK);
        if (custom) {
            clock.setText("家长口令");
            clock.setTextSize(26);
        } else {
            clock.setText(GuardState.pinClock());
            clock.setTextSize(56);
            clock.setLetterSpacing(0.04f);
        }
        plate.addView(clock);

        final TextView plateSub = new TextView(ctx);
        plateSub.setText(custom ? "输入 " + needLen + " 位数字" : "输入一位数字");
        plateSub.setTextSize(13);
        plateSub.setTextColor(Ui.SUB);
        plateSub.setGravity(Gravity.CENTER);
        plateSub.setPadding(0, Ui.dp(ctx, 6), 0, 0);
        plate.addView(plateSub);

        // ── 状态行（正常提示 / 输错 / 锁定倒计时）──
        final TextView tip = new TextView(ctx);
        tip.setText("");
        tip.setTextSize(13);
        tip.setTextColor(Ui.SUB);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, Ui.dp(ctx, 12), 0, Ui.dp(ctx, 10));
        box.addView(tip);

        // ── 输入框：药丸形、居中大字 ——─
        final EditText input = new EditText(ctx);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setGravity(Gravity.CENTER);
        input.setTextSize(26);
        input.setSingleLine(true);
        input.setLetterSpacing(custom ? 0.35f : 0.2f);
        input.setTextColor(Ui.INK);
        input.setBackground(Ui.roundStroke(Ui.SOFT, Ui.SOFT_LINE, 1, 16, ctx));
        input.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 14), Ui.dp(ctx, 12), Ui.dp(ctx, 14));
        // 卡住输入上限：多输不进，输够即校验
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(needLen)});
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        box.addView(input, inputLp);

        // ── 取消：文字按钮，靠右，弱化 ──
        TextView cancel = new TextView(ctx);
        cancel.setText("取消");
        cancel.setTextSize(14);
        cancel.setTextColor(Ui.SUB);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, Ui.dp(ctx, 16), 0, Ui.dp(ctx, 8));
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        box.addView(cancel, cancelLp);

        // ── 构建 Dialog（无标题栏，圆角卡片自带视觉） ──
        final AlertDialog.Builder builder;
        if (isActivity) {
            builder = new AlertDialog.Builder(ctx);
        } else {
            builder = new AlertDialog.Builder(ctx,
                    android.R.style.Theme_Material_Light_Dialog_Alert);
        }
        final AlertDialog dlg = builder
                .setView(box)
                .setCancelable(false)
                .create();
        // 非 Activity 路径（QuizOverlay / RestOverlay 的 ApplicationContext）必须在 show() 之前
        // 设好窗口类型，否则 show() 会因缺少 window token 抛 BadTokenException 崩溃。
        if (!isActivity && dlg.getWindow() != null) {
            dlg.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        }
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int w = (int) (ctx.getResources().getDisplayMetrics().widthPixels * 0.90f);
            dlg.getWindow().setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        cancel.setOnClickListener(v -> dlg.dismiss());

        // ── 锁定态渲染 ──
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
                    plateSub.setText(custom ? "输入 " + needLen + " 位数字" : "输入一位数字");
                    tip.setTextColor(Ui.BAD_TXT);
                    tip.setTypeface(Typeface.DEFAULT_BOLD);
                    tip.setText(lockText(left));
                    if (input.isEnabled()) {
                        input.setEnabled(false);
                        input.setAlpha(0.35f);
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
                    if (was && !input.isEnabled()) {
                        input.setEnabled(true);
                        input.setAlpha(1f);
                    }
                }
            }
        };
        renderLock.run();

        // ── 提交逻辑：校验 + 限速 ──
        final Runnable submit = new Runnable() {
            @Override
            public void run() {
                long left = GuardState.pinLockLeftMs(ctx);
                if (left > 0) {
                    renderLock.run();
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
                    renderLock.run();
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
                if (!custom) {
                    clock.setText(GuardState.pinClock());
                }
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
}
