package com.gathin.tvlock.guard;

import android.util.Log;

import com.gathin.tvlock.domain.GateConfig;
import com.gathin.tvlock.domain.GateDecision;
import com.gathin.tvlock.domain.GateStateMachine;
import com.gathin.tvlock.domain.Ledger;

/**
 * 【P3-b 灰度双跑】门禁状态机并行验证器。
 *
 * <p>生产逻辑（{@code GuardService.onTick()}）照常运行、行为零改；本类在决策点用同一时刻的
 * 状态快照喂 {@link GateStateMachine} 旁算一遍，把「领域判定」与「现行逻辑实际决策」
 * 做比较，只在分歧时打一条 {@code Log.w}。目标是积累真机证据，验证 P3-a 领域类与
 * 七年演进的生产逻辑逐条对齐，为将来 P3-c 真正切换铺路。
 *
 * <p><b>零生产影响约定</b>：本类不弹浮层、不写 SharedPreferences、不启动 Activity、
 * 不 throw。任何异常都在这里吞掉——它只是观察者。
 */
public final class GateDualRun {

    private static final String TAG = "GateDualRun";

    /** 灰度总开关：编译期常量，改成 false 即彻底关闭双跑（连快照都不读）。 */
    public static final boolean ENABLED = true;

    private GateDecision domain = GateDecision.ALLOW;
    private GateDecision actual = GateDecision.ALLOW;
    private Ledger ledger;
    /** 本轮已记过决策（capture 时清零）；保证一 tick 只记一次，允许在各出口安全调用。 */
    private boolean noted;

    /** 观察器自检计数：让模拟器/真机验证能区分「跑过且一致」与「压根没跑」。 */
    private long ticks;
    private long mismatches;
    private static final long SUMMARY_EVERY = 12;

    /**
     * 【P3-c 权威决策】把当前门禁状态快照下来，由领域状态机算出本轮决策。
     *
     * <p>从 P3-b 的「旁算观察者」升级为「唯一决策源」：本方法**无条件**计算并返回决策，
     * 不受 {@link #ENABLED} 门控（ENABLED 只控制日志对比，绝不能影响生产判定）。
     * 等价性由 6144 组合穷举对拍 + 30 golden 向量 + 双跑 0 分歧共同保证。
     *
     * <p>能走到决策段，说明前置短路都已放过（GuardService onTick L326-438），
     * 故这些字段恒为放行态。放行抑制是两个独立信号：窗口锁 8 秒 / 休息 10 秒，
     * 领域层已拆成两字段逐一映射。
     */
    public GateDecision decide(long now, boolean parentVisible,
                               boolean windowJustReleased, boolean restJustReleased,
                               boolean inChallenge, boolean scheduleLocked,
                               boolean windowExceeded, boolean windowReleaseActive,
                               long quotaLeftMs, long restLeftMs, long lastQuizMs) {
        noted = false;
        try {
            ledger = Ledger.builder()
                    .needsConsent(false)
                    .enabled(true)
                    .paused(false)
                    .interactive(true)
                    .overlayShowing(false)
                    .quizActivityOpen(false)
                    .exempt(false)
                    .parentVisible(parentVisible)
                    .windowJustReleased(windowJustReleased)
                    .restJustReleased(restJustReleased)
                    .inChallenge(inChallenge)
                    .scheduleLocked(scheduleLocked)
                    .windowExceeded(windowExceeded)
                    .windowReleaseActive(windowReleaseActive)
                    .quotaLeftMs(quotaLeftMs)
                    .restLeftMs(restLeftMs)
                    .lastQuizMs(lastQuizMs)
                    .build();
            GateConfig config = GateConfig.builder().build();
            domain = GateStateMachine.evaluate(now, ledger, config);
            actual = GateDecision.ALLOW;
        } catch (Throwable ignored) {
            // 决策绝不让异常冒到生产 tick：异常时保守放行（与前置短路一致的语义）。
            domain = GateDecision.ALLOW;
            actual = GateDecision.ALLOW;
        }
        return domain;
    }

    /** P3-b 兼容别名：旧调用点若仍在，等价于 decide（结果一致）。 */
    public void capture(long now, boolean parentVisible,
                        boolean windowJustReleased, boolean restJustReleased,
                        boolean inChallenge, boolean scheduleLocked,
                        boolean windowExceeded, boolean windowReleaseActive,
                        long quotaLeftMs, long restLeftMs, long lastQuizMs) {
        decide(now, parentVisible, windowJustReleased, restJustReleased, inChallenge,
                scheduleLocked, windowExceeded, windowReleaseActive,
                quotaLeftMs, restLeftMs, lastQuizMs);
    }

    /** 生产逻辑实际做了某个决策时标记。 */
    public void mark(GateDecision decision) {
        actual = decision;
    }

    /** 一个决策出口一步到位：标记生产决策 + 与领域判定比较。 */
    public void note(GateDecision decision) {
        if (!ENABLED || noted) {
            return;
        }
        noted = true;
        mark(decision);
        compare();
    }

    /** 本轮决策结束时调用：每 60 tick 打一条自检汇总，分歧即时打日志。 */
    public void compare() {
        try {
            ticks++;
            boolean disagree = domain != actual;
            if (disagree) {
                mismatches++;
                Log.w(TAG, "分歧! 领域=" + domain + " 生产=" + actual
                        + " | " + describe(ledger));
            }
            if (ticks % SUMMARY_EVERY == 0) {
                Log.i(TAG, "自检 ticks=" + ticks + " mismatches=" + mismatches
                        + " 领域=" + domain + " 生产=" + actual);
            }
        } catch (Throwable ignored) {
            // 观察者绝不影响生产。
        }
    }

    private static String describe(Ledger l) {
        if (l == null) {
            return "ledger=null";
        }
        return "parent=" + l.parentVisible
                + " wJustRel=" + l.windowJustReleased
                + " rJustRel=" + l.restJustReleased
                + " challenge=" + l.inChallenge
                + " schedule=" + l.scheduleLocked
                + " window=" + l.windowExceeded + "/" + l.windowReleaseActive
                + " quota=" + l.quotaLeftMs
                + " rest=" + l.restLeftMs
                + " lastQuiz=" + l.lastQuizMs;
    }
}
