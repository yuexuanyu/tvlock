package com.gathin.tvlock.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启：家长开过答题锁的话，重启后自动把前台服务拉起来。
 *
 * <p>Android 15 起 `BOOT_COMPLETED` 禁止启动 dataSync / camera / mediaPlayback 类型的
 * 前台服务，本应用用的是 `specialUse`，不受这条限制；但仍受厂商自启动管理约束，
 * 小米/华为需要在「自启动」里允许本应用，否则开机后不会自动运行。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (!GuardState.enabled(ctx)) {
            return;
        }
        try {
            Intent i = new Intent(ctx, GuardService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            android.util.Log.w("Guard", "boot start failed", t);
        }
    }
}
