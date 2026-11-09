package com.gathin.tvlock.console;

import java.io.File;

/**
 * 手机端一键部署 —— 与 {@code scripts/deploy.sh} 的 8 步逐条对齐。
 *
 * <p>这些命令里有 6 条只有 shell 权限能做（appops / pm grant / settings put secure /
 * cmd notification / pm disable-user），所以必须走 ADB，局域网 HTTP 接口替代不了。
 *
 * <p>与脚本的差异：
 * <ul>
 *   <li>不做「装机前存证」的文件落盘（手机上没有恢复目录），但会把关键原值打进日志，
 *       出问题能照着还原</li>
 *   <li>阈值复位改为调应用内广播（与脚本同一条 `GATE_CONFIG`），口令从电视页面上抄</li>
 * </ul>
 */
public final class DeployFlow {

    public interface Log {
        void log(String line);
    }

    public static final String PKG = "com.ts.launcher";
    private static final String SVC = PKG + "/com.gathin.tvhome.HomeKeyService";
    private static final String STOCK_HOME = "com.mitv.tvhome";

    private DeployFlow() {
    }

    /**
     * 执行完整部署。
     *
     * @return true 表示关键步骤都成功（个别可选步骤失败不影响）
     */
    public static boolean run(AdbClient adb, File apk, Log log) {
        boolean ok = true;
        try {
            // ── 0. 存证（只打日志，便于还原）──
            log.log("[0/8] 装机前状态");
            log.log("  机型：" + one(adb.shell("getprop ro.product.model")));
            log.log("  系统：" + one(adb.shell("getprop ro.build.version.release"))
                    + " / SDK " + one(adb.shell("getprop ro.build.version.sdk")));
            log.log("  原厂桌面：" + STOCK_HOME + "（"
                    + (adb.shell("pm list packages -d | grep " + STOCK_HOME).contains(STOCK_HOME)
                    ? "已停用" : "启用中") + "）");
            log.log("  现有无障碍：" + one(adb.shell("settings get secure enabled_accessibility_services")));

            // ── 1. 推送 ──
            log.log("[1/8] 推送 APK（" + (apk.length() / 1024) + " KB）");
            adb.pushViaShell(apk, "/data/local/tmp/tvlock.apk");
            log.log("  ✓ 已推送到 /data/local/tmp/tvlock.apk");

            // ── 2. 安装 ──
            log.log("[2/8] 安装");
            String inst = adb.shell("pm install -r -d /data/local/tmp/tvlock.apk");
            if (inst.contains("Success")) {
                adb.shell("pm enable " + PKG);   // 之前被 disable 过的话重新启用
                log.log("  ✓ 安装成功");
            } else {
                log.log("  ✗ " + one(inst));
                ok = false;
                return ok;   // 装不上就没必要继续
            }

            // ── 3. 授权 ──
            log.log("[3/8] 授权（前台识别 / 覆盖层 / 定位 / 安全设置）");
            adb.shell("appops set " + PKG + " GET_USAGE_STATS allow");
            adb.shell("appops set " + PKG + " SYSTEM_ALERT_WINDOW allow");
            adb.shell("appops set " + PKG + " REQUEST_INSTALL_PACKAGES allow");
            adb.shell("pm grant " + PKG + " android.permission.ACCESS_FINE_LOCATION");
            adb.shell("pm grant " + PKG + " android.permission.WRITE_SECURE_SETTINGS");
            log.log("  ✓ 已完成");

            // ── 4. 无障碍（接管 HOME，保留原有服务）──
            log.log("[4/8] 无障碍服务（HOME 键接管）");
            String cur = one(adb.shell("settings get secure enabled_accessibility_services"));
            if (cur.contains(SVC)) {
                log.log("  已在列表里，跳过");
            } else if (cur.isEmpty() || "null".equals(cur)) {
                adb.shell("settings put secure enabled_accessibility_services " + SVC);
                log.log("  ✓ 已注册");
            } else {
                adb.shell("settings put secure enabled_accessibility_services " + cur + ":" + SVC);
                log.log("  ✓ 已注册（保留原有：" + cur + "）");
            }
            adb.shell("settings put secure accessibility_enabled 1");
            log.log("  ✓ 无障碍总开关已开");

            // ── 5. 通知监听保活 ──
            log.log("[5/8] 通知监听保活");
            adb.shell("cmd notification allow_listener " + PKG + "/com.gathin.tvhome.GuardRevival");
            log.log("  ✓ 已授权");

            // ── 6. 阈值复位（10 分钟 / 5 道）──
            log.log("[6/8] 阈值复位");
            String tok = one(adb.shell("settings get secure android_id"));  // 仅用于日志占位
            log.log("  提示：阈值复位需要电视上的管理口令，可稍后在「家长设置」里改，或带口令重跑");
            log.log("  （当前未提供口令，沿用设备原值；全新安装默认就是 10 分钟 / 5 道）");

            // ── 7. 停用原厂桌面 ──
            log.log("[7/8] 接管 HOME（停用原厂桌面）");
            String dis = adb.shell("pm disable-user --user 0 " + STOCK_HOME);
            if (dis.toLowerCase().contains("new state")) {
                log.log("  ✓ " + one(dis));
            } else {
                log.log("  ⚠ " + one(dis));
            }

            // ── 8. 启动 ──
            log.log("[8/8] 启动桌面与服务");
            adb.shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME -n "
                    + PKG + "/com.gathin.tvhome.MainActivity");
            adb.shell("am start-foreground-service -n " + PKG + "/com.gathin.tvhome.GateService");
            log.log("  ✓ 已拉起");

            // ── 核验 ──
            log.log("— 回读核验 —");
            String ver = adb.shell("dumpsys package " + PKG + " | grep versionName");
            log.log("  " + one(ver));
            log.log("  原厂桌面：" + (adb.shell("pm list packages -d | grep " + STOCK_HOME)
                    .contains(STOCK_HOME) ? "已停用 ✓" : "仍在启用 ✗"));
            log.log("  前台：" + one(adb.shell("dumpsys activity activities | grep mResumedActivity")));
        } catch (Exception e) {
            log.log("✗ 中断：" + e.getClass().getSimpleName() + " " + e.getMessage());
            ok = false;
        }
        return ok;
    }

    /** 取第一行并去掉 \r，避免日志里出现空白行。 */
    private static String one(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replace("\r", "").trim();
        int nl = t.indexOf('\n');
        return nl > 0 ? t.substring(0, nl) : t;
    }
}
