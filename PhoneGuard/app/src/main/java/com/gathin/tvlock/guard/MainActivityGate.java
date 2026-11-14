package com.gathin.tvlock.guard;

/**
 * 家长界面可见性标志（不依赖 UsageStats）。
 *
 * <p>为什么需要：{@link GameWatcher#selfInForeground} 靠「最近使用时间」猜前台，
 * 视频 App 长时间停在前台、没有新的 MOVE_TO_FOREGROUND 事件时，
 * 会把它误判成「我们自己的 App 在前台」，于是答题锁到点静默跳过 ——
 * 真机表现就是「看视频经常不弹题」。
 *
 * <p>这里改用 Activity 自己的生命周期：{@code onResume} 里置 true、
 * {@code onPause} 里置 false。这是**确证**，不是猜。
 * 进程被杀时静态量自然归 false，不会留下「永远躲着不弹」的假状态。
 */
public final class MainActivityGate {
    private static volatile boolean visible = false;

    private MainActivityGate() {
    }

    public static void onResume() {
        visible = true;
    }

    public static void onPause() {
        visible = false;
    }

    /** 家长界面是否真的有 Activity 在前台。 */
    public static boolean isParentUiReallyVisible() {
        return visible;
    }
}
