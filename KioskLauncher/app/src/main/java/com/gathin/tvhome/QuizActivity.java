package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * QuizActivity —— 全屏答题页（遥控器方向键选、确认键提交）。
 *
 * 规则来自家长设定（g32 起代码、注释、UI、文档统一为同一条规则）：
 *   一轮要答对 questions_per_round 道题才放行；答错不计数，先看讲解（tip），
 *   确认后优先出同知识点的下一题，追加同类型题超过 extra_cap 就换一道常规题。
 *   家长输入口令可免答题放行。
 *
 * pass_percent 是历史保留字段，不参与放行判定（旧注释写「答对比例达 pass_percent
 * 才放行」与实现不符，已在 g32 统一）。
 *
 * 返回键被吞掉：孩子不能靠返回键绕过题目，也不能从讲解/结算页退回已答过的题目重复计分。
 */
public class QuizActivity extends Activity {

    // 2.0.0：颜色统一走 Design 令牌（值与原 Color.rgb 完全一致，零视觉变更）。
    private static final int BG = Design.BG;
    /** 出题页是否活着。闸门靠它决定要不要重新拉起——否则每 5 秒重开一次，题目和进度全被重置。 */
    public static volatile boolean alive;
    private static final int CARD = Design.SURFACE;
    private static final int FOCUS = Design.FOCUS;
    private static final int RIGHT = Design.SUCCESS;
    private static final int WRONG = Design.DANGER;
    private static final int TEXT = Design.TEXT;
    private static final int SELECTED = Design.SELECTED;

    private static final int MODE_QUESTION = 0;
    private static final int MODE_EXPLAIN = 1;
    private static final int MODE_RESULT = 2;
    private static final int MODE_PIN = 3;
    private static final int MODE_ADMIN = 4;
    /** 题库彻底取不到题时画明确的错误页，绝不停在上一帧/空白帧。 */
    private static final int MODE_EMPTY = 5;
    /** 2.1.3：判分后的全屏大字反馈页，停留片刻自动跳「下一题 / 讲解页」。 */
    private static final int MODE_FEEDBACK = 6;
    /** 3.9.13：十字布局中心「怎么办」按确认后弹出的「我不会/没学过」二选一页。 */
    private static final int MODE_HELP = 7;
    /** g42/g46：一题出现后至少这么久才认第一次提交。g46 起按题干长度自适应。 */
    private static final long MIN_ANSWER_MS = 1_200L;
    /** 2.1.3：反馈页停留时长。够看清大字、也够 TTS 念完「答对了」，又不至于拖沓。 */
    private static final long FEEDBACK_MS = 900L;

    /** g46：读题时间 = 1.2 秒 + 每字 130ms，上限 8 秒（题干越长留的时间越多）。 */
    private long minAnswerMs() {
        int len = (current == null || current.stem == null) ? 0 : current.stem.length();
        long ms = MIN_ANSWER_MS + len * 130L;
        return Math.min(8_000L, Math.max(MIN_ANSWER_MS, ms));
    }

    private GateState gate;
    private LinearLayout root;
    private int mode = MODE_QUESTION;
    /** 要答对的题数（不是"做几道"）：答错就往后追加，直到答够这个数。 */
    private int target = 5;
    private int correct;
    private int asked;
    private int wrongStreak;
    /** 2.2.12：上键连按计数（兜底打开家长放行口令页，防止菜单键被系统抢走）。 */
    private int upTaps;
    private long upTapAt;
    /** g2.0：连续答对几道（满 3 道给一张免答券）。 */
    private int rightStreak;
    private Questions.Q current;
    private final List<Questions.Q> used = new ArrayList<>();
    /** 两步提交：当前选中但还没交的选项下标。 */
    private int selected = -1;
    private final List<TextView> optionViews = new ArrayList<>();
    private LinearLayout currentRow;
    private TextView confirm;
    private int confirmId;
    private final StringBuilder pinInput = new StringBuilder();
    /** 十格口令：已选中的数字，-1 表示还没选。 */
    private int pinPick = -1;
    /** 2.4.0：口令可能是 1~2 位，按位累积（与 ParentSettingsActivity 同一套判定）。 */
    private final StringBuilder pinBuf = new StringBuilder();
    /** 已输入位的 ● 回显（中性灰，不透露对错）。 */
    private String pinEchoText = "";
    private final List<TextView> pinViews = new ArrayList<>();
    /** g42：本题的选项显示顺序（displayOrder[i] = 原始选项下标），每题重排。 */
    private int[] displayOrder = new int[0];
    /** 正确答案在「显示顺序」里的下标。 */
    private int displayAnswer = 0;
    /** 3.9.13：十字布局「方位 → 显示下标」。下标 0=上 1=左 2=右 3=下，值 -1 表示该方位无选项。 */
    private int[] compassChoice = new int[]{-1, -1, -1, -1};
    /** 本题出现的时刻（elapsedRealtime），用于「点太快不算」的判定。 */
    private long shownAt;
    /** 本题是否已经做过一次「点太快」的判定，避免一直连点永远过不了。 */
    private boolean speedChecked;
    /** g39：口令页失败提示（连错剩余次数），每次重画读它；判锁定走 renderPin 的锁定分支。 */
    private String pinError = "";
    /**
     * g39：口令校验成功后的去向。false（默认）= 直接放行回原应用；true = 进家长管理页
     * （手机管理地址 / 二维码）。只有家长主动点「家长管理」按钮才置 true；短按菜单键进来的
     * 放行页永远是 false，所以单选数字绝不误入管理页。
     */
    private boolean pinForAdmin;
    private String lastKnowledge;
    private boolean lastAnswerRight;
    /** 2.1.3：本题是不是走了「我不会 / 没学过」；非 null 时不算答错、不进讲错文案。 */
    private String lastSkipKind;
    /** 2.1.3：听觉反馈（TTS + 提示音）。onDestroy 里释放。 */
    private AnswerFeedback feedback;
    /**
     * 3.9.20：讲解分步（与手机端 3.9.32 的「分步讲解」同语义）。
     *
     * <p>低识字孩子面对一大段讲解会直接放弃；一次只显示一步、按确认键往下走，
     * 同时把这一步念出来，理解成本就降下来了。数据来源不依赖题库重生成：
     * 有换行就按换行拆，只有一段就按句号/问号/叹号/分号切（每 2 句一步）。
     */
    private String[] explainSteps = new String[0];
    private int explainStep = 0;
    /** 已经为哪道题拆过步骤（换题才重拆，重绘同一题不重置进度）。 */
    private String explainForId = "";
    /** 2.1.3：反馈页的自动跳转 Runnable，换页时先摘掉，防止旧计时器把新题冲掉。 */
    private Runnable feedbackAdvance;
    /**
     * 3.9.28：数学题的分步动画（服务端 anim_for 下发，与服务端 SVG 同一份数据源）。
     * 题目页显示 step 0 的静态题图（不泄露答案），讲解页逐步揭示图形并念讲解词。
     */
    private JSONObject anim;
    /** 讲解页动画当前步（与 explainStep 同坐标系）。 */
    private int animStep;
    /** 讲解页动画是否在自动播放（遥控器可暂停）。 */
    private boolean animPlaying;
    /** 动画自动播放计时器，换页/退出时摘掉。 */
    private Runnable animTimer;
    /** 当前挂载的图形 View（换题/换页时被 root 重建，缓存它便于手动步进时只更新不重建）。 */
    private MathFigureView animFigure;
    private TextView animStepLine;
    private TextView animTip;
    private TextView animGo;
    private TextView animPlayBtn;
    /** 2.1.3：每页两个「逃生口」按钮的引用，供 dispatchKeyEvent 判断焦点。 */
    private TextView skipUnknown;
    private TextView skipNotLearned;
    /** 3.9.13：十字布局中心的「怎么办」入口，按确认进「我不会/没学过」二选一页。 */
    private TextView helpCenter;
    /** 已调过 gate.release()：finish() 触发的 onPause 不能再挂"未答完"标志。 */
    private boolean released;
    /** 进口令页之前的画面，BACK 从口令页原样退回。 */
    private int modeBeforePin = MODE_QUESTION;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        android.util.Log.i("GateDiag", "QUIZ create");
        alive = true;
        gate = GateState.get(this);
        // 2.1.3：听觉反馈（中文 TTS 异步初始化；没引擎时自动降级成系统提示音）。
        feedback = new AnswerFeedback(this);
        // g32：进程刚重建时服务还没 tick 过，先自己读一次配置，否则 target/口令会拿默认值。
        gate.refresh();
        gate.setQuizing(true);
        Questions.all(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        // 2.2.2：48 → 32。1080p 电视上 48dp 上下边距 + 选项行距会把底部
        // 「我不会 / 没学过」挤出屏幕（实测只露出上半截，孩子点不到）。
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);
        setContentView(root);
        // g40：半透明窗口下不再改系统 insets（HIDE_NAVIGATION/IMMERSIVE 会触发底层仍可见窗口
        // 的 SurfaceView 重建，反而把播放器重初始化）；主题的 windowFullscreen 已隐藏状态栏。
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        restoreState(saved);
        if (current == null) {
            nextQuestion();
        } else {
            render();
        }
    }

    /** 配置变化 / 进程重建后恢复进度，绝不让孩子白答的题清零。 */
    private void restoreState(Bundle saved) {
        if (saved == null) {
            return;
        }
        target = Math.max(1, saved.getInt("q_target", 5));
        correct = Math.max(0, saved.getInt("q_correct", 0));
        asked = Math.max(0, saved.getInt("q_asked", 0));
        wrongStreak = Math.max(0, saved.getInt("q_wrong_streak", 0));
        rightStreak = Math.max(0, saved.getInt("q_right_streak", 0));
        mode = saved.getInt("q_mode", MODE_QUESTION);
        lastSkipKind = saved.getString("q_last_skip", null);
        // g39：管理页显示带长期 token 的手机管理地址 + 二维码，绝不能靠 savedInstanceState
        // 直接恢复出来（那是绕过口令的口子，本次「进管理页要过口令」会被架空）。口令页
        // 也不跨进程保留，避免 pinForAdmin 之类的瞬时态残留。重建后一律回落到答题页，
        // 家长要再看地址就重新走「家长管理」入口输一次口令。correct/asked/target 照常恢复，
        // 不让孩子白答的题清零。
        if (mode == MODE_ADMIN || mode == MODE_PIN) {
            mode = MODE_QUESTION;
            modeBeforePin = MODE_QUESTION;
        } else if (mode == MODE_FEEDBACK) {
            // 2.1.3：反馈页是瞬时态，进程重建后定时器已经没了，绝不能停在它上面。
            // 落到讲解页：既不重复答同一题计分，也保留「看讲解」这一步。
            mode = MODE_EXPLAIN;
        }
        pinForAdmin = false;
        pinError = "";
        lastAnswerRight = saved.getBoolean("q_last_right", false);
        released = saved.getBoolean("q_released", false);
        lastKnowledge = saved.getString("q_last_knowledge", null);
        String curId = saved.getString("q_current", "");
        if (!curId.isEmpty()) {
            current = Questions.findById(this, curId);
        }
        String[] ids = saved.getStringArray("q_used");
        if (ids != null) {
            for (String id : ids) {
                Questions.Q q = Questions.findById(this, id);
                if (q != null) used.add(q);
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("q_target", target);
        out.putInt("q_correct", correct);
        out.putInt("q_asked", asked);
        out.putInt("q_wrong_streak", wrongStreak);
        out.putInt("q_right_streak", rightStreak);
        // 2.1.3：反馈页不跨进程恢复，落成它本来要去的讲解页
        // 3.9.13：MODE_HELP（我不会/没学过二选一）同样不跨进程恢复，落回题目页
        int savedMode = mode;
        if (savedMode == MODE_FEEDBACK) savedMode = MODE_EXPLAIN;
        if (savedMode == MODE_HELP) savedMode = MODE_QUESTION;
        out.putInt("q_mode", savedMode);
        out.putString("q_last_skip", lastSkipKind);
        out.putBoolean("q_last_right", lastAnswerRight);
        out.putBoolean("q_released", released);
        out.putString("q_last_knowledge", lastKnowledge);
        out.putString("q_current", current == null ? "" : current.id);
        String[] ids = new String[used.size()];
        for (int i = 0; i < used.size(); i++) {
            ids[i] = used.get(i).id;
        }
        out.putStringArray("q_used", ids);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // singleTop：被心跳重新拉到前台时复用本实例，进度不丢；没题时补画错误页，不留白屏。
        alive = true;
        if (current == null) {
            nextQuestion();
        }
    }

    /** 取下一题；题库非空时 Questions.pick 保证不返回 null，空池也有兜底。 */
    private void nextQuestion() {
        mode = MODE_QUESTION;
        selected = -1;
        // 3.9.19：本轮题量 = 家长设的题数 + 欠着的加练题（最多 2 道，取时即扣）。
        target = Math.max(1, gate.questionsPerRound()) + gate.takeRoundDebt();
        current = Questions.pick(this, gate, used, lastKnowledge);
        if (current == null) {
            // 题库真的空了：画明确的诊断页 + 家长放行入口，绝不 return 留空白帧死锁。
            android.util.Log.e("GateDiag", "QUIZ bank empty -> 画错误页，保持锁定等家长处理");
            mode = MODE_EMPTY;
            render();
            return;
        }
        used.add(current);
        asked++;
        android.util.Log.i("GateDiag", "Q " + current.id + " subject=" + current.subject
                + " answer=" + current.answer + " of " + current.options.size()
                + " (已答对 " + correct + "/" + target + ", 第 " + asked + " 题)");
        render();
    }

    private void render() {
        // 2.1.3：换页先撤销上一页的自动跳转计时器。否则反馈页的 900ms 定时器
        // 会在孩子已经进入下一题后突然再跳一次，把新题冲掉（QA 点名的头号回归风险）。
        if (feedbackAdvance != null) {
            root.removeCallbacks(feedbackAdvance);
            feedbackAdvance = null;
        }
        // 3.9.28：动画计时器与图形缓存同样要在换页时摘掉，否则旧计时器会把新题冲掉。
        if (animTimer != null) {
            root.removeCallbacks(animTimer);
            animTimer = null;
        }
        animFigure = null;
        animStepLine = null;
        animTip = null;
        animGo = null;
        animPlayBtn = null;
        // g32：每次重画先清掉上一题的控件引用。旧版 optionViews 从不 clear，
        // 第二题起焦点链指向已 detach 的旧 View，遥控器方向键选不动，还可能越界。
        optionViews.clear();
        confirm = null;
        skipUnknown = null;
        skipNotLearned = null;
        helpCenter = null;
        root.removeAllViews();
        // g35：入口先验题。设备实测 FATAL「IndexOutOfBoundsException: Index: 1, Size: 1」
        // 是在 render 里按 current.options 建控件时抛的；坏题（选项 < 2、answer 越界）
        // 会让答题页每弹必崩 → 孩子点任何应用都崩一次退一次，观感就是「打开应用就退」。
        // 这里先把它降级成题库异常页：页面明确、能求助、不崩。
        if (mode == MODE_QUESTION || mode == MODE_EXPLAIN) {
            if (current == null || current.options == null || current.options.size() < 2
                    || current.answer < 0 || current.answer >= current.options.size()) {
                android.util.Log.e("GateDiag", "QUIZ bad question id="
                        + (current == null ? "null" : current.id)
                        + " opts=" + (current == null || current.options == null
                                ? -1 : current.options.size())
                        + " ans=" + (current == null ? -1 : current.answer)
                        + " mode=" + mode);
                mode = MODE_EMPTY;   // 走题库异常页，页面明确、能求助，不崩
            }
        }
        // g35：低频取证 —— 下次 diag 一眼看出画的是哪个分支、选项几个、答案第几个。
        android.util.Log.i("GateDiag", "QUIZ render mode=" + mode + " opts="
                + (current == null || current.options == null ? -1 : current.options.size()) + " ans="
                + (current == null ? -1 : current.answer));
        try {
            switch (mode) {
                case MODE_QUESTION: renderQuestion(); break;
                case MODE_HELP: renderHelp(); break;
                case MODE_FEEDBACK: renderFeedback(); break;
                case MODE_EXPLAIN: renderExplain(); break;
                case MODE_RESULT: renderResult(); break;
                case MODE_ADMIN: renderAdmin(); break;
                case MODE_EMPTY: renderEmpty(); break;
                default: renderPin(); break;
            }
        } catch (Throwable t) {
            // g35 兜底：任何一页画崩都不能让 FATAL 冒到系统 —— 一旦 FATAL，系统杀进程，
            // 心跳把桌面临时拉不起来，孩子看到的就是「点了应用就退」。
            android.util.Log.e("GateDiag", "QUIZ render 崩了，转错误页", t);
            AppCrash.record(this, "QuizActivity.render", t);
            mode = MODE_EMPTY;
            try {
                root.removeAllViews();
                renderEmpty();
            } catch (Throwable fatal) {
                // renderEmpty 自己也炸（资源系统已坏等）：只剩一条路——收摊关页并放掉锁定标志。
                android.util.Log.e("GateDiag", "QUIZ renderEmpty 也崩了，finish", fatal);
                try {
                    gate.setQuizing(false);
                } catch (Throwable ignored) {
                    // 收尾路径，不能再抛
                }
                finish();
            }
        }
    }

    /** 口令过了才给看手机管理地址（地址里带口令，不能摆在首页）。 */
    private void renderAdmin() {
        addHeader("家长管理");

        // g37：地址 + 提示 + 版本 在左列，二维码在右列；横向排布，二维码编不出就只留文字（不崩）。
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(36);
        row.setLayoutParams(rp);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView url = new TextView(this);
        url.setText(gate.adminUrl());
        url.setTextColor(TEXT);
        url.setTextSize(34);
        url.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        up.topMargin = dp(12);
        url.setLayoutParams(up);
        left.addView(url);
        TextView tip = new TextView(this);
        tip.setText("手机连同一个 WiFi，浏览器打开上面这个地址就能改规则、导题库、看记录");
        tip.setTextColor(Design.TEXT_DIM);
        tip.setTextSize(22);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(16);
        tip.setLayoutParams(tp);
        left.addView(tip);

        TextView ver = new TextView(this);
        ver.setText("版本 " + BuildConfig.VERSION_NAME);
        ver.setTextColor(Design.TEXT_DIM);
        ver.setTextSize(20);
        ver.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.topMargin = dp(10);
        ver.setLayoutParams(vp);
        left.addView(ver);

        row.addView(left);

        Bitmap qr = QrBitmap.encode(gate.adminUrl(), 360);
        if (qr != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(qr);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setAdjustViewBounds(true);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                    dp(360), ViewGroup.LayoutParams.WRAP_CONTENT);
            ip.leftMargin = dp(24);
            iv.setLayoutParams(ip);
            row.addView(iv);
        }
        root.addView(row);

        TextView go = option("确认键：免答题，回去看电视");
        go.setOnClickListener(v -> {
            released = true;
            gate.release();
            finish();
        });
        root.addView(go);
        root.post(go::requestFocus);
    }

    /** 题库异常页：看得懂、能求助、能退出，但退出不放行（心跳会立刻补弹）。 */
    private void renderEmpty() {
        addHeader("题库暂时取不到题");
        TextView big = new TextView(this);
        big.setText("题库 " + Questions.COUNT + " 题，但按当前设置一道都抽不到\n"
                + "请家长在「家长设置」或手机管理页把「已学到第几单元」调到 1 以上");
        big.setTextColor(WRONG);
        big.setTextSize(34);
        big.setLineSpacing(dp(10), 1f);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(10);
        big.setLayoutParams(bp);
        root.addView(big);
        TextView parent = option("确认键：家长口令放行");
        parent.setOnClickListener(v -> {
            modeBeforePin = MODE_EMPTY;
            mode = MODE_PIN;
            pinPick = -1;
            pinBuf.setLength(0);
            pinEchoText = "";
            pinForAdmin = false;   // g39：题库异常页进的也是「放行」口令页
            pinError = "";
            render();
        });
        root.addView(parent);
        TextView retry = option("确认键：重新抽题");
        retry.setOnClickListener(v -> nextQuestion());
        root.addView(retry);
        root.post(parent::requestFocus);
    }

    private void renderQuestion() {
        optionViews.clear();
        selected = -1;
        // 3.9.13：每道题先清空方位映射，避免上一题 4 选项、本题 2 选项时
        // 残留的槽位指向不存在的下标（compassCell 会越界）。
        for (int d = 0; d < compassChoice.length; d++) {
            compassChoice[d] = -1;
        }
        shownAt = android.os.SystemClock.elapsedRealtime();
        speedChecked = false;
        // g42：选项每次打乱顺序。旧版顺序固定且默认选中第一格，孩子连点「A」就能碰对。
        int n = current.options.size();
        displayOrder = new int[n];
        for (int i = 0; i < n; i++) {
            displayOrder[i] = i;
        }
        java.util.Random rnd = new java.util.Random();
        for (int i = n - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int t = displayOrder[i];
            displayOrder[i] = displayOrder[j];
            displayOrder[j] = t;
        }
        displayAnswer = 0;
        for (int i = 0; i < n; i++) {
            if (displayOrder[i] == current.answer) {
                displayAnswer = i;
            }
        }
        // g2.0：把「还差几道」和星星摆在最显眼处——1.0 只写「已答对 0/1」，孩子不知道还要多久。
        int left = Math.max(0, target - correct);
        addHeader("还差 " + left + " 道就能继续看　★ " + gate.stars()
                + "　第 " + asked + " 题 · " + current.subject
                + "　今天已看 " + gate.todayWatchedMinutes() + " 分钟");
        // 2.2.0：加一条进度条。只写「还差 3 道」是数字，进度条是「看得见在往前走」——
        // 对孩子来说后者才是激励，前者只是倒计时。
        addProgress();
        TextView stemView = addStem(current.stem);

        // 3.9.28：有动画题就先画题目图（step 0，只画题、不含答案），再排选项。
        // 题图占一屏高度，题干字号同步降到 34sp，避免 720p 电视上把选项挤出屏外。
        anim = currentAnim(current);
        animPlaying = false;
        if (anim != null) {
            stemView.setTextSize(34);
            animFigure = makeFigure(anim, figureHeightDp(260, 180));
            animFigure.setStep(0, false);
            root.addView(animFigure);
        }

        // g2.0：有免答券就给一个显式入口——连续答对 3 道攒下来的，孩子能自己用掉。
        if (gate.freePasses() > 0) {
            TextView usePass = option("用免答券直接看（剩 " + gate.freePasses() + " 张）");
            usePass.setTextSize(22);
            usePass.setOnClickListener(v -> {
                if (gate.useFreePass()) {
                    android.util.Log.i("GateDiag", "FREEPASS used -> release");
                    released = true;
                    gate.release();
                    finish();
                }
            });
            root.addView(usePass);
        }

        // 3.9.13：十字布局。方向键 ↑↓←→ 各对应一个方位选项，一步直接提交；
        // 中心「怎么办」初始聚焦，按确认进「我不会 / 没学过」二选一。
        // 关键：方位槽位 k（0上 1左 2右 3下）就是 displayOrder 的下标，
        // answer(k) 与 displayAnswer 同坐标系 —— 孩子按看到的方位点，判分绝不会错位。
        // （旧版 2×2 row-major 把答案按下标排在 A左上/B右上/C左下/D右下，
        //   方向键却映射 ↑=B、↓=C，方位与字母对不上 → 2×7 选对判错，本次修掉。）
        int[] slotDir = {0, 1, 2, 3};   // 分配顺序：上、左、右、下
        int slots = Math.min(4, n);
        for (int k = 0; k < slots; k++) {
            compassChoice[slotDir[k]] = k;
        }

        TextView upCell = compassCell(0);
        TextView leftCell = compassCell(1);
        TextView rightCell = compassCell(2);
        TextView downCell = compassCell(3);
        TextView center = compassCenter();

        LinearLayout cross = new LinearLayout(this);
        cross.setOrientation(LinearLayout.VERTICAL);
        cross.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(cross);

        // 上排：留白 | 上 | 留白
        LinearLayout upRow = compassRow();
        upRow.addView(compassSpacer());
        upRow.addView(upCell);
        upRow.addView(compassSpacer());
        cross.addView(upRow);
        // 中排：左 | 中心(怎么办) | 右
        LinearLayout midRow = compassRow();
        midRow.addView(leftCell);
        midRow.addView(center);
        midRow.addView(rightCell);
        cross.addView(midRow);
        // 下排：留白 | 下 | 留白
        LinearLayout downRow = compassRow();
        downRow.addView(compassSpacer());
        downRow.addView(downCell);
        downRow.addView(compassSpacer());
        cross.addView(downRow);

        // 焦点导航：中心向四方位，各方位回到中心。即使 dispatchKeyEvent 直接提交，
        // 焦点高亮也跟着方位走，遥控器与画面完全一致。
        int hId = center.getId();
        center.setNextFocusUpId(upCell.getId());
        center.setNextFocusLeftId(leftCell.getId());
        center.setNextFocusRightId(rightCell.getId());
        center.setNextFocusDownId(downCell.getId());
        upCell.setNextFocusDownId(hId);
        leftCell.setNextFocusRightId(hId);
        rightCell.setNextFocusLeftId(hId);
        downCell.setNextFocusUpId(hId);

        TextView foot = small("方向键 ↑ ↓ ← → 直接选答案　·　中间按确认 = 我不会 / 没学过");
        root.addView(foot);
        // 初始焦点在中心「怎么办」：此时按确认 = 我不会/没学过二选一。
        root.post(() -> {
            if (helpCenter != null) {
                helpCenter.requestFocus();
            }
        });
    }

    private LinearLayout compassRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return r;
    }

    private TextView compassSpacer() {
        TextView s = new TextView(this);
        s.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        return s;
    }

    /** 某个方位的选项格。dir：0=上 1=左 2=右 3=下；返回 -1 方位时给一个不可点的占位格。 */
    private TextView compassCell(int dir) {
        int k = compassChoice[dir];
        if (k < 0) {
            TextView blank = new TextView(this);
            blank.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            return blank;
        }
        String arrow = dir == 0 ? "↑ " : dir == 1 ? "← " : dir == 2 ? "→ " : "↓ ";
        TextView t = new TextView(this);
        t.setText(arrow + current.options.get(displayOrder[k]));
        t.setTextColor(TEXT);
        t.setTextSize(30);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(14), dp(12), dp(14));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(paint(CARD));
        t.setId(View.generateViewId());
        t.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f));
        optionViews.add(t);
        final int choice = k;
        t.setOnClickListener(v -> answer(choice));
        t.setOnFocusChangeListener((v, focused) -> {
            v.setBackground(paint(focused ? FOCUS : CARD));
            if (focused) {
                selected = choice;
            }
        });
        return t;
    }

    /** 中心「怎么办」格：按确认进二选一页。 */
    private TextView compassCenter() {
        TextView c = new TextView(this);
        c.setText("❓ 怎么办");
        c.setTextColor(TEXT);
        c.setTextSize(26);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(10), dp(14), dp(10), dp(14));
        c.setFocusable(true);
        c.setClickable(true);
        c.setBackground(paint(Design.SURFACE_2));
        c.setId(View.generateViewId());
        c.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f));
        c.setOnClickListener(v -> { mode = MODE_HELP; render(); });
        c.setOnFocusChangeListener((v, focused) ->
                v.setBackground(paint(focused ? FOCUS : Design.SURFACE_2)));
        helpCenter = c;
        return c;
    }

    /** 中心「怎么办」按确认后的二选一页：我不会 / 没学过；另有返回题目入口。 */
    private void renderHelp() {
        addHeader("没关系，选一个继续");
        TextView q = new TextView(this);
        q.setText("不会做，还是没学过？");
        q.setTextColor(TEXT);
        q.setTextSize(34);
        q.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qp.topMargin = dp(24);
        q.setLayoutParams(qp);
        root.addView(q);

        skipUnknown = skipOption("我不会（看讲解）");
        skipNotLearned = skipOption("没学过（换一道）");
        int uid = View.generateViewId();
        int nid = View.generateViewId();
        skipUnknown.setId(uid);
        skipNotLearned.setId(nid);
        skipUnknown.setOnClickListener(v -> skipAnswer(StatsStore.SKIP_UNKNOWN));
        skipNotLearned.setOnClickListener(v -> skipAnswer(StatsStore.SKIP_NOT_LEARNED));
        skipUnknown.setNextFocusRightId(nid);
        skipNotLearned.setNextFocusLeftId(uid);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(skipUnknown);
        row.addView(skipNotLearned);
        root.addView(row);

        TextView back = option("返回题目");
        int bid = View.generateViewId();
        back.setId(bid);
        back.setOnClickListener(v -> { mode = MODE_QUESTION; render(); });
        root.addView(back);
        // 二选一页方向键走系统焦点搜索（dispatchKeyEvent 只在 MODE_QUESTION 拦方向键）：
        // ←→ 在「我不会 / 没学过」间切，↓ 到「返回题目」，↑ 回到「我不会」。
        skipUnknown.setNextFocusDownId(bid);
        skipNotLearned.setNextFocusDownId(bid);
        back.setNextFocusUpId(uid);
        root.post(skipUnknown::requestFocus);
    }

    /** 第一步：只选中，不提交。 */
    private void select(int choice) {
        if (current == null) return;
        selected = choice;
        paintOptions();
    }

    /** 第二步：在"确定"上按下去才真正交卷。 */
    private void submit() {
        if (selected < 0) {
            if (confirm != null) {
                confirm.setText("先用方向键选中一个选项");
            }
            return;
        }
        answer(selected);
    }

    private void paintOptions() {
        if (current == null) return;
        for (int i = 0; i < optionViews.size() && i < current.options.size(); i++) {
            TextView t = optionViews.get(i);
            String raw = current.options.get(i);
            t.setText((char) ('A' + i) + ". " + raw);
            t.setSelected(i == selected);
            if (i == selected) {
                t.setBackground(paint(SELECTED));
            } else if (t.isFocused()) {
                t.setBackground(paint(FOCUS));
            } else {
                t.setBackground(paint(CARD));
            }
        }
        if (confirm != null) {
            confirm.setText(selected < 0 ? "用方向键选中一个，再移到这里按确定"
                    : "确定提交：" + (char) ('A' + selected));
        }
    }

    /**
     * 2.1.3：判分后的全屏反馈页。
     *
     * <p>三层反馈一起上，解决「正确和错误反馈不明显」：
     * ① 64sp 超大字 + 整块配色底（3 米外一眼可见）；② 语音念「答对了 / 答错了」；
     * ③ 系统提示音（没装中文 TTS 的电视也一定响）。
     *
     * <p>停留 {@link #FEEDBACK_MS} 后**自动前进**，孩子不用再按一次确认键：
     * 答对 → 下一题（答够则结算页）；答错 / 我不会 / 没学过 → 讲解页。
     */
    private void renderFeedback() {
        final boolean right = lastAnswerRight && lastSkipKind == null;
        final boolean skip = lastSkipKind != null;
        String title;
        String sub;
        int bg;
        if (right) {
            title = "✓ 答对了！";
            sub = encourageOnRight();
            bg = Design.SELECTED;
        } else if (skip) {
            title = StatsStore.SKIP_NOT_LEARNED.equals(lastSkipKind)
                    ? "这题还没学过" : "不会也没关系";
            sub = "先看一遍讲解，等学到了再答";
            bg = Design.AMBER_BG;
        } else {
            title = "✗ 答错了";
            sub = "别急，看一遍讲解就会了";
            bg = Design.DANGER;
        }
        TextView big = new TextView(this);
        big.setText(title);
        big.setTextColor(TEXT);
        big.setTextSize(64);
        big.setTypeface(Typeface.DEFAULT_BOLD);
        big.setGravity(Gravity.CENTER);
        big.setPadding(dp(36), dp(60), dp(36), dp(60));
        big.setBackground(Design.round(this, bg, Design.R_LG));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(60);
        big.setLayoutParams(bp);
        root.addView(big);

        TextView line = new TextView(this);
        line.setText(sub);
        line.setTextColor(right ? Design.SUCCESS : Design.TEXT_DIM);
        line.setTextSize(30);
        line.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(28);
        line.setLayoutParams(sp);
        root.addView(line);

        TextView left = new TextView(this);
        left.setText("还差 " + Math.max(0, target - correct) + " 道就能继续看");
        left.setTextColor(Design.TEXT_FAINT);
        left.setTextSize(24);
        left.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(18);
        left.setLayoutParams(lp2);
        root.addView(left);

        feedbackAdvance = () -> {
            feedbackAdvance = null;
            // 进程已结束、或期间已被别处改了画面：绝不覆盖新题
            if (isFinishing() || mode != MODE_FEEDBACK) {
                return;
            }
            if (right && correct >= target) {
                mode = MODE_RESULT;
                render();
            } else if (right) {
                // nextQuestion() 内部会 renderQuestion()，那里重置 shownAt / speedChecked，
                // 所以下一题的「点太快」闸门会重新生效，不会被上一题的状态带过去。
                nextQuestion();
            } else {
                mode = MODE_EXPLAIN;
                render();
            }
        };
        root.postDelayed(feedbackAdvance, FEEDBACK_MS);
    }

    /**
     * 3.9.20：把讲解拆成不多于 6 步。
     *
     * <p>优先按换行（题库里本来就有分步数据的直接用）；只有一段时按句末标点切，
     * 每 2 句一步 —— 让「一大段」变成「两三行」，低识字孩子跟得上。
     * 念出来和屏幕上是同一份文字，不做改写（讲解内容必须与题库一致）。
     */
    private String[] splitExplainSteps(String tip) {
        if (tip == null) {
            return new String[0];
        }
        String t = tip.replace("\r\n", "\n").replace("\\n", "\n").trim();
        if (t.isEmpty()) {
            return new String[0];
        }
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (String part : t.split("\n")) {
            String line = part.trim();
            if (!line.isEmpty()) {
                lines.add(line);
            }
        }
        if (lines.size() >= 2) {
            return lines.size() <= 6
                    ? lines.toArray(new String[0])
                    : new String[]{lines.get(0)};
        }
        // 单段：按句末标点切，每 2 句一步
        java.util.List<String> sents = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            cur.append(c);
            if (c == '。' || c == '！' || c == '？' || c == '；'
                    || c == '.' || c == '!' || c == '?' || c == ';') {
                String one = cur.toString().trim();
                if (!one.isEmpty()) {
                    sents.add(one);
                }
                cur.setLength(0);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) {
            sents.add(tail);
        }
        if (sents.size() <= 1) {
            return new String[]{t};
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < sents.size(); i += 2) {
            String merged = sents.get(i) + (i + 1 < sents.size() ? sents.get(i + 1) : "");
            out.add(merged);
            if (out.size() >= 6) {
                break;
            }
        }
        return out.toArray(new String[0]);
    }

    /** 3.9.20：确认键在讲解页的动作——还有下一步就推进，最后一步才进下一题。 */
    private void advanceExplainOrNext() {
        if (explainStep + 1 < explainSteps.length) {
            if (anim != null) {
                // 手动步进后自动播放停住（按钮文字随 renderExplain 重建为「播放」）。
                animPlaying = false;
                stopAnimTimer();
            }
            explainStep++;
            android.util.Log.i("GateDiag", "EXPLAIN step " + explainStep + "/"
                    + explainSteps.length);
            if (feedback != null) {
                feedback.say(explainSteps[explainStep]);
            }
            render();
            return;
        }
        if (correct >= target) {
            mode = MODE_RESULT;
            render();
        } else {
            nextQuestion();
        }
    }

    private void renderExplain() {
        anim = currentAnim(current);
        // 3.9.20：进讲解页时按题拆步（同一题重绘不重置，换题才重拆），并朗读第一步。
        if (current != null && !nvl(current.id).equals(explainForId)) {
            explainForId = nvl(current.id);
            // 3.9.28：有动画题时，讲解步直接用 anim.steps[].say（句句贴着图形变化），
            // 没有动画就退回原来的 tip 按句拆分，绝不改变既有行为。
            anim = currentAnim(current);
            String[] animSay = animSteps(anim);
            explainSteps = animSay != null ? animSay : splitExplainSteps(current.tip);
            explainStep = 0;
            animStep = 0;
            animPlaying = false;
            if (explainSteps.length > 0 && feedback != null) {
                feedback.say(explainSteps[0]);
                android.util.Log.i("GateDiag", "EXPLAIN steps=" + explainSteps.length
                        + (anim != null ? " anim=" + animStepCount(anim) : ""));
            }
        }
        // 3.9.28：有动画时整页套 ScrollView（内容多，小屏电视不滚会把「下一题」按钮挤出屏幕）。
        // render 期间临时把 root 指向 ScrollView 里的 content，让后面的 addHeader/addStem/
        // option 原样落到 content 上；finally 一定恢复，兜底路径仍拿得到真正的外层 root。
        LinearLayout explainOuter = root;
        if (anim != null) {
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            sv.addView(content, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            explainOuter.addView(sv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root = content;
        }
        try {
        boolean right = lastAnswerRight;
        // 2.1.3：走「我不会 / 没学过」进来的，不能说「答错了」——它不是错。
        String head;
        if (lastSkipKind != null) {
            head = StatsStore.SKIP_NOT_LEARNED.equals(lastSkipKind)
                    ? "这题还没学到，先看一遍讲解" : "不会也没关系，看一遍讲解";
        } else {
            head = right ? encourageOnRight() : "答错了，看一遍讲解";
        }
        // 2.2.0：答对给正反馈（连对越多话越热），答错先接住情绪再讲题。
        addHeader(head);
        if (current != null) {
            TextView stem = addStem(current.stem);
            if (anim != null) stem.setTextSize(34);
            // 3.9.28：讲解页在题干下面挂上图形动画，起始步 = 当前讲解步。
            if (anim != null) {
                animFigure = makeFigure(anim, figureHeightDp(300, 190));
                animStep = Math.min(explainStep, Math.max(0, animStepCount(anim) - 1));
                animFigure.setStep(animStep, false);
                root.addView(animFigure);
            }
            TextView ans = new TextView(this);
            ans.setText("正确答案：" + current.options.get(current.answer));
            ans.setTextColor(current.options.size() == 2 ? TEXT : RIGHT);
            ans.setTextSize(30);
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ap.topMargin = dp(28);
            ans.setLayoutParams(ap);
            root.addView(ans);
            if (!right) {
                TextView cheer = new TextView(this);
                cheer.setText(lastSkipKind != null
                        ? "没学过不是错，看懂这一点就够本了。" : encourageOnWrong());
                cheer.setTextColor(Design.SUCCESS);
                cheer.setTextSize(26);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cp.topMargin = dp(16);
                cheer.setLayoutParams(cp);
                root.addView(cheer);
            }
            // 3.9.20：分步讲解——每次只显示一步，并把这一步念出来。
            // explainSteps 在进讲解页时算好（nextQuestion/answer 里重置 explainStep）。
            if (explainSteps.length > 0) {
                int idx = Math.max(0, Math.min(explainStep, explainSteps.length - 1));
                if (explainSteps.length > 1) {
                    TextView stepLine = new TextView(this);
                    stepLine.setText("讲解 " + (idx + 1) + "/" + explainSteps.length);
                    stepLine.setTextColor(Design.SUCCESS);
                    stepLine.setTextSize(24);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    slp.topMargin = dp(20);
                    stepLine.setLayoutParams(slp);
                    root.addView(stepLine);
                    animStepLine = stepLine;
                }
                TextView tip = new TextView(this);
                tip.setText(explainSteps[idx]);
                tip.setTextColor(TEXT);
                tip.setTextSize(30);
                tip.setLineSpacing(dp(12), 1f);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tp.topMargin = dp(14);
                tip.setLayoutParams(tp);
                root.addView(tip);
                animTip = tip;
            }
        }
        boolean moreSteps = explainStep + 1 < explainSteps.length;
        String goText;
        if (moreSteps) {
            goText = "确认键：下一步（" + (explainStep + 2) + "/" + explainSteps.length + "）";
        } else {
            goText = right ? "确认键：下一题"
                    : (lastSkipKind != null ? "确认键：看完了，换一道"
                            : "确认键：弄懂了，再做一道同类型的");
        }
        TextView go = option(goText);
        go.setOnClickListener(v -> advanceExplainOrNext());
        root.addView(go);
        animGo = go;
        if (anim != null) {
            // 3.9.28：动画控制条（重播/上一步/播放/下一步）。遥控器左右键移动、确认键点击。
            // 不做进页自动播放：图形要等孩子看，避免没人看时图自己动完。
            LinearLayout ctrl = new LinearLayout(this);
            ctrl.setOrientation(LinearLayout.HORIZONTAL);
            ctrl.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            ctrl.addView(animButton("重播", v -> {
                pauseAutoPlay();
                animStep = 0;
                if (animFigure != null) animFigure.setStep(0, false);
                updateAnimSay();
            }));
            ctrl.addView(animButton("上一步", v -> {
                pauseAutoPlay();
                stepAnim(-1);
            }));
            animPlayBtn = animButton(animPlaying ? "暂停" : "播放", v -> {
                animPlaying = !animPlaying;
                if (animPlaying && animStep + 1 >= Math.max(1, animStepCount(anim))) {
                    // 已在最后一步按「播放」= 从头重播。
                    animStep = 0;
                    if (animFigure != null) animFigure.setStep(0, false);
                    updateAnimSay();
                }
                animPlayBtn.setText(animPlaying ? "暂停" : "播放");
                if (animPlaying) autoPlayAnim(); else stopAnimTimer();
            });
            ctrl.addView(animPlayBtn);
            ctrl.addView(animButton("下一步", v -> {
                pauseAutoPlay();
                stepAnim(1);
            }));
            root.addView(ctrl);
            root.post(animPlayBtn::requestFocus);
        } else {
            root.post(go::requestFocus);
        }
        } finally {
            root = explainOuter;
        }
    }

    /** 3.9.28：动画控制按钮（遥控器可聚焦、可点击）。 */
    private TextView animButton(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(TEXT);
        t.setTextSize(26);
        t.setPadding(dp(20), dp(14), dp(20), dp(14));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(paint(CARD));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.leftMargin = dp(6);
        p.rightMargin = dp(6);
        t.setLayoutParams(p);
        t.setOnFocusChangeListener((v, focused) ->
                v.setBackground(paint(focused ? FOCUS : CARD)));
        t.setOnClickListener(l);
        return t;
    }

    /** 3.9.28：动画前进/后退一步，图形与讲解文字一起换。 */
    private void stepAnim(int delta) {
        int count = Math.max(1, animStepCount(anim));
        int next = Math.max(0, Math.min(count - 1, animStep + delta));
        if (next == animStep) return;
        animStep = next;
        if (animFigure != null) animFigure.setStep(animStep, true);
        updateAnimSay();
    }

    /** 3.9.28：动画步进后更新文字讲解与步数（只换文字，不重建页面，避免丢焦点）。 */
    private void updateAnimSay() {
        if (anim == null || animStep >= explainSteps.length) return;
        explainStep = animStep;
        if (animTip != null) {
            animTip.setText(explainSteps[animStep]);
            if (animStepLine != null) {
                animStepLine.setText("讲解 " + (animStep + 1) + "/" + explainSteps.length);
            }
            if (feedback != null) {
                feedback.say(explainSteps[animStep]);
            }
        }
        if (animGo != null && explainStep + 1 < explainSteps.length) {
            animGo.setText("确认键：下一步（" + (animStep + 2) + "/" + explainSteps.length + "）");
        }
    }

    /** 3.9.28：自动播放模式——念完当前步，等一会儿自动前进，到底自动停。 */
    private void autoPlayAnim() {
        stopAnimTimer();
        animTimer = new Runnable() {
            @Override
            public void run() {
                if (!animPlaying || anim == null || animFigure == null) return;
                if (animStep + 1 < Math.max(1, animStepCount(anim))) {
                    stepAnim(1);
                    int len = animStep < explainSteps.length ? explainSteps[animStep].length() : 10;
                    root.postDelayed(this, 2200L + Math.min(8000L, len * 130L));
                } else {
                    animPlaying = false;
                    if (animPlayBtn != null) animPlayBtn.setText("重播");
                }
            }
        };
        root.postDelayed(animTimer, 1200L);
    }

    private void stopAnimTimer() {
        if (animTimer != null) {
            root.removeCallbacks(animTimer);
            animTimer = null;
        }
    }

    /** 3.9.28：手动操作时停掉自动播放并同步按钮文字。 */
    private void pauseAutoPlay() {
        animPlaying = false;
        stopAnimTimer();
        if (animPlayBtn != null) animPlayBtn.setText("播放");
    }


    private void renderResult() {
        boolean ok = correct >= target;
        addHeader("一共做了 " + asked + " 题，答对 " + correct + " 题（要求答对 " + target + " 题）");
        TextView big = new TextView(this);
        big.setText(ok ? "答够了，可以继续看" : "还差 " + (target - correct) + " 题");
        if (!ok) {
            // 2.2.0：差几道的时候不要只剩一个冷数字，给一句「就快到了」。
            TextView soon = new TextView(this);
            soon.setText(correct > 0 ? "已经对了 " + correct + " 道，就差一点。" : "先弄懂一道，就开张了。");
            soon.setTextColor(Design.TEXT_DIM);
            soon.setTextSize(26);
            soon.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sp2.topMargin = dp(14);
            soon.setLayoutParams(sp2);
            root.addView(soon);
        }
        big.setTextColor(ok ? RIGHT : WRONG);
        big.setTextSize(44);
        big.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(40);
        big.setLayoutParams(bp);
        root.addView(big);
        TextView go = option(ok ? "确认键：回去看电视" : "确认键：接着答");
        go.setOnClickListener(v -> {
            if (ok) {
                android.util.Log.i("GateDiag", "QUIZ passed " + correct + "/" + target
                        + " after " + asked + " questions -> release");
                released = true;
                gate.release();
                finish();
            } else {
                nextQuestion();
            }
        });
        root.addView(go);
        root.post(go::requestFocus);
    }

    private void renderPin() {
        addHeader(pinForAdmin ? "家长管理 · 请输入口令" : "家长放行");
        // 2.1.4：只显示当前时间（24 小时制），不显示算法、算式、例题或答案。
        // 规则在装机交付卡里给家长；孩子站在电视前只看到一行时间。
        TextView clock = new TextView(this);
        clock.setTextColor(TEXT);
        clock.setTextSize(34);
        clock.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(18);
        clock.setLayoutParams(clp);
        root.addView(clock);
        PinClock.attach(clock);
        if (!pinEchoText.isEmpty()) {
            TextView echo = new TextView(this);
            echo.setText(pinEchoText);
            echo.setTextColor(TEXT);
            echo.setTextSize(30);
            echo.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(10);
            echo.setLayoutParams(elp);
            root.addView(echo);
        }
        if (gate.pinLocked()) {
            TextView lock = new TextView(this);
            lock.setText("输错太多，已锁定，" + gate.pinLockSecondsLeft() + " 秒后再试");
            lock.setTextColor(WRONG);
            lock.setTextSize(30);
            lock.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(30);
            lock.setLayoutParams(lp);
            root.addView(lock);
            TextView back = option("返回");
            back.setOnClickListener(v -> {
                pinForAdmin = false;
                pinError = "";
                mode = modeBeforePin;
                render();
            });
            root.addView(back);
            root.post(back::requestFocus);
            return;
        }

        // g39：屏上失败提示（剩余次数）。口令一步化之后每次点错都要有反馈，否则家长
        // 不知道是没反应还是输错了。文案口径与 RestActivity.submitPin() 一致。
        if (!pinError.isEmpty()) {
            TextView err = new TextView(this);
            err.setText(pinError);
            err.setTextColor(WRONG);
            err.setTextSize(26);
            err.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ep.topMargin = dp(18);
            err.setLayoutParams(ep);
            root.addView(err);
        }

        // g37：九宫格（3×3）+ 第四行居中 0，与 RestActivity.askParentPin 布局一致。
        // 旧版是「两行五个」（g36 QA 指出的最后一处遗留），用户明确不喜欢。
        String[][] digitRows = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}};
        pinViews.clear();
        List<List<TextView>> built = new ArrayList<>();
        for (int r = 0; r < digitRows.length; r++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(12);
            line.setLayoutParams(lp);
            List<TextView> rowList = new ArrayList<>();
            for (String k : digitRows[r]) {
                TextView t = option(k);
                LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                kp.leftMargin = dp(5);
                kp.rightMargin = dp(5);
                t.setLayoutParams(kp);
                t.setGravity(Gravity.CENTER);
                t.setId(View.generateViewId());
                final int digit = Integer.parseInt(k);
                // g39：点一个数字 = 一次校验放行，不再有「选数字 → 再按确定」两步。
                t.setOnClickListener(v -> submitPin(digit));
                line.addView(t);
                pinViews.add(t);
                rowList.add(t);
            }
            built.add(rowList);
            root.addView(line);
        }

        // 第四行：0 居中（左右各一个权重 1 占位 View）
        LinearLayout zeroRow = new LinearLayout(this);
        zeroRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams zp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zp.topMargin = dp(12);
        zeroRow.setLayoutParams(zp);
        zeroRow.addView(new View(this),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView zero = option("0");
        // g38：旧版漏了 setId，zero.getId() 返回 View.NO_ID(-1)，
        // 于是「7/8/9 → 0 → 确定」整段焦点链失效，遥控器按「下」走不到确定。
        zero.setId(View.generateViewId());
        final int zeroDigit = 0;
        // g39：与 1-9 一致，点一下即校验。
        zero.setOnClickListener(v -> submitPin(zeroDigit));
        zeroRow.addView(zero,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // g38：0 也纳入 pinViews，paintPin() 才能高亮它。
        pinViews.add(zero);
        zeroRow.addView(new View(this),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(zeroRow);

        // g39：这里原来是「确定提交」按钮——家长选完数字还得再按一次确定，成功后进的是
        // 管理页而不是放行，正是真机反馈「选了退不出来」的根因。现在数字格点一下即校验
        // 放行（submitPin），此位置改为「家长管理」独立入口：仍要先输对口令才显示带 token
        // 的地址/二维码，不绕过鉴权。复用 confirm/confirmId，焦点链 0 → 本按钮 → 返回
        // 保持 g38 的 F3 修复不变。pinForAdmin 已置位时本按钮反向切回放行态，防止卡住。
        confirm = option(pinForAdmin ? "返回：点数字即放行" : "家长管理（地址 / 二维码，需口令）");
        confirmId = View.generateViewId();
        confirm.setId(confirmId);
        confirm.setOnClickListener(v -> {
            pinForAdmin = !pinForAdmin;
            pinPick = -1;
            pinBuf.setLength(0);
            pinEchoText = "";
            pinError = "";
            render();
        });
        root.addView(confirm);

        TextView back = option("返回答题");
        int backId = View.generateViewId();
        back.setId(backId);
        back.setOnClickListener(v -> {
            pinForAdmin = false;
            pinError = "";
            mode = modeBeforePin;
            render();
        });
        root.addView(back);

        // g32/g37：方向键必须走全所有格。九宫格三行 + 居中 0，逐行左右接、行间上下接，
        // 最底行（0）向下接「家长管理」入口按钮，入口/返回互相接。
        for (int r = 0; r < built.size(); r++) {
            List<TextView> row = built.get(r);
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) {
                    row.get(i).setNextFocusLeftId(row.get(i - 1).getId());
                    row.get(i - 1).setNextFocusRightId(row.get(i).getId());
                }
                TextView below = (r < built.size() - 1) ? built.get(r + 1).get(i) : zero;
                row.get(i).setNextFocusDownId(below.getId());
            }
            if (r > 0) {
                List<TextView> above = built.get(r - 1);
                for (int i = 0; i < above.size(); i++) {
                    above.get(i).setNextFocusDownId(row.get(i).getId());
                }
            }
        }
        // 0 向上接中间格（8），向下接「家长管理」入口按钮
        zero.setNextFocusUpId(built.get(2).get(1).getId());
        zero.setNextFocusDownId(confirmId);
        confirm.setNextFocusUpId(zero.getId());
        confirm.setNextFocusDownId(backId);
        back.setNextFocusUpId(confirmId);
        root.post(() -> {
            if (!pinViews.isEmpty()) {
                pinViews.get(0).requestFocus();
            }
        });
        paintPin();
    }

    /**
     * g39：九宫格点一个数字 = 一次校验（与 RestActivity.onPinKey / ParentSettingsActivity
     * 口令屏一致），不再有第二步屏幕「确定」。
     *
     * <p>pinForAdmin=false（默认，从菜单键 / 题库异常页进口令页）：口令对 →
     * clearPinFails + release + released=true + finish()，直接放行回原应用，
     * 绝不进 MODE_ADMIN —— 这是「家长放行选了退不出来」的根治点。
     *
     * <p>pinForAdmin=true（家长先点了「家长管理」入口）：口令对才进 MODE_ADMIN 看
     * 地址 / 二维码，仍要过口令，不把带长期 token 的地址暴露给「点一个数字」。
     *
     * <p>失败一律 notePinFail() + 屏上剩余次数，复用 GateState 的 5 次锁定限流。
     */
    /**
     * 2.4.0：按一位数字（九宫格每次点击）。
     *
     * <p>口令规则同时改了：**「时 + 分」之和倒过来输入**，可能是 1 位也可能是 2 位，
     * 所以交互从「按一位立即定生死」升级为「按位累积、按前缀判定」：
     * 输入串完整命中候选 → 放行；仍是某候选前缀 → 等第二位（屏上 ● 回显）；
     * 不再可能是任何候选 → 立刻判错并锁定（PIN_FAIL_CAP=1）。
     */
    private void submitPin(int digit) {
        if (gate.pinLocked()) {
            // 命中锁定：render() 会走 renderPin 的锁定分支（带倒计时），不再往下校验。
            render();
            return;
        }
        if (pinBuf.length() >= 2) {
            pinBuf.setLength(0);
        }
        pinBuf.append((char) ('0' + digit));
        String typed = pinBuf.toString();
        boolean exact;
        boolean prefix;
        try {
            exact = gate.pinExact(typed);
            prefix = gate.pinPrefix(typed);
        } catch (RuntimeException e) {
            AppCrash.record(this, "QuizActivity.submitPin", e);
            exact = false;
            prefix = false;
        }
        if (exact) {
            pinBuf.setLength(0);
            pinEchoText = "";
            gate.clearPinFails();
            pinError = "";
            if (pinForAdmin) {
                android.util.Log.i("GateDiag", "QUIZ pin ok -> 家长管理页（地址/二维码）");
                pinForAdmin = false;
                gate.refreshAdminUrl();
                mode = MODE_ADMIN;
                render();
            } else {
                android.util.Log.i("GateDiag", "QUIZ pin ok -> 家长放行，选免打扰");
                // released 必须先于 finish()：onPause 靠它决定要不要挂 quizScreenClosed
                // 补弹标志；漏了会在 2 秒内被心跳重新弹回题目，家长以为「没放行」。
                released = true;
                gate.release();
                // g44：放行前先让家长选免打扰时长（选完才 finish）。
                PauseChooser.show(this, root, gate, this::finish);
            }
            return;
        }
        if (prefix) {
            // 还要第 2 位：只回显位数，不清错误态（此前没报错时就是空的）
            pinEchoText = dots(pinBuf.length());
            pinError = "";
            paintPin();
            render();
            return;
        }
        gate.notePinFail();
        pinBuf.setLength(0);
        pinEchoText = "";
        pinPick = -1;
        int left = gate.pinFailsLeft();
        android.util.Log.i("GateDiag", "QUIZ pin reject digit=" + digit + " left=" + left);
        // 2.1.4：真实规则是 PIN_FAIL_CAP=1、锁定 = watchMinutes 分钟。
        pinError = gate.pinLocked()
                ? ("口令不对，已锁定 " + gate.pinLockMinutes() + " 分钟")
                : "口令不对，还能再试 " + left + " 次";
        render();
    }

    /** ● 回显：只给位数，不给任何正确性反馈。 */
    private String dots(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append('●');
        }
        return b.toString();
    }

    /** g38 F3 修复保留：按格子上「真实数字」比较，0 已纳入 pinViews。
     *  一步校验后 pinPick 恒为 -1（不再有选中态），这里只负责把焦点 / 卡片底色刷对，
     *  不再改 confirm 按钮的文案（那个按钮已是「家长管理」入口）。 */
    private void paintPin() {
        for (TextView t : pinViews) {
            int digit = -1;
            try {
                digit = Integer.parseInt(t.getText().toString().trim());
            } catch (NumberFormatException ignored) {
            }
            boolean picked = (digit == pinPick);
            t.setSelected(picked);
            t.setBackground(paint(picked ? SELECTED : (t.isFocused() ? FOCUS : CARD)));
        }
    }

    /** 进「家长放行」口令页。菜单键与上键连按 5 次都走这里，保证两条入口口径一致。 */
    private void enterReleasePin() {
        // 3.9.17：免打扰统一放行（与手机端 4.1.7 同语义）——免打扰期内家长放行不再要口令。
        GateState g = GateState.get(this);
        if (g.paused()) {
            // 与口令校验成功后的分支完全同一套收尾：released 必须先于 finish()，
            // 否则 onPause 会挂 quizScreenClosed 补弹标志，2 秒内又被心跳弹回来。
            android.util.Log.i("GateDiag", "QUIZ parent release auto (paused)");
            released = true;
            g.release();
            PauseChooser.show(this, root, g, this::finish);
            return;
        }
        modeBeforePin = mode;
        mode = MODE_PIN;
        pinPick = -1;
        pinBuf.setLength(0);
        pinEchoText = "";
        // g39：进的是「放行」口令页，必须清掉上一次可能残留的管理态，
        // 否则单选数字会被 pinForAdmin=true 带进管理页，违背「点数字=放行」。
        pinForAdmin = false;
        pinError = "";
        render();
    }

    private void answer(int choice) {
        // g32：防重复提交。旧版一次确认可能同时走 dispatchKeyEvent 和 OnClick，
        // 而且从讲解页 BACK 回上一题还能再答一次，correct 会被灌水。
        if (mode != MODE_QUESTION || current == null) {
            return;
        }
        // g42：防「快速连点试错」——每题第一次提交若离出现不到 1.2 秒，直接忽略（不判对错），
        // 让孩子必须真的看一眼。只判一次：之后正常提交，避免一直连点反而卡死。
        if (!speedChecked) {
            speedChecked = true;
            long elapsed = android.os.SystemClock.elapsedRealtime() - shownAt;
            if (elapsed < minAnswerMs()) {
                android.util.Log.i("GateDiag", "QUIZ too fast " + elapsed + "ms < "
                        + minAnswerMs() + "ms, ignored");
                selected = -1;
                return;
            }
        }
        lastAnswerRight = choice == displayAnswer;
        lastSkipKind = null;
        gate.noteAnswer(current.knowledge, current.subject, lastAnswerRight);
        // 2.2.12：错题本——答对出池、答错入池（借鉴 StudyOnTV 的错题加练）。
        // 走「我不会 / 没学过」的不进错题本：那是孩子诚实地求助，不是做错。
        // 3.9.19：题目级记忆——答对 10 天内不再出这道，答错 3 天后再练。
        gate.noteQuestionResult(current.id, lastAnswerRight);
        if (lastAnswerRight) {
            gate.clearWrong(current.id);
        } else {
            gate.noteWrong(current.id);
        }
        if (lastAnswerRight) {
            correct++;
            wrongStreak = 0;
            rightStreak++;
            if (rightStreak % 3 == 0) {
                gate.addFreePass();   // g2.0：连续答对 3 道，奖励一张免答券（口径不变）
            }
            lastKnowledge = null;
        } else {
            // 答错不放过：讲一遍，然后追加一道同知识点的题，直到答够 target 道。
            wrongStreak++;
            rightStreak = 0;
            // g32：extraCap 原来只是个没人用的字段，同知识点只有一道题时会无限重复。
            // 超过上限就清掉知识点回常规池，保证永远有下一题、永远能往下走。
            int cap = gate.extraCap();
            lastKnowledge = (cap > 0 && wrongStreak > cap) ? null : current.knowledge;
        }
        // 2.1.3：先给「全屏大字 + 语音/提示音」反馈，再由反馈页自动决定去向：
        //   答对 -> 直接下一题（答够则结算页），答错 -> 讲解页。
        // 不再让答对也停在讲解页等第二次确认——用户要的就是「答对了，直接到下一题」。
        if (feedback != null) {
            feedback.play(lastAnswerRight, lastAnswerRight ? "答对了" : "答错了");
        }
        android.util.Log.i("GateDiag", "QUIZ answer right=" + lastAnswerRight
                + " skip=none -> feedback");
        mode = MODE_FEEDBACK;
        render();
    }

    /**
     * 2.1.3：「我不会 / 没学过」单独记一本账，不算答错、不改连对连错、不写薄弱点。
     *
     * <p>为什么不复用 {@code gate.noteAnswer(..., false)}：那是二值的「答错」入口，
     * 一旦复用就会把「这题还没学」记成「孩子做错了」，正确率被拉低、薄弱点被凭空造出来、
     * 周报跟着一起错（QA 点名风险 2）。这两个按钮的意义恰恰是**区分**于答错。
     * 它也不给 correct 计数，所以点它不能当作绕过答题的捷径：仍要答够 target 道才放行。
     */
    private void skipAnswer(String kind) {
        if (mode != MODE_QUESTION || current == null) {
            return;
        }
        // 与普通作答共用同一道「点太快」闸门：防止孩子连点把题全跳过去
        if (!speedChecked) {
            speedChecked = true;
            long elapsed = android.os.SystemClock.elapsedRealtime() - shownAt;
            if (elapsed < minAnswerMs()) {
                android.util.Log.i("GateDiag", "QUIZ skip too fast " + elapsed + "ms, ignored");
                selected = -1;
                return;
            }
        }
        StatsStore.noteSkip(this, kind);
        lastAnswerRight = false;
        lastSkipKind = kind;
        // 「没学过 / 不会」之后别再追加同知识点的题：孩子已经说了这块没学到，
        // 继续抽同类题只会原地卡住。回常规池换一道，讲解页那句「换一道」才名副其实。
        lastKnowledge = null;
        if (feedback != null) {
            feedback.skip();   // 轻提示一声，不念「答错了」——它不是错
        }
        android.util.Log.i("GateDiag", "QUIZ answer right=false skip=" + kind + " -> feedback");
        mode = MODE_FEEDBACK;
        render();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean confirmKey = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        if (event.getAction() == KeyEvent.ACTION_UP && confirmKey) {
            if (mode == MODE_FEEDBACK) {
                // 反馈页自动跳转期间吞掉确认键：防止连点把刚出的下一题也顺手交出去。
                return true;
            }
            // 3.9.13：十字布局，出题页初始焦点在中心「怎么办」。
            // 焦点在中心时按确认 = 进「我不会/没学过」二选一页；
            // 焦点在方位选项上时按确认 = 交那一格（点击/无障碍场景的兜底）。
            if (mode == MODE_QUESTION) {
                View f = getCurrentFocus();
                if (f != null && f == helpCenter) {
                    mode = MODE_HELP;
                    render();
                    return true;
                }
                boolean onSkip = f != null && (f == skipUnknown || f == skipNotLearned);
                if (!onSkip && selected >= 0) {
                    answer(selected);
                    return true;
                }
            }
            // MODE_HELP（我不会/没学过二选一）：确认键不拦截，交给焦点 View 的
            // OnClick（skipUnknown / skipNotLearned / 返回题目）自己处理。
        }
        // 3.9.13：十字布局，出题页方向键**直接提交**对应方位的选项，一步到位。
        //   ↑ = 上方格   ← = 左方格   → = 右方格   ↓ = 下方格
        // 方位槽位由 compassChoice[dir] 给出（dir：0上 1左 2右 3下），
        // 它 = displayOrder 下标，与 displayAnswer 同坐标系 —— 孩子看哪个方位按哪个键，
        // 判分绝不会错位（旧 2×2 版 ↑=B、↓=C 与字母排布对不上，正是"选对判错"的根因）。
        // 说明：上键仍保留「2.5 秒内连按 5 次进家长页」兜底，与选题不冲突。
        if (mode == MODE_QUESTION && event.getAction() == KeyEvent.ACTION_UP) {
            int dir = -1;
            if (key == KeyEvent.KEYCODE_DPAD_UP) {
                dir = 0;
            } else if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                dir = 1;
            } else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                dir = 2;
            } else if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                dir = 3;
            }
            if (dir >= 0) {
                int choice = compassChoice[dir];
                // 选项不足 4 个（如判断题 2 项）时，空白方位按 dirIdx % n 循环兜底，
                // 保证四个方向都有反馈——沿用旧版这条规则（QA qa_g48 断言 dirIdx % n）。
                int n = optionViews.size();
                if (choice < 0 && n > 0) {
                    int dirIdx = dir;
                    choice = compassChoice[dirIdx] >= 0 ? compassChoice[dirIdx] : dirIdx % n;
                }
                if (choice < 0 || choice >= n) {
                    return true;
                }
                final int pick = choice;
                // 上键：既要选上方格，又要保留「连按 5 次进家长页」兜底。
                // 第 1 次上键延迟 400ms 提交，给连按留窗口；窗口内再按则只计数不答题。
                if (dir == 0) {
                    long now = android.os.SystemClock.elapsedRealtime();
                    boolean inWindow = now - upTapAt <= 2500L;
                    if (!inWindow) {
                        upTaps = 0;
                    }
                    upTapAt = now;
                    upTaps++;
                    if (upTaps >= 5) {
                        upTaps = 0;
                        android.util.Log.i("GateDiag", "PIN entry by dpad-up x5");
                        enterReleasePin();
                        return true;
                    }
                    if (inWindow) {
                        android.util.Log.i("GateDiag", "QUIZ dpad-up seq=" + upTaps + " (hold for parent)");
                        return true;
                    }
                    final long stamp = now;
                    root.postDelayed(() -> {
                        if (upTapAt == stamp && upTaps == 1 && mode == MODE_QUESTION) {
                            upTaps = 0;
                            selected = pick;
                            answer(pick);
                        }
                    }, 400L);
                    return true;
                }
                selected = pick;
                answer(pick);
                android.util.Log.i("GateDiag", "QUIZ dpad direct select dir=" + dir + " choice=" + pick);
                return true;
            }
        }

        if (key == KeyEvent.KEYCODE_BACK) {
            // g32：讲解/结算页一律吞掉 BACK，防止退回已答过的同一题重复计分。
            // g39：口令页与家长管理页必须能退——用户真机反馈的「家长放行选了退不出来」
            // 就是卡在家长页；MODE_ADMIN 的返回键原先被吞，这里一并放通，退回进入前的画面。
            // 管理页想直接放行仍走页内「确认键：免答题，回去看电视」。
            if (event.getAction() == KeyEvent.ACTION_UP
                    && (mode == MODE_PIN || mode == MODE_ADMIN)) {
                pinForAdmin = false;
                pinError = "";
                mode = modeBeforePin;
                render();
            }
            return true;
        }
        // 2.2.12（借鉴 StudyOnTV 的「上键连按 5 次」兜底）：真机上菜单键会被小米
        // 系统侧边栏/最近任务抢走，家长按不出放行页。方向键在窗口内一定是我们的，
        // 所以再用「上键 2.5 秒内连按 5 次」作为第二条入口。
        if (key == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_UP
                && mode != MODE_PIN) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - upTapAt > 2500L) {
                upTaps = 0;
            }
            upTapAt = now;
            if (++upTaps >= 5) {
                upTaps = 0;
                android.util.Log.i("GateDiag", "PIN entry by dpad-up x5");
                enterReleasePin();
                return true;
            }
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
            if (mode != MODE_PIN) {
                enterReleasePin();
            }
            return true;
        }
        // g44：只吞「媒体键」。g41 曾无条件 return true，导致 ViewRootImpl 认为已处理、
        // 不再做焦点搜索，答题页/口令页方向键完全走不动（用户实测「禁按键把答题界面也禁止了」）。
        // 方向键在窗口内由视图树消费，本来就不会透给下面那个 App；会漏出去的是 MediaSession 媒体键。
        if (isMediaKey(event.getKeyCode())) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** g44：媒体键会被 MediaSession 送给下面的播放器（快进/暂停），必须吞掉；
     *  方向键/确认键不能吞，否则 ViewRootImpl 跳过焦点搜索，页面就「点不动」了。 */
    private static boolean isMediaKey(int k) {
        return k == KeyEvent.KEYCODE_MEDIA_PLAY
                || k == KeyEvent.KEYCODE_MEDIA_PAUSE
                || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || k == KeyEvent.KEYCODE_MEDIA_STOP
                || k == KeyEvent.KEYCODE_MEDIA_NEXT
                || k == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || k == KeyEvent.KEYCODE_MEDIA_REWIND
                || k == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD
                || k == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD;
    }


    @Override
    protected void onDestroy() {
        // 2.1.3：反馈页的自动跳转不能跨 Activity 销毁继续跑（会 render 到已死的 View 树）。
        if (feedbackAdvance != null && root != null) {
            root.removeCallbacks(feedbackAdvance);
            feedbackAdvance = null;
        }
        if (animTimer != null && root != null) {
            root.removeCallbacks(animTimer);
            animTimer = null;
        }
        if (feedback != null) {
            feedback.release();   // shutdown TTS / ToneGenerator
            feedback = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        super.onPause();
        alive = false;   // 不在前台就允许闸门重新拉起，否则自愈锁会失效
        gate.setQuizing(false);
        if (!released) {
            gate.quizScreenClosed();   // 挂"未答完"标志，心跳 2 秒内补弹
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        alive = true;
        gate.setQuizing(true);
    }

    @Override
    public void finish() {
        // g37：答题结束（答对 / 家长免答 / 题库异常）后回到孩子刚才看的应用，
        // 而不是退回我们的桌面。所有 finish() 调用（renderEmpty 崩溃兜底、管理页、结算页）统一走这里。
        try {
            GateState.get(this).resumePreviousApp(this);
        } catch (Throwable ignored) {
            // 回访失败也不能阻断关页流程
        }
        super.finish();
    }

    private TextView option(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(TEXT);
        t.setTextSize(30);
        t.setPadding(dp(20), dp(16), dp(20), dp(16));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(paint(CARD));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(10);
        t.setLayoutParams(p);
        t.setOnFocusChangeListener((v, focused) -> {
            boolean picked = v.isSelected();
            int color = picked ? SELECTED : (focused ? FOCUS : CARD);
            v.setBackground(paint(color));
        });
        return t;
    }

    /**
     * 2.1.3：「我不会 / 没学过」按钮。刻意比 A/B/C/D 低调（小字号、次级底色），
     * 但同样是遥控器可聚焦的控件；不进 optionViews，也就不参与乱序与判分。
     */
    private TextView skipOption(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Design.TEXT_DIM);
        t.setTextSize(24);
        t.setPadding(dp(20), dp(12), dp(20), dp(12));
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(paint(Design.SURFACE_2));
        t.setOnFocusChangeListener((v, focused) ->
                v.setBackground(paint(focused ? FOCUS : Design.SURFACE_2)));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.leftMargin = dp(6);
        p.rightMargin = dp(6);
        t.setLayoutParams(p);
        return t;
    }

    /**
     * 2.2.0：答题进度条（已答对 / 要求答对）。
     * 用两个 weight 块拼，不用 ProgressBar——系统 ProgressBar 在 TV 上会被主题染成灰色细线，
     * 还不如自己画一条。
     */
    private void addProgress() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackground(Design.round(this, Design.SURFACE_2, 5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        lp.topMargin = dp(10);
        bar.setLayoutParams(lp);
        int done = Math.max(0, Math.min(correct, target));
        if (done > 0) {
            View filled = new View(this);
            filled.setBackground(Design.round(this, Design.SUCCESS, 5));
            bar.addView(filled, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, done));
        }
        if (target - done > 0) {
            View rest = new View(this);
            bar.addView(rest, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, target - done));
        }
        root.addView(bar);
    }

    /**
     * 2.2.0：答错时的一句话。用户要求「答错加一句鼓励，从让孩子怕改成让孩子愿意答」。
     *
     * <p>三条纪律：
     * <ol>
     *   <li>不评价孩子（「你怎么又错了」），只描述题目（「这道是易错题」）；</li>
     *   <li>不承诺虚假的容易（「很简单」），否则答不出会更挫败；</li>
     *   <li>按答错次数轮换，同一句话连出三次就成了嘲讽。</li>
     * </ol>
     */
    private String encourageOnWrong() {
        String[] lines = {
                "错一次不要紧，弄懂了就是赚到。",
                "这道本来就容易错，记住它就不亏。",
                "看一遍讲解，下一道同类型的你就能拿下。",
                "错题是最好的复习题，慢慢来。",
        };
        return lines[Math.abs(wrongStreak) % lines.length];
    }

    /** 答对时的表扬：连对越多，话越热。 */
    private String encourageOnRight() {
        if (rightStreak >= 3) {
            return "连对 " + rightStreak + " 道，稳。";
        }
        if (rightStreak == 2) {
            return "又对了，状态不错。";
        }
        return "答对了。";
    }

    private void addHeader(String text) {
        TextView h = new TextView(this);
        h.setText(text);
        h.setTextColor(Design.TEXT_DIM);
        h.setTextSize(24);
        root.addView(h);
    }

    /** 3.9.28：当前题的动画数据（服务端 anim_for 下发）；没有 ops 就当没有动画。 */
    private JSONObject currentAnim(Questions.Q q) {
        if (q == null || q.raw == null) return null;
        JSONObject a = q.raw.optJSONObject("anim");
        if (a == null) return null;
        JSONArray ops = a.optJSONArray("ops");
        if (ops == null || ops.length() == 0) return null;
        return a;
    }

    /** 3.9.28：图的高度——大屏（>=900px 高）用高的，小屏用矮的，别把选项挤出去。 */
    private int figureHeightDp(int tall, int shortDp) {
        return getResources().getDisplayMetrics().heightPixels >= 900 ? tall : shortDp;
    }

    /** 3.9.28：按动画数据建一个图形 View（不含步进，调用方自己 setStep）。 */
    private MathFigureView makeFigure(JSONObject anim, int hDp) {
        MathFigureView v = new MathFigureView(this);
        v.setAnim(anim);
        v.setBackground(paint(Design.SURFACE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp));
        lp.topMargin = dp(10);
        v.setLayoutParams(lp);
        return v;
    }

    /** 3.9.28：动画每步的讲解词（与图形同一数据源）；无动画返回 null，交回原 tip 拆句。 */
    private String[] animSteps(JSONObject anim) {
        if (anim == null) return null;
        JSONArray steps = anim.optJSONArray("steps");
        if (steps == null || steps.length() == 0) return null;
        String[] out = new String[steps.length()];
        for (int i = 0; i < steps.length(); i++) {
            JSONObject st = steps.optJSONObject(i);
            String say = st != null ? st.optString("say", "") : "";
            out[i] = say.isEmpty() ? "看图中的这一步。" : say;
        }
        return out;
    }

    /** 3.9.28：动画总步数（steps 数与 ops 最大 step+1 取大者，至少 1）。 */
    private int animStepCount(JSONObject anim) {
        if (anim == null) return 1;
        int n = 1;
        JSONArray steps = anim.optJSONArray("steps");
        if (steps != null) n = Math.max(n, steps.length());
        JSONArray ops = anim.optJSONArray("ops");
        if (ops != null) {
            for (int i = 0; i < ops.length(); i++) {
                JSONObject o = ops.optJSONObject(i);
                if (o != null) n = Math.max(n, o.optInt("step", 0) + 1);
            }
        }
        return n;
    }

    private TextView addStem(String text) {
        TextView s = new TextView(this);
        s.setText(text);
        s.setTextColor(TEXT);
        s.setTextSize(46);
        s.setTypeface(Typeface.DEFAULT_BOLD);
        s.setLineSpacing(dp(10), 1f);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(20);
        s.setLayoutParams(p);
        root.addView(s);
        return s;
    }

    private TextView small(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Design.TEXT_FAINT);
        t.setTextSize(20);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(18);
        t.setLayoutParams(p);
        return t;
    }

    private GradientDrawable paint(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(14));
        return d;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
