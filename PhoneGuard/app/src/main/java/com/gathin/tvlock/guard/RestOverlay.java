package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 强制休息页（悬浮窗，卡通浅色风格）。
 *
 * <p>连续亮屏使用到设定时长（默认 45 分钟）后盖上来，倒计时结束自动消失；
 * 家长可以用 PIN 提前放行。和电视端的护眼休息是同一套逻辑。
 */
public final class RestOverlay {

    private RestOverlay() {
    }

    private static WindowManager wm;
    private static View root;
    private static TextView countdown;
    /** 2.9.9：护眼引导（与电视端 RestActivity 同一套流程）。 */
    private static TextView titleView;
    private static TextView tipView;
    private static TextView guideView;
    private static long startedAt;
    /** 引导阶段：0=刚进来 1=站起来 2=远眺数数 3=保持休息 */
    private static int guidePhase;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static long endAt;
    /** 2.9.28：累计"真正看了远处"的毫秒数。看着手机时不累加。 */
    private static long restedMs;
    /** 2.9.28：本次休息总时长（毫秒）。 */
    private static long totalRestMs;
    private static long lastTickAt;
    /** 2.9.31：上次落盘的 restedMs，避免每秒写 prefs。 */
    private static long lastSavedMs;
    private static Context cachedApp;
    /** 2.9.64：休息页显示时刻，用于 isShowing() 的时间门控可见性复检。 */
    private static volatile long shownAtMs;
    private static final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (root == null) {
                return;
            }
            long now = GuardState.now();
            // 2.9.67：**熄屏后也要按真实流逝时间计时**（用户明确要求）。
            // 旧代码把单次 dt 钳在 2 秒，而熄屏/Doze 下 postDelayed 会被系统
            // 拉长到几十秒甚至几分钟才回调 —— 那些时间全被丢掉了，
            // 表现就是"锁屏后休息倒计时不走"。休息恰恰应该包括闭眼/放下手机
            //（含熄屏）的时间，所以这里改成用墙钟差值、上限放宽到 10 分钟。
            long dt;
            if (lastTickAt == 0L) {
                dt = 1000L;
            } else {
                dt = now - lastTickAt;
                if (dt < 0L) {
                    dt = 0L;                      // 系统时间被往回改，别倒扣
                }
                dt = Math.min(dt, 10 * 60_000L);  // 上限 10 分钟，防异常大跳
            }
            lastTickAt = now;

            // 2.9.28：只有摄像头开着且最近 2 秒没看到脸，才算"真的在休息"。
            // 若还在盯着手机（脸在画面里），倒计时冻结并提示看远处。
            boolean watchingPhone = GuardState.camOn(appOrNull())
                    && PostureMonitor.faceSeenRecently(2000L);
            if (watchingPhone) {
                if (guideView != null) {
                    guideView.setText("还在看手机哦，抬起头看向远处，才开始计时");
                }
            } else {
                restedMs += dt;
                // 2.9.31：周期落盘，退出/重建后能接着算
                if (Math.abs(restedMs - lastSavedMs) >= 3000L) {
                    lastSavedMs = restedMs;
                    GuardState.saveRestSession(cachedApp, restedMs, totalRestMs);
                }
            }
            long left = totalRestMs - restedMs;
            // 2.9.32：死循环兜底。若摄像头一直误判"在看手机"，restedMs 永不增长，
            // 休息页就永久卡住。加墙钟硬上限：从显示起超过总时长 3 倍，
            // 无论人脸判定如何都强制完成，避免"卡着动不了"。
            boolean hardTimeout = startedAt > 0L
                    && (now - startedAt) >= totalRestMs * 3L;
            if (left <= 0 || hardTimeout) {
                if (hardTimeout && left > 0) {
                    GuardState.diag(cachedApp, "休息看脸上限超时，强制完成（剩余"
                            + (left / 1000) + "s）");
                }
                finish(true);          // 2.9.31：真正完成
                return;
            }
            int m = (int) (left / 60000);
            int s = (int) ((left % 60000) / 1000);
            countdown.setText(String.format(java.util.Locale.US, "%d:%02d", m, s));
            if (!watchingPhone) {
                updateGuide();
            }
            UI.postDelayed(this, 1000);
        }
    };

    private static Context appOrNull() {
        return cachedApp;
    }

    /**
     * 2.9.9：护眼引导（与电视端 RestActivity 一致的三阶段）。
     *
     * <p>用户要求「手机的休息引导还是没有加上呀，提示放松眼睛、看远处，
     * 和电视上一样的」。电视端是：站起来 → 走到窗边看六米外数 24 下 → 保持休息。
     * 手机屏幕小、孩子不必离开座位，所以把"站起来离开沙发"改成更贴合的
     * "把手机放下、抬头看远处"，其余节拍与电视端对齐。
     */
    private static void updateGuide() {
        if (titleView == null || guideView == null) {
            return;
        }
        // 2.9.28：阶段按"真正休息时长 restedMs"算，看着手机时不推进
        long elapsed = restedMs;
        if (elapsed < PHASE1_MS) {
            // 阶段①：放下手机（对齐电视端的「先站起来，离开沙发」）
            long left = (PHASE1_MS - elapsed) / 1000L;
            titleView.setText("到时间啦");
            tipView.setText("把手机放下，抬头看看别处");
            guideView.setText("先松开手，让眼睛离开屏幕　" + left);
        } else if (elapsed < PHASE1_MS + PHASE2_MS) {
            // 阶段②：远眺数数（对齐电视端的「看着六米以外，跟着节拍数 1/24」）
            int n = (int) ((elapsed - PHASE1_MS) / 1000L) + 1;
            if (n > 24) {
                n = 24;
            }
            titleView.setText("看看远处");
            tipView.setText("望向窗外或房间最远的地方");
            guideView.setText("看到 6 米以外，慢慢数 " + n + " / 24");
        } else {
            // 阶段③：保持休息，等倒计时走完
            titleView.setText("眼睛休息中");
            tipView.setText("别急着凑回屏幕前");
            guideView.setText("可以轻轻闭上眼，或看看远处的绿色");
        }
    }

    private static final long PHASE1_MS = 10_000L;
    private static final long PHASE2_MS = 24_000L;

    public static boolean isShowing() {
        View r = root;
        if (r == null) {
            return false;
        }
        // 2.9.64：**时间门控的可见性复检**（与 QuizOverlay 同款）。
        // 真机死锁：休息页窗口被系统移除/隐藏后 root 仍非空 → isShowing() 恒 true
        // → GuardService 每个 tick 都在「答题/休息页正在显示」提前 return
        // → **再也不弹题**，而且日志被 noteSkip 限流、完全静默。
        // 显示后 3 秒内不判（窗口还没走完 layout，isShown() 必然 false）。
        if (System.currentTimeMillis() - shownAtMs < 3_000L) {
            return true;
        }
        if (!r.isAttachedToWindow() || !r.isShown()) {
            GuardState.diag(cachedApp, "RestOverlay.isShowing 复检：窗口已失效（attached="
                    + r.isAttachedToWindow() + " shown=" + r.isShown() + "），清理");
            try {
                if (wm != null) {
                    wm.removeViewImmediate(r);
                }
            } catch (Throwable ignored) {
            }
            root = null;
            return false;
        }
        return true;
    }

    public static boolean show(Context ctx) {
        // 2.9.1：**抑制检查必须放在 show() 内部**，不能只放在 GuardService。
        // 真机日志（18:49:44 rest shown → 18:49:45 口令卡 → 18:49:47 rest shown）
        // 证明放行后 2 秒内休息页就被重建了 —— 因为 QuizActivity 也在调 show()，
        // 绕过了 GuardService 里的抑制判断。现在所有调用源都被这一道闸拦住。
        if (justReleased()) {
            return true;
        }
        if (root != null) {
            return true;
        }
        final Context app = ctx.getApplicationContext();
        cachedApp = app;          // finish() 里 resetRest 要用
        startedAt = GuardState.now();   // 2.9.9：引导计时起点
        guidePhase = 0;
        try {
            wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                return false;
            }
            int minutes = GuardState.restMinutes(app);
            totalRestMs = minutes * 60_000L;
            // 2.9.31：**优先恢复进行中的休息会话**（用户实测"提示19秒再进重新计时"）。
            if (GuardState.restSessionOn(app)
                    && GuardState.restSessionTotalMs(app) > 0L) {
                restedMs = Math.min(GuardState.restSessionMs(app),
                        GuardState.restSessionTotalMs(app));
                totalRestMs = GuardState.restSessionTotalMs(app);
            } else {
                restedMs = 0L;
                GuardState.saveRestSession(app, 0L, totalRestMs);
            }
            lastSavedMs = restedMs;
            lastTickAt = 0L;
            endAt = GuardState.now() + (totalRestMs - restedMs);

            LinearLayout box = new LinearLayout(app);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(Ui.sky(app));
            box.setGravity(Gravity.CENTER);
            int pad = Ui.dp(app, 24);
            box.setPadding(pad, pad, pad, pad);

            TextView title = new TextView(app);
            titleView = title;
            title.setText("到时间啦");
            title.setTextColor(Ui.INK);
            title.setTextSize(34);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            title.setGravity(Gravity.CENTER);
            box.addView(title, matchWrap());

            TextView tip = new TextView(app);
            tipView = tip;
            tip.setText("先站起来，活动一下");
            tip.setTextColor(Ui.SUB);
            tip.setTextSize(16);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(0, Ui.dp(app, 10), 0, Ui.dp(app, 24));
            box.addView(tip, matchWrap());

            // 2.9.9：护眼引导行（与电视端一致的"看远处"指引）
            guideView = new TextView(app);
            guideView.setText("");
            guideView.setTextColor(Ui.PRIMARY_DK);
            guideView.setTextSize(17);
            guideView.setGravity(Gravity.CENTER);
            guideView.setPadding(0, Ui.dp(app, 6), 0, Ui.dp(app, 14));
            guideView.setLineSpacing(0f, 1.25f);
            box.addView(guideView, matchWrap());

            countdown = new TextView(app);
            countdown.setText(minutes + ":00");
            // 2.9.69：原来用 Ui.GREEN(#4FD1A0)，在浅蓝底上只有 1.71:1，
            // 52sp 大字也看不清。改深绿（白/浅底 5.25:1 达标）。
            countdown.setTextColor(Ui.GOOD_TXT);
            countdown.setTextSize(52);
            countdown.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            countdown.setGravity(Gravity.CENTER);
            box.addView(countdown, matchWrap());

            Button pass = Ui.primary(app, "家长放行", v -> askPin(app));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Ui.dp(app, 220), Ui.dp(app, 56));
            lp.topMargin = Ui.dp(app, 36);
            pass.setLayoutParams(lp);
            box.addView(pass);

            WindowManager.LayoutParams wlp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            // 3.9.33 横屏适配：刘海屏横过来时窗口会被裁掉一块，
            // 让内容延伸进挖孔区，整屏才铺满（Android 9+ 才有该属性）。
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            wlp.gravity = Gravity.TOP | Gravity.START;
            wm.addView(box, wlp);
            root = box;
            shownAtMs = System.currentTimeMillis();
            UI.post(ticker);
            android.util.Log.i("Guard", "rest overlay shown");
            return true;
        } catch (Throwable t) {
            android.util.Log.w("Guard", "rest overlay failed", t);
            root = null;
            return false;
        }
    }

    private static void askPin(Context app) {
        // 2.6.7 真机修复：不能先 finish() 休息页再等口令卡 —— 真机上口令卡是
        // 独立 TYPE_APPLICATION_OVERLAY 窗口，休息页一消失、上层没有可依附的
        // 前台窗口时 dialog.show() 会失败且**不抛异常**，结果就是屏幕停在
        // MainActivity 的「家长验证中…」占位页上，什么都没了（真机截图复现）。
        // 现在：口令卡先在休息页之上弹出，验证通过后才关休息页。
        if (pinAsking) {
            return;
        }
        pinAsking = true;
        // 2.9.34：**点家长放行的这一刻就抑制重建**。
        // 真机日志：口令卡显示后 3 秒，GuardService 的 tick 看到 restLeft==0
        // 又调 RestOverlay.show() 把休息页重建，盖住口令卡 —— 家长来不及输入。
        // 旧逻辑只在"验证成功"时才设 releasedAtMs，太晚了。
        // 现在弹口令卡前就设，覆盖整个输入过程；取消时会恢复休息页（见 onCancel）。
        releasedAtMs = System.currentTimeMillis();
        // 2.6.7 真机关键发现：MIUI 上**同一个应用同时只能有一个
        // TYPE_APPLICATION_OVERLAY 窗口可见**。休息页占着那个窗口时，
        // 后弹的口令卡窗口 isVisible=false（日志：「口令卡 overlay 不可见」），
        // 家长就永远输不到口令。
        // 所以先把休息页**隐藏**（不是 finish，倒计时状态要保留），
        // 口令卡验证完再按结果恢复或关闭。
        setVisible(false);
        PinGate.verify(app, () -> {
            pinAsking = false;
            releasedAtMs = System.currentTimeMillis();   // 2.8.30：抑制重建
            GuardState.resetRest(app);
            GuardState.clearRestSession(app);   // 2.9.31：放行=提前结束，清掉会话进度
            finish(true);
            // 2.9.19：放行后记录状态，便于定位「填完口令又弹回家长放行」
            GuardState.diag(app, "rest释放: root=" + (root == null ? "null" : "存在")
                    + " restLeft=" + GuardState.restLeftMs(app)
                    + " releasedAt=" + releasedAtMs);
            Toast.makeText(app, "已放行", Toast.LENGTH_SHORT).show();
        }, () -> {
            // 返回键取消：恢复休息页，继续倒计时
            pinAsking = false;
            // 2.9.34：清掉"点放行时"设的抑制标记，否则 setVisible(true)→show()
            // 会被 justReleased() 拦住而恢复不了休息页。
            releasedAtMs = 0L;
            GuardState.diag(app, "rest口令取消: 恢复休息页");
            setVisible(true);
        });
    }

    private static volatile boolean pinAsking = false;
    /**
     * 2.8.30：家长刚放行的时间戳。
     *
     * <p>真机 bug：家长在休息页输对口令后，`resetRest` 生效了（日志 已用=0min），
     * 但 `setVisible(false)` 已把 root 置空，`finish()` 里 `if (root != null)` 不成立
     * → 窗口没被移除 → GuardService 下一轮 tick 又判定要休息 → 休息页被重建，
     * 家长看到的就是「输了口令还卡在休息页」。
     * 现在记录放行时刻，GuardService 在接下来 5 秒内不再弹休息页。
     */
    private static volatile long releasedAtMs = 0L;

    /** 家长刚放行（10 秒内不再弹休息页，覆盖 QuizActivity 回到前台的时序）。 */
    public static boolean justReleased() {
        // 2.9.34：家长正在输口令（pinAsking）期间无条件抑制重建，
        // 否则 GuardService 的 tick 会把休息页重新弹出来盖掉口令卡。
        if (pinAsking) {
            return true;
        }
        return System.currentTimeMillis() - releasedAtMs < 10_000L;
    }

    /**
     * 隐藏/恢复休息页的**内容**，但保留窗口本身。
     * 2.6.7：MIUI 上同应用只能有一个 overlay 可见，弹口令卡前必须先让位。
     */
    static void setVisible(boolean on) {
        // 2.6.9：真机验证——只设 GONE 不够！MIUI 仍认为该应用占用着
        // APPLICATION_OVERLAY 槽位，后弹的口令卡窗口依旧 isVisible=false。
        // 必须真正把窗口从 WindowManager 上摘掉，验证完再重新 addView。
        try {
            if (!on) {
                View r = root;
                root = null;
                if (r != null) {
                    UI.removeCallbacks(ticker);
                    if (wm != null) {
                        try {
                            wm.removeViewImmediate(r);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } else {
                if (root == null && cachedApp != null) {
                    show(cachedApp);     // 重新建窗口并恢复倒计时
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 外部强制关闭（家长关锁、或测试后清理）。 */
    public static void hide() {
        finish(false);     // 2.9.31：保留会话进度，下次 show() 恢复
    }

    private static void startCountdown() {
    // 进入③阶段时不需要额外操作，ticker 会处理倒计时显示
  }

  /**
   * 2.9.31：结束休息页。
   * @param completed true = 休息真正做完（清零到点累计 + 清会话）；
   *                  false = 被外部关闭/hide（保留会话进度，下次恢复）
   */
  private static void finish(boolean completed) {
        UI.removeCallbacks(ticker);
        Context c = getApp();
        if (root != null) {
            try {
                wm.removeView(root);
            } catch (Throwable ignored) {
            }
            root = null;
        }
        if (c != null) {
            if (completed) {
                GuardState.saveRestSession(c, restedMs, totalRestMs);
                GuardState.clearRestSession(c);
                GuardState.resetRest(c);
            } else {
                // 保留进度，供下次 show() 恢复
                GuardState.saveRestSession(c, restedMs, totalRestMs);
            }
        }
    }

    private static Context getApp() {
        return cachedApp == null ? null : cachedApp;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
