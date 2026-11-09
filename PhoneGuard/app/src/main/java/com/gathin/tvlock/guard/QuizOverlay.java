package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 用**悬浮窗**画的全屏答题页（卡通浅色风格）。
 *
 * <h3>为什么不用 Activity</h3>
 * 实测（小米 Android 16 / MIUI）：从后台 {@code startActivity(QuizActivity)} 不抛异常，
 * 日志也打了 "quiz shown"，但**界面根本不出现** —— MIUI 的
 * {@code checkDeviceGuardStartActivityPermission} 把后台启动拦掉了。改用
 * {@code TYPE_APPLICATION_OVERLAY} 直接 addView：悬浮窗本来就能盖在任何 App 上，
 * 不经过 Activity 启动流程，也就绕开了 BAL 限制。
 */
public final class QuizOverlay {

    private QuizOverlay() {
    }

    private static WindowManager wm;
    private static View root;
    private static List<QuestionBank.Q> pool;
    private static int idx;
    private static int correct;
    private static int need;
    private static final Handler UI = new Handler(Looper.getMainLooper());

    public static boolean isShowing() {
        return root != null;
    }

    /** 显示答题页；已有则忽略。返回是否成功显示。 */
    public static boolean show(Context ctx) {
        return show(ctx, 0);
    }

    /**
     * 同上，但可以指定本轮要答对几题。
     *
     * @param overrideNeed &gt; 0 时用它（游戏时长结算出的欠题数），否则用家长设的常规题量
     */
    public static boolean show(Context ctx, int overrideNeed) {
        if (root != null) {
            return true;
        }
        final Context app = ctx.getApplicationContext();
        try {
            wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                return false;
            }
            need = overrideNeed > 0 ? overrideNeed : GuardState.questionsPerRound(app);
            pool = QuestionBank.pick(Math.max(need * 2, 6));
            idx = 0;
            correct = 0;

            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            boolean land = dm.widthPixels > dm.heightPixels;
            int padH = Ui.dp(app, 24);
            int qSize = land ? 24 : 30;
            int btnText = land ? 18 : 22;
            int btnGap = Ui.dp(app, 10);

            LinearLayout box = new LinearLayout(app);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(Ui.sky(app));
            box.setPadding(padH, Ui.dp(app, land ? 14 : 56), padH, Ui.dp(app, 18));
            box.setGravity(Gravity.CENTER);
            box.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView progress = new TextView(app);
            progress.setTextColor(Ui.SUB);
            progress.setTextSize(16);
            progress.setGravity(Gravity.CENTER);
            box.addView(progress, matchWrap());

            TextView question = new TextView(app);
            question.setTextColor(Ui.INK);
            question.setTextSize(qSize);
            question.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            question.setMaxLines(3);
            question.setEllipsize(android.text.TextUtils.TruncateAt.END);
            question.setGravity(Gravity.CENTER);
            question.setPadding(0, Ui.dp(app, land ? 10 : 28), 0, Ui.dp(app, land ? 12 : 32));
            box.addView(question, matchWrap());

            // 选项区吃掉剩余高度，4 个按钮各占 1/4，屏幕再矮也压得进去
            LinearLayout optsBox = new LinearLayout(app);
            optsBox.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams optsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            optsBox.setLayoutParams(optsLp);
            box.addView(optsBox);

            Button[] opts = new Button[4];
            for (int i = 0; i < 4; i++) {
                Button b = Ui.option(app, "", null);
                b.setTextSize(btnText);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                lp.bottomMargin = btnGap;
                b.setLayoutParams(lp);
                final int which = i;
                b.setOnClickListener(v -> onPick(app, which, opts, question, progress));
                opts[i] = b;
                optsBox.addView(b);
            }

            TextView hint = new TextView(app);
            hint.setText("答对 " + need + " 道才能继续使用手机");
            hint.setTextColor(Ui.SUB);
            hint.setTextSize(14);
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(0, Ui.dp(app, 16), 0, 0);
            box.addView(hint, matchWrap());

            // 家长免答题：开 PIN 门，过则直接放行本轮
            Button bypass = Ui.ghost(app, "家长免答题", v -> PinGate.verify(app, () -> {
                GuardState.releaseRound(app);
                hide();
                Toast.makeText(app, "已放行，可继续使用", Toast.LENGTH_SHORT).show();
            }));
            box.addView(bypass, matchWrap());

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;

            // 内容再高也不裁：套 ScrollView，放得下时靠 fillViewport 居中
            ScrollView sv = new ScrollView(app);
            sv.setFillViewport(true);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(box, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            wm.addView(sv, lp);
            root = sv;
            render(app, question, progress, opts);
            android.util.Log.i("Guard", "overlay shown");
            return true;
        } catch (Throwable t) {
            android.util.Log.w("Guard", "overlay addView failed", t);
            root = null;
            return false;
        }
    }

    private static void render(Context app, TextView question, TextView progress, Button[] opts) {
        if (correct >= need) {
            finishOk(app);
            return;
        }
        if (pool == null || pool.isEmpty()) {
            pool = QuestionBank.pick(6);
            idx = 0;
        }
        if (idx >= pool.size()) {
            pool = QuestionBank.pick(Math.max(need * 2, 6));
            idx = 0;
        }
        QuestionBank.Q q = pool.get(idx);
        progress.setText("还需答对 " + (need - correct) + " 道　·　已答对 " + correct);
        question.setText(q.text);
        for (int i = 0; i < 4; i++) {
            opts[i].setText(q.options[i]);
            opts[i].setEnabled(true);
            opts[i].setBackground(Ui.round(Ui.CARD, 16, app));
        }
    }

    private static void onPick(Context app, int which, Button[] opts, TextView question,
                               TextView progress) {
        QuestionBank.Q q = pool.get(idx);
        for (Button b : opts) {
            b.setEnabled(false);
        }
        if (which == q.answer) {
            opts[which].setBackground(Ui.round(Ui.GREEN, 16, app));
            correct++;
            idx++;
            UI.postDelayed(() -> render(app, question, progress, opts), 350);
        } else {
            opts[which].setBackground(Ui.round(Ui.RED, 16, app));
            opts[q.answer].setBackground(Ui.round(Ui.GREEN, 16, app));
            Toast.makeText(app, "正确答案：" + q.options[q.answer], Toast.LENGTH_SHORT).show();
            idx++;
            UI.postDelayed(() -> render(app, question, progress, opts), 900);
        }
    }

    private static void finishOk(Context app) {
        GuardState.addHistory(app, correct, need);
        GuardState.completeRound(app);
        Toast.makeText(app, "答对啦，可以继续使用", Toast.LENGTH_SHORT).show();
        hide();
    }

    public static void hide() {
        if (root == null) {
            return;
        }
        try {
            wm.removeView(root);
        } catch (Throwable ignored) {
        }
        root = null;
        pool = null;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
