package com.gathin.tvlock.domain;

/**
 * 【P3-a 纯领域层】门禁状态机的决策结果（纯 Java，零 Android 依赖）。
 *
 * <p>对应 docs/73-架构重构方案.md §2.2 契约：
 * {@code GateStateMachine.evaluate(now, Ledger, Config) → Decision}。
 * 契约原文的 {@code PIN} 决策本阶段先留枚举位，不实现（PIN 放行属于
 * OverlayCoordinator/平台适配层职责，见 docs/73 §2.2）。
 *
 * <p>本枚举是「可见≠被引用」的旁支类：被两端 app 的 sourceSets 纳入编译，
 * 但生产代码默认不调用，零生产影响。
 */
public enum GateDecision {
    /** 不决策 / 放行：前置短路（未同意、未启用、暂停、熄屏、答题中、浮层显示、家长豁免）或无任一门禁到期。 */
    ALLOW,
    /** 配额弹题：{@code quotaLeftMs <= 0} 且 3 秒防抖已过且家长界面不在前台（GuardService.java:565-629）。 */
    QUIZ,
    /**
     * 配额延后：{@code quotaLeftMs <= 0} 但防抖未过或家长界面在前台。
     * 生产在配额分支内 {@code return}（GuardService.java:606-609/656），本轮不判休息；
     * 与「四门禁全清」的 {@link #ALLOW} 语义不同，必须区分，否则真切换会误落到休息分支。
     */
    QUIZ_DEFERRED,
    /** 强制休息：{@code restLeftMs == 0} 且非刚放行抑制期（GuardService.java:632-643）。 */
    REST,
    /** 滚动窗口硬锁：{@code windowExceeded} 且非家长放行中、非刚释放、家长界面不在前台（GuardService.java:546-562）。 */
    WINDOW_LOCK,
    /** 时段锁：{@code scheduleLockedNow} 且非答题中、3 秒防抖已过（GuardService.java:526-542），优先级最高。 */
    SCHEDULE_LOCK,
    /** 契约保留位：PIN 决策本阶段不实现，仅留枚举槽位。 */
    PIN
}
