package com.gathin.tvhome;

/**
 * WatchClock 的桌面单测（不需要安卓、不需要电视，用工作区里的 JDK 直接跑）。
 * 重点验三件事：断电重启不清零、不重复计费、墙钟跳变不吞掉异常时长。
 */
public class WatchClockTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  -> " + detail);
        }
    }

    private static final long MIN = 60_000L;

    public static void main(String[] args) {
        System.out.println("WatchClock 单测");

        // 1) 连续观看 10 分钟，每分钟结算一次
        WatchClock c = new WatchClock();
        c.startWatching(0L, 1_000_000L);
        for (int m = 1; m <= 10; m++) {
            c.tick(m * MIN, 1_000_000L + m * MIN);
        }
        check("连续 10 分钟累计到 600000ms", c.accumulatedMs == 10 * MIN, "实际 " + c.accumulatedMs);
        check("10 分钟阈值到期", c.isDue(10), "accumulated=" + c.accumulatedMs);
        check("剩余为 0", c.remainingMs(10) == 0L, "remaining=" + c.remainingMs(10));

        // 2) 断电重启：elapsedRealtime 归零，墙钟跳了 40 分钟（电视是关着的）
        //    期望：累计值保住、不补断电空隙、继续从新基准计时
        long beforeReboot = c.accumulatedMs;
        c.tick(2_000L, 1_000_000L + 10 * MIN + 40 * MIN);      // 开机后第一次 tick
        check("断电重启后累计值不清零", c.accumulatedMs == beforeReboot,
                "期望 " + beforeReboot + " 实际 " + c.accumulatedMs);
        c.tick(2_000L + 3 * MIN, 1_000_000L + 53 * MIN);       // 重启后又看 3 分钟
        check("重启后新观看正常计费", c.accumulatedMs == beforeReboot + 3 * MIN,
                "实际 " + c.accumulatedMs);
        check("断电那 40 分钟没有被算成观看", c.accumulatedMs < 14 * MIN,
                "实际 " + c.accumulatedMs);

        // 3) 回桌面暂停：再 tick 不应增长
        WatchClock p = new WatchClock();
        p.startWatching(0L, 5_000_000L);
        p.tick(5 * MIN, 5_000_000L + 5 * MIN);
        p.stopWatching(6 * MIN, 5_000_000L + 6 * MIN);
        long atStop = p.accumulatedMs;
        p.tick(20 * MIN, 5_000_000L + 20 * MIN);
        p.tick(60 * MIN, 5_000_000L + 60 * MIN);
        check("停在桌面时不计时", p.accumulatedMs == atStop,
                "期望 " + atStop + " 实际 " + p.accumulatedMs);
        check("暂停后正好 6 分钟到期", p.isDue(6), "accumulated=" + p.accumulatedMs);
        check("暂停后不会继续涨到 7 分钟", !p.isDue(7), "accumulated=" + p.accumulatedMs);

        // 4) 墙钟被 NTP 大幅前跳（单调时钟正常）：应只按单调时钟计费
        WatchClock n = new WatchClock();
        n.startWatching(0L, 100_000L);
        n.tick(1 * MIN, 100_000L + 10 * HOUR());   // 墙钟跳了 10 小时，单调只走了 1 分钟
        check("墙钟跳变不影响计费（按单调时钟）", n.accumulatedMs == 1 * MIN,
                "实际 " + n.accumulatedMs);

        // 5) 单调时钟异常巨跳（>12 小时）：退回墙钟兜底并夹到 5 分钟
        WatchClock j = new WatchClock();
        j.startWatching(0L, 200_000L);
        j.tick(20 * HOUR(), 200_000L + 90 * MIN);   // elapsed 跳 20 小时，墙钟跳 90 分钟
        check("异常巨跳被夹到 5 分钟上限", j.accumulatedMs == 5 * MIN,
                "实际 " + j.accumulatedMs);

        // 6) 答对清零
        WatchClock r = new WatchClock();
        r.startWatching(0L, 0L);
        r.tick(10 * MIN, 10 * MIN);
        r.reset(11 * MIN, 11 * MIN);
        check("答对后累计清零", r.accumulatedMs == 0L, "实际 " + r.accumulatedMs);
        check("清零后重新起算", r.remainingMs(10) == 10 * MIN, "remaining=" + r.remainingMs(10));

        // 7) 幂等：同一时刻重复 tick 不重复计费
        WatchClock d = new WatchClock();
        d.startWatching(0L, 0L);
        d.tick(3 * MIN, 3 * MIN);
        long once = d.accumulatedMs;
        d.tick(3 * MIN, 3 * MIN);
        d.tick(3 * MIN, 3 * MIN);
        check("重复 tick 幂等", d.accumulatedMs == once, "实际 " + d.accumulatedMs);

        System.out.println("结果: " + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static long HOUR() {
        return 60 * MIN;
    }
}
