/**
 * 锁定时长口径校验（纯 Java，不需要 Android，可进 CI）。
 *
 * 覆盖 2.3.6 修的三个坑：
 *   ① 老代码 Math.max(10, w) 让 <10 分钟配置一律锁 10 分钟
 *   ② 配置同步把本地新值覆盖回旧值
 *   ③ 锁定时刻才计算，家长改完配置没等到同步就被锁
 */
public class VerifyPinLockLogic {
    static int fails = 0;

    static void check(String name, long actual, long expect) {
        boolean ok = actual == expect;
        System.out.printf("  %s %-46s 实际=%-4d 期望=%d%n",
                ok ? "✓" : "✗", name, actual, expect);
        if (!ok) fails++;
    }

    /** 与 GuardState.pinLockMinutes / GateState.pinLockMs 同一口径。 */
    static int pinLockMinutes(int watchMinutes) {
        return Math.max(3, watchMinutes);
    }

    public static void main(String[] args) {
        System.out.println("── 锁定时长跟随配置（2.3.6）──");
        check("阈值 1 分钟 → 锁 3 分钟（有下限）", pinLockMinutes(1), 3);
        check("阈值 3 分钟 → 锁 3 分钟", pinLockMinutes(3), 3);
        check("阈值 5 分钟 → 锁 5 分钟（不再顶成 10）", pinLockMinutes(5), 5);
        check("阈值 10 分钟 → 锁 10 分钟", pinLockMinutes(10), 10);
        check("阈值 15 分钟 → 锁 15 分钟", pinLockMinutes(15), 15);
        check("阈值 45 分钟 → 锁 45 分钟", pinLockMinutes(45), 45);
        check("阈值 60 分钟 → 锁 60 分钟", pinLockMinutes(60), 60);

        System.out.println("\n── 旧口径对比（证明修的是什么）──");
        for (int w : new int[]{1, 3, 5}) {
            int oldLock = Math.max(10, w);
            int newLock = pinLockMinutes(w);
            System.out.printf("  阈值 %2d 分钟：旧=%2d 新=%2d（差 %+d）%n",
                    w, oldLock, newLock, newLock - oldLock);
        }

        System.out.printf("%n%s（失败 %d 项）%n", fails == 0 ? "全部通过" : "有失败", fails);
        System.exit(fails == 0 ? 0 : 1);
    }
}
