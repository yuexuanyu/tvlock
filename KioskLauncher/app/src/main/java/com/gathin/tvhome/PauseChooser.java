package com.gathin.tvhome;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * g44：家长验证通过后，让他顺手选一个免打扰时长（答题页 / 休息页共用）。
 *
 * <p>用户要求：「在答题或护眼的家长验证也要选免打扰时间」。所以口令通过后不再直接关页，
 * 而是先给一组时长；选完（含「不用免打扰」）再回调 {@code onDone} 去 finish。
 *
 * <p>为什么不在两个 Activity 里各画一份：样式一致、以后改档位只改这里。
 */
final class PauseChooser {

    private PauseChooser() {
    }

    /** 档位（分钟）；0 = 不用免打扰。 */
    private static final int[] MINS = {30, 60, 180, 360, 1440, 0};
    private static final String[] LABELS = {
            "30 分钟", "1 小时", "3 小时", "6 小时", "一整天", "不用免打扰，直接继续"
    };

    static void show(final Activity act, final LinearLayout root, final GateState gate,
                     final Runnable onDone) {
        if (act == null || root == null || gate == null) {
            if (onDone != null) {
                onDone.run();
            }
            return;
        }
        final int d = Math.round(act.getResources().getDisplayMetrics().density);
        root.removeAllViews();
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = new TextView(act);
        title.setText("家长验证通过");
        title.setTextColor(Design.TEXT);
        title.setTextSize(Design.T_HEAD);
        title.setGravity(Gravity.CENTER);
        root.addView(title, lp(d, 6));

        TextView sub = new TextView(act);
        sub.setText("要不要免打扰一段时间？这期间不弹题、不弹休息，也不计时。");
        sub.setTextColor(Design.TEXT_DIM);
        sub.setTextSize(Design.T_CAP);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub, lp(d, 6));

        TextView first = null;
        for (int i = 0; i < MINS.length; i++) {
            final int minutes = MINS[i];
            TextView b = new TextView(act);
            b.setText(LABELS[i]);
            b.setTextColor(Design.TEXT);
            b.setTextSize(Design.T_BODY);
            b.setGravity(Gravity.CENTER);
            b.setFocusable(true);
            b.setClickable(true);
            b.setPadding(0, 8 * d, 0, 8 * d);
            b.setBackground(round(d, Design.SURFACE));
            b.setOnFocusChangeListener((v, focused) ->
                    v.setBackground(round(d, focused ? Design.FOCUS : Design.SURFACE)));
            b.setOnClickListener(v -> {
                gate.setPauseMinutes(minutes);
                android.util.Log.i("GateDiag", "PAUSE chosen minutes=" + minutes);
                if (onDone != null) {
                    onDone.run();
                }
            });
            root.addView(b, lp(d, i == 0 ? 12 : 5));
            if (first == null) {
                first = b;
            }
        }
        final TextView target = first;
        root.post(() -> {
            if (target != null && !target.requestFocus()) {
                root.postDelayed(target::requestFocus, 200L);
            }
        });
    }

    private static GradientDrawable round(int d, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(12 * d);
        return g;
    }

    private static LinearLayout.LayoutParams lp(int d, int topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = topMarginDp * d;
        return p;
    }
}
