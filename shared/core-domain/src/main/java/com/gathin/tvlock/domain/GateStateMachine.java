package com.gathin.tvlock.domain;

/**
 * 【P3-a 纯领域层】门禁状态机（纯 Java，零 Android 依赖）。
 *
 * <p>契约：{@code evaluate(now, Ledger, GateConfig) → GateDecision}
 * （docs/73-架构重构方案.md §2.2）。本类是纯函数：只读入参、不读 SharedPreferences /
 * Context / 系统时钟以外的任何平台状态、无副作用、不落盘。
 *
 * <p>判定逐条对齐 {@code GuardService.onTick()} L269–646（见 docs/recon/P3-侦察.md §2）：
 * <ol>
 *   <li>前置短路（L326/330/381/398/420/424-425/433-434）：未同意、总开关关、免打扰、
 *       熄屏、答题 Activity 活着、任一浮层显示、家长豁免 App → 不决策（ALLOW），也不计时。</li>
 *   <li>① 时段锁（L531-532）：{@code scheduleLocked && !inChallenge && now-lastQuizMs>3000L}
 *       → {@link GateDecision#SCHEDULE_LOCK}；优先级最高。</li>
 *   <li>② 窗口锁（L546-563）：{@code windowExceeded && !inChallenge && !windowJustReleased &&
 *       !parentVisible && !windowReleaseActive} → {@link GateDecision#WINDOW_LOCK}。</li>
 *   <li>③ 配额弹题（L565-629）：{@code quotaLeftMs<=0 && !inChallenge} → 防抖/家长前台
 *       通过则 {@link GateDecision#QUIZ}，否则 {@link GateDecision#QUIZ_DEFERRED}；
 *       **无论是否弹出，本分支都结束判定，休息不再进入**（L629 的 return）。
 *       QUIZ_DEFERRED 与「四门禁全清」的 ALLOW 语义不同，刻意区分。</li>
 *   <li>④ 休息（L632-643）：{@code restLeftMs==0 && !restJustReleased} → {@link GateDecision#REST}；
 *       {@code inChallenge} 不阻断休息（L389 注释「休息照走」）。</li>
 * </ol>
 *
 * <p><b>「亮屏即计时」Rule</b>：由 {@link #isTimingActive(Ledger)} 表达——屏幕点亮
 * （interactive）、且未被前置短路、且不在闯关中，观看时长才累计；熄屏/暂停/浮层/豁免
 * 一律不计时（GuardService.java:398/424-425/511）。本阶段只保留规则谓词，计时落盘由
 * P3-b 的平台适配层负责。
 *
 * <p>本类是「可见≠被引用」的旁支类：两端 app 的 sourceSets 会把它纳入编译，
 * 但生产代码默认不调用，零生产影响。
 */
public final class GateStateMachine {

    /** Rule 标识：计时口径「亮屏即计时」（docs/73 §2.2）。 */
    public static final String RULE_SCREEN_ON_COUNTS = "亮屏即计时";

    private GateStateMachine() {
        // 纯静态领域类，禁止实例化。
    }

    /**
     * 门禁决策主入口（纯函数）。
     *
     * @param now    当前墙钟毫秒（用于 3 秒防抖）
     * @param ledger 账本快照（本轮所有当前值）
     * @param config 配置快照（防抖阈值等）
     * @return 本轮决策；无门禁到期或被前置短路时为 {@link GateDecision#ALLOW}
     */
    public static GateDecision evaluate(long now, Ledger ledger, GateConfig config) {
        // ---- 前置短路（GuardService.java:326/330/381/398/420/424-425/433-434）----
        if (shortCircuited(ledger)) {
            return GateDecision.ALLOW;
        }

        // 两条 3 秒防抖都读 K_LAST_QUIZ_MS（GuardService.java:532/566）。
        final boolean quizDebouncePassed = now - ledger.lastQuizMs > config.quizDebounceMs;
        final boolean scheduleDebouncePassed = now - ledger.lastQuizMs > config.scheduleDebounceMs;

        // ---- ① 时段锁（GuardService.java:531-542）----
        // 防抖未过时继续往下判窗口（源码 L531 的 if 不成立即落入 L546）。
        if (ledger.scheduleLocked && !ledger.inChallenge && scheduleDebouncePassed) {
            return GateDecision.SCHEDULE_LOCK;
        }

        // ---- ② 窗口锁（GuardService.java:546-563）----
        // windowReleaseActive 对应 L547 的提前 hide；windowJustReleased/parentVisible 对应 L551-552。
        if (ledger.windowExceeded && !ledger.inChallenge
                && !ledger.windowJustReleased && !ledger.parentVisible
                && !ledger.windowReleaseActive) {
            return GateDecision.WINDOW_LOCK;
        }

        // ---- ③ 配额弹题（GuardService.java:565-629）----
        // 注意：本分支在源码 L629 无条件 return，因此即使防抖未过/家长前台延后，
        // 休息（④）也不会在本轮被判定——这是与「fall-through」分支最大的区别。
        if (ledger.quotaLeftMs <= 0L && !ledger.inChallenge) {
            if (quizDebouncePassed && !ledger.parentVisible) {
                return GateDecision.QUIZ;
            }
            // 配额分支消费了本 tick 但延后：生产 L629 无条件 return，休息不再判定。
            // 必须与「四门禁全清」的 ALLOW 区分，否则真切换会误落到休息分支。
            return GateDecision.QUIZ_DEFERRED;
        }

        // ---- ④ 休息（GuardService.java:632-645）----
        // restLeftMs == 0 表示到期；-1 表示未开启休息，等价不触发。
        if (ledger.restLeftMs == 0L && !ledger.restJustReleased) {
            return GateDecision.REST;
        }

        return GateDecision.ALLOW;
    }

    /**
     * 「亮屏即计时」Rule 谓词：当前是否处于应当累计观看时长的状态。
     *
     * <p>对应 GuardService.java:398（熄屏 return）、381（暂停 return）、
     * 420（答题页 return）、424-425（浮层 return）、433-434（豁免 return）、
     * 511（闯关/补账不累计）。供 P3-b 适配层直接复用，与 {@link #evaluate} 共用同一短路定义。
     */
    public static boolean isTimingActive(Ledger ledger) {
        return !shortCircuited(ledger) && !ledger.inChallenge;
    }

    private static boolean shortCircuited(Ledger ledger) {
        return ledger.needsConsent
                || !ledger.enabled
                || ledger.paused
                || !ledger.interactive
                || ledger.quizActivityOpen
                || ledger.overlayShowing
                || ledger.exempt;
    }
}
