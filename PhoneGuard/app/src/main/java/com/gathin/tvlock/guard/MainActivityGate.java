package com.gathin.tvlock.guard;

/**
 * 家长界面可见性标志（不依赖 UsageStats）。
 *
 * <p>为什么需要：{@link GameWatcher#selfInForeground} 靠「最近使用时间」猜前台，
 * 视频 App 长时间停在前台、没有新的 MOVE_TO_FOREGROUND 事件时，
 * 会把它误判成「我们自己的 App 在前台」，于是知守到点静默跳过 ——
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
    /** 最后一次 onResume/onPause 的时刻，用于检测引用计数泄漏。 */
    private static volatile long lastChangeAt = System.currentTimeMillis();
    /**
     * 2.9.42：最后一次「确实处于 RESUMED」的心跳时刻。
     * MainActivity 在 onResume 里刷新它；tick 里用它做短窗口判断。
     */
    private static volatile long lastResumedAt = 0L;
    /** 2.9.42：家长界面是否被认为在前台（只由生命周期驱动，不看 UsageStats）。 */
    private static volatile boolean resumed = false;

    private MainActivityGate() {
    }

    public static void onResume() {
        active++;
        resumed = true;
        lastResumedAt = System.currentTimeMillis();
        lastChangeAt = System.currentTimeMillis();
    }

    public static void onPause() {
        if (active > 0) {
            active--;
        }
        // 2.9.42：只要自己收到 onPause，就立刻认为不在前台（不再等 60 秒）
        if (active == 0) {
            resumed = false;
        }
        lastChangeAt = System.currentTimeMillis();
    }

    /** 进程/Activity 被强杀时 onPause/onDestroy 可能不回调，导致 active 泄漏。 */
    public static void forceReset() {
        active = 0;
        internalHop = 0;
        resumed = false;
        lastResumedAt = 0L;
        lastChangeAt = System.currentTimeMillis();
    }

    public static long lastChangeAt() {
        return lastChangeAt;
    }

    /**
     * 2.9.42：本 App 是否真有「家长/调试」Activity 在前台。
     *
     * <p>**完全不依赖 UsageStats**。真机实测：视频进小窗后手动切全屏时，
     * UsageStats 仍返回知守包名，导致误判"家长在前台"→ 到点延后弹题。
     *
     * <p>现在只看两件事：
     * <ol>
     *   <li>是否有本 App 的 Activity 调过 onResume 且还没 onPause（active &gt; 0 且 resumed）；</li>
     *   <li>最近 {@link #RESUME_FRESH_MS} 毫秒内有没有刷新过（防止 onPause 丢失导致僵尸）。</li>
     * </ol>
     * 窗口收得很短（8 秒），家长真在配置页会不断有交互/重绘不影响；
     * 一旦退到后台，最多 8 秒就恢复计时，不用再等 60 秒。
     */
    private static final long RESUME_FRESH_MS = 8_000L;

    public static boolean isParentUiReallyVisible() {
        if (active <= 0 || !resumed) {
            return false;
        }
        long since = System.currentTimeMillis() - lastResumedAt;
        if (since > RESUME_FRESH_MS) {
            // 太久没刷新：视为 onPause 丢失的僵尸状态，就地自愈
            forceReset();
            return false;
        }
        return true;
    }

    /** 2.9.42：家长界面持续在前台时由 Activity 定时刷新心跳（可选）。 */
    public static void touchResumed() {
        if (resumed) {
            lastResumedAt = System.currentTimeMillis();
        }
    }

    /**
     * 首次使用黑盒 P0-2：家长在家长端有真实交互（触摸/按键）时刷新「生命周期变化」时刻。
     *
     * <p>GuardService 的 60 秒泄漏兜底只看 {@link #lastChangeAt()}，而它原来只在
     * onResume/onPause 里更新。家长登录/改配置时 Activity 一直 RESUMED、没有生命周期
     * 变化，60 秒一到兜底就把 gate 强制归零、恢复计时 → 登录表单被答题锁弹题抢占。
     *
     * <p>这里只在 {@code resumed} 为真时刷新：真正「onPause 丢失的僵尸」（用户已切到
     * B 站、不再碰我们窗口）不会产生本 App 的交互事件，60 秒兜底照常触发，防僵尸语义不变。
     * 单纯「静置阅读」也不刷新 —— 沿用原注释的取舍：顶多弹一次题，绝不让计时永久停摆。
     */
    public static void touchInteraction() {
        if (resumed) {
            lastChangeAt = System.currentTimeMillis();
        }
    }

    /**
     * 2.7.5：本 App 内部 Activity 之间跳转的计数。
     *
     * <p>为什么需要：家长在配置页点「打开检测预览」进 CameraPreviewActivity 后，
     * MainActivity 会走 onUserLeaveHint → revokeEntry() → 变成「知守 / 家长验证中…」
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
