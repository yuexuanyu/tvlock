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
 * <p>2.9.69：**改为引用计数**。原来用单个 boolean，Activity 切换顺序是
 * A.onPause → B.onResume：从闯关首页跳答题页时，首页 onExit 先把标记清成 false，
 * 答题页 onResume 才置 true，中间窗口里 GuardService 的 tick 会误判"不在闯关"
 * → 突然弹答题锁/累计观看时长。引用计数保证只要还有一个闯关页在前台就为真。
 *
 * <p>同时把"僵尸自愈"从一刀切超时改为心跳：{@link #heartbeat()} 由活跃页面定期
 * 刷新，只有"长期没有任何心跳"才自愈 —— 避免孩子答一道难题超过 8 分钟时
 * 标记被误清。
 */
public final class ChallengeGate {

    private static volatile int count = 0;
    private static volatile long lastHeartbeatAt = 0L;

    /** 超过 10 分钟没有任何心跳才判定僵尸（比原来 8 分钟一刀切更宽容）。 */
    private static final long STALE_MS = 10L * 60_000L;

    private ChallengeGate() {
    }

    public static void onEnter() {
        count++;
        if (count == 1) {
            lastHeartbeatAt = System.currentTimeMillis();
        }
    }

    public static void onExit() {
        if (count > 0) {
            count--;
        }
        if (count == 0) {
            lastHeartbeatAt = System.currentTimeMillis();
        }
    }

    /** 活跃页面定期调用，刷新心跳（防长时间答题被误判僵尸）。 */
    public static void heartbeat() {
        if (count > 0) {
            lastHeartbeatAt = System.currentTimeMillis();
        }
    }

    /** 是否处于闯关态。 */
    public static boolean isActive() {
        if (count <= 0) {
            return false;
        }
        if (lastHeartbeatAt > 0L
                && System.currentTimeMillis() - lastHeartbeatAt > STALE_MS) {
            // 长期无心跳：onPause 丢失的僵尸标记，自愈
            forceReset();
            return false;
        }
        return true;
    }

    public static void forceReset() {
        count = 0;
        lastHeartbeatAt = 0L;
    }
}
