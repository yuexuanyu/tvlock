package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

/**
 * BootReceiver —— 断电重启后把闸门拉回来。
 *
 * 为什么必须有它：这台电视每次断电重启，ADB over TCP 会自动关闭（实测两次），
 * 我这边通道就断了；而固件在重启后会把原厂桌面/上次画面顶到前台，绕过我们的桌面。
 * 如果只能靠 ADB 修，客户每拔一次电源就要叫一次上门——这个产品就不成立。
 *
 * 所以：开机广播里直接起前台服务。前台服务带着"唤醒后拉回桌面"的逻辑，
 * 而后台启动 Activity 的豁免来自 SYSTEM_ALERT_WINDOW 的 appop（一次授予，重启后仍在，
 * 只有 pm clear 会清掉）。这样断电重启不需要任何人再碰 ADB。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.LOCKED_BOOT_COMPLETED".equals(action)
                && !Intent.ACTION_SCREEN_ON.equals(action)) {
            return;
        }
        if (!Intent.ACTION_SCREEN_ON.equals(action)) {
            // g32：只给开机后 90 秒的宽限期，宽限期内才允许"拉回桌面"。
            // 正常观看期间的任何 SCREEN_ON 都不再抢前台（设置/视频 App 被压回桌面的根因）。
            GateState.get(ctx).armBootGrace();
        }
        try {
            Intent i = new Intent(ctx, GateService.class);
            // g32：只有开机广播才带这个标记，让 GateService 做一次"拉回桌面"。
            // 服务因深待机/内存回收重启时不带标记，绝不把正在看的视频 App 踢回桌面。
            if (!Intent.ACTION_SCREEN_ON.equals(action)) i.putExtra("boot_wake_check", true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (RuntimeException refused) {
            // 部分固件开机阶段拒绝起服务：靠下一条 SCREEN_ON 广播再试
            android.util.Log.w("GateDiag", "boot start service refused", refused);
        }
    }
}
