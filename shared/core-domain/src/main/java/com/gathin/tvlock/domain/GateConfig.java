package com.gathin.tvlock.domain;

/**
 * 【P3-a 纯领域层】门禁配置快照（纯 Java，零 Android 依赖）。
 *
 * <p>{@link GateStateMachine} 只依赖本类提供的阈值，不读 SharedPreferences、
 * 不读 Context；P3-b 写平台适配层时按现有 K_* key 逐字映射填入即可。
 *
 * <p>阈值来源（与生产代码逐字一致，docs/73 §2.2 契约「计时口径亮屏即计时保留为一条 Rule」）：
 * <ul>
 *   <li>{@code QUIZ_DEBOUNCE_MS = 3000L} ← GuardService.java:531/566 的 {@code now - lastQuizMs > 3000L}</li>
 *   <li>{@code SCHEDULE_DEBOUNCE_MS = 3000L} ← GuardService.java:531 时段锁防抖（同一常量）</li>
 *   <li>{@code WATCH_MINUTES} ← K_MINUTES ("watch_minutes")</li>
 *   <li>{@code REST_EVERY_MINUTES} ← K_REST_EVERY ("rest_every_minutes")</li>
 *   <li>{@code REST_MINUTES} ← K_REST_MINUTES ("rest_minutes")</li>
 *   <li>{@code EARN_MODE} ← K_EARN_MODE ("earn_mode")</li>
 *   <li>{@code WINDOW_ENABLED} ← K_WINDOW_ON ("window_limit_on")</li>
 *   <li>{@code WINDOW_LIMIT_MINUTES} ← K_WINDOW_MINUTES ("window_minutes")</li>
 *   <li>{@code SCHEDULE_ENABLED} ← K_SCHEDULE_ON ("schedule_on")；模式/时段由 Ledger.scheduleLocked 预计算</li>
 * </ul>
 */
public final class GateConfig {
    /** 弹题防抖毫秒（GuardService.java:566）。 */
    public final long quizDebounceMs;
    /** 时段锁防抖毫秒（GuardService.java:531）。 */
    public final long scheduleDebounceMs;

    /** 每日观看额度分钟（K_MINUTES）。 */
    public final int watchMinutes;
    /** 每隔多少分钟休息一次（K_REST_EVERY_MINUTES，<=0 表示关闭休息）。 */
    public final int restEveryMinutes;
    /** 每次休息时长分钟（K_REST_MINUTES）。 */
    public final int restMinutes;
    /** 挣时长模式（K_EARN_MODE）。 */
    public final boolean earnMode;
    /** 滚动窗口限制开启（K_WINDOW_ON）。 */
    public final boolean windowEnabled;
    /** 滚动窗口内观看上限分钟（K_WINDOW_MINUTES）。 */
    public final int windowLimitMinutes;
    /** 时段控制开启（K_SCHEDULE_ON）。 */
    public final boolean scheduleEnabled;

    private GateConfig(Builder b) {
        this.quizDebounceMs = b.quizDebounceMs;
        this.scheduleDebounceMs = b.scheduleDebounceMs;
        this.watchMinutes = b.watchMinutes;
        this.restEveryMinutes = b.restEveryMinutes;
        this.restMinutes = b.restMinutes;
        this.earnMode = b.earnMode;
        this.windowEnabled = b.windowEnabled;
        this.windowLimitMinutes = b.windowLimitMinutes;
        this.scheduleEnabled = b.scheduleEnabled;
    }

    /** 缺省配置：3000L 双防抖、30 分钟观看、每 45 分钟休息 10 分钟。 */
    public static Builder builder() {
        return new Builder();
    }

    /** GateConfig 构造器。 */
    public static final class Builder {
        private long quizDebounceMs = 3000L;
        private long scheduleDebounceMs = 3000L;
        private int watchMinutes = 30;
        private int restEveryMinutes = 45;
        private int restMinutes = 10;
        private boolean earnMode;
        private boolean windowEnabled;
        private int windowLimitMinutes = 30;
        private boolean scheduleEnabled;

        /** 弹题防抖毫秒。 */
        public Builder quizDebounceMs(long v) { this.quizDebounceMs = v; return this; }
        /** 时段锁防抖毫秒。 */
        public Builder scheduleDebounceMs(long v) { this.scheduleDebounceMs = v; return this; }
        /** 每日观看额度分钟。 */
        public Builder watchMinutes(int v) { this.watchMinutes = v; return this; }
        /** 休息间隔分钟（<=0 关闭）。 */
        public Builder restEveryMinutes(int v) { this.restEveryMinutes = v; return this; }
        /** 休息时长分钟。 */
        public Builder restMinutes(int v) { this.restMinutes = v; return this; }
        /** 挣时长模式。 */
        public Builder earnMode(boolean v) { this.earnMode = v; return this; }
        /** 滚动窗口开关。 */
        public Builder windowEnabled(boolean v) { this.windowEnabled = v; return this; }
        /** 窗口上限分钟。 */
        public Builder windowLimitMinutes(int v) { this.windowLimitMinutes = v; return this; }
        /** 时段控制开关。 */
        public Builder scheduleEnabled(boolean v) { this.scheduleEnabled = v; return this; }

        /** 构造不可变快照。 */
        public GateConfig build() {
            return new GateConfig(this);
        }
    }
}
