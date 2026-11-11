package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 距离/姿势提醒条：贴在屏幕顶部的一张小卡，4 秒后自己走。
 *
 * <p>刻意做成「提醒」而不是「弹窗拦截」：这几条建议性规则（离远点、坐直、别边走边看）不该打断
 * 孩子正在做的事，也不该成为家长卡孩子的肌肉——真正要卡的是答题锁那条线。所以它不可点、
 * 不可关、不抢焦点（{@code FLAG_NOT_FOCUSABLE}），滑一下就没了。
 */
public final class NudgeOverlay {
    private static final String TAG = "GuardCam";
    private static final long SHOW_MS = 4000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WindowManager wm;
    private static View view;
    private static final Runnable HIDE = NudgeOverlay::hide;

    private NudgeOverlay() {
    }

    /** 没有悬浮窗权限就直接放弃——提醒是加分项，不该为此再要一次权限。 */
    public static void show(Context ctx, String text) {
        final Context app = ctx.getApplicationContext();
        MAIN.post(() -> {
            try {
                if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(app)) {
                    Log.i(TAG, "没有悬浮窗权限，跳过提醒");
                    return;
                }
                hide();
                if (wm == null) {
                    wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                }
                if (wm == null) {
                    return;
                }
                LinearLayout box = new LinearLayout(app);
                box.setOrientation(LinearLayout.HORIZONTAL);
                box.setGravity(Gravity.CENTER_VERTICAL);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xF21B2430);
                bg.setCornerRadius(app.getResources().getDisplayMetrics().density * 18f);
                box.setBackground(bg);
                int pad = (int) (app.getResources().getDisplayMetrics().density * 16);
                box.setPadding(pad, pad / 2, pad, pad / 2);

                TextView icon = new TextView(app);
                icon.setText("👀");
                icon.setTextSize(18);
                icon.setPadding(0, 0, pad / 2, 0);
                box.addView(icon);

                TextView tv = new TextView(app);
                tv.setText(text);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(15);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                box.addView(tv);

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = (int) (app.getResources().getDisplayMetrics().density * 64f);
                wm.addView(box, lp);
                view = box;
                MAIN.removeCallbacks(HIDE);
                MAIN.postDelayed(HIDE, SHOW_MS);
            } catch (Throwable t) {
                Log.w(TAG, "提醒条显示失败", t);
            }
        });
    }

    public static void hide() {
        MAIN.removeCallbacks(HIDE);
        View v = view;
        view = null;
        if (v != null && wm != null) {
            try {
                wm.removeView(v);
            } catch (Throwable ignored) {
            }
        }
    }
}
