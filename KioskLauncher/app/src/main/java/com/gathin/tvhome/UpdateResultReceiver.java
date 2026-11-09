package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/**
 * 2.1.6：接收 {@link PackageInstaller} 的安装结果。
 *
 * <p>为什么要收：家长点了「安装」之后，系统确认框可能被取消、可能因为签名不一致失败、
 * 也可能因为空间不足失败。没有回执的话，家长设置页会一直显示「发现新版本」，
 * 家长反复点、反复失败，却不知道原因。这里把结果记进 prefs，看板直接显示。
 */
public class UpdateResultReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Integer.MIN_VALUE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        android.content.SharedPreferences p =
                ctx.getSharedPreferences("gate_apk", Context.MODE_PRIVATE);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            android.util.Log.i("GateDiag", "APK_UPDATE installed");
            p.edit().putInt("pending_vc", 0).remove("last_err").apply();
        } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // 系统要家长确认：把确认界面拉起来（部分固件不会自动弹）
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(confirm);
                } catch (Throwable t) {
                    android.util.Log.w("GateDiag", "APK_UPDATE 拉起确认失败", t);
                }
            }
        } else {
            android.util.Log.w("GateDiag", "APK_UPDATE status=" + status + " msg=" + msg);
            String reason;
            if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                reason = "已取消";
            } else if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
                reason = "签名不一致，需要卸载重装（会清数据，请联系售后）";
            } else if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
                reason = "版本冲突";
            } else if (status == PackageInstaller.STATUS_FAILURE_STORAGE) {
                reason = "空间不足";
            } else {
                reason = "安装失败（" + status + "）";
            }
            p.edit().putString("last_err", reason).apply();
        }
    }
}
