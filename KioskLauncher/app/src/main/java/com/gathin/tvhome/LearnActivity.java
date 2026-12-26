package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 学习模块（教-练-记闭环，离线本地）。
 *
 * <p>借鉴 DeepTutor 的「教 → 练 → 记」闭环，但**完全离线、不联网、不接任何大模型**：
 * <ul>
 *   <li>教：知识点讲解 + 例题分步动画（数据由 {@code tools/gen_learn_content.py} 离线生成进 assets）；</li>
 *   <li>练：变式练习（同知识点题 + 无动画时退化为文字讲解）；</li>
 *   <li>记：答错自动进错题本（复用 {@link GateState} 既有账本），错题可回顾重练，掌握度来自同一账本。</li>
 * </ul>
 *
 * <p>内容一律从 {@link LearnContent}（离线资产）与 {@link Questions}（题库）读，
 * 全程不发起任何网络请求，也没有模型调用。
 */
public class LearnActivity extends Activity {

    private static final int MODE_HOME = 0;
    private static final int MODE_GUIDE = 1;
    private static final int MODE_EXAMPLE = 2;
    private static final int MODE_PRACTICE = 3;
    private static final int MODE_WRONG = 4;
    private static final int MODE_MASTERY = 5;

    private LearnContent content;
    private LearnStore store;
    private GateState gate;
    private AnswerFeedback feedback;

    private int mode = MODE_HOME;
    private int prevMode = MODE_HOME;
    private LearnContent.Point point;
    private String pointId;
    private String practiceKpId;
    private List<String> practiceIds = new ArrayList<>();
    private int practiceIndex = 0;
    private int practiceBackTo = MODE_HOME;
    private boolean answered = false;

    // 例题动画。
    private MathFigureView animFigure;
    private TextView animSay;
    private TextView animPlayBtn;
    private JSONObject anim;
    private int animStep = 0;
    private int animCount = 1;
    private final Handler animHandler = new Handler(Looper.getMainLooper());
    private final Runnable animRunnable = new Runnable() {
        @Override public void run() {
            autoAnimStep();
        }
    };

    private final List<View> focusables = new ArrayList<>();
    private ScrollView scroll;
    private LinearLayout root;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        content = LearnContent.load(this);
        store = LearnStore.get(this);
        gate = GateState.get(this);
        feedback = new AnswerFeedback(this);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Design.BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(20), dp(24), dp(24));
        scroll.addView(root);
        setContentView(scroll);

        renderHome();
    }

    @Override
    public void onBackPressed() {
        if (mode != MODE_HOME) {
            gotoScreen(MODE_HOME);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        animHandler.removeCallbacks(animRunnable);
        if (feedback != null) feedback.release();
        super.onDestroy();
    }

    // ────────────────────────── 基础工具 ──────────────────────────

    private int dp(float v) { return Design.dp(this, v); }

    private Drawable paint(int color) { return Design.round(this, color, Design.R_MD); }

    /**
     * 2026-12-23 对比度修正：浅色底（SURFACE 系 / AMBER_BG / REST_BG）上必须用深色文字，
     * 深色高亮底（FOCUS / SELECTED / SUCCESS / DANGER）才用白字，否则 WCAG 对比度不足。
     */
    private static int fgOn(int bgColor) {
        if (bgColor == 0 || bgColor == Design.FOCUS || bgColor == Design.SELECTED
                || bgColor == Design.SUCCESS || bgColor == Design.DANGER
                || bgColor == Design.HUD_BG) {
            return Color.WHITE;
        }
        return Design.TEXT;
    }

    private TextView text(CharSequence s, int sizeSp, int color, int bgColor) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setPadding(dp(20), dp(14), dp(20), dp(16));
        if (bgColor != 0) {
            t.setBackground(paint(bgColor));
        }
        return t;
    }

    /** 可点击卡片：焦点时用 focusColor 高亮，点击回调。 */
    private TextView card(CharSequence label, int focusColor, final Runnable onClick) {
        TextView t = text(label, Design.T_BODY, fgOn(focusColor), focusColor);
        t.setFocusable(true);
        t.setClickable(true);
        t.setGravity(android.view.Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(64));
        t.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                int bg = hasFocus ? Design.FOCUS : focusColor;
                v.setBackground(paint(bg));
                ((TextView) v).setTextColor(fgOn(bg));
            }
        });
        t.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        id(t);
        focusables.add(t);
        return t;
    }

    private void add(View v) {
        root.addView(v);
    }

    /** 给每个焦点视图分配稳定 id，供 setNextFocus*Id 使用。 */
    private int id(View v) {
        int i = v.getId();
        if (i == View.NO_ID) i = View.generateViewId();
        return i;
    }

    private void focusUp(View cur, View prev) { cur.setNextFocusUpId(id(prev)); }
    private void focusDown(View cur, View next) { cur.setNextFocusDownId(id(next)); }
    private void focusLeft(View cur, View left) { cur.setNextFocusLeftId(id(left)); }
    private void focusRight(View cur, View right) { cur.setNextFocusRightId(id(right)); }

    /** 收集焦点顺序：上一项的 nextFocusDown、下一项的 nextFocusUp。 */
    private void finishLayout(View first) {
        for (int i = 0; i < focusables.size(); i++) {
            View cur = focusables.get(i);
            if (i > 0) focusUp(cur, focusables.get(i - 1));
            if (i + 1 < focusables.size()) focusDown(cur, focusables.get(i + 1));
        }
        final View target = first != null ? first : (focusables.isEmpty() ? null : focusables.get(0));
        root.post(() -> { if (target != null) target.requestFocus(); });
    }

    private void gotoScreen(int next) {
        animHandler.removeCallbacks(animRunnable);
        prevMode = mode;
        mode = next;
        focusables.clear();
        root.removeAllViews();
        switch (mode) {
            case MODE_HOME: renderHome(); break;
            case MODE_GUIDE: renderGuide(); break;
            case MODE_EXAMPLE: renderExample(); break;
            case MODE_PRACTICE: renderPractice(); break;
            case MODE_WRONG: renderWrong(); break;
            case MODE_MASTERY: renderMastery(); break;
        }
    }

    private void header(String title) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView back = text("← 返回", Design.T_LABEL, fgOn(Design.SURFACE_2), Design.SURFACE_2);
        back.setFocusable(true);
        back.setClickable(true);
        back.setMinWidth(dp(120));
        back.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                int bg = hasFocus ? Design.FOCUS : Design.SURFACE_2;
                v.setBackground(paint(bg));
                ((TextView) v).setTextColor(fgOn(bg));
            }
        });
        back.setOnClickListener(v -> onBack());
        id(back);
        focusables.add(back);
        TextView titleView = text(title, Design.T_TITLE, Design.TEXT, 0);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0, dp(56), 1));
        titleView.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.addView(back);
        row.addView(titleView);
        root.addView(row);
        spacer(8);  // spacer() 内部已 addView 到 root，不能再加一次
    }

    private View spacer(int hDp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp)));
        root.addView(v);
        return v;
    }

    private void onBack() {
        if (mode != MODE_HOME) gotoScreen(MODE_HOME);
        else finish();
    }

    private String statusOf(LearnContent.Point p) {
        int[] st = gate.pointStats(p.knowledgePoint);
        if (st[2] == 1) return "已掌握";
        if (st[0] >= 2) return "薄弱";
        if (store.practiced(p.id) > 0) return "练习中";
        return "未开始";
    }

    private int statusColor(LearnContent.Point p) {
        int[] st = gate.pointStats(p.knowledgePoint);
        if (st[2] == 1) return Design.SUCCESS;
        if (st[0] >= 2) return Design.DANGER;
        if (store.practiced(p.id) > 0) return Design.FOCUS;
        return Design.TEXT_DIM;
    }

    // ────────────────────────── 首页 ──────────────────────────

    private void renderHome() {
        header("学习");
        String mastered = String.valueOf(gate.masteredCount());
        String wrongN = String.valueOf(gate.wrongIds().size());
        String doneN = String.valueOf(store.totalPracticed());
        add(text("已掌握 " + mastered + " 个知识点 · 错题本 " + wrongN + " 道 · 练习 " + doneN + " 道",
                Design.T_SUB, Design.TEXT, Design.SURFACE_2));
        spacer(8);

        // 快速入口：错题本 / 掌握度。
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView wrongCard = card("错题本 " + wrongN, Design.SELECTED, () -> gotoScreen(MODE_WRONG));
        wrongCard.setLayoutParams(new LinearLayout.LayoutParams(0, dp(80), 1));
        TextView masterCard = card("掌握度", Design.SELECTED, () -> gotoScreen(MODE_MASTERY));
        masterCard.setLayoutParams(new LinearLayout.LayoutParams(0, dp(80), 1));
        focusRight(wrongCard, masterCard);
        focusLeft(masterCard, wrongCard);
        row.addView(wrongCard);
        row.addView(masterCard);
        root.addView(row);
        spacer(8);

        JSONArray weak = gate.weakPoints();
        if (weak.length() > 0) {
            StringBuilder sb = new StringBuilder("薄弱点：");
            for (int i = 0; i < Math.min(weak.length(), 6); i++) {
                JSONObject o = weak.optJSONObject(i);
                if (i > 0) sb.append("、");
                sb.append(o.optString("knowledge")).append("(").append(o.optInt("wrong")).append("次)");
            }
            add(text(sb.toString(), Design.T_LABEL, Design.TEXT, Design.AMBER_BG));
            spacer(8);
        }

        String last = store.lastPoint();
        if (!TextUtils.isEmpty(last)) {
            LearnContent.Point p = content.find(last);
            if (p != null) {
                add(card("继续学习：" + p.label(), Design.SURFACE_3, () -> openPoint(p)));
                spacer(8);
            }
        }

        String[] subjects = {"数学", "语文", "英语"};
        for (String subject : subjects) {
            List<LearnContent.Point> pts = pointsOf(subject);
            if (pts.isEmpty()) continue;
            add(text(subject + " · 共 " + pts.size() + " 个知识点", Design.T_HEAD, Design.TEXT, 0));
            spacer(6);
            for (LearnContent.Point p : pts) {
                String status = statusOf(p);
                TextView c = card(p.label() + "   （" + status + "）", Design.SURFACE, () -> openPoint(p));
                c.setBackground(paint(statusColor(p)));
                root.addView(c);
                spacer(6);
            }
            spacer(8);
        }
        if (content.points.isEmpty()) {
            add(text("暂无离线学习内容，请先运行 tools/gen_learn_content.py 生成资源。",
                    Design.T_BODY, Design.TEXT_DIM, Design.SURFACE_2));
        }
        finishLayout(null);
    }


    private List<LearnContent.Point> pointsOf(String subject) {
        List<LearnContent.Point> out = new ArrayList<>();
        for (LearnContent.Point p : content.points) {
            if (p.subject.equals(subject)) out.add(p);
        }
        return out;
    }

    private void openPoint(LearnContent.Point p) {
        point = p;
        pointId = p.id;
        store.setLastPoint(p.id);
        gotoScreen(MODE_GUIDE);
    }

    // ────────────────────────── 讲解 ──────────────────────────

    private void renderGuide() {
        if (point == null) { gotoScreen(MODE_HOME); return; }
        header(point.label());
        add(text(point.teach, Design.T_BODY, Design.TEXT, Design.SURFACE_2));
        spacer(8);
        add(card("看例题 · 分步讲解", Design.SELECTED, () -> gotoScreen(MODE_EXAMPLE)));
        spacer(6);
        add(card("开始变式练习（" + point.practice.size() + " 题）", Design.FOCUS, () -> startPractice(point, point.practice, MODE_GUIDE)));
        spacer(8);
        TextView status = text("状态：" + statusOf(point) + " · 练习 " + store.practiced(point.id) + " 题",
                Design.T_LABEL, Design.TEXT_DIM, Design.SURFACE);
        add(status);
        finishLayout(null);
    }

    // ────────────────────────── 例题 ──────────────────────────

    private void renderExample() {
        if (point == null) { gotoScreen(MODE_HOME); return; }
        header("例题 · " + point.knowledgePoint);
        LearnContent.Example ex = point.example;
        if (ex == null) { gotoScreen(MODE_GUIDE); return; }
        add(text(ex.stem, Design.T_SUB, Design.TEXT, Design.SURFACE_2));
        spacer(8);

        if (ex.hasAnim()) {
            anim = ex.anim;
            animCount = animStepCount(anim);
            animStep = 0;
            animFigure = new MathFigureView(this);
            animFigure.setAnim(anim);
            animFigure.setBackgroundColor(Color.WHITE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(190));
            lp.topMargin = dp(10);
            animFigure.setLayoutParams(lp);
            root.addView(animFigure);
            animSay = text(animSayAt(0), Design.T_BODY, Design.TEXT, Design.SURFACE_2);
            root.addView(animSay);
            spacer(8);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView prev = animButton("上一步", () -> manualAnimStep(-1));
            TextView replay = animButton("重播", () -> startAnimAuto(true));
            TextView play = animButton("播放", () -> togglePlay());
            TextView next = animButton("下一步", () -> manualAnimStep(1));
            animPlayBtn = play;
            focusRight(prev, replay);
            focusLeft(replay, prev);
            focusRight(replay, play);
            focusLeft(play, replay);
            focusRight(play, next);
            focusLeft(next, play);
            row.addView(prev);
            row.addView(replay);
            row.addView(play);
            row.addView(next);
            root.addView(row);
            focusables.add(prev); focusables.add(replay); focusables.add(play); focusables.add(next);
            renderAnimStep(0);
            syncAnimControls();
        } else {
            add(text("这道例题用文字讲解：", Design.T_LABEL, Design.TEXT_DIM, 0));
            spacer(6);
            add(text(ex.explanation, Design.T_BODY, Design.TEXT, Design.SURFACE_2));
            spacer(6);
            // SURFACE_3 是浅色底，SUCCESS 做文字在该底上不足 3.0；答案标签改用深色字。
            add(text("答案：" + optionLabel(ex), Design.T_BODY, Design.TEXT, Design.SURFACE_3));
        }
        spacer(8);
        add(card("开始变式练习", Design.FOCUS, () -> startPractice(point, point.practice, MODE_GUIDE)));
        spacer(6);
        add(card("返回知识点", Design.SURFACE_2, () -> gotoScreen(MODE_GUIDE)));
        finishLayout(null);
    }

    private TextView animButton(String label, final Runnable onClick) {
        TextView t = text(label, Design.T_LABEL, fgOn(Design.SURFACE_3), Design.SURFACE_3);
        t.setFocusable(true);
        t.setClickable(true);
        t.setGravity(android.view.Gravity.CENTER);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, dp(64), 1));
        t.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                int bg = hasFocus ? Design.FOCUS : Design.SURFACE_3;
                v.setBackground(paint(bg));
                ((TextView) v).setTextColor(fgOn(bg));
            }
        });
        t.setOnClickListener(v -> onClick.run());
        id(t);
        return t;
    }

    private void togglePlay() {
        if (animHandler.hasCallbacks(animRunnable)) stopAnimAuto();
        else startAnimAuto(false);
    }

    private void syncAnimControls() {
        if (animPlayBtn == null) return;
        animPlayBtn.setText(animHandler.hasCallbacks(animRunnable) ? "暂停"
                : (animStep >= animCount - 1 ? "重播" : "播放"));
    }

    private void stopAnimAuto() {
        animHandler.removeCallbacks(animRunnable);
        syncAnimControls();
    }

    private void startAnimAuto(boolean fromStart) {
        if (anim == null) return;
        animHandler.removeCallbacks(animRunnable);
        if (fromStart || animStep >= animCount - 1) renderAnimStep(0);
        animHandler.postDelayed(animRunnable, 2800L);
        syncAnimControls();
    }

    private void manualAnimStep(int delta) {
        if (anim == null) return;
        stopAnimAuto();
        renderAnimStep(animStep + delta);
        syncAnimControls();
    }

    private void autoAnimStep() {
        if (anim == null) { stopAnimAuto(); return; }
        if (animStep + 1 < animCount) {
            renderAnimStep(animStep + 1);
            animHandler.postDelayed(animRunnable, 2800L);
        } else {
            stopAnimAuto();
        }
    }

    private void renderAnimStep(int target) {
        if (anim == null) return;
        int next = Math.max(0, Math.min(animCount - 1, target));
        animStep = next;
        if (animFigure != null) animFigure.setStep(next, true);
        if (animSay != null) {
            String say = animSayAt(next);
            animSay.setText(say);
            if (feedback != null) feedback.say(say);
        }
    }

    private int animStepCount(JSONObject anim) {
        int steps = anim.optJSONArray("steps") != null ? anim.optJSONArray("steps").length() : 0;
        int maxOp = 0;
        JSONArray ops = anim.optJSONArray("ops");
        if (ops != null) {
            for (int i = 0; i < ops.length(); i++) {
                JSONObject op = ops.optJSONObject(i);
                if (op != null) maxOp = Math.max(maxOp, op.optInt("step", 0));
            }
        }
        return Math.max(1, Math.max(steps, maxOp + 1));
    }

    private String animSayAt(int i) {
        if (anim == null) return "看图中的这一步。";
        JSONArray steps = anim.optJSONArray("steps");
        if (steps != null && i < steps.length()) {
            String say = steps.optJSONObject(i).optString("say", "");
            if (!TextUtils.isEmpty(say)) return say;
        }
        return "看图中的这一步。";
    }

    private String optionLabel(LearnContent.Example ex) {
        if (ex.answer < 0 || ex.answer >= ex.options.size()) return "—";
        return String.valueOf((char) ('A' + ex.answer)) + ". " + ex.options.get(ex.answer);
    }

    // ────────────────────────── 练习 ──────────────────────────

    private void startPractice(LearnContent.Point p, List<String> ids, int backTo) {
        practiceKpId = p.id;
        practiceIds = new ArrayList<>(ids);
        practiceIndex = 0;
        practiceBackTo = backTo;
        answered = false;
        chosen = -1;
        gotoScreen(MODE_PRACTICE);
    }

    private void refreshPractice() {
        focusables.clear();
        root.removeAllViews();
        renderPractice();
    }

    private void renderPractice() {
        if (practiceIds.isEmpty()) { gotoScreen(practiceBackTo); return; }
        String title = practiceBackTo == MODE_WRONG ? "错题重练" : "变式练习";
        header(title);
        add(text(practiceTitle(), Design.T_HEAD, Design.TEXT, Design.SURFACE_2));
        spacer(8);
        if (practiceIndex >= practiceIds.size()) { renderPracticeDone(); return; }

        Questions.Q q = findQ(practiceIds.get(practiceIndex));
        if (q == null || !q.valid()) {
            practiceIndex++;
            refreshPractice();
            return;
        }
        add(text(q.stem, Design.T_SUB, Design.TEXT, Design.SURFACE_2));
        spacer(8);
        List<String> opts = q.options;
        final int correct = q.answer;
        for (int i = 0; i < opts.size(); i++) {
            final int idx = i;
            if (answered) {
                int bg = idx == correct ? Design.SUCCESS : (idx == chosen ? Design.DANGER : Design.SURFACE);
                int fg = fgOn(bg);
                TextView o = text(optionLabel(i, opts.get(i)), Design.T_BODY, fg, bg);
                root.addView(o);
            } else {
                TextView c = card(optionLabel(i, opts.get(i)), Design.SURFACE, () -> answer(idx, correct));
                root.addView(c);
            }
            spacer(6);
        }
        spacer(4);
        if (answered) {
            // SURFACE_2 浅底：正文用深色字，至少 4.5 对比度（成功/失败由文案区分）。
            add(text(lastRight ? "答对了，继续保持" : "答错了，已记入错题本", Design.T_BODY,
                    Design.TEXT, Design.SURFACE_2));
            spacer(6);
            String nextLabel = practiceIndex + 1 >= practiceIds.size() ? "完成" : "下一题";
            add(card(nextLabel, Design.FOCUS, () -> {
                practiceIndex++;
                answered = false;
                chosen = -1;
                refreshPractice();
            }));
            if (practiceBackTo == MODE_WRONG) {
                spacer(6);
                add(card("返回错题本", Design.SURFACE_2, () -> gotoScreen(MODE_WRONG)));
            }
        }
        finishLayout(null);
    }

    private int chosen = -1;
    private boolean lastRight = false;

    private void answer(int idx, int correct) {
        if (answered) return;
        chosen = idx;
        answered = true;
        boolean right = idx == correct;
        lastRight = right;
        Questions.Q q = findQ(practiceIds.get(practiceIndex));
        if (q != null) {
            gate.noteAnswer(q.knowledge, q.subject, right);
            gate.noteQuestionResult(q.id, right);
            store.notePractice(practiceKpId, right);
            if (right) gate.clearWrong(q.id); else gate.noteWrong(q.id, q.raw != null ? q.raw.toString() : null);
        }
        if (feedback != null) feedback.play(right, right ? "答对了" : "答错了，已记入错题本");
        refreshPractice();
    }

    private String practiceTitle() {
        LearnContent.Point p = content.find(practiceKpId);
        if (p == null) return "";
        return p.label() + " · 第 " + (practiceIndex + 1) + " / " + practiceIds.size() + " 题";
    }
    private void renderPracticeDone() {
        LearnContent.Point p = content.find(practiceKpId);
        header(practiceBackTo == MODE_WRONG ? "错题重练完成" : "练习完成");
        add(text("这一组练习做完了。答错的题已自动记入错题本，可以稍后再练。", Design.T_BODY, Design.TEXT, Design.SURFACE_2));
        spacer(8);
        if (p != null) {
            add(text("知识点：" + p.label() + " · 状态 " + statusOf(p), Design.T_LABEL, Design.TEXT_DIM, Design.SURFACE_3));
            spacer(6);
        }
        add(card("再练一组", Design.FOCUS, () -> {
            LearnContent.Point pt = content.find(practiceKpId);
            if (pt != null) startPractice(pt, pt.practice, practiceBackTo); else gotoScreen(MODE_HOME);
        }));
        spacer(6);
        add(card(practiceBackTo == MODE_WRONG ? "返回错题本" : (practiceBackTo == MODE_GUIDE ? "返回知识点" : "返回学习首页"), Design.SURFACE_2, () -> gotoScreen(practiceBackTo)));
        finishLayout(null);
    }

    private String optionLabel(int i, String text) {
        return String.valueOf((char) ('A' + i)) + ". " + text;
    }

    // ────────────────────────── 错题本 ──────────────────────────

    private void renderWrong() {
        header("错题本");
        List<String> ids = gate.wrongIds();
        add(text("共 " + ids.size() + " 道错题（答错自动记入，答对自动移出）", Design.T_LABEL, Design.TEXT_DIM, 0));
        spacer(8);
        if (ids.isEmpty()) {
            add(text("还没有错题，继续保持！", Design.T_BODY, Design.TEXT, Design.SURFACE_2));
            spacer(8);
            add(card("返回学习首页", Design.SURFACE_2, () -> gotoScreen(MODE_HOME)));
            finishLayout(null);
            return;
        }
        List<String> valid = new ArrayList<>();
        List<Questions.Q> qs = new ArrayList<>();
        for (String id : ids) {
            Questions.Q q = findQ(id);   // 生成题不在题库，走错题详情缓存还原
            if (q != null && q.valid()) { valid.add(id); qs.add(q); }
        }
        for (Questions.Q q : qs) {
            String know = TextUtils.isEmpty(q.knowledge) ? q.subject : q.knowledge;
            add(card(shortStem(q.stem) + "   （" + know + "）", Design.SURFACE, () -> startPracticeFromWrong(q)));
            spacer(6);
        }
        add(card("返回学习首页", Design.SURFACE_2, () -> gotoScreen(MODE_HOME)));
        finishLayout(null);
    }

    private LearnContent.Point findPointByKnowledge(String knowledge) {
        if (knowledge == null) return null;
        for (LearnContent.Point p : content.points) {
            if (knowledge.equals(p.knowledgePoint)) return p;
        }
        return null;
    }

    /** 按 id 找题：题库优先，题库里没有的（生成题）从 GateState 的错题详情缓存还原。 */
    private Questions.Q findQ(String id) {
        Questions.Q q = Questions.findById(this, id);
        if (q != null) {
            return q;
        }
        String j = gate.wrongQuestion(id);
        if (j == null || j.isEmpty()) {
            return null;
        }
        try {
            Questions.Q g = new Questions.Q(new org.json.JSONObject(j));
            return g.valid() ? g : null;
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    private void startPracticeFromWrong(Questions.Q q) {
        List<String> ids = new ArrayList<>();
        ids.add(q.id);
        LearnContent.Point p = findPointByKnowledge(q.knowledge);
        String kpId = p != null ? p.id : q.id;
        practiceKpId = kpId;
        practiceIds = ids;
        practiceIndex = 0;
        answered = false;
        practiceBackTo = MODE_WRONG;
        gotoScreen(MODE_PRACTICE);
    }

    private String shortStem(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= 22 ? t : t.substring(0, 22) + "…";
    }

    // ────────────────────────── 掌握度 ──────────────────────────

    private void renderMastery() {
        header("掌握度");
        add(text("已掌握 " + gate.masteredCount() + " 个知识点 · 练习 " + store.totalPracticed() + " 道 · 正确 " + store.totalCorrect() + " 道",
                Design.T_SUB, Design.TEXT, Design.SURFACE_2));
        spacer(8);
        JSONArray weak = gate.weakPoints();
        if (weak.length() == 0) {
            add(text("暂无薄弱点。", Design.T_BODY, Design.TEXT, Design.SURFACE_2));
        } else {
            add(text("薄弱点（答错较多、建议再练）：", Design.T_LABEL, Design.TEXT, 0));
            spacer(6);
            for (int i = 0; i < weak.length(); i++) {
                JSONObject o = weak.optJSONObject(i);
                add(text(o.optString("knowledge") + " · 错 " + o.optInt("wrong") + " 次", Design.T_BODY, Design.TEXT, Design.AMBER_BG));
                spacer(6);
            }
        }
        spacer(8);
        for (String subject : new String[]{"数学", "语文", "英语"}) {
            List<LearnContent.Point> pts = pointsOf(subject);
            if (pts.isEmpty()) continue;
            int mastered = 0;
            for (LearnContent.Point p : pts) if (gate.pointStats(p.knowledgePoint)[2] == 1) mastered++;
            add(text(subject + "：" + mastered + " / " + pts.size() + " 已掌握", Design.T_LABEL, Design.TEXT, Design.SURFACE_3));
            spacer(6);
            for (LearnContent.Point p : pts) {
                int[] st = gate.pointStats(p.knowledgePoint);
                String status = st[2] == 1 ? "已掌握" : (st[0] >= 2 ? "薄弱" : (store.practiced(p.id) > 0 ? "练习中" : "未开始"));
                add(text(p.label() + " · " + status + "（错 " + st[0] + " / 连对 " + st[1] + "）", Design.T_BODY, Design.TEXT, Design.SURFACE));
                spacer(4);
            }
            spacer(8);
        }
        add(card("返回学习首页", Design.SURFACE_2, () -> gotoScreen(MODE_HOME)));
        finishLayout(null);
    }
}
