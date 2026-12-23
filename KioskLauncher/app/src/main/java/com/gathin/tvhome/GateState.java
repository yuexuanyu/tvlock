package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.Charset;

/**
 * GateState —— 答题闸门的唯一状态入口。
 *
 * 为什么挂在 HomeKeyService（无障碍服务）而不是 MainActivity：
 *   Android 10 之后后台应用不能启动 Activity；MainActivity 一切到别的 App 就不可靠。
 *   无障碍服务有豁免，而且这个进程被系统保活，Handler 在电视看片期间照样跑。
 *
 * 配置来源：SharedPreferences("gate_cfg") + 可选的 files/gate.json 覆盖层。
 * 状态持久化：SharedPreferences("gate") + commit()，断电重启不丢累计时长。
 *
 * g32 放行规则（与实现、UI、文档统一）：**答对 questions_per_round 道题才放行**。
 * 答错不计数、追加同知识点的题，直到答够。pass_percent 是历史保留字段，
 * 不参与判定（旧注释/设计文档写「答对比例达 pass_percent」属于文档漂移）。
 */
public final class GateState {

    private static final String PREFS = "gate";
    private static final String KEY_ACCUM = "accumulated_ms";
    private static final String KEY_ELAPSED = "settle_elapsed_ms";
    private static final String KEY_WALL = "settle_wall_ms";
    private static final String KEY_WATCHING = "watching";
    private static final String KEY_QUIZ_PENDING = "quiz_pending";
    private static final String KEY_REST_PENDING = "rest_pending";
    /** g32：唤醒拉回桌面的开机宽限期截止时刻（墙钟毫秒），持久化以跨进程重启。 */
    private static final String KEY_BOOT_GRACE_UNTIL = "boot_grace_until";
    public static final long BOOT_GRACE_MS = 90_000L;

    /** 学习进度下限：0 会让所有题被过滤掉（题库里最小 order=1），等于白屏死锁。 */
    public static final int MIN_LEARNED_ORDER = 1;
    public static final int MAX_LEARNED_ORDER = 999;
    public static final int MIN_QUESTIONS_PER_ROUND = 1;
    public static final int MAX_QUESTIONS_PER_ROUND = 20;

    private static GateState instance;

    private final SharedPreferences prefs;
    private final Context app;
    private final WatchClock clock = new WatchClock();
    /** g40：用眼休息的「累计观看时长」账本，跟随答题时钟按真实观看增量推进；
     *  只在做完休息/家长放行/跨天/跨开机时清零，答题放行与回桌面都不清。 */
    private final WatchClock restClock = new WatchClock();

    /** 闸门配置，每次 tick 前刷新一次（读文件很便宜，15 秒一次）。
     *  默认值就是家里在用的值：45 分钟答 5 道，休息 10 分钟（现场正式默认 45/10）。
     *  这样即使没人用 ADB 下发配置，电视的行为也是对的。 */
    private int watchMinutes = 45;
    /** 2.2.12：每天最多看多少分钟（0 = 不限）。与 watchMinutes 是两本账：一个管节奏，一个管总量。 */
    private int dailyLimitMinutes = 0;
    // 3.9.16：滚动窗口观看时长限制（X 小时内最多看 M 分钟）。
    private boolean windowLimitOn = false;
    private int windowHours = 2;
    private int windowMinutes = 30;
    private String windowBuckets = ""; // "分钟序号:毫秒,..." 分钟序号 = trusted 分钟序号
    private long windowReleaseUntil = 0L; // 家长临时放行截止时刻
    private int questionsPerRound = 5;
    /** 历史字段：只保留 getter/clamp 与管理端兼容，放行判定不用它。 */
    private int passPercent = 100;
    private int extraCap = 3;
    private int restEveryMinutes = 30;
    private int restMinutes = 10;
    /**
     * 2.1.0：手机端「强制停止观看」挂起的一次休息（分钟）。0 = 没有挂起。
     *
     * <p>与 {@link #restEveryMinutes} 的区别：那个是「看满 N 分钟自动休息」的周期，
     * 这个是家长在手机上按一下、立刻生效的一次性休息。走同一个 RestActivity，
     * 所以休息页的引导音、口令放行、回原播放位置全部复用，不新增第二套界面。
     */
    private int forceRestMinutes = 0;
    private String pin = "";
    /** date = 时间「时+分」之和倒序（家长心算，孩子蒙不中）；fixed = 旧版固定口令，已停用。 */
    private String pinMode = "date";
    private boolean pinWithHour = false;
    private String grade = "二年级";
    private String term = "上册";
    private int learnedOrder = 99;
    private JSONArray subjects = new JSONArray();
    /** 待机唤醒后是否把画面拉回我们的桌面（固件会自己恢复"上次的应用"，绕过桌面）。 */
    private boolean wakeToHome = true;

    /**
     * 待机唤醒后要不要把画面拉回桌面。
     *
     * g32 取舍：用户实测「开机可以直接进要求的桌面」，原厂桌面已被 disable-user，
     * 默认 HOME 本来就是我们，所以每次 SCREEN_ON 都主动抢前台既多余又误伤极大
     * （「进设置→网络总自己回桌面」「打开视频软件闪退」都是这条链路）。
     * 这里**保留配置开关与 g31 的自愈能力**，但把生效窗口收窄到开机后
     * {@link #BOOT_GRACE_MS}（90 秒）内：只覆盖固件开机/待机唤醒立刻把
     * "上次画面"顶上来的那一下，正常观看期间任何亮屏广播都不再抢前台。
     */
    public boolean wakeToHome() {
        return wakeToHome;
    }

    /** 开机广播里调用：给一次短宽限期，跨进程重启也能读到。 */
    public void armBootGrace() {
        prefs.edit().putLong(KEY_BOOT_GRACE_UNTIL, System.currentTimeMillis() + BOOT_GRACE_MS).commit();
    }

    /** 是否还在开机宽限期内。宽限期外一律不拉回桌面。 */
    public boolean inBootGrace() {
        return System.currentTimeMillis() < prefs.getLong(KEY_BOOT_GRACE_UNTIL, 0L);
    }

    /** 答题页是否在前台。纯内存标志：绝不持久化，进程被杀后留 true 会让闸门永久哑掉。 */
    private volatile boolean quizing;

    /**
     * 出题/休息页的"触发门闩"。
     *
     * 到期状态是持续性的（累计时长没清零前，每 5 秒的 tick 都返回 due=true）。
     * 没有节流时，心跳会每 5 秒把 QuizActivity 重新拉到前台一次——实测就是
     * "隔几秒闪一下、点开应用闪一下进不去"。现在一轮只触发一次；题目被强关后
     * 至少隔 30 秒才自愈重拉，既不漏锁也不闪。
     *
     * g32：30 秒门闩只管「新一轮首次弹题」。答题页被挤到后台但没答完时置
     * quizPending，用 2 秒短去抖立刻补弹，堵住「答一题就出去、30 秒后才再弹」。
     */
    private static final long OVERLAY_RETRY_MS = 30_000L;
    private static final long PENDING_RETRY_MS = 2_000L;
    private long lastQuizTriggerMs = -OVERLAY_RETRY_MS;
    private long lastRestTriggerMs = -OVERLAY_RETRY_MS;
    private boolean quizPending;
    private boolean restPending;
    /** 刚放行过：finish() 会走 onPause，别把"未答完"标志又挂回去。 */
    private long lastReleaseElapsedMs = 0L;

    public static synchronized GateState get(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (instance == null) {
            instance = new GateState(app);
        }
        return instance;
    }

    private GateState(Context app) {
        this.app = app;
        this.prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        clock.accumulatedMs = prefs.getLong(KEY_ACCUM, 0L);
        clock.settleElapsedMs = prefs.getLong(KEY_ELAPSED, SystemClock.elapsedRealtime());
        clock.settleWallMs = prefs.getLong(KEY_WALL, System.currentTimeMillis());
        clock.watching = prefs.getBoolean(KEY_WATCHING, false);
        restClock.accumulatedMs = prefs.getLong("rest_accum_ms", 0L);
        restClock.settleElapsedMs = prefs.getLong("rest_elapsed_ms", clock.settleElapsedMs);
        restClock.settleWallMs = prefs.getLong("rest_wall_ms", clock.settleWallMs);
        restClock.watching = prefs.getBoolean("rest_watching", false);
        // g43：免打扰截止时刻（家长看片时不想被弹题/休息打断）。
        pauseUntilMs = prefs.getLong("pause_until_ms", 0L);
        // 3.9.16：滚动窗口状态恢复。
        windowLimitOn = prefs.getBoolean("window_limit_on", false);
        windowHours = clamp(prefs.getInt("window_hours", 2), 1, 24);
        windowMinutes = clamp(prefs.getInt("window_minutes", 30), 1, 1440);
        windowBuckets = prefs.getString("window_buckets", "");
        windowReleaseUntil = prefs.getLong("window_release_until", 0L);
        // 3.9.18：时段控制 + 节假日状态恢复。
        scheduleHolidayOn = prefs.getBoolean("schedule_holiday_on", true);
        scheduleHolidayDays = prefs.getString("schedule_holiday_days", "");
        scheduleWorkdays = prefs.getString("schedule_workdays", "");
        bankSource = prefs.getString("bank_source", "all");
        // g32：quizing 绝不从 prefs 读回来。旧版读过且没有任何地方置 true/false，
        // 一旦历史值残留 true，onForeground 就永远不 startWatching，闸门等于自己解开。
        quizing = false;
        quizPending = prefs.getBoolean(KEY_QUIZ_PENDING, false);
        restPending = prefs.getBoolean(KEY_REST_PENDING, false);
        // g32：进程刚起来（例如只有 Activity 活着、服务还没 tick）也要读到真实配置，
        // 否则家长设置页 / 答题页会拿默认值算口令和放行题数。
        loadConfig();
        // g36：顺序不能反 —— 先清「上一次开机」留下的欠账，再做脏标志自愈。
        // 反了的话 selfHeal 会先看到「确实到期」把 pending 保留下来，随后跨重启清理又把计时清零，
        // 最后留下「不 due 但 pending」这个不干净的组合。
        clearRestAcrossBoot();
        selfHealRestPending();
    }

    /**
     * g36：清掉「上一次开机」留下的休息欠账。
     *
     * <p>为什么单靠桌面的清零分支不够：如果开机后前台**直接就是视频 App**（自启动、上次没退出、
     * 固件直接进 HDMI），`onForeground()` 收到的始终是别人的包名，`atHome` 那条分支根本不跑，
     * 持久化的旧累计值（`rest_accum_ms` ≥ `rest_every_minutes`）照样会把休息页顶出来 ——
     * 用户那句「一进视频就弹休息」在重启后会原样复现。
     *
     * <p>判据：{@code rest_elapsed_ms} 记的是「上次落盘时的 {@link SystemClock#elapsedRealtime()}
     * 读数」，而 elapsedRealtime 在每次开机时归零。所以只要它比当前值大出一个明显的余量，
     * 就说明这是上一次开机留下的数据。（同一个思路 {@link WatchClock#tick} 里也在用：
     * {@code byElapsed < 0} 判定中途重启过。）
     *
     * <p>60 秒余量是给「落盘后立刻重启、新开机时读数还很小」这种情况留的，不能设 0。
     * 局限：如果上一次开机只运行了很短时间（落盘读数 &lt; 本次开机已运行时长 + 60s），
     * 这条判据识别不出来 —— 那种情况交给跨天归零与 selfHeal 兜。
     *
     * <p>g40：这是保留下来的三个合法清零点之一（跨开机自愈），本次**未改动判据**。
     * 如实说明边界：真断电后 elapsedRealtime 归零，settleElapsedMs（断电前读数）必然
     * 远大于 bootNow，因此断电重启会作废休息累计 —— 这是 g36 起就有的行为，属于
     * team-lead 认可的「跨开机自愈」清零点；「断电不丢」保护的是答题账 {@code clock}
     * 与今日观看 {@code today_ms}，不是休息节奏。同一天内进程被回收重启（设备没断电）
     * 时 elapsedRealtime 不归零，此判据为 false，累计值保留。
     */
    private void clearRestAcrossBoot() {
        try {
            long bootNow = SystemClock.elapsedRealtime();
            if (restClock.settleElapsedMs > bootNow + 60_000L) {
                long wasRestMs = restClock.accumulatedMs;
                boolean wasPending = restPending;
                restClock.reset(bootNow, System.currentTimeMillis());
                restPending = false;
                persist();
                android.util.Log.i("GateDiag", "REST stale across boot cleared was=" + wasRestMs
                        + " pending=" + wasPending + " reason=stale_across_boot");
            }
        } catch (RuntimeException ignored) {
            // 清理失败不影响主流程：最坏情况是保留旧累计值，和修复前一样
        }
    }

    /**
     * g36：清掉老版本留下的「脏 restPending」。
     *
     * <p>为什么要自愈：restPending 是持久化的，出现过「rest_pending=true 但计时根本没到」
     * 的组合（家长退出、进程被冻结、改配置把 rest_every_minutes 调大都会留下这种状态）。
     * 这种脏标志会让 GateService 的补弹逻辑认死「还欠一次休息」，孩子一进视频就被弹。
     *
     * <p>判据只用「计时到没到」这一个事实：没到期的欠账一律作废，g40 未改动判据。
     * 到期的欠账这里不动 —— 它继续由 GateService 补弹，直到休息做完走
     * {@link #releaseRest()} 清账；或由 {@link #clearRestAcrossBoot()}（跨开机）、
     * 跨天归零这两个明确自愈点把累计值与欠账一起作废。
     */
    private void selfHealRestPending() {
        try {
            if (restPending && !restClock.isDue(restEveryMinutes)) {
                long wasRestMs = restClock.accumulatedMs;
                restPending = false;
                persist();
                android.util.Log.i("GateDiag", "REST stale pending cleared was=" + wasRestMs
                        + " reason=pending_but_not_due");
            }
        } catch (RuntimeException ignored) {
            // 自愈失败不影响主流程：最坏情况是保留旧标志，和修复前一样
        }
    }

    /** 前台包名变了（由无障碍窗口事件与 GateService 心跳喂进来）。 */
    public void onForeground(String pkg) {
        if (pkg == null) {
            return;   // 读不到就保持原状态，绝不因为一次取空就把计时停掉
        }
        long elapsed = SystemClock.elapsedRealtime();
        long wall = System.currentTimeMillis();
        boolean atHome = app.getPackageName().equals(pkg);
        if (atHome) {
            if (clock.watching) {
                clock.stopWatching(elapsed, wall);
                restClock.stopWatching(elapsed, wall);
                persist();
            }
            // g40：**休息计时的口径改回「累计观看时长」，不再每次回桌面就清零。**
            //
            // 死循环根因（真机 18:53-18:55，watch_minutes=1 / rest_every_minutes=5）：
            // QuizActivity / 结算页 / 家长设置 / 休息页全都是本包 com.ts.launcher，
            // onForeground() 收到的是自己的包名（atHome=true）。g36 在这里无条件清 restClock，
            // 于是每看约 1 分钟弹一次题、答题页一露面就把休息累计清零 —— rest=0/300000
            // 连续 20+ 条心跳一动不动，护眼永远不启动（用户主诉「等了五分钟没启动」）。
            //
            // 现在 restClock 跟 clock 一样按「累计观看时长」推进（见 tickAndCheckDue）：
            // 答题页/结算页/休息页期间只是 stopWatching 停表（不计费但**保住已累计值**），
            // 答完题 release() 也不再清休息账（见 release）。只有下面三个明确节点才清零：
            //   ① 休息真正做完 / 家长口令放行  -> releaseRest()
            //   ② 跨开机自愈                    -> clearRestAcrossBoot()
            //   ③ 跨天归零（隔夜欠账作废）      -> 本分支下面的 rest_day 判定
            // 这样 watch_minutes=1 时休息累计能跨 5 个答题周期累到 300000，正常触发 REST due。
            //
            // 守卫只留 `!RestActivity.blocking`，**仍然不能加 `!restPending`**（g36 的坑）：
            // restPending 是持久化的，加了它「欠账」会跨重启永久化 —— 某天没坐完休息
            // （pending 落盘）→ 关机 → 开机后 pending 仍真、rest_accum_ms 仍 ≥ 阈值 →
            // 跨天分支被守卫挡住不清零 → 点开视频立刻弹休息，主诉原样复现。
            // 保留 `!RestActivity.blocking`：休息页露面时 atHome=true，不能让它刚弹出来
            // 就把自己清零，否则 restDue() 变假、GateService 补弹失效、
            // RestActivity.onCreate 的 `if (!gate.restDue()) { finish(); }` 会把自己关掉。
            if (!RestActivity.blocking) {
                String today = LanServer.today();
                if (!prefs.contains("rest_day")) {
                    // 首次运行 / 从 g39 覆盖安装升级：只初始化日期，绝不清存量累计。
                    // 少了这一支，升级后第一次回桌面就会把正常的休息累计误清并打
                    // 误导性的 cross_day 日志（违反「覆盖安装数据保全」）。
                    prefs.edit().putString("rest_day", today).commit();
                } else if (!today.equals(prefs.getString("rest_day", ""))) {
                    // 真正跨天：只作废隔夜的陈旧休息累计与欠账，并记下 rest_day。
                    // 同一天内无论回多少次桌面/HOME 都不再清零（本次修复的关键）。
                    long wasRestMs = restClock.accumulatedMs;
                    boolean wasPending = restPending;
                    prefs.edit().putString("rest_day", today).commit();
                    if (wasRestMs > 0L || wasPending) {
                        restClock.reset(elapsed, wall);
                        restPending = false;
                        persist();
                        // 保留 g36 起的取证字面量「REST reset on home was=」，并补清掉的值与原因
                        android.util.Log.i("GateDiag", "REST reset on home was=" + wasRestMs
                                + " pending=" + wasPending + " reason=cross_day");
                    }
                }
            }
        } else if (!clock.watching && !quizing) {
            clock.startWatching(elapsed, wall);
            restClock.startWatching(elapsed, wall);
            persist();
        }
    }

    /**
     * 每次心跳调用：推进计时，返回是否应该出题。
     *
     * 关键设计：**到期状态只由累计时长决定，不由 quizing 标记决定。**
     * 之前 quizing 会被持久化，进程一旦被杀/冻结/重启（小米 MitvFreezer 就会这么干），
     * 标记留着 true 但屏幕上没有题，闸门就永久哑掉——等于锁自己解开了。
     * 现在只要没答对，每 5 秒都会要求出题，出题页被关掉也会自己回来。
     */
    public boolean tickAndCheckDue() {
        try {
            loadConfig();
        } catch (RuntimeException brokenConfig) {
            // g32：一个坏配置项不能把整个心跳打死（旧版会让闸门永久不再出题）。
            android.util.Log.w("GateDiag", "配置读取失败，沿用上一次的值", brokenConfig);
        }
        long elapsed = SystemClock.elapsedRealtime();
        long wall = System.currentTimeMillis();
        long credited = clock.tick(elapsed, wall);
        if (credited > 0L) {
            restClock.tick(elapsed, wall);
            rollDay(credited);
            noteWindowWatch(credited); // 3.9.16：滚动窗口记账
            persist();
        }
        return clock.isDue(watchMinutes);
    }

    /**
     * 本次心跳是否可以把出题页拉到前台。只在"确实离开了桌面"时放行，一轮只放行一次。
     * due 是持续电平，这个方法负责把它变成一次边沿触发。
     */
    public boolean allowQuizTrigger(boolean away) {
        if (!away) return false;
        long now = SystemClock.elapsedRealtime();
        if (quizPending) {
            // 未答完被挤掉：2 秒短去抖后立刻补弹，不吃 30 秒门闩（g32 修「答一题就出去」）。
            if (now - lastQuizTriggerMs < PENDING_RETRY_MS) return false;
            lastQuizTriggerMs = now;
            return true;
        }
        if (now - lastQuizTriggerMs < OVERLAY_RETRY_MS) return false;
        lastQuizTriggerMs = now;
        quizPending = true;
        persist();
        return true;
    }

    /** 休息页同款节流与补弹，与答题互不干扰。 */
    public boolean allowRestTrigger(boolean away) {
        if (!away) return false;
        long now = SystemClock.elapsedRealtime();
        if (restPending) {
            if (now - lastRestTriggerMs < PENDING_RETRY_MS) return false;
            lastRestTriggerMs = now;
            return true;
        }
        if (now - lastRestTriggerMs < OVERLAY_RETRY_MS) return false;
        lastRestTriggerMs = now;
        restPending = true;
        persist();
        return true;
    }

    /** 答对放行或家长 PIN 放行后清掉门闩，下一轮到期能正常触发。 */
    public void clearOverlayLatches() {
        lastQuizTriggerMs = -OVERLAY_RETRY_MS;
        lastRestTriggerMs = -OVERLAY_RETRY_MS;
    }

    /**
     * 用眼休息是否到期（rest_every_minutes=0 或 rest_minutes=0 都表示关掉）。
     *
     * <p>g40 口径修正：{@link #restClock} 记的是**累计观看时长**，跟答题时钟一样随真实
     * 观看推进，答题/结算/回桌面只停表不清零。这样 watch_minutes=1 时休息累计能跨多个
     * 答题周期累到 rest_every_minutes，护眼可靠触发（修复 g39 真机「等五分钟没启动」）。
     *
     * <p>清零只剩三个明确节点：休息做完或家长放行（{@link #releaseRest()}）、
     * 跨开机自愈（{@link #clearRestAcrossBoot()}）、跨天归零（{@code onForeground} 的
     * rest_day 判定）。答完题放行（{@link #release()}）与每次回桌面都不再清。
     */
    public boolean restDue() {
        if (forceRestMinutes > 0) {
            return true;   // 手机端强制休息优先，不受休息周期开关影响
        }
        return restEveryMinutes > 0 && restMinutes > 0 && restClock.isDue(restEveryMinutes);
    }

    /**
     * 2.1.0：手机端强制休息（家长不在家也能让电视停下来）。
     *
     * @param minutes 休息时长；≤0 按默认 10 分钟
     */
    public void forceRest(int minutes) {
        forceRestMinutes = minutes > 0 ? Math.min(240, minutes) : 10;
        persist();
        android.util.Log.i("GateDiag", "REMOTE force_rest minutes=" + forceRestMinutes);
    }

    /** 是否有一条手机端下发的强制休息还挂着（诊断用）。 */
    public boolean forceRestPending() {
        return forceRestMinutes > 0;
    }

    /** 休息做完 / 家长口令放行：只清休息计时，答题计时不动（g40 三个合法清零点之一）。 */
    public void releaseRest() {
        long wasRestMs = restClock.accumulatedMs;
        boolean wasPending = restPending;
        restClock.reset(SystemClock.elapsedRealtime(), System.currentTimeMillis());
        restPending = false;
        forceRestMinutes = 0;   // 2.1.0：休息结束/放行后清掉手机端强制标记
        lastReleaseElapsedMs = SystemClock.elapsedRealtime();
        lastRestTriggerMs = -OVERLAY_RETRY_MS;
        persist();
        // 现场排查用：把被清掉的值、欠账状态与原因写进 GateDiag。
        // 「休息做完」与「家长放行」在 RestActivity 里都收敛到本方法，放行分支另有
        // 「REST parent release ok」一行，两行合看即可区分原因。
        android.util.Log.i("GateDiag", "REST reset on release was=" + wasRestMs
                + " pending=" + wasPending + " reason=rest_done_or_parent_release");
    }

    /**
     * 累计观看已经看了多少分钟（g40 口径：只有做完休息/家长放行/跨开机/跨天才归零）。
     *
     * <p>和 {@link #watchedMinutes()} 不是一回事：那个是「这一轮该答题前看了多久」，
     * 只有答完题才清；这个只服务于休息节奏，可跨多个答题周期。别把它当「今日累计」用
     * —— 今日累计看 {@link #todayMinutes()}。
     */
    public int restWatchedMinutes() {
        return restClock.watchedMinutes();
    }

    /** 答对达标（或家长 PIN 放行）后调用：清零并继续看。 */
    public void release() {
        android.util.Log.i("GateDiag", "RELEASE called, was accumulated=" + clock.accumulatedMs,
                new IllegalStateException("调用栈"));
        clock.reset(SystemClock.elapsedRealtime(), System.currentTimeMillis());
        // g40：答完题放行**不再清 restClock**。休息按「累计观看时长」推进，答题只是
        // 观看途中的一次打断，已累计的休息时长必须留着继续涨 —— 否则 watch_minutes=1
        // 时每答完一轮题就清零一次，rest_every_minutes=5 永远累不到（真机死循环的另一半）。
        // restPending 仍按原语义清掉，配合 clearOverlayLatches() 复位触发门闩，
        // 让休息到期后能在下一个 away 心跳立刻补弹，不会因答题放行被卡住。
        // 现场取证：证明答完题这一刻休息累计被**保留**（g39 死循环里它在这里被清成 0），
        // 真机可据此核对「rest= 跨答题周期继续增长」，而不是每答一轮题归零重来。
        android.util.Log.i("GateDiag", "REST keep on release was=" + restClock.accumulatedMs
                + " reason=quiz_pass_keeps_cumulative");
        quizing = false;
        quizPending = false;
        restPending = false;
        forceRestMinutes = 0;   // 2.1.0：休息结束/放行后清掉手机端强制标记
        lastReleaseElapsedMs = SystemClock.elapsedRealtime();
        clearOverlayLatches();
        persist();
    }

    /** 出题页被关掉但没通过：挂"未答完"标志，下个心跳立刻补弹，不给 30 秒空窗。 */
    public void quizScreenClosed() {
        long now = SystemClock.elapsedRealtime();
        // g32：release(); finish(); 的 onPause 也会走到这里，别把已放行的轮次重新锁上。
        if (lastReleaseElapsedMs > 0L && now - lastReleaseElapsedMs < 5_000L) {
            return;
        }
        quizPending = true;
        persist();
    }

    /** 休息页被中断（家庭键/进程回收）：同样挂标志，等心跳补弹。 */
    public void restScreenClosed() {
        long now = SystemClock.elapsedRealtime();
        // 和答题同款：releaseRest(); finish(); 的 onPause 不能再挂一次标志。
        if (lastReleaseElapsedMs > 0L && now - lastReleaseElapsedMs < 5_000L) {
            return;
        }
        restPending = true;
        persist();
    }

    public int questionsPerRound() {
        return questionsPerRound;
    }

    /** 历史保留字段：放行只看「答对题数」，这个方法仅供管理端读取兼容，不参与判定。 */
    public int passPercent() {
        return passPercent;
    }

    /** 答错最多追加几道同类题，防止无限循环把孩子卡死。 */
    public int extraCap() {
        return extraCap;
    }

    public int restEveryMinutes() {
        return restEveryMinutes;
    }

    public int restMinutes() {
        // 强制休息时用家长在手机上指定的时长
        return forceRestMinutes > 0 ? forceRestMinutes : restMinutes;
    }

    public int watchedMinutes() {
        return clock.watchedMinutes();
    }

    /** 答题页在前台。只存内存，重启/杀进程自动回到 false。 */
    public void setQuizing(boolean on) {
        quizing = on;
    }

    public boolean isQuizing() {
        return quizing;
    }

    /** 诊断用：当前配置的观看阈值与累计毫秒。 */
    public String describe() {
        return "watch_minutes=" + watchMinutes + " accumulated=" + clock.accumulatedMs
                + " watching=" + clock.watching + " quizing=" + quizing
                + " quiz_pending=" + quizPending + " rest_pending=" + restPending
                + " grade=" + grade + " term=" + term + " learned=" + learnedOrder()
                + " subjects=" + subjects.length() + " bank=" + Questions.COUNT
                + " rest=" + restClock.accumulatedMs + "/" + restEveryMinutes * 60000L
                + " rest_due=" + restDue() + " rest_watching=" + restClock.watching
                + " pin_mode=" + pinMode + " pin_set=" + hasFixedPin();
    }

    public String grade() {
        return grade;
    }

    /**
     * g46：上下册按日期自动判断，家长不再选（用户要求「上下册根据时间判断」）。
     * 秋季学期 9 月–次年 1 月 = 上册；春季 2–7 月 = 下册；8 月（暑假）按上册准备。
     */
    public String term() {
        int m = TrustedClock.month();
        return (m >= 8 || m == 1) ? "上册" : "下册";
    }

    /**
     * g42：学习进度不再让家长手填，改按日期自动推算——每 3 周（21 天）推进 1 个单元。
     *
     * <p>用户要求：「学习进度就直接按时间判断吧，按判断进度当前和前 30 天内学的内容，
     * 不要让家长选了」。所以 {@code learned_order} 配置降级为历史字段（读进来但不再参与），
     * 一律按学期日期算。
     *
     * <p>学期口径：秋季 9/1 开学、春季 2/20 开学；1-2 月（寒假）沿用上一秋季学期。
     * 每单元 21 天，开学第 1 天就是第 1 单元。
     */
    /** g43：免打扰截止时刻（墙钟毫秒）。0 = 没开。 */
    private long pauseUntilMs;

    /**
     * g2.0：今日星星（答对攒）。1.0 的答题是纯惩罚——不答不能看，零正反馈，
     * 长期会变成「孩子哭闹 → 家长嫌烦 → 卸载」。这里给一点正反馈：
     * 每答对 1 道 +1 星（每天最多 20 颗，防刷），满 10 颗自动换 10 分钟额外时长。
     */
    public int stars() {
        String today = LanServer.today();
        if (!today.equals(prefs.getString("stars_day", ""))) {
            return 0;
        }
        return prefs.getInt("stars", 0);
    }

    public void addStar() {
        String today = LanServer.today();
        int cur = stars();
        if (cur >= 20) {
            return;
        }
        int n = cur + 1;
        prefs.edit().putString("stars_day", today).putInt("stars", n).commit();
        if (n >= 10) {
            long acc = prefs.getLong(KEY_ACCUM, 0L);
            long next = Math.max(0L, acc - 600_000L);
            prefs.edit().putLong(KEY_ACCUM, next).putInt("stars", n - 10).commit();
            clock.accumulatedMs = Math.min(clock.accumulatedMs, next);
            android.util.Log.i("GateDiag", "STAR redeem 10 stars -> +10min, accum "
                    + acc + " -> " + next);
        }
    }

    /** g2.0：免答券（连续答对 3 道得 1 张，用掉即放行一次，最多存 5 张）。 */
    public int freePasses() {
        return prefs.getInt("free_passes", 0);
    }

    public void addFreePass() {
        int n = Math.min(5, freePasses() + 1);
        prefs.edit().putInt("free_passes", n).commit();
        android.util.Log.i("GateDiag", "FREEPASS +1 -> " + n);
    }

    public boolean useFreePass() {
        int n = freePasses();
        if (n <= 0) {
            return false;
        }
        prefs.edit().putInt("free_passes", n - 1).commit();
        return true;
    }

    /**
     * 2.2.12（借鉴 StudyOnTV 的「错题加练」）：错题本。
     *
     * <p>口径：答错入池、答对出池、最多存 {@link #WRONG_CAP} 条；存的是题库 id，
     * 不看知识点——同一个知识点换个问法孩子照样会错，id 才是那道题本身。
     * 只存 id 不存题面，题库更新后对不上的 id 在抽题时自然被过滤掉。
     */
    private static final int WRONG_CAP = 60;

    public java.util.List<String> wrongIds() {
        String raw = prefs.getString("wrong_ids", "");
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String id : raw.split(",")) {
            id = id.trim();
            if (!id.isEmpty()) {
                out.add(id);
            }
        }
        return out;
    }

    /** 答错：入池；已在池里就保持原顺序（不重复、不刷新）。 */
    public void noteWrong(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        java.util.List<String> ids = wrongIds();
        if (ids.contains(id)) {
            return;
        }
        ids.add(id);
        while (ids.size() > WRONG_CAP) {
            ids.remove(0);
        }
        prefs.edit().putString("wrong_ids", android.text.TextUtils.join(",", ids)).commit();
        android.util.Log.i("GateDiag", "WRONGBOOK +1 -> " + ids.size() + " (" + id + ")");
        // 3.9.19：加练债务——每累计错 5 题欠 2 道，封顶 20 道（别让欠账滚成一座山）。
        try {
            int wrongTotal = prefs.getInt("wrong_total", 0) + 1;
            int debt = prefs.getInt("practice_debt", 0);
            if (wrongTotal % 5 == 0) {
                debt = Math.min(20, debt + 2);
                android.util.Log.i("GateDiag", "DEBT +2 (wrongTotal=" + wrongTotal
                        + ") -> " + debt);
            }
            prefs.edit().putInt("wrong_total", wrongTotal)
                    .putInt("practice_debt", debt).commit();
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * 2026-12-23：错题详情缓存。生成题（id 形如 gen-*）由 Questions.genAny 内存构造、不在题库里，
     * 只存 id 的话错题本卡片被 findById 过滤掉（计数 2 实际只渲染 1 张）、复习也抽不回。
     * 答错时把题面 JSON 一并存下；答对/挤出时同步清掉。键是题目 id，值是该题的原始 JSON。
     */
    public void noteWrong(String id, String questionJson) {
        noteWrong(id);
        if (questionJson == null || questionJson.isEmpty()) {
            return;
        }
        try {
            String raw = prefs.getString("wrong_qbank", "");
            org.json.JSONObject m = (raw == null || raw.isEmpty()) ? new org.json.JSONObject() : new org.json.JSONObject(raw);
            m.put(id, questionJson);
            java.util.List<String> keep = wrongIds();
            java.util.Iterator<String> it = m.keys();
            java.util.List<String> drop = new java.util.ArrayList<>();
            while (it.hasNext()) {
                String k = it.next();
                if (!keep.contains(k)) {
                    drop.add(k);
                }
            }
            for (String k : drop) {
                m.remove(k);
            }
            prefs.edit().putString("wrong_qbank", m.toString()).commit();
        } catch (RuntimeException | org.json.JSONException ignored) {
        }
    }

    /** 错题本 / 复习 / 练习：生成题找不到时从错题详情缓存还原题面。没有就返回 null。 */
    public String wrongQuestion(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        try {
            String raw = prefs.getString("wrong_qbank", "");
            if (raw == null || raw.isEmpty()) {
                return null;
            }
            return new org.json.JSONObject(raw).optString(id, "");
        } catch (RuntimeException | org.json.JSONException e) {
            return null;
        }
    }

    /** 答对：出池。返回是否真的移除了（给日志/统计用）。 */
    public boolean clearWrong(String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        java.util.List<String> ids = wrongIds();
        if (!ids.remove(id)) {
            return false;
        }
        prefs.edit().putString("wrong_ids", android.text.TextUtils.join(",", ids)).commit();
        try {
            String raw = prefs.getString("wrong_qbank", "");
            if (raw != null && !raw.isEmpty()) {
                org.json.JSONObject m = new org.json.JSONObject(raw);
                m.remove(id);
                prefs.edit().putString("wrong_qbank", m.toString()).commit();
            }
        } catch (RuntimeException | org.json.JSONException ignored) {
        }
        android.util.Log.i("GateDiag", "WRONGBOOK -1 -> " + ids.size() + " (" + id + ")");
        return true;
    }

    public void clearWrongBook() {
        prefs.edit().remove("wrong_ids").remove("wrong_qbank").commit();
    }

    /**
     * 2.2.12（借鉴 StudyOnTV 的「每天最多看」）：每日总时长上限。
     *
     * <p>口径与「每看 N 分钟弹题」是两本账：那个管节奏（弹不弹），这个管总量（还能不能看）。
     * 上限到了不再弹题——弹题也放行不了，只会让孩子反复撞墙；直接进「今天的时间用完了」页。
     * {@code 0} = 不限。家长放行一次加 30 分钟额度（{@code daily_grant_ms}），跨天自动清零。
     */
    public int dailyLimitMinutes() {
        return dailyLimitMinutes;
    }

    public void setDailyLimitMinutes(int m) {
        dailyLimitMinutes = clamp(m, 0, 720);
    }

    /** 家长今天额外放行的额度（毫秒）。跨天由 rollDay() 清零。 */
    public long dailyGrantMs() {
        return prefs.getLong("daily_grant_ms", 0L);
    }

    public void addDailyGrantMs(long ms) {
        prefs.edit().putLong("daily_grant_ms", dailyGrantMs() + Math.max(0, ms)).commit();
    }

    /** 今天还能看多少毫秒；不限时返回 Long.MAX_VALUE。 */
    public long dailyLeftMs() {
        int limit = dailyLimitMinutes();
        if (limit <= 0) {
            return Long.MAX_VALUE;
        }
        long cap = limit * 60_000L + dailyGrantMs();
        return Math.max(0L, cap - prefs.getLong("today_ms", 0L));
    }

    /** 每日总量是否已经用完（用完了就不该再弹题，弹了也放行不了）。 */
    public boolean dailyLimitDue() {
        return dailyLeftMs() <= 0L;
    }

    // ==================== 3.9.16 滚动窗口观看时长限制 ====================

    /** 滚动窗口限制是否开启。 */
    public boolean windowLimitOn() {
        return windowLimitOn;
    }

    public void setWindowLimitOn(boolean on) {
        windowLimitOn = on;
        prefs.edit().putBoolean("window_limit_on", on).commit();
    }

    /** 窗口小时数（clamp 1~24）。 */
    public int windowHours() {
        return windowHours;
    }

    public void setWindowHours(int h) {
        windowHours = clamp(h, 1, 24);
        prefs.edit().putInt("window_hours", windowHours).commit();
    }

    /** 窗口内限额分钟数（clamp 1~1440）。 */
    public int windowMinutes() {
        return windowMinutes;
    }

    public void setWindowMinutes(int m) {
        windowMinutes = clamp(m, 1, 1440);
        prefs.edit().putInt("window_minutes", windowMinutes).commit();
    }

    /** 可信时钟的当前分钟序号（分钟级精度即可）。 */
    private static long trustedMinuteKey() {
        return TrustedClock.now() / 60_000L;
    }

    /** 记一笔观看时长到滚动窗口（delta 毫秒）。 */
    public void noteWindowWatch(long delta) {
        if (!windowLimitOn || delta <= 0L) {
            return;
        }
        long key = trustedMinuteKey();
        java.util.LinkedHashMap<Long, Long> buckets = readWindowBuckets();
        long before = buckets.getOrDefault(key, 0L);
        long after = before + delta;
        // 单分钟上限 = 窗口限额（避免单次 credit 极大把历史桶顶穿）
        long cap = windowMinutes * 60_000L;
        if (after > cap) {
            after = cap;
        }
        buckets.put(key, after);
        pruneWindowBuckets(buckets);
        windowBuckets = serializeBuckets(buckets);
        prefs.edit().putString("window_buckets", windowBuckets).commit();
    }

    /** 滚动窗口内已用毫秒。 */
    public long windowUsedMs() {
        if (!windowLimitOn) {
            return 0L;
        }
        java.util.LinkedHashMap<Long, Long> buckets = readWindowBuckets();
        long sum = 0L;
        for (long ms : buckets.values()) {
            sum += ms;
        }
        return sum;
    }

    /** 滚动窗口是否已超限。 */
    public boolean windowExceeded() {
        if (!windowLimitOn || windowReleaseActive()) {
            return false;
        }
        return windowUsedMs() >= windowMinutes * 60_000L;
    }

    /** 预计何时自动解锁（最早旧桶滑出窗口后的时刻）。 */
    public long windowRecoverAt() {
        if (!windowLimitOn) {
            return 0L;
        }
        java.util.LinkedHashMap<Long, Long> buckets = readWindowBuckets();
        if (buckets.isEmpty()) {
            return 0L;
        }
        long oldestKey = buckets.keySet().iterator().next();
        // 最早桶的过期时刻 = 该分钟序号 + 窗口小时数 * 60
        return oldestKey * 60_000L + (windowHours * 60_000L);
    }

    /** 家长临时放行 N 分钟。 */
    public void tempReleaseWindow(int minutes) {
        windowReleaseUntil = System.currentTimeMillis() + minutes * 60_000L;
        prefs.edit().putLong("window_release_until", windowReleaseUntil).commit();
    }

    public void endWindowRelease() {
        windowReleaseUntil = 0L;
        prefs.edit().remove("window_release_until").commit();
    }

    public boolean windowReleaseActive() {
        return windowReleaseUntil > System.currentTimeMillis();
    }

    /** 临时放行截止时刻（毫秒时间戳，0 = 没放行）。 */
    public long windowReleaseUntil() {
        return windowReleaseUntil;
    }

    /** 反序列化分钟桶。 */
    private java.util.LinkedHashMap<Long, Long> readWindowBuckets() {
        java.util.LinkedHashMap<Long, Long> map = new java.util.LinkedHashMap<>();
        if (windowBuckets == null || windowBuckets.isEmpty()) {
            return map;
        }
        String[] parts = windowBuckets.split(",");
        for (String p : parts) {
            String[] kv = p.split(":");
            if (kv.length != 2) {
                continue;
            }
            try {
                long k = Long.parseLong(kv[0]);
                long v = Long.parseLong(kv[1]);
                if (k > 0 && v >= 0) {
                    map.put(k, v);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    /** 序列化分钟桶（按 key 升序）。 */
    private String serializeBuckets(java.util.LinkedHashMap<Long, Long> buckets) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (java.util.Map.Entry<Long, Long> e : buckets.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            sb.append(e.getKey()).append(':').append(e.getValue());
            first = false;
        }
        return sb.toString();
    }

    /** 丢弃窗口外的旧桶。 */
    private void pruneWindowBuckets(java.util.LinkedHashMap<Long, Long> buckets) {
        if (!windowLimitOn || windowHours <= 0) {
            buckets.clear();
            return;
        }
        long cutoff = trustedMinuteKey() - windowHours * 60L;
        java.util.Iterator<java.util.Map.Entry<Long, Long>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<Long, Long> e = it.next();
            if (e.getKey() < cutoff) {
                it.remove();
            }
        }
    }

    // ==================== 结束 滚动窗口 ====================

    // ==================== 3.9.18 时段控制 + 节假日识别 ====================
    //
    // 与手机端 3.9.4 / 3.9.5 同一套语义，只是电视上用遥控器操作，所以界面不能是
    // 手机那种 7×48 的格子墙（遥控器点 336 个格子没人受得了），改成：
    //   开关 + 「允许时段外锁定/自由」两档 + 三个模板按钮 + 工作日/周末起止小时旋钮。
    // 数据仍然是 336 格（7 天 × 48 个半小时），因为它是语义最准的表达，
    // 模板和旋钮都只是往这份表里写值。

    /** 7 天 × 48 个半小时 = 336 格。'1' 允许、'0' 不允许。 */
    private static final int SLOT_COUNT = 7 * 48;
    /** 允许时段内可正常用；允许时段外锁定。 */
    public static final int MODE_LOCK_OUT = 0;
    /** 允许时段内答题解锁；允许时段外自由看（不锁）。 */
    public static final int MODE_FREE_OUT = 1;
    /** Phase2：允许时段内需答题锁，时段外完全不锁（反 FREE_OUT 语义）。 */
    public static final int MODE_LOCK_IN = 2;

    private boolean scheduleOn = false;
    private int scheduleMode = MODE_LOCK_OUT;
    private String scheduleSlots = "";
    private int scheduleWdayStart = 7;
    private int scheduleWdayEnd = 22;
    private int scheduleWendStart = 7;
    private int scheduleWendEnd = 22;
    private boolean scheduleHolidayOn = true;
    private String scheduleHolidayDays = "";
    private String scheduleWorkdays = "";

    public boolean scheduleOn() {
        return scheduleOn;
    }

    public void setScheduleOn(boolean on) {
        scheduleOn = on;
        prefs.edit().putBoolean("schedule_on", on).commit();
        try {
            app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE).edit().putBoolean("schedule_on", on).commit();
        } catch (RuntimeException ignored) {
        }
    }

    public int scheduleMode() {
        return scheduleMode;
    }

    public void setScheduleMode(int mode) {
        int v;
        if (mode == MODE_FREE_OUT) v = MODE_FREE_OUT;
        else if (mode == MODE_LOCK_IN) v = MODE_LOCK_IN;
        else v = MODE_LOCK_OUT;
        scheduleMode = v;
        prefs.edit().putInt("schedule_mode", scheduleMode).commit();
        try {
            app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE).edit().putInt("schedule_mode", scheduleMode).commit();
        } catch (RuntimeException ignored) {
        }
    }

    /** 读格子表：长度不对就当作「全允许」——家长没动过就不该挡孩子。 */
    private String slotsRaw() {
        String raw = scheduleSlots;
        if (raw == null || raw.length() != SLOT_COUNT) {
            StringBuilder sb = new StringBuilder(SLOT_COUNT);
            for (int i = 0; i < SLOT_COUNT; i++) {
                sb.append('1');
            }
            return sb.toString();
        }
        return raw;
    }

    public boolean slotAllowed(int day, int slot) {
        if (day < 0 || day > 6 || slot < 0 || slot > 47) {
            return true;
        }
        return slotsRaw().charAt(day * 48 + slot) == '1';
    }

    public void setSlot(int day, int slot, boolean allowed) {
        if (day < 0 || day > 6 || slot < 0 || slot > 47) {
            return;
        }
        char[] arr = slotsRaw().toCharArray();
        arr[day * 48 + slot] = allowed ? '1' : '0';
        saveSlots(arr);
    }

    private void saveSlots(char[] arr) {
        scheduleSlots = new String(arr);
        prefs.edit().putString("schedule_slots", scheduleSlots).commit();
    }

    /** 全部允许——家长想临时解除限制时的最简操作。 */
    public void applyAllAllowed() {
        char[] arr = slotsRaw().toCharArray();
        for (int i = 0; i < SLOT_COUNT; i++) {
            arr[i] = '1';
        }
        saveSlots(arr);
    }

    /** 睡觉模板：每天 22:00–06:30 全禁（家长最常用的一键）。 */
    public void applySleepTemplate() {
        char[] arr = slotsRaw().toCharArray();
        for (int d = 0; d < 7; d++) {
            for (int i = 0; i < 48; i++) {
                boolean night = i >= 44 || i < 13;   // 22:00 起 / 06:30 前
                arr[d * 48 + i] = night ? '0' : '1';
            }
        }
        saveSlots(arr);
    }

    /**
     * 上学模板：周一~周五 07:00–21:30 之外锁；周末放开。
     *
     * <p>注意 day 索引是 0=周日：真正的「周一~周五」是 d 在 1~5。
     * 手机端 3.9.4 那版写成 d &lt;= 4（= 周日~周四），与它自己的注释差一天，
     * 会把周日误锁、把周五误放开；这里连同手机端一起按注释语义修正。
     */
    public void applySchoolTemplate() {
        char[] arr = slotsRaw().toCharArray();
        for (int d = 0; d < 7; d++) {
            for (int i = 0; i < 48; i++) {
                boolean weekday = d >= 1 && d <= 5;
                boolean win = i >= 14 && i <= 43;    // 07:00 – 21:30
                arr[d * 48 + i] = (!weekday || win) ? '1' : '0';
            }
        }
        saveSlots(arr);
    }

    /**
     * 按「工作日/周末允许起止小时」重写整张表。
     *
     * <p>起止相同 = 那天不限（0 点到 24 点都允许）；start &gt; end 视为跨夜窗口
     * （比如 18 点到次日 2 点），与家长直觉一致。
     */
    public void applyWindowTemplate(int wdStart, int wdEnd, int weStart, int weEnd) {
        scheduleWdayStart = clamp(wdStart, 0, 23);
        scheduleWdayEnd = clamp(wdEnd, 0, 23);
        scheduleWendStart = clamp(weStart, 0, 23);
        scheduleWendEnd = clamp(weEnd, 0, 23);
        char[] arr = new char[SLOT_COUNT];
        for (int d = 0; d < 7; d++) {
            // 0=周日，所以工作日是 1~5（周一~周五）
            boolean weekday = d >= 1 && d <= 5;
            int st = weekday ? scheduleWdayStart : scheduleWendStart;
            int en = weekday ? scheduleWdayEnd : scheduleWendEnd;
            for (int i = 0; i < 48; i++) {
                int hour = i / 2;
                boolean in;
                if (st == en) {
                    in = true;                                    // 不限
                } else if (st < en) {
                    in = hour >= st && hour < en;
                } else {
                    in = hour >= st || hour < en;                 // 跨夜
                }
                arr[d * 48 + i] = in ? '1' : '0';
            }
        }
        saveSlots(arr);
        try {
            app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE).edit()
                    .putInt("schedule_wday_start", scheduleWdayStart)
                    .putInt("schedule_wday_end", scheduleWdayEnd)
                    .putInt("schedule_wend_start", scheduleWendStart)
                    .putInt("schedule_wend_end", scheduleWendEnd)
                    .commit();
        } catch (RuntimeException ignored) {
        }
    }

    public int scheduleWdayStart() { return scheduleWdayStart; }
    public int scheduleWdayEnd() { return scheduleWdayEnd; }
    public int scheduleWendStart() { return scheduleWendStart; }
    public int scheduleWendEnd() { return scheduleWendEnd; }

    // ---------- 节假日识别 ----------
    //
    // 只按星期几分工作日/周末，一到寒假、国庆就全错：放假第一天孩子还在按上学日
    // 07:00–21:30 被限制，调休的周六（要上学）又被当成周末放开。
    // 所以额外记两张表：节假日表（按周末规则）、调休日表（按工作日规则，优先于节假日）。

    public boolean holidayAsWeekend() {
        return scheduleHolidayOn;
    }

    public void setHolidayAsWeekend(boolean on) {
        scheduleHolidayOn = on;
        try {
            app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE).edit().putBoolean("schedule_holiday_on", on).commit();
        } catch (RuntimeException ignored) {
        }
        prefs.edit().putBoolean("schedule_holiday_on", on).commit();
    }

    public int holidayDayCount() {
        return splitDays(scheduleHolidayDays).size();
    }

    public int makeupWorkdayCount() {
        return splitDays(scheduleWorkdays).size();
    }

    private static java.util.Set<String> splitDays(String csv) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (csv == null || csv.isEmpty()) {
            return out;
        }
        for (String part : csv.split(",")) {
            String d = normalizeDay(part);
            if (d != null) {
                out.add(d);
            }
        }
        return out;
    }

    /** 把 "2026-1-5" / "2026/01/05" / "20260105" 统一成 yyyy-MM-dd；认不出返回 null。 */
    private static String normalizeDay(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim().replace('/', '-').replace('.', '-');
        if (t.isEmpty()) {
            return null;
        }
        String[] parts;
        if (t.indexOf('-') >= 0) {
            parts = t.split("-");
        } else if (t.length() == 8) {
            parts = new String[]{t.substring(0, 4), t.substring(4, 6), t.substring(6, 8)};
        } else {
            return null;
        }
        if (parts.length != 3) {
            return null;
        }
        try {
            int y = Integer.parseInt(parts[0].trim());
            int m = Integer.parseInt(parts[1].trim());
            int d = Integer.parseInt(parts[2].trim());
            if (y < 2000 || y > 2100 || m < 1 || m > 12 || d < 1 || d > 31) {
                return null;
            }
            return String.format(java.util.Locale.US, "%04d-%02d-%02d", y, m, d);
        } catch (NumberFormatException bad) {
            return null;
        }
    }

    /** 今天是调休上班日（周末要上学）。 */
    public boolean isMakeupWorkdayToday() {
        return splitDays(scheduleWorkdays).contains(LanServer.today());
    }

    /** 今天是节假日（放假）。调休日优先，两者冲突时按调休算。 */
    public boolean isHolidayToday() {
        if (isMakeupWorkdayToday()) {
            return false;
        }
        return splitDays(scheduleHolidayDays).contains(LanServer.today());
    }

    /**
     * 今天该按哪个「星期」的时段规则走（0=周日 … 6=周六）。
     *
     * <p>调休的周末当周一用（要上学的作息），放假的工作日当周六用（周末作息）。
     */
    public int scheduleDayIndex() {
        int raw = dayOfWeekNow();
        if (!scheduleHolidayOn) {
            return raw;
        }
        if (isMakeupWorkdayToday() && (raw == 0 || raw == 6)) {
            return 1;
        }
        if (isHolidayToday() && raw != 0 && raw != 6) {
            return 6;
        }
        return raw;
    }

    /** 按国务院安排一键填表（电视端不提供手工输入日期，遥控器打字太痛苦）。 */
    public void fillHolidayTable(int year) {
        String holidays;
        String workdays;
        if (year == 2025) {
            holidays = "2025-01-01,2025-01-28,2025-01-29,2025-01-30,2025-01-31,"
                    + "2025-02-01,2025-02-02,2025-02-03,2025-02-04,"
                    + "2025-04-04,2025-04-05,2025-04-06,"
                    + "2025-05-01,2025-05-02,2025-05-03,2025-05-04,2025-05-05,"
                    + "2025-05-31,2025-06-01,2025-06-02,"
                    + "2025-10-01,2025-10-02,2025-10-03,2025-10-04,"
                    + "2025-10-05,2025-10-06,2025-10-07,2025-10-08";
            workdays = "2025-01-26,2025-02-08,2025-04-27,2025-09-28,2025-10-11";
        } else if (year == 2026) {
            holidays = "2026-01-01,2026-01-02,2026-01-03,"
                    + "2026-02-16,2026-02-17,2026-02-18,2026-02-19,2026-02-20,"
                    + "2026-02-21,2026-02-22,"
                    + "2026-04-04,2026-04-05,2026-04-06,"
                    + "2026-05-01,2026-05-02,2026-05-03,2026-05-04,2026-05-05,"
                    + "2026-06-19,2026-06-20,2026-06-21,"
                    + "2026-09-25,2026-09-26,2026-09-27,"
                    + "2026-10-01,2026-10-02,2026-10-03,2026-10-04,"
                    + "2026-10-05,2026-10-06,2026-10-07";
            workdays = "2026-02-14,2026-02-28,2026-04-26,2026-10-10";
        } else {
            holidays = "";
            workdays = "";
        }
        scheduleHolidayDays = holidays;
        scheduleWorkdays = workdays;
        try {
            app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE).edit()
                    .putString("schedule_holiday_days", holidays)
                    .putString("schedule_workdays", workdays)
                    .commit();
        } catch (RuntimeException ignored) {
        }
        prefs.edit()
                .putString("schedule_holiday_days", holidays)
                .putString("schedule_workdays", workdays).commit();
    }

    /** 现在是星期几（0=周日，与 java Calendar 一致），走可信时钟。 */
    private static int dayOfWeekNow() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(TrustedClock.now());
        return cal.get(java.util.Calendar.DAY_OF_WEEK) - 1;
    }

    /** 现在是第几格（0–47，半点一格）。 */
    private static int slotOfNow() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(TrustedClock.now());
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 2
                + (cal.get(java.util.Calendar.MINUTE) >= 30 ? 1 : 0);
    }

    /** 当前这一刻是否落在家长允许的时段里。 */
    public boolean allowedNow() {
        if (!scheduleOn) {
            return true;
        }
        return slotAllowed(scheduleDayIndex(), slotOfNow());
    }

    /**
     * 现在是不是被时段锁住了（硬锁，答多少题都不解锁——要等允许时段到来）。
     *
     * <p>只有「允许时段外锁定」模式才硬锁；「允许时段外自由」模式时段外是自由的。
     */
    public boolean scheduleLockedNow() {
        if (!scheduleOn) {
            return false;
        }
        if (scheduleMode == MODE_FREE_OUT) {
            return false;
        }
        if (scheduleMode == MODE_LOCK_IN) {
            // Phase2：只在允许时段内锁答题，时段外自由
            return allowedNow();
        }
        // MODE_LOCK_OUT：时段外锁，时段内不锁
        return !allowedNow();
    }

    /** 下一个允许时段开始的可信时刻（毫秒）；当前已允许则返回 0。 */
    public long nextAllowedAt() {
        if (!scheduleLockedNow()) {
            return 0L;
        }
        long nowMs = TrustedClock.now();
        int s0 = slotOfNow();
        for (int step = 1; step <= 7 * 48; step++) {
            int idx = s0 + step;
            int day = (scheduleDayIndex() + idx / 48) % 7;
            int slot = idx % 48;
            if (slotAllowed(day, slot)) {
                return nowMs + step * 30L * 60_000L;
            }
        }
        return 0L;
    }

    // ==================== 结束 时段控制 ====================

    // ==================== 3.9.19 题目级记忆 + 错题加练债务 ====================
    //
    // 与手机端 3.9.1（q_mastery）/ 服务端 practice_debt 同一套语义，改成纯本地：
    // 电视没有账号主体、判分也在本地，所以记忆状态就存在自己的 gate prefs 里。
    //   题目级记忆：答对 → 10 天内不再出这道（已经会了，别浪费孩子时间）；
    //               答错 → 3 天后再练（当天连着出同一题只会背答案）。
    //   加练债务：每累计错 5 题欠 2 道，跨天保留 —— 错题不能靠「跨过零点」赖掉。

    private static final long Q_RIGHT_GAP_MS = 10L * 24 * 3600 * 1000;
    private static final long Q_WRONG_GAP_MS = 3L * 24 * 3600 * 1000;
    /** 题目记忆条目的自愈上限：超过就整批清掉重来（防止 prefs 无限长大）。 */
    private static final int Q_MASTERY_CAP = 3000;

    /** 记一条作答结果（题目级记忆的写入口）。 */
    public void noteQuestionResult(String qid, boolean correct) {
        if (qid == null || qid.isEmpty()) {
            return;
        }
        try {
            long now = TrustedClock.now();
            long gap = correct ? Q_RIGHT_GAP_MS : Q_WRONG_GAP_MS;
            int r = 0;
            int w = 0;
            String prev = prefs.getString("qm_" + qid, "");
            if (!prev.isEmpty()) {
                String[] p = prev.split(",");
                if (p.length >= 3) {
                    r = Integer.parseInt(p[1]);
                    w = Integer.parseInt(p[2]);
                }
            }
            if (correct) {
                r++;
            } else {
                w++;
            }
            int total = prefs.getInt("qm_total", 0);
            if (total >= Q_MASTERY_CAP) {
                wipeQuestionMastery();
                total = 0;
            }
            prefs.edit()
                    .putString("qm_" + qid, (now + gap) + "," + r + "," + w)
                    .putInt("qm_total", total + 1)
                    .commit();
        } catch (RuntimeException ignored) {
            // 记忆写失败只是复习节奏不准，绝不允许影响判分/放行
        }
    }

    /** 这道题现在是不是「该复习了」（没记录过 = 该出）。 */
    public boolean questionDue(String qid) {
        if (qid == null || qid.isEmpty()) {
            return true;
        }
        String v = prefs.getString("qm_" + qid, "");
        if (v.isEmpty()) {
            return true;
        }
        try {
            String[] p = v.split(",");
            return Long.parseLong(p[0]) <= TrustedClock.now();
        } catch (RuntimeException bad) {
            return true;
        }
    }

    /** 已经有记忆记录的题数（家长端诊断用）。 */
    public int questionMasteryCount() {
        return prefs.getInt("qm_total", 0);
    }

    /** 3.9.19：清空全部题目级记忆与加练欠账（家长端/售后命令用）。 */
    public void clearLearningMemory() {
        wipeQuestionMastery();
        try {
            prefs.edit().putInt("practice_debt", 0).putInt("wrong_total", 0).commit();
        } catch (RuntimeException ignored) {
        }
    }

    private void wipeQuestionMastery() {
        try {
            java.util.Map<String, ?> all = prefs.getAll();
            SharedPreferences.Editor e = prefs.edit();
            for (String k : all.keySet()) {
                if (k.startsWith("qm_")) {
                    e.remove(k);
                }
            }
            e.putInt("qm_total", 0).commit();
            android.util.Log.i("GateDiag", "QMASTERY wiped (cap reached)");
        } catch (RuntimeException ignored) {
        }
    }

    /** 当前欠着几道加练题。 */
    public int debtLeft() {
        return prefs.getInt("practice_debt", 0);
    }

    /**
     * 取本轮要加的加练题数（最多 2 道），并立即从债务里扣掉。
     *
     * <p>在答题页 onCreate 里取一次：这样「欠 2 道」就体现为「这一轮答 7 道」，
     * 而不是悄悄把放行门槛抬高。
     */
    public int takeRoundDebt() {
        int d = debtLeft();
        if (d <= 0) {
            return 0;
        }
        int take = Math.min(2, d);
        prefs.edit().putInt("practice_debt", d - take).commit();
        android.util.Log.i("GateDiag", "DEBT take=" + take + " left=" + (d - take));
        return take;
    }

    // ==================== 结束 题目级记忆 + 加练债务 ====================

    /** g46：题库来源。all = 系统 + 我导入；system = 只用系统；user = 只练我导入的。 */
    private String bankSource = "all";

    public String bankSource() {
        return bankSource;
    }

    public void setBankSource(String src) {
        bankSource = ("system".equals(src) || "user".equals(src)) ? src : "all";
        prefs.edit().putString("bank_source", bankSource).commit();
    }

    /**
     * g43：家长验证后选免打扰时长——这段时间内**不累计、不弹答题/休息**。
     * 用户要求：「家长验证后可选免打扰时间，30 分钟 / 1 小时 / 3 小时 / 6 小时 / 一整天，
     * 避免家长看的时候影响观影」。0 表示关闭。
     */
    public void setPauseMinutes(int minutes) {
        pauseUntilMs = minutes <= 0 ? 0L : System.currentTimeMillis() + minutes * 60_000L;
        prefs.edit().putLong("pause_until_ms", pauseUntilMs).commit();
        android.util.Log.i("GateDiag", "PAUSE set minutes=" + minutes
                + " left=" + pauseLeftMinutes());
    }

    public boolean paused() {
        return pauseUntilMs > System.currentTimeMillis();
    }

    /** 免打扰剩余分钟（向上取整），0 表示没开或已过期。 */
    public int pauseLeftMinutes() {
        long left = pauseUntilMs - System.currentTimeMillis();
        return left <= 0 ? 0 : (int) ((left + 59_999L) / 60_000L);
    }

    public int learnedOrder() {
        java.util.Calendar now = java.util.Calendar.getInstance();
        now.setTimeInMillis(TrustedClock.now());   // g2.0：用可信时间，改系统日期不算数
        int year = now.get(java.util.Calendar.YEAR);
        int month = now.get(java.util.Calendar.MONTH) + 1;
        java.util.Calendar start = java.util.Calendar.getInstance();
        start.clear();
        if (month >= 9) {
            start.set(year, java.util.Calendar.SEPTEMBER, 1);
        } else if (month >= 3) {
            start.set(year, java.util.Calendar.FEBRUARY, 20);
        } else {
            start.set(year - 1, java.util.Calendar.SEPTEMBER, 1);
        }
        long days = (now.getTimeInMillis() - start.getTimeInMillis()) / 86_400_000L;
        if (days < 0) {
            days = 0;
        }
        int unit = 1 + (int) (days / 21L);
        return Math.min(MAX_LEARNED_ORDER, Math.max(MIN_LEARNED_ORDER, unit));
    }

    /**
     * g42：出题下限——「当前单元 + 前 30 天」约等于当前单元与前 1 个单元。
     * 只用 {@link #learnedOrder()} 做上限、这个做下限，太久远的单元不再出题。
     */
    /**
     * 出题下界。3.9.21：从「当前-1」放宽到「当前-2」——只留 2 个单元时池子太小
     * （二年级上册全科 ~50 道），一轮 5 道、一天多轮必然重复。放宽到 3 个单元
     * 后池子翻倍，仍不会考到还没学的单元。
     */
    public int learnedOrderFloor() {
        return Math.max(MIN_LEARNED_ORDER, learnedOrder() - 2);
    }

    public JSONArray subjects() {
        return subjects;
    }

    /**
     * 进家长设置的冷却：**1 分钟内不能进第二次**。
     *
     * <p>为什么加：家长刚设完规则离开，孩子马上按遥控器重进，只要看到家长按过
     * 哪个数字就能跟着进去改配置。冷却期直接不给输入界面。
     */
    private static final long ENTER_COOLDOWN_MS = 60_000L;

    public long enterCooldownLeft() {
        long last = prefs.getLong("last_enter_at", 0L);
        if (last <= 0L) {
            return 0L;
        }
        return Math.max(0L, last + ENTER_COOLDOWN_MS - TrustedClock.now());
    }

    public void markEntered() {
        prefs.edit().putLong("last_enter_at", TrustedClock.now()).apply();
    }

    public boolean pinMatches(String input) {
        if (!"date".equals(pinMode) && !pin.isEmpty()) {
            return pin.equals(input == null ? "" : input.trim());
        }
        // g32：fixed 模式却没配口令时不能让家长永远进不去，退回时间动态口令。
        // 2.4.0：动态口令从「和的个位（1 位）」改成「和倒过来（1~2 位）」，
        // 见 pinExact() / pinCandidates()；±1 分钟容差仍在候选里。
        return pinExact(input);
    }

    /**
     * 是否真的设了固定口令（g33）。
     *
     * 家长设置页的提示文案必须和 pinMatches() 的实际分支一致：
     * fixed 模式但 pin 为空时，pinMatches() 会退回日期算法，
     * 所以这里同样要返回 false —— 否则屏幕提示"去手机端设固定口令"，
     * 家长照着做永远进不来（用户实测「家长管控打不开」的可能来源之一）。
     */
    public boolean hasFixedPin() {
        return !"date".equals(pinMode) && !pin.isEmpty();
    }

    /**
     * 2.4.0 口令规则（用户 2026-11-10 定，电视端与手机端必须完全一致）：
     * **24 小时制「小时 + 分钟」之和，把这个和的数字倒过来输入**。
     *
     * <p>例：07:42 → 7+42=49 → 输入 <b>94</b>；09:07 → 16 → <b>61</b>；
     * 16:34 → 50 → <b>05</b>；00:09 → 9 → <b>9</b>（和是一位数就只按这一位）。
     *
     * <p>为什么从 2.1.4 的「和的个位」改过来：个位只有 10 种可能，孩子站在电视前
     * 随手按一个数字就有 1/10 概率蒙对；倒过来输入绝大多数时候是 2 位，
     * 瞎按命中率降到 1/100 量级，而家长心算并没有变难（还是先求和，再倒着按）。
     *
     * <p>安全约束不变：这仍然只是「防顺手蒙」的轻量口令，不是密码学意义上的密钥；
     * 真正的防线是 {@link #PIN_FAIL_CAP}=1（错一次即锁）+ 锁定时长 = 观看阈值分钟数。
     */
    @Deprecated
    public int datePin() {
        String[] c = pinCandidates();
        return c[1].isEmpty() ? 0 : (c[1].charAt(0) - '0');
    }

    /**
     * 当前分钟的候选口令：前 1 分钟 / 当前分钟 / 后 1 分钟。
     *
     * <p>g50：每个时刻给两种写法——**规范写法**（和 49 → "94"，和 50 → "05"，交付卡与
     * 家长手册都按这个印）与**去前导零写法**（"05" → "5"）。
     *
     * <p>为什么必须加：真机上家长看到「按时间倒过来」就去按自己心里的数，
     * 和正好以 0 结尾时（每小时有 6 个这样的分钟：:00 / :10 / :20 / :30 / :40 / :50，
     * 加上 9/19 点这种特殊和值更密）屏幕上是 "05"，他按 "5" —— 旧逻辑
     * {@link #pinPrefix} 找不到任何以 "5" 开头的候选，**一次就判错并锁死**，
     * 表现就是「我就按了一次就说不对」。手机端 2.2.19 已按同一口径修好，
     * 这里保持两端一致：文档仍写 "05"，输入侧两种写法都认。
     *
     * <p>前 3 个位置保持「前/当前/后」的规范写法不变（{@link #datePin()} 依赖 c[1]）。
     */
    public String[] pinCandidates() {
        long base = TrustedClock.now();
        int n = PIN_TOLERANCE_DELTAS.length;
        // 2.4.2：前 n 个仍是「前/当前/后」分钟的 24 小时制规范写法
        // （datePin() 依赖 c[1]），其后依次追加去前导零写法、12 小时制写法。
        java.util.List<String> extra = new java.util.ArrayList<>();
        String[] out = new String[n * 2 + 64];   // 预留，最后按实际长度裁剪
        for (int i = 0; i < n; i++) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(base + PIN_TOLERANCE_DELTAS[i]);
            int h24 = c.get(java.util.Calendar.HOUR_OF_DAY);
            int m = c.get(java.util.Calendar.MINUTE);
            String canonical = reverseSum(h24, m);
            out[i] = canonical;
            out[i + n] = relaxedPin(canonical);

            // 用户反馈：手机状态栏显示「下午 3:20」，家长按 12 小时制算 3+20=23→32，
            // 而 24 小时制是 15+20=35→53，算出来对不上，一次就锁。两种读法都认。
            int h12 = h24 % 12;
            String p12 = reverseSum(h12, m);
            if (!p12.equals(canonical)) {
                extra.add(p12);
                extra.add(relaxedPin(p12));
            }
            if (h24 == 0 || h24 == 12) {
                String p0 = reverseSum(12, m);
                if (!p0.equals(canonical) && !p0.equals(p12)) {
                    extra.add(p0);
                    extra.add(relaxedPin(p0));
                }
            }
        }
        java.util.List<String> all = new java.util.ArrayList<>();
        for (int i = 0; i < n * 2; i++) {
            if (out[i] != null && !all.contains(out[i])) {
                all.add(out[i]);
            }
        }
        for (String e : extra) {
            if (e != null && !e.isEmpty() && !all.contains(e)) {
                all.add(e);
            }
        }
        return all.toArray(new String[0]);
    }

    /** 去掉前导零的写法（"05" → "5"）；全零串原样返回，避免出现空候选。 */
    static String relaxedPin(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        int i = 0;
        while (i < s.length() - 1 && s.charAt(i) == '0') {
            i++;
        }
        return s.substring(i);
    }

    /** 「时 + 分」之和的十进制写法倒过来：49 → "94"，9 → "9"，50 → "05"。 */
    static String reverseSum(int hour, int minute) {
        return com.gathin.tvlock.core.PinRules.reverseSum(hour, minute);
    }

    /**
     * 输入是否**完整命中**某个候选（1~2 位）。
     *
     * <p>用「精确命中」而不是「取个位比较」，是因为可能出现 1 位候选（如 00:09 → "9"）
     * 与 2 位候选（如 07:42 → "94"）同时落在容差窗里的情形；两者互不为前缀，
     * 所以按字符串比较不会互相误伤。
     */
    public boolean pinExact(String typed) {
        String t = typed == null ? "" : typed.trim();
        if (t.isEmpty()) {
            return false;
        }
        for (String c : pinCandidates()) {
            if (c.equals(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 输入是否还是某个候选的**前缀** —— 决定「继续等下一位」还是「立刻判错」。
     *
     * <p>这是 2.4.0 的关键交互：口令可能是 1 位也可能是 2 位，所以不能再「按一位就定生死」。
     * 按下第一位后，只要还有候选以它开头就等第二位；一旦没有任何候选以已输入的串开头，
     * 立刻算错并锁定（{@link #PIN_FAIL_CAP}=1），不会给「多试几位」的机会。
     */
    public boolean pinPrefix(String typed) {
        String t = typed == null ? "" : typed.trim();
        if (t.isEmpty()) {
            return true;
        }
        for (String c : pinCandidates()) {
            if (c.startsWith(t)) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.4 的旧接口：保留签名给历史调用点，语义已升级为「精确命中候选」。 */
    @Deprecated
    public boolean datePinMatches(String input) {
        return pinExact(input);
    }

    private static int parseDigit(String s) {
        if (s == null) {
            return -1;
        }
        s = s.trim();
        if (s.length() != 1 || s.charAt(0) < '0' || s.charAt(0) > '9') {
            return -1;
        }
        return s.charAt(0) - '0';
    }

    /**
     * 2.1.4：口令屏只显示**当前时间（24 小时制 HH:mm）**，绝不显示规则、算式、
     * 例题或算好的答案。规则只写在装机交付卡里给家长 —— 孩子站在电视前只看到时间，
     * 不知道要拿它做什么。
     *
     * <p>时间取 {@link TrustedClock}（与校验同源），改系统时间不会让屏幕和校验各算各的。
     */
    public String dateHint() {
        return "现在 " + TrustedClock.hhmm24();
    }

    public boolean pinWithHourEnabled() {
        return pinWithHour;
    }

    /**
     * 2.1.4：**不再提供任何例题**。
     *
     * <p>历史：g33 曾在屏上印「11 月 04 日 → 1+1+0+4=6 → 按 6」，等于把当天的答案
     * 连同算法一起递给孩子。g35 撤掉了电视屏展示，但方法还留着生成算式；本次用户
     * 明确要求「输入密码页面要显示当前时间，但不能显示规则」，所以把这里彻底改成
     * 不含任何算式/答案/规则的一句占位，确保以后谁误调用都不会泄露规则。
     *
     * <p>规则只写在装机交付卡里交给家长，不进电视屏、不进网页、不进日志。
     */
    @Deprecated
    public String pinExample() {
        return "口令规则见装机交付卡";
    }

    /** 配置文件缺失、类型不对或某项非法时用默认值，绝不因为一个坏 JSON 把闸门关掉。
     *  g32：/api/config 曾允许把数字写成字符串，getInt 会抛 ClassCastException
     *  并打断整条心跳；这里统一走按值类型读取的 readInt/readBoolean/readString。 */
    private void loadConfig() {
        SharedPreferences cfg = app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE);
        watchMinutes = readInt(cfg, "watch_minutes", watchMinutes, 1, 600);
        dailyLimitMinutes = readInt(cfg, "daily_limit_minutes", dailyLimitMinutes, 0, 720);
        // 3.9.16：滚动窗口限制配置。
        windowLimitOn = readBoolean(cfg, "window_limit_on", windowLimitOn);
        windowHours = readInt(cfg, "window_hours", windowHours, 1, 24);
        windowMinutes = readInt(cfg, "window_minutes", windowMinutes, 1, 1440);
        // 3.9.18：时段控制 + 节假日识别。
        scheduleOn = readBoolean(cfg, "schedule_on", scheduleOn);
        scheduleMode = readInt(cfg, "schedule_mode", scheduleMode, 0, 2);
        scheduleSlots = readString(cfg, "schedule_slots", scheduleSlots);
        scheduleWdayStart = readInt(cfg, "schedule_wday_start", scheduleWdayStart, 0, 23);
        scheduleWdayEnd = readInt(cfg, "schedule_wday_end", scheduleWdayEnd, 0, 23);
        scheduleWendStart = readInt(cfg, "schedule_wend_start", scheduleWendStart, 0, 23);
        scheduleWendEnd = readInt(cfg, "schedule_wend_end", scheduleWendEnd, 0, 23);
        scheduleHolidayOn = readBoolean(cfg, "schedule_holiday_on", scheduleHolidayOn);
        scheduleHolidayDays = readString(cfg, "schedule_holiday_days", scheduleHolidayDays);
        scheduleWorkdays = readString(cfg, "schedule_workdays", scheduleWorkdays);
        questionsPerRound = readInt(cfg, "questions_per_round", questionsPerRound,
                MIN_QUESTIONS_PER_ROUND, MAX_QUESTIONS_PER_ROUND);
        passPercent = readInt(cfg, "pass_percent", passPercent, 1, 100);
        extraCap = readInt(cfg, "extra_cap", extraCap, 0, 10);
        restEveryMinutes = readInt(cfg, "rest_every_minutes", restEveryMinutes, 0, 600);
        restMinutes = readInt(cfg, "rest_minutes", restMinutes, 0, 240);
        learnedOrder = readInt(cfg, "learned_order", learnedOrder,
                MIN_LEARNED_ORDER, MAX_LEARNED_ORDER);
        String g = readString(cfg, "grade", null);
        if (g != null && !g.isEmpty()) grade = g;
        String t = readString(cfg, "term", null);
        if (t != null && !t.isEmpty()) term = t;
        String p = readString(cfg, "pin", null);
        if (p != null && !p.isEmpty()) pin = p;
        wakeToHome = readBoolean(cfg, "wake_to_home", wakeToHome);
        String mode = readString(cfg, "pin_mode", null);
        if (mode != null && !mode.isEmpty()) {
            pinMode = mode;
        }
        pinWithHour = readBoolean(cfg, "pin_with_hour", pinWithHour);
        // g35：区分「键不存在」和「键存在但为空串」。
        //   键不存在（null）→ 保持上一轮的值（老设备没这个键，不该被清）；
        //   空串        → 家长把三个科目全关掉了，语义是「不限」，**必须清空旧值**。
        // 旧实现只在 list 非空时才赋值，等于「选了数学之后想取消」永远取消不掉 ——
        // 家长关掉科目，出的题还是那几门，看起来就是开关坏了。
        String s = readString(cfg, "subjects", null);
        if (s != null) {
            JSONArray list = new JSONArray();
            for (String one : s.split(",")) {
                if (!one.trim().isEmpty()) list.put(one.trim());
            }
            subjects = list;
        }
        readOverlayFile();
    }

    /** 可选的 gate.json 覆盖层（内部存储，App 自己写得动；ADB 在 Android 11 上写不进 Android/data）。 */
    private void readOverlayFile() {
        File f = new File(app.getFilesDir(), "gate.json");
        if (!f.isFile()) {
            return;
        }
        try {
            byte[] buf = new byte[(int) f.length()];
            java.io.InputStream in = new java.io.FileInputStream(f);
            try {
                int read = 0;
                while (read < buf.length) {
                    int n = in.read(buf, read, buf.length - read);
                    if (n <= 0) break;
                    read += n;
                }
            } finally {
                in.close();
            }
            JSONObject j = new JSONObject(new String(buf, Charset.forName("UTF-8")));
            watchMinutes = clamp(j.optInt("watch_minutes", watchMinutes), 1, 600);
            dailyLimitMinutes = clamp(j.optInt("daily_limit_minutes", dailyLimitMinutes), 0, 720);
            questionsPerRound = clamp(j.optInt("questions_per_round", questionsPerRound),
                    MIN_QUESTIONS_PER_ROUND, MAX_QUESTIONS_PER_ROUND);
            passPercent = clamp(j.optInt("pass_percent", passPercent), 1, 100);
            extraCap = clamp(j.optInt("extra_cap", extraCap), 0, 10);
            restEveryMinutes = clamp(j.optInt("rest_every_minutes", restEveryMinutes), 0, 600);
            restMinutes = clamp(j.optInt("rest_minutes", restMinutes), 0, 240);
            pin = j.optString("pin", pin).trim();
            grade = j.optString("grade", grade);
            term = j.optString("term", term);
            learnedOrder = clamp(j.optInt("learned_order", learnedOrder),
                    MIN_LEARNED_ORDER, MAX_LEARNED_ORDER);
            String mode = j.optString("pin_mode", pinMode);
            if (!mode.isEmpty()) pinMode = mode;
            pinWithHour = j.optBoolean("pin_with_hour", pinWithHour);
            wakeToHome = j.optBoolean("wake_to_home", wakeToHome);
            JSONArray s = j.optJSONArray("subjects");
            if (s != null) subjects = s;
        } catch (Exception broken) {
            // 坏文件：保持上一次的值
        }
    }

    /**
     * g35：删掉 {@code files/gate.json} 覆盖层，返回是否真的删掉了。
     *
     * <p>为什么要单独给一个方法：{@link #readOverlayFile()} 是在 {@link #loadConfig()} 的
     * <b>最后</b>跑的，同名项会盖掉 {@code gate_cfg} 里的值。所以「恢复默认阈值」只写 prefs
     * 是不够的 —— 设备上只要留着这个文件，家长点完按钮会发现数字没变。规则页的复位按钮和
     * {@code GateCommandReceiver} 的 {@code clear_overlay} 命令做的是同一件事。
     *
     * <p>删完不会自动 {@link #refresh()}：调用方通常紧接着还要写配置，让它一次读完更省事。
     */
    public boolean clearOverlayFile() {
        try {
            File f = new File(app.getFilesDir(), "gate.json");
            return f.isFile() && f.delete();
        } catch (Exception ignored) {
            // 删不掉（权限/占用）就当没删，调用方靠 overlayActiveFile() 回读判断
            return false;
        }
    }

    /** g35：覆盖层文件现在还在不在（删完回读用，别拿 delete() 的返回值当结论）。 */
    public boolean overlayActiveFile() {
        try {
            return new File(app.getFilesDir(), "gate.json").isFile();
        } catch (Exception ignored) {
            return false;
        }
    }

    private void persist() {
        prefs.edit()
                .putLong(KEY_ACCUM, clock.accumulatedMs)
                .putLong(KEY_ELAPSED, clock.settleElapsedMs)
                .putLong(KEY_WALL, clock.settleWallMs)
                .putBoolean(KEY_WATCHING, clock.watching)
                .putBoolean(KEY_QUIZ_PENDING, quizPending)
                .putBoolean(KEY_REST_PENDING, restPending)
                .putLong("rest_accum_ms", restClock.accumulatedMs)
                .putLong("rest_elapsed_ms", restClock.settleElapsedMs)
                .putLong("rest_wall_ms", restClock.settleWallMs)
                .putBoolean("rest_watching", restClock.watching)
                .commit();
    }

    private String adminUrl = "";

    /** 手机管理地址，口令拼在里面，只有过了家长口令才显示。 */
    public String adminUrl() {
        if (adminUrl.isEmpty()) {
            refreshAdminUrl();
        }
        return adminUrl;
    }

    public void refreshAdminUrl() {
        adminUrl = "http://" + LanServer.localIp() + ":" + LanServer.PORT + "/?t=" + adminToken();
    }

    /** 配置改了之后立刻重读（管理端改完马上要看到新值）。 */
    public void refresh() {
        loadConfig();
    }

    /**
     * 家长端口令：2.6.1 安全修复，旧版 6 位 java.util.Random（可预测、永不轮换）。
     * 改成 128bit SecureRandom 的十六进制串，重装不丢。
     */
    public String adminToken() {
        String t = prefs.getString("admin_token", "");
        if (t.length() < 32) {
            byte[] b = new byte[16];
            new java.security.SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) {
                sb.append(String.format("%02x", x));
            }
            t = sb.toString();
            prefs.edit().putString("admin_token", t).commit();
        }
        return t;
    }

    public int watchMinutesValue() {
        return watchMinutes;
    }

    public long accumulatedMs() {
        return clock.accumulatedMs;
    }

    /** 2.1.9：当前是否在计时（看视频中，不是站在桌面）。桌面 HUD 做秒位插值时用。 */
    public boolean watching() {
        return clock.watching;
    }

    public String pinModeName() {
        return pinMode;
    }

    /**
     * g35：给桌面 / 答题页用的「今天已经看了多少分钟」。
     *
     * <p>为什么不用 {@link #watchedMinutes()}：那是**答题计时**（{@code clock.accumulatedMs}，
     * 达标前一直累加，可以跨天），不是家长理解的「今天看了多久」。用户实测原话
     * 「上面的观看时间也不对 应该是当天观看」—— 指的就是这个口径错了。
     *
     * <p>把它单列成方法，是为了让「显示当天时长」只有一个入口：以后谁要显示观看时长，
     * 来这里拿，不要再回去用 {@link #watchedMinutes()}。两者语义不同，混用必错。
     */
    public int todayWatchedMinutes() {
        return todayMinutes();
    }

    /** 2.1.2：今天累计观看的毫秒，给桌面 HUD 显示「X 分 YY 秒」用（跨天自动归零）。 */
    public long todayWatchedMs() {
        String today = LanServer.today();
        if (!today.equals(prefs.getString("today_day", ""))) {
            return 0L;
        }
        return prefs.getLong("today_ms", 0L);
    }

    /** 2.1.2：护眼休息累计毫秒，给桌面 HUD 秒级倒计时用。 */
    public long restAccumulatedMs() {
        return restClock.accumulatedMs;
    }

    /** 2.1.2：口令输错一次后锁定的分钟数（= 当前「看多少分钟答题」阈值）。 */
    public int pinLockMinutes() {
        // 必须与 pinLockMs() 同一口径：下限 1 分钟（完全跟随配置）。2.3.6 与手机端同步下调。
        // 曾经这里是 max(1, watchMinutes)，屏上提示「输错会锁定 1 分钟」，
        // 而真实锁 10 分钟 —— 家长会以为等 1 分钟就能重试，提示与实际不一致。
        return Math.max(1, watchMinutes);
    }

    /** 今天累计看了多少分钟（跨天自动归零）。 */
    public int todayMinutes() {
        String today = LanServer.today();
        if (!today.equals(prefs.getString("today_day", ""))) {
            return 0;
        }
        return (int) (prefs.getLong("today_ms", 0L) / 60_000L);
    }

    /**
     * g35：把「今天已看多少分钟」清零（家长设置 → 规则页 →「恢复默认阈值」用）。
     *
     * <p>{@link #release()} 只清答题计时（{@code clock}），{@code today_ms} 是另一本账
     * （{@link #rollDay(long)} 按天累加），所以复位必须单独清一次，否则屏上「今天已看 N 分钟」
     * 还是旧数字，家长会以为按钮没生效。
     *
     * <p>写的是当天的日期，所以紧接着读 {@link #todayMinutes()} 就是 0，不会因为
     * {@code today_day} 对不上而返回 0 的假象（两者结果一样，但要写对才不会被下一次 rollDay 接错）。
     */
    public void resetTodayMinutes() {
        try {
            prefs.edit().putString("today_day", LanServer.today()).putLong("today_ms", 0L).commit();
        } catch (RuntimeException ignored) {
            // 写不进去只是显示不清零，不阻断复位
        }
    }

    /**
     * g37：回到之前看的应用。答题 / 休息结束（finish）时，把孩子刚才看的应用重新拉起来，
     * 而不是退回我们的桌面 —— 用户实测"看完题 / 休息完又被丢回桌面，视频得重新找"。
     *
     * <p>这个字段<b>不持久化</b>：它只表达"这一轮闸门弹页之前前台是谁"，进程重启就无意义了。
     * 由 {@code GateService} 在 {@code openQuiz()}/{@code openRest()} 前用当时的 {@code front} 写入。
     */
    private String returnPkg = "";
    /**
     * g38：弹页之前前台应用所在的 task id（-1 = 没取到）。
     * 用它把**整个任务栈**带回前台，而不是用 launch intent 重新冷启动那个应用。
     */
    private int returnTaskId = -1;

    /** g37：记录"弹页之前前台是谁"，供结束页时回访。 */
    public void setReturnPkg(String p) {
        if (p != null) {
            returnPkg = p;
        }
    }

    /** g38：记录原应用的 task id，供 moveTaskToFront 精确恢复播放页与进度。 */
    public void setReturnTask(int id) {
        returnTaskId = id;
    }

    /**
     * g39：把前台交还上一次看的应用，并**恢复原来的画面状态**。
     *
     * <p>真机 logcat（2026-11-05 17:03:10 / 17:04:43）两次都是
     * {@code RESUME prev app=com.cibn.tv mode=launch(fallback)}：这台小米 S55 上
     * getRecentTasks / getRunningTasks 拿不到别的 app 的 taskId，g38 只能退回
     * getLaunchIntentForPackage() 冷启动 launcher Activity —— 播放页、进度、
     * 「广告已播完」状态全丢。这正是用户反复说的「不是原状态 / 要重看广告」。
     *
     * <p>现在**绝不再冷启动**：拿得到 taskId 就 moveTaskToFront（整栈带回前台）；
     * 拿不到就什么都不做 —— Quiz/Rest 已跑在 taskAffinity="" 的独立 task 里，
     * 它们 finish() 后系统自然回退到上一个前台 task，也就是原视频 App 的播放页，
     * Activity 栈与播放状态原封不动。日志用 mode=task / mode=natural 区分。
     */
    public void resumePreviousApp(android.content.Context ctx) {
        String pkg = returnPkg;
        int taskId = returnTaskId;
        returnPkg = "";
        returnTaskId = -1;
        if (pkg == null || pkg.isEmpty() || pkg.equals(ctx.getPackageName())) {
            return;
        }
        if (taskId > 0) {
            try {
                android.app.ActivityManager am = (android.app.ActivityManager)
                        ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    am.moveTaskToFront(taskId, 0);
                    android.util.Log.i("GateDiag", "RESUME prev task=" + taskId
                            + " app=" + pkg + " mode=task");
                    return;
                }
            } catch (Throwable t) {
                android.util.Log.w("GateDiag", "RESUME moveTaskToFront fail reason=" + t);
            }
        }
        android.util.Log.i("GateDiag", "RESUME prev app=" + pkg + " mode=natural");
    }

    private void rollDay(long credited) {
        // 2.2.12：跨天把「家长额外放行的额度」清掉，否则昨天的 30 分钟会顺延到今天。
        String today = LanServer.today();
        String stored = prefs.getString("today_day", "");
        boolean newDay = !today.equals(stored);
        long base = newDay ? 0L : prefs.getLong("today_ms", 0L);
        SharedPreferences.Editor e = prefs.edit()
                .putString("today_day", today).putLong("today_ms", base + credited);
        if (newDay) {
            e.putLong("daily_grant_ms", 0L);   // 2.2.12：跨天额度清零
            // 3.9.16：跨天清掉滚动窗口的分钟桶，旧桶不可跨天继承。
            e.putString("window_buckets", "");
            windowBuckets = "";
        }
        e.commit();
    }

    /**
     * 学习模块用：某个知识点当前的错 / 连对 / 是否已掌握（w_、c_、m_ 的只读视图）。
     *
     * <p>学习模块的「掌握度」不另起账本——答对答错都记在 {@link #noteAnswer}，这里只读出来展示。
     * 返回 {@code {wrong, streak, mastered}}，mastered 为 0/1。
     */
    public int[] pointStats(String knowledge) {
        SharedPreferences st = app.getSharedPreferences("gate_stats", Context.MODE_PRIVATE);
        int wrong = knowledge == null ? 0 : st.getInt("w_" + knowledge, 0);
        int streak = knowledge == null ? 0 : st.getInt("c_" + knowledge, 0);
        boolean mastered = knowledge != null && st.getInt("m_" + knowledge, 0) == 1;
        return new int[]{wrong, streak, mastered ? 1 : 0};
    }

    /** 答错≥2 次且还没连对 2 次的知识点，家长端显示"薄弱点"，出题时优先。 */
    public void noteAnswer(String knowledge, String subject, boolean right) {
        if (knowledge == null || knowledge.isEmpty()) {
            return;
        }
        SharedPreferences st = app.getSharedPreferences("gate_stats", Context.MODE_PRIVATE);
        int wrong = st.getInt("w_" + knowledge, 0);
        if (right) {
            int streak = st.getInt("c_" + knowledge, 0) + 1;
            SharedPreferences.Editor e = st.edit().putInt("c_" + knowledge, streak);
            if (wrong >= 2 && streak >= 2) {
                // 2.2.0：以前是把记录整条删掉——「薄弱点消失」了，但家长也看不到
                // 「孩子这周掌握了什么」。现在改成打一个 m_ 标记：从薄弱点列表里移除，
                // 同时计入「已掌握」，周报才有正向可说的东西。
                e.putInt("m_" + knowledge, 1);
                e.remove("w_" + knowledge).remove("c_" + knowledge);
            }
            e.commit();
        } else {
            st.edit().putInt("w_" + knowledge, wrong + 1).putInt("c_" + knowledge, 0).commit();
        }
        // g2.0：答对攒星（答错不扣，别让孩子觉得「越答越亏」）
        if (right) {
            addStar();
        }

        // g37：今日分科统计。复用 LanServer.today() 的"今日"口径（与 today_ms 的 today_day 同逻辑），
        // 跨天自动清。subject 为空不记（避免污染 ans_ 键）。
        if (subject != null && !subject.isEmpty()) {
            SharedPreferences ds = app.getSharedPreferences("gate_day_stats", Context.MODE_PRIVATE);
            if (!LanServer.today().equals(ds.getString("day", ""))) {
                ds.edit().clear().putString("day", LanServer.today()).apply();
            }
            SharedPreferences.Editor de = ds.edit();
            de.putInt("ans_" + subject, ds.getInt("ans_" + subject, 0) + 1);
            if (!right) {
                de.putInt("wrong_" + subject, ds.getInt("wrong_" + subject, 0) + 1);
            }
            de.apply();
        }
    }

    /**
     * g37：今日分科统计。返回 JSONArray，每个元素 {subject, answered, wrong}。
     *
     * <p>同样先按"今日"口径滚动 day（与 {@link #noteAnswer} 同一逻辑）：若存储里的 day 已不是
     * 今天，先清空再置今天的 day，于是读出来全部为 0 —— 空统计 / 跨天直接返回三科全 0，UI 可直渲。
     */
    public org.json.JSONArray todaySubjectStats() {
        SharedPreferences ds = app.getSharedPreferences("gate_day_stats", Context.MODE_PRIVATE);
        String today = LanServer.today();
        if (!today.equals(ds.getString("day", ""))) {
            // g2.0：跨天前先把昨天归档，否则家长永远只能看到「今天」那一行流水账。
            String prevDay = ds.getString("day", "");
            if (!prevDay.isEmpty()) {
                int a = ds.getInt("ans_数学", 0) + ds.getInt("ans_语文", 0) + ds.getInt("ans_英语", 0);
                int w = ds.getInt("wrong_数学", 0) + ds.getInt("wrong_语文", 0) + ds.getInt("wrong_英语", 0);
                int watch = (int) (prefs.getLong("today_ms", 0L) / 60_000L);
                StatsStore.archive(app, prevDay, watch, a, Math.max(0, a - w), w);
            }
            ds.edit().clear().putString("day", today).apply();
        }
        org.json.JSONArray out = new org.json.JSONArray();
        for (String s : new String[]{"数学", "语文", "英语"}) {
            int answered = ds.getInt("ans_" + s, 0);
            int wrong = ds.getInt("wrong_" + s, 0);
            try {
                out.put(new org.json.JSONObject().put("subject", s)
                        .put("answered", answered).put("wrong", wrong));
            } catch (org.json.JSONException ignored) {
                // 构造 JSON 不会失败，但这里兜底以防库异常
            }
        }
        return out;
    }

    /** 2.2.0：已掌握的知识点个数（曾经错≥2 次、之后连对 2 次）。周报用。 */
    public int masteredCount() {
        int n = 0;
        SharedPreferences st = app.getSharedPreferences("gate_stats", Context.MODE_PRIVATE);
        for (String k : st.getAll().keySet()) {
            if (k.startsWith("m_")) {
                n++;
            }
        }
        return n;
    }

    /**
     * 2.2.0：最需要补的知识点，按错题次数降序，最多 n 个。
     *
     * <p>与 {@link #weakPoints()} 的区别：那个是给手机 JSON 接口的原始数据（阈值 2 次），
     * 这个是给人看的一句话，所以取了前几名、按次数排序——家长不需要知道第 8 个薄弱点。
     */
    public String[] topWeakPoints(int n) {
        SharedPreferences st = app.getSharedPreferences("gate_stats", Context.MODE_PRIVATE);
        java.util.List<String[]> rows = new java.util.ArrayList<>();
        for (String k : st.getAll().keySet()) {
            if (!k.startsWith("w_")) {
                continue;
            }
            int c = st.getInt(k, 0);
            if (c >= 2) {
                rows.add(new String[]{k.substring(2), String.valueOf(c)});
            }
        }
        rows.sort((a, b) -> Integer.compare(Integer.parseInt(b[1]), Integer.parseInt(a[1])));
        int take = Math.min(n, rows.size());
        String[] out = new String[take];
        for (int i = 0; i < take; i++) {
            out[i] = rows.get(i)[0];
        }
        return out;
    }

    public JSONArray weakPoints() {
        JSONArray out = new JSONArray();
        SharedPreferences st = app.getSharedPreferences("gate_stats", Context.MODE_PRIVATE);
        for (String k : st.getAll().keySet()) {
            if (!k.startsWith("w_")) {
                continue;
            }
            int n = st.getInt(k, 0);
            if (n >= 2) {
                try {
                    out.put(new JSONObject().put("knowledge", k.substring(2)).put("wrong", n));
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 按实际存储类型读，Integer 被写成 String（或反过来）也不会抛异常打断心跳。 */
    private static Object raw(SharedPreferences p, String key) {
        try {
            return p.getAll().get(key);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    private static int readInt(SharedPreferences p, String key, int fallback, int lo, int hi) {
        Object v = raw(p, key);
        if (v instanceof Number) {
            return clamp(((Number) v).intValue(), lo, hi);
        }
        if (v instanceof String) {
            try {
                return clamp(Integer.parseInt(((String) v).trim()), lo, hi);
            } catch (NumberFormatException bad) {
                // 落到默认值
            }
        }
        return clamp(fallback, lo, hi);
    }

    private static boolean readBoolean(SharedPreferences p, String key, boolean fallback) {
        Object v = raw(p, key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof String) return Boolean.parseBoolean(((String) v).trim());
        return fallback;
    }

    private static String readString(SharedPreferences p, String key, String fallback) {
        Object v = raw(p, key);
        return v == null ? fallback : String.valueOf(v);
    }

    /**
     * g46：只给一次机会——输错一次立刻锁定，锁定「看多久出题」那么多分钟。
     * 用户要求「只能有一次错的机会 错了就锁定需要答题的时长不能再试」。
     * 配合「口令 = 24 小时制 时+分 之和倒序」（每分钟变化），
     * 孩子想靠穷举或偷看一次就长期复用基本不可能。
     */
    private static final int PIN_FAIL_CAP = 1;

    /** 2.4.0：口令容差窗 —— 前 1 分钟 / 当前 / 后 1 分钟（看屏→心算→按键有滞后，
     *  而错一次就锁 10 分钟，没有容差等于「照着屏幕算反而被坑」）。 */
    private static final long[] PIN_TOLERANCE_DELTAS = {-60_000L, 0L, 60_000L};

    /** 锁定多久 = 当前「每看多少分钟出题」的时长，最少 1 分钟。 */
    private long pinLockMs() {
        // 2.3.6：锁定跟随当前观看阈值，下限 1 分钟（完全跟随配置）（原来是 10 分钟硬下限）。
        // 家长反馈「改小了配置锁定还是 10 分钟」——10 分钟下限把人挡住了。
        // 3 分钟的理由：1 位数口令 10 种可能，1 分钟的锁挡不住穷举；3 分钟够。
        return Math.max(1, watchMinutes) * 60_000L;
    }

    public boolean pinLocked() {
        // 2.5.3 真机审计修复：写入用 TrustedClock.now()，读取却用 System.currentTimeMillis()
        // → 两个时钟域混用，改系统时间就能缩短/延长口令锁定。
        // 统一到可信钟（与 notePinFail 同源）。
        return TrustedClock.now() < prefs.getLong("pin_lock_until", 0L);
    }

    public int pinLockSecondsLeft() {
        long left = prefs.getLong("pin_lock_until", 0L) - TrustedClock.now();
        return left > 0 ? (int) (left / 1000L) : 0;
    }

    /**
     * 还能试几次。g46 起 {@link #PIN_FAIL_CAP} = 1 —— 只有一次机会，
     * 输错立刻锁定 {@link #pinLockMinutes()} 分钟，所以这里实际只可能返回 1 或 0。
     *
     * 注意：{@link #notePinFail()} 在命中上限时会把 pin_fails 归零并写锁定时刻，
     * 所以锁定期间这里返回的是满额 1 —— 调用方必须先用 {@link #pinLocked()} 判断，
     * 锁定时不要用这个数去拼"还能再试 N 次"（会说反）。
     */
    public int pinFailsLeft() {
        return Math.max(0, PIN_FAIL_CAP - prefs.getInt("pin_fails", 0));
    }

    public void notePinFail() {
        int n = prefs.getInt("pin_fails", 0) + 1;
        SharedPreferences.Editor e = prefs.edit().putInt("pin_fails", n);
        if (n >= PIN_FAIL_CAP) {
            // 锁定时长按可信时钟累计：改系统时间不能把锁定缩短。
            e.putLong("pin_lock_until", TrustedClock.now() + pinLockMs()).putInt("pin_fails", 0);
        }
        e.commit();
    }

    public void clearPinFails() {
        prefs.edit().putInt("pin_fails", 0).putLong("pin_lock_until", 0L).commit();
    }
}
