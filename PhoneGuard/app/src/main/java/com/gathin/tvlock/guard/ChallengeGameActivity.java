package com.gathin.tvlock.guard;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 闯关游戏页（2.9.68）。
 *
 * <p>**关键约束**：进入本页 = 闯关进行中 —— 强制答题锁不弹、观看时长不累计，
 * 但护眼检测与休息计时照常进行（通过 {@link ChallengeGate} 精确控制）。
 * 退出本页立即恢复所有管控。
 *
 * <p>题目由服务端出题（选项洗牌、答案只在服务端），本页只显示题目、收集选择、
 * 提交后由服务端判分。客户端无法伪造成绩。
 */
public class ChallengeGameActivity extends Activity {

    private int childId;
    private String subject;
    private String grade;
    private int practiceId;
    private String token;
    private JSONArray questions;
    private int current;
    private int[] choices;
    /** 2.9.68：每题展示时刻，用于统计答题耗时（老师端明细）。 */
    private long questionShownAt;
    private int[] elapsed;
    private TextView qText;
    private TextView progressText;
    private LinearLayout optBox;
    private Button nextBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("闯关中");
        childId = getIntent().getIntExtra("child_id", 0);
        subject = getIntent().getStringExtra("subject");
        grade = getIntent().getStringExtra("grade");
        if (subject == null) subject = "数学";
        if (grade == null) grade = "一年级";
        practiceId = getIntent().getIntExtra("practice_id", 0);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);

        progressText = new TextView(this);
        progressText.setTextSize(15);
        progressText.setTextColor(Ui.SUB);
        root.addView(progressText);

        qText = new TextView(this);
        qText.setTextSize(26);
        qText.setTextColor(Ui.INK);
        qText.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        qText.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 20));
        root.addView(qText);

        optBox = new LinearLayout(this);
        optBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(optBox);

        nextBtn = Ui.primary(this, "下一题 →", v -> next());
        nextBtn.setEnabled(false);
        root.addView(nextBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52)));

        startChallenge();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 2.9.68：闯关进行中 —— 豁免强制答题锁，但护眼/休息不受影响
        ChallengeGate.onEnter();
    }

    @Override
    protected void onPause() {
        ChallengeGate.onExit();          // 离开闯关立刻恢复所有管控
        super.onPause();
    }

    private void startChallenge() {
        Toast.makeText(this, "出题ing…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                JSONObject req = new JSONObject();
                req.put("child_id", childId);
                req.put("subject", subject);
                req.put("grade", grade);
                if (practiceId > 0) req.put("practice_id", practiceId);
                String resp = ConfigSync.challengePost(this,
                        "/api/v1/challenge/start", req.toString());
                JSONObject o = new JSONObject(resp);
                token = o.optString("token", "");
                questions = o.optJSONArray("questions");
                if (token.isEmpty() || questions == null || questions.length() == 0) {
                    final String err = o.optString("error", "出题失败");
                    runOnUiThread(() -> {
                        Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                        finish();
                    });
                    return;
                }
                choices = new int[questions.length()];
                elapsed = new int[questions.length()];
                for (int i = 0; i < choices.length; i++) {
                    choices[i] = -1;
                    elapsed[i] = 0;
                }
                current = 0;
                runOnUiThread(this::showQuestion);
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> {
                    Toast.makeText(this, "出题失败：" + msg, Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        }, "challenge-start").start();
    }

    private void showQuestion() {
        if (current >= questions.length()) {
            submit();
            return;
        }
        JSONObject q = questions.optJSONObject(current);
        if (q == null) {
            current++;
            showQuestion();
            return;
        }
        questionShownAt = System.currentTimeMillis();
        progressText.setText("第 " + (current + 1) + " / " + questions.length() + " 题");
        qText.setText(q.optString("stem", ""));
        optBox.removeAllViews();
        JSONArray opts = q.optJSONArray("options");
        if (opts == null) {
            return;
        }
        for (int i = 0; i < opts.length(); i++) {
            final int idx = i;
            Button b = Ui.primary(this, opts.optString(i), v -> {
                choices[current] = idx;
                nextBtn.setEnabled(true);
                for (int j = 0; j < optBox.getChildCount(); j++) {
                    optBox.getChildAt(j).setBackground(
                            Ui.round(j == idx ? Ui.PRIMARY : Ui.SOFT, 12, this));
                }
            });
            b.setAllCaps(false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56));
            lp.bottomMargin = Ui.dp(this, 10);
            optBox.addView(b, lp);
        }
        nextBtn.setEnabled(false);
        nextBtn.setText(current == questions.length() - 1 ? "交卷 ✓" : "下一题 →");
    }

    private void next() {
        if (choices[current] < 0) {
            Toast.makeText(this, "选一个答案吧", Toast.LENGTH_SHORT).show();
            return;
        }
        current++;
        showQuestion();
    }

    private void submit() {
        nextBtn.setEnabled(false);
        Toast.makeText(this, "判分中…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                JSONObject req = new JSONObject();
                req.put("token", token);
                JSONArray ans = new JSONArray();
                for (int i = 0; i < questions.length(); i++) {
                    JSONObject a = new JSONObject();
                    a.put("qid", questions.optJSONObject(i).optString("qid"));
                    a.put("choice", choices[i]);
                    ans.put(a);
                }
                req.put("answers", ans);
                JSONArray el = new JSONArray();
                for (int i = 0; i < elapsed.length; i++) {
                    el.put(elapsed[i]);
                }
                req.put("elapsed", el);
                String resp = ConfigSync.challengePost(this,
                        "/api/v1/challenge/submit", req.toString());
                JSONObject o = new JSONObject(resp);
                final int correct = o.optInt("correct", 0);
                final int total = o.optInt("total", 0);
                final boolean passed = o.optBoolean("passed", false);
                final int levels = o.optInt("levels", 0);
                runOnUiThread(() -> {
                    String msg = (passed ? "🎉 闯关成功！" : "继续加油！")
                            + "\n答对 " + correct + "/" + total
                            + " · 累计闯过 " + levels + " 关";
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("闯关结果")
                            .setMessage(msg)
                            .setPositiveButton("好", (d, w) -> finish())
                            .setNeutralButton("看排行榜", (d, w) -> {
                                finish();
                                startActivity(new android.content.Intent(
                                        this, KidsRankActivity.class));
                            })
                            .show();
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "交卷失败：" + msg,
                        Toast.LENGTH_LONG).show());
            }
        }, "challenge-submit").start();
    }
}
