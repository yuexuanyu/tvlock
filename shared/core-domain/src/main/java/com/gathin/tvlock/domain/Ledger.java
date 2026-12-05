package com.gathin.tvlock.domain;

/**
 * 【P3-a 纯领域层】门禁账本快照（纯 Java，零 Android 依赖）。
 *
 * <p>把散落在 {@code GuardState} / {@code GuardService} 里的观看、休息、挣时长、
 * 窗口桶当前值收敛为不可变快照，供 {@link GateStateMachine#evaluate} 做纯函数判定。
 * 本阶段只建模、不落盘：SharedPreferences key 逐字不变是硬约束（docs/73 §2.2），
 * 字段名刻意与现有 key 语义对齐，便于 P3-b 写序列化适配器时逐字映射。
 *
 * <p>字段与现有 K_* key 的语义对应（key 名仅作说明，本类不读写 Preferences）：
 * <ul>
 *   <li>{@code usedMs} ← K_USED_MS ("used_ms")，当日已观看毫秒</li>
 *   <li>{@code restLeftMs} ← K_REST_MS ("rest_acc_ms") + K_REST_EVERY 算出的剩余休息毫秒</li>
 *   <li>{@code quotaLeftMs} ← K_BALANCE_MS ("balance_ms", 挣时长模式) 或 K_MINUTES - K_USED_MS（固定模式）</li>
 *   <li>{@code windowExceeded} ← K_WINDOW_BUCKETS ("window_buckets") + K_WINDOW_ON/MINUTES 推算</li>
 *   <li>{@code scheduleLocked} ← K_SCHEDULE_ON / K_SCHEDULE_MODE / K_SCHEDULE_SLOTS 推算（scheduleLockedNow）</li>
 *   <li>{@code inChallenge} ← ChallengeGate.isActive()（闯关中：不弹题不计时，但休息照走）</li>
 *   <li>{@code paused} ← K_PAUSED_UNTIL ("paused_until") / GuardState.paused</li>
 *   <li>{@code needsConsent} ← ConsentSync.needsConsent（P0 未同意前置短路）</li>
 *   <li>{@code enabled} ← K_ENABLED ("enabled")</li>
 *   <li>{@code interactive} ← PowerManager.isInteractive()（亮屏即计时口径: 熄屏不计时）</li>
 *   <li>{@code overlayShowing} ← QuizOverlay/RestOverlay/WindowLockOverlay.isShowing() 任一为真</li>
 *   <li>{@code quizActivityOpen} ← QuizActivity.isOpenActive()（答题 Activity 活着，全局短路）</li>
 *   <li>{@code exempt} ← GuardState.isExempt(前台包)（家长豁免 App，全局短路）</li>
 *   <li>{@code parentVisible} ← MainActivityGate.isParentUiReallyVisible()</li>
 *   <li>{@code windowJustReleased} ← WindowLockOverlay.justReleased()（窗口锁放行抑制期，8 秒）</li>
 *   <li>{@code restJustReleased} ← RestOverlay.justReleased()（休息放行抑制期，10 秒）</li>
 *   <li>{@code lastQuizMs} ← K_LAST_QUIZ_MS ("last_quiz_ms")，3 秒防抖时间戳</li>
 *   <li>{@code windowReleaseActive} ← K_WINDOW_RELEASE_UNTIL ("window_release_until")，家长 PIN 临时放行窗口</li>
 * </ul>
 */
public final class Ledger {
    /** 当日已观看毫秒（K_USED_MS）。 */
    public final long usedMs;
    /** 距离下一次强制休息还剩多少毫秒（0 = 到期；-1 = 未开启休息，等价于不触发）。 */
    public final long restLeftMs;
    /** 剩余可用配额毫秒（挣时长模式 = balance_ms；固定模式 = watch_minutes*60000 - used_ms）。 */
    public final long quotaLeftMs;
    /** 滚动窗口观看是否超限（K_WINDOW_BUCKETS 推算）。 */
    public final boolean windowExceeded;
    /** 家长 PIN 临时放行窗口是否仍有效（K_WINDOW_RELEASE_UNTIL > now）。 */
    public final boolean windowReleaseActive;
    /** 时段控制当前是否应锁住（scheduleLockedNow）。 */
    public final boolean scheduleLocked;
    /** 闯关进行中（ChallengeGate.isActive）：不弹题、不计时，但休息照常。 */
    public final boolean inChallenge;
    /** 免打扰 / 家长界面暂停（GuardState.paused）。 */
    public final boolean paused;
    /** 未获监护人同意（ConsentSync.needsConsent）。 */
    public final boolean needsConsent;
    /** 总开关（K_ENABLED）。 */
    public final boolean enabled;
    /** 屏幕点亮（PowerManager.isInteractive），「亮屏即计时」口径。 */
    public final boolean interactive;
    /** 任一全屏答题/休息/窗口锁浮层正在显示。 */
    public final boolean overlayShowing;
    /** 答题 Activity 有活实例正在显示（QuizActivity.isOpenActive）。 */
    public final boolean quizActivityOpen;
    /** 前台是家长豁免 App（如网课），GuardState.isExempt。 */
    public final boolean exempt;
    /** 家长 UI 真的在前台（MainActivityGate.isParentUiReallyVisible）。 */
    public final boolean parentVisible;
    /** 窗口锁刚放行抑制期（WindowLockOverlay.justReleased()，8 秒）。 */
    public final boolean windowJustReleased;
    /** 休息刚放行抑制期（RestOverlay.justReleased()，10 秒）。 */
    public final boolean restJustReleased;
    /** 上次弹题时刻（K_LAST_QUIZ_MS），用于 3 秒防抖。 */
    public final long lastQuizMs;

    private Ledger(Builder b) {
        this.usedMs = b.usedMs;
        this.restLeftMs = b.restLeftMs;
        this.quotaLeftMs = b.quotaLeftMs;
        this.windowExceeded = b.windowExceeded;
        this.windowReleaseActive = b.windowReleaseActive;
        this.scheduleLocked = b.scheduleLocked;
        this.inChallenge = b.inChallenge;
        this.paused = b.paused;
        this.needsConsent = b.needsConsent;
        this.enabled = b.enabled;
        this.interactive = b.interactive;
        this.overlayShowing = b.overlayShowing;
        this.quizActivityOpen = b.quizActivityOpen;
        this.exempt = b.exempt;
        this.parentVisible = b.parentVisible;
        this.windowJustReleased = b.windowJustReleased;
        this.restJustReleased = b.restJustReleased;
        this.lastQuizMs = b.lastQuizMs;
    }

    /** 链式构造器，缺省值模拟正常可决策状态（enabled + interactive、无短路）。 */
    public static Builder builder() {
        return new Builder();
    }

    /** Ledger 构造器。 */
    public static final class Builder {
        private long usedMs;
        private long restLeftMs = -1L;
        private long quotaLeftMs = Long.MAX_VALUE;
        private boolean windowExceeded;
        private boolean windowReleaseActive;
        private boolean scheduleLocked;
        private boolean inChallenge;
        private boolean paused;
        private boolean needsConsent;
        private boolean enabled = true;
        private boolean interactive = true;
        private boolean overlayShowing;
        private boolean quizActivityOpen;
        private boolean exempt;
        private boolean parentVisible;
        private boolean windowJustReleased;
        private boolean restJustReleased;
        private long lastQuizMs;

        /** 屏幕点亮时累计使用时长（「亮屏即计时」口径，K_USED_MS 的计时依据）。 */
        public Builder screenOn(boolean v) { this.interactive = v; return this; }
        /** K_USED_MS。 */
        public Builder usedMs(long v) { this.usedMs = v; return this; }
        /** 剩余休息毫秒；0 = 到期，-1 = 未开启。 */
        public Builder restLeftMs(long v) { this.restLeftMs = v; return this; }
        /** 剩余配额毫秒；<=0 触发弹题。 */
        public Builder quotaLeftMs(long v) { this.quotaLeftMs = v; return this; }
        /** 滚动窗口超限。 */
        public Builder windowExceeded(boolean v) { this.windowExceeded = v; return this; }
        /** 家长 PIN 临时放行窗口有效。 */
        public Builder windowReleaseActive(boolean v) { this.windowReleaseActive = v; return this; }
        /** 时段锁当前应生效。 */
        public Builder scheduleLocked(boolean v) { this.scheduleLocked = v; return this; }
        /** 闯关进行中。 */
        public Builder inChallenge(boolean v) { this.inChallenge = v; return this; }
        /** 免打扰中。 */
        public Builder paused(boolean v) { this.paused = v; return this; }
        /** 未同意隐私政策。 */
        public Builder needsConsent(boolean v) { this.needsConsent = v; return this; }
        /** 总开关。 */
        public Builder enabled(boolean v) { this.enabled = v; return this; }
        /** 亮屏。 */
        public Builder interactive(boolean v) { this.interactive = v; return this; }
        /** 有浮层显示。 */
        public Builder overlayShowing(boolean v) { this.overlayShowing = v; return this; }
        /** 答题 Activity 有活实例。 */
        public Builder quizActivityOpen(boolean v) { this.quizActivityOpen = v; return this; }
        /** 前台是家长豁免 App。 */
        public Builder exempt(boolean v) { this.exempt = v; return this; }
        /** 家长 UI 前台。 */
        public Builder parentVisible(boolean v) { this.parentVisible = v; return this; }
        /** 窗口锁刚放行抑制期（WindowLockOverlay.justReleased()，8 秒）。 */
        public Builder windowJustReleased(boolean v) { this.windowJustReleased = v; return this; }
        /** 休息刚放行抑制期（RestOverlay.justReleased()，10 秒）。 */
        public Builder restJustReleased(boolean v) { this.restJustReleased = v; return this; }
        /** 上次弹题时刻。 */
        public Builder lastQuizMs(long v) { this.lastQuizMs = v; return this; }

        /** 构造不可变快照。 */
        public Ledger build() {
            return new Ledger(this);
        }
    }
}
