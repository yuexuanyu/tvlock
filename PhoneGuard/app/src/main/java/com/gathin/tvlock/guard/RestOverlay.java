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
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static long endAt;
    private static Context cachedApp;
    private static final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (root == null) {
                return;
            }
            long left = endAt - GuardState.now();
            if (left <= 0) {
                finish();
                return;
            }
            int m = (int) (left / 60000);
            int s = (int) ((left % 60000) / 1000);
            countdown.setText(String.format(java.util.Locale.US, "%d:%02d", m, s));
            UI.postDelayed(this, 1000);
        }
    };

    public static boolean isShowing() {
        return root != null;
    }

    public static boolean show(Context ctx) {
        if (root != null) {
            return true;
        }
        final Context app = ctx.getApplicationContext();
        cachedApp = app;          // finish() 里 resetRest 要用
        try {
            wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                return false;
            }
            int minutes = GuardState.restMinutes(app);
            endAt = GuardState.now() + minutes * 60_000L;

            LinearLayout box = new LinearLayout(app);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(Ui.sky(app));
            box.setGravity(Gravity.CENTER);
            int pad = Ui.dp(app, 24);
            box.setPadding(pad, pad, pad, pad);

            TextView title = new TextView(app);
            title.setText("休息一下");
            title.setTextColor(Ui.INK);
            title.setTextSize(34);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            title.setGravity(Gravity.CENTER);
            box.addView(title, matchWrap());

            TextView tip = new TextView(app);
            tip.setText("眼睛和手机都歇一会儿～");
            tip.setTextColor(Ui.SUB);
            tip.setTextSize(16);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(0, Ui.dp(app, 10), 0, Ui.dp(app, 24));
            box.addView(tip, matchWrap());

            countdown = new TextView(app);
            countdown.setText(minutes + ":00");
            countdown.setTextColor(Ui.GREEN);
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
            wlp.gravity = Gravity.TOP | Gravity.START;
            wm.addView(box, wlp);
            root = box;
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
        PinGate.verify(app, () -> {
            GuardState.resetRest(app);
            finish();
            Toast.makeText(app, "已放行", Toast.LENGTH_SHORT).show();
        }, () -> { /* 返回键：关掉口令卡，回到休息页 */ });
    }

    /** 外部强制关闭（家长关锁、或测试后清理）。 */
    public static void hide() {
        finish();
    }

    private static void startCountdown() {
    // 进入③阶段时不需要额外操作，ticker 会处理倒计时显示
  }

  private static void finish() {
        UI.removeCallbacks(ticker);
        if (root != null) {
            try {
                wm.removeView(root);
            } catch (Throwable ignored) {
            }
            root = null;
        }
        GuardState.resetRest(getApp());
    }

    private static Context getApp() {
        return cachedApp == null ? null : cachedApp;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
