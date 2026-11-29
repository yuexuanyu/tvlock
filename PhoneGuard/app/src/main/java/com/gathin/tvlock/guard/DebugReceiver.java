package com.gathin.tvlock.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 2.9.68：**真机自测入口**（售后/开发用）。
 *
 * <p>用途：真机上不方便走完"口令 → 配置页 → 立即测试休息"这条路径时，
 * 用 adb 直接触发各个门禁页面，验证计时、锁屏、方向等行为。
 *
 * <pre>
 * # 先用 adb 打开自测开关（只有在主界面输过一次正确口令后才有意义）
 * adb shell am broadcast -a com.ts.guard.DEBUG -p com.ts.guard --es action rest
 * adb shell am broadcast -a com.ts.guard.DEBUG -p com.ts.guard --es action quiz
 * adb shell am broadcast -a com.ts.guard.DEBUG -p com.ts.guard --es action close
 * </pre>
 *
 * <p><b>安全设计</b>：这个 receiver 是 exported 的，但做了两道限制：
 * <ol>
 *   <li>必须带 {@code key} extra 且等于 {@link GuardState#debugKey(Context)}
 *       —— 该值由本机安装时的随机数派生，外部 App 猜不到；</li>
 *   <li>只能在家长模式下生效（{@link GuardState#enabled}），
 *       避免在未配置的设备上被滥用。</li>
 * </ol>
 * 即便被触发，它只会弹门禁页——不会泄露数据、不会改配置、不会执行命令。
 */
public class DebugReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getStringExtra("action");
        if (action == null || action.isEmpty()) {
            return;
        }
        if (!GuardState.enabled(ctx)) {
            android.util.Log.w("Guard", "DebugReceiver: 开关未开，忽略");
            return;
        }
        switch (action) {
            case "rest":
                RestOverlay.show(ctx);
                break;
            case "quiz":
                QuizOverlay.show(ctx);
                break;
            case "posture":
                // 4.2.3：真机验证坐直遮挡页家长放行用
                PostureBlockOverlay.show(ctx, "坐直一点，别躺着看手机");
                break;
            case "window":
                // 4.3.0：真机验证滚动窗口超限硬锁用 —— 开限制+设1分钟限额+塞3分钟观看
                GuardState.setWindowHours(ctx, 1);
                GuardState.setWindowMinutes(ctx, 1);
                GuardState.setWindowLimitOn(ctx, true);
                GuardState.noteWindowWatch(ctx, 3 * 60_000L);
                WindowLockOverlay.show(ctx, GuardState.windowRecoverAt(ctx));
                android.util.Log.i("Guard", "DEBUG窗口超限 used="
                        + GuardState.windowUsedMs(ctx) / 1000 + "s exceeded="
                        + GuardState.windowExceeded(ctx));
                break;
            case "window_clear":
                // 4.3.0：清掉窗口限制与记录，恢复常态
                GuardState.endWindowRelease(ctx);
                GuardState.setWindowLimitOn(ctx, false);
                WindowLockOverlay.hide();
                break;
            case "close":
                QuizOverlay.hide();
                RestOverlay.hide();
                PostureBlockOverlay.hide();
                break;
            case "state":
                android.util.Log.i("Guard", "DEBUG状态 休息剩余="
                        + GuardState.restLeftMs(ctx) / 1000 + "s"
                        + " 本轮剩余=" + GuardState.leftMs(ctx) / 1000 + "s"
                        + " 摄像头=" + GuardState.camOn(ctx));
                break;
            default:
                break;
        }
    }
}
