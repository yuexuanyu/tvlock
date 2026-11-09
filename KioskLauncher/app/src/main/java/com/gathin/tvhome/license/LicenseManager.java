package com.gathin.tvhome.license;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * LicenseManager —— 试用 / 激活授权的单一事实来源。完全独立于任何 Service：
 * 所有状态都能仅凭 SharedPreferences("license") + 当前时间算出来，不依赖闸门心跳是否在跑。
 *
 * 语义要点（对面 GateService / QuizActivity 只读 gateEnabled()）：
 *   TRIAL          试用中，剩余 > 15 天
 *   TRIAL_EXPIRING 试用中，剩余 1..15 天（开始温和提醒）
 *   EXPIRED        试用到期或已过期且未激活 —— gateEnabled() == false（停止答题管控，但电视照常可用）
 *   LICENSED       已激活（永久或未到期）
 *
 * 防作弊：
 *   - first_seen_ms 有冗余备份 first_seen_ms_bak，两者不一致取更早的那个（防止只改一份）。
 *   - 系统时间回拨：当前时间比上次记录早超过 1 天 → 视为作弊，按「上次记录的最大时间」算，天数不后退。
 *
 * prefs 用独立的 "license" 文件，不碰 GateState 的 "gate"/"gate_cfg"。
 */
public final class LicenseManager {

    public enum State {TRIAL, TRIAL_EXPIRING, EXPIRED, LICENSED}

    /** 激活结果：ok + 中文原因。 */
    public static final class ActivateResult {
        public final boolean ok;
        public final String reason;

        ActivateResult(boolean ok, String reason) {
            this.ok = ok;
            this.reason = reason;
        }
    }

    private static final String PREFS = "license";
    private static final String K_FIRST = "first_seen_ms";
    private static final String K_FIRST_BAK = "first_seen_ms_bak";
    private static final String K_LAST = "last_seen_ms";
    private static final String K_CODE = "license_code";
    private static final String K_UNTIL = "licensed_until_epoch_day";
    private static final String K_ACTIVATED = "activated_at_ms";
    private static final String K_DISMISS_DAY = "banner_dismissed_day";

    /**
     * 2.1.0：<b>授权整体下线</b>。
     *
     * <p>为什么下线：产品的真实交付方式是「上门装 / 远程装」，装完人就在现场，
     * 卡一个 30 天试用再让家长扫码付费，本质上是给自己找麻烦——现场装机的师傅
     * 一句「这个要另外付费」就把信任打掉了，而真正的付费意愿在「我不在家也想看着孩子」。
     * 所以授权从「卡功能」改成「卖服务」（远程看护，见 docs/24）。
     *
     * <p>这里保留整条授权链路（类、prefs、广播命令）只为两件事：
     * <ol>
     *   <li>回滚：万一远程服务不成立，把本常量改回 false 就恢复 1.x 的试用+激活逻辑；</li>
     *   <li>老设备：已经用激活码激活过的机器，prefs 里的码原样留着，不影响任何东西。</li>
     * </ol>
     * <b>不要</b>顺手把 LicenseCrypto / LicenseV2 / LicenseActivity 删掉——它们是回滚路径。
     */
    public static final boolean DISABLED = true;

    /** 试用天数。 */
    public static final int TRIAL_DAYS = 30;
    /** 剩余天数 ≤ 这个值就开始提醒。 */
    public static final int REMIND_FROM_DAYS = 15;

    private static final long DAY_MS = 86_400_000L;
    /** 上次活动时间最多每隔这么久落盘一次，避免闸门心跳每 tick 都写 prefs。 */
    private static final long LAST_TOUCH_THROTTLE_MS = 60_000L;

    /**
     * 2.0.0：16 位老码在「新激活」通道的受理截止日（含）。
     *
     * <p>为什么要有这条线：老码是对称 HMAC，密钥编译在 APK 里（{@code LicenseCrypto.SECRET}），
     * 反编译就能无限发码——只要新激活还认老码，v2 的非对称性就形同虚设。
     * 但已经用老码激活过的存量客户不能受影响，所以规则是：
     * <ul>
     *   <li><b>新激活</b>：只认 {@code TV2.} 码；老码仅在「这台设备在本日之前就已经在用」时受理
     *       （用 {@code first_seen_ms} 判断，即试用期起算日）。</li>
     *   <li><b>已存的老码</b>（{@link #verifyStored}）：永久有效，不受这条线影响。</li>
     * </ul>
     * 这样新装的机器拿老码激活会被拒，而老客户换机/重装只要机器码不变就能继续用。
     * 截止日定在 2027-01-01，给存量消化留足时间。
     */
    private static final long LEGACY_CUTOFF_EPOCH_DAY =
            java.time.LocalDate.of(2027, 1, 1).toEpochDay();

    private static volatile LicenseManager instance;

    private final Context app;
    private final SharedPreferences prefs;

    // 机器码与验签结果的进程内缓存（验签对永久码是 1 次 HMAC，对有期限码是窗口搜索，缓存避免重复算）。
    private volatile String cachedMachineCode;
    private volatile String cachedCode;
    private volatile long cachedToday = Long.MIN_VALUE;
    private volatile LicenseCrypto.Verify cachedVerify;

    private LicenseManager(Context ctx) {
        this.app = ctx.getApplicationContext();
        this.prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        touch();
    }

    public static LicenseManager get(Context ctx) {
        LicenseManager m = instance;
        if (m == null) {
            synchronized (LicenseManager.class) {
                m = instance;
                if (m == null) {
                    m = new LicenseManager(ctx);
                    instance = m;
                }
            }
        }
        m.touch();
        return m;
    }

    // ────────────────────────── 对外 API ──────────────────────────

    public State state() {
        long today = nowForDays() / DAY_MS;
        LicenseCrypto.Verify v = verifyStored(today);
        if (v != null && v.kind == LicenseCrypto.Verify.Kind.OK) {
            return State.LICENSED;
        }
        // 没激活 / 激活码过期 → 回到试用剩余天数决定状态
        int left = rawDaysLeft();
        if (left <= 0) {
            return State.EXPIRED;
        }
        if (left <= REMIND_FROM_DAYS) {
            return State.TRIAL_EXPIRING;
        }
        return State.TRIAL;
    }

    /** 剩余试用天数；已激活返回 Integer.MAX_VALUE；到期返回 0。 */
    public int daysLeft() {
        if (state() == State.LICENSED) {
            return Integer.MAX_VALUE;
        }
        int left = rawDaysLeft();
        return left < 0 ? 0 : left;
    }

    /** 闸门是否还该工作：只有 EXPIRED 才 false。GateService / QuizActivity 据此决定是否参与管控。 */
    public boolean gateEnabled() {
        if (DISABLED) {
            return true;   // 2.1.0：授权下线，管控永远开
        }
        return state() != State.EXPIRED;
    }

    /** 是否需要在首页显示提醒横幅（试用将尽 / 已到期且今天没关掉）。 */
    public boolean shouldShowReminder() {
        if (DISABLED) {
            return false;  // 2.1.0：不再有「试用将尽」横幅
        }
        State s = state();
        if (s == State.LICENSED || s == State.TRIAL) {
            return false;
        }
        if (s == State.EXPIRED && prefs.getLong(K_DISMISS_DAY, Long.MIN_VALUE) == nowForDays() / DAY_MS) {
            return false; // 已到期提示今天被关掉了
        }
        return true;
    }

    /** 横幅文案（试用将尽 / 已到期两种）。 */
    public String reminderText() {
        if (state() == State.EXPIRED) {
            return "试用已到期，答题管控已停止（电视本身照常可用）· 在「家长设置」里激活，激活码 99 元永久";
        }
        int d = daysLeft();
        return "试用还剩 " + d + " 天，到期后答题管控会停止（电视本身照常可用）· 激活码 99 元永久";
    }

    /** 关闭「已到期」提示：当天不再显示，明天若仍未激活会再出现。 */
    public void dismissReminderToday() {
        prefs.edit().putLong(K_DISMISS_DAY, nowForDays() / DAY_MS).apply();
    }

    /** 本机机器码 "A1B2-C3D4-E5F6"。 */
    public String machineCode() {
        String m = cachedMachineCode;
        if (m == null) {
            m = MachineCode.of(app);
            cachedMachineCode = m;
        }
        return m;
    }

    /** 已激活的有效期（epochDay）；0 = 永久；未激活返回 -1。 */
    public long licensedUntilEpochDay() {
        LicenseCrypto.Verify v = verifyStored(todayEpochDay());
        if (v != null && v.kind == LicenseCrypto.Verify.Kind.OK) {
            return v.untilEpochDay;
        }
        return -1L;
    }

    /** 供家长设置页 / 激活页显示的一行状态文案。 */
    public String statusText() {
        State s = state();
        switch (s) {
            case LICENSED: {
                long until = licensedUntilEpochDay();
                return until == 0L ? "已激活，永久有效" : ("已激活，有效期至 " + dateOf(until));
            }
            case EXPIRED:
                return "试用已到期（答题管控已停止）";
            default:
                return "试用中，剩余 " + daysLeft() + " 天";
        }
    }

    /**
     * 激活。区分三类失败：格式不对 / 机器码不匹配 / 有效期已过。
     */
    public ActivateResult activate(String code) {
        long today = todayEpochDay();
        if (!LicenseV2.looksV2(code) && !legacyActivationAllowed(today)) {
            return new ActivateResult(false,
                    "这版只接受新版激活码（以 TV2. 开头）。把机器码报给售后，让他在电脑上远程激活。");
        }
        LicenseCrypto.Verify v = verifyAny(code, today);
        switch (v.kind) {
            case OK: {
                // 2.0.0：v2 码原样存（它自带签名，存原文才能重新验签）；老码存 16 位紧凑形式。
                String compact = LicenseV2.looksV2(code)
                        ? code.replaceAll("[\\s\\u00A0]", "")
                        : LicenseCrypto.normalize(code);
                prefs.edit()
                        .putString(K_CODE, compact)
                        .putLong(K_UNTIL, v.untilEpochDay)
                        .putLong(K_ACTIVATED, System.currentTimeMillis())
                        .remove(K_DISMISS_DAY)
                        .apply();
                invalidateCache();
                String msg = v.untilEpochDay == 0L
                        ? "激活成功，永久有效"
                        : ("激活成功，有效期至 " + dateOf(v.untilEpochDay));
                return new ActivateResult(true, msg);
            }
            case EXPIRED:
                return new ActivateResult(false,
                        "有效期已过：这个激活码已于 " + dateOf(v.untilEpochDay) + " 到期");
            case BAD_MACHINE:
                return new ActivateResult(false,
                        "机器码不匹配：这个激活码不是给这台电视的，请核对机器码是否抄错");
            case BAD_FORMAT:
            default:
                if (LicenseV2.looksV2(code)) {
                    // v2 码的具体原因（签名失败 / 内容不完整）比一句通用提示有用得多
                    LicenseV2.Result r = LicenseV2.verify(code, machineCode(), today);
                    return new ActivateResult(false, r.reason);
                }
                return new ActivateResult(false,
                        "格式不对：激活码应是 4 组 4 位字母数字，形如 XXXX-XXXX-XXXX-XXXX");
        }
    }

    // ────────────────────────── 内部 ──────────────────────────

    /**
     * 新激活通道是否还受理 16 位老码：只有「这台设备在截止日之前就已经在用」才受理。
     * 判据用 first_seen（试用起算日），而不是当前时间——新装的机器 first_seen 就是今天。
     */
    private boolean legacyActivationAllowed(long todayEpochDay) {
        if (todayEpochDay > LEGACY_CUTOFF_EPOCH_DAY) {
            return false;
        }
        long first = firstSeenMs();
        if (first <= 0L) {
            return false;
        }
        return first / DAY_MS <= LEGACY_CUTOFF_EPOCH_DAY;
    }

    /**
     * 2.0.0：验码统一入口。带 {@code TV2.} 前缀走非对称验签（{@link LicenseV2}），
     * 否则回落 1.x 的 16 位对称码（{@link LicenseCrypto}）——存量码必须继续能用。
     */
    private LicenseCrypto.Verify verifyAny(String code, long today) {
        if (LicenseV2.looksV2(code)) {
            LicenseV2.Result r = LicenseV2.verify(code, machineCode(), today);
            switch (r.kind) {
                case OK:
                    return new LicenseCrypto.Verify(LicenseCrypto.Verify.Kind.OK, r.expiryDay);
                case EXPIRED:
                    return new LicenseCrypto.Verify(LicenseCrypto.Verify.Kind.EXPIRED, r.expiryDay);
                case BAD_MACHINE:
                    return new LicenseCrypto.Verify(LicenseCrypto.Verify.Kind.BAD_MACHINE, -1L);
                case BAD_FORMAT:
                default:
                    return new LicenseCrypto.Verify(LicenseCrypto.Verify.Kind.BAD_FORMAT, -1L);
            }
        }
        return LicenseCrypto.verify(machineCode(), code, today);
    }

    /**
     * 2.0.0：授权有效期判断改走可信时间。
     *
     * <p>为什么必须改：{@link #nowForDays()} 的防回拨只是「不许往回退」，家长把电视时间
     * 往前调到 2050 年就能让有限期授权瞬间过期、往后调就能让过期授权复活。
     * 联网校过时之后 {@link com.gathin.tvhome.TrustedClock#now()} 不再受系统时间影响，
     * 有效期判断才真的成立。没校过时它内部就是退回系统时间，行为与 1.x 一致。
     */
    private long todayEpochDay() {
        long t = com.gathin.tvhome.TrustedClock.now();
        if (t <= 0L) {
            t = nowForDays();
        }
        return t / DAY_MS;
    }

    private LicenseCrypto.Verify verifyStored(long today) {
        String code = prefs.getString(K_CODE, "");
        if (code == null || code.isEmpty()) {
            return null;
        }
        LicenseCrypto.Verify v = cachedVerify;
        if (v != null && today == cachedToday && code.equals(cachedCode)) {
            return v;
        }
        v = verifyAny(code, today);
        cachedCode = code;
        cachedToday = today;
        cachedVerify = v;
        return v;
    }

    private void invalidateCache() {
        cachedVerify = null;
        cachedCode = null;
        cachedToday = Long.MIN_VALUE;
    }

    /** 已用试用天数从 first_seen 起算（floor）。 */
    private int rawDaysLeft() {
        long first = firstSeenMs();
        if (first <= 0L) {
            return TRIAL_DAYS;
        }
        long now = nowForDays();
        long used = (now - first) / DAY_MS;
        if (used < 0L) {
            used = 0L;
        }
        long left = TRIAL_DAYS - used;
        if (left > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) left;
    }

    private long firstSeenMs() {
        long a = prefs.getLong(K_FIRST, 0L);
        long b = prefs.getLong(K_FIRST_BAK, 0L);
        if (a <= 0L) {
            return b;
        }
        if (b <= 0L) {
            return a;
        }
        return Math.min(a, b); // 两值不一致取更早的那个（更保守）
    }

    /**
     * 用于算天数的「现在」：检测到时钟回拨超过 1 天时，冻结在上次记录的最大时间。
     *
     * <p>2.0.0：时间源换成 {@link com.gathin.tvhome.TrustedClock#now()}。联网校过时之后
     * 它由 {@code elapsedRealtime} 推算、不再受系统时间摆布，试用期才算得住；
     * 没校过时它内部就是 {@code System.currentTimeMillis()}，与 1.x 完全一致。
     */
    private long nowForDays() {
        long now = com.gathin.tvhome.TrustedClock.now();
        long last = prefs.getLong(K_LAST, 0L);
        if (last > 0L && now < last - DAY_MS) {
            return last; // 回拨作弊：不许往回退
        }
        return now;
    }

    /** 首次启动落盘 first_seen（含冗余备份），并节流更新 last_seen。 */
    private void touch() {
        long now = System.currentTimeMillis();
        long first = prefs.getLong(K_FIRST, 0L);
        long bak = prefs.getLong(K_FIRST_BAK, 0L);
        if (first <= 0L && bak <= 0L) {
            prefs.edit()
                    .putLong(K_FIRST, now)
                    .putLong(K_FIRST_BAK, now)
                    .putLong(K_LAST, now)
                    .apply();
            return;
        }
        long eff = (first <= 0L) ? bak : (bak <= 0L ? first : Math.min(first, bak));
        long last = prefs.getLong(K_LAST, 0L);
        SharedPreferences.Editor e = null;
        if (first != eff) {
            e = (e == null) ? prefs.edit() : e;
            e.putLong(K_FIRST, eff);
        }
        if (bak != eff) {
            e = (e == null) ? prefs.edit() : e;
            e.putLong(K_FIRST_BAK, eff);
        }
        if (now > last + LAST_TOUCH_THROTTLE_MS) {
            e = (e == null) ? prefs.edit() : e;
            e.putLong(K_LAST, now);
        }
        if (e != null) {
            e.apply();
        }
    }

    /** epochDay → yyyy-MM-dd（java.time 在 minSdk 26 可用）。 */
    private static String dateOf(long epochDay) {
        try {
            return java.time.LocalDate.ofEpochDay(epochDay).toString();
        } catch (RuntimeException bad) {
            return String.valueOf(epochDay);
        }
    }
}
