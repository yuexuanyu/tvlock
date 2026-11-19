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
    /** 2.9.69：闯关感 —— 关卡号/连击/进度宝石/星星。 */
    private int levelNo = 1;
    private boolean isBoss;
    private int combo = 0;
    private TextView levelTitle;
    private android.view.View gemView;
    private TextView comboView;
    /**
     * 2.9.69：护心。与"4题对3题才过关"规则严格对齐 ——
     * 错 1 题仍可能过关（留 1 心），错 2 题必挂（心用完），不欺骗孩子。
     */
    private int heartsLeft = 1;
    private TextView heartsView;
    private String token;
    private JSONArray questions;
    private int current;
    private int[] choices;
    /** 2.9.68：每题展示时刻，用于统计答题耗时（老师端明细）。 */
    private long questionShownAt;
    /** 2.9.69：交卷防重入，弱网连点只发一次 POST。 */
    private final java.util.concurrent.atomic.AtomicBoolean submitting =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 2.9.69：已出结果。置位后 showQuestion 不再触发提交，
     *  否则结果弹窗关掉后 current>=length 会反复 submit，把结果页卡住。 */
    private boolean finished;
    /** 本题是否已作答（防重复点击/改答案）。 */
    private boolean answeredThis;
    private int[] elapsed;
    private TextView qText;
    private TextView progressText;
    private LinearLayout optBox;
    private Button nextBtn;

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
        setTitle("闯关中");
        childId = getIntent().getIntExtra("child_id", 0);
        subject = getIntent().getStringExtra("subject");
        grade = getIntent().getStringExtra("grade");
        if (subject == null) subject = "数学";
        if (grade == null) grade = "一年级";
        practiceId = getIntent().getIntExtra("practice_id", 0);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(KidsUi.PAGE);
        // 2.9.69：平板横屏用两栏（题干左 / 选项右 2×2），手机竖屏保持单栏。
        final boolean wide = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);

        // 横屏时：左栏（关卡标题+题干），右栏（选项+按钮）
        final LinearLayout leftCol = wide ? new LinearLayout(this)
                : root;
        final LinearLayout rightCol = wide ? new LinearLayout(this)
                : root;
        if (wide) {
            leftCol.setOrientation(LinearLayout.VERTICAL);
            rightCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, wide ? 0.45f : 1f);
            llp.rightMargin = Ui.dp(this, 14);
            root.addView(leftCol, llp);
            root.addView(rightCol, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.55f));
        }
        final LinearLayout qCol = leftCol;      // 题干区
        final LinearLayout oCol = rightCol;     // 选项区

        // 2.9.69：闯关感 —— 关卡标题（第N关 / BOSS）
        levelTitle = new TextView(this);
        levelTitle.setTextSize(20);
        levelTitle.setTextColor(KidsUi.INK);
        levelTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        levelTitle.setPadding(0, 0, 0, Ui.dp(this, 4));
        qCol.addView(levelTitle);

        // 护心显示（Boss 关/普通关都显示，让孩子知道还能错几次）
        heartsView = new TextView(this);
        heartsView.setTextSize(15);
        heartsView.setTextColor(KidsUi.BAD_TXT);
        heartsView.setPadding(0, Ui.dp(this, 2), 0, 0);
        root.addView(heartsView);

        // 宝石进度（KidsUi 已有组件，之前一直没用上）
        gemView = KidsUi.gemProgress(this, 4, 0);
        qCol.addView(gemView, new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 26)));

        progressText = new TextView(this);
        progressText.setTextSize(13);
        progressText.setTextColor(KidsUi.MUTED);
        progressText.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 6));
        qCol.addView(progressText);

        // 连击提示（答对才显示）
        comboView = new TextView(this);
        comboView.setTextSize(16);
        comboView.setTextColor(KidsUi.CTA_TOP);
        comboView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        comboView.setVisibility(android.view.View.GONE);
        qCol.addView(comboView);

        qText = new TextView(this);
        qText.setTextSize(26);
        qText.setTextColor(KidsUi.INK);
        qText.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        qText.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 20));
        qCol.addView(qText);

        optBox = new LinearLayout(this);
        optBox.setOrientation(LinearLayout.VERTICAL);
        oCol.addView(optBox);

        // 2.9.69：选项和「下一题」必须视觉隔离 —— 原来紧贴在一起，
        // 孩子还没选就误点下一题。这里加一个明显的间隔 + 只读提示。
        TextView spacer = new TextView(this);
        spacer.setText("选一个答案，再点下面的按钮");
        spacer.setTextSize(13);
        spacer.setTextColor(KidsUi.MUTED);
        spacer.setGravity(android.view.Gravity.CENTER);
        spacer.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 8));
        oCol.addView(spacer);

        nextBtn = Ui.primary(this, "下一题 →", v -> next());
        nextBtn.setEnabled(false);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56));
        nlp.topMargin = Ui.dp(this, 10);
        nlp.bottomMargin = Ui.dp(this, 8);
        oCol.addView(nextBtn, nlp);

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
        Toast.makeText(this, "正在出题…", Toast.LENGTH_SHORT).show();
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
                levelNo = o.optInt("level_no", 1);
                isBoss = o.optBoolean("is_boss", false);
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
        if (finished) {
            return;                  // 已出结果，不再重绘/重复提交
        }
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
        // 2.9.69：闯关感 —— 关卡标题、宝石进度、连击
        if (levelTitle != null) {
            levelTitle.setText((isBoss ? "👾 BOSS 关 · 第 " + levelNo + " 关"
                    : "🎮 第 " + levelNo + " 关") + "  ·  " + subject);
            levelTitle.setTextColor(isBoss ? KidsUi.CTA_TOP : KidsUi.INK);
        }
        if (gemView != null && optBox != null) {
            // 用新的宝石进度替换旧的
            android.view.ViewGroup gp = (android.view.ViewGroup) gemView.getParent();
            if (gp != null) {
                gp.removeView(gemView);
                gemView = KidsUi.gemProgress(this, questions.length(), current);
                gp.addView(gemView, gp.indexOfChild(progressText),
                        new LinearLayout.LayoutParams(
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                Ui.dp(this, 26)));
            }
        }
        answeredThis = false;
        if (current == 0) {
            heartsLeft = 1;          // 每关 1 颗护心
            updateHearts();
        }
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
                if (answeredThis) {
                    return;              // 本题已作答，忽略重复点击
                }
                answeredThis = true;
                choices[current] = idx;
                nextBtn.setEnabled(true);
                nextBtn.setAlpha(1f);
                // 2.9.69：锁定所有选项（本题已作答，不能再改）
                for (int j = 0; j < optBox.getChildCount(); j++) {
                    optBox.getChildAt(j).setEnabled(false);
                    optBox.getChildAt(j).setBackground(
                            Ui.round(j == idx ? Ui.PRIMARY : Ui.SOFT, 12, this));
                }
                // **单题即时判分**：答对弹跳、答错抖动+标绿正确项
                judgeAnswer(current, idx, v);
            });
            b.setAllCaps(false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56));
            lp.bottomMargin = Ui.dp(this, 10);
            optBox.addView(b, lp);
        }
        nextBtn.setEnabled(false);
        nextBtn.setAlpha(0.45f);      // 未选答案时置灰，孩子一眼看出不能点
        nextBtn.setText(current == questions.length() - 1 ? "交卷 ✓" : "下一题 →");
    }

    /**
     * 2.9.69：单题即时判分。服务端用与交卷相同的 answer_key 判分，
     * 保证"当时说对、交卷算错"不会发生。
     */
    /** 刷新护心显示。 */
    private void updateHearts() {
        if (heartsView == null) {
            return;
        }
        if (heartsLeft > 0) {
            heartsView.setText("❤️ 护心 x" + heartsLeft + "（再错就失败）");
            heartsView.setTextColor(KidsUi.BAD_TXT);
        } else {
            heartsView.setText("💔 护心用完了");
            heartsView.setTextColor(KidsUi.MUTED);
        }
    }

    private void judgeAnswer(int index, int choice, android.view.View clicked) {
        org.json.JSONObject q = questions == null ? null : questions.optJSONObject(index);
        if (q == null || token == null || token.isEmpty()) {
            return;
        }
        final String qid = q.optString("qid", "");
        new Thread(() -> {
            boolean ok = false;
            int right = -1;
            try {
                org.json.JSONObject req = new org.json.JSONObject();
                req.put("token", token);
                req.put("qid", qid);
                req.put("choice", choice);
                String resp = ConfigSync.challengePost(this, "/api/v1/challenge/answer",
                        req.toString());
                org.json.JSONObject o = new org.json.JSONObject(resp);
                ok = o.optBoolean("correct", false);
                right = o.optInt("right", -1);
            } catch (Throwable ignored) {
            }
            final boolean okf = ok;
            final int r = right;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (okf) {
                    KidsUi.pop(clicked);
                    combo++;
                    Toast.makeText(this, "答对了！", Toast.LENGTH_SHORT).show();
                } else {
                    KidsUi.shake(clicked);
                    combo = 0;
                    // 扣一颗护心
                    heartsLeft = Math.max(0, heartsLeft - 1);
                    updateHearts();
                    if (r >= 0 && optBox != null && r < optBox.getChildCount()) {
                        optBox.getChildAt(r).setBackground(
                                Ui.round(KidsUi.OK_TXT, 12, this));
                    }
                    Toast.makeText(this, "再想想～", Toast.LENGTH_SHORT).show();
                }
                if (heartsLeft <= 0 && nextBtn != null) {
                    // 心用完：本题后直接结算，避免孩子白做
                    nextBtn.setText("结算 →");
                }
                if (comboView != null) {
                    if (combo >= 2) {
                        comboView.setText("🔥 连对 x" + combo + "！");
                        comboView.setVisibility(android.view.View.VISIBLE);
                        KidsUi.pop(comboView);
                    } else {
                        comboView.setVisibility(android.view.View.GONE);
                    }
                }
            });
        }, "judge").start();
    }

    private void next() {
        if (choices[current] < 0) {
            Toast.makeText(this, "选一个答案吧", Toast.LENGTH_SHORT).show();
            return;
        }
        // 2.9.69：记录本题耗时（毫秒），否则老师端"答题耗时"全是0
        if (elapsed != null && current < elapsed.length) {
            elapsed[current] = (int) Math.min(60000L,
                    System.currentTimeMillis() - questionShownAt);
        }
        current++;
        showQuestion();
    }

    /**
     * 2.9.69：闯关结果页 —— 带星星评级与过关动画。
     * 原来只是一个 AlertDialog 文字，孩子完全没有"过关"的感觉。
     */
    private void showResult(boolean passed, int correct, int total, int levels, int stars,
                            org.json.JSONArray expl) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(passed ? "🎉 过关！" : "差一点，再来一次！");
        title.setTextSize(26);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(passed ? KidsUi.OK_TXT : KidsUi.BAD_TXT);
        title.setGravity(android.view.Gravity.CENTER);
        box.addView(title);

        // 三颗星（点亮 stars 颗）
        android.view.View starView = KidsUi.starRow(this, stars, 3);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56));
        slp.topMargin = Ui.dp(this, 12);
        box.addView(starView, slp);

        TextView detail = new TextView(this);
        detail.setText("答对 " + correct + " / " + total
                + "\n累计闯过 " + levels + " 关");
        detail.setTextSize(15);
        detail.setTextColor(KidsUi.MUTED);
        detail.setGravity(android.view.Gravity.CENTER);
        detail.setPadding(0, Ui.dp(this, 10), 0, 0);
        box.addView(detail);

        // 2.9.69：答错题的讲解（只看错题，答对的不啰嗦）
        if (expl != null && expl.length() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < expl.length(); i++) {
                org.json.JSONObject e = expl.optJSONObject(i);
                if (e == null) {
                    continue;
                }
                int right = e.optInt("right", -1);
                int chose = e.optInt("chose", -1);
                String text = e.optString("text", "");
                if (right >= 0 && chose == right) {
                    continue;                       // 答对的不展示
                }
                if (sb.length() == 0) {
                    sb.append("📖 这几题看一下：\n");
                }
                sb.append("· ").append(text.isEmpty() ? "记住这个知识点哦" : text).append("\n");
            }
            if (sb.length() > 0) {
                TextView tips = new TextView(this);
                tips.setText(sb.toString().trim());
                tips.setTextSize(13);
                tips.setTextColor(KidsUi.MUTED);
                tips.setLineSpacing(Ui.dp(this, 3), 1f);
                tips.setPadding(0, Ui.dp(this, 12), 0, 0);
                box.addView(tips);
            }
        }

        new android.app.AlertDialog.Builder(this)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton(passed ? "继续闯关" : "再试一次", (d, w) -> {
                    if (passed) {
                        finish();
                    } else {
                        // 失败重试：重新出题（新 token）
                        finished = false;
                        submitting.set(false);
                        combo = 0;
                        startChallenge();
                    }
                })
                .setNeutralButton("看排行榜", (d, w) -> {
                    finish();
                    startActivity(new android.content.Intent(this, KidsRankActivity.class));
                })
                .show();

        // 过关时星星依次点亮（纯代码动画，尊重系统"减少动画"设置）
        if (passed && !KidsUi.reduceMotion(this)) {
            starView.setAlpha(0f);
            starView.animate().alpha(1f).setDuration(400).start();
            KidsUi.pop(title);
        }
    }

    private void submit() {
        if (!submitting.compareAndSet(false, true)) {
            return;                  // 已在交卷中，忽略重复点击
        }
        // 最后一题的耗时（点交卷时还没走 next()）
        if (elapsed != null && current < elapsed.length && questionShownAt > 0) {
            elapsed[current] = (int) Math.min(60000L,
                    System.currentTimeMillis() - questionShownAt);
        }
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
                final int stars = o.optInt("stars", 0);
                // 2.9.69：答错讲解（服务端已下发，之前客户端从没用）
                final org.json.JSONArray expl = o.optJSONArray("explanations");
                runOnUiThread(() -> {
                    finished = true;
                    submitting.set(false);
                    showResult(passed, correct, total, levels, stars, expl);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "交卷失败：" + msg,
                        Toast.LENGTH_LONG).show());
            }
        }, "challenge-submit").start();
    }
}
