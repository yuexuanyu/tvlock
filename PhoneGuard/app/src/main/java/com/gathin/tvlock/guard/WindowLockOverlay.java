package com.gathin.tvlock.guard;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 4.3.0：滚动窗口观看超限的硬锁全屏遮挡页。
 *
 * <p>与 {@link QuizOverlay#showScheduleLock} 同为「硬规则」遮挡：不给答题解锁入口，
 * 只告诉孩子「多久以后能看」。额外提供「家长放行」按钮，输 PIN 后临时放行一段时间。
 *
 * <p><b>关键坑（4.2.3 教训）</b>：MIUI 同一应用只能有一个 TYPE_APPLICATION_OVERLAY 可见，
 * 遮挡层占着槽位时 PinGate 的口令卡 show() 会静默失败。所以点「家长放行」先摘掉本层
 * 再调 PinGate.verify，取消时再恢复本层。
 */
public final class WindowLockOverlay {
    private WindowLockOverlay() {
    }

    private static View lockView;
    private static WindowManager wm;
    private static Context cachedApp;
    private static volatile boolean pinAsking;
    /** 家长临时放行后短暂抑制重建，避免下一 tick 立刻又挡上。 */
    private static volatile long releasedAtMs;

    /** 家长放行后 8 秒内不再重建遮挡（够 tick 跑一轮并让窗口判定稳定）。 */
    public static boolean justReleased() {
        return pinAsking || System.currentTimeMillis() - releasedAtMs < 8_000L;
    }

    /**
     * 显示滚动窗口超限遮挡。
     *
     * @param recoverAt 预计恢复时刻（毫秒，可信时钟口径）；0 表示暂无法估算
     * @return true = 已挡上
     */
    public static boolean show(Context ctx, long recoverAt) {
        final Context app = ctx.getApplicationContext();
        cachedApp = app;
        if (lockView != null) {
            return true;
        }
        try {
            WindowManager w = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (w == null) {
                return false;
            }
            wm = w;
            if (android.os.Build.VERSION.SDK_INT >= 23
                    && !android.provider.Settings.canDrawOverlays(app)) {
                return false;
            }
            LinearLayout box = new LinearLayout(app);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(android.view.Gravity.CENTER);
            box.setBackgroundColor(Ui.BG);
            box.setPadding(Ui.dp(app, 28), Ui.dp(app, 28), Ui.dp(app, 28), Ui.dp(app, 28));

            TextView ic = new TextView(app);
            ic.setText("⏳");
            ic.setTextSize(72);
            ic.setGravity(android.view.Gravity.CENTER);
            box.addView(ic);

            TextView title = new TextView(app);
            title.setText("看的时间到啦");
            title.setTextSize(26);
            title.setTextColor(Ui.INK);
            title.setGravity(android.view.Gravity.CENTER);
            title.setPadding(0, Ui.dp(app, 14), 0, Ui.dp(app, 8));
            box.addView(title);

            TextView sub = new TextView(app);
            sub.setText(whenText(app, recoverAt));
            sub.setTextSize(17);
            sub.setTextColor(Ui.SUB);
            sub.setGravity(android.view.Gravity.CENTER);
            box.addView(sub);

            TextView tip = new TextView(app);
            tip.setText("这是家长设的休息时间，等一等就能继续看啦。");
            tip.setTextSize(14);
            tip.setTextColor(Ui.SUB);
            tip.setGravity(android.view.Gravity.CENTER);
            tip.setPadding(0, Ui.dp(app, 18), 0, Ui.dp(app, 12));
            box.addView(tip);

            TextView pass = new TextView(app);
            pass.setText("家长放行");
            pass.setTextSize(15);
            pass.setTextColor(Ui.PRIMARY);
            pass.setGravity(android.view.Gravity.CENTER);
            pass.setPadding(Ui.dp(app, 18), Ui.dp(app, 10), Ui.dp(app, 18), Ui.dp(app, 10));
            pass.setOnClickListener(v -> askPin(app));
            box.addView(pass);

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
            return true;
        } catch (Throwable t) {
            lockView = null;
            return false;
        }
    }

    private static String whenText(Context app, long recoverAt) {
        if (recoverAt <= 0L) {
            return "过一会儿就能继续看了";
        }
        long leftMs = recoverAt - GuardState.now();
        if (leftMs <= 0L) {
            return "马上就能继续看了";
        }
        long mins = (leftMs + 59_999L) / 60_000L;
        if (mins >= 60) {
            return String.format(java.util.Locale.CHINA, "约 %d 小时 %d 分钟后能看",
                    mins / 60, mins % 60);
        }
        return String.format(java.util.Locale.CHINA, "约 %d 分钟后能看", Math.max(1, mins));
    }

    /** 点「家长放行」：先摘掉本层，再弹 PIN，避免同应用两个 overlay 槽位冲突。 */
    private static void askPin(Context app) {
        if (pinAsking) {
            return;
        }
        pinAsking = true;
        setVisible(false);
        PinGate.verify(app,
                () -> {
                    pinAsking = false;
                    releasedAtMs = System.currentTimeMillis();
                    GuardState.tempReleaseWindow(app, 10);   // 临时放行 10 分钟
                    hide();
                    Toast.makeText(app, "已临时放行 10 分钟", Toast.LENGTH_SHORT).show();
                },
                () -> {
                    pinAsking = false;
                    releasedAtMs = 0L;
                    setVisible(true);   // 取消/输错：恢复遮挡
                });
    }

    private static void setVisible(boolean on) {
        try {
            if (!on) {
                View v = lockView;
                lockView = null;
                if (v != null && wm != null) {
                    wm.removeViewImmediate(v);
                }
            } else if (cachedApp != null) {
                show(cachedApp, GuardState.windowRecoverAt(cachedApp));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 撤掉遮挡。 */
    public static void hide() {
        View v = lockView;
        lockView = null;
        try {
            if (v != null && wm != null) {
                wm.removeViewImmediate(v);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isShowing() {
        return lockView != null;
    }
}
