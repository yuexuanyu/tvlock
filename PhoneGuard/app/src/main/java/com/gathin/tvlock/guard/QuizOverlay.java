package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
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
 * 答题页（悬浮窗）。
 *
 * <p>2.2.11 视觉重做：原来是「一句进度 + 大字题 + 四个各占 1/4 屏的大白块」，
 * 在 6.7 寸手机上每个选项 350px 高，像四块砖，还顶出一大块空白。
 * 现在改成：
 * <ul>
 *   <li>顶部「答题锁」品牌行 + 右侧剩余题数，下面是进度圆点（答对几道一眼看到）；</li>
 *   <li>题目放进白卡居中，上下用弹性留白把视线压到题目本身；</li>
 *   <li>四个选项排成 2×2 网格，单手可及，不再占满整屏；</li>
 *   <li>答对：选项转绿并自动进下一题；答错：错的转红、正确项转绿，底部直接写
 *       「正确答案是 X，再想想」，不再用一闪而过的 Toast（孩子根本看不清）；</li>
 *   <li>家长出口从大按钮降级为文字链接，孩子不会当它是「继续玩」。</li>
 * </ul>
 *
 * <p>行为不变：答对 {@code need} 道才放行；答错不计入，继续出新题；
 * 家长免答题走 {@link PinGate}，过则 {@link GuardState#releaseRound(Context)}。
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

    // 视图引用，render() 与 onPick() 共用
    private static TextView progressTxt;
    /** 2.7.4：与电视端一致的「我不会 / 没学过」逃生口。 */
    private static TextView skipUnknown;
    private static TextView skipNotLearned;
    /** 防连点：每题只允许一次跳过判定。 */
    private static boolean skipChecked;
    private static long shownAtMs;
    private static TextView questionTxt;
    private static TextView hintTxt;
    private static View[] dots;
    private static Button[] opts;
    /** 2.3.2：上次 show() 失败的原因，供自检页显示。 */
    private static String lastError = "";

    // ── 2.9.30：方向变化自动重建 ──────────────────────────────
    // 悬浮窗不像 Activity 有 onConfigurationChanged，创建后屏幕旋转不会重建，
    // 于是横屏创建的窗口转回竖屏时只显示一部分（用户实测"占半个屏幕"）。
    // 这里显示期间每秒检查 getRotation()，变了就重建布局。
    private static int shownRotation = -1;
    private static final Runnable rotationWatcher = new Runnable() {
        @Override
        public void run() {
            if (root == null) {
                return;                       // 已关闭，停止巡检
            }
            try {
                int rot = currentRotation();
                if (shownRotation >= 0 && rot != shownRotation) {
                    logDiag("方向变化 " + shownRotation + "→" + rot + "，重建答题页");
                    rebuildForRotation();
                }
            } catch (Throwable ignored) {
            }
            UI.postDelayed(this, 1000L);
        }
    };

    /** 当前屏幕旋转（MIUI 下只有这个可信）。 */
    private static int currentRotation() {
        try {
            android.view.Display d = wm == null ? null : wm.getDefaultDisplay();
            return d == null ? -1 : d.getRotation();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 方向变了：移除旧窗口，按新方向重建（答题进度 pool/idx/correct 是静态字段，不丢）。 */
    private static void rebuildForRotation() {
        Context app = root == null ? null : root.getContext();
        if (app == null) {
            return;
        }
        try {
            wm.removeViewImmediate(root);
        } catch (Throwable ignored) {
        }
        root = null;
        // 用缓存的 need 重建（show 时已设置），进度不变
        android.graphics.Point rp = new android.graphics.Point();
        wm.getDefaultDisplay().getRealSize(rp);
        boolean land = isLandscape(app);
        int winW = land ? Math.max(rp.x, rp.y) : Math.min(rp.x, rp.y);
        int winH = land ? Math.min(rp.x, rp.y) : Math.max(rp.x, rp.y);
        View box = land ? buildLandscapeUi(app) : buildPortraitUi(app);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                winW, winH, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        try {
            wm.addView(box, lp);
            root = box;
            shownRotation = currentRotation();
            render(app);
            logDiag("方向重建完成 " + winW + "x" + winH);
        } catch (Throwable t) {
            logDiag("方向重建失败 " + t.getClass().getSimpleName());
        }
    }

    /** 上一次弹页失败的原因（空=没有失败记录）。 */
    public static String lastError() {
        return lastError;
    }

    /**
     * 2.6.4 真机修复：旧版只判断 root != null。
     *
     * <p>实测问题：addView 成功后窗口可能被系统/其他应用压成不可见
     * （dumpsys 里 isOnScreen=false），但 root 仍非 null →
     * {@code GuardService.onTick} 据此一直「跳过计时」，于是**再也不弹题**，
     * 家长看到的就是「该弹不弹」。现在改为要求真的 attached 到窗口。
     */
    /**
     * 2.9.12：按多组窗口参数依次尝试，直到 overlay 真的可见。
     *
     * <p>为什么需要它：MIUI 上 addView 成功但窗口不可见是"假成功"，
     * 光看异常判断不出来。这里用 {@link View#isShown()} +
     * {@link View#getGlobalVisibleRect} 双重确认，不可见就换参数重建。
     *
     * <p>参数组的差异在于：格式（TRANSLUCENT/OPAQUE）、是否抢焦点、
     * 是否限制在状态栏下方。不同 ROM 对这些组合的接受度不同。
     */
    private static boolean addWithFallback(View box) {
        // 2.9.13：**关键修正**——不能 addView 后立刻判可见性。
        // 真机日志显示四组参数全部 visible=false，且每组间隔只有 10~15ms，
        // 这说明窗口还没来得及走完 measure/layout/draw，isShown() 必然是 false。
        // 现在改成：addView 后延迟 250ms 再判；不通过才换下一组。
        final int[][] variants = {
                {WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT},
                {WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                        PixelFormat.OPAQUE},
                {WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        PixelFormat.TRANSLUCENT},
                {WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE},
        };
        tryVariant(box, variants, 0);
        return true;         // 结果由异步回调决定；返回 true 表示"已受理"
    }

    /** 依次尝试第 idx 组参数；异步等 250ms 判可见性，不通过就试下一组。 */
    private static void tryVariant(View box, int[][] variants, int idx) {
        if (idx >= variants.length) {
            logDiag("所有窗口参数组都不可见，放弃 overlay");
            lastError = "悬浮窗被系统隐藏（MIUI 限制）";
            return;
        }
        // 2.9.23：窗口尺寸按**当前屏幕方向**取，不用缓存的竖屏尺寸。
        // 真机事故：横屏时 frame=[Rect(0,140-1200,2670)] —— 窗口还是竖屏的
        // 1200×2670，画在横屏 2670×1200 上，只露出左上角，内容看不全。
        // 2.9.25：MIUI 的 getRealSize/wm size 永远返回竖屏 1200x2670，
        // 即使当前是横屏显示（系统做旋转合成）。所以横屏时必须**手动交换宽高**：
        // 用 max×min 作为窗口尺寸，才能铺满整个横屏。
        android.graphics.Point real = new android.graphics.Point();
        wm.getDefaultDisplay().getRealSize(real);
        int winW = real.x, winH = real.y;
        android.content.Context winCtx = box.getContext();
        if (isLandscape(winCtx)) {
            winW = Math.max(real.x, real.y);
            winH = Math.min(real.x, real.y);
        }
        logDiag("窗口尺寸 " + winW + "x" + winH + " landscape=" + isLandscape(winCtx));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                winW, winH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                variants[idx][0], variants[idx][1]);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (idx > 0) {
            try {
                wm.removeViewImmediate(box);
            } catch (Throwable ignored) {
            }
        }
        try {
            wm.addView(box, lp);
        } catch (Throwable t) {
            String n = t.getClass().getSimpleName();
            lastError = n.contains("BadToken")
                    ? "悬浮窗权限被系统回收（去设置里重新打开）"
                    : "创建失败：" + n;
            logDiag("variant#" + idx + " addView 异常 " + n);
            tryVariant(box, variants, idx + 1);
            return;
        }
        // 等窗口真正画出来再判
        box.postDelayed(() -> {
            boolean ok = checkVisible(box);
            logDiag("overlay variant#" + idx + " visible=" + ok
                    + " shown=" + box.isShown() + " attached=" + box.isAttachedToWindow());
            if (!ok) {
                tryVariant(box, variants, idx + 1);
            }
        }, 250L);
    }

    /** 窗口是否真的在屏幕上可见（isShown + 全局可见矩形）。 */
    private static boolean checkVisible(View v) {
        try {
            // 2.9.13：**不再手动 measure/layout**。
            // 之前那两行会打断 WindowManager 自己的布局流程，
            // 反而让 isShown()/getGlobalVisibleRect 返回错误的 false。
            // 现在只做纯检测：窗口已 attach + isShown + 有实际可见区域。
            if (!v.isAttachedToWindow()) {
                return false;
            }
            if (!v.isShown()) {
                return false;
            }
            int w = v.getWidth();
            int h = v.getHeight();
            if (w <= 0 || h <= 0) {
                return false;
            }
            android.graphics.Rect r = new android.graphics.Rect();
            if (!v.getGlobalVisibleRect(r)) {
                return false;
            }
            return r.width() > 100 && r.height() > 100;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 2.9.12：把 overlay 的每一步写进 CAM_DIAG.log，售后能直接看到卡在哪。 */
    private static void logDiag(String msg) {
        android.util.Log.i("Guard", msg);
        try {
            android.content.Context c = root == null ? null : root.getContext();
            if (c == null) {
                return;
            }
            java.io.File dir = c.getExternalFilesDir(null);
            if (dir == null) {
                dir = c.getFilesDir();
            }
            java.io.File f = new java.io.File(dir, "CAM_DIAG.log");
            if (f.length() > 512 * 1024L) {
                return;
            }
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            try {
                w.write(new java.text.SimpleDateFormat("HH:mm:ss.SSS",
                        java.util.Locale.US).format(new java.util.Date()));
                w.write(" [overlay] ");
                w.write(msg);
                w.write('\n');
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isShowing() {
        View r = root;
        if (r == null) {
            return false;
        }
        if (r.getWindowToken() == null) {
            return false;          // 已经脱离窗口管理器，视为没显示
        }
        return r.isAttachedToWindow() && r.getVisibility() == View.VISIBLE;
    }

    /** 窗口已死就清掉，避免永久卡在「正在显示」。 */
    public static void reapIfDead() {
        View r = root;
        if (r != null && (r.getWindowToken() == null || !r.isAttachedToWindow())) {
            try {
                if (wm != null &&
                        (android.os.Build.VERSION.SDK_INT < 19 || r.isAttachedToWindow())) {
                    wm.removeViewImmediate(r);
                }
            } catch (Throwable ignored) {
            }
            root = null;
        }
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
                lastError = "拿不到 WindowManager（系统异常）";
                return false;
            }
            // 提前判权限：addView 抛的 BadTokenException 文案对家长没有意义，
            // 这里换成一句能照做的（去设置里开「显示在其他应用上层」）。
            if (android.os.Build.VERSION.SDK_INT >= 23
                    && !android.provider.Settings.canDrawOverlays(app)) {
                lastError = "没有悬浮窗权限：设置 → 应用 → 答题锁 → 显示在其他应用上层";
                return false;
            }
            need = overrideNeed > 0 ? overrideNeed : GuardState.questionsPerRound(app);
            pool = QuestionBank.pick(Math.max(need * 2, 6));
            idx = 0;
            correct = 0;

            View box = isLandscape(app) ? buildLandscapeUi(app) : buildPortraitUi(app);

            // 2.9.12：**一次性解决「视频播放时弹不出题」**。
            //
            // 历史（每个都真机验证过）：
            //   fullScreenIntent → MIUI 把渠道降成 IMPORTANCE_MIN，只出通知不顶页
            //   startActivity   → Android 10+ 后台启动被拦（result=102 START_CANCELED）
            //   无障碍顶起       → MIUI 记 MIUILOG-Permission Denied，visibleRequested=false
            //   overlay        → **唯一能挡住 PiP 小窗的通道**（2.9.4/2.9.5 真机确认）
            //
            // 但 overlay 有 MIUI 的"假成功"：addView 不抛异常、lastError 为空，
            // 窗口却 isShown()=false（用户看到的现象就是"要下拉通知才露面"）。
            // 所以这里不再猜某一种窗口参数，而是**加完立刻自检可见性**，
            // 不可见就换下一组参数重建，并把每次结果写进诊断日志。
            lastError = "";
            root = box;
            render(app);
            // 2.9.30：启动方向监控，记录创建时的屏幕方向
            shownRotation = currentRotation();
            UI.removeCallbacks(rotationWatcher);
            UI.post(rotationWatcher);
            boolean visible = addWithFallback(box);
            if (!visible) {
                // 全部参数组都不可见：把 box 收掉，交给上层走通知兜底
                try {
                    wm.removeViewImmediate(box);
                } catch (Throwable ignored) {
                }
                root = null;
                if (lastError.isEmpty()) {
                    lastError = "悬浮窗被系统隐藏（MIUI 限制），已转通知提醒";
                }
                return false;
            }
            return true;
        } catch (Throwable t) {
            android.util.Log.w("Guard", "overlay addView failed", t);
            // 2.3.2：把异常类型留下来。MIUI 上最常见的是 BadTokenException（权限被回收）
            // 和 WindowManager$BadTokenException 的变体，家长看到类型就知道该去开权限。
            String n = t.getClass().getSimpleName();
            if (n.contains("BadToken")) {
                lastError = "悬浮窗权限被系统回收（设置 → 显示在其他应用上层，重新打开）";
            } else {
                lastError = "答题页创建失败：" + n + " " + (t.getMessage() == null ? "" : t.getMessage());
            }
            root = null;
            return false;
        }
    }

    /**
     * 2.9.25：判断当前是否横屏。
     *
     * <p>真机坑：MIUI 的 getRealSize/getRealMetrics/wm size **永远返回竖屏 1200x2670**
     * （系统做旋转合成），所以不能用 Display 宽高判断方向 —— 那样永远是竖屏，
     * 窗口就一直 1200x2670，横屏时只占左边一半。
     * 现在用 Configuration.orientation（系统的方向配置，跟随真实旋转）。
     */
    private static boolean isLandscape(Context app) {
        // 2.9.29：**优先用 Display.getRotation()**。
        // 真机坑：MIUI 固定 wm size=1200x2670（竖），Configuration.orientation
        // 也恒为 PORTRAIT，只有 getRotation() 正确报 ROTATION_90（横）。
        // 之前先判 Configuration 的 PORTRAIT 直接 return false，导致横屏永远
        // 被当成竖屏 —— 窗口 1200x2670 画在横屏上只占左边一半。
        try {
            android.view.Display d = wm == null ? null : wm.getDefaultDisplay();
            if (d != null) {
                int rot = d.getRotation();
                return rot == android.view.Surface.ROTATION_90
                        || rot == android.view.Surface.ROTATION_270;
            }
        } catch (Throwable ignored) {
        }
        // 拿不到 Display 时才退回 Configuration
        try {
            return app.getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 2.9.24：横屏专用布局——左右两栏，与竖屏完全独立，互不干扰。
     *
     * <p>竖屏那套垂直单栏在横屏（高仅 1200px）下塞不下，题目/选项/逃生口
     * 全挤在一起。横屏改成：左栏（题目卡 + 进度 + 反馈 + 逃生口）、
     * 右栏（2×2 选项 + 家长放行），高度需求减半，各元素都用 dp 固定尺寸，
     * 不依赖弹性留白，绝不互相挤压。
     */
    private static View buildLandscapeUi(final Context app) {
        LinearLayout box = new LinearLayout(app);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackground(Ui.sky(app));
        box.setGravity(Gravity.CENTER);
        box.setPadding(Ui.dp(app, 20), Ui.dp(app, 16), Ui.dp(app, 20), Ui.dp(app, 16));
        box.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ══ 左栏：品牌 + 进度点 + 题目卡 + 反馈 + 逃生口 ══
        LinearLayout left = new LinearLayout(app);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER);
        left.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f));

        TextView brand = new TextView(app);
        brand.setText("答题锁");
        brand.setTextSize(13);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(Ui.PRIMARY);
        brand.setGravity(Gravity.CENTER);
        left.addView(brand, matchWrap());

        progressTxt = new TextView(app);
        progressTxt.setTextSize(14);
        progressTxt.setTextColor(Ui.SUB);
        progressTxt.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pg = matchWrap();
        pg.topMargin = Ui.dp(app, 6);
        left.addView(progressTxt, pg);

        LinearLayout dotsBox = new LinearLayout(app);
        dotsBox.setOrientation(LinearLayout.HORIZONTAL);
        dotsBox.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dotsLp = matchWrap();
        dotsLp.topMargin = Ui.dp(app, 10);
        left.addView(dotsBox, dotsLp);
        int shown = Math.min(Math.max(need, 1), 8);
        dots = new View[shown];
        int dot = Ui.dp(app, 9);
        for (int i = 0; i < shown; i++) {
            View d = new View(app);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dot, dot);
            dlp.rightMargin = i == shown - 1 ? 0 : Ui.dp(app, 8);
            d.setLayoutParams(dlp);
            d.setBackground(Ui.round(Ui.CARD, 4, app));
            dots[i] = d;
            dotsBox.addView(d);
        }

        LinearLayout qCard = new LinearLayout(app);
        qCard.setOrientation(LinearLayout.VERTICAL);
        qCard.setGravity(Gravity.CENTER);
        qCard.setBackground(Ui.round(Ui.CARD, 20, app));
        qCard.setPadding(Ui.dp(app, 18), Ui.dp(app, 20), Ui.dp(app, 18), Ui.dp(app, 20));
        LinearLayout.LayoutParams qc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        qc.topMargin = Ui.dp(app, 14);
        qc.bottomMargin = Ui.dp(app, 14);
        questionTxt = new TextView(app);
        questionTxt.setTextColor(Ui.INK);
        questionTxt.setTextSize(22);
        questionTxt.setTypeface(Typeface.DEFAULT_BOLD);
        questionTxt.setMaxLines(6);
        questionTxt.setEllipsize(TextUtils.TruncateAt.END);
        questionTxt.setGravity(Gravity.CENTER);
        questionTxt.setLineSpacing(Ui.dp(app, 4), 1f);
        qCard.addView(questionTxt, matchWrap());
        left.addView(qCard, qc);

        hintTxt = new TextView(app);
        hintTxt.setText("答对 " + need + " 道才能继续使用手机");
        hintTxt.setTextColor(Ui.SUB);
        hintTxt.setTextSize(14);
        hintTxt.setGravity(Gravity.CENTER);
        left.addView(hintTxt, matchWrap());

        LinearLayout skipRow = new LinearLayout(app);
        skipRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(app, 10);
        skipUnknown = skipBtn(app, "我不会", true);
        skipNotLearned = skipBtn(app, "没学过", true);
        LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s1.rightMargin = Ui.dp(app, 6);
        LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s2.leftMargin = Ui.dp(app, 6);
        skipUnknown.setLayoutParams(s1);
        skipNotLearned.setLayoutParams(s2);
        skipUnknown.setOnClickListener(v -> onSkip(app, "unknown"));
        skipNotLearned.setOnClickListener(v -> onSkip(app, "notlearned"));
        skipRow.addView(skipUnknown);
        skipRow.addView(skipNotLearned);
        left.addView(skipRow, slp);
        box.addView(left);

        // 中间分隔
        View divider = new View(app);
        divider.setBackgroundColor(0xFFDCE5F2);
        box.addView(divider, new LinearLayout.LayoutParams(Ui.dp(app, 1),
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ══ 右栏：2×2 选项 + 家长放行 ══
        LinearLayout right = new LinearLayout(app);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.CENTER);
        right.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        right.setPadding(Ui.dp(app, 14), 0, Ui.dp(app, 6), 0);

        opts = new Button[4];
        int gap = Ui.dp(app, 12);
        for (int row = 0; row < 2; row++) {
            LinearLayout rowBox = new LinearLayout(app);
            rowBox.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (row == 0) {
                rowLp.bottomMargin = gap;
            }
            for (int col = 0; col < 2; col++) {
                final int which = row * 2 + col;
                Button b = Ui.option(app, "", null);
                b.setTextSize(18);
                b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setAllCaps(false);
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (col == 1) {
                    bp.leftMargin = gap;
                }
                b.setLayoutParams(bp);
                b.setOnClickListener(v -> onPick(app, which));
                opts[which] = b;
                rowBox.addView(b);
            }
            right.addView(rowBox, rowLp);
        }

        TextView bypass = new TextView(app);
        bypass.setText("家长免答题");
        bypass.setTextSize(13);
        bypass.setTextColor(Ui.PRIMARY_DK);
        bypass.setGravity(Gravity.CENTER);
        bypass.setPadding(0, Ui.dp(app, 12), 0, Ui.dp(app, 4));
        bypass.setOnClickListener(v -> PinGate.verify(app, () -> {
            GuardState.releaseRound(app);
            GuardState.resumeMediaIfPaused(app);
            hide();
            GuardState.backToPreviousApp(app);
            Toast.makeText(app, "已放行，可继续使用", Toast.LENGTH_SHORT).show();
        }, () -> { }));
        right.addView(bypass, matchWrap());
        box.addView(right);

        return box;
    }

    /** 竖屏布局：垂直单栏（已验证，保持原样）。 */
    private static View buildPortraitUi(final Context app) {
                android.graphics.Point rp = new android.graphics.Point();
                wm.getDefaultDisplay().getRealSize(rp);
                boolean land = false;   // 竖屏布局固定
                int padH = Ui.dp(app, land ? 24 : 22);

                LinearLayout box = new LinearLayout(app);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setBackground(Ui.sky(app));
                box.setGravity(Gravity.CENTER);
                box.setPadding(padH, Ui.dp(app, land ? 12 : 24), padH, Ui.dp(app, land ? 10 : 18));
                box.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                // ── 顶部：品牌 + 剩余题数 ──
                LinearLayout topRow = new LinearLayout(app);
                topRow.setOrientation(LinearLayout.HORIZONTAL);
                topRow.setGravity(Gravity.CENTER_VERTICAL);

                TextView brand = new TextView(app);
                brand.setText("答题锁");
                brand.setTextSize(12);
                brand.setTypeface(Typeface.DEFAULT_BOLD);
                brand.setTextColor(Ui.PRIMARY);
                brand.setLetterSpacing(0.12f);
                topRow.addView(brand, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                progressTxt = new TextView(app);
                progressTxt.setTextSize(13);
                progressTxt.setTextColor(Ui.SUB);
                topRow.addView(progressTxt, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                box.addView(topRow, matchWrap());

                // ── 进度点：答对一道填一格 ──
                LinearLayout dotsBox = new LinearLayout(app);
                dotsBox.setOrientation(LinearLayout.HORIZONTAL);
                dotsBox.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams dotsLp = matchWrap();
                dotsLp.topMargin = Ui.dp(app, 12);
                box.addView(dotsBox, dotsLp);

                int shown = Math.min(Math.max(need, 1), 8);
                dots = new View[shown];
                int dot = Ui.dp(app, 8);
                for (int i = 0; i < shown; i++) {
                    View d = new View(app);
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dot, dot);
                    dlp.rightMargin = i == shown - 1 ? 0 : Ui.dp(app, 7);
                    d.setLayoutParams(dlp);
                    d.setBackground(Ui.round(Ui.CARD, 4, app));
                    dots[i] = d;
                    dotsBox.addView(d);
                }
                if (need > shown) {
                    TextView more = new TextView(app);
                    more.setText("+" + (need - shown));
                    more.setTextSize(11);
                    more.setTextColor(Ui.SUB);
                    more.setPadding(Ui.dp(app, 2), 0, 0, 0);
                    dotsBox.addView(more);
                }

                // 弹性留白：把题目压到视觉中心（横屏时压缩，避免内容被挤出屏幕）
                box.addView(new View(app), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, land ? 0.15f : 0.85f));

                // ── 题目卡 ──
                LinearLayout qCard = new LinearLayout(app);
                qCard.setOrientation(LinearLayout.VERTICAL);
                qCard.setGravity(Gravity.CENTER);
                qCard.setBackground(Ui.round(Ui.CARD, 22, app));
                int qPad = Ui.dp(app, land ? 14 : 18);
                qCard.setPadding(qPad, qPad, qPad, qPad);

                questionTxt = new TextView(app);
                questionTxt.setTextColor(Ui.INK);
                questionTxt.setTextSize(land ? 18 : 30);
                questionTxt.setTypeface(Typeface.DEFAULT_BOLD);
                questionTxt.setMaxLines(4);
                questionTxt.setEllipsize(TextUtils.TruncateAt.END);
                questionTxt.setGravity(Gravity.CENTER);
                questionTxt.setLineSpacing(Ui.dp(app, 3), 1f);
                qCard.addView(questionTxt, matchWrap());
                box.addView(qCard, matchWrap());

                box.addView(new View(app), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(app, land ? 8 : 18)));

                // ── 选项：2×2 网格，单手可及 ──
                opts = new Button[4];
                int cellH = Ui.dp(app, land ? 44 : 92);
                int gap = Ui.dp(app, 12);
                for (int row = 0; row < 2; row++) {
                    LinearLayout rowBox = new LinearLayout(app);
                    rowBox.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rowLp = matchWrap();
                    if (row == 0) {
                        rowLp.bottomMargin = gap;
                    }
                    for (int col = 0; col < 2; col++) {
                        final int which = row * 2 + col;
                        Button b = Ui.option(app, "", null);
                        b.setTextSize(land ? 16 : 26);
                        b.setTypeface(Typeface.DEFAULT_BOLD);
                        b.setAllCaps(false);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, cellH, 1f);
                        if (col == 1) {
                            lp.leftMargin = gap;
                        }
                        b.setLayoutParams(lp);
                        b.setOnClickListener(v -> onPick(app, which));
                        opts[which] = b;
                        rowBox.addView(b);
                    }
                    box.addView(rowBox, rowLp);
                }

                box.addView(new View(app), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(app, land ? 8 : 20)));

                // ── 反馈条：紧贴选项下方 ──
                // 为什么不在屏幕最底：孩子点完选项，视线正落在选项区（屏幕上半），
                // 提示放最底等于没提示 —— 2.2.14 回归时实测到这一点。
                // 默认是灰字说明，答错时变成红底白字「正确答案是 36」，颜色/位置双重强调。
                hintTxt = new TextView(app);
                hintTxt.setText("答对 " + need + " 道才能继续使用手机");
                hintTxt.setTextColor(Ui.SUB);
                hintTxt.setTextSize(14);
                hintTxt.setGravity(Gravity.CENTER);
                hintTxt.setPadding(Ui.dp(app, 14), Ui.dp(app, 12), Ui.dp(app, 14), Ui.dp(app, 12));
                box.addView(hintTxt, matchWrap());

                // 2.7.4：与电视端对齐——每道题给两个「逃生口」。
                // 孩子确实不会 / 还没学到，不该被迫瞎猜。电视端 2.1.3 就有，手机端一直缺，
                // 两端逻辑不一致（用户指出）。
                // 刻意不进 opts[] 计分链：混进去会打乱 answer 下标，把判分改坏。
                LinearLayout skipRow = new LinearLayout(app);
                skipRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.topMargin = Ui.dp(app, 10);
                skipUnknown = skipBtn(app, "我不会", land);
                skipNotLearned = skipBtn(app, "没学过", land);
                LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                s1.rightMargin = Ui.dp(app, 6);
                LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                s2.leftMargin = Ui.dp(app, 6);
                skipUnknown.setLayoutParams(s1);
                skipNotLearned.setLayoutParams(s2);
                skipUnknown.setOnClickListener(v -> onSkip(app, "unknown"));
                skipNotLearned.setOnClickListener(v -> onSkip(app, "notlearned"));
                skipRow.addView(skipUnknown);
                skipRow.addView(skipNotLearned);
                box.addView(skipRow, slp);

                box.addView(new View(app), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, land ? 0.15f : 1f));

                // 家长免答题：降级为文字链接，开 PIN 门，过则直接放行本轮
                TextView bypass = new TextView(app);
                bypass.setText("家长免答题");
                bypass.setTextSize(14);
                bypass.setTextColor(Ui.PRIMARY_DK);
                bypass.setGravity(Gravity.CENTER);
                bypass.setPadding(0, Ui.dp(app, 12), 0, Ui.dp(app, 6));
                bypass.setOnClickListener(v -> PinGate.verify(app, () -> {
                    GuardState.releaseRound(app);
                    GuardState.resumeMediaIfPaused(app);   // 2.9.8：放行后恢复播放
                    hide();
                    GuardState.backToPreviousApp(app);
                    Toast.makeText(app, "已放行，可继续使用", Toast.LENGTH_SHORT).show();
                }, () -> { /* 返回键：关掉口令卡，回到答题页 */ }));
                box.addView(bypass, matchWrap());
        return box;
    }

    private static void render(Context app) {
        shownAtMs = System.currentTimeMillis();
        skipChecked = false;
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
        progressTxt.setText("还差 " + (need - correct) + " 道");
        questionTxt.setText(q.text);
        hintTxt.setTextColor(Ui.SUB);
        hintTxt.setTextSize(14);
        hintTxt.setBackground(null);
        hintTxt.setText("答对 " + need + " 道才能继续使用手机");
        for (int i = 0; i < 4; i++) {
            opts[i].setText(q.options[i]);
            opts[i].setEnabled(true);
            opts[i].setAlpha(1f);
            opts[i].setBackground(Ui.round(Ui.CARD, 18, app));
        }
        if (dots != null) {
            for (int i = 0; i < dots.length; i++) {
                dots[i].setBackground(Ui.round(i < correct ? Ui.PRIMARY : Ui.CARD, 4, app));
            }
        }
    }

    /** 2.7.4：「我不会 / 没学过」按钮样式，与电视端 skipOption 观感一致。 */
    private static TextView skipBtn(Context app, String text, boolean land) {
        TextView t = new TextView(app);
        t.setText(text);
        t.setTextSize(land ? 15 : 16);
        t.setTextColor(Ui.SUB);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(app, 10), Ui.dp(app, 12), Ui.dp(app, 10), Ui.dp(app, 12));
        t.setBackground(Ui.round(Ui.SOFT, 14, app));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /**
     * 2.7.4：跳过本题（我不会 / 没学过）。
     *
     * <p>与电视端 {@code QuizActivity.skipAnswer} 对齐：
     * ① 计入统计（unknown / notlearned）；② 不算答错、不进「答错了」文案；
     * ③ 换一道不同知识点的题，不让孩子原地卡住；④ 有防连点闸门。
     */
    private static void onSkip(Context app, String kind) {
        if (skipChecked) {
            return;
        }
        long elapsed = System.currentTimeMillis() - shownAtMs;
        if (elapsed < 1200L) {
            android.util.Log.i("Guard", "quiz skip too fast " + elapsed + "ms, ignored");
            return;
        }
        skipChecked = true;
        try {
            GuardState.noteQuizSkip(app, kind);
        } catch (Throwable ignored) {
        }
        // 不追加同知识点题：孩子已说这块没学到，继续抽只会原地卡住
        idx++;
        if (idx >= pool.size()) {
            pool = QuestionBank.pick(Math.max(need * 2, 6));
            idx = 0;
        }
        if (hintTxt != null) {
            hintTxt.setTextColor(Ui.SUB);
            hintTxt.setText("这道先跳过，换一道");
        }
        render(app);
    }

    private static void onPick(Context app, int which) {
        QuestionBank.Q q = pool.get(idx);
        for (Button b : opts) {
            b.setEnabled(false);
        }
        if (which == q.answer) {
            opts[which].setBackground(Ui.round(Ui.GREEN, 18, app));
            correct++;
            idx++;
            if (dots != null) {
                for (int i = 0; i < dots.length; i++) {
                    dots[i].setBackground(Ui.round(i < correct ? Ui.PRIMARY : Ui.CARD, 4, app));
                }
            }
            if (progressTxt != null) {
                progressTxt.setText(correct >= need ? "答对啦" : "还差 " + (need - correct) + " 道");
            }
            UI.postDelayed(() -> render(app), 380);
        } else {
            opts[which].setBackground(Ui.round(Ui.RED, 18, app));
            opts[q.answer].setBackground(Ui.round(Ui.GREEN, 18, app));
            if (hintTxt != null) {
                hintTxt.setBackground(Ui.round(0xFFFFE3E6, 14, app));
                hintTxt.setTextColor(0xFFB3323F);
                hintTxt.setTextSize(17);
                hintTxt.setText("正确答案是 " + q.options[q.answer] + "，下一题加油");
            }
            idx++;
            // 1.6 秒：1.1 秒时孩子刚看清红绿标色就换题了，等于没学到
            UI.postDelayed(() -> render(app), 1600);
        }
    }

    private static void finishOk(Context app) {
        GuardState.addHistory(app, correct, need);
        GuardState.completeRound(app);
        GuardState.resumeMediaIfPaused(app);      // 2.9.8：答完后恢复播放
        Toast.makeText(app, "答对啦，可以继续使用", Toast.LENGTH_SHORT).show();
        hide();
        // 2.9.5：双层保障下，overlay 这层答完要把下面那层 Activity 也收掉，
        // 否则孩子看到两个答题界面叠着。
        QuizActivity.dismissIfOpen();
    }

    public static void hide() {
        if (root == null) {
            return;
        }
        UI.removeCallbacks(rotationWatcher);   // 2.9.30：关闭时停掉方向监控
        shownRotation = -1;
        try {
            wm.removeView(root);
        } catch (Throwable ignored) {
        }
        root = null;
        pool = null;
        dots = null;
        opts = null;
        progressTxt = null;
        questionTxt = null;
        hintTxt = null;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
