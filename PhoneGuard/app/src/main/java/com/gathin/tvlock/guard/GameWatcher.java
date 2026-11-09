package com.gathin.tvlock.guard;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import android.util.Log;

/**
 * 判断「当前前台是哪个应用、是不是游戏」。
 *
 * <h2>为什么需要这个</h2>
 * 原来只按「亮屏即计时」统计，不区分应用。但游戏要单独管：
 * 开管控 → 到点直接拦；关管控 → 只记时长，退出后按分钟数补题。
 * 两种模式都得先知道「现在是不是在玩游戏」。
 *
 * <h2>依赖</h2>
 * {@code android.permission.PACKAGE_USAGE_STATS}（appop）。安装后要在
 * 设置 → 特殊权限 → 使用情况访问 里手动允许，或用 adb：
 * {@code appops set com.ts.guard GET_USAGE_STATS allow}
 *
 * <p>拿不到权限时 {@link #foreground} 返回 null，调用方按「不是游戏」处理 ——
 * 也就是退化成原来的亮屏计时，不会因为没授权就把孩子锁死。
 */
public final class GameWatcher {

    private static final String TAG = "GameWatcher";
    /**
     * 查询窗口。不能用很小的窗口 —— 如果用户已经在同一个应用里待了超过窗口时长，
     * 窗口内就没有任何切前台事件，会误判成「查不到」。30 分钟足够覆盖正常使用，
     * 代价只是一次 queryEvents 扫的事件多一点。
     */
    private static final long LOOKBACK_MS = 10 * 60 * 1000L;

    private static String lastLogged = "";

    private GameWatcher() {
    }

    public static final class Info {
        public final String pkg;
        public final boolean isGame;
        public final String label;

        Info(String pkg, boolean isGame, String label) {
            this.pkg = pkg;
            this.isGame = isGame;
            this.label = label;
        }
    }

    /** 有没有「使用情况访问」权限。 */
    public static boolean hasPermission(Context ctx) {
        try {
            AppOpsManager ops = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) {
                return false;
            }
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 当前前台应用。拿不到权限或查不到返回 null。 */
    public static Info foreground(Context ctx) {
        if (!hasPermission(ctx)) {
            return null;
        }
        String pkg = topPackage(ctx);
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        Info info = describe(ctx, pkg);
        // 只在切换应用时打一条，别每 5 秒刷屏
        if (!info.pkg.equals(lastLogged)) {
            lastLogged = info.pkg;
            Log.i(TAG, "foreground=" + info.pkg + " isGame=" + info.isGame
                    + " label=" + info.label);
        }
        return info;
    }

    private static String topPackage(Context ctx) {
        try {
            UsageStatsManager usm =
                    (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) {
                return null;
            }
            long now = System.currentTimeMillis();
            UsageEvents ev = usm.queryEvents(now - LOOKBACK_MS, now);
            if (ev == null) {
                return null;
            }
            UsageEvents.Event e = new UsageEvents.Event();
            String last = null;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND
                        || e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                    last = e.getPackageName();
                }
            }
            if (last != null) {
                return last;
            }
            // 兜底：10 分钟内没有切前台事件（一直停在同一个应用），
            // 用「最近使用时间」找当前应用。
            return lastUsedPackage(usm, now);
        } catch (Throwable t) {
            Log.w(TAG, "queryEvents 失败", t);
            return null;
        }
    }

    private static String lastUsedPackage(UsageStatsManager usm, long now) {
        try {
            android.app.usage.UsageStats best = null;
            for (android.app.usage.UsageStats st
                    : usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 6 * 3600_000L, now)) {
                if (best == null || st.getLastTimeUsed() > best.getLastTimeUsed()) {
                    best = st;
                }
            }
            return best == null ? null : best.getPackageName();
        } catch (Throwable t) {
            return null;
        }
    }

    private static Info describe(Context ctx, String pkg) {
        PackageManager pm = ctx.getPackageManager();
        String label = pkg;
        boolean game = false;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null) {
                label = cs.toString();
            }
            // 第一优先：家长自己勾的列表（最准，国内游戏基本不打 category）
            game = GuardState.gamePkgs(ctx).contains(pkg);
            if (!game) {
                // 第二优先：系统分类标记（只有应用市场收录的 App 才有）
                game = ai.category == ApplicationInfo.CATEGORY_GAME;
            }
        } catch (Throwable ignored) {
            // 查不到就按非游戏处理
        }
        return new Info(pkg, game, label);
    }

    /** 把我们自己、桌面、系统界面排除掉。 */
    public static boolean isIgnorable(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return true;
        }
        String p = pkg.toLowerCase();
        return p.startsWith("com.android.systemui")
                || p.contains("launcher")
                || p.equals("android");
    }
}
