package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 全屏遮挡层（2.3.9）。
 *
 * <p>为什么要它：原来「离太近」只弹 4 秒小提示，孩子眨一下眼就过去了，
 * 实际上什么都没改变。现在改成**遮挡 + 条件解除**：
 * 检测到姿势/距离不对 → 全屏盖住 → 直到检测到恢复正常才撤掉。
 *
 * <p>设计取舍：
 * <ul>
 *   <li>**不是弹窗**：全屏、不透明、盖住一切，孩子没法「滑掉」；</li>
 *   <li>**不锁死**：家长口令可以立即解除（口径与知守一致）；</li>
 *   <li>**自己会走**：检测恢复正常即撤，不需要孩子点任何东西；</li>
 *   <li>**兜底**：连续遮挡超过 {@link #MAX_HOLD_MS} 强制解除，
 *       防止摄像头被挡/环境太暗导致永久黑屏卡死；</li>
 *   <li>**不抢焦点**但**可接收点击**（家长出口需要）。</li>
 * </ul>
 */
public final class PostureBlockOverlay {

    private static final String TAG = "GuardCam";
    /** 最长遮挡时长：超时自动解除，避免摄像头失灵把孩子锁死。 */
    private static final long MAX_HOLD_MS = 90_000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WindowManager wm;
    private static FrameLayout root;
    private static TextView reasonView;
    private static long shownAt;
    private static String currentReason = "";
    /** 4.2.3：缓存应用上下文，供取消放行后重建窗口（对齐 RestOverlay.cachedApp）。 */
    private static Context cachedApp;
    /**
     * 4.2.3：家长放行时刻。抑制期内 {@link PostureMonitor} 不重建遮挡，
     * 否则家长放行后姿势还没纠正，下一帧又弹回来（对齐 RestOverlay.justReleased）。
     */
    private static volatile long releasedAtMs = 0L;
    /** 4.2.3：口令卡正在显示期间无条件抑制重建，避免盖掉口令卡（MIUI 单 overlay 限制）。 */
    private static volatile boolean pinAsking = false;

    private PostureBlockOverlay() {
    }

    public static boolean isShowing() {
        return root != null;
    }

    /**
     * 4.2.3：家长放行 / 正在输入口令期间，PostureMonitor 不得重建遮挡。
     * 输口令期间无条件抑制；放行后 10 秒内抑制，给姿势纠正留出时间。
     */
    public static boolean justReleased() {
        if (pinAsking) {
            return true;
        }
        return System.currentTimeMillis() - releasedAtMs < 10_000L;
    }

    /**
     * 显示遮挡。已显示时只更新原因文案（不重复创建窗口）。
     *
     * @param reason 给孩子看的一句话，例如「离得太近了，把手机拿远一点」
     */
    public static void show(Context ctx, String reason) {
        final Context app = ctx.getApplicationContext();
        cachedApp = app;
        MAIN.post(() -> {
            try {
                if (root != null) {
                    currentReason = reason;
                    if (reasonView != null) {
                        reasonView.setText(reason);
                    }
                    return;
                }
                if (android.os.Build.VERSION.SDK_INT >= 23
                        && !Settings.canDrawOverlays(app)) {
                    Log.i(TAG, "没有悬浮窗权限，无法遮挡");
                    return;
                }
                if (wm == null) {
                    wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                }
                if (wm == null) {
                    return;
                }
                currentReason = reason;
                FrameLayout box = new FrameLayout(app);
                // 纯色不透明：孩子看不到后面的内容，也就没法「边挡边看」
                box.setBackgroundColor(0xFF06111C);

                LinearLayout col = new LinearLayout(app);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT);
                box.addView(col, cp);

                TextView icon = new TextView(app);
                icon.setText("👀");
                icon.setTextSize(72);
                icon.setGravity(Gravity.CENTER);
                col.addView(icon);

                TextView title = new TextView(app);
                title.setText(reason == null ? "先调整一下" : reason);
                title.setTextSize(26);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setTextColor(Color.WHITE);
                title.setGravity(Gravity.CENTER);
                title.setPadding(48, 32, 48, 16);
                title.setLineSpacing(8f, 1f);
                reasonView = title;
                col.addView(title);

                TextView sub = new TextView(app);
                sub.setText("调整好之后会自动恢复\n（家长可按「家长放行」立即解除）");
                sub.setTextSize(15);
                sub.setTextColor(0xFFA9BFD4);
                sub.setGravity(Gravity.CENTER);
                sub.setPadding(48, 0, 48, 40);
                sub.setLineSpacing(6f, 1f);
                col.addView(sub);

                TextView pass = new TextView(app);
                pass.setText("家长放行");
                pass.setTextSize(15);
                pass.setTextColor(0xFF9CC4FF);
                pass.setGravity(Gravity.CENTER);
                pass.setPadding(48, 20, 48, 20);
                pass.setOnClickListener(v -> askPin(app));
                col.addView(pass);

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        // 可点（家长出口）但不抢输入焦点；保持屏幕常亮避免孩子靠息屏逃
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        PixelFormat.OPAQUE);
                lp.gravity = Gravity.TOP | Gravity.START;
                wm.addView(box, lp);
                root = box;
                shownAt = System.currentTimeMillis();
                Log.i(TAG, "遮挡已显示: " + reason);

                // 兜底解除：防止摄像头坏了导致永久遮挡
                MAIN.postDelayed(PostureBlockOverlay::timeoutCheck, MAX_HOLD_MS + 1000L);
            } catch (Throwable t) {
                Log.w(TAG, "遮挡显示失败", t);
            }
        });
    }

    /**
     * 4.2.3：家长放行——先摘掉遮挡窗口再弹口令卡。
     * <p>MIUI 上同一应用只能有一个 TYPE_APPLICATION_OVERLAY 窗口可见，
     * 遮挡层占着槽位时 PinGate 的口令卡 show() 会静默失败（家长看不到输入框）。
     * 所以弹口令前先摘窗口，验证完按结果恢复或彻底关闭（对齐 RestOverlay.askPin）。
     */
    private static void askPin(Context app) {
        if (pinAsking) {
            return;
        }
        pinAsking = true;
        releasedAtMs = System.currentTimeMillis();   // 覆盖整个输入过程
        setVisible(false);                            // 先让位给口令卡窗口
        PinGate.verify(app, () -> {
            // 放行：彻底撤掉遮挡，抑制期从这里重新开始
            pinAsking = false;
            releasedAtMs = System.currentTimeMillis();
            hideNow();
            PostureMonitor pm = PostureMonitor.current();
            if (pm != null) {
                pm.resetBadStreak();                  // 清零违规连续判定，防止下一帧立刻重建
            }
            Toast.makeText(app, "已放行", Toast.LENGTH_SHORT).show();
        }, () -> {
            // 取消：恢复遮挡，继续监督
            pinAsking = false;
            releasedAtMs = 0L;
            setVisible(true);
        });
    }

    /** 4.2.3：隐藏/恢复遮挡窗口本身（保留原因文案，供取消后恢复）。 */
    private static void setVisible(boolean on) {
        try {
            if (!on) {
                View v = root;
                root = null;
                if (v != null && wm != null) {
                    wm.removeViewImmediate(v);
                }
            } else if (root == null && cachedApp != null && currentReason != null) {
                show(cachedApp, currentReason);
            }
        } catch (Throwable t) {
            Log.w(TAG, "遮挡 setVisible 失败", t);
        }
    }

    /**
     * 2.8.28：最短保持改为 0（用户要求"一恢复就要立刻退出"）。
     * 抖动问题改由 PostureMonitor 的滑动窗口处理（连续判定），
     * 而不是靠遮挡层硬拖延 —— 拖延会让家长觉得"改好了还不退"。
     */
    /**
     * 2.9.47：**最短保持 = 0，纠正后立刻撤**（用户明确要求）。
     * 遮罩"弹一下就消失"的真正原因不在这里，而在判据抖动 ——
     * 那个由 PostureMonitor 的"违规需连续确认才弹出"解决，
     * 不能靠遮挡层硬拖延（家长改好了还不消失，体验更差）。
     */
    private static final long MIN_HOLD_MS = 0L;

    private static void timeoutCheck() {
        if (root == null) {
            return;
        }
        if (System.currentTimeMillis() - shownAt >= MAX_HOLD_MS) {
            Log.w(TAG, "遮挡超时自动解除（摄像头可能失效）");
            hide();
        } else {
            MAIN.postDelayed(PostureBlockOverlay::timeoutCheck, 5000L);
        }
    }

    /** 撤掉遮挡。检测恢复正常时由 PostureMonitor 调用。 */
    public static void hide() {
        MAIN.post(() -> {
            // 2.8.22：最短保持 5 秒，避免判据抖动时 show/hide 高频切换「一直闪」。
            // 家长手动放行走 hideNow() 不受此限制。
            long held = System.currentTimeMillis() - shownAt;
            if (root != null && held < MIN_HOLD_MS) {
                MAIN.postDelayed(PostureBlockOverlay::hideNow, MIN_HOLD_MS - held);
                return;
            }
            hideNow();
        });
    }

    /** 立即撤掉（家长放行 / 超时 / 最短保持已到）。 */
    private static void hideNow() {
        MAIN.post(() -> {
            View v = root;
            root = null;
            reasonView = null;
            if (v != null && wm != null) {
                try {
                    wm.removeView(v);
                    Log.i(TAG, "遮挡已解除");
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** 给预览页看当前状态。 */
    public static String currentReason() {
        return root == null ? "" : currentReason;
    }
}
