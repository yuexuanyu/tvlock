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
    /** 最近一次 count 归零的时刻（退出宽限期起点）。 */
    private static volatile long lastExitAt = 0L;

    /** 超过 10 分钟没有任何心跳才判定僵尸（比原来 8 分钟一刀切更宽容）。 */
    private static final long STALE_MS = 10L * 60_000L;

    /**
     * 退出宽限期（3.9.17）：页面切换/软键盘重建时，生命周期顺序是
     * A.onPause → B.onResume，中间 onExit 先把 count 减到 0、onResume 才加回 1。
     * 这个空窗虽然短，但 GuardService 的 tick 每 5 秒一次，落在空窗里就会误判
     * "不在闯关" → 弹答题锁 + 累计观看时长（真机症状：拼写题弹软键盘后弹题）。
     * 归零后这段时间内仍视为闯关态，覆盖空窗；孩子真正退出闯关后最多多豁免几秒。
     */
    private static final long EXIT_GRACE_MS = 3000L;

    private ChallengeGate() {
    }

    public static void onEnter() {
        count++;
        if (count == 1) {
            lastHeartbeatAt = System.currentTimeMillis();
        }
        lastExitAt = 0L;   // 重新进入：撤销宽限期
    }

    public static void onExit() {
        if (count > 0) {
            count--;
        }
        if (count == 0) {
            lastHeartbeatAt = System.currentTimeMillis();
            lastExitAt = System.currentTimeMillis();   // 归零：开启宽限期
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
            // 退出宽限期：count 刚归零、且没有重新进入，仍按闯关态处理，
            // 覆盖 A.onPause → B.onResume 的切换空窗 / 软键盘重建空窗。
            boolean inGrace = lastExitAt > 0L
                    && System.currentTimeMillis() - lastExitAt < EXIT_GRACE_MS;
            if (inGrace) {
                android.util.Log.i("GateDiag",
                        "ChallengeGate 退出宽限期命中，仍按闯关态（防切换空窗弹题）");
            }
            return inGrace;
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
        lastExitAt = 0L;
    }
}
