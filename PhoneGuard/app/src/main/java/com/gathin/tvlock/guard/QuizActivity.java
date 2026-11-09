package com.gathin.tvlock.guard;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 全屏答题页（卡通浅色风格，悬浮窗失败时的兜底路径）：答对 N 道才放行。
 *
 * <p>设计取舍：
 * <ul>
 *   <li><b>答错不放行</b>：答错只提示正确答案并换一道，累计答对 N 道才 finish。
 *       这样既不会让孩子「乱点蒙对」，也不会因为一道题卡死。</li>
 *   <li><b>吞掉返回键</b>：{@link #onBackPressed()} 不 finish，只提示「答对才能继续」。
 *       孩子无法用返回/手势退出（真正防退出需要 Device Owner 的 lockTask）。</li>
 *   <li><b>答对后清零今日累计</b>：回到受管控 App 重新计时，形成「看一段 → 答题 → 再看」的循环。</li>
 * </ul>
 */
public class QuizActivity extends Activity {

    private List<QuestionBank.Q> pool;
    private int idx;
    private int correct;
    private int need;
    private TextView progressView;
    private TextView questionView;
    private final Button[] opts = new Button[4];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        need = GuardState.questionsPerRound(this);
        pool = QuestionBank.pick(Math.max(need * 2, 6));
        idx = 0;
        correct = 0;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Ui.sky(this));
        int pad = Ui.dp(this, 24);
        root.setPadding(pad, Ui.dp(this, 40), pad, pad);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        progressView = new TextView(this);
        progressView.setTextColor(Ui.SUB);
        progressView.setTextSize(16);
        progressView.setGravity(Gravity.CENTER);
        root.addView(progressView, matchWrap());

        questionView = new TextView(this);
        questionView.setTextColor(Ui.INK);
        questionView.setTextSize(30);
        questionView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        questionView.setGravity(Gravity.CENTER);
        questionView.setPadding(0, Ui.dp(this, 28), 0, Ui.dp(this, 32));
        root.addView(questionView, matchWrap());

        for (int i = 0; i < 4; i++) {
            final int which = i;
            Button b = Ui.option(this, "", null);
            b.setTextSize(22);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64));
            lp.bottomMargin = Ui.dp(this, 14);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> onPick(which));
            opts[i] = b;
            root.addView(b);
        }

        TextView hint = new TextView(this);
        hint.setText("答对 " + need + " 道才能继续使用手机");
        hint.setTextColor(Ui.SUB);
        hint.setTextSize(14);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Ui.dp(this, 16), 0, 0);
        root.addView(hint, matchWrap());

        // 家长免答题：开 PIN 门，过则直接放行本轮
        Button bypass = Ui.ghost(this, "家长免答题", v -> PinGate.verify(this, () -> {
            GuardState.releaseRound(this);
            Toast.makeText(this, "已放行，可继续使用", Toast.LENGTH_SHORT).show();
            finish();
        }));
        root.addView(bypass, matchWrap());

        setContentView(root);
        showCurrent();
    }

    private void showCurrent() {
        if (correct >= need) {
            finishOk();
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
        progressView.setText("还需答对 " + (need - correct) + " 道　·　已答对 " + correct);
        questionView.setText(q.text);
        for (int i = 0; i < 4; i++) {
            opts[i].setText(q.options[i]);
            opts[i].setEnabled(true);
            opts[i].setBackground(Ui.round(Ui.CARD, 16, this));
        }
    }

    private void onPick(int which) {
        QuestionBank.Q q = pool.get(idx);
        for (Button b : opts) {
            b.setEnabled(false);
        }
        if (which == q.answer) {
            opts[which].setBackground(Ui.round(Ui.GREEN, 16, this));
            correct++;
            idx++;
            questionView.postDelayed(this::showCurrent, 350);
        } else {
            opts[which].setBackground(Ui.round(Ui.RED, 16, this));
            opts[q.answer].setBackground(Ui.round(Ui.GREEN, 16, this));
            Toast.makeText(this, "正确答案：" + q.options[q.answer], Toast.LENGTH_SHORT).show();
            idx++;
            questionView.postDelayed(this::showCurrent, 900);
        }
    }

    private void finishOk() {
        // 与悬浮窗路径保持一致：先记一轮答题（学习进度/记录），再清轮次。
        GuardState.addHistory(this, correct, need);
        GuardState.completeRound(this);
        Toast.makeText(this, "答对啦，可以继续使用", Toast.LENGTH_SHORT).show();
        finish();
    }

    /** 吞掉返回：答对才能走。 */
    @Override
    public void onBackPressed() {
        Toast.makeText(this, "答对 " + (need - correct) + " 道才能继续", Toast.LENGTH_SHORT).show();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Ui.dp(this, v);
    }
}
