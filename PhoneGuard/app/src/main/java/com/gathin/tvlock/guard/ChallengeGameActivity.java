package com.gathin.tvlock.guard;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.gathin.tvlock.guard.GuardState;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 闯关游戏页（2.9.68）。
 *
 * <p>**关键约束**：进入本页 = 闯关进行中 —— 强制知守不弹、观看时长不累计，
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
    /** 4.1.0：书写测试关——只出书写题（默写古诗/拼单词），让孩子立刻能找到可手写的题。 */
    private boolean onlyWrite;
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
    private int heartsLeft = HEARTS_MAX;
    private TextView heartsView;
    /** 3.9.0：每日练习（记忆曲线 10 题）——不设过关失败，只记今天练完没。 */
    private boolean dailyMode;
    private static final int HEARTS_MAX = 3;
    private String token;
    private JSONArray questions;
    private int current;
    private int[] choices;
    /** 3.9.11：书写题文本答案（与 choices 并行；选择题为 null）。 */
    private String[] writeAnswers;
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
    /**
     * 3.9.6：答错重练时把选项换个顺序再问一遍。
     * dealOrder[d] = 展示位置 d 对应的「服务端洗牌后选项」原始下标。
     * 判分/交卷一律用原始下标（服务端 answer_key 认的就是它），
     * 只有显示顺序变 —— 这样服务端一个字都不用改。
     */
    private int[] dealOrder;
    /** 答错后正在等待重练（点提示文字可提前触发）。 */
    private boolean retryPending;
    // 3.9.9：不能在字段初始化期调用 Context.getMainLooper()——此时 Activity 尚未
    // attach，mBase 为 null，会 NPE（点关卡进不来）。用 Looper 静态方法即可。
    private final android.os.Handler retryHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    /** BUG1 修复：所有「自动翻页」延迟回调共用同一个 Handler，才能一次清干净。
     *  原来 postAutoNext/nextBtn/doGiveUp 各 new 一个 Handler，各自独立 MessageQueue，
     *  removeCallbacksAndMessages 清不掉别人排的队 → 旧回调到点偷偷翻页，把讲解面板秒收。 */
    private final android.os.Handler autoNextHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    /** 同一题连续答错次数，最多重练 3 次就放行，避免死循环挫败。 */
    private int retryCount;
    private int[] elapsed;
    private TextView qText;
    private TextView progressText;
    private LinearLayout optBox;
    private Button nextBtn;
    // 2.9.70：错题教学面板 + 自动前进提示
    private LinearLayout teachPanel;
    private android.app.AlertDialog teachDlg;  // 4.1.0 教学讲解独立弹窗
    private TextView teachWrong;
    private TextView teachRight;
    private TextView teachHow;
    /* 4.1.1：富媒体分步讲解——服务端按题生成的 SVG 图示（排队/周长/面积/比多少/平均分），
       有图时在讲解弹窗里显示，帮孩子看懂"讲到哪步是什么图"。 */
    private android.webkit.WebView teachDiagram;
    /* 4.1.2：分步讲解改为「自动演示」——所有步骤一次列出，自动逐步高亮+朗读，
       孩子不用点「下一步」（更符合低龄儿童观看习惯）。 */
    private Button explainSpeakBtn;   // 改成「🔊 重播讲解」
    private ExplainTts explainTts;
    private String[] explainSteps;
    private int explainStepIdx;
    private final android.os.Handler explainAutoHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static final long EXPLAIN_STEP_MS = 2600L;  // 每步自动停留时长
    // 4.0.4：答错停留解答页，点「知道了」才出同知识点新题（不再 3 秒自动重做同一道）
    private Button teachKnowBtn;
    private String lastWrongAnswer;   // 上一道答错提交的内容，换题时写错题本用
    private String lastWrongCorrect;  // 上一道正确答案文本，换题时写错题本用
    private TextView progressHint;
    /* 3.9.32：手机端补「我不会 / 没学过」自助信号（电视端早就有）。
       孩子卡住时不该只能瞎猜 —— 猜出来的标记数据会把学情带偏。 */
    private Button giveUpBtn;
    // 3.9.11 书写题：语文默写手写画板 + 英语拼写打字框（每次 showQuestion 重建）
    private HandwritingView writePad;
    private EditText writeInput;
    /* 3.9.28 逐字手写板：写一个字自动上屏累加，可删一字，最后统一提交。 */
    private final StringBuilder writtenText = new StringBuilder();
    private TextView writtenTextview;
    private android.widget.Button submitWrittenBtn;
    private boolean recognizing;
    /** 当前题是否书写题（决定 showQuestion/judge/submit 走文本分支）。 */
    private boolean writeMode;
    private String writeQtype = "choice";
    /** 3.9.18：闯关 BGM + 答对/答错音效（像消消乐）。家长可关、尊重系统静音。 */
    private ChallengeAudio audio;

    /** 皮肤取色用的章节对象（每 5 关一章）。只用于配色，不参与判分/重练/书写/讲解。 */
    private JSONObject skinChapter() {
        JSONObject chapter = new JSONObject();
        try {
            chapter.put("no", ChapterTheme.chapterNoOf(levelNo));
        } catch (Throwable ignored) {
        }
        return chapter;
    }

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
        onlyWrite = getIntent().getBooleanExtra("only_write", false);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(ChapterTheme.gameBg(this, skinChapter()));
        // 2.9.69：平板横屏用两栏（题干左 / 选项右 2×2），手机竖屏保持单栏。
        final boolean wide = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 3.9.33 平板/横屏：内容限宽居中
        setContentView(KidsUi.isWide(this) ? KidsUi.adaptiveFrame(this, sv) : sv);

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
        levelTitle.setTextColor(ChapterTheme.gameInk(this, skinChapter()));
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
        qText.setTextColor(ChapterTheme.gameInk(this, skinChapter()));
        qText.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        qText.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 20));
        qCol.addView(qText);

        optBox = new LinearLayout(this);
        optBox.setOrientation(LinearLayout.VERTICAL);
        oCol.addView(optBox);

        // 2.9.70：错题教学面板 —— 答错时在这里说清三件事：错在哪、正确答案是什么、
        // 怎么做的（解析）。平时隐藏，选完答案且判错才出现。
        teachPanel = new LinearLayout(this);
        teachPanel.setOrientation(LinearLayout.VERTICAL);
        teachPanel.setVisibility(android.view.View.GONE);
        teachPanel.setPadding(Ui.dp(this, 14), Ui.dp(this, 12),
                Ui.dp(this, 14), Ui.dp(this, 12));
        teachPanel.setBackground(Ui.round(KidsUi.PANEL_BG, 14, this));
        // 4.1.0：教学面板改成独立模态弹窗（原来内联在答题页，容易被误触/自动翻页收起，
        // 孩子看讲解时"闪一下"就没了）。面板内部所有子 View/按钮逻辑原样保留，
        // 只是把它放进一个带滚动的 Dialog 容器里；点「知道了」才换题关闭。
        android.widget.ScrollView teachScroll = new android.widget.ScrollView(this);
        teachScroll.addView(teachPanel, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        android.app.AlertDialog.Builder tb = new android.app.AlertDialog.Builder(this);
        tb.setTitle("📖 这道题怎么做");
        tb.setView(teachScroll);
        tb.setCancelable(false);   // 必须点「知道了」才关，避免误触收起看不到讲解
        teachDlg = tb.create();
        ThemeKit.apply(teachDlg, this);

        teachWrong = new TextView(this);
        teachWrong.setTextSize(15);
        teachWrong.setTextColor(KidsUi.BAD_TXT);
        teachWrong.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        teachPanel.addView(teachWrong);

        teachRight = new TextView(this);
        teachRight.setTextSize(15);
        teachRight.setTextColor(KidsUi.OK_TXT);
        teachRight.setPadding(0, Ui.dp(this, 6), 0, 0);
        teachPanel.addView(teachRight);

        // 4.1.1：富媒体图示（服务端按题生成的 SVG），有图才显示。
        try {
            teachDiagram = new android.webkit.WebView(this);
            teachDiagram.setBackgroundColor(0x00000000);
            teachDiagram.getSettings().setJavaScriptEnabled(false);
            teachDiagram.setVisibility(android.view.View.GONE);
            android.widget.LinearLayout.LayoutParams dlp =
                    new android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 170));
            dlp.topMargin = Ui.dp(this, 8);
            teachPanel.addView(teachDiagram, dlp);
        } catch (Throwable ignored) {
            teachDiagram = null;  // WebView 不可用时静默降级为纯文字讲解
        }

        // 4.1.2：讲解一次列出所有步骤（大字、行距宽），自动逐步高亮+朗读，
        // 孩子不用点「下一步」——符合低龄儿童"看一遍就懂"的观看习惯。
        teachHow = new TextView(this);
        teachHow.setTextSize(18);
        teachHow.setTextColor(KidsUi.INK);
        teachHow.setLineSpacing(Ui.dp(this, 8), 1f);
        teachHow.setPadding(Ui.dp(this, 6), Ui.dp(this, 10),
                Ui.dp(this, 6), Ui.dp(this, 8));
        teachPanel.addView(teachHow);

        // 4.1.2：想再听一遍时点它重播（自动演示不需要点下一步）
        explainSpeakBtn = KidsUi.primaryThemed(this, "🔊 再讲一遍",
                KidsUi.CANDY_TEAL, v -> replayExplain());
        android.widget.LinearLayout.LayoutParams esp =
                new android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        esp.topMargin = Ui.dp(this, 8);
        teachPanel.addView(explainSpeakBtn, esp);

        // 4.1.1：解答页按钮用温和的绿色底白字（原来跟随章节皮肤=红棕色，孩子反馈太刺眼看不清）
        teachKnowBtn = KidsUi.primaryThemed(this, "知道了，再练一道 →",
                KidsUi.CANDY_TEAL, v -> onKnowAndRetry());
        android.widget.LinearLayout.LayoutParams tkbp =
                new android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 50));
        tkbp.topMargin = Ui.dp(this, 12);
        teachPanel.addView(teachKnowBtn, tkbp);

        // 2.9.70：进度提示（选完自动进入下一题，不再需要手动点按钮）
        progressHint = new TextView(this);
        progressHint.setTextSize(13);
        progressHint.setTextColor(KidsUi.MUTED);
        progressHint.setGravity(android.view.Gravity.CENTER);
        progressHint.setText("选好就自动进入下一题");
        progressHint.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 4));
        oCol.addView(progressHint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3.9.32：不会就直说 —— 比乱猜更有信息量
        giveUpBtn = new Button(this);
        giveUpBtn.setText("😕 这题我不会 / 没学过");
        giveUpBtn.setTextSize(13);
        giveUpBtn.setAllCaps(false);
        giveUpBtn.setTextColor(KidsUi.MUTED);
        giveUpBtn.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        giveUpBtn.setOnClickListener(v -> showGiveUpDialog());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 42));
        glp.topMargin = Ui.dp(this, 2);
        oCol.addView(giveUpBtn, glp);

        // 「下一题」按钮保留但默认隐藏：仅在网络判分失败时兜底使用
        // 2.9.70：点这个按钮只走兜底路径（网络失败时），正常流程不显示
        nextBtn = KidsUi.primaryThemed(this, "下一题 →",
                ChapterTheme.gameMain(this, skinChapter()), v -> {
            autoNextHandler.removeCallbacksAndMessages(null);
            autoNextHandler.postDelayed(this::advanceAfterAnswer, 350L);
        });
        nextBtn.setEnabled(false);
        nextBtn.setVisibility(android.view.View.GONE);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56));
        nlp.topMargin = Ui.dp(this, 10);
        nlp.bottomMargin = Ui.dp(this, 8);
        oCol.addView(nextBtn, nlp);

        // 点选项区下方的提示文字也能提前翻页（大目标，孩子好点）
        if (progressHint != null) {
            progressHint.setOnClickListener(v -> {
                if (retryPending) {
                    // 重练等待中：点提示立刻重来这道题（而不是跳过）
                    retryPending = false;
                    retryHandler.removeCallbacksAndMessages(null);
                    showQuestion(false);
                } else if (answeredThis) {
                    advanceAfterAnswer();
                }
            });
        }

        // 3.9.18：进闯关背景音乐（家长可关、系统静音则不响）
        // 5问题④：起播时机后移到首题真正渲染后（见 showQuestion），避免加载中就放、误触发
        audio = new ChallengeAudio(this);
        // 3.9.32：分步讲解朗读（家长可在「设置 → 讲解朗读」关掉）
        if (GuardState.explainTts(this)) {
            explainTts = new ExplainTts(this);
        }
        startChallenge();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 2.9.68：闯关进行中 —— 豁免强制知守，但护眼/休息不受影响
        ChallengeGate.onEnter();
        // 5问题④：只有本页还活着、且音乐确实在本局起过，才恢复；不再任意 resume 起播
        if (audio != null && !isFinishing()) audio.resume();
    }

    @Override
    protected void onPause() {
        ChallengeGate.onExit();          // 离开闯关立刻恢复所有管控
        if (explainTts != null) explainTts.stop();
        // 5问题④：离开即停（stop 而非 pause，避免后台常驻）
        if (audio != null) audio.stop();
        super.onPause();
    }

    /** 5问题④：部分 ROM 切 App 时 onPause 不回调，onStop 兜底彻底停音乐。 */
    @Override
    protected void onStop() {
        if (audio != null) audio.stop();
        if (explainTts != null) explainTts.stop();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        // 4.1.2：停掉自动讲解定时器
        explainAutoHandler.removeCallbacksAndMessages(null);
        // 3.9.18：闯关页销毁必须释放播放器，绝不留后台常驻音乐
        if (audio != null) {
            audio.release();
            audio = null;
        }
        if (explainTts != null) {
            explainTts.release();
            explainTts = null;
        }
        if (teachDlg != null && teachDlg.isShowing()) {
            try { teachDlg.dismiss(); } catch (Throwable ignored) {}
        }
        if (teachDiagram != null) {
            try { teachDiagram.destroy(); } catch (Throwable ignored) {}
            teachDiagram = null;
        }
        super.onDestroy();
    }

    private void startChallenge() {
        Toast.makeText(this, "正在出题…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                JSONObject req = new JSONObject();
                req.put("child_id", childId);
                req.put("subject", subject);
                req.put("grade", grade);
                // 3.9.12：声明支持书写题，服务端才把 write_cn/write_en 纳入本题池；
                // 老客户端不传此标记，只会拿到纯选择题（服务端按此门控）。
                req.put("supports_write", true);
                if (practiceId > 0) req.put("practice_id", practiceId);
                if (onlyWrite) req.put("only_write", true);
                String resp = ConfigSync.challengePost(this,
                        "/api/v1/challenge/start", req.toString());
                JSONObject o = new JSONObject(resp);
                token = o.optString("token", "");
                questions = o.optJSONArray("questions");
                levelNo = o.optInt("level_no", 1);
                isBoss = o.optBoolean("is_boss", false);
                // 3.9.0：每日练习（记忆曲线）——不闯关，只练今天的 10 题
                dailyMode = o.optBoolean("daily", false);
                if (token.isEmpty() || questions == null || questions.length() == 0) {
                    final String err = o.optString("error", "出题失败");
                    android.util.Log.e("GateDiag", "CG start empty: childId=" + childId
                            + " practiceId=" + practiceId + " subj=" + subject
                            + " grade=" + grade + " resp=" + resp);
                    runOnUiThread(() -> {
                        Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                        finish();
                    });
                    return;
                }
                choices = new int[questions.length()];
                writeAnswers = new String[questions.length()];
                elapsed = new int[questions.length()];
                for (int i = 0; i < choices.length; i++) {
                    choices[i] = -1;
                    writeAnswers[i] = null;
                    elapsed[i] = 0;
                }
                current = 0;
                runOnUiThread(this::showQuestion);
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                android.util.Log.e("GateDiag", "CG start exception: childId=" + childId
                        + " practiceId=" + practiceId + " err=" + msg, e);
                runOnUiThread(() -> {
                    Toast.makeText(this, "出题失败：" + msg, Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        }, "challenge-start").start();
    }

    private void showQuestion() {
        showQuestion(true);
    }

    /** freshDeal=true = 新题（重建顺序）；false = 重练同一题（沿用重排后的顺序）。 */
    private void showQuestion(boolean freshDeal) {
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
        // 3.9.11：重练/切题都清掉本题旧文本答案，画板与输入框会重建
        if (writeAnswers != null && current < writeAnswers.length) {
            writeAnswers[current] = null;
        }
        if (freshDeal) {
            retryHandler.removeCallbacksAndMessages(null);
            autoNextHandler.removeCallbacksAndMessages(null);  // BUG1：切新题清掉旧的自动翻页
            retryPending = false;
            retryCount = 0;
        }
        // 2.9.70：切题时收起上一题的教学面板、还原进度文案
        hideTeachPanel();
        if (progressHint != null) {
            // 3.9.26：freshDeal=false 就是答错后的重做，用重做提示更准确
            progressHint.setText(!freshDeal ? "再想一想，重来一次这道题"
                    : "选好就自动进入下一题");
        }
        answeredThis = false;
        if (giveUpBtn != null) giveUpBtn.setEnabled(true);
        // 2.9.69：闯关感 —— 关卡标题、宝石进度、连击
        if (levelTitle != null) {
            if (dailyMode) {
                // 3.9.0：每日练习不是闯关，标题用「今天的练习」
                levelTitle.setText("🌱 今天练一练  ·  " + subject);
                levelTitle.setTextColor(KidsUi.OK_TXT);
            } else {
                levelTitle.setText((isBoss ? "👾 BOSS 关 · 第 " + levelNo + " 关"
                        : "🎮 第 " + levelNo + " 关") + "  ·  " + subject);
                levelTitle.setTextColor(isBoss ? KidsUi.CTA_TOP
                        : ChapterTheme.gameInk(this, skinChapter()));
            }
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
        if (current == 0 && freshDeal) {
            heartsLeft = HEARTS_MAX;   // 3.9.0：每日练习 10 题，给 3 颗护心
            updateHearts();
        }
        if (dailyMode) {
            progressText.setText("今天第 " + (current + 1) + " / " + questions.length() + " 题");
        } else {
            progressText.setText("第 " + (current + 1) + " / " + questions.length() + " 题");
        }
        qText.setText(q.optString("stem", ""));
        // 5问题④：首题真正渲染后才起 BGM（题目数据已到达、不是加载中），
        // 且每局只起一次（重做 current 不变/freshDeal=false 不会重复起播）。
        if (audio != null && current == 0 && freshDeal) {
            audio.start();
        }
        optBox.removeAllViews();
        writePad = null;
        writeInput = null;
        // 3.9.28：逐字手写板——每题重建累加区/提交按钮，清掉停笔回调与识别标志。
        writtenText.setLength(0);
        writtenTextview = null;
        submitWrittenBtn = null;
        recognizing = false;
        // 4.1.2：每题清掉上一题的自动讲解状态，防止残留/上一题的定时高亮串到本题
        explainSteps = null;
        explainStepIdx = 0;
        explainAutoHandler.removeCallbacksAndMessages(null);
        if (explainTts != null) explainTts.stop();
        nextBtn.setEnabled(false);
        nextBtn.setAlpha(0.45f);      // 未选答案时置灰，孩子一眼看出不能点
        nextBtn.setText(current == questions.length() - 1 ? "交卷 ✓" : "下一题 →");
        // 3.9.11：书写题走打字框/手写画板，不下发选项、答案只在服务端
        String qt = q.optString("qtype", "choice");
        writeQtype = qt;
        writeMode = "write_cn".equals(qt) || "write_en".equals(qt);
        if (writeMode) {
            renderWriteQuestion(q, qt);
            if (progressHint != null) {
                progressHint.setText("write_en".equals(qt)
                        ? "拼出单词后点「提交答案」" : "逐字写好上屏后点「提交答案」");
            }
            return;
        }
        JSONArray opts = q.optJSONArray("options");
        if (opts == null) {
            return;
        }
        final int optN = opts.length();
        if (freshDeal || dealOrder == null || dealOrder.length != optN) {
            dealOrder = new int[optN];
            for (int i = 0; i < optN; i++) {
                dealOrder[i] = i;
            }
        }
        for (int disp = 0; disp < optN; disp++) {
            final int idx = dealOrder[disp];   // 展示位置 → 原始下标
            Button b = KidsUi.primaryThemed(this, opts.optString(idx),
                    ChapterTheme.gameMain(this, skinChapter()), v -> {
                if (answeredThis) {
                    return;              // 本题已作答，忽略重复点击
                }
                answeredThis = true;
                // 3.9.6：重练等待期内孩子提前作答了 —— 撤销旧的定时回调，
                // 否则 3.5 秒后它还会把孩子硬拉回这道题。
                retryPending = false;
                retryHandler.removeCallbacksAndMessages(null);
                choices[current] = idx;  // 交卷用原始下标，服务端才判得对
                nextBtn.setEnabled(true);
                nextBtn.setAlpha(1f);
                // 2.9.69：锁定所有选项（本题已作答，不能再改）
                for (int j = 0; j < optBox.getChildCount(); j++) {
                    optBox.getChildAt(j).setEnabled(false);
                    optBox.getChildAt(j).setBackground(
                            Ui.round(dealOrder[j] == idx ? ChapterTheme.gameMain(this, skinChapter()) : Ui.SOFT, 12, this));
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
    }

    /**
     * 3.9.11：书写题 UI。write_en 用单行打字框（英文单词，无输入法泄题问题）；
     * write_cn 用自绘手写画板 + ML Kit 离线 OCR（拼音打字会从候选词泄题，必须手写）。
     * 两个提交按钮都把文本交给 judgeWriteAnswer，与选择题同一套即时判分/教学面板。
     */
    private void renderWriteQuestion(org.json.JSONObject q, String qt) {
        boolean isEn = "write_en".equals(qt);
        if (isEn) {
            writeInput = Ui.edit(this, "拼出这个英文单词…", null,
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            writeInput.setSingleLine(true);
            optBox.addView(writeInput);
            Button submit = KidsUi.primaryThemed(this, "提交答案 ✓",
                    ChapterTheme.gameMain(this, skinChapter()), v -> {
                if (answeredThis) return;
                String text = writeInput.getText() == null ? "" : writeInput.getText().toString().trim();
                if (text.isEmpty()) {
                    Toast.makeText(this, "先拼出单词再提交", Toast.LENGTH_SHORT).show();
                    return;
                }
                answeredThis = true;
                retryPending = false;
                retryHandler.removeCallbacksAndMessages(null);
                writeAnswers[current] = text;
                writeInput.setEnabled(false);
                judgeWriteAnswer(current, text, v);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56));
            lp.topMargin = Ui.dp(this, 12);
            optBox.addView(submit, lp);
        } else {
            // 4.1.1 逐字手写板：清爽布局——题干收窄、固定正方形大字格居中、按钮一行等高，
            // 保证字和按钮全部在屏幕内（之前 MATCH_PARENT 宽 + onMeasure 正方形→975px 把按钮挤出屏幕）。
            qText.setTextSize(20); // 书写题题干常较长，缩小避免占满半屏
            TextView tip = new TextView(this);
            tip.setText("✍️ 在下面大方格里写一个字，点「确定上字」上屏");
            tip.setTextSize(14);
            tip.setTextColor(KidsUi.MUTED);
            tip.setPadding(0, 0, 0, Ui.dp(this, 6));
            optBox.addView(tip);

            // 已上屏文字（方便孩子核对写了几个字）
            writtenTextview = new TextView(this);
            writtenTextview.setTextSize(26);
            writtenTextview.setTextColor(Ui.INK);
            writtenTextview.setGravity(android.view.Gravity.CENTER);
            writtenTextview.setPadding(Ui.dp(this, 8), Ui.dp(this, 6),
                    Ui.dp(this, 8), Ui.dp(this, 6));
            writtenTextview.setBackground(Ui.round(Ui.SOFT, 12, this));
            writtenTextview.setMinHeight(Ui.dp(this, 48));
            writtenTextview.setText("（还没写字）");
            LinearLayout.LayoutParams wtp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wtp.bottomMargin = Ui.dp(this, 8);
            optBox.addView(writtenTextview, wtp);

            // 手写画板：固定正方形（宽高都给确定值），水平居中，避免撑出屏幕
            writePad = new HandwritingView(this);
            int padSize = Ui.dp(this, 230);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(padSize, padSize);
            pp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            pp.bottomMargin = Ui.dp(this, 10);
            optBox.addView(writePad, pp);

            // 「确定上字 / 删一字 / 重写本字」一行，等高、权重固定，不靠 margin 错位
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int btnH = Ui.dp(this, 50);
            Button okChar = KidsUi.primaryThemed(this, "确定上字",
                    ChapterTheme.gameMain(this, skinChapter()), v -> recognizeOneChar());
            okChar.setLayoutParams(new LinearLayout.LayoutParams(0, btnH, 1.3f));
            Button del = KidsUi.primaryThemed(this, "删一字",
                    ChapterTheme.gameMain(this, skinChapter()), v -> {
                if (writtenText.length() > 0) {
                    writtenText.deleteCharAt(writtenText.length() - 1);
                    refreshWrittenText();
                } else {
                    Toast.makeText(this, "还没有写的字", Toast.LENGTH_SHORT).show();
                }
            });
            del.setLayoutParams(new LinearLayout.LayoutParams(0, btnH, 1f));
            Button rewrite = KidsUi.primaryThemed(this, "重写",
                    ChapterTheme.gameMain(this, skinChapter()), v -> {
                if (writePad != null) writePad.clear();
            });
            rewrite.setLayoutParams(new LinearLayout.LayoutParams(0, btnH, 1f));
            row.addView(okChar);
            row.addView(del);
            row.addView(rewrite);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = Ui.dp(this, 8);
            optBox.addView(row, rowLp);

            // 3.9.34：不再停笔自动识别——孩子写完点「确定上字」才上屏，写得更准。

            // 提交（把上屏的所有字一次性交服务端判分）
            submitWrittenBtn = KidsUi.primaryThemed(this, "提交答案 ✓",
                    KidsUi.CANDY_TEAL, v -> {
                if (answeredThis || recognizing) return;
                final String text = writtenText.toString().replaceAll("\\s+", "");
                if (text.isEmpty()) {
                    Toast.makeText(this, "先写出字再提交", Toast.LENGTH_SHORT).show();
                    return;
                }
                answeredThis = true;
                retryPending = false;
                retryHandler.removeCallbacksAndMessages(null);
                writeAnswers[current] = text;
                submitWrittenBtn.setEnabled(false);
                judgeWriteAnswer(current, text, v);
            });
            LinearLayout.LayoutParams sublp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
            sublp.topMargin = Ui.dp(this, 10);
            optBox.addView(submitWrittenBtn, sublp);
        }
    }

    /** 逐字手写板：刷新"已上屏的字"显示（不显示字数，孩子自己决定写多少）。 */
    private void refreshWrittenText() {
        if (writtenTextview == null) return;
        writtenTextview.setText(writtenText.length() == 0
                ? "（还没写字）" : writtenText.toString());
    }

    /**
     * 逐字手写板：停笔约 0.9 秒后自动识别画板上的"这一个字"，加到上屏区并清空画板。
     * Digital Ink 联机笔迹优先，失败降级 bundled OCR；识别期间禁止重入。
     */
    private void recognizeOneChar() {
        if (recognizing || answeredThis || writePad == null || !writePad.hasInk()) return;
        recognizing = true;
        writePad.setEnabled(false);
        final android.graphics.Bitmap bmp = writePad.toBitmap();
        final com.google.mlkit.vision.digitalink.recognition.Ink ink = writePad.getInk();
        HandwritingOcr.recognizeInk(ink, bmp, new HandwritingOcr.Callback() {
            @Override public void onStatus(String s) {
                runOnUiThread(() -> Toast.makeText(ChallengeGameActivity.this, s, Toast.LENGTH_SHORT).show());
            }
            @Override public void onResult(String text) {
                runOnUiThread(() -> {
                    recognizing = false;
                    String cleaned = text == null ? "" : text.replaceAll("\\s+", "");
                    if (writePad != null) {
                        writePad.clear();   // 清空画板准备写下个字（也会取消待触发的停笔回调）
                        writePad.setEnabled(true);
                    }
                    if (cleaned.isEmpty()) {
                        Toast.makeText(ChallengeGameActivity.this,
                                "没认出字，写清楚点再写一次", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    // 只取识别结果的第一个字（Digital Ink 单次写一个字；若识别出多个，取首字）
                    writtenText.append(cleaned.charAt(0));
                    refreshWrittenText();
                });
            }
        });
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

    /**
     * 2.9.70：错题教学面板。
     *
     * <p>用户原话："做错题要及时展示：为什么错了？这道题应该是什么？怎么做？"
     * 三行分别对应 teachWrong（错在哪）/ teachRight（正确答案）/ teachHow（解析）。
     *
     * <p>正确答案文本不来自服务端下发的 answer_key（防刷题），而是用客户端已有的
     * 选项文本 + answer 接口返回的 right 下标拼出，所以不需要改服务端。
     */
    private void showTeachPanel(int index, int choice, int rightIdx) {
        if (teachPanel == null) {
            return;
        }
        org.json.JSONObject q = questions == null ? null : questions.optJSONObject(index);
        if (q == null) {
            return;
        }
        String chosenText = "";
        String rightText = "";
        org.json.JSONArray opts = q.optJSONArray("options");
        if (opts != null) {
            if (choice >= 0 && choice < opts.length()) {
                chosenText = opts.optString(choice);
            }
            if (rightIdx >= 0 && rightIdx < opts.length()) {
                rightText = opts.optString(rightIdx);
            }
        }
        // 4.0.4：记下准确文本，点「知道了」换同知识点题时写错题本（选项已洗牌，坐标不能直接用）
        lastWrongAnswer = chosenText;
        lastWrongCorrect = rightText;
        // ① 为什么错：孩子选了什么、正确答案是什么
        teachWrong.setText("你选了「" + (chosenText.isEmpty() ? "—" : chosenText)
                + "」，正确答案是「" + (rightText.isEmpty() ? "见下" : rightText) + "」");
        // ② 这道题应该是什么：题干 + 正确答案
        teachRight.setText("✅ 正确答案：" + (rightText.isEmpty() ? "看解析" : rightText));
        // ③ 怎么做：分步讲解（题库 explanation 字段，服务端 start 时已下发）
        String expl = q.optString("explanation", "").trim();
        if (expl.isEmpty()) {
            expl = "📖 这道题记住：" + (rightText.isEmpty() ? "上面那个答案" : rightText);
        }
        setupExplainSteps(expl);
        renderExplainStep();
        renderDiagram(q);
        teachPanel.setVisibility(android.view.View.VISIBLE);
        if (teachDlg != null && !teachDlg.isShowing()) {
            try { teachDlg.show(); } catch (Throwable ignored) {}
        }
    }

    /** 4.1.1：把服务端下发的 SVG 图示渲染进教学弹窗；无图则隐藏，绝不阻塞讲解文字。 */
    private void renderDiagram(org.json.JSONObject q) {
        if (teachDiagram == null || q == null) {
            return;
        }
        String svg = q.optString("diagram", "");
        if (svg == null || svg.trim().isEmpty()) {
            teachDiagram.setVisibility(android.view.View.GONE);
            return;
        }
        try {
            String html = "<html><body style='margin:0;background:transparent;'>"
                    + svg + "</body></html>";
            teachDiagram.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
            teachDiagram.setVisibility(android.view.View.VISIBLE);
        } catch (Throwable t) {
            teachDiagram.setVisibility(android.view.View.GONE);
        }
    }

    /**
     * 4.1.2 自动演示讲解：把 explanation 按行拆成步骤（AI 用 ①②③ 圈号行首）。
     * 单行老数据自动退化成一步，完全向后兼容。
     */
    private void setupExplainSteps(String expl) {
        explainAutoHandler.removeCallbacksAndMessages(null);
        if (explainTts != null) explainTts.stop();
        explainStepIdx = 0;
        if (expl == null || expl.trim().isEmpty()) {
            explainSteps = new String[0];
            return;
        }
        String[] lines = expl.split("\\n");
        java.util.List<String> steps = new java.util.ArrayList<>();
        for (String line : lines) {
            String s = line.trim();
            if (!s.isEmpty()) {
                steps.add(s);
            }
        }
        explainSteps = steps.toArray(new String[0]);
    }

    /** 4.1.2：一次列出全部步骤，从第 1 步开始自动高亮+朗读（无需点下一步）。 */
    private void renderExplainStep() {
        if (teachHow == null) {
            return;
        }
        int n = explainSteps == null ? 0 : explainSteps.length;
        if (n == 0) {
            teachHow.setText("");
            if (explainSpeakBtn != null) explainSpeakBtn.setVisibility(android.view.View.GONE);
            return;
        }
        // 所有步骤一次列出，每步一行、大字宽行距
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) all.append("\n");
            all.append(explainSteps[i]);
        }
        teachHow.setText(all.toString());
        if (explainSpeakBtn != null) {
            explainSpeakBtn.setVisibility(
                    explainTts != null && explainTts.enabled() ? android.view.View.VISIBLE : android.view.View.GONE);
        }
        explainStepIdx = 0;
        highlightCurrentStep();
        scheduleNextStep();
    }

    /** 高亮当前步：给对应行加浅色底 + 加粗放大，并朗读这一步。 */
    private void highlightCurrentStep() {
        if (teachHow == null || explainSteps == null
                || explainStepIdx < 0 || explainStepIdx >= explainSteps.length) {
            return;
        }
        CharSequence full = teachHow.getText();
        if (full == null) return;
        String step = explainSteps[explainStepIdx];
        int st = indexOfOccurrence(full.toString(), step, explainStepIdx);
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(full);
        // 清掉上一步高亮
        for (android.text.style.BackgroundColorSpan sp :
                sb.getSpans(0, sb.length(), android.text.style.BackgroundColorSpan.class)) {
            sb.removeSpan(sp);
        }
        for (android.text.style.StyleSpan sp :
                sb.getSpans(0, sb.length(), android.text.style.StyleSpan.class)) {
            sb.removeSpan(sp);
        }
        for (android.text.style.RelativeSizeSpan sp :
                sb.getSpans(0, sb.length(), android.text.style.RelativeSizeSpan.class)) {
            sb.removeSpan(sp);
        }
        if (st >= 0 && st + step.length() <= sb.length()) {
            int en = st + step.length();
            sb.setSpan(new android.text.style.BackgroundColorSpan(0x333F7DD8), st, en,
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), st, en,
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new android.text.style.RelativeSizeSpan(1.06f), st, en,
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        teachHow.setText(sb);
        // 自动朗读当前步（设备无 TTS 时静默，靠高亮文字也能看）
        if (explainTts != null) {
            explainTts.stop();
            explainTts.speak(step);
        }
    }

    /** 找第 idx 个 step 在全文里的位置（圈号文本可能重复，按出现次序取）。 */
    private static int indexOfOccurrence(String text, String sub, int idx) {
        int from = 0;
        for (int i = 0; i <= idx; i++) {
            int p = text.indexOf(sub, from);
            if (p < 0) return -1;
            if (i == idx) return p;
            from = p + sub.length();
        }
        return -1;
    }

    /**
     * 4.1.3：按这一步的字数算朗读停留时长（中文 TTS 约 4 字/秒），
     * 固定 2600ms 会把长句子的尾巴掐掉——用户反馈"读第一句后面四五个字没读"。
     */
    private static long explainStepDelayMs(String step) {
        if (step == null) return EXPLAIN_STEP_MS;
        int n = step.replaceAll("\\s", "").length();
        long ms = (long) n * 240L + 1000L;   // 每字约 240ms + 1 秒收尾
        if (ms < EXPLAIN_STEP_MS) ms = EXPLAIN_STEP_MS;
        if (ms > 14000L) ms = 14000L;
        return ms;
    }

    /** 排下一步自动高亮；到最后一步就停。 */
    private void scheduleNextStep() {
        explainAutoHandler.removeCallbacksAndMessages(null);
        if (explainSteps == null || explainStepIdx >= explainSteps.length - 1) {
            return;
        }
        long delay = explainStepDelayMs(explainSteps[explainStepIdx]);
        explainAutoHandler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            explainStepIdx++;
            highlightCurrentStep();
            scheduleNextStep();
        }, delay);
    }

    /** 点「再讲一遍」：从头重新自动演示。 */
    private void replayExplain() {
        if (explainSteps == null || explainSteps.length == 0) return;
        explainAutoHandler.removeCallbacksAndMessages(null);
        if (explainTts != null) explainTts.stop();
        explainStepIdx = 0;
        highlightCurrentStep();
        scheduleNextStep();
    }

    /**
     * 4.1.3：「我不会 / 没学过」——改成自定义按钮列表。
     * 根因：原用 AlertDialog.Builder.setItems()，在知守答题锁叠加场景下
     * 列表项不渲染（只剩标题），孩子点「没学过」根本没选中 → 不跳过（用户反馈）。
     * 全工程多处已踩过这个坑，一律用自定义 LinearLayout + 按钮。
     */
    private void showGiveUpDialog() {
        if (answeredThis) return;
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this).create();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        box.setPadding(p, p, p, p);
        TextView title = new TextView(this);
        title.setText("哪一步卡住了？");
        title.setTextSize(18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(KidsUi.INK);
        title.setPadding(0, 0, 0, Ui.dp(this, 10));
        box.addView(title);
        Button b1 = KidsUi.primaryThemed(this, "这题我不会做", KidsUi.CANDY_TEAL, v -> {
            d.dismiss(); doGiveUp("我不会");
        });
        Button b2 = KidsUi.primaryThemed(this, "这个我还没学过", KidsUi.CANDY_TEAL, v -> {
            d.dismiss(); doGiveUp("没学过");
        });
        Button b3 = KidsUi.primaryThemed(this, "再想想", KidsUi.CANDY_BLUE, v -> d.dismiss());
        for (Button b : new Button[]{b1, b2, b3}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48));
            lp.bottomMargin = Ui.dp(this, 8);
            b.setLayoutParams(lp);
            box.addView(b);
        }
        d.setContentView(box);
        if (explainTts != null) {
            try { ThemeKit.apply(d, this); } catch (Throwable ignored) {}
        }
        d.show();
    }

    /**
     * 3.9.32：把「我不会 / 没学过」报给服务端记进学情，然后正常走到下一题。
     * 与答错一样记 is_correct=0（知识点进「还不稳」），但不动 daily_practice 的题目级记忆。
     */
    private void doGiveUp(String kind) {
        if (answeredThis || current < 0 || current >= questions.length()) return;
        answeredThis = true;
        final JSONObject q = questions.optJSONObject(current);
        final String qid = q == null ? "" : q.optString("qid", "");
        if (giveUpBtn != null) giveUpBtn.setEnabled(false);
        new Thread(() -> {
            try {
                JSONObject req = new JSONObject();
                req.put("token", token);
                req.put("qid", qid);
                req.put("kind", kind);
                ConfigSync.challengePost(this, "/api/v1/challenge/skip", req.toString());
            } catch (Throwable ignored) {
            }
            runOnUiThread(() -> {
                // 4.1.3：点「没学过/我不会」= 明确跳过本题，必须清掉答错留下的
                // retryPending 守卫，否则 advanceAfterAnswer 会被 `if(retryPending) return`
                // 挡住，孩子点了没反应（用户反馈"点了没学过没跳过"）。
                retryPending = false;
                hideTeachPanel();
                autoNextHandler.removeCallbacksAndMessages(null);
                autoNextHandler.postDelayed(this::advanceAfterAnswer, 500L);
            });
        }, "give-up").start();
    }

    private void hideTeachPanel() {
        // 4.1.2：关面板时停掉自动演示，防止步骤高亮跑到下一题
        explainAutoHandler.removeCallbacksAndMessages(null);
        if (explainTts != null) {
            explainTts.stop();
        }
        if (teachPanel != null) {
            teachPanel.setVisibility(android.view.View.GONE);
        }
        if (teachDiagram != null) {
            teachDiagram.setVisibility(android.view.View.GONE);
        }
        if (teachDlg != null && teachDlg.isShowing()) {
            try { teachDlg.dismiss(); } catch (Throwable ignored) {}
        }
    }

    /**
     * 3.9.6：把当前题的选项顺序打乱，用于答错后的重练。
     * 只改 dealOrder（展示映射），题干/选项文本/正确答案下标全不动 ——
     * 服务端 answer_key 和交卷判分都认原始下标，所以完全不用改服务端。
     * 保证至少有一个位置变化，避免"换个顺序"却和原来一样。
     */
    private void reshuffleCurrent() {
        if (dealOrder == null || dealOrder.length < 2) {
            return;
        }
        int[] old = dealOrder.clone();
        for (int attempt = 0; attempt < 8; attempt++) {
            java.util.Random rnd = new java.util.Random();
            for (int i = dealOrder.length - 1; i > 0; i--) {
                int j = rnd.nextInt(i + 1);
                int t = dealOrder[i];
                dealOrder[i] = dealOrder[j];
                dealOrder[j] = t;
            }
            boolean changed = false;
            for (int i = 0; i < old.length; i++) {
                if (old[i] != dealOrder[i]) {
                    changed = true;
                    break;
                }
            }
            if (changed) {
                break;
            }
        }
        choices[current] = -1;   // 清掉上次选错的记录，重练算一次新作答
    }

    /**
     * 2.9.70：选完答案后自动进入下一题（或最后一题交卷），不用孩子再点一次。
     *
     * <p>判分是网络请求，回到主线程时再延迟 1.6 秒 —— 留出时间让孩子看清
     * 对错和解析，然后自动翻页。孩子想提前走可以点屏幕（tapToAdvance）。
     */
    private void postAutoNext() {
        if (progressHint != null) {
            progressHint.setText(current == questions.length() - 1 ? "正在交卷…" : "马上进入下一题…");
        }
        autoNextHandler.removeCallbacksAndMessages(null);
        autoNextHandler.postDelayed(this::advanceAfterAnswer, 1600L);
    }

    private void advanceAfterAnswer() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        // BUG1：讲解面板还开着（答错等孩子点「知道了」）时，旧回调绝不能偷偷翻页。
        if (retryPending) {
            return;
        }
        if (current >= questions.length() - 1) {
            submit();
            return;
        }
        next();
    }

    /**
     * 3.9.26：答错后的统一重做调度（选择题 + 书写题共用）。
     * 用户原话："错了的题固定解答页3秒，然后再让孩子回答一次，对了才能下一题"。
     * 解答面板此刻已展开（showTeachPanel / showWriteTeachPanel），先让孩子看满
     * 3 秒，再收起答案、重排选项/清画板重做同一道；答对才前进。
     * 重做上限 3 次，仍错就放行——服务端已把每次答错写进 challenge_answer_details，
     * 错题本（/api/v1/mistakes）天然能查到，不用客户端另存。
     */
    private void scheduleRetry() {
        retryCount++;
        // 4.0.4：不再 3 秒后自动重做同一道（孩子会记住选项位置）。
        // 现在停留在解答页，等孩子自己点「知道了，再练一道」才换同知识点新题。
        retryPending = true;
        retryHandler.removeCallbacksAndMessages(null);   // 撤销旧的定时兜底
        boolean canReplan = GuardState.retryOnWrong(this) && retryCount <= 3;
        if (teachKnowBtn != null) {
            teachKnowBtn.setText(canReplan ? "知道了，再练一道 →" : "知道了，继续下一题 →");
            teachKnowBtn.setVisibility(android.view.View.VISIBLE);
        }
        if (progressHint != null) {
            progressHint.setText(canReplan
                    ? "看懂解析后，点上面按钮再练一道同知识点的题"
                    : "点上面按钮继续下一题");
        }
    }

    /**
     * 4.0.4：孩子点「知道了」——向服务端请求一道同知识点的新题替换当前题，
     * 重新渲染让孩子再做；超过重做上限或没有备用题则放行。
     */
    private void onKnowAndRetry() {
        final boolean canReplan = GuardState.retryOnWrong(this) && retryCount <= 3;
        if (!canReplan) {
            retryPending = false;
            hideTeachPanel();
            postAutoNext();
            return;
        }
        if (teachKnowBtn != null) teachKnowBtn.setEnabled(false);
        if (progressHint != null) progressHint.setText("正在找同知识点的题…");
        final org.json.JSONObject cur = questions == null ? null : questions.optJSONObject(current);
        final String curQid = cur == null ? "" : cur.optString("qid", "");
        final String answerText = lastWrongAnswer;   // 上一道答错时孩子提交的内容（写错题本用）
        new Thread(() -> {
            org.json.JSONObject newQ = null;
            try {
                org.json.JSONObject req = new org.json.JSONObject();
                req.put("token", token);
                req.put("qid", curQid);
                if (answerText != null) req.put("answer", answerText);
                // 4.0.4：把孩子选的/正确答案文本带给服务端写错题本（选项已洗牌，下标不可直接用）
                if (lastWrongAnswer != null) req.put("chosen_text", lastWrongAnswer);
                if (lastWrongCorrect != null) req.put("correct_text", lastWrongCorrect);
                String resp = ConfigSync.challengePost(this,
                        "/api/v1/challenge/next_same_kp", req.toString());
                org.json.JSONObject o = new org.json.JSONObject(resp);
                if (o.optBoolean("ok", false)) newQ = o.optJSONObject("question");
            } catch (Throwable ignored) {
            }
            final org.json.JSONObject replacement = newQ;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                retryPending = false;
                if (teachKnowBtn != null) teachKnowBtn.setEnabled(true);
                hideTeachPanel();
                boolean replaced = false;
                if (replacement != null && questions != null) {
                    // 新题的选项已由服务端洗好，客户端映射重置为恒等
                    try {
                        questions.put(current, replacement);
                        replaced = true;
                    } catch (Throwable ignored) {
                    }
                }
                if (replaced) {
                    if (choices != null && current < choices.length) choices[current] = -1;
                    if (writeAnswers != null && current < writeAnswers.length) writeAnswers[current] = null;
                    dealOrder = null;   // showQuestion(false) 会按新选项数重建恒等映射
                } else {
                    // 没有备用题 / 网络失败：沿用原重做路径（重排同一道），不卡住
                    reshuffleCurrent();
                }
                showQuestion(false);
            });
        }, "next-same-kp").start();
    }

    /**
     * 3.9.11：书写题即时判分。与选择题 judgeAnswer 完全对称，只是把 choice 换成
     * 文本 answer 交给服务端 /api/v1/challenge/answer；服务端回 right_text（正确答案），
     * 教学面板直接用它，不用客户端猜。判分口径服务端统一，客户端无法伪造。
     */
    private void judgeWriteAnswer(int index, String text, android.view.View clicked) {
        org.json.JSONObject q = questions == null ? null : questions.optJSONObject(index);
        if (q == null || token == null || token.isEmpty()) {
            return;
        }
        final String qid = q.optString("qid", "");
        final String submitted = text;
        new Thread(() -> {
            boolean ok = false;
            String rightText = "";
            try {
                org.json.JSONObject req = new org.json.JSONObject();
                req.put("token", token);
                req.put("qid", qid);
                req.put("answer", submitted);
                String resp = ConfigSync.challengePost(this, "/api/v1/challenge/answer",
                        req.toString());
                org.json.JSONObject o = new org.json.JSONObject(resp);
                ok = o.optBoolean("correct", false);
                rightText = o.optString("right_text", "");
            } catch (Throwable ignored) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    retryPending = false;
                    retryHandler.removeCallbacksAndMessages(null);
                    hideTeachPanel();
                    if (nextBtn != null) {
                        nextBtn.setVisibility(android.view.View.VISIBLE);
                        nextBtn.setEnabled(true);
                    }
                    if (progressHint != null) {
                        progressHint.setText("网络不太稳，点下面的「下一题」继续");
                    }
                });
                return;
            }
            final boolean okf = ok;
            final String rt = rightText;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (okf) {
                    if (audio != null) audio.playCorrect();   // 3.9.18：答对音效
                    KidsUi.pop(clicked);
                    combo++;
                    hideTeachPanel();
                    Toast.makeText(this, "答对了！", Toast.LENGTH_SHORT).show();
                    postAutoNext();
                } else {
                    if (audio != null) audio.playWrong();     // 3.9.18：答错音效
                    KidsUi.shake(clicked);
                    combo = 0;
                    heartsLeft = Math.max(0, heartsLeft - 1);
                    updateHearts();
                    showWriteTeachPanel(index, submitted, rt);
                    // 4.0.4：记下这次答错提交的内容，点「知道了」换题时写错题本用
                    lastWrongAnswer = submitted;
                    // Phase2：autoSkipWrong 默认开启时跳过讲解直接换下一题
                    if (GuardState.autoSkipWrong(this)) {
                        retryCount = 0;
                        retryPending = false;
                        postAutoNext();
                    } else {
                        // 4.0.4：停留解答页，等孩子点「知道了，再练一道」才换同知识点新题
                        // （不再 3 秒自动重做同一道）。护心照扣、服务端照记错题。
                        scheduleRetry();
                    }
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
        }, "judge-write").start();
    }

    /** 书写题教学面板：错在哪 / 正确答案（服务端 right_text）/ 解析。 */
    private void showWriteTeachPanel(int index, String chosen, String rightText) {
        if (teachPanel == null) return;
        org.json.JSONObject q = questions == null ? null : questions.optJSONObject(index);
        if (q == null) return;
        String right = rightText == null || rightText.isEmpty() ? "看解析" : rightText;
        // 4.0.4：记下准确文本，点「知道了」换同知识点题时写错题本用
        lastWrongAnswer = chosen;
        lastWrongCorrect = rightText;
        teachWrong.setText("你写的是「" + (chosen.isEmpty() ? "—" : chosen) + "」");
        teachRight.setText("✅ 正确答案：" + right);
        String expl = q.optString("explanation", "").trim();
        if (expl.isEmpty()) {
            expl = "📖 这道题记住：" + right;
        }
        setupExplainSteps(expl);
        renderExplainStep();
        renderDiagram(q);
        teachPanel.setVisibility(android.view.View.VISIBLE);
        if (teachDlg != null && !teachDlg.isShowing()) {
            try { teachDlg.show(); } catch (Throwable ignored) {}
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
                // 2.9.70：判分失败不能静默 —— 否则题目卡住不动，孩子以为坏了。
                // 不知道对错时不能自动翻页，改用「下一题」按钮兜底。
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    retryPending = false;
                    retryHandler.removeCallbacksAndMessages(null);
                    hideTeachPanel();
                    if (nextBtn != null) {
                        nextBtn.setVisibility(android.view.View.VISIBLE);
                        nextBtn.setEnabled(true);
                    }
                    if (progressHint != null) {
                        progressHint.setText("网络不太稳，点下面的「下一题」继续");
                    }
                });
                return;
            }
            final boolean okf = ok;
            final int r = right;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (okf) {
                    if (audio != null) audio.playCorrect();   // 3.9.18：答对音效
                    KidsUi.pop(clicked);
                    combo++;
                    hideTeachPanel();
                    Toast.makeText(this, "答对了！", Toast.LENGTH_SHORT).show();
                    // 2.9.70：答对直接走，不用额外点按钮
                    postAutoNext();
                } else {
                    if (audio != null) audio.playWrong();     // 3.9.18：答错音效
                    KidsUi.shake(clicked);
                    combo = 0;
                    // 扣一颗护心
                    heartsLeft = Math.max(0, heartsLeft - 1);
                    updateHearts();
                    // 答错时把绿色标给正确项，并展开教学面板
                    if (r >= 0 && optBox != null) {
                        for (int disp = 0; disp < optBox.getChildCount(); disp++) {
                            if (dealOrder != null && disp < dealOrder.length
                                    && dealOrder[disp] == r) {
                                optBox.getChildAt(disp).setBackground(
                                        Ui.round(KidsUi.OK_TXT, 12, this));
                                break;
                            }
                        }
                    }
                    showTeachPanel(index, choice, r);
                    // Phase2：autoSkipWrong 默认开启时，答错跳过讲解面板直接换下一题
                    if (GuardState.autoSkipWrong(this)) {
                        retryCount = 0;
                        retryPending = false;
                        postAutoNext();
                    } else {
                        // 3.9.26：答错 → 解答页看满 3 秒 → 收起答案重排选项重做，
                        // 答对才下一题；最多重做 3 次仍错则放行（服务端已记错题本）。
                        scheduleRetry();
                    }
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
        // 3.9.11：书写题没有选项下标，用文本答案判断是否已作答
        if (writeMode) {
            if (writeAnswers == null || current >= writeAnswers.length
                    || writeAnswers[current] == null || writeAnswers[current].isEmpty()) {
                Toast.makeText(this, "先写出答案吧", Toast.LENGTH_SHORT).show();
                return;
            }
        } else if (choices == null || current >= choices.length || choices[current] < 0) {
            Toast.makeText(this, "选一个答案吧", Toast.LENGTH_SHORT).show();
            return;
        }
        // 2.9.70：兜底按钮用过一次就收起来，回到自动翻页的常态
        if (nextBtn != null) {
            nextBtn.setVisibility(android.view.View.GONE);
            nextBtn.setEnabled(false);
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
                            org.json.JSONArray expl, int corrected) {
        // 音乐误触发修复：打完最后一题出结果页时立刻停 BGM，
        // 不能让闯关音乐在结果页/排行榜继续响，也不能留着等「再试一次」时叠加起播。
        if (audio != null) audio.stop();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        if (dailyMode) {
            // 3.9.0：每日练习不判过关，只鼓励「今天练完了」
            title.setText(correct >= total ? "🏆 全对，太棒了！"
                    : (correct * 2 >= total ? "🎉 今天练完啦！" : "💪 练完了，明天再来！"));
            title.setTextColor(correct * 2 >= total ? KidsUi.OK_TXT : KidsUi.CTA_TOP);
        } else {
            title.setText(passed ? "🎉 过关！" : "差一点，再来一次！");
            title.setTextColor(passed ? KidsUi.OK_TXT : KidsUi.BAD_TXT);
        }
        title.setTextSize(26);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setGravity(android.view.Gravity.CENTER);
        box.addView(title);

        // 三颗星（点亮 stars 颗）
        android.view.View starView = KidsUi.starRow(this, stars, 3);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56));
        slp.topMargin = Ui.dp(this, 12);
        box.addView(starView, slp);

        TextView detail = new TextView(this);
        if (dailyMode) {
            detail.setText("今天答对 " + correct + " / " + total + " 题"
                    + (correct >= total ? "\n全部搞定，明天继续 🌟"
                       : "\n做错的题明天会再来找你"));
        } else {
            detail.setText("答对 " + correct + " / " + total
                    + "\n累计闯过 " + levels + " 关");
        }
        // BUG3 4.0.9：如实告诉孩子订正题不算首次分，避免"明明错了一道却全对"的困惑
        if (corrected > 0) {
            detail.append("\n（其中 " + corrected + " 题是订正的，订正不计入首次答对）");
        }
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
                // 4.0.9：讲解文字限高可滚动——原来错题一多就把底部三个按钮挤出屏幕，
                // 家长要往下划才看得到。限高后按钮固定在弹窗底部并排展示。
                android.widget.ScrollView tipScroll = new android.widget.ScrollView(this);
                tipScroll.addView(tips);
                LinearLayout.LayoutParams tsp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 132));
                tsp.topMargin = Ui.dp(this, 6);
                tipScroll.setLayoutParams(tsp);
                box.addView(tipScroll);
            }
        }

        { android.app.AlertDialog _tk = new android.app.AlertDialog.Builder(this)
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
                .setNegativeButton("📕 我的错题本", (d, w) -> showMistakes())
                .create();
ThemeKit.apply(_tk, this); _tk.show(); }

        // 过关时星星依次点亮（纯代码动画，尊重系统"减少动画"设置）
        if (passed && !KidsUi.reduceMotion(this)) {
            starView.setAlpha(0f);
            starView.animate().alpha(1f).setDuration(400).start();
            KidsUi.pop(title);
        }
    }

    /**
     * 3.9.26：孩子端错题本。拉服务端 /api/v1/mistakes（记每一次答错，含重做前的），
     * 让孩子和家长都能回看"我错过的题"。网络失败给明确提示，不静默。
     */
    private void showMistakes() {
        Toast.makeText(this, "正在加载错题本…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String body = null;
            try {
                body = ConfigSync.challengeGet(this, "/api/v1/mistakes?limit=100");
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "错题本加载失败：" + msg,
                        Toast.LENGTH_LONG).show());
                return;
            }
            final String resp = body;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                android.widget.ScrollView sv = new android.widget.ScrollView(this);
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                int pad = Ui.dp(this, 16);
                box.setPadding(pad, pad, pad, pad);
                try {
                    org.json.JSONObject o = new org.json.JSONObject(resp);
                    org.json.JSONArray items = o.optJSONArray("items");
                    TextView head = new TextView(this);
                    head.setText("📕 我的错题本（共 " + o.optInt("count", 0) + " 道）");
                    head.setTextSize(18);
                    head.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    head.setTextColor(KidsUi.INK);
                    box.addView(head);
                    if (items == null || items.length() == 0) {
                        TextView empty = new TextView(this);
                        empty.setText("还没有错题，继续加油！🌟");
                        empty.setTextSize(15);
                        empty.setTextColor(KidsUi.MUTED);
                        empty.setPadding(0, Ui.dp(this, 16), 0, 0);
                        box.addView(empty);
                    } else {
                        for (int i = 0; i < items.length(); i++) {
                            org.json.JSONObject it = items.optJSONObject(i);
                            if (it == null) continue;
                            TextView row = new TextView(this);
                            String line = (i + 1) + ". [" + it.optString("subject", "")
                                    + "·" + it.optString("grade", "") + "] "
                                    + it.optString("stem", "");
                            line += "\n     你答：" + it.optString("chosen", "—")
                                    + "　正确：" + it.optString("correct", "—");
                            String kp = it.optString("kp", "");
                            if (!kp.isEmpty()) line += "\n     知识点：" + kp;
                            row.setText(line);
                            row.setTextSize(14);
                            row.setTextColor(KidsUi.INK);
                            row.setLineSpacing(Ui.dp(this, 2), 1f);
                            row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
                            box.addView(row);
                        }
                    }
                } catch (Exception e) {
                    TextView err = new TextView(this);
                    err.setText("错题本数据异常，稍后再试");
                    err.setTextSize(15);
                    box.addView(err);
                }
                sv.addView(box);
                { android.app.AlertDialog _tk = new android.app.AlertDialog.Builder(this)
                        .setTitle("错题本")
                        .setView(sv)
                        .setPositiveButton("知道了", null)
                        .create();
ThemeKit.apply(_tk, this); _tk.show(); }
            });
        }, "show-mistakes").start();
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
                    // 3.9.11：书写题交文本答案，选择题交原始下标
                    if (writeAnswers != null && writeAnswers[i] != null) {
                        a.put("answer", writeAnswers[i]);
                    } else {
                        a.put("choice", choices[i]);
                    }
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
                // BUG3 4.0.9：订正题数（订正不算首次分，结果页如实展示）
                final int corrected = o.optInt("corrected", 0);
                // 2.9.69：答错讲解（服务端已下发，之前客户端从没用）
                final org.json.JSONArray expl = o.optJSONArray("explanations");
                runOnUiThread(() -> {
                    finished = true;
                    submitting.set(false);
                    // 3.9.3：挣时长模式下按星级差异化奖励（1/2/3 星各值多少分钟）
                    // 直接结算这一局，不再走 noteStarsEarned 的整星累计，
                    // 否则「3 星」和「1 星」拿到一样的时长
                    GuardState.settleStars(this, stars);
                    showResult(passed, correct, total, levels, stars, expl, corrected);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "交卷失败：" + msg,
                        Toast.LENGTH_LONG).show());
            }
        }, "challenge-submit").start();
    }
}
