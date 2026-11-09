package com.gathin.tvhome;

/**
 * WatchClock —— 观看时长计时内核（纯逻辑，不依赖 Android，可在桌面 JVM 上单测）。
 *
 * 要解决的问题：
 *   1. 累计观看时长不能被"断电重启"清零（家长最在意的硬要求）。
 *   2. 电视真断电时，App 是被瞬间杀掉的，最后一段没结算的时长必然丢失——
 *      设计目标不是"一秒不丢"，而是"丢得有限、且绝不重复计费"。
 *   3. elapsedRealtime 在开机后归零，System.currentTimeMillis 会被 NTP 校时跳变，
 *      两者必须交叉校验，任何一路不可信时走保守分支。
 *
 * 状态机：
 *   watching=false  停在桌面，不计时
 *   watching=true   离开桌面（进了视频 App / HDMI 输入源 / 投屏），计时中
 *
 * 计费规则（每次 tick 只推进一次，幂等）：
 *   delta = nowElapsed - settleElapsed          （单调时钟差，首选）
 *   delta 不可信时（归零、倒退、超过 12 小时）退回墙钟差，并夹在 [0, 5 分钟]
 *   开机后第一次 tick 一定走保守分支：不补断电期间的空隙，只保住已累计的值。
 */
public final class WatchClock {

    /** 单调时钟一次最多可信推进：12 小时。超过说明不是连续观看。 */
    public static final long MAX_TRUSTED_ELAPSED_STEP_MS = 12L * 60 * 60 * 1000;

    /** 墙钟兜底时一次最多补的时长：5 分钟。防止把"电视关了一晚上"算成观看。 */
    public static final long MAX_WALL_FALLBACK_STEP_MS = 5L * 60 * 1000;

    /** 已确认累计的观看毫秒（唯一需要跨重启保住的东西）。 */
    public long accumulatedMs;

    /** 上次结算时的 elapsedRealtime（毫秒）。 */
    public long settleElapsedMs;

    /** 上次结算时的 System.currentTimeMillis（毫秒），仅用于兜底与判断时钟归零。 */
    public long settleWallMs;

    /** 是否处于"离开桌面"的计时状态。 */
    public boolean watching;

    /** 本次开机是否已经做过"重启后第一次结算"，防止开机瞬间把关机空隙算进来。 */
    public boolean bootSettled;

    public WatchClock() {
    }

    public WatchClock(long accumulatedMs, long settleElapsedMs, long settleWallMs,
                      boolean watching, boolean bootSettled) {
        this.accumulatedMs = Math.max(0L, accumulatedMs);
        this.settleElapsedMs = settleElapsedMs;
        this.settleWallMs = settleWallMs;
        this.watching = watching;
        this.bootSettled = bootSettled;
    }

    /** 离开桌面，开始计时。 */
    public void startWatching(long elapsedMs, long wallMs) {
        settleElapsedMs = elapsedMs;
        settleWallMs = wallMs;
        watching = true;
    }

    /** 回到桌面，暂停计时并把最后一段结算掉。 */
    public void stopWatching(long elapsedMs, long wallMs) {
        tick(elapsedMs, wallMs);
        watching = false;
    }

    /** 答对题目 / 家长 PIN 放行：清零累计值并重新起算。 */
    public void reset(long elapsedMs, long wallMs) {
        accumulatedMs = 0L;
        settleElapsedMs = elapsedMs;
        settleWallMs = wallMs;
        bootSettled = true;
    }

    /**
     * 推进一次计时。
     *
     * @param elapsedMs 当前 SystemClock.elapsedRealtime()
     * @param wallMs    当前 System.currentTimeMillis()
     * @return 本次新增计费的毫秒数（0 表示这次没有可信增量）
     */
    public long tick(long elapsedMs, long wallMs) {
        long credited = 0L;

        if (watching) {
            long byElapsed = elapsedMs - settleElapsedMs;
            if (byElapsed >= 0L && byElapsed <= MAX_TRUSTED_ELAPSED_STEP_MS) {
                credited = byElapsed;
            } else if (byElapsed < 0L) {
                // 单调时钟归零 = 中途真的重启过。绝不补断电期间的空隙。
                credited = 0L;
            } else {
                // 单调时钟跳得太远（异常），用墙钟兜底，并夹到最多 5 分钟
                long byWall = wallMs - settleWallMs;
                credited = clamp(byWall, 0L, MAX_WALL_FALLBACK_STEP_MS);
            }
            accumulatedMs += credited;
        }

        settleElapsedMs = elapsedMs;
        settleWallMs = wallMs;
        bootSettled = true;
        return credited;
    }

    /** 墙钟被 NTP 大幅校正时调用：只重置基准，不计费。 */
    public void rebaseOnClockJump(long elapsedMs, long wallMs) {
        settleElapsedMs = elapsedMs;
        settleWallMs = wallMs;
    }

    /** 距下一次触发还剩多少毫秒；已到期返回 0。 */
    public long remainingMs(int limitMinutes) {
        long limitMs = (long) limitMinutes * 60_000L;
        long left = limitMs - accumulatedMs;
        return left > 0L ? left : 0L;
    }

    public boolean isDue(int limitMinutes) {
        return accumulatedMs >= (long) limitMinutes * 60_000L;
    }

    /** 已观看分钟数（向下取整），给 UI 显示用。 */
    public int watchedMinutes() {
        return (int) (accumulatedMs / 60_000L);
    }

    private static long clamp(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
