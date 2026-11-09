package com.gathin.tvhome;

/**
 * g32 纯逻辑 JVM 验证（不依赖 Android / Gradle / 网络）。
 *
 * 编译运行（在仓库根目录）：
 *   mkdir -p /tmp/g32verify
 *   javac -d /tmp/g32verify \
 *     KioskLauncher/app/src/main/java/com/gathin/tvhome/WatchClock.java \
 *     tools/VerifyGateLogic.java
 *   java -cp /tmp/g32verify com.gathin.tvhome.VerifyGateLogic
 *
 * 直接复用工程里的 WatchClock.java，验证「单一时钟源」下的计时幂等与重启不重复计费。
 */
public final class VerifyGateLogic {

    private static int checks = 0;

    private VerifyGateLogic() {
    }

    public static void main(String[] args) {
        // 1) 单调推进：一次 tick 只结算一次增量。
        WatchClock c = new WatchClock();
        c.startWatching(1_000L, 100_000L);
        check(c.tick(6_000L, 105_000L) == 5_000L, "首次 tick 应结算 5000ms");
        check(c.accumulatedMs == 5_000L, "累计应为 5000ms");
        check(c.tick(6_000L, 105_000L) == 0L, "同一时刻重复 tick 不得重复计费");
        check(c.accumulatedMs == 5_000L, "重复 tick 后累计不变");

        // 2) 单调时钟归零（真重启）：不补断电空隙、不倒扣。
        long before = c.accumulatedMs;
        check(c.tick(0L, 200_000L) == 0L, "elapsed 归零时本次不计费");
        check(c.accumulatedMs == before, "elapsed 归零时累计不能被清零");

        // 3) 单调时钟跳太远：墙钟兜底且最多补 5 分钟。
        WatchClock far = new WatchClock();
        far.startWatching(1_000L, 100_000L);
        long credited = far.tick(1_000L + WatchClock.MAX_TRUSTED_ELAPSED_STEP_MS + 1L,
                100_000L + 24L * 3600_000L);
        check(credited == WatchClock.MAX_WALL_FALLBACK_STEP_MS,
                "墙钟兜底必须夹在 5 分钟内，实际=" + credited);

        // 4) 到期判定与放行清零。
        WatchClock due = new WatchClock();
        due.startWatching(0L, 0L);
        due.tick(10L * 60_000L, 10L * 60_000L);
        check(due.isDue(10), "累计满 10 分钟应到期");
        due.reset(10L * 60_000L, 10L * 60_000L);
        check(!due.isDue(10), "release() 后必须重新起算");
        check(due.accumulatedMs == 0L, "release() 后累计必须清零");

        // 5) 回到桌面结算后不再继续计费。
        WatchClock paused = new WatchClock();
        paused.startWatching(0L, 0L);
        paused.stopWatching(3_000L, 3_000L);
        check(paused.accumulatedMs == 3_000L, "stopWatching 应把最后一段结算掉");
        check(paused.tick(9_000L, 9_000L) == 0L, "已停表后 tick 不再计费");

        System.out.println("JVM 逻辑验证通过，共 " + checks + " 项断言");
    }

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            throw new AssertionError("验证失败：" + what);
        }
        System.out.println("  [OK] " + what);
    }
}
