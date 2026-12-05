package com.gathin.tvlock.domain;

/**
 * 【P3-c 前置证据】GateStateMachine vs 生产 onTick 判据的穷举对拍测试（纯 JDK，无 Android）。
 *
 * <p>背景：P3-b 真机双跑只能覆盖实际发生的状态（如 ALLOW），无法证明时段锁/窗口锁/
 * 配额/休息等分支与领域状态机一致；而在模拟器里真实构造这些状态会锁住设备、风险高。
 * 本测试把 {@code GuardService.onTick()} L526–675 的**决策判据逐条转录**为
 * {@link #productionOracle(long, Ledger)}（只读入参、复刻原始 if/return 顺序，
 * 不含任何 UI/计时副作用），然后在关键状态字段的笛卡尔积上与
 * {@link GateStateMachine#evaluate} 批量比对，要求全空间零分歧。
 *
 * <p>这不是"换个实现自证"：oracle 严格照抄 onTick 的分支结构与优先级（包括
 * 「配额分支无条件 return、休息不再进入」L629 这个最容易搞错的语义），
 * 因此任何一侧的语义漂移都会在此暴露。它是 P3-c 真切换的决策性证据。
 *
 * <p>运行（仓库根目录）：
 * <pre>
 *   javac -d /tmp/p3c-classes \
 *     shared/core-domain/src/main/java/com/gathin/tvlock/domain/*.java \
 *     shared/core-domain/src/test/java/com/gathin/tvlock/domain/GateParityTest.java
 *   java -cp /tmp/p3c-classes com.gathin.tvlock.domain.GateParityTest
 * </pre>
 */
public final class GateParityTest {

    private GateParityTest() {
    }

    /**
     * 生产 onTick 决策判据的逐条转录（GuardService.java L526–675）。
     * 只复刻"决定返回哪个 GateDecision"的逻辑，不含弹浮层/计时/markQuiz 等副作用。
     */
    static GateDecision productionOracle(long now, Ledger l) {
        final long debounce = 3000L;
        final boolean quizDebounce = now - l.lastQuizMs > debounce;

        // ① 时段锁（L550-561）：scheduleLocked && !inChallenge && 防抖已过。
        //    注意 capture 的法 masquerade：生产在 L535 也用 scheduleLockedNow 同值。
        if (l.scheduleLocked && !l.inChallenge && quizDebounce) {
            return GateDecision.SCHEDULE_LOCK;
        }

        // ② 窗口锁（L566-583）：windowLock 已在 windowExceeded() 内排除 windowReleaseActive；
        //    生产分支独立检查 !WindowLockOverlay.justReleased() && !parentVisible（L570-571）。
        //    注意：生产用的是 WindowLockOverlay 的 8 秒抑制期，与 RestOverlay 的 10 秒抑制期
        //    是**两个独立信号**（旧领域类错误地合并为一个 justReleased）。
        //    oracle 的 windowExceeded 传入值按 GuardState.windowExceeded() 语义——
        //    即调用方需保证 windowReleaseActive⇒windowExceeded=false（测试枚举时遵守此不变量）。
        boolean windowLock = l.windowExceeded && !l.windowReleaseActive;
        if (windowLock && !l.inChallenge && !l.windowJustReleased && !l.parentVisible) {
            return GateDecision.WINDOW_LOCK;
        }

        // ③ 配额弹题（L586-655）：quotaLeftMs<=0 && !inChallenge。
        //    L629 无条件 return——即使防抖未过/家长前台延后，休息也不在本轮判定。
        if (l.quotaLeftMs <= 0L && !l.inChallenge) {
            if (quizDebounce && !l.parentVisible) {
                return GateDecision.QUIZ;
            }
            // L629 无条件 return：本轮延后，且休息不再判定。与四门禁全清的 ALLOW 区分。
            return GateDecision.QUIZ_DEFERRED;
        }

        // ④ 休息（L659-672）：restLeftMs==0 && !RestOverlay.justReleased()（10 秒独立抑制期）；
        //    inChallenge 不阻断。
        if (l.restLeftMs == 0L && !l.restJustReleased) {
            return GateDecision.REST;
        }

        return GateDecision.ALLOW;
    }

    public static void main(String[] args) {
        GateConfig cfg = GateConfig.builder().build();
        final long now = 1_000_000L;
        // 观察器 capture 的前置短路字段恒为"正常可决策"（能进决策段说明已被 onTick 放过），
        // 故对拍只枚举决策相关字段。
        boolean[] bools = {false, true};
        long[] quotaVals = {-1L, 0L, 1L, Long.MAX_VALUE};
        long[] restVals = {-1L, 0L, 1L};
        long[] lastQuizVals = {now - 3001L, now - 3000L, now - 2999L, now - 5000L};

        int cases = 0;
        int mismatches = 0;
        // 决策相关 8 个布尔：scheduleLocked, inChallenge, windowExceeded, windowReleaseActive,
        // windowJustReleased, restJustReleased, parentVisible, （quota/rest/lastQuiz 用数组枚举）。
        // 两个 justReleased 独立枚举，专门覆盖"休息刚放行但窗口仍超限"这类曾经被合并字段
        // 掩盖的真实场景（生产锁窗口、旧领域模型判不锁）。
        for (boolean sched : bools)
            for (boolean chal : bools)
                for (boolean wex : bools)
                    for (boolean wrel : bools)
                        for (boolean wJust : bools)
                            for (boolean rJust : bools)
                                for (boolean parent : bools)
                                    for (long quota : quotaVals)
                                        for (long rest : restVals)
                                            for (long lastQuiz : lastQuizVals) {
                                                // 不变量：GuardState.windowExceeded() 保证
                                                // windowReleaseActive ⇒ 返回 false。
                                                boolean win = wex && !wrel;
                                                Ledger l = Ledger.builder()
                                                        .scheduleLocked(sched)
                                                        .inChallenge(chal)
                                                        .windowExceeded(win)
                                                        .windowReleaseActive(wrel)
                                                        .windowJustReleased(wJust)
                                                        .restJustReleased(rJust)
                                                        .parentVisible(parent)
                                                        .quotaLeftMs(quota)
                                                        .restLeftMs(rest)
                                                        .lastQuizMs(lastQuiz)
                                                        .build();
                                                GateDecision domain = GateStateMachine.evaluate(now, l, cfg);
                                                GateDecision prod = productionOracle(now, l);
                                                cases++;
                                                if (domain != prod) {
                                                    mismatches++;
                                                    if (mismatches <= 20) {
                                                        System.out.println("MISMATCH sched=" + sched + " chal=" + chal
                                                                + " win=" + win + " wrel=" + wrel
                                                                + " wJust=" + wJust + " rJust=" + rJust
                                                                + " parent=" + parent + " quota=" + quota + " rest=" + rest
                                                                + " lastQuiz=" + lastQuiz
                                                                + " → domain=" + domain + " prod=" + prod);
                                                    }
                                                }
                                            }

        System.out.println("穷举对数: " + cases + " 组合, 分歧: " + mismatches);
        if (mismatches != 0) {
            throw new AssertionError("P3-c 阻断：领域状态机与生产判据存在 " + mismatches + " 处分歧");
        }
        System.out.println("PARITY-OK " + cases + "/" + cases + " 零分歧 ✅");
    }
}
