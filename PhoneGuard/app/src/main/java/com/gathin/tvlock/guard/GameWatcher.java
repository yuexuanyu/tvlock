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
            // 2.9.60：同时记录两个数据源的读数，便于定位"识别成桌面"这类误判
            Log.i(TAG, "foreground=" + info.pkg + " isGame=" + info.isGame
                    + " label=" + info.label
                    + " | a11y=" + QuizAccessibilityService.lastForegroundPkg()
                    + "(fresh=" + QuizAccessibilityService.foregroundFresh(5 * 60_000L) + ")");
        }
        return info;
    }

    /**
     * 2.9.60：优先用**无障碍**感知的真实前台。
     *
     * <p>真机事故：抖音横屏全屏播放时没有新的 MOVE_TO_FOREGROUND 事件
     * （视频一直停在同一个 Activity），走 {@link #lastUsedPackage} 兜底，
     * 而它按"最近使用时间"排序 —— 桌面 com.miui.home 被系统频繁刷新，
     * 于是把抖音识别成桌面。结果 GuardService 认为"前台是桌面/自己人"，
     * 到点不弹题（真机日志：本轮剩=0s 但识别前台=com.miui.home）。
     *
     * <p>无障碍的 TYPE_WINDOW_STATE_CHANGED 是窗口真的变了才回调，
     * 比 UsageStats 准。但它只在切换时更新，应用一直停着不会重复回调，
     * 所以**只当它非空且不是桌面时采信**，其余仍走原来的兜底。
     */
    private static String topPackage(Context ctx) {
        // 只在 a11y 记录**新鲜**时采信（应用一直停着不回调，旧值不可信）
        String a11y = QuizAccessibilityService.lastForegroundPkg();
        // 2.9.64：**必须排除自己的包名**。
        // 真机事故：答题 overlay 显示时，a11y 记下的是我们自己的包名（com.ts.guard），
        // 等 overlay 关掉后这条记录还在 5 分钟窗口内 → 被当成"前台是答题锁"
        // → GuardService 认为家长界面在前台 → 到点永远不弹题。
        if (a11y != null && !a11y.isEmpty() && !isLauncher(a11y)
                && !a11y.startsWith(ctx.getPackageName())
                && QuizAccessibilityService.foregroundFresh(5 * 60_000L)) {
            return a11y;
        }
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

    /** 是否是桌面/系统界面（这些不能当"孩子在用某个 App"）。 */
    private static boolean isLauncher(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return true;
        }
        String p = pkg.toLowerCase();
        return p.contains("launcher") || p.contains("miui.home")
                || p.equals("android") || p.contains("com.android.systemui")
                || p.contains("permissioncontroller");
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

    /**
     * 回算 [fromMs, toMs] 之间真实亮屏了多久（毫秒）。
     *
     * <p>为什么需要它：服务被系统冻结时（Doze、MIUI 后台清理、游戏加速），
     * handler 的 tick 会整段停摆；2.2.13 之前每次最多只补 {@code TICK_MS*3}=15 秒，
     * 中间几十分钟的观看就凭空消失了 —— 真机上家长看到的就是「随便用，不限制时长」。
     *
     * @return 亮屏毫秒数；拿不到使用情况事件时返回 -1，交给调用方回退。
     */
    public static long screenOnMs(Context ctx, long fromMs, long toMs) {
        if (toMs <= fromMs) {
            return 0L;
        }
        UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) {
            return -1L;
        }
        long total = 0L;
        boolean on = false;
        boolean saw = false;
        long onAt = 0L;
        try {
            // 往前多扫 12 小时，才知道进入窗口那一刻屏幕是不是亮的
            UsageEvents ev = usm.queryEvents(fromMs - 12L * 3600_000L, toMs);
            if (ev == null) {
                return -1L;
            }
            UsageEvents.Event e = new UsageEvents.Event();
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                int t = e.getEventType();
                long ts = e.getTimeStamp();
                if (t == UsageEvents.Event.SCREEN_INTERACTIVE) {
                    saw = true;
                    on = true;
                    onAt = ts;
                } else if (t == UsageEvents.Event.SCREEN_NON_INTERACTIVE) {
                    saw = true;
                    if (on) {
                        long a = Math.max(onAt, fromMs);
                        long b = Math.min(ts, toMs);
                        if (b > a) {
                            total += b - a;
                        }
                    }
                    on = false;
                }
            }
        } catch (Throwable t) {
            return -1L;
        }
        if (!saw) {
            return -1L;
        }
        if (on) {
            long a = Math.max(onAt, fromMs);
            if (toMs > a) {
                total += toMs - a;
            }
        }
        return total;
    }

    /**
     * 前台是不是「答题锁」自己（家长正在 App 里操作）。
     *
     * <p>用途：家长打开 App 改设置时，不该被自己的答题页顶在前面 —— 他在 21:15 打开，
     * 屏幕上是「还差 3 道，4×8=?」，还得先点「家长免答题」再输口令，非常别扭。
     * 家长模式本身已经有口令门禁，这里放行不会削弱管控：孩子不知道口令进不来。
     */
    public static boolean selfInForeground(Context ctx) {
        Info fg = foreground(ctx);
        return fg != null && ctx.getPackageName().equals(fg.pkg);
    }
}
