package com.gathin.tvlock.guard;

/**
 * 家长界面可见性标志（不依赖 UsageStats）。
 *
 * <p>为什么需要：{@link GameWatcher#selfInForeground} 靠「最近使用时间」猜前台，
 * 视频 App 长时间停在前台、没有新的 MOVE_TO_FOREGROUND 事件时，
 * 会把它误判成「我们自己的 App 在前台」，于是答题锁到点静默跳过 ——
 * 真机表现就是「看视频经常不弹题」。
 *
 * <p>2.6.2：改成**引用计数**。旧版是单个布尔量，只有 MainActivity 注册；
 * 而相机预览页 / 配置页这些同样是「家长/调试自己人」的界面没接，
 * 于是人一进预览页，计时照跑、到点弹题把它整个盖住（用户实测反馈）。
 * 多个 Activity 交替 onResume/onPause 时单布尔量也会互相踩，故计数。
 *
 * <p>进程被杀时静态量自然归 0，不会留下「永远躲着不弹」的假状态。
 */
public final class MainActivityGate {
    private static volatile int active = 0;
    /** 2.9.21：最后一次 onResume/onPause 的时刻，用于检测引用计数泄漏。 */
    private static volatile long lastChangeAt = System.currentTimeMillis();

    private MainActivityGate() {
    }

    public static void onResume() {
        active++;
        lastChangeAt = System.currentTimeMillis();
    }

    public static void onPause() {
        if (active > 0) {
            active--;
        }
        lastChangeAt = System.currentTimeMillis();
    }

    /** 2.9.21：进程/Activity 被强杀时 onPause/onDestroy 可能不回调，导致 active 泄漏。
     *  这里提供强制归零，供 GuardService 在发现"标志与实际不符"时调用。 */
    public static void forceReset() {
        active = 0;
        internalHop = 0;
        lastChangeAt = System.currentTimeMillis();
    }

    public static long lastChangeAt() {
        return lastChangeAt;
    }

    /**
     * 2.9.35：本 App 是否真有「家长/调试」Activity 在前台。
     *
     * <p>**自愈式判断**：不依赖 GuardService 的 ticker 来清理泄漏。
     * MIUI 下 onPause 常不回调，active 泄漏成 >0，若只等 ticker 里的 60s 兜底，
     * 而 ticker 又被冻住，就会"永远认为家长在前台"→ 到点不弹题（真机实测）。
     * 现在任何调用点读这个值时，只要发现 active>0 但超过 60 秒没有任何
     * onResume/onPause 变化，就地归零并返回 false —— 自愈不依赖任何后台任务。
     */
    public static boolean isParentUiReallyVisible() {
        if (active <= 0) {
            return false;
        }
        if (System.currentTimeMillis() - lastChangeAt > 60_000L) {
            forceReset();                 // 就地自愈，不依赖 ticker
            return false;
        }
        return true;
    }

    /**
     * 2.7.5：本 App 内部 Activity 之间跳转的计数。
     *
     * <p>为什么需要：家长在配置页点「打开检测预览」进 CameraPreviewActivity 后，
     * MainActivity 会走 onUserLeaveHint → revokeEntry() → 变成「答题锁 / 家长验证中…」
     * 占位页。等从预览页返回，看到的就是这个没用的页面（用户实测反馈）。
     * 而「离开即失效」的本意是防**切到别的 App**，不是防自己内部跳转。
     * 所以内部跳转期间不撤销家长模式。
     */
    private static volatile int internalHop = 0;

    public static void enterInternal() {
        internalHop++;
    }

    public static void exitInternal() {
        if (internalHop > 0) {
            internalHop--;
        }
    }

    /** 当前是否是「本 App 内部跳转中」。 */
    public static boolean isInternalHop() {
        return internalHop > 0;
    }
}
