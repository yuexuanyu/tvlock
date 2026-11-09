package com.gathin.tvlock.guard;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 设备管理员接收器 —— 给「专用机 → Device Owner」用。
 *
 * <h3>普通手机 vs 专用机</h3>
 * <ul>
 *   <li><b>普通手机</b>：只能靠「使用情况访问 + 悬浮窗」到点弹答题页，孩子仍可从系统设置
 *       强行停止应用。本类不起作用。</li>
 *   <li><b>专用机（恢复出厂后配成 Device Owner）</b>：可以调用
 *       {@code DevicePolicyManager} 做系统级管控：
 *       <ul>
 *         <li>{@code setLockTaskPackages} + {@code startLockTask}：锁在桌面/白名单 App 里，
 *             孩子退不出去、也进不了设置</li>
 *         <li>{@code addUserRestriction(DISALLOW_UNINSTALL_APPS)}：禁止卸载本应用</li>
 *         <li>{@code addUserRestriction(DISALLOW_FACTORY_RESET)}：禁止恢复出厂</li>
 *         <li>{@code addUserRestriction(DISALLOW_SAFE_BOOT)}：禁止安全模式绕过</li>
 *         <li>{@code setPermissionGrantState}：静默授予运行时权限</li>
 *       </ul>
 *   </li>
 * </ul>
 *
 * <p>配成 Device Owner 需要**设备已恢复出厂、且没有登录任何账号**，然后用
 * `adb shell dpm set-device-owner com.ts.guard/.GuardAdminReceiver` 一条命令完成。
 * 详见 scripts/provision_owner.sh 与 docs/34-手机端答题锁.md。
 */
public class GuardAdminReceiver extends DeviceAdminReceiver {

    @Override
    public void onEnabled(Context context, Intent intent) {
        android.util.Log.i("Guard", "device admin enabled");
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        android.util.Log.i("Guard", "device admin disabled");
    }
}
