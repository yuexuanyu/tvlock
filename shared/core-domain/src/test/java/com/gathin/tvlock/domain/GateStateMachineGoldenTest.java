package com.gathin.tvlock.domain;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 【P3-a】GateStateMachine golden-vector 测试（纯 JDK，无 JUnit）。
 *
 * <p>数据文件：{@code shared/core-domain/src/test/resources/gate_vectors.csv}。
 * 每行一条向量，格式为 23 列逗号分隔（详见 CSV 头注释），末列是期望的
 * {@link GateDecision}。运行方式（从仓库根目录）：
 * <pre>
 *   javac -d /tmp/p3a-classes \
 *     shared/core-domain/src/main/java/com/gathin/tvlock/domain/*.java \
 *     shared/core-domain/src/test/java/com/gathin/tvlock/domain/GateStateMachineGoldenTest.java
 *   java -cp /tmp/p3a-classes com.gathin.tvlock.domain.GateStateMachineGoldenTest \
 *     shared/core-domain/src/test/resources/gate_vectors.csv
 * </pre>
 * 不传参数时默认读取上面的相对路径。全部向量通过打印 {@code PASS n/n} 并以 EXIT=0 结束；
 * 任一不符抛 {@link AssertionError}（EXIT≠0），并打印该向量完整输入与期望/实际值。
 */
public final class GateStateMachineGoldenTest {

    /** 默认 CSV 路径（相对仓库根目录）。 */
    private static final String DEFAULT_CSV =
            "shared/core-domain/src/test/resources/gate_vectors.csv";

    /** 内部向量记录。 */
    static final class Vector {
        final String id;
        final long now;
        final Ledger ledger;
        final GateConfig config;
        final GateDecision expected;
        final String comment;

        Vector(String id, long now, Ledger ledger, GateConfig config,
               GateDecision expected, String comment) {
            this.id = id;
            this.now = now;
            this.ledger = ledger;
            this.config = config;
            this.expected = expected;
            this.comment = comment;
        }
    }

    private GateStateMachineGoldenTest() {
    }

    /** main：加载 CSV → 逐条断言 → 打印 PASS n/n。 */
    public static void main(String[] args) throws Exception {
        String csvPath = args.length > 0 ? args[0] : DEFAULT_CSV;
        List<Vector> vectors = load(csvPath);
        int passed = 0;
        for (Vector v : vectors) {
            GateDecision actual = GateStateMachine.evaluate(v.now, v.ledger, v.config);
            if (actual != v.expected) {
                throw new AssertionError("FAIL " + v.id + " (" + v.comment + "): expected="
                        + v.expected + " but actual=" + actual + " | now=" + v.now
                        + " ledger=" + describe(v.ledger) + " config=" + describe(v.config));
            }
            System.out.println("PASS " + v.id + "  " + v.comment + "  → " + actual);
            passed++;
        }
        System.out.println("PASS " + passed + "/" + vectors.size() + " golden vectors");
        if (vectors.size() < 15) {
            throw new AssertionError("need at least 15 vectors, got " + vectors.size());
        }
    }

    private static String describe(Ledger l) {
        return "{used=" + l.usedMs + ",rest=" + l.restLeftMs + ",quota=" + l.quotaLeftMs
                + ",winExc=" + l.windowExceeded + ",winRel=" + l.windowReleaseActive
                + ",sched=" + l.scheduleLocked + ",chal=" + l.inChallenge
                + ",paused=" + l.paused + ",consent=" + l.needsConsent
                + ",enabled=" + l.enabled + ",interactive=" + l.interactive
                + ",overlay=" + l.overlayShowing + ",quizAct=" + l.quizActivityOpen
                + ",exempt=" + l.exempt + ",parent=" + l.parentVisible
                + ",wJustRel=" + l.windowJustReleased + ",rJustRel=" + l.restJustReleased
                + ",lastQuiz=" + l.lastQuizMs + "}";
    }

    private static String describe(GateConfig c) {
        return "{quizDeb=" + c.quizDebounceMs + ",schedDeb=" + c.scheduleDebounceMs
                + ",watchMin=" + c.watchMinutes + ",restEvery=" + c.restEveryMinutes
                + ",restMin=" + c.restMinutes + ",earn=" + c.earnMode
                + ",winOn=" + c.windowEnabled + ",winMin=" + c.windowLimitMinutes
                + ",schedOn=" + c.scheduleEnabled + "}";
    }

    private static List<Vector> load(String csvPath) throws Exception {
        List<Vector> out = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(csvPath), StandardCharsets.UTF_8))) {
            String line;
            int lineNo = 0;
            while ((line = br.readLine()) != null) {
                lineNo++;
                if (line.trim().isEmpty() || line.trim().startsWith("#")) {
                    continue;
                }
                String[] f = line.split(",", -1);
                if (f.length != 24) {
                    throw new AssertionError("CSV line " + lineNo + " has " + f.length
                            + " fields, expected 24: " + line);
                }
                // id,now,used,rest,quota,winExc,winRel,sched,chal,paused,consent,enabled,
                // interactive,overlay,quizAct,exempt,parent,winJustRel,restJustRel,lastQuiz,qDeb,sDeb,
                // expected,comment
                long now = Long.parseLong(f[1].trim());
                Ledger ledger = Ledger.builder()
                        .usedMs(parseLong(f[2]))
                        .restLeftMs(parseLong(f[3]))
                        .quotaLeftMs(parseLong(f[4]))
                        .windowExceeded(bool(f[5]))
                        .windowReleaseActive(bool(f[6]))
                        .scheduleLocked(bool(f[7]))
                        .inChallenge(bool(f[8]))
                        .paused(bool(f[9]))
                        .needsConsent(bool(f[10]))
                        .enabled(bool(f[11]))
                        .interactive(bool(f[12]))
                        .overlayShowing(bool(f[13]))
                        .quizActivityOpen(bool(f[14]))
                        .exempt(bool(f[15]))
                        .parentVisible(bool(f[16]))
                        .windowJustReleased(bool(f[17]))
                        .restJustReleased(bool(f[18]))
                        .lastQuizMs(parseLong(f[19]))
                        .build();
                GateConfig config = GateConfig.builder()
                        .quizDebounceMs(parseLong(f[20]))
                        .scheduleDebounceMs(parseLong(f[21]))
                        .build();
                GateDecision expected = GateDecision.valueOf(f[22].trim());
                out.add(new Vector(f[0].trim(), now, ledger, config, expected, f[23].trim()));
            }
        }
        return out;
    }

    private static long parseLong(String s) {
        String t = s.trim();
        return "MAX".equals(t) ? Long.MAX_VALUE : Long.parseLong(t);
    }

    private static boolean bool(String s) {
        String t = s.trim();
        if ("T".equals(t)) {
            return true;
        }
        if ("F".equals(t)) {
            return false;
        }
        throw new AssertionError("invalid boolean in CSV: " + s);
    }
}
