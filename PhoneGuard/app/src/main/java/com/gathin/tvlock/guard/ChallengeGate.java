package com.gathin.tvlock.guard;

/**
 * 闯关页进行中标记（2.9.68+）。
 *
 * <p>用户明确要求：**在闯关界面答题时，原有的"强制答题锁"不生效，
 * 但护眼检测（距离/姿势）与"休息眼睛"计时仍要照常工作**。
 *
 * <p>因此闯关页既不能走家长门禁（{@link MainActivityGate} 会让整个 onTick
 * return，休息计时也停了），也不能被当成普通使用时间（否则闯关就累计观看时长、
 * 到点弹答题锁）。这里用一个独立标记，让 GuardService 精确区分：
 * <ul>
 *   <li>答题锁（QuizOverlay/QuizActivity）：闯关中**跳过**；</li>
 *   <li>计时（usedMs）：闯关中**跳过**（闯关是学习，不算看视频）；</li>
 *   <li>休息计时（restMs）：闯关中**继续**（护眼不受影响）。</li>
 * </ul>
 *
 * <p>标记由闯关 Activity 的 onResume/onPause 维护。
 */
public final class ChallengeGate {

    private static volatile boolean active = false;
    private static volatile long lastChangeAt = 0L;

    private ChallengeGate() {
    }

    public static void onEnter() {
        active = true;
        lastChangeAt = System.currentTimeMillis();
    }

    public static void onExit() {
        active = false;
        lastChangeAt = System.currentTimeMillis();
    }

    /** 闯关页是否正在进行。带 8 秒新鲜度，防止 onPause 丢失导致卡死。 */
    public static boolean isActive() {
        if (!active) {
            return false;
        }
        if (lastChangeAt > 0L
                && System.currentTimeMillis() - lastChangeAt > 8 * 60_000L) {
            active = false;                   // 僵尸标记自愈
            return false;
        }
        return true;
    }

    public static void forceReset() {
        active = false;
        lastChangeAt = 0L;
    }
}
