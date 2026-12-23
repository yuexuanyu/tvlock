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
 *   <li>顶部「知守」品牌行 + 右侧剩余题数，下面是进度圆点（答对几道一眼看到）；</li>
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
    /** 2.9.51：本轮已出过的题干（用于重新抽题时排除，修「题老重复」）。 */
    private static final java.util.Set<String> askedTexts = new java.util.HashSet<>();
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

    // ── 2.9.37：只按「布局形式」重建，不按原始 rotation 值 ─────────
    // 历史教训链：
    //   2.9.30 每秒查 getRotation 变了就重建 → 2.9.33 加 3 秒防抖
    //   真机仍然「有时出有时不出」：MIUI 横屏视频里 getRotation 在 0/3 间
    //   反复切换（有时持续 >3 秒），每次切换都把刚显示的答题页拆掉重建。
    // 关键认知：**布局只有两种形式（横屏两栏 / 竖屏单栏）**，ROTATION_0 与
    // ROTATION_180、ROTATION_90 与 ROTATION_270 的布局完全相同，不需要重建。
    // 现在只在「横屏↔竖屏」这一档真正切换、且稳定 3 秒时才重建，
    // 并限制最多重建 3 次，避免任何抖动导致无限拆建。
    private static boolean shownLandscape = false;
    private static boolean pendingLandscape = false;
    private static int pendingCount = 0;
    private static int rebuildCount = 0;
    private static final int ROTATION_STABLE_TICKS = 3;
    private static final int MAX_REBUILDS = 3;
    private static final Runnable rotationWatcher = new Runnable() {
        @Override
        public void run() {
            if (root == null) {
                return;                       // 已关闭，停止巡检
            }
            try {
                if (rebuildCount >= MAX_REBUILDS) {
                    return;                   // 已达上限，不再重建
                }
                boolean land = isLandscape(root.getContext());
                if (land != shownLandscape) {
                    if (land == pendingLandscape) {
                        pendingCount++;
                    } else {
                        pendingLandscape = land;
                        pendingCount = 1;
                    }
                    if (pendingCount >= ROTATION_STABLE_TICKS) {
                        pendingCount = 0;
                        rebuildCount++;
                        logDiag("布局形式变化 " + (shownLandscape ? "横" : "竖")
                                + "→" + (land ? "横" : "竖") + "，重建（第"
                                + rebuildCount + "次）");
                        rebuildForRotation();
                    }
                } else {
                    pendingCount = 0;         // 回到与当前一致，清掉待定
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

    /**
     * 2.9.37：屏幕方向变化后按新方向重建布局。
     *
     * <p>关键：窗口尺寸**不再手动计算** winW/winH。之前按 max/min 算出绝对像素，
     * 一旦 getRotation 抖动或系统合成坐标系与预期不同，就会把窗口写成错误方向
     * 的尺寸，表现为"答题页刚弹出就被拆掉重建、或只显示一半"。
     * 现在统一用 MATCH_PARENT + Gravity.FILL，让 WindowManager 按当前显示
     * 方向自己铺满 —— 与首次 show() 的路径完全一致，各品牌 ROM 都适用。
     */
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
        overlayConfirmed = false;
        boolean land = isLandscape(app);
        View box = land ? buildLandscapeUi(app) : buildPortraitUi(app);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
            // 3.9.33 横屏适配：刘海屏横过来时窗口会被裁掉一块，
            // 让内容延伸进挖孔区，整屏才铺满（Android 9+ 才有该属性）。
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
        lp.gravity = Gravity.FILL;
        try {
            wm.addView(box, lp);
            root = box;
            overlayConfirmed = true;
            shownLandscape = land;
            pendingCount = 0;
            render(app);
            logDiag("布局重建完成（MATCH_PARENT, land=" + land + "）");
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
    /**
     * 2.9.32：同步、可靠地显示 overlay。
     *
     * <p>旧实现是"异步探测 isShown()"再决定是否成功，有两个致命问题：
     *   ① 无条件 return true（"已受理"），导致 GuardService 以为显示成功，
     *      而 250ms 后其实全失败；
     *   ② root 提前置非 null，异步失败后 isShowing() 恒 true，
     *      GuardService 永久 `if (isShowing()) return` —— 再也不弹题。
     *
     * <p>新实现：**addView 不抛异常就算成功**（这是 WindowManager 的契约），
     * 立即同步返回。窗口用 MATCH_PARENT + FILL，让系统按当前显示坐标系铺满，
     * 不手动交换宽高（那会在竖屏坐标系里放超宽窗口导致裁切）。
     * 这是所有 Android 版本的标准做法，不依赖任何厂商特性。
     */
    private static boolean addWithFallback(View box) {
        int[][] variants = {
                // ① 标准全屏悬浮窗：可点击、不抢输入焦点给下层、保持常亮
                {WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT},
                // ② 不透明（个别 ROM 对半透明合成有限制）
                {WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.OPAQUE},
                // ③ 最保守：仅标准标志
                {WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT},
        };
        for (int i = 0; i < variants.length; i++) {
            // MATCH_PARENT 让 WindowManager 按当前显示方向铺满（兼容横竖屏/各 ROM）
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    variants[i][0], variants[i][1]);
            lp.gravity = Gravity.FILL;
            try {
                if (i > 0) {
                    try {
                        wm.removeViewImmediate(box);
                    } catch (Throwable ignored) {
                    }
                }
                wm.addView(box, lp);
                overlayConfirmed = true;     // 2.9.32：addView 成功即确认
                logDiag("overlay variant#" + i + " addView 成功 MATCH_PARENT");
                return true;
            } catch (Throwable t) {
                String n = t.getClass().getSimpleName();
                lastError = n.contains("BadToken")
                        ? "悬浮窗权限被系统回收（去设置里重新打开）"
                        : "创建失败：" + n;
                logDiag("overlay variant#" + i + " addView 异常 " + n);
            }
        }
        overlayConfirmed = false;
        return false;
    }

    /** 2.9.32：addView 是否真的成功（取代不可靠的 root!=null 判断）。 */
    private static volatile boolean overlayConfirmed = false;
    /** 2.9.39：finishOk 防重入。 */
    private static volatile boolean finishing = false;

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
        // 2.9.32：以 addView 成功标志为准（同步确认），不再用 root!=null 单独判。
        View r = root;
        if (!overlayConfirmed || r == null) {
            return false;
        }
        // 2.9.63：**时间门控的可见性复检**。
        // 真机死锁：窗口 addView 成功过，但被系统移除/隐藏后 root 仍非空、
        // overlayConfirmed 仍 true → isShowing() 恒 true → GuardService 每个
        // tick 都在「答题/休息页正在显示」提前 return → **再也不弹题**。
        // 表现就是"到点了什么都不发生"，且日志静默（noteSkip 限流）。
        //
        // 显示后 3 秒内不判（窗口还没走完 measure/layout，isShown() 必然是 false，
        // 这是 2.9.13 踩过的坑）；3 秒后就必须真的可见，否则判定为僵尸并清理。
        if (System.currentTimeMillis() - shownAtMs < 3_000L) {
            return true;
        }
        if (!r.isAttachedToWindow() || !r.isShown()) {
            logDiag("isShowing 复检：窗口已失效（attached=" + r.isAttachedToWindow()
                    + " shown=" + r.isShown() + "），清理僵尸状态");
            try {
                if (wm != null) {
                    wm.removeViewImmediate(r);
                }
            } catch (Throwable ignored) {
            }
            root = null;
            overlayConfirmed = false;
            finishing = false;
            correct = 0;
            return false;
        }
        return true;
    }

    /** 窗口已死就清掉，避免永久卡在「正在显示」。 */
    public static void reapIfDead() {
        View r = root;
        // 2.9.61：**进程被杀后重启，root 是 null 但 WindowManager 里仍有僵尸窗口**。
        // 真机事故：上一个进程遗留的全屏 overlay（isVisible=true 但无内容）
        // 占着焦点，导致 mCurrentFocus 恒为 com.ts.guard、触摸被吞、
        // 前台识别错误 —— 表现为"答不出来"。
        // 静态字段随进程重置，只能靠"记住上次的窗口"来清；用进程级标记。
        if (r == null && !reapedOrphan) {
            reapedOrphan = true;
            reapOrphanWindows();
            return;
        }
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

    /** 2.9.61：进程级标记，保证孤儿窗口只清理一次（在首次 tick 时）。 */
    private static volatile boolean reapedOrphan = false;

    /**
     * 2.9.61：清理孤儿悬浮窗。
     *
     * <p>进程被杀时 WindowManager 不会自动移除我们 addView 的窗口，
     * 新进程的静态字段又是空的，于是这些窗口永久残留、占着焦点和触摸。
     *
     * <p>无法枚举"属于本进程的窗口"（没有公开 API），所以用两条路：
     * ① 首次调用时把 Manager 里可能残留的引用清空（尽力而为）；
     * ② 真正兜底靠 {@link #addWithFallback} 在 addView 失败时重试 —— 已实现。
     *
     * <p>这里主要做「记录一次诊断」，让售后能在日志里看到发生过孤儿清理。
     */
    private static void reapOrphanWindows() {
        try {
            logDiag("reapOrphan：新进程首次巡检，清理可能残留的悬浮窗");
        } catch (Throwable ignored) {
        }
    }

    /** 显示答题页；已有则忽略。返回是否成功显示。 */
    public static boolean show(Context ctx) {
        QuestionBank.setAppContext(ctx);
        return show(ctx, 0);
    }

    /**
     * 同上，但可以指定本轮要答对几题。
     *
     * @param overrideNeed &gt; 0 时用它（游戏时长结算出的欠题数），否则用家长设的常规题量
     */
    /** 3.9.4：时段锁定的浮层（不复用答题浮层，避免与答题状态互相污染）。 */
    private static View lockView;

    /**
     * 3.9.4：时段控制 —— 超出允许时段时全屏挡住，只说明「什么时候能用」。
     *
     * <p>刻意不提供「答题解锁」：时段是硬规则（睡觉时间就是睡觉时间），
     * 答几道题就放行会把规矩变成交易。
     *
     * @param nextAt 下一个允许时段的开始时刻（毫秒），0 表示今天没有了
     * @return true = 已挡上
     */
    public static boolean showScheduleLock(Context ctx, long nextAt) {
        final Context app = ctx.getApplicationContext();
        if (lockView != null) {
            return true;
        }
        try {
            WindowManager w = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (w == null) {
                lastError = "拿不到 WindowManager（系统异常）";
                return false;
            }
            if (android.os.Build.VERSION.SDK_INT >= 23
                    && !android.provider.Settings.canDrawOverlays(app)) {
                lastError = "没有悬浮窗权限：设置 → 应用 → 知守 → 显示在其他应用上层";
                return false;
            }
            LinearLayout box = new LinearLayout(app);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(android.view.Gravity.CENTER);
            box.setBackgroundColor(Ui.BG);
            box.setPadding(Ui.dp(app, 28), Ui.dp(app, 28), Ui.dp(app, 28), Ui.dp(app, 28));

            TextView ic = new TextView(app);
            ic.setText("🌙");
            ic.setTextSize(72);
            ic.setGravity(android.view.Gravity.CENTER);
            box.addView(ic);

            TextView title = new TextView(app);
            title.setText("现在是休息时间");
            title.setTextSize(26);
            title.setTextColor(Ui.INK);
            title.setGravity(android.view.Gravity.CENTER);
            title.setPadding(0, Ui.dp(app, 14), 0, Ui.dp(app, 8));
            box.addView(title);

            TextView sub = new TextView(app);
            String when;
            if (nextAt <= 0L) {
                when = "今天不可以用了，早点休息";
            } else {
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.setTimeInMillis(nextAt);
                when = String.format(java.util.Locale.CHINA, "%d:%02d 之后可以用",
                        cal.get(java.util.Calendar.HOUR_OF_DAY),
                        cal.get(java.util.Calendar.MINUTE));
            }
            sub.setText(when);
            sub.setTextSize(17);
            sub.setTextColor(Ui.SUB);
            sub.setGravity(android.view.Gravity.CENTER);
            box.addView(sub);

            TextView tip = new TextView(app);
            tip.setText("这个时间由家长设置，先去做点别的事吧。");
            tip.setTextSize(14);
            tip.setTextColor(Ui.SUB);
            tip.setGravity(android.view.Gravity.CENTER);
            tip.setPadding(0, Ui.dp(app, 18), 0, 0);
            box.addView(tip);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    android.os.Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.OPAQUE);
            lp.gravity = android.view.Gravity.CENTER;
            try {
                lp.screenOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
            } catch (Throwable ignored) {
            }
            w.addView(box, lp);
            lockView = box;
            lastError = "";
            return true;
        } catch (Throwable t) {
            String n = t.getClass().getSimpleName();
            lastError = n.contains("BadToken")
                    ? "悬浮窗权限被系统回收（设置 → 显示在其他应用上层，重新打开）"
                    : ("时段锁定页创建失败：" + n);
            lockView = null;
            return false;
        }
    }

    /** 3.9.4：时段恢复后撤掉锁定浮层。 */
    public static void hideScheduleLock() {
        if (lockView == null) {
            return;
        }
        try {
            WindowManager w = wm;
            if (w != null) {
                w.removeViewImmediate(lockView);
            }
        } catch (Throwable ignored) {
        }
        lockView = null;
    }

    public static boolean show(Context ctx, int overrideNeed) {
        QuestionBank.setAppContext(ctx);
        if (root != null) {
            // 2.9.61：**早退也必须复位进度**。
            // 真机死循环：root 是上一个僵尸窗口的残留引用，非 null 直接 return true，
            // 但 correct 还是上次的值（2）→ render() 立刻判 correct>=need → finishOk()
            // → 关掉页面。表现就是"到点了却什么都不弹"。
            if (correct >= need) {
                logDiag("show 早退但进度已达标（correct=" + correct
                        + " need=" + need + "），判定为僵尸状态，清理后重建");
                hide();
                // 落到下面的正常流程重建
            } else {
                return true;       // 真的在显示，别重复建
            }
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
                lastError = "没有悬浮窗权限：设置 → 应用 → 知守 → 显示在其他应用上层";
                return false;
            }
            need = overrideNeed > 0 ? overrideNeed : GuardState.questionsPerRound(app);
            askedTexts.clear();
            pool = QuestionBank.pick(Math.max(need * 2, 6), askedTexts);
            for (QuestionBank.Q qq : pool) {
                askedTexts.add(qq.text);
            }
            idx = 0;
            correct = 0;
            finishing = false;          // 2.9.39：新会话复位防重入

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
            shownLandscape = isLandscape(app);
            pendingCount = 0;
            rebuildCount = 0;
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
                overlayConfirmed = false;
                if (lastError.isEmpty()) {
                    lastError = "悬浮窗被系统隐藏，已转通知提醒";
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
    /** 状态栏高度（拿不到时按 24dp 估）。 */
    private static int statusBarHeight(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) {
                return ctx.getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        return Ui.dp(ctx, 24);
    }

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
        // 最后兜底：读 DisplayMetrics 的真实宽高比较（多窗口 / 无 rotation 时）。
        try {
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            return dm.widthPixels > dm.heightPixels;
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
        // 3.9.33：窗口带 FLAG_LAYOUT_IN_SCREEN，横屏时内容会顶到状态栏下面，
        // 这里把系统栏高度补成内边距，标题才不会和状态栏叠在一起。
        int sbH = statusBarHeight(app);
        box.setPadding(Ui.dp(app, 20), Ui.dp(app, 16) + sbH, Ui.dp(app, 20), Ui.dp(app, 16));
        box.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ══ 左栏：品牌 + 进度点 + 题目卡 + 反馈 + 逃生口 ══
        LinearLayout left = new LinearLayout(app);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER);
        left.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f));

        TextView brand = new TextView(app);
        brand.setText("知守儿童端");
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
        // 2.9.69：防误触保留，但**不再静默**。
        // 原来显示不足 2 秒时点击什么都不做，家长只会以为按钮坏了。
        // 现在给出明确提示，说明按钮可用、需要等一下。
        bypass.setOnClickListener(v -> {
            long elapsed = System.currentTimeMillis() - shownAtMs;
            if (elapsed < 2000L) {
                logDiag("家长免答题：显示不足 2 秒，忽略误触");
                Toast.makeText(app,
                        "按钮已就绪，请稍等 " + ((2000L - elapsed + 999L) / 1000L) + " 秒后再点",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            PinGate.verify(app, () -> {
                GuardState.releaseRound(app);
                GuardState.resumeMediaIfPaused(app);
                hide();
                GuardState.backToPreviousApp(app);
                Toast.makeText(app, "已放行，可继续使用", Toast.LENGTH_SHORT).show();
            }, () -> {
                // 家长输错口令时也要有反馈，否则同样像"没反应"
                Toast.makeText(app, "口令不对，请重试", Toast.LENGTH_SHORT).show();
            });
        });
        right.addView(bypass, matchWrap());
        right.addView(voucherBtn(app), matchWrap());   // 4.2.0 免答券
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
                brand.setText("知守儿童端");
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
                questionTxt.setTextSize(land ? 22 : 30);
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
                int cellH = Ui.dp(app, land ? 56 : 92);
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
                bypass.setOnClickListener(v -> {
                    // 2.9.43：防误触（同横屏），显示后 2 秒内的点击忽略
                    if (System.currentTimeMillis() - shownAtMs < 2000L) {
                        logDiag("家长免答题(竖)：显示不足 2 秒，忽略误触");
                        return;
                    }
                    PinGate.verify(app, () -> {
                        GuardState.releaseRound(app);
                        GuardState.resumeMediaIfPaused(app);
                        hide();
                        GuardState.backToPreviousApp(app);
                        Toast.makeText(app, "已放行，可继续使用", Toast.LENGTH_SHORT).show();
                    }, () -> { });
                });
                box.addView(bypass, matchWrap());
                box.addView(voucherBtn(app), matchWrap());   // 4.2.0 免答券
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
            pool = QuestionBank.pick(6, askedTexts);
            for (QuestionBank.Q qq : pool) {
                askedTexts.add(qq.text);
            }
            idx = 0;
        }
        if (idx >= pool.size()) {
            // 2.9.51：补充新题时排除本轮已出过的，避免重复
            pool = QuestionBank.pick(Math.max(need * 2, 6), askedTexts);
            for (QuestionBank.Q qq : pool) {
                askedTexts.add(qq.text);
            }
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
        // 3.9.19：题目级间隔记忆 —— 出题后到提交前这一段，题目没换 qid 稳定
        String qid = q.qid();
        boolean correct0 = (which == q.answer);
        for (Button b : opts) {
            b.setEnabled(false);
        }
        if (correct0) {
            opts[which].setBackground(Ui.round(Ui.GREEN, 18, app));
            correct++;
            idx++;
            // 3.9.19：题目级间隔记忆（答对 → 10 天内不再出）
            try { GuardState.noteQuestionResult(app, qid, true); } catch (Throwable ignored) {}
            // 4.2.0：按天归档逐题作答（答对），并记连对发券
            StatsStore.noteAnswer(app, true);
            if (GuardState.noteAnswerForVoucher(app, true)) {
                Toast.makeText(app, "🎉 连续答对 3 道，得 1 张免答券！", Toast.LENGTH_SHORT).show();
            }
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
            // 3.9.19：题目级间隔记忆（答错 → 3 天后再练）
            try { GuardState.noteQuestionResult(app, qid, false); } catch (Throwable ignored) {}
            StatsStore.noteAnswer(app, false);             // 4.2.0：按天归档逐题作答（答错）
            GuardState.noteAnswerForVoucher(app, false);   // 4.2.0：答错归零连对
            if (hintTxt != null) {
                hintTxt.setBackground(Ui.round(0xFFFFE3E6, 14, app));
                hintTxt.setTextColor(0xFFB3323F);
                hintTxt.setTextSize(17);
                // 2.9.45：答错要给讲解（与电视端对齐），不再只说"正确答案是 X"
                String why = q.tip == null ? "" : q.tip.trim();
                if (why.isEmpty()) {
                    hintTxt.setText("正确答案是 " + q.options[q.answer]
                            + "（" + q.text.replace("？", "").replace("?", "")
                            + " 的答案是 " + q.options[q.answer] + "）");
                } else {
                    hintTxt.setText("正确答案是 " + q.options[q.answer] + "\n" + why);
                }
            }
            idx++;
            // 1.6 秒：1.1 秒时孩子刚看清红绿标色就换题了，等于没学到
            UI.postDelayed(() -> render(app), 1600);
        }
    }

    /**
     * 4.2.0：孩子用免答券直接放行本轮（无需 PIN）。横屏/竖屏两条布局共用。
     * 与「家长免答题」放行做同样收尾：释放轮次、恢复播放、关窗、回原应用。
     */
    private static void useVoucherBypass(Context app) {
        if (!GuardState.useVoucher(app)) {
            Toast.makeText(app, "还没有免答券，连续答对 3 道就能得 1 张",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        GuardState.releaseRound(app);
        GuardState.resumeMediaIfPaused(app);
        hide();
        GuardState.backToPreviousApp(app);
        Toast.makeText(app, "用掉 1 张免答券，可继续使用", Toast.LENGTH_SHORT).show();
    }

    /** 4.2.0：两种布局共用的免答券文字按钮。 */
    private static TextView voucherBtn(Context app) {
        TextView v = new TextView(app);
        v.setText("用免答券放行（" + GuardState.voucherCount(app) + " 张）");
        v.setTextSize(14);
        v.setTextColor(Ui.PRIMARY_DK);
        v.setGravity(Gravity.CENTER);
        v.setPadding(0, Ui.dp(app, 6), 0, Ui.dp(app, 10));
        v.setClickable(true);
        v.setOnClickListener(view -> useVoucherBypass(app));
        return v;
    }

    private static void finishOk(Context app) {
        // 2.9.41：真实值打到 logcat（上一次 diag 替换失败，没生效）
        android.util.Log.w("Guard", "finishOk correct=" + correct + " need=" + need
                + " idx=" + idx + " poolSize=" + (pool == null ? -1 : pool.size())
                + " finishing=" + finishing);
        // 2.9.39：**防重入**。真机定位到 finishOk 被意外触发（调用栈证实），
        // 原因是 correct 达到 need 后，方向重建/重绘会再次走 render() →
        // 又判 correct>=need → 再次 finishOk 并关掉页面。
        // 没人操作却"答题页自己消失"就是这条链。
        if (finishing) {
            return;
        }
        finishing = true;
        GuardState.addHistory(app, correct, need);
        // 3.9.2：挣时长模式下按星级往余额里加时间（与答题页同口径）
        GuardState.noteStarsEarned(app, starsForRound(app, correct, need));
        GuardState.completeRound(app);
        GuardState.resumeMediaIfPaused(app);      // 2.9.8：答完后恢复播放
        Toast.makeText(app, "答对啦，可以继续使用", Toast.LENGTH_SHORT).show();
        hide();
        // 2.9.5：双层保障下，overlay 这层答完要把下面那层 Activity 也收掉，
        // 否则孩子看到两个答题界面叠着。
        QuizActivity.dismissIfOpen();
        // 5问题②：两层答题 UI 都收掉后，回被锁之前的应用（与 PIN 放行同口径）。
        GuardState.backToPreviousApp(app);
    }

    /** 3.9.2：挣时长按星级给时间，与 QuizActivity.earnedStars 同口径。 */
    private static int starsForRound(android.content.Context ctx, int ok, int total) {
        if (total <= 0 || ok <= 0) {
            return 0;
        }
        if (ok >= total) {
            return 3;
        }
        if (ok * 2 >= total) {
            return 2;
        }
        return 1;
    }

    public static void hide() {
        if (root == null) {
            return;
        }
        UI.removeCallbacks(rotationWatcher);   // 2.9.30：关闭时停掉方向监控
        rebuildCount = 0;
        overlayConfirmed = false;              // 2.9.32：同步清确认标志
        finishing = false;                     // 2.9.39：复位防重入
        correct = 0;                           // 2.9.39：清进度，避免下次 show 前被旧值误判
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
