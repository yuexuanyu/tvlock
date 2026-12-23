package com.gathin.tvlock.guard;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.gathin.tvlock.domain.GateDecision;

/**
 * 前台服务：每 5 秒推进一次计时。
 *
 * <h3>口径：亮屏即计时</h3>
 * 只看 {@link PowerManager#isInteractive()}，不再判断前台是哪个 App。
 * 这样不需要「使用情况访问」权限，孩子也没法靠换 App 绕过。
 *
 * <p>三种情况不计时：
 * <ol>
 *   <li>屏幕熄灭</li>
 *   <li>家长开了「免打扰」</li>
 *   <li>我们自己的答题页/休息页正在前台（否则答题和休息时间也被算进去）</li>
 * </ol>
 */
public class GuardService extends Service {

    private static final long TICK_MS = 5000L;
    /** 一次能补记的上限，防止跨夜或误算把时长灌爆。 */
    private static final long MAX_CATCHUP_MS = 15L * 60_000L;
    /** 单轮补题上限。玩 2 小时欠 120 道，一次答完不现实，分次补。 */
    private static final int MAX_QUIZ_PER_ROUND = 20;
    /** 常驻状态栏：LOW，不响不震，只显示剩余时长。 */
    private static final String CH_ID = "guard";
    /** 2.4.4 到点提醒：HIGH，会横幅弹出。用户反馈「下拉通知栏才出来」，
     *  根因就是提醒和常驻共用了 LOW 渠道 —— Android 8+ 渠道级别是系统级的，
     *  代码里 setPriority(HIGH) 对 LOW 渠道完全无效。 */
    private static final String CH_ALERT = "guard_alert";
    private static final int NOTI_ID = 1001;
    /** 看门狗间隔：最长 5 分钟无响应就把自己拉起来一次。 */
    /**
     * 看门狗间隔。2.4.1 从 5 分钟缩到 1 分钟：真机上家长的抱怨是「随便用、不限制」，
     * 根因之一是 MIUI 冻住服务后 5 分钟内根本没人计时。缩短到 1 分钟后，
     * 最坏也只是丢约 1 分钟的账（且 tick 回来时会用亮屏事件补记）。
     */
    private static final long WATCHDOG_INTERVAL_MS = 30L * 1000L;

    private Handler handler;
    private int tickCount;
    private volatile boolean remoteBusy;
    private long lastTickAt;
    /** 本次连续熄屏的起点（墙钟）；0 表示屏幕是亮的。 */
    private long screenOffAt;
    /** 墙钟落盘节流计数（每 12 tick ≈ 1 分钟写一次 prefs）。 */
    private int wallWrites;
    private int diagTicks;
    /** 上一次 tick 的墙钟时刻，用于冻结后回算亮屏时长。 */
    private long lastWallMs;
    private PowerManager pm;
    /** 上次刷新的通知文本；相同就不 update，避免每 5 秒闪一次通知栏。 */
    private String lastNotiText;
    private String lastNotiTitle;
    /** 已用分钟数（每变一次刷新一次，保证「N 分钟」不卡住）。 */
    private long lastBucket = -1;
    /** 【P3-b 灰度双跑】领域状态机旁算观察器；只记录分歧，零生产影响。 */
    private final GateDualRun dualRun = new GateDualRun();

    @Override
    public void onCreate() {
        super.onCreate();
        // 2.3.3：崩溃取证。必须在任何可能崩的初始化之前装。
        AppCrash.install(this);
        // 2.2.12：手机端只认时间动态口令，清掉老版本留下的固定口令
        GuardState.clearLegacyPin(this);
        // 交付默认（card-19102c7e）：把测试期留在设备上的短阈值一次性抹回 45/5/30/10，
        // 在服务启动时做一次，幂等；家长改过也不受影响。
        GuardState.applyDeliveryRules(this);
        createChannel();
        // 2.3.1：常驻通知直接显示「还能看多久 / 该歇了」，不再是一句静态说明。
        // 静态文案对家长没有任何价值；剩余时长放在通知栏，不看手机也能一眼知道。
        String boot = notiTitle() + "｜" + notiText();
        lastNotiText = notiText();
        startForeground(NOTI_ID, buildNotification(notiTitle(), lastNotiText));
        pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        handler = new Handler(Looper.getMainLooper());
        lastTickAt = SystemClock.elapsedRealtime();
        lastWallMs = GuardState.now();
        // 题库：先用本地缓存，再后台拉一次（6 小时限频，失败静默）
        QuestionBank.setRemote(QuizSync.loadCached(this));
        QuestionBank.setGrade(GuardState.grade(this));
        QuestionBank.setSubjects(GuardState.subjects(this));
        QuestionBank.setMaxOrder(GuardState.learnedOrder(this));
        // 账号级统一配置：登录过就在后台拉一次，覆盖本地规则（服务端为准）
        if (ConfigSync.loggedIn(this)) {
            new Thread(() -> {
                String err = ConfigSync.pull(this);
                if (err != null) {
                    android.util.Log.w("Guard", "配置同步失败: " + err);
                }
            }, "cfg-sync").start();
        }
        QuizSync.requestSync(this, false);
        catchUpAfterRestart();
        handler.post(ticker);
        startTickerWatchdog();      // 2.9.14：独立看门狗，防 ticker 被 MIUI 冻结
        // 看门狗：国产 ROM（小米 MIUI 等）会杀后台服务，杀掉后计时就停了，孩子能一直刷抖音不弹题。
        // 用 AlarmManager 每 5 分钟把自己拉起来一次；系统杀进程时 onDestroy 不一定跑，
        // 所以这里只挂不撤（撤的动作放在家长「关闭知守守护」时）。
        scheduleWatchdog();
    }

    /**
     * 看门狗：注册一个周期性闹钟，到点若本服务不在就重新拉起。
     * 用 {@code getForegroundService} 而不是普通 {@code getService}，否则 Android 8+
     * 在后台启动会抛异常。闹钟在家长「关闭知守守护」时由 {@link #cancelWatchdog} 撤掉。
     */
    private void scheduleWatchdog() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            Intent i = new Intent(this, GuardService.class);
            PendingIntent pi = PendingIntent.getForegroundService(this, 7, i,
                    PendingIntent.FLAG_IMMUTABLE);
            // 2.9.32：精确闹钟要权限（Android 12+）。以前没声明 SCHEDULE_EXACT_ALARM，
            // setExactAndAllowWhileIdle 直接抛 SecurityException 被吞 —— 看门狗
            // 从未真正注册，ticker 冻死后无人唤醒。
            // 现在运行时判断：有权限用精确闹钟；没有就降级到非精确（标准 API，
            // 各品牌 ROM 都支持），保证"至少能注册"，不因权限缺失而完全失效。
            long trigger = SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS;
            boolean exact = false;
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                try {
                    exact = am.canScheduleExactAlarms();
                } catch (Throwable ignored) {
                }
            } else {
                exact = true;                 // Android 11 及以下无需该权限
            }
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi);
                Log.i("Guard", "无精确闹钟权限，已降级为非精确看门狗");
            }
        } catch (Throwable t) {
            android.util.Log.w("Guard", "看门狗注册失败", t);
        }
    }

    /** 家长「关闭知守守护」时撤掉看门狗，否则会被闹钟反复拉起。 */
    public static void cancelWatchdog(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            PendingIntent pi = PendingIntent.getForegroundService(ctx, 7,
                    new Intent(ctx, GuardService.class), PendingIntent.FLAG_IMMUTABLE);
            am.cancel(pi);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 2.9.14：ticker 看门狗。
     *
     * <p>真机事故：GuardService 明明 isForeground=true 活着，但 ticker 停止调度
     * （logcat 里状态日志 6 分钟没打、本轮剩=0s 却完全不弹题）。
     * MIUI 会冻结 Handler 的回调队列，而 ticker 的"卡死自愈"依赖 ticker 自己跑，
     * 它一旦被冻就永远醒不过来 —— 死锁。
     *
     * <p>这里用**另一个 Handler 线程**独立巡检：每 10 秒看一次 ticker 上次活动时间，
     * 超过 30 秒没动就强制 removeCallbacks + 重新 post，把链条重新接上。
     */
    // 2.9.16：**看门狗必须在独立线程**。
    // 2.9.14 的看门狗用了 Looper.getMainLooper()——和 ticker 同一个主线程，
    // MIUI 冻结主线程消息队列时两者一起冻，看门狗根本没机会跑（真机日志：
    // 状态日志停了 2 分钟，看门狗一条日志都没有）。现在改用独立 HandlerThread。
    private final android.os.HandlerThread watchdogThread =
            new android.os.HandlerThread("guard-watchdog");
    private final android.os.Handler watchdog;
    private static final long WATCHDOG_MS = 10_000L;
    private static final long TICKER_DEAD_MS = 30_000L;
    {
        watchdogThread.start();
        watchdog = new android.os.Handler(watchdogThread.getLooper());
    }

    private final Runnable watchdogTick = new Runnable() {
        @Override
        public void run() {
            try {
                long since = GuardState.now() - lastTickerWall;
                if (since > TICKER_DEAD_MS) {
                    Log.w("Guard", "ticker 已停 " + (since / 1000) + "s，看门狗重启");
                    if (handler != null) {
                        handler.removeCallbacks(ticker);
                        // 重置基准，避免重启后被当成"冻结很久"而一次补记一大段
                        lastTickAt = SystemClock.elapsedRealtime();
                        lastWallMs = GuardState.now();
                        lastTickerWall = GuardState.now();
                        // ticker 必须回到主线程 Handler（CameraX/通知都要求主线程）
                        new android.os.Handler(android.os.Looper.getMainLooper())
                                .post(ticker);
                    }
                }
            } catch (Throwable t) {
                Log.w("Guard", "watchdog failed", t);
            }
            watchdog.postDelayed(this, WATCHDOG_MS);
        }
    };

    private void startTickerWatchdog() {
        watchdog.removeCallbacks(watchdogTick);
        watchdog.postDelayed(watchdogTick, WATCHDOG_MS);
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            try {
                onTick();
            } catch (Throwable t) {
                android.util.Log.w("Guard", "tick failed", t);
            }
            // 通知栏跟着状态走：onTick 里有一堆提前 return，统一放在这里刷，
            // 免得每条分支都写一次（漏一条就变成「数字卡住不动」）。
            lastTickerWall = GuardState.now();
            try {
                refreshNotification();
            } catch (Throwable ignored) {
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    /**
     * 进程被杀后重启的补记（2.2.20）。
     *
     * <p>真机现象：MIUI 把服务冻死/杀掉，重启后 {@code lastTickAt} 归零，冻结那几分钟
     * 既不计入「已用」也不推进「距下次休息」——家长看到的就是「随便用、根本不限时」。
     * 冻结期间的 {@code SIGSTOP} 已被系统判死（真机 75 秒时进程消失、看门狗 09:54:19 拉起），
     * 所以跨重启必须落盘：用 prefs 里的 `last_tick_wall` 到现在的**亮屏区间**补账。
     * <p>跳过 1 分钟以内的重启（正常 stop/start、升级安装），避免重复计数。
     */
    private void catchUpAfterRestart() {
        long last = GuardState.lastTickWall(this);
        long now = GuardState.now();
        long gap = now - last;
        // 未同意隐私 / 开关关着 / 时钟回拨 / 首次安装：都不补。
        if (last <= 0L || gap < 60_000L || gap > 24L * 3_600_000L
                || ConsentSync.needsConsent(this) || !GuardState.enabled(this)) {
            GuardState.setLastTickWall(this, now);
            return;
        }
        long screenOn = GameWatcher.screenOnMs(this, last, now);
        long delta = screenOn >= 0L ? Math.min(screenOn, MAX_CATCHUP_MS) : Math.min(gap, MAX_CATCHUP_MS);
        GuardState.addUsedMs(this, delta);
        GuardState.setLastTickWall(this, now);
        Log.i("Guard", "重启补记 空档 " + (gap / 1000) + "s，补记 " + (delta / 1000) + "s"
                + (screenOn >= 0L ? "（亮屏回算）" : "（按间隔回退）"));
    }

    private void onTick() {
        // 2.2.8：分两种时间用，别混。
        //   now     —— 墙钟口径（游戏起止、结算），必须用可信时钟，改系统时间不算数；
        //   tickAt  —— 单调时钟（两次 tick 的间隔），用 elapsedRealtime，改时间也不会算出离谱的 delta。
        long now = GuardState.now();
        long tickAt = SystemClock.elapsedRealtime();
        // 2.4.1：服务被冻结过（Doze / MIUI 清理 / 游戏加速）时，tick 之间会空出几十秒到几十分钟。
        // 原来 Math.min(gap, TICK_MS*3) 一次最多补 15 秒，等于把中间那段观看全丢了。
        // 现在用使用情况事件的亮屏区间回算，拿不到事件才退回「按间隔补，封顶 15 分钟」。
        // 2.9.1：家长刚放行时，把 tick 基准拉到现在，避免把放行前的时间补记回来
        long resetAt = GuardState.restResetAt(this);
        if (resetAt > 0 && resetAt > lastWallMs) {
            lastTickAt = tickAt;
            lastWallMs = resetAt;
        }
        long gap = tickAt - lastTickAt;
        long delta;
        if (gap > TICK_MS * 3) {
            long screenOn = GameWatcher.screenOnMs(this, lastWallMs, now);
            delta = screenOn >= 0L ? Math.min(screenOn, MAX_CATCHUP_MS) : Math.min(gap, MAX_CATCHUP_MS);
            Log.i("Guard", "tick 空档 " + (gap / 1000) + "s，补记 " + (delta / 1000) + "s"
                    + (screenOn >= 0L ? "（亮屏回算）" : "（按间隔回退）"));
        } else {
            delta = gap;
        }
        lastTickAt = tickAt;
        lastWallMs = now;
        // 每分钟落一次盘即可：跨重启补记只需要「上次结清时刻」的近似值。
        if (++wallWrites % 12 == 0) {
            GuardState.setLastTickWall(this, now);
            // 2.3.2：心跳。家长在自检页看到「X 秒前」就能判断服务到底有没有在跑，
            // 不用连电脑看 logcat——这是「从来不提醒」最常见的第一层原因。
            GuardState.heartbeat(this);
        }

        // 每 12 个 tick（约 1 分钟）打一行状态：售后排障时不用连电脑猜结构，
        // 直接看 logcat 就知道是「没同意隐私 / 开关关了 / 计时没走 / 前台不认识」。
        if (++diagTicks % 12 == 0) {
            Log.i("Guard", "状态 开关=" + GuardState.enabled(this)
                    + " 待同意=" + ConsentSync.needsConsent(this)
                    + " 已用=" + (GuardState.usedMs(this) / 60_000L) + "min"
                    + " 本轮剩=" + (GuardState.leftMs(this) / 1000L) + "s"
                    + " 识别前台=" + ((GameWatcher.foreground(this) == null)
                            ? "?" : GameWatcher.foreground(this).pkg)
                    // 2.9.66：无障碍是"顶起答题页"的第二道保险，也是前台识别的
                    // 权威数据源。重装 APK / 系统省电清权限后它会静默掉线，
                    // 表现为"到点不弹题"却查不出原因。必须进状态日志。
                    + " 无障碍=" + (QuizAccessibilityService.isReady() ? "在线" : "掉线!"));
            // 掉线时写进家长自检页，让家长/售后不用连电脑就能发现
            if (!QuizAccessibilityService.isReady()) {
                GuardState.setQuizFailReason(this,
                        "无障碍服务已掉线：到设置 → 无障碍 → 知守，重新打开"
                                + "（重装 App 后必须手动重开）");
            }
        }

        // P0-2：未获监护人同意前，不处理儿童个人信息（不计时、不识别游戏、不弹题）。
        if (ConsentSync.needsConsent(this)) {
            return;
        }

        if (!GuardState.enabled(this)) {
            return;
        }
        // 每 30 秒（6 个 tick）跟服务端对一次：报状态 + 取远程命令。
        // 放在「免打扰」判断之前 —— 被暂停时家长更需要能远程恢复。
        if (++tickCount % 6 == 0 && !remoteBusy && ConfigSync.loggedIn(this)) {
            remoteBusy = true;
            new Thread(() -> {
                try {
                    RemoteSync.poll(GuardService.this);
                } catch (Throwable ignored) {
                } finally {
                    remoteBusy = false;
                }
            }, "remote-poll").start();
        }

        // 2.9.17：**家长界面暂停要以"真实前台"为准**。
        // 真机事故：parentUiPaused 卡在 true（MIUI PiP/多窗口下 MainActivity 的
        // onPause 没回调），前台明明是 B 站，计时却被永久跳过，本轮剩 49s 四分钟不动。
        GameWatcher.Info fgCheck = GameWatcher.foreground(this);
        if (GuardState.parentUiPaused(this)) {
            // 2.9.19：**UsageStats 在 MIUI PiP 下会骗人**（刚打开过 App 后，
            // 它记的最近事件还是知守），光靠它判断"前台是不是我"会一直返回 true。
            // 再加一条本地证据：MainActivityGate 记录自己的 Activity 是否真的 RESUMED。
            // 只有"UsageStats 说是我"**且**"我的 Activity 真的在前台"才算家长在配置。
            boolean usageSaysMine = fgCheck != null
                    && fgCheck.pkg.startsWith(getPackageName());
            boolean activityReallyFront = MainActivityGate.isParentUiReallyVisible();
            // active 是引用计数，MIUI 强杀/崩溃时 onPause 不回调会泄漏（永远 >0）。
            // 如果计数超过 60 秒没有任何 onResume/onPause 变化，且 UsageStats
            // 也说前台不是我们，就判定为泄漏，强制归零。
            // 真机坑：MIUI 下 UsageStats 也说前台是 com.ts.guard（识前台=com.ts.guard），
            // 所以不能拿 usageSaysMine 当"没泄漏"的证据。
            // 只要 active>0 但 60 秒没有任何生命周期变化，就视为泄漏并归零 ——
            // 真实家长在配置页静止 60 秒也不会有变化，但那种情况宁可恢复计时
            // （顶多家长设置时弹一次题），也不能让计时永久停摆。
            if (activityReallyFront
                    && System.currentTimeMillis() - MainActivityGate.lastChangeAt() > 60_000L) {
                MainActivityGate.forceReset();
                activityReallyFront = false;
                GuardState.setParentUiPaused(this, false);
                Log.w("Guard", "MainActivityGate 引用计数泄漏（60s无变化），已强制归零恢复计时");
            }
            if (!usageSaysMine || !activityReallyFront) {
                GuardState.setParentUiPaused(this, false);   // 清掉陈旧标志
                Log.w("Guard", "家长界面标志陈旧（usage="
                        + (fgCheck == null ? "?" : fgCheck.pkg)
                        + " activityFront=" + activityReallyFront + "），已恢复计时");
            }
        }
        if (GuardState.paused(this)) {
            noteSkip(GuardState.parentUiPaused(this) ? "家长界面在前台，暂停计时"
                    : "免打扰中");
            return;
        }
        // 2.9.68：**闯关进行中** —— 知守不弹、观看时长不累计，
        // 但**休息计时照常进行**（用户明确要求：闯关时护眼/休息仍生效）。
        // 因此这里只跳过"计时累计"和下面的"到点弹题"，绝不 return 掉休息分支。
        final boolean inChallenge = ChallengeGate.isActive();
        // 2.9.69：只要在闯关态就刷新心跳，避免孩子答一道难题超过10分钟
        // 被误判为"僵尸标记"而突然弹出知守。
        if (inChallenge) {
            ChallengeGate.heartbeat();
        }
        if (inChallenge) {
            noteSkip("闯关中，暂停知守（护眼继续）");
        }
        if (pm != null && !pm.isInteractive()) {
            // 熄屏也算休息：连续熄屏 ≥5 分钟就把休息计时清零（孩子确实放下手机了）。
            // 不这样做的话，一天里断断续续的碎片使用会一直攒着，最终在家长没预期的时刻弹休息页。
            if (screenOffAt == 0L) {
                screenOffAt = now;
            }
            return;                       // 屏幕熄灭
        }
        if (screenOffAt > 0L) {
            if (now - screenOffAt >= 5L * 60_000L) {
                GuardState.resetRest(this);
                Log.i("Guard", "熄屏 " + ((now - screenOffAt) / 60_000L) + " 分钟，休息计时清零");
            }
            screenOffAt = 0L;
        }
        // 2.6.4：先清掉「已脱离窗口」的僵尸浮层，否则 isShowing 恒真、
        // 计时被永久跳过、再也不弹题（真机实测症状）。
        QuizOverlay.reapIfDead();
        // 4.1.7：答题 Activity 层若已有活实例正在显示，就不计时也不再弹题。
        // 旧实现只看 overlay，Activity 层活着时每 5s tick 仍会走弹题逻辑，
        // 三通道（a11y + startActivity + fullScreenIntent）反复顶起 singleTask 实例，
        // 触发 onCreate 重置进度 → 用户看到"答一道就闪退重开、又从头答"。
        if (QuizActivity.isOpenActive()) {
            noteSkip("答题页(Activity)正在显示");
            return;
        }
        if (QuizOverlay.isShowing() || RestOverlay.isShowing()
                || WindowLockOverlay.isShowing()) {
            noteSkip("答题/休息/窗口锁定页正在显示");
            return;                       // 这些全屏页挡着，不计时
        }

        // 豁免应用（如网课）：前台是豁免 App 时，不计时、不弹题、不弹休息。
        // 需要「使用情况访问」权限才能识别前台；没授权时 foreground 返回 null，等于不豁免。
        GameWatcher.Info fgNow = GameWatcher.foreground(this);
        if (fgNow != null && !GameWatcher.isIgnorable(fgNow.pkg)
                && GuardState.isExempt(this, fgNow.pkg)) {
            // 2.4.2：豁免 App 也要留证词，否则家长看到「看视频不弹题」无从查起
            noteSkip("前台是豁免应用 " + fgNow.pkg);
            return;
        }

        // ── 2.2.5 游戏分支 ──────────────────────────────────
        // 两种模式：
        //   管控开 → 和普通使用一样拦，到点弹题，并尽量把游戏顶掉
        //   管控关 → 不拦，只记游戏时长；退出游戏时按「每满 1 分钟 = 1 题」结算
        GameWatcher.Info fg = GameWatcher.foreground(this);
        boolean inGame = fg != null && fg.isGame && !GameWatcher.isIgnorable(fg.pkg);
        boolean caughtUp = false;   // 开模式退出时已补记过时长，别再重复加

        if (inGame) {
            GuardState.setGamePkg(this, fg.pkg);
            // 记「进入游戏」的时刻。MIUI 游戏加速会把本服务冻住，游戏期间 tick 不跑，
            // 所以时长一律用墙钟差算，不靠累加。
            if (GuardState.gameStartMs(this) == 0L) {
                GuardState.setGameStartMs(this, now);
            }
            GuardState.setGameMs(this, now - GuardState.gameStartMs(this));
            if (!GuardState.gameControl(this)) {
                GuardState.addUsedMs(this, delta);
                noteSkip("游戏管控关闭，时长记着、退出后补题");
                return;                   // 关模式：不拦，退出时结算欠题
            }
            // 开模式：继续往下走正常计时/弹题。服务没被冻时能中途拦下来；
            // 被冻住了下面退出时还有兜底（补记使用时长）。
        } else {
            String lastPkg = GuardState.gamePkg(this);
            long gameStart = GuardState.gameStartMs(this);
            if (!lastPkg.isEmpty() && gameStart > 0L) {
                long played = Math.max(0L, now - gameStart);
                GuardState.setGamePkg(this, "");
                GuardState.setGameStartMs(this, 0L);
                GuardState.resetGameMs(this);
                if (GuardState.gameControl(this)) {
                    // 开模式的兜底：MIUI 把服务冻住时中途拦不住，退出时把这段时间
                    // 一次性补进使用时长，让下面的「到点弹题」立刻触发。
                    // 这样「管控开」最差也等价于「退出时结算」，不会白玩。
                    GuardState.addUsedMs(this, played);
                    caughtUp = true;
                } else {
                    // 关模式：按家长配的比例换算欠题（默认 1 分钟 1 道）
                    int owed = GuardState.gameMinutesToQuestions(this, played);
                    if (owed > 0) {
                        GuardState.addGameDebt(this, owed);
                    }
                }
            }
            String debtPkg = GuardState.gamePkg(this);
            if (debtPkg.isEmpty() && !GuardState.gameControl(this) && GuardState.gameDebt(this) > 0) {
                int added = GuardState.gameDebt(this);
                if (added > 0) {
                    // 一次答 100 多道不现实，按每轮最多 20 道分次补，剩下的继续挂着。
                    // 注意顺序：先弹浮层，弹成功了才扣欠题。否则浮层权限没了的时候
                    // 欠题会被白白清零，孩子一次都不用答。
                    int total = GuardState.gameDebt(this);
                    int round = Math.min(total, MAX_QUIZ_PER_ROUND);
                    GuardState.setReturnPkg(this,
                        GameWatcher.foreground(this) == null ? ""
                                : GameWatcher.foreground(this).pkg);
                if (QuizOverlay.show(this, round)) {
                        GuardState.setGameDebt(this, total - round);
                    } else {
                        notifyQuizDebt(round);   // 弹不出来就留着，等下次
                    }
                    return;
                }
            }
        }

        // 2.9.68：闯关是学习不是"看视频"，不累计观看时长；
        // 但 lastTickAt 已在上面推进，退出闯关后不会被一次性补算进来。
        // 3.9.2：挣时长模式下，亮屏时间在答题时**不扣**（StudyOnTV 的核心正反馈），
        // 只有真的切到受控应用才从余额里花。
        if (!caughtUp && !inChallenge) {
            if (GuardState.earnMode(this)) {
                GuardState.addEarnTodayUsedMs(this, delta);
                // 4.4.16：挣时长模式不再调 addUsedMs，而 K_REST_MS 只挂在 addUsedMs 里，
                // 休息倒计时会被冻结；单独补推进休息累计。
                GuardState.addRestMs(this, delta);
            } else {
                GuardState.addUsedMs(this, delta);
            }
        } else if (!caughtUp && inChallenge) {
            // 4.4.16：闯关时观看时长不累计（护眼/学习不算使用时长），但休息计时照常，
            // 否则 rest_acc_ms 冻结，「闯关时护眼继续」的承诺实际不成立
            // （2026-12-23 phone-timer 运行时复核发现）。
            GuardState.addRestMs(this, delta);
        }

        // 到点弹题（3 秒防抖，避免连续弹）
        // 2.9.68：闯关中不弹知守（改成跳过整段），但休息分支在下面照常执行。
        // 3.9.2：挣时长模式下弹题判据用 quotaLeftMs（余额可能为 0，此时该锁），
        // 固定模式等价于原来的 leftMs。
        // 【P3-c 真切换】判定唯一来源 = 领域状态机（6144 穷举对拍 + 30 golden + 双跑 0 分歧验证）。
        // decide() 无条件计算，不受日志开关门控；副作用（浮层/通知/落盘）仍留在各 case 内原样执行。
        GateDecision decision = dualRun.decide(now,
                MainActivityGate.isParentUiReallyVisible(),
                WindowLockOverlay.justReleased(),  // 窗口锁 8 秒抑制期（独立信号）
                RestOverlay.justReleased(),        // 休息 10 秒抑制期（独立信号）
                inChallenge,
                GuardState.scheduleLockedNow(this),
                GuardState.windowExceeded(this),
                GuardState.windowReleaseActive(this),
                GuardState.quotaLeftMs(this),
                GuardState.restLeftMs(this),
                GuardState.lastQuizMs(this));
        // 无条件清理副作用：原 if 链在判定前就会撤掉「已不满足条件」的浮层，
        // 与本轮最终决策无关，必须提到 switch 之前（放进 case 会在条件成立时
        // 错误地不清理，浮层残留）。
        boolean scheduleLockNow = GuardState.scheduleLockedNow(this);
        if (!scheduleLockNow) {
            QuizOverlay.hideScheduleLock();   // 3.9.4：时段恢复后撤掉锁定浮层
        }
        boolean windowLockNow = GuardState.windowExceeded(this);
        if (!windowLockNow || GuardState.windowReleaseActive(this)) {
            WindowLockOverlay.hide();
        }
        switch (decision) {
            case SCHEDULE_LOCK:
            if (scheduleLockNow && !inChallenge
                    && now - GuardState.lastQuizMs(this) > 3000L) {
                long nextAt = GuardState.nextAllowedAt(this);
                GuardState.markQuiz(this);
                boolean ovOk = Settings.canDrawOverlays(this)
                        && QuizOverlay.showScheduleLock(this, nextAt);
                if (!ovOk) {
                    notifyQuizFullScreen();
                }
                GuardState.setQuizFailReason(this, ovOk ? "时段控制：超出允许时段"
                        : "时段控制：无悬浮窗权限，仅答题页");
                dualRun.note(GateDecision.SCHEDULE_LOCK);
                return;
            }
                break;
            case WINDOW_LOCK:
            // 4.3.0：滚动窗口观看超限 —— 硬锁，不答题解锁，只等窗口恢复或家长 PIN 放行。
            // 优先级与时段锁同级（硬规则），放在额度弹题之前。
            // 浮层的无条件清理已提到 switch 之前；这里 decision=WINDOW_LOCK 意味着
            // windowLock 成立且未放行，故只需判 show（不再重复 hide）。
            boolean windowLock = GuardState.windowExceeded(this);
            if (windowLock && !inChallenge
                    && !WindowLockOverlay.justReleased()
                    && !MainActivityGate.isParentUiReallyVisible()) {
                long recoverAt = GuardState.windowRecoverAt(this);
                boolean shown = Settings.canDrawOverlays(this)
                        && WindowLockOverlay.show(this, recoverAt);
                pauseMedia();   // 把正在播放的视频先停掉
                GuardState.setQuizFailReason(this, shown ? "滚动窗口超时：等窗口恢复或家长放行"
                        : "滚动窗口超时：无悬浮窗权限");
                if (!shown) {
                    notifyQuizFullScreen();   // 无悬浮窗权限时用全屏 Activity 兜底
                }
                noteSkip("滚动窗口超限，硬锁等待恢复");
                dualRun.note(GateDecision.WINDOW_LOCK);
                return;
            }
                break;
            case QUIZ:
            case QUIZ_DEFERRED:
            if (GuardState.quotaLeftMs(this) <= 0L && !inChallenge) {
                // P3-b：防抖是否通过要在 markQuiz 刷新 lastQuizMs 之前判（与领域快照同口径）。
                boolean quizFired = now - GuardState.lastQuizMs(this) > 3000L;
                if (quizFired) {
                    GuardState.markQuiz(this);
                    if (inGame) {
                        forceStopGame(fg.pkg);   // 游戏场景额外把它顶掉
                    }
                    // 2.4.2 修「看视频经常不弹题」：
                    // 旧代码 selfInForeground() 直接 return，而它靠 queryEvents 的
                    // MOVE_TO_FOREGROUND 兜底 lastUsedPackage() 判断前台——视频 App
                    // 长时间停在前台没有新事件时，经常误判成「我们自己在前台」，
                    // 到点就静默跳过，家长看到的正是不弹题。
                    // 现在改成：只有在**确证**本 App 的 Activity 真的在前台（有可见窗口、
                    // 且不是靠 UsageStats 猜的）时才延后，其余一律弹。
                    // 2.9.42：判断已完全移进 MainActivityGate.isParentUiReallyVisible()，
                    // 它只看本 App Activity 的生命周期 + 8 秒新鲜度，**不再读 UsageStats**。
                    // 真机事故根源就是读了 UsageStats：视频进小窗后手动切全屏时，
                    // UsageStats 仍返回知守包名，误判"家长在前台"→ 到点不弹题。
                    if (MainActivityGate.isParentUiReallyVisible()) {
                        Log.i("Guard", "家长界面在前台，本轮延后弹题");
                        dualRun.note(GateDecision.QUIZ_DEFERRED);  // 配额分支消费本 tick 但延后（L629 return）
                        return;
                    }
                    GameWatcher.Info cur = GameWatcher.foreground(this);
                    GuardState.setReturnPkg(this, cur == null ? "" : cur.pkg);
                    boolean fullscreen = isLandscapeFullscreen();
                    boolean inGameNow = cur != null && cur.isGame;
                    // 2.4.8：横屏全屏（视频/游戏）下浮层会被 Surface 盖住，且
                    // Android 10+ 禁止后台 Service 直接 startActivity（旧版
                    // launchQuizActivity/forceStopGame 都因此静默失效）。
                    // 唯一允许后台顶起 Activity 的通道是通知的 setFullScreenIntent。
                    // 统一走它：先收掉浮层，再发带全屏意图的 HIGH 通知，
                    // 系统会直接把 QuizActivity 盖到全屏播放器之上。
                    // 2.9.4：**横屏/游戏场景也优先用 overlay**。
                    // 旧逻辑认为"横屏全屏下浮层会被 Surface 盖住"，所以主动 hide 掉改走
                    // Activity —— 但 Activity 层级低于画中画小窗，孩子点一下小窗就能
                    // 放大回去继续看（真机复现：B 站 PiP 绕过答题）。
                    // TYPE_APPLICATION_OVERLAY 的层级**高于 PiP 小窗**，能真正盖住，
                    // 所以现在只要拿到悬浮窗权限就用 overlay；真的 show 失败才退回 Activity。
                    // 2.9.5：**双层保障**（用户直接要求，不再二选一）。
                    //   第 1 层：QuizOverlay —— TYPE_APPLICATION_OVERLAY，层级高于 PiP 小窗，
                    //            能盖住悬浮窗，孩子无法点小窗放大绕过。
                    //   第 2 层：QuizActivity —— 通过无障碍/通知顶起，保证有完整交互页面。
                    // 两层同时上：overlay 负责"挡住"，Activity 负责"能答题"，
                    // 任一被 ROM 限制住，另一层仍在。
                    pauseMedia();                 // 2.9.7：先把视频暂停，再弹题
                    // 2.9.32：**去掉 HOME**。真机实测证明：Android 12+ 按 HOME 正是
                    // 视频 App 进入画中画(PiP)的触发器 —— HOME 把视频踢后台的同时，
                    // 系统让它变成小窗，反而制造了"小窗绕过答题"。
                    // 正解：不 HOME，用 TYPE_APPLICATION_OVERLAY 全屏盖住视频
                    //（悬浮窗层级高于普通应用窗口，且不触发 PiP），再叠加 Activity。
                    // 这是所有 Android 版本的标准做法，不依赖任何厂商特性。
                    boolean canOverlay = Settings.canDrawOverlays(this);
                    boolean overlayOk = false;
                    if (canOverlay) {
                        overlayOk = QuizOverlay.show(this);
                        if (!overlayOk) {
                            Log.w("Guard", "overlay 层失败：" + QuizOverlay.lastError());
                        }
                    }
                    // Activity 层始终也上（overlay 成功也上，形成双层）
                    notifyQuizFullScreen();
                    GuardState.setQuizFailReason(this, overlayOk
                            ? "双层：overlay + 答题页"
                            : (canOverlay ? "overlay 失败，仅答题页" : "无悬浮窗权限，仅答题页"));
                }
                // 防抖通过且已实际弹题 → QUIZ；防抖未过（跳过整段）→ QUIZ_DEFERRED。
                // 家长前台分支上面已 note(QUIZ_DEFERRED) 并 return，这里 note 幂等不会重复。
                dualRun.note(quizFired ? GateDecision.QUIZ : GateDecision.QUIZ_DEFERRED);
                return;
            }
                break;
            case REST:
            // 到点强制休息
            long restLeft = GuardState.restLeftMs(this);
            // 2.8.30：家长刚放行的 5 秒内不要再弹休息页
            // （否则放行后立刻被重建，看起来就是「输了口令还卡在休息页」）
            if (restLeft == 0L && !RestOverlay.justReleased()) {
                // 2.9.32：不 HOME（会触发视频 PiP），只用全屏 overlay 遮挡。
                // 休息页本身是全屏遮挡，孩子看不了视频，不必额外暂停音频轨道。
                boolean shown = RestOverlay.show(this);
                // 2.9.32：去掉 `|| isLandscapeFullscreen()` —— 旧逻辑只要横屏就把
                // 刚显示的休息页立刻 hide 掉，是"看到一半又没"的确定性 bug。
                // 现在只有真正显示失败才走通知兜底。
                if (!shown) {
                    notifyRest();
                }
                dualRun.note(GateDecision.REST);
            }
                break;
            case ALLOW:
            default:
                dualRun.note(GateDecision.ALLOW);   // 四门禁全清，记一次供自检统计
                break;
        }

    }

    /**
     * 2.4.2：把「这一轮为什么不弹题」记下来，家长在自检页能直接看到。
     * 只在原因变化时落盘，避免每 5 秒写一次 prefs。
     */
    private String lastSkipReason = "";

    private int skipTicks = 0;

    private void noteSkip(String reason) {
        // 2.9.64：排障期加一条低频诊断（每 6 tick 约 30 秒），
        // 否则同一原因被限流后完全静默，分不清"没跑"还是"一直跳过"。
        if (++skipTicks % 6 == 0) {
            Log.i("Guard", "skip(持续): " + reason);
        }
        if (reason.equals(lastSkipReason)) {
            return;
        }
        lastSkipReason = reason;
        GuardState.setQuizFailReason(this, "未弹题原因：" + reason);
        Log.i("Guard", "skip: " + reason);
    }

    /** 当前是否横屏（全屏视频几乎都是横屏）。 */
    private boolean isLandscapeFullscreen() {
        try {
            // 2.9.29：MIUI 下 getRealSize 和 Configuration.orientation 都恒为竖屏，
            // 只有 Display.getRotation() 正确报横屏 —— 必须优先用它。
            android.view.Display d = ((android.view.WindowManager)
                    getSystemService(WINDOW_SERVICE)).getDefaultDisplay();
            int rot = d.getRotation();
            return rot == android.view.Surface.ROTATION_90
                    || rot == android.view.Surface.ROTATION_270;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 2.4.8：用 fullScreenIntent 顶起答题页。
     *
     * <p>为什么不能直接 startActivity：Android 10（API 29）起限制后台应用
     * 启动 Activity，Service 里的 startActivity 会被系统静默丢弃 —— 这正是
     * 「横屏全屏看视频/玩游戏时弹不出来」的根因，也是当年 forceStopGame
     * 里那个 HOME 跳转没真正生效的原因。
     * 系统的例外通道是 HIGH 通知配 setFullScreenIntent（来电/闹钟机制），
     * 它会把目标 Activity 直接推到前台，能盖在任何全屏播放器之上。
     */
    /**
     * 2.9.7：暂停正在播放的视频/音乐。
     *
     * <p>用户要求：弹题时把视频暂停，不然孩子"一边看一边答题"（甚至遮罩挡不住
     * 音频，声音还在放）。用 {@link AudioManager#dispatchMediaKeyEvent} 发一个
     * 媒体暂停键——这是公开 API，不需要额外权限，也不需要无障碍，
     * 当前持有媒体焦点的播放器会响应。
     *
     * <p>只在**弹题/休息**时调用；学生答完不会自动续播（需要自己点播放），
     * 这是刻意的：避免"刚答完就自动继续看"。
     */
    private void pauseMedia() {
        // 2.9.15：已经暂停过就不再重复发暂停键（避免答完恢复后又被休息暂停）
        if (GuardState.mediaPaused(this)) {
            Log.i("Guard", "媒体已暂停，跳过重复暂停");
            return;
        }
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            // 只有在真的有音频在放时才发暂停键，避免给"没在播放"的应用发无用按键
            if (!am.isMusicActive()) {
                Log.i("Guard", "当前没有媒体在播放，跳过暂停");
                return;
            }
            long now = android.os.SystemClock.uptimeMillis();
            android.view.KeyEvent down = new android.view.KeyEvent(now, now,
                    android.view.KeyEvent.ACTION_DOWN,
                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, 0);
            android.view.KeyEvent up = new android.view.KeyEvent(now, now,
                    android.view.KeyEvent.ACTION_UP,
                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, 0);
            GuardState.setMediaPaused(this, true);   // 2.9.8：记录这次暂停由本应用发起
            am.dispatchMediaKeyEvent(down);
            am.dispatchMediaKeyEvent(up);
            Log.i("Guard", "已发送媒体暂停键");
        } catch (Throwable t) {
            Log.w("Guard", "暂停媒体失败", t);
        }
    }

    private void notifyQuizFullScreen() {
        Intent i = new Intent(this, QuizActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        // 2.9.6：**无障碍成功后不再 return**。
        // 真机实测：无障碍 startActivity 会被 MIUI 记录成
        // 「MIUILOG- Permission Denied Activity」且 visibleRequested=false，
        // 页面起来了却不可见；而通知（fullScreenIntent）反而能真正顶到前台
        // ——用户看到的现象就是"下拉一下才弹出来"。
        // 所以两条通道都发，不做二选一。
        boolean a11y = QuizAccessibilityService.requestLaunch(i);
        Log.i("Guard", a11y ? "无障碍已发起顶起（同时发通知双保险）"
                : "无障碍未授权，只发通知");
        PendingIntent pi = PendingIntent.getActivity(this, 2, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        postFullScreen(NOTI_ID + 1, "该答题啦", "答对才能继续使用", pi);
        Log.i("Guard", "已发 fullScreenIntent 顶起答题页");
    }

    /** 全屏意图通知：系统会直接把目标 Activity 推到前台（后台启动限制的唯一例外）。 */
    private void postFullScreen(int id, String title, String text, PendingIntent pi) {
        // 2.8.31：横屏全屏视频**不弹题**的复发问题。
        // 之前只靠 fullScreenIntent，但它在 MIUI 上依赖通知渠道重要性（可能被 ROM 降级）
        // 和 USE_FULL_SCREEN_INTENT 授权，任一不满足就只出通知、不顶页面。
        // 现在双通道：先直接 startActivity（后台限制在前台/刚切走时仍有效），
        // 再发 fullScreenIntent 兜底。两条都试，任一成功就能弹出。
        try {
            Intent direct = new Intent(this, QuizActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(direct);
            Log.i("Guard", "postFullScreen：已直接 startActivity 尝试");
        } catch (Throwable t) {
            Log.w("Guard", "postFullScreen：直接 startActivity 失败（预期，后台限制）", t);
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null || pi == null) {
            return;
        }
        try {
            Notification.Builder b = new Notification.Builder(this, CH_ALERT)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setPriority(Notification.PRIORITY_MAX)
                    .setContentIntent(pi)
                    .setFullScreenIntent(pi, true);
            nm.notify(id, b.build());
        } catch (Throwable t) {
            Log.w("Guard", "全屏通知发送失败", t);
        }
    }

    private void notifyQuiz() {
        Intent i = new Intent(this, QuizActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 2, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        post(NOTI_ID + 1, "该答题啦", "答对才能继续使用", pi);
    }

    /** 游戏结算后的欠题提醒。 */
    private void notifyQuizDebt(int n) {
        Intent i = new Intent(this, QuizActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 3, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        post(NOTI_ID + 3, "该补题了", "玩游戏的时长要补回来，先答 " + n + " 道", pi);
    }

    /**
     * 游戏全屏场景（2.4.8）。
     *
     * <p>用户问「游戏全屏当时是不是解决过、方案能不能复用」——查下来当年那条
     * **并没真正解决**：旧实现先发一个回桌面的 HOME Intent 把游戏顶到后台，
     * 但 Android 10+ 禁止后台应用启动 Activity，这个 HOME 跳转会被系统静默丢弃；
     * 之所以看起来"能用"，只是因为悬浮答题页恰好还盖着。
     *
     * <p>现在与横屏视频统一：到点走 {@link #notifyQuizFullScreen()} 的
     * fullScreenIntent，由系统把答题页推到前台（后台启动限制的唯一例外），
     * 游戏自然退到后台；此时再 killBackgroundProcesses 才杀得动。
     */
    private void forceStopGame(String pkg) {
        // 不再从后台发 HOME Intent：Android 10+ 会被静默拦截。
        // 全屏意图通知已经会把 QuizActivity 推到前台，游戏随之前台→后台。
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && pkg != null && !pkg.isEmpty()) {
                am.killBackgroundProcesses(pkg);
            }
        } catch (Throwable ignored) {
        }
    }

    private void notifyRest() {
        Intent i = new Intent(this, QuizActivity.class)
                .putExtra("force_rest", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        // 2.9.0：休息页同样优先走无障碍服务
        if (QuizAccessibilityService.requestLaunch(i)) {
            Log.i("Guard", "已通过无障碍服务顶起休息页");
            return;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 4, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        postFullScreen(NOTI_ID + 2, "该休息眼睛了",
                "该休息一下了，按家长设的时长倒计时", pi);
    }

    private void post(int id, String title, String text, PendingIntent pi) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        Notification.Builder b = new Notification.Builder(this, CH_ALERT)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX);
        // 2.4.4：全屏意图 —— 到点直接把答题/休息页顶到前台，不用下拉通知栏。
        // 只有 pi 非空时才设（notifyRest 传的是 null，setFullScreenIntent(null)
        // 在某些 ROM 上会抛 NPE，那样反而让提醒一条都发不出来）。
        if (pi != null) {
            b.setContentIntent(pi);
            b.setFullScreenIntent(pi, true);
        }
        nm.notify(id, b.build());
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(
                CH_ID, "知守 · 状态", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("常驻显示还剩多久答题 / 休息，不响不震");
        nm.createNotificationChannel(ch);

        // 提醒渠道必须 HIGH：LOW 渠道不会横幅弹出，只能下拉才看得见
        NotificationChannel alert = new NotificationChannel(
                CH_ALERT, "知守 · 到点提醒", NotificationManager.IMPORTANCE_HIGH);
        alert.setDescription("到点答题、护眼休息时会直接弹出提醒");
        alert.enableVibration(true);
        alert.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(alert);
    }

    /**
     * 2.3.1：常驻通知第一行——一句话说清「现在是什么状态」。
     *
     * <p>为什么要有这一行：家长抱怨「从来不提醒」，很多时候是「提醒了但没人看见」，
     * 或者悬浮窗权限掉了、答题页弹不出来只剩一条通知。常驻通知里直接写剩余秒数，
     * 家长抬头看一眼就知道计时在不在走。
     */
    private String notiTitle() {
        if (ConsentSync.needsConsent(this)) {
            return "知守 · 待同意隐私说明";
        }
        if (!GuardState.enabled(this)) {
            return "知守 · 已关闭";
        }
        if (GuardState.paused(this)) {
            return "知守 · 免打扰还剩 " + GuardState.pausedLeftMinutes(this) + " 分钟";
        }
        if (pm != null && !pm.isInteractive()) {
            return "知守 · 熄屏不计时";
        }
        if (QuizOverlay.isShowing()) {
            return "知守 · 答题中";
        }
        if (RestOverlay.isShowing()) {
            return "知守 · 正在休息";
        }
        return "知守 · 守护中";
    }

    /**
     * 常驻通知正文：**只显示最近的那个倒计时，一行放得下**（2.3.3）。
     *
     * <p>原来一行塞了「还能看 X 分 Y 秒 · 休息眼睛还剩 Z 分 · 已用 N 分钟」，
     * 真机上被系统折成两行还截断，家长看到的就是尾巴。现在二选一：
     * 哪个先到就报哪个，其余信息收进展开态。
     */
    private String notiText() {
        // 3.9.2：挣时长模式下报的是「赚到的余额」，不是固定额度剩余
        long left = GuardState.quotaLeftMs(this);
        if (GuardState.earnMode(this) && left <= 0L) {
            return "答题闯关赚时间 · 答对加时长";
        }
        if (left <= 0L) {
            return "该答题了 · 答对 " + GuardState.questionsPerRound(this) + " 道";
        }
        long restLeft = GuardState.restLeftMs(this);
        // 两者都有时，报「更近的那个」
        boolean quizFirst = restLeft < 0L || left <= restLeft;
        if (quizFirst) {
            return "还能看 " + mmss(left) + "，之后要答题";
        }
        return "还能看 " + mmss(restLeft) + "，之后要休息眼睛";
    }

    /** 展开后的详情（下拉通知栏才看到），三行说清全部状态。 */
    private String notiDetail() {
        // 3.9.2：挣时长模式下「今天已用」读的是 earn_used_ms，不是旧 used_ms
        long used = GuardState.earnMode(this)
                ? GuardState.earnTodayUsedMs(this) / 60_000L
                : GuardState.usedMs(this) / 60_000L;
        StringBuilder sb = new StringBuilder();
        sb.append("今天已用 ").append(used).append(" 分钟");
        long restLeft = GuardState.restLeftMs(this);
        if (restLeft >= 0L) {
            sb.append("\n休息眼睛：").append(restLeft <= 0L ? "该休息了" : mmss(restLeft) + "后");
        }
        long left = GuardState.quotaLeftMs(this);
        sb.append("\n").append(GuardState.earnMode(this) ? "赚取余额：" : "答题：")
                .append(left <= 0L ? "待答" : mmss(left) + "后");
        return sb.toString();
    }

    /** 毫秒 → 「12 分 03 秒」；不足 1 分钟只给秒，避免出现「0 分 05 秒」。 */
    private static String mmss(long ms) {
        long total = Math.max(0L, ms + 999L) / 1000L;
        long m = total / 60L;
        long sec = total % 60L;
        return m > 0L ? (m + " 分 " + (sec < 10 ? "0" + sec : String.valueOf(sec)) + " 秒")
                : (sec + " 秒");
    }

    /**
     * 2.3.3 假死自愈：ticker 是 Handler 驱动的，MIUI 冻结/CPU 休眠后可能不再回调，
     * 表现就是「通知里的秒数不动了」——用户真机看到「一直显示剩 35 秒」。
     *
     * <p>这里记录「上次 tick 的墙钟」，看门狗闹钟（1 分钟一次）在 onStartCommand 里
     * 检查：超过 3 分钟没 tick 过，说明 handler 链断了，直接重建 ticker + 重发通知。
     * 这样即使进程活着但 handler 卡死，也能自己爬起来，孩子用的时候一直在管控。
     */
    // 2.9.35：与独立看门狗 TICKER_DEAD_MS 统一为 30 秒。
    // 旧值 3 分钟导致：闹钟每 30s 唤醒服务，但 ensureTickerAlive 要等满 3 分钟
    // 才认定 ticker 死了，孩子白看 3 分钟不弹题。
    private static final long STALL_MS = 30_000L;
    private long lastTickerWall;

    private void ensureTickerAlive() {
        long now = GuardState.now();
        if (lastTickerWall == 0L) {
            lastTickerWall = now;
            return;
        }
        if (now - lastTickerWall > STALL_MS) {
            android.util.Log.w("Guard", "ticker 卡死 " + ((now - lastTickerWall) / 1000)
                    + "s，重建");
            AppCrash.recordHandled(this, "GuardService.ticker 卡死自愈", null);
            if (handler != null) {
                handler.removeCallbacks(ticker);
            }
            lastTickAt = SystemClock.elapsedRealtime();
            lastWallMs = now;
            lastTickerWall = now;
            lastNotiText = null;      // 强制重发通知
            lastNotiTitle = null;
            lastBucket = -1;
            handler.post(ticker);
            refreshNotification();
        }
    }

    /** 文本变了才更新；每 5 秒无条件 update 会让通知栏一直闪，也费电。 */
    private void refreshNotification() {
        String t = notiText();
        String title = notiTitle();
        if (t.equals(lastNotiText) && title.equals(lastNotiTitle) && usedBucket() == lastBucket) {
            return;
        }
        lastNotiText = t;
        lastNotiTitle = title;
        lastBucket = usedBucket();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        try {
            nm.notify(NOTI_ID, buildNotification(title, t));
        } catch (Throwable ignored) {
        }
    }

    private long usedBucket() {
        return GuardState.usedMs(this) / 60_000L;
    }

    private Notification buildNotification(String title, String text) {
        Notification.Builder b = new Notification.Builder(this, CH_ID)
                .setContentTitle(title)
                .setContentText(text)
                // 展开态（下拉通知栏）：完整三行，平时只占一行
                .setStyle(new Notification.BigTextStyle().bigText(text + "\n" + notiDetail()))
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setOngoing(true)
                // 常驻通知点了能进 App：家长从通知栏直接看统计，不用在桌面找图标。
                .setContentIntent(PendingIntent.getActivity(this, 11,
                        new Intent(this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                // 不响不震不亮屏：这是状态栏，不是提醒。
                .setOnlyAlertOnce(true)
                .setPriority(Notification.PRIORITY_LOW);
        return b.build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 2.3.3：每次被看门狗拉起（或收到任何启动请求）都验一次 ticker 是否还活着。
        // 进程在、handler 死了的情况系统不会重启服务，只能靠这里自己发现。
        // 2.9.16：精确闹钟不重复，每次被拉起都要重新挂下一次
        scheduleWatchdog();
        try {
            ensureTickerAlive();
        } catch (Throwable t) {
            android.util.Log.w("Guard", "自愈检查失败", t);
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /**
     * 用户从「最近任务」划掉 App 时，很多国产 ROM 会顺手停掉前台服务。
     * 这里不做任何「优雅退出」，只把看门狗重新挂一遍并让系统尽快重启自己 ——
     * 知守是家长装的限制工具，被孩子划掉就失效是不能接受的。
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        try {
            scheduleWatchdog();
            startService(new Intent(this, GuardService.class));
        } catch (Throwable t) {
            Log.w("Guard", "onTaskRemoved 重启失败", t);
        }
    }

    @Override
    public void onDestroy() {
        if (handler != null) {
            handler.removeCallbacks(ticker);
        }
        // 被系统回收（不是家长主动关锁）时，看门狗必须还在，否则就真的不控了。
        if (GuardState.enabled(this)) {
            scheduleWatchdog();
        }
        super.onDestroy();
    }
}
