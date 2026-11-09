package com.gathin.tvhome;

/**
 * g36 休息计时语义的纯逻辑 JVM 验证（不依赖 Android / Gradle / 网络）。
 *
 * <p>编译运行（在仓库根目录）：
 * <pre>
 *   mkdir -p /tmp/g36verify
 *   javac -d /tmp/g36verify \
 *     KioskLauncher/app/src/main/java/com/gathin/tvhome/WatchClock.java \
 *     tools/VerifyRestLogic.java
 *   java -cp /tmp/g36verify com.gathin.tvhome.VerifyRestLogic
 * </pre>
 *
 * <p><b>诚实声明这个脚本能证什么、不能证什么。</b>
 * {@code GateState} 直接 import android.*，在桌面 JVM 上构造不出来，所以这里把
 * {@code onForeground() / release() / releaseRest() / selfHealRestPending()} 这几条
 * **判定分支**原样复刻成一个 RestModel，计时内核复用工程里真正的 {@link WatchClock}。
 * 也就是说：断言验证的是「分支条件 + 计时器语义」这个模型，而不是 Android 里的那个类实例。
 * 模型与 {@code GateState} 的行号对应关系写在每个方法上，改代码时请同步改这里。
 */
public final class VerifyRestLogic {

    private static int checks = 0;

    private VerifyRestLogic() {
    }

    /**
     * 复刻 GateState 的休息相关分支。
     *
     * <p>对应关系（GateState.java，g36 改动后）：
     * <ul>
     *   <li>{@link #onHome} ← {@code onForeground()} 的 {@code if (atHome)} 分支</li>
     *   <li>{@link #release} ← {@code release()}（答题放行）</li>
     *   <li>{@link #releaseRest} ← {@code releaseRest()}（休息做完 / 家长放行）</li>
     *   <li>{@link #clearAcrossBoot} ← {@code clearRestAcrossBoot()}（上一次开机留下的欠账）</li>
     *   <li>{@link #selfHeal} ← {@code selfHealRestPending()}</li>
     * </ul>
     */
    private static final class RestModel {
        final WatchClock restClock = new WatchClock();
        int restEveryMinutes = 30;
        int restMinutes = 5;
        boolean restPending;
        /** RestActivity.blocking：休息页正在屏上。 */
        boolean blocking;

        boolean restDue() {
            return restEveryMinutes > 0 && restMinutes > 0 && restClock.isDue(restEveryMinutes);
        }

        void startWatching(long elapsed, long wall) {
            restClock.startWatching(elapsed, wall);
        }

        /** 心跳里的一分钟观看（GateService.tick → tickAndCheckDue → restClock.tick）。 */
        void watchMinute(long elapsed, long wall) {
            restClock.tick(elapsed, wall);
        }

        /** GateState.onForeground(atHome = true)。 */
        void onHome(long elapsed, long wall) {
            if (restClock.watching) {
                restClock.stopWatching(elapsed, wall);
            }
            if (!blocking) {
                if (restClock.accumulatedMs > 0L || restPending) {
                    restClock.reset(elapsed, wall);
                    restPending = false;
                }
            }
        }

        /** GateState.clearRestAcrossBoot()：settleElapsedMs 比本次开机读数大 ⇒ 上一次开机留下的。 */
        boolean clearAcrossBoot(long bootNow) {
            if (restClock.settleElapsedMs > bootNow + 60_000L) {
                restClock.reset(bootNow, 1_000_000L);
                restPending = false;
                return true;
            }
            return false;
        }

        /** GateState.release()：答题放行。 */
        void release(long elapsed, long wall) {
            restClock.reset(elapsed, wall);
        }

        /** GateState.releaseRest()：休息完成或家长放行。 */
        void releaseRest(long elapsed, long wall) {
            restClock.reset(elapsed, wall);
            restPending = false;
        }

        /** GateState.selfHealRestPending()。 */
        void selfHeal() {
            if (restPending && !restClock.isDue(restEveryMinutes)) {
                restPending = false;
            }
        }

        long accumulatedMs() {
            return restClock.accumulatedMs;
        }
    }

    public static void main(String[] args) {
        // ---------- ① 连续看 30 分钟 → 休息到期 ----------
        RestModel m = new RestModel();
        m.startWatching(0L, 0L);
        long e = 0L;
        long w = 0L;
        for (int i = 0; i < 30; i++) {
            e += 60_000L;
            w += 60_000L;
            m.watchMinute(e, w);
        }
        check(m.restDue(), "① 连续看 30 分钟应到期，实际 accumulated=" + m.accumulatedMs());

        // ---------- ② 回桌面一次 → 不再到期（本次修复的核心断言） ----------
        m.onHome(e, w);
        check(!m.restDue(), "② 回桌面后不得再到期，实际 accumulated=" + m.accumulatedMs());
        check(m.accumulatedMs() == 0L, "② 回桌面必须把休息计时清零，实际=" + m.accumulatedMs());

        // ---------- ③ 回桌面后再看 30 分钟 → 再次到期（不能一次重置就永久失效） ----------
        m.startWatching(e, w);
        for (int i = 0; i < 30; i++) {
            e += 60_000L;
            w += 60_000L;
            m.watchMinute(e, w);
        }
        check(m.restDue(), "③ 重置后再看 30 分钟应再次到期，实际 accumulated=" + m.accumulatedMs());

        // ---------- ④ release()（答题放行）后不得再到期 ----------
        m.release(e, w);
        check(!m.restDue(), "④ 答题放行后不得再到期，实际 accumulated=" + m.accumulatedMs());

        // ---------- ⑤ 旧脏标志自愈：restPending=true 但计时没到 → 清掉 ----------
        RestModel stale = new RestModel();
        stale.startWatching(0L, 0L);
        stale.watchMinute(10 * 60_000L, 10 * 60_000L);   // 只看了 10 分钟（< 30）
        stale.restPending = true;                        // 老版本留下的脏标志
        stale.selfHeal();
        check(!stale.restPending,
                "⑤ 计时不足却挂着 restPending，必须被自愈清掉，实际 pending=" + stale.restPending);

        // ---------- ⑤' 反向对照：自愈只处理「没到期」的脏标志，别越权动到期的 ----------
        RestModel owed = new RestModel();
        owed.startWatching(0L, 0L);
        owed.watchMinute(30 * 60_000L, 30 * 60_000L);    // 满 30 分钟
        owed.restPending = true;
        owed.selfHeal();
        check(owed.restPending,
                "⑤' 已到期的欠账不该由 selfHeal 处理（交给跨重启清理 / 回桌面两条路径），实际 pending="
                        + owed.restPending);

        // ---------- ⑥ 休息页正在屏上时，onForeground 收到自己的包名不能清零 ----------
        // 这是 g36 最容易翻车的一条：休息页就是我们自己的 App，它一露面 atHome 就为真。
        // 若不加 !blocking 守卫，休息页会把自己的计时清零 → GateService 的兜底补弹当场失效。
        RestModel onScreen = new RestModel();
        onScreen.startWatching(0L, 0L);
        onScreen.watchMinute(30 * 60_000L, 30 * 60_000L);
        onScreen.blocking = true;
        onScreen.restPending = true;
        onScreen.onHome(30 * 60_000L, 30 * 60_000L);
        check(onScreen.restDue(),
                "⑥ 休息页在屏上时计时不得被清零，实际 accumulated=" + onScreen.accumulatedMs());
        check(onScreen.restPending, "⑥ 休息页在屏上时 restPending 不得被清掉");

        // ---------- ⑦ 欠着一次休息时回桌面，也必须清零（否则重启后一进视频就休息） ----------
        // 判据曾经是反的（「有欠账就不许清」），那会把用户主诉永久化：
        // 欠账落盘 → 关机 → 开机后 pending 仍真、累计仍 ≥ 阈值 → 一进视频立刻弹休息。
        RestModel owedHome = new RestModel();
        owedHome.startWatching(0L, 0L);
        owedHome.watchMinute(30 * 60_000L, 30 * 60_000L);
        owedHome.restPending = true;                     // 上一轮没坐完，onPause 挂的账
        owedHome.blocking = false;
        owedHome.onHome(30 * 60_000L, 30 * 60_000L);
        check(owedHome.accumulatedMs() == 0L,
                "⑦ 有欠账时回桌面也必须把计时清零，实际 accumulated=" + owedHome.accumulatedMs());
        check(!owedHome.restPending,
                "⑦ 有欠账时回桌面也必须把 pending 清掉，实际 pending=" + owedHome.restPending);

        // ---------- ⑧ 休息做完 / 家长放行 → 清零且清账 ----------
        RestModel done = new RestModel();
        done.startWatching(0L, 0L);
        done.watchMinute(30 * 60_000L, 30 * 60_000L);
        done.restPending = true;
        done.releaseRest(30 * 60_000L, 30 * 60_000L);
        check(!done.restDue() && !done.restPending,
                "⑧ releaseRest 后应既不到期也无欠账，实际 accumulated=" + done.accumulatedMs()
                        + " pending=" + done.restPending);

        // ---------- ⑨ 跨重启的陈旧值：开机后前台直接是视频 App 也不能弹休息 ----------
        RestModel rebooted = new RestModel();
        rebooted.restClock.accumulatedMs = 30 * 60_000L;  // 上次开机累计满 30 分钟（持久化）
        rebooted.restClock.settleElapsedMs = 5_000_000L;  // 上次开机落盘时的 elapsedRealtime
        rebooted.restClock.watching = false;
        rebooted.restPending = true;                      // 上次没坐完
        long bootNow = 60_000L;                           // 本次开机只过了 1 分钟
        boolean healed = rebooted.clearAcrossBoot(bootNow);
        check(healed, "⑨ 跨重启陈旧值必须被识别（settle=5000000 > bootNow+60000）");
        check(rebooted.accumulatedMs() == 0L,
                "⑨ 跨重启清理后累计必须为 0，实际=" + rebooted.accumulatedMs());
        check(!rebooted.restPending, "⑨ 跨重启清理后 pending 必须为 false");
        check(!rebooted.restDue(), "⑨ 跨重启清理后不得再到期");

        // ---------- ⑨' 反向对照：同一次开机内的正常数据不得被误清 ----------
        RestModel sameBoot = new RestModel();
        sameBoot.restClock.accumulatedMs = 10 * 60_000L;
        sameBoot.restClock.settleElapsedMs = 3_600_000L;  // 本次开机已运行 1 小时
        boolean wronglyHealed = sameBoot.clearAcrossBoot(3_600_000L);
        check(!wronglyHealed, "⑨' 同一开机的数据不得被判成陈旧值");
        check(sameBoot.accumulatedMs() == 10 * 60_000L,
                "⑨' 误判会导致观众白看一小时，累计必须保留，实际=" + sameBoot.accumulatedMs());

        System.out.println("g36 休息逻辑验证通过，共 " + checks + " 项断言");
    }

    private static void check(boolean ok, String what) {
        checks++;
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + what);
        if (!ok) {
            throw new AssertionError("断言失败：" + what);
        }
    }
}
