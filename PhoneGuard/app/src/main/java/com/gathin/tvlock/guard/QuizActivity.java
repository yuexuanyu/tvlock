package com.gathin.tvlock.guard;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 全屏答题页（孩子实际看到的主界面）：答对 N 道才放行。
 *
 * <p>设计取舍（行为与 2.2.8 一致，只改观感）：
 * <ul>
 *   <li><b>答错不放行</b>：答错只提示正确答案并换一道，累计答对 N 道才 finish。</li>
 *   <li><b>吞掉返回键</b>：{@link #onBackPressed()} 不 finish，只提示「答对才能继续」。</li>
 *   <li><b>答对后清零今日累计</b>：回到受管控 App 重新计时。</li>
 * </ul>
 *
 * <p>2.2.11 视觉重做：原来是「四个各占一行的巨型白块 + 顶部一大片空白 + 右侧滚动条」，
 * 孩子看到的是一堵墙。现在：品牌行 + 进度圆点 + 居中题目卡 + 2×2 选项网格 + 底部一行提示，
 * 答错直接在底部写「正确答案是 X，下一题加油」（不用一闪而过的 Toast），家长出口降级为文字链接。
 */
public class QuizActivity extends Activity {

    private List<QuestionBank.Q> pool;
    /** 2.9.51：本轮已出过的题干（重新抽题时排除，修「题老重复」）。 */
    private final java.util.Set<String> askedTexts = new java.util.HashSet<>();
    private int idx;
    private int correct;
    private int need;
    private TextView progressView;
    private TextView questionView;
    private TextView hintView;
    /** 2.7.4：与电视端一致的「我不会 / 没学过」防连点。 */
    private boolean skipChecked;
    private long shownAtMs;
    private View[] dots;
    private final Button[] opts = new Button[4];

    /** 4.1.7：置顶轮询的 Handler/回调收拢为成员，onDestroy 里撤销，修「僵尸页反复弹首页」。 */
    private final Handler topHandler = new Handler(Looper.getMainLooper());
    private Runnable topRunner;
    private Runnable pauseTopRunner;
    /** 4.1.7：本轮已收尾（答完/放行），置位后不再抢回前台。 */
    private volatile boolean stopped;

    /**
     * 2.9.1：singleTask 必须处理 onNewIntent。
     *
     * <p>真机 bug「休息页家长放行后又卡死」：QuizActivity 是 singleTask，
     * 已存在时新的 intent 只走 onNewIntent（不重跑 onCreate），
     * 旧的 force_rest 状态残留 → 家长放行后又被拉回休息流程。
     * 这里显式接管：只有确实要休息时才处理，且要消费掉标记。
     */
    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null) {
            return;
        }
        if (intent.getBooleanExtra("force_rest", false)) {
            intent.removeExtra("force_rest");
            // 家长刚放行时不要再拉起休息页
            if (!RestOverlay.justReleased()) {
                GuardState.resetRest(this);
                RestOverlay.show(this);
            }
            finish();
            return;
        }
        // 4.1.7：singleTask 实例复用时若本轮已收尾（答完/放行），直接 finish。
        // 多通道顶起（a11y + startActivity + fullScreenIntent）可能在同一轮里
        // 再次发 intent 给这个已 finished 的实例，旧实现什么都不做 → 僵尸页残留。
        if (stopped || isFinishing()) {
            finish();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        QuestionBank.setAppContext(this);
        // 2.4.8：从「该休息眼睛了」的全屏通知进来（后台不能起别的 Activity，
        // 统一借 QuizActivity 这个全屏入口），直接拉起休息浮层后自己退场。
        if (getIntent() != null && getIntent().getBooleanExtra("force_rest", false)) {
            getIntent().removeExtra("force_rest");
            // 2.9.1：家长刚放行的 10 秒内不要再拉起休息页
            if (!RestOverlay.justReleased()) {
                GuardState.resetRest(this);
                RestOverlay.show(this);
            }
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // 2.9.20：**全屏设置必须 try-catch**。
        // 真机崩溃日志：getWindow().getInsetsController() 内部 DecorView 为 null 时
        // 抛 NPE（PhoneWindow.getInsetsController → DecorView.getWindowInsetsController），
        // 直接导致 QuizActivity.onCreate 崩溃 → 进程重启 → 无障碍掉 → 弹题"闪一下就没"。
        // 全屏只是观感，不值得为此崩掉整个答题流程。
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = getWindow().getInsetsController();
                if (c != null) {
                    c.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                }
            } else {
                View dv = getWindow().getDecorView();
                if (dv != null) {
                    dv.setSystemUiVisibility(
                            View.SYSTEM_UI_FLAG_FULLSCREEN
                                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
                }
            }
        } catch (Throwable ignored) {
            android.util.Log.w("QuizActivity", "设置全屏失败（不影响答题）", ignored);
        }

        need = GuardState.questionsPerRound(this);
        askedTexts.clear();
        pool = QuestionBank.pick(Math.max(need * 2, 6), askedTexts);
        for (QuestionBank.Q qq : pool) {
            askedTexts.add(qq.text);
        }
        idx = 0;
        correct = 0;
        stopped = false;                 // 4.1.7：新实例重新激活抢回逻辑

        openInstance = this;
        buildUi();
        keepOnTop();
    }

    /**
     * 2.9.2：屏幕旋转时必须重建 UI。
     *
     * <p>真机 bug「横屏看视频时答题页弹出，自动转横屏后显示就乱了」：
     * Manifest 声明了 configChanges="orientation|screenSize|..."，
     * 所以旋转时 Activity **不会重建**，只回调这里；而布局尺寸是在
     * buildUi() 里按当时的方向算死的，没有重算 → 横过来后错位。
     * 现在旋转时重新 buildUi()，横竖屏各自用正确的尺寸。
     */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        try {
            buildUi();
        } catch (Throwable t) {
            android.util.Log.w("QuizActivity", "旋转后重建布局失败", t);
        }
    }

    /**
     * 2.9.3：抢回前台。
     *
     * <p>真机 bug「B 站缩成悬浮窗，不答题也能放大继续看」：
     * 视频 App 被顶到后台后会进入画中画/小窗（日志里 lastNonFullscreenBounds 就是那个小窗），
     * 小窗浮在答题页之上，用户点一下就能放大回去继续看 —— 答题页形同虚设。
     *
     * <p>对策：答题页活着期间，每秒检查一次自己是否仍是最前面的可见 Activity，
     * 不是就用 {@link ActivityManager#moveTaskToFront} 把自己重新顶上来。
     * 这比依赖 Android 的 FLAG_KEEP_SCREEN_ON 等窗口标志可靠 ——
     * 小窗是系统层面的另一个 task，只有拿回 task 焦点才能盖住。
     */
    /**
     * 2.9.3：一旦被切走（视频 App 进小窗/用户切回视频），立刻抢回来。
     * 比 1 秒轮询更及时：onPause 就是"我不再是最前"的可靠信号。
     */
    /** 2.9.5：双层保障——overlay 那层答完/放行时，把本 Activity 也收掉。 */
    static void dismissIfOpen() {
        try {
            QuizActivity cur = openInstance;
            if (cur != null && !cur.isFinishing()) {
                cur.stopped = true;                 // 4.1.7：先停止抢回，再 finish
                cur.cancelTopLoops();
                cur.finish();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 4.1.7：当前是否存在活的答题页（供 GuardService 弹题去重）。
     * 已收尾（stopped）或正在 finish 的实例不算——避免多通道重复顶起。
     */
    static boolean isOpenActive() {
        QuizActivity cur = openInstance;
        return cur != null && !cur.stopped && !cur.isFinishing();
    }

    private static volatile QuizActivity openInstance;

    @Override
    protected void onPause() {
        super.onPause();
        if (isFinishing()) {
            openInstance = null;
        }
        if (isFinishing() || stopped) {
            return;                 // 正常结束（答完/放行）不要抢回
        }
        final android.app.ActivityManager am =
                (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) {
            return;
        }
        if (pauseTopRunner != null) {
            topHandler.removeCallbacks(pauseTopRunner);
        }
        pauseTopRunner = () -> {
            // 4.1.7：配额已恢复（本轮已没必要答题）就不再抢回，避免僵尸回顶。
            if (isFinishing() || isDestroyed() || stopped
                    || GuardState.quotaLeftMs(QuizActivity.this) > 0L) {
                return;
            }
            try {
                // 2.9.32：不要用 MOVE_TASK_WITH_HOME —— 它会把桌面 task 一起带起来，
                // 恰恰给视频 PiP 小窗制造了浮上来的机会。用 0 只把自己的 task 顶前。
                am.moveTaskToFront(getTaskId(), 0);
                android.util.Log.i("QuizActivity", "被切走，已抢回前台");
            } catch (Throwable ignored) {
            }
        };
        topHandler.postDelayed(pauseTopRunner, 300L);
    }

    private void keepOnTop() {
        final android.app.ActivityManager am =
                (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) {
            return;
        }
        if (topRunner != null) {
            topHandler.removeCallbacks(topRunner);
        }
        topRunner = new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || stopped) {
                    return;
                }
                // 4.1.7：答题锁已解除（配额恢复/家长放行/时段恢复）就不再抢回，
                // 直接结束自己——否则僵尸页每秒 moveTaskToFront 把首页顶到前台。
                if (GuardState.quotaLeftMs(QuizActivity.this) > 0L) {
                    android.util.Log.i("QuizActivity", "配额已恢复，答题页自行结束（不再抢回）");
                    stopped = true;
                    finish();
                    return;
                }
                try {
                    // 2.9.32：用窗口可见性判断，不依赖 UsageStats。
                    android.view.View dv = getWindow() == null ? null
                            : getWindow().getDecorView();
                    boolean visible = dv != null && dv.isShown();
                    if (!visible) {
                        am.moveTaskToFront(getTaskId(), 0);
                        android.util.Log.i("QuizActivity", "答题页重新置顶（防小窗绕过）");
                    }
                } catch (Throwable t) {
                    android.util.Log.w("QuizActivity", "置顶检查失败", t);
                }
                topHandler.postDelayed(this, 1000L);
            }
        };
        topHandler.postDelayed(topRunner, 1000L);
    }

    /** 4.1.7：撤销所有置顶回调（答完/放行/销毁时调用，杜绝僵尸循环）。 */
    private void cancelTopLoops() {
        if (topRunner != null) {
            topHandler.removeCallbacks(topRunner);
        }
        if (pauseTopRunner != null) {
            topHandler.removeCallbacks(pauseTopRunner);
        }
    }

    @Override
    protected void onDestroy() {
        cancelTopLoops();
        if (openInstance == this) {
            openInstance = null;
        }
        super.onDestroy();
    }

    /** 2.9.2：构建/重建答题 UI。屏幕旋转时也要重新调用。 */
    private void buildUi() {
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(Ui.sky(this));
            int padH = Ui.dp(this, 22);
            root.setPadding(padH, Ui.dp(this, 26), padH, Ui.dp(this, 18));

            // ── 顶部：品牌 + 剩余题数 ──
            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView brand = new TextView(this);
            brand.setText("知守儿童端");
            brand.setTextSize(12);
            brand.setTypeface(Typeface.DEFAULT_BOLD);
            brand.setTextColor(Ui.PRIMARY);
            brand.setLetterSpacing(0.12f);
            topRow.addView(brand, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            progressView = new TextView(this);
            progressView.setTextSize(13);
            progressView.setTextColor(Ui.SUB);
            topRow.addView(progressView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(topRow, matchWrap());

            // ── 进度点：答对一道填一格 ──
            LinearLayout dotsBox = new LinearLayout(this);
            dotsBox.setOrientation(LinearLayout.HORIZONTAL);
            dotsBox.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams dotsLp = matchWrap();
            dotsLp.topMargin = Ui.dp(this, 12);
            root.addView(dotsBox, dotsLp);

            int shown = Math.min(Math.max(need, 1), 8);
            dots = new View[shown];
            int dot = Ui.dp(this, 8);
            for (int i = 0; i < shown; i++) {
                View d = new View(this);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dot, dot);
                dlp.rightMargin = i == shown - 1 ? 0 : Ui.dp(this, 7);
                d.setLayoutParams(dlp);
                d.setBackground(Ui.round(Ui.CARD, 4, this));
                dots[i] = d;
                dotsBox.addView(d);
            }
            if (need > shown) {
                TextView more = new TextView(this);
                more.setText("+" + (need - shown));
                more.setTextSize(11);
                more.setTextColor(Ui.SUB);
                more.setPadding(Ui.dp(this, 2), 0, 0, 0);
                dotsBox.addView(more);
            }

            // 弹性留白：把题目压到视觉中心
            root.addView(new View(this), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.85f));

            // 横竖屏按真实旋转方向判断（必须在用到 land 之前算）。
            // 2.9.30：getRealMetrics 在 MIUI 上恒返回竖屏尺寸，改用 Display.getRotation()。
            boolean land = isLandscape();
            // 可用高度取真实屏幕（含刘海/导航区），避免 MIUI 竖屏尺寸失真。
            android.graphics.Point real = new android.graphics.Point();
            getWindowManager().getDefaultDisplay().getRealSize(real);
            int availH0 = land ? Math.min(real.x, real.y) : Math.max(real.x, real.y);

            // ── 题目卡 ──
            LinearLayout qCard = new LinearLayout(this);
            qCard.setOrientation(LinearLayout.VERTICAL);
            qCard.setGravity(Gravity.CENTER);
            qCard.setBackground(Ui.round(Ui.CARD, 22, this));
            int qPad = Ui.dp(this, 18);
            qCard.setPadding(qPad, qPad, qPad, qPad);

            questionView = new TextView(this);
            questionView.setTextColor(Ui.INK);
            questionView.setTextSize(land ? 22 : 30);
            questionView.setTypeface(Typeface.DEFAULT_BOLD);
            questionView.setMaxLines(4);
            questionView.setEllipsize(TextUtils.TruncateAt.END);
            questionView.setGravity(Gravity.CENTER);
            questionView.setLineSpacing(Ui.dp(this, 3), 1f);
            qCard.addView(questionView, matchWrap());
            root.addView(qCard, matchWrap());

            root.addView(new View(this), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 18)));

            // ── 选项：2×2 网格，单手可及 ──
            // 2.3.3 适配：旧版写死 78dp，横屏（高度只有 360dp 左右）时两行选项
            // 加上题干/进度/底部提示会超出屏幕，把「家长免答题」挤出可见区。
            // 现在按真实可用高度与横竖屏算，并留 8dp 下限保证还能点。
            int availH = availH0 - Ui.dp(this, land ? 40 : 110);
            int cellH = Math.max(Ui.dp(this, 48),
                    Math.min(Ui.dp(this, land ? 56 : 78),
                            (availH - Ui.dp(this, 200)) / 2));
            int gap = Ui.dp(this, land ? 8 : 12);
            for (int row = 0; row < 2; row++) {
                LinearLayout rowBox = new LinearLayout(this);
                rowBox.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rowLp = matchWrap();
                if (row == 0) {
                    rowLp.bottomMargin = gap;
                }
                for (int col = 0; col < 2; col++) {
                    final int which = row * 2 + col;
                    Button b = Ui.option(this, "", null);
                    b.setTextSize(26);
                    b.setTypeface(Typeface.DEFAULT_BOLD);
                    b.setAllCaps(false);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, cellH, 1f);
                    if (col == 1) {
                        lp.leftMargin = gap;
                    }
                    b.setLayoutParams(lp);
                    b.setOnClickListener(v -> onPick(which));
                    opts[which] = b;
                    rowBox.addView(b);
                }
                root.addView(rowBox, rowLp);
            }

            // 2.7.4：与电视端 / QuizOverlay 对齐——每道题给「我不会 / 没学过」两个逃生口。
            LinearLayout skipRow = new LinearLayout(this);
            skipRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dp(this, land ? 6 : 10);
            TextView su = skipBtn("我不会");
            TextView sn = skipBtn("没学过");
            LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            p1.rightMargin = Ui.dp(this, 6);
            LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            p2.leftMargin = Ui.dp(this, 6);
            su.setLayoutParams(p1);
            sn.setLayoutParams(p2);
            su.setOnClickListener(v -> onSkip("unknown"));
            sn.setOnClickListener(v -> onSkip("notlearned"));
            skipRow.addView(su);
            skipRow.addView(sn);
            root.addView(skipRow, slp);

            root.addView(new View(this), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, land ? 14 : 28)));

            root.addView(new View(this), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // ── 底部提示（答错时改成「正确答案是 X」）──
            hintView = new TextView(this);
            hintView.setTextColor(Ui.SUB);
            hintView.setTextSize(13);
            hintView.setGravity(Gravity.CENTER);
            hintView.setPadding(0, Ui.dp(this, 16), 0, 0);
            root.addView(hintView, matchWrap());

            // 家长免答题：降级为文字链接，开 PIN 门，过则直接放行本轮
            TextView bypass = new TextView(this);
            bypass.setText("家长免答题");
            bypass.setTextSize(14);
            bypass.setTextColor(Ui.PRIMARY_DK);
            bypass.setGravity(Gravity.CENTER);
            bypass.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 6));
            bypass.setOnClickListener(v -> PinGate.verify(this, () -> {
                stopped = true;                 // 4.1.7：放行先停抢回，再收尾
                cancelTopLoops();
                GuardState.releaseRound(this);
                Toast.makeText(this, "已放行，可继续使用", Toast.LENGTH_SHORT).show();
                GuardState.resumeMediaIfPaused(this);   // 2.9.8：放行后恢复播放
                finish();
                GuardState.backToPreviousApp(this);
            }, () -> { /* 返回键：关掉口令卡，回到答题页继续答题 */ }));
            root.addView(bypass, matchWrap());

            // 4.2.0：免答券——孩子连续答对攒的券，用一次直接放行本轮（无需 PIN）
            TextView voucherBtn = new TextView(this);
            voucherBtn.setText("用免答券放行（" + GuardState.voucherCount(this) + " 张）");
            voucherBtn.setTextSize(14);
            voucherBtn.setTextColor(Ui.PRIMARY_DK);
            voucherBtn.setGravity(Gravity.CENTER);
            voucherBtn.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 10));
            voucherBtn.setClickable(true);
            voucherBtn.setOnClickListener(v -> {
                if (!GuardState.useVoucher(this)) {
                    Toast.makeText(this, "还没有免答券，连续答对 3 道就能得 1 张",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                stopped = true;
                cancelTopLoops();
                GuardState.releaseRound(this);
                Toast.makeText(this, "用掉 1 张免答券，可继续使用", Toast.LENGTH_SHORT).show();
                GuardState.resumeMediaIfPaused(this);
                finish();
                GuardState.backToPreviousApp(this);
            });
            voucherBtn.setTag("voucherBtn");
            root.addView(voucherBtn, matchWrap());

            setContentView(root);
            showCurrent();
    }

    private void showCurrent() {
        shownAtMs = System.currentTimeMillis();
        skipChecked = false;
        if (correct >= need) {
            finishOk();
            return;
        }
        if (pool == null || pool.isEmpty()) {
            pool = QuestionBank.pick(6, askedTexts);
            for (QuestionBank.Q qq : pool) {
                askedTexts.add(qq.text);
            }
            idx = 0;
        }
        if (idx >= pool.size()) {
            // 2.9.51：补充新题时排除已出过的
            pool = QuestionBank.pick(Math.max(need * 2, 6), askedTexts);
            for (QuestionBank.Q qq : pool) {
                askedTexts.add(qq.text);
            }
            idx = 0;
        }
        QuestionBank.Q q = pool.get(idx);
        progressView.setText("还差 " + (need - correct) + " 道");
        questionView.setText(q.text);
        hintView.setTextColor(Ui.SUB);
        hintView.setText("答对 " + need + " 道才能继续使用手机");
        for (int i = 0; i < 4; i++) {
            opts[i].setText(q.options[i]);
            opts[i].setEnabled(true);
            opts[i].setAlpha(1f);
            opts[i].setBackground(Ui.round(Ui.CARD, 18, this));
        }
        paintDots();
    }

    private void paintDots() {
        if (dots == null) {
            return;
        }
        for (int i = 0; i < dots.length; i++) {
            dots[i].setBackground(Ui.round(i < correct ? Ui.PRIMARY : Ui.CARD, 4, this));
        }
    }

    /** 2.7.4：逃生口按钮样式，与电视端 skipOption 观感一致。 */
    private TextView skipBtn(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 15 : 16);
        t.setTextColor(Ui.SUB);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12));
        t.setBackground(Ui.round(Ui.SOFT, 14, this));
        t.setClickable(true);
        return t;
    }

    /**
     * 2.7.4：跳过本题。与电视端 QuizActivity.skipAnswer 对齐：
     * 计入统计、不算答错、换一道不同知识点的题、有防连点闸门。
     */
    private void onSkip(String kind) {
        if (skipChecked || pool == null || idx >= pool.size()) {
            return;
        }
        long elapsed = System.currentTimeMillis() - shownAtMs;
        if (elapsed < 1200L) {
            android.util.Log.i("Guard", "quiz skip too fast " + elapsed + "ms, ignored");
            return;
        }
        skipChecked = true;
        try {
            GuardState.noteQuizSkip(this, kind);
        } catch (Throwable ignored) {
        }
        idx++;
        if (idx >= pool.size()) {
            pool = QuestionBank.pick(Math.max(need * 2, 6));
            idx = 0;
        }
        if (hintView != null) {
            hintView.setTextColor(Ui.SUB);
            hintView.setText("这道先跳过，换一道");
        }
        showCurrent();
    }

    private void onPick(int which) {
        QuestionBank.Q q = pool.get(idx);
        // 3.9.19：题目级间隔记忆 —— 出题后到提交前这一段，题目没换 qid 稳定
        String qid = q.qid();
        boolean correct0 = (which == q.answer);
        for (Button b : opts) {
            b.setEnabled(false);
        }
        if (correct0) {
            opts[which].setBackground(Ui.round(Ui.GREEN, 18, this));
            correct++;
            idx++;
            // 3.9.19：题目级间隔记忆（答对 → 10 天内不再出）
            try { GuardState.noteQuestionResult(this, qid, true); } catch (Throwable ignored) {}
            // 4.2.0：按天归档逐题作答（答对），并记连对发券
            StatsStore.noteAnswer(this, true);
            boolean got = GuardState.noteAnswerForVoucher(this, true);
            if (got) {
                Toast.makeText(this, "🎉 连续答对 3 道，得 1 张免答券！", Toast.LENGTH_SHORT).show();
            }
            paintDots();
            progressView.setText(correct >= need ? "答对啦" : "还差 " + (need - correct) + " 道");
            questionView.postDelayed(this::showCurrent, 380);
        } else {
            opts[which].setBackground(Ui.round(Ui.RED, 18, this));
            opts[q.answer].setBackground(Ui.round(Ui.GREEN, 18, this));
            // 3.9.19：题目级间隔记忆（答错 → 3 天后再练）
            try { GuardState.noteQuestionResult(this, qid, false); } catch (Throwable ignored) {}
            // 4.2.0：按天归档逐题作答（答错），并归零连对
            StatsStore.noteAnswer(this, false);
            GuardState.noteAnswerForVoucher(this, false);
            hintView.setTextColor(Ui.BAD_TXT);
            // 2.9.45：答错要给讲解（与电视端对齐）
            String why = q.tip == null ? "" : q.tip.trim();
            hintView.setText(why.isEmpty()
                    ? "正确答案是 " + q.options[q.answer] + "，下一题加油"
                    : "正确答案是 " + q.options[q.answer] + "\n" + why);
            idx++;
            // 有讲解时多留一会儿，让孩子读完
            questionView.postDelayed(this::showCurrent, why.isEmpty() ? 1100 : 2600);
        }
    }

    /** 3.9.2：挣时长按星级给时间。答对率越高星级越高，答一题最多 3 星。 */
    private int earnedStars() {
        if (need <= 0 || correct <= 0) {
            return 0;
        }
        if (correct >= need) {
            return 3;
        }
        if (correct * 2 >= need) {
            return 2;
        }
        return 1;
    }

    private void finishOk() {
        // 4.1.7：先停抢回 + 撤销轮询，再收尾——否则 finish 后僵尸页仍每秒
        // moveTaskToFront 把首页顶到前台。
        stopped = true;
        cancelTopLoops();
        // 与悬浮窗路径保持一致：先记一轮答题（学习进度/记录），再清轮次。
        GuardState.addHistory(this, correct, need);
        // 3.9.2：挣时长模式下按星级往余额里加时间（与闯关结算同口径）
        GuardState.noteStarsEarned(this, earnedStars());
        GuardState.completeRound(this);
        GuardState.resumeMediaIfPaused(this);   // 2.9.8：答完后恢复播放
        Toast.makeText(this, "答对啦，可以继续使用", Toast.LENGTH_SHORT).show();
        finish();
        // 5问题②：答对后回到被锁之前的应用（与家长 PIN 放行同口径）。
        // 以前只 finish()，回退栈落到本任务页/桌面，孩子觉得"答完还停在知守"。
        GuardState.backToPreviousApp(this);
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

    /**
     * 2.9.30：横屏判定，与 {@link QuizOverlay#isLandscape} 同源。
     * getRealMetrics 在 MIUI 上恒返回竖屏尺寸，只有 Display.getRotation() 可靠。
     */
    private boolean isLandscape() {
        try {
            android.view.Display d = getWindowManager().getDefaultDisplay();
            if (d != null) {
                int rot = d.getRotation();
                return rot == android.view.Surface.ROTATION_90
                        || rot == android.view.Surface.ROTATION_270;
            }
        } catch (Throwable ignored) {
        }
        try {
            return getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        } catch (Throwable ignored) {
        }
        return false;
    }
}
