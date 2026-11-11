package com.gathin.tvhome;

import android.view.ViewTreeObserver;
import android.widget.TextView;

/**
 * 2.1.4：口令屏上的「当前时间」（24 小时制 HH:mm）。
 *
 * <p>为什么单独一个类：三个输口令的地方（家长设置、答题页家长放行、休息页家长放行）
 * 都要显示时间，且必须**实时走**——口令每分钟变一次，家长照着屏幕上停住的旧时间
 * 心算就会输错，而 {@code PIN_FAIL_CAP=1} 错一次即锁。
 *
 * <p>为什么用 View 自己的 postDelayed 而不是每个 Activity 挂 Handler：
 * 答题页/家长设置页会频繁 {@code removeAllViews()} 重画，弹框也会 dismiss。
 * 这里每拍检查 {@link TextView#isAttachedToWindow()}，View 一脱离窗口链就自己停，
 * 不需要三个 Activity 各自在 onDestroy 里 removeCallbacks（也就不可能漏掉某一条）。
 */
public final class PinClock {

    private PinClock() {
    }

    /**
     * 把 view 变成一行实时 24 小时制时间；只显示时间，不显示任何规则、算式或答案。
     *
     * <p>可重复调用：{@code RestActivity} 输错口令后会对同一个 echo 再挂一次，
     * 这里先把上一条链摘掉，并用 tag 判断「我是不是当前那条链」，避免叠出两条每秒刷新的链。
     */
    public static void attach(final TextView view) {
        Object prev = view.getTag();
        if (prev instanceof Runnable) {
            view.removeCallbacks((Runnable) prev);
        }
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                // 换页 / 弹框关闭，或已被后来的一次 attach 取代：自动收摊
                if (!view.isAttachedToWindow() || view.getTag() != this) {
                    return;
                }
                String text = "现在 " + TrustedClock.hhmm24();
                if (!text.contentEquals(view.getText())) {
                    view.setText(text);
                }
                view.postDelayed(this, 1000L);
            }
        };
        view.setTag(tick);
        view.setText("现在 " + TrustedClock.hhmm24());
        view.postDelayed(tick, 1000L);
        // g52：回来时**立刻**校一次。
        // 真机 11:03 复现：口令页被系统「最近任务」盖住再回来，屏幕上的时间停在 11:03
        // 而真实时间已 11:04 —— 家长照着屏上的 11:03 心算，必错，而错一次就锁 10 分钟。
        // postDelayed 的链条在页面被盖住期间不一定还跑（窗口不可见时系统会压掉），
        // 所以不能只依赖它；窗口重新拿到焦点时必须强制刷一次。
        Object focusTag = view.getTag(R.id.pin_clock_focus);
        if (!(focusTag instanceof ViewTreeObserver.OnWindowFocusChangeListener)) {
            final ViewTreeObserver.OnWindowFocusChangeListener listener =
                    new ViewTreeObserver.OnWindowFocusChangeListener() {
                        @Override
                        public void onWindowFocusChanged(boolean hasFocus) {
                            if (!hasFocus) return;
                            String t = "现在 " + TrustedClock.hhmm24();
                            if (!t.contentEquals(view.getText())) {
                                view.setText(t);
                            }
                            // 链条若已停（进程被压过），这里再续上一条
                            view.removeCallbacks(tick);
                            view.postDelayed(tick, 1000L);
                        }
                    };
            view.setTag(R.id.pin_clock_focus, listener);
            view.getViewTreeObserver().addOnWindowFocusChangeListener(listener);
        }
    }
}
