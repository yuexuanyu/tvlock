package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

/**
 * 让闸门服务在被系统杀掉之后**自己回来** —— 不依赖孩子/家长按 HOME。
 *
 * <p>真机实测（MiTV-MFTR0 / Android 11，2026-11-11 10:35）：`am force-stop com.ts.launcher` 之后
 * 即使重新拉起桌面（`am start .MainActivity`），{@code GateService} 也**没有被启动**，
 * dumpsys 里只剩 GuardRevival；这段时间电视完全不设防：不弹题、不休息、不计时。
 * 原设计的三条复活路径都有缺口：
 * <ul>
 *   <li>{@link BootReceiver} 只在开机时响一次；</li>
 *   <li>{@code MainActivity.onCreate → GateService.ensure} 要有人先把桌面拉到前台；</li>
 *   <li>{@link GuardRevival}（NotificationListenerService）被系统重新绑定时只修无障碍，不管闸门。</li>
 * </ul>
 *
 * <p>所以补一条**闹钟心跳**：只要闸门服务起来过，就每 10 分钟排一次 {@link WatchdogReceiver}；
 * 接收器被闹钟唤醒时短暂处于前台白名单，此时 {@code startForegroundService} 不会被后台启动限制拦掉。
 * 服务活着时这条心跳是无害的（ensure 幂等），服务死了它就是唯一能把它拉回来的东西。
 *
 * <p>边界（如实说明）：
 * <ul>
 *   <li>**force-stop 会清掉闹钟**，所以 force-stop 之后要等桌面再被拉起来一次才会重新排；</li>
 *   <li>闹钟是 {@code setInexactRepeating}，系统可以攒批推迟（省电策略下可能十几分钟才响），
 *       我们只要「最终会回来」，不要精确时刻；</li>
 *   <li>不申请精确闹钟权限、不申请电池白名单豁免 —— 装机现场人工确认过的机器上够用。</li>
 * </ul>
 */
final class GuardWatchdog {

    static final String ACTION = "com.gathin.tvhome.WATCHDOG";

    /** 生产间隔。10 分钟是「孩子看一集动画的一半」：即使整段失守，也不会整晚没人管。 */
    static final long INTERVAL_MS = 10L * 60_000L;

    /** 首次排定延后 60 秒：服务刚起来时排一次，顺便验证闹钟链路通不通。 */
    private static final long FIRST_DELAY_MS = 60_000L;

    private GuardWatchdog() {
    }

    /**
     * 排下一次心跳（**一次性 + 精确**，由接收器自己续排）。
     *
     * <p>不用 {@code setInexactRepeating}：真机实测（10:40:11 armed，等到 10:44 仍未触发）
     * 系统会把不精确的重复闹钟攒批到十几分钟以后，等于「看门狗可能永远不咬」。
     * 一次性精确闹钟到点必响，接收器里再排下一次，语义一样但要确定性。
     * Android 12+ 的精确闹钟需要 SCHEDULE_EXACT_ALARM，本机（Android 11）不需要；
     * 高版本上万一被拒，退回 inexact —— 宁可晚，不能没有。
     */
    static void arm(Context ctx) {
        armAfter(ctx, FIRST_DELAY_MS);
    }

    static void armAfter(Context ctx, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = pending(ctx);
            long at = SystemClock.elapsedRealtime() + delayMs;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                } else {
                    am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                }
            } catch (SecurityException noExact) {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            }
            Log.i("GateDiag", "watchdog armed in " + delayMs + "ms");
        } catch (RuntimeException e) {
            Log.w("GateDiag", "watchdog arm failed", e);
        }
    }

    private static PendingIntent pending(Context ctx) {
        Intent i = new Intent(ctx, WatchdogReceiver.class).setAction(ACTION);
        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, 1001, i, flags);
    }

    /**
     * 闹钟接收器。只做两件事：把闸门服务叫起来，再把下一次心跳排上。
     */
    public static final class WatchdogReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            Log.i("GateDiag", "watchdog fired, ensuring GateService");
            try {
                GateService.ensure(context);
            } catch (RuntimeException e) {
                Log.w("GateDiag", "watchdog ensure failed", e);
            }
            armAfter(context, INTERVAL_MS);
        }
    }
}
