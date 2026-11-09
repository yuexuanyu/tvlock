package com.gathin.tvlock.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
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
 * <p><b>权威规则（docs/知识库-电视答题锁.md §三，与电视端同一套）：</b>
 * <ul>
 *   <li>口令 = 24 小时制「小时 + 分钟」之和的个位（16:34 → 0，09:07 → 6）。</li>
 *   <li>屏上只显示实时 HH:mm，<b>不显示规则、不显示算式、不显示答案</b>（红线第 10 条）。</li>
 *   <li><b>只认 1 位数字，按下一个数字键立即校验</b>——没有「确定」按钮，
 *       孩子点一下就等于用掉唯一一次机会。</li>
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

    private PinGate() {
    }

    /** 锁定态配色（柔红，和答题锁的柔色系一致，不用刺眼的正红）。 */
    private static final int LOCK_BG = Color.parseColor("#FFF0F2");
    private static final int LOCK_LINE = Color.parseColor("#FFD3D9");

    public static void verify(Context ctx, Runnable onOk) {
        final boolean isActivity = ctx instanceof Activity;
        // 先用可信时间校一次，避免家长看到的 HH:mm 与系统时间不一致时算错。
        TrustedClock.syncAsync(ctx);

        final int pad = Ui.dp(ctx, 22);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(ctx, 20), pad, Ui.dp(ctx, 10));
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

        final TextView clock = new TextView(ctx);
        clock.setGravity(Gravity.CENTER);
        clock.setTypeface(Typeface.DEFAULT_BOLD);
        clock.setTextColor(Ui.INK);
        clock.setText(GuardState.pinClock());
        clock.setTextSize(56);
        clock.setLetterSpacing(0.04f);
        plate.addView(clock);

        final TextView plateSub = new TextView(ctx);
        plateSub.setText("输入一位数字");
        plateSub.setTextSize(13);
        plateSub.setTextColor(Ui.SUB);
        plateSub.setGravity(Gravity.CENTER);
        plateSub.setPadding(0, Ui.dp(ctx, 4), 0, 0);
        plate.addView(plateSub);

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
                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(
                        0, Ui.dp(ctx, 62), 1f);
                kLp.setMargins(Ui.dp(ctx, 4), 0, Ui.dp(ctx, 4), 0);
                line.addView(k, kLp);
                keys.add(k);
            }
        }

        // ── 取消：文字按钮，靠右，弱化 ──
        TextView cancel = new TextView(ctx);
        cancel.setText("取消");
        cancel.setTextSize(14);
        cancel.setTextColor(Ui.SUB);
        cancel.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        cancel.setPadding(0, Ui.dp(ctx, 14), Ui.dp(ctx, 4), Ui.dp(ctx, 6));
        box.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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

        // ── 提交：按下的那一位就是全部输入，点一次即判定 ──
        final class Submit {
            void run(String digit) {
                if (GuardState.pinLockLeftMs(ctx) > 0) {
                    renderLock.run();
                    return;
                }
                if (GuardState.checkPin(ctx, digit)) {
                    GuardState.clearPinFails(ctx);
                    dlg.dismiss();
                    if (onOk != null) {
                        onOk.run();
                    }
                } else {
                    GuardState.notePinFail(ctx);
                    // 2.2.8：不报剩余次数、不报锁定时长。真实规则是「1 次机会」，
                    // 说「还能试 N 次」= 当面把防线说破（知识库红线第 12 条）。
                    Toast.makeText(ctx, "口令不对", Toast.LENGTH_SHORT).show();
                    renderLock.run();
                }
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
}
