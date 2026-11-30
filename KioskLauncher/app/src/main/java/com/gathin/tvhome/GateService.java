package com.gathin.tvhome;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Locale;

/**
 * GateService —— 闸门的心跳。
 *
 * 为什么不能只靠无障碍服务：实测发现 pm install -r 之后，无障碍服务虽然还列在
 * enabled_accessibility_services 里，但 Bound services 变空——系统不再绑定它，
 * 要用户在设置里亲手点一次才回来（电视上没人能点）。所以计时心跳必须有一个
 * 不依赖别人施舍的载体：前台服务。
 *
 * 前台服务同时给了"后台启动 Activity"的豁免，到点能把出题页拉到酷喵/HDMI 上面。
 *
 * g32 唤醒链路专项（第 5 个缺陷「进设置→网络总自己回桌面」）：
 *   ① 建立"受保护前台"：系统设置、输入源/HDMI/投屏、答题页/休息页一律不拉回；
 *   ② 把唤醒拉回桌面的窗口收窄到开机后 90 秒（BootReceiver 写的宽限期），
 *      正常观看期间任何 SCREEN_ON 都不再抢前台；
 *   ③ 每一条跳过都打日志，真机 logcat 能直接看到原因；
 *   ④ 单一时钟源、30 秒触发门闩、lastKnownFront 回退、8 秒去抖、SINGLE_TOP 全部保留。
 */
public class GateService extends Service {

    private static final String CHANNEL = "gate";
    private static final int NOTIFICATION_ID = 4141;
    /**
     * 2.6.4：HIGH 渠道，专用于 fullScreenIntent 顶起答题/休息页。
     *
     * <p>真机踩坑：渠道 importance **创建后不可修改**。之前用过 "gate_alert" 这个名字，
     * 系统把它固化成 mImportance=1(IMPORTANCE_MIN)，导致 fullScreenIntent 只出通知、不顶页面。
     * 所以换一个全新的渠道 ID，确保以 IMPORTANCE_HIGH 创建。
     */
    private static final String CH_ALERT = "gate_alert_high_v2";
    private static final int NOTI_QUIZ = 4201;
    /** 强制休息/休息页的通知 id（RemoteAgent 复用同一通道）。 */
    static final int NOTI_REST = 4202;
    private static final int NOTI_DAYOVER = 4203;
    private static final long TICK_MS = 5_000L;
    /** 唤醒拉回桌面的去抖窗口：固件连发 SCREEN_ON 时只执行一次（g31 保留）。 */
    private static final long GO_HOME_DEBOUNCE_MS = 8_000L;
    /** 从本桌面刚打开的应用：不算固件恢复的"上次画面"，不许把它踢掉。 */
    private static final long RECENT_LAUNCH_MS = 90_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LanServer lan;
    /** 2.2.1：局域网安装服务（8098），让手机 App 直接推 APK。 */
    private InstallServer installServer;
    /** UsageStats 偶尔读不到前台：用最近一次读到的包名兜底，绝不把 null 当成"该锁屏"。 */
    private String lastKnownFront;
    private long lastGoHomeMs = -GO_HOME_DEBOUNCE_MS;
    /** onStartCommand 可能被多次调用，用一个显式标志保证全局只有一条心跳。 */
    private boolean ticking;
    /** g33：授权到期后每分钟只记一条日志，别把 logcat 刷满。 */
    private long lastLicenseOffLogMs;
    /** g40：休息累计是否在上一个心跳已达标（只用于打一条边沿诊断日志，不参与任何判定）。 */
    private boolean lastRestDue;

    /**
     * g33：试用到期 / 未激活时是否还该管控。
     *
     * 语义（和 LicenseManager 约定一致）：到期只是**停止答题管控**，
     * 不是把电视锁死。所以这里只管「计时、弹题、拉回桌面」三件事停不停，
     * 桌面本身、应用列表、家长设置一律照常可用。
     */
    private boolean gateOn() {
        try {
            return com.gathin.tvhome.license.LicenseManager.get(this).gateEnabled();
        } catch (Throwable t) {
            // 授权模块出任何问题都不能反过来把电视锁住：按「继续管控」处理会更糟，
            // 但按「放开」处理至少电视能用。取放开。
            android.util.Log.w("GateDiag", "读授权状态失败，按放开处理", t);
            return false;
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                GateState gate = GateState.get(GateService.this);
                // P0-2：未获监护人同意前，不处理儿童个人信息（不计时 / 不弹题 / 不拉回桌面）。
                // 注意：必须保留下面的 postDelayed，否则心跳断了再也恢复不了（见下方 gateOn 分支同样处理）。
                if (ConsentGate.needsConsent(GateService.this)) {
                    handler.postDelayed(this, TICK_MS);
                    return;
                }
                if (!gateOn()) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastLicenseOffLogMs > 60_000L) {
                        lastLicenseOffLogMs = now;
                        android.util.Log.i("GateDiag",
                                "授权未激活或已到期：停止管控（不计时 / 不弹题 / 不拉回桌面，电视照常可用）");
                    }
                    // 注意：绝不能用 return 提前退出——那会连带跳过下面的
                    // handler.postDelayed，心跳就断了，再也不会恢复。
                    handler.postDelayed(this, TICK_MS);
                    return;
                }
                // g43：免打扰期间（家长自己在看片）不累计、不弹页；心跳照常续上，到点自动恢复。
                if (gate.paused()) {
                    handler.postDelayed(this, TICK_MS);
                    return;
                }
                String front = foregroundPackage();
                gate.onForeground(front);
                boolean due = gate.tickAndCheckDue();
                android.util.Log.i("GateDiag", "front=" + front + " " + gate.describe());
                // 到了时限，但人在我们桌面上没在看的：不弹。他一旦点开任何内容，立刻弹。
                // 只有"确实离开了桌面"才允许出题。站在自己桌面上、或者前台是我们自己的
                // 答题/休息/家长设置页，一律不弹——否则每 5 秒重开一次就是"闪一下"。
                // 读不到前台时 foregroundPackage() 会回退到最近已知，绝不凭空弹题。
                boolean away = front != null && !front.equals(getPackageName());
                boolean quizVisible = QuizActivity.alive;
                boolean restVisible = RestActivity.alive;
                // g40：休息累计达标的**边沿**诊断（false->true / true->false 各打一条）。
                // 只打印、不参与任何判定：真机可据此确认「rest= 是否随时间增长」「看满多久
                // 出现 REST due」，以及达标却没拉页时是不是被答题优先/away/quizVisible 挡住。
                boolean restDue = gate.restDue();
                if (restDue != lastRestDue) {
                    android.util.Log.i("GateDiag", "REST due edge=" + restDue
                            + " quiz_due=" + due + " away=" + away
                            + " quizVisible=" + quizVisible + " restVisible=" + restVisible
                            + " " + gate.describe());
                    lastRestDue = restDue;
                }
                if (gate.scheduleLockedNow()) {
                    // 3.9.18：时段锁是硬规则——优先于答题/休息/日限/窗口，答多少题都不解锁，
                    // 要等家长允许的时段到来（与手机端 3.9.4 同语义）。
                    if (away && !quizVisible && !restVisible) {
                        openScheduleLock(gate, front);
                    }
                } else if (gate.windowExceeded()) {
                    // 3.9.16：滚动窗口超限（优先级高于每日总量）。
                    if (away && !quizVisible && !restVisible) {
                        openWindowLock(gate, front);
                    }
                } else if (gate.dailyLimitDue()) {
                    // 2.2.12：每日总量用完就不再弹题（弹了也放行不了），直接进日限页。
                    // 只在离开桌面时拉，避免站在自家桌面上反复闪页。
                    if (away && !quizVisible && !restVisible) {
                        openDayOver(gate, front);
                    }
                } else if (due && away && !quizVisible && !restVisible && gate.allowQuizTrigger(away)) {
                    openQuiz(gate, front);
                } else if (!due && gate.restDue() && away && !quizVisible && !restVisible
                        && gate.allowRestTrigger(away)) {
                    // 答题没到期时才轮到用眼休息，两个都到期先答题
                    openRest(gate, front);
                }
            } catch (RuntimeException ignored) {
                android.util.Log.w("GateDiag", "tick failed", ignored);
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        AppCrash.install(this);
        // g2.0：启动就静默校一次网络时间（失败不影响任何功能，只是 trusted=false）。
        TrustedClock.syncAsync(this);
        // 2.1.0：远程看护通道。没配服务器地址时 start() 直接返回，不建线程不联网。
        RemoteAgent.start(this);
        startInForeground();
        // g32：心跳只在 onStartCommand 挂一条，这里绝不能再 post(tick)。
        // startForegroundService 一定先 onCreate 再 onStartCommand，两处都 post
        // 会挂出两条互不感知的 5 秒心跳链，破坏 g31 的"单一时钟源"。
        try {
            registerReceiver(wakeReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
        } catch (RuntimeException ignored) {
        }
        // g50：闹钟心跳。服务被系统杀掉（force-stop / 内存回收 / 固件清进程）之后，
        // 靠这条闹钟在 10 分钟内把闸门服务拉回来，不必等孩子按 HOME。
        // 真机依据见 GuardWatchdog 的类注释（10:35 force-stop 后闸门彻底哑掉）。
        GuardWatchdog.arm(this);
        // 家长端：电视自己当局域网服务器，手机扫码改规则、导题库
        lan = new LanServer(this);
        lan.start();
        installServer = new InstallServer(this);
        installServer.start();
        // g33：在线题库。电视**主动出站**拉取（家里没有公网 IP、IP 会漂移、ADB 每次重启自动关，
        // 推送这条路走不通）。quiz_url 为空时这里是零成本空转，不会联网——交付默认关闭。
        // 限频（6 小时）在 QuestionSync 内部做，所以服务被反复拉起也不会把带宽打满。
        try {
            com.gathin.tvhome.sync.QuestionSync.requestSync(this, false);
        } catch (Throwable t) {
            android.util.Log.w("GateDiag", "题库同步启动失败（不影响答题，用内置题库）", t);
        }
        // g51：开机把题库真读一遍并记一行日志。
        // 目的有二：① `bank=` 这行诊断以前只在有人打开答题页后才非 0，售后看到 bank=0
        // 会误判成"题库空了"（真机 2.2.9 上就这么误判过一次）；② 题库资产缺失/损坏
        // 会让孩子"永远答不完题"＝整机锁死，必须在开机时就暴露，而不是等现场投诉。
        // 解析 2400 多题要几十毫秒，放子线程，别占主线程。
        new Thread(() -> {
            try {
                int n = Questions.all(this).size();
                if (n <= 0) {
                    android.util.Log.e("GateDiag", "题库为空：答题功能不可用，检查 assets 与同步");
                } else {
                    android.util.Log.i("GateDiag", "题库 " + n + " 题");
                }
            } catch (Throwable t) {
                android.util.Log.e("GateDiag", "题库加载失败", t);
            }
        }, "bank-warmup").start();
        // g32：服务被内存回收/深待机重启时**不**主动拉回桌面。
        // 旧版 onCreate 无条件 postDelayed(wakeCheck, 2000)，进程一重启就把
        // 正在看的视频 App / 正在操作的系统设置压回桌面，是"视频 App 闪退"
        // 和"进设置→网络总自己回桌面"的共同上游。开机拉回改由 BootReceiver
        // 显式带 boot_wake_check 触发。
    }

    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            handler.postDelayed(wakeCheck, WAKE_DELAY_MS);
        }
    };

    private static final long WAKE_DELAY_MS = 4_000L;
    private static final long BOOT_WAKE_DELAY_MS = 2_000L;

    /** SCREEN_ON：只在开机宽限期内、且前台不受保护时才可能拉回桌面。 */
    private final Runnable wakeCheck = new Runnable() {
        @Override
        public void run() {
            try {
                if (!mayPullHome("WAKE")) return;
                String front = foregroundPackage();
                String reason = skipReason(front, true);
                if (reason != null) {
                    android.util.Log.i("GateDiag", "WAKE 跳过：" + reason + " front=" + front);
                    return;
                }
                pullHome(front);
            } catch (RuntimeException ignored) {
                android.util.Log.w("GateDiag", "WAKE check failed", ignored);
            }
        }
    };

    /** BOOT_COMPLETED：开机那一小段时间才允许把固件恢复的画面拉回桌面。 */
    private final Runnable bootWakeCheck = new Runnable() {
        @Override
        public void run() {
            try {
                if (!mayPullHome("BOOT")) return;
                String front = foregroundPackage();
                String reason = skipReason(front, false);
                if (reason != null) {
                    android.util.Log.i("GateDiag", "BOOT 跳过：" + reason + " front=" + front);
                    return;
                }
                pullHome(front);
            } catch (RuntimeException ignored) {
                android.util.Log.w("GateDiag", "BOOT check failed", ignored);
            }
        }
    };

    /** 开关 + 开机宽限期：宽限期外一律不抢前台（第 5 个缺陷的核心收窄）。 */
    private boolean mayPullHome(String tag) {
        GateState gate = GateState.get(GateService.this);
        if (!gate.wakeToHome()) {
            android.util.Log.i("GateDiag", tag + " 跳过：wake_to_home 已关闭");
            return false;
        }
        if (!gate.inBootGrace()) {
            android.util.Log.i("GateDiag", tag + " 跳过：超出开机 "
                    + (GateState.BOOT_GRACE_MS / 1000L) + " 秒宽限期（正常观看不抢前台）");
            return false;
        }
        return true;
    }

    /**
     * 返回跳过原因；null 表示允许拉回。
     * 受保护前台一律不拉回：本包（含答题页/休息页/家长设置）、系统设置类、
     * 输入源/HDMI/投屏类，以及刚从桌面点开的应用（SCREEN_ON 路径）。
     */
    private String skipReason(String front, boolean checkRecentLaunch) {
        if (front == null) return "读不到前台";
        if (front.equals(getPackageName())) return "前台就是本桌面";
        // 包名分类先判：即使前台包名与 alive 标志出现矛盾（UsageStats 滞后），
        // 系统设置/输入源也绝不能被拉回——这是第 5 个缺陷的硬保证。
        String p = front.toLowerCase(Locale.ROOT);
        if (isSettingsPackage(p)) return "系统设置受保护";
        if (isTvSourceOrCast(p)) return "输入源/HDMI/投屏受保护";
        if (QuizActivity.alive) return "答题页在前台";
        if (RestActivity.alive) return "休息页在前台";
        if (checkRecentLaunch) {
            long openedAt = LastOpened.get(GateService.this, front);
            if (openedAt > 0L && System.currentTimeMillis() - openedAt < RECENT_LAUNCH_MS) {
                return "刚从桌面打开的应用";
            }
        }
        return null;
    }

    /** 系统设置类：Android 原生 + 各厂商电视设置，按关键字归类而不是写死单一包名。 */
    private static boolean isSettingsPackage(String p) {
        if (p.equals("com.android.settings") || p.startsWith("com.android.settings.")) return true;
        if (p.equals("com.android.tv.settings") || p.startsWith("com.android.tv.settings.")) return true;
        // com.mitv.settings / com.xiaomi.mitv.settings / com.tcl.settings /
        // com.skyworth.settings / com.hisense.settings / com.android.tv.settings ...
        if (p.contains("settings") || p.contains("setting")) return true;
        return p.contains("setupwizard") || p.contains("setup");
    }

    /** 输入源 / Live TV / HDMI / 投屏 / 多屏互动：踢掉它们等于把看电视这件事弄坏。 */
    private static boolean isTvSourceOrCast(String p) {
        String[] keys = {"livetv", "live_tv", "dvb", "dtv", "tvinput", "tv.input",
                "hdmi", "avinput", "cast", "miracast", "wifidisplay", "multiscreen",
                "airplay", "dlna", "screenmirror", "inputsource", "source",
                "com.android.tv", "com.google.android.tv", "com.mitv.tv",
                "com.skyworth.tv", "com.coocaa", "com.changhong", "com.hisense.tv"};
        for (String k : keys) {
            if (p.contains(k)) return true;
        }
        return false;
    }

    /** 过了受保护判定后再过去抖，最后才拉回桌面。 */
    private void pullHome(String front) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastGoHomeMs < GO_HOME_DEBOUNCE_MS) {
            android.util.Log.i("GateDiag", "WAKE 跳过：8 秒去抖窗口内 front=" + front);
            return;
        }
        lastGoHomeMs = now;
        android.util.Log.i("GateDiag", "WAKE front=" + front + " -> 拉回桌面（开机宽限期内）");
        goHome();
    }

    private void goHome() {
        // SINGLE_TOP：桌面已经在最前面时只复用，不重建 Activity，避免整屏重绘成"闪一下"。
        startActivity(new Intent(Intent.ACTION_MAIN).setPackage(getPackageName())
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 显式标志，比 hasMessages(0) 可靠：无论被 start 多少次都只有一条心跳在跑。
        if (!ticking) {
            ticking = true;
            handler.post(tick);
        }
        // 只有 BootReceiver 显式带的开机广播才做一次拉回检查。
        if (intent != null && intent.getBooleanExtra("boot_wake_check", false)) {
            handler.removeCallbacks(bootWakeCheck);
            handler.postDelayed(bootWakeCheck, BOOT_WAKE_DELAY_MS);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        ticking = false;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(wakeCheck);
        handler.removeCallbacks(bootWakeCheck);
        try {
            unregisterReceiver(wakeReceiver);
        } catch (RuntimeException ignored) {
        }
        if (lan != null) {
            lan.stop();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    static void ensure(Context ctx) {
        Intent i = new Intent(ctx, GateService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    /**
     * 现在屏幕前面是谁。前台服务读不到无障碍事件，所以用 UsageStats：
     * 先看最近 60 秒的 MOVE_TO_FOREGROUND 事件，退化为"最近被使用"的包。
     * 需要 GET_USAGE_STATS（appop），由安装脚本授予。
     */
    private String foregroundPackage() {
        android.app.usage.UsageStatsManager usm = (android.app.usage.UsageStatsManager)
                getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        try {
            android.app.usage.UsageEvents events = usm.queryEvents(now - 60_000L, now + 1_000L);
            android.app.usage.UsageEvents.Event e = new android.app.usage.UsageEvents.Event();
            String pkg = null;
            long best = 0L;
            while (events.hasNextEvent()) {
                events.getNextEvent(e);
                if (e.getEventType() == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND
                        && e.getTimeStamp() >= best && e.getPackageName() != null) {
                    best = e.getTimeStamp();
                    pkg = e.getPackageName().toString();
                }
            }
            if (pkg != null) {
                lastKnownFront = pkg;
                return pkg;
            }
        } catch (RuntimeException noEvents) {
            // 落到下面的统计查询
        }
        try {
            java.util.List<android.app.usage.UsageStats> stats = usm.queryUsageStats(
                    android.app.usage.UsageStatsManager.INTERVAL_DAILY, now - 10 * 60_000L, now);
            android.app.usage.UsageStats top = null;
            if (stats != null) {
                for (android.app.usage.UsageStats s : stats) {
                    if (s == null || s.getLastTimeUsed() <= 0) continue;
                    if (top == null || s.getLastTimeUsed() > top.getLastTimeUsed()) {
                        top = s;
                    }
                }
            }
            if (top != null && top.getLastTimeUsed() > now - 30_000L) {
                lastKnownFront = top.getPackageName();
                return lastKnownFront;
            }
        } catch (RuntimeException noStats) {
            // 没授权就当作读不到，闸门保持原状态
        }
        // 读不到就用最近一次可信的前台包名，避免 null 被误判成"在观看"而反复弹题。
        return lastKnownFront;
    }

    /**
     * g38：找到弹页之前前台应用所在的 task id。
     *
     * <p>只用公开 API（getRecentTasks / getRunningTasks），本应用是默认 HOME 桌面，
     * 通常能拿到最近任务列表。固件收窄时返回 -1，由 {@code resumePreviousApp()}
     * 退回启动意图并打 mode=launch 日志，绝不因为拿不到 id 就不弹页。
     */
    private int frontTaskId(String frontPkg) {
        if (frontPkg == null || frontPkg.isEmpty()) {
            return -1;
        }
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return -1;
            }
            java.util.List<android.app.ActivityManager.RecentTaskInfo> recent =
                    am.getRecentTasks(16, android.app.ActivityManager.RECENT_WITH_EXCLUDED);
            if (recent != null) {
                for (android.app.ActivityManager.RecentTaskInfo t : recent) {
                    int id = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? t.taskId : t.id;
                    if (id <= 0) {
                        continue;
                    }
                    if (t.baseIntent != null) {
                        String p = t.baseIntent.getPackage();
                        if (p == null && t.baseIntent.getComponent() != null) {
                            p = t.baseIntent.getComponent().getPackageName();
                        }
                        if (frontPkg.equals(p)) {
                            return id;
                        }
                    }
                }
            }
            java.util.List<android.app.ActivityManager.RunningTaskInfo> running = am.getRunningTasks(8);
            if (running != null) {
                for (android.app.ActivityManager.RunningTaskInfo t : running) {
                    if (t.topActivity != null && frontPkg.equals(t.topActivity.getPackageName())) {
                        return t.id;
                    }
                    if (t.baseActivity != null && frontPkg.equals(t.baseActivity.getPackageName())) {
                        return t.id;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 拿不到就退回启动意图，不让弹页流程受影响
        }
        return -1;
    }

    private void openQuiz(GateState gate, String front) {
        // g37：记住弹题前前台是谁，答题结束后回访（见 QuizActivity.finish）。
        gate.setReturnPkg(front);
        // g38：连它所在的 task 一起记，结束时整栈带回前台才能保住播放进度。
        gate.setReturnTask(frontTaskId(front));
        // SINGLE_TOP + Manifest 里的 singleTop：复用已有答题页，进度不丢，
        // 也避免 CLEAR_TOP 把正在答的题重建一遍。
        // 2.6.4：改用 fullScreenIntent —— 后台 startActivity 会被系统静默拦截（真机实测）。
        Intent it = new Intent(this, QuizActivity.class)
                // g39：去掉 CLEAR_TOP —— 它会把拦截页塞回 HOME task 并清栈，finish() 后
                // 回到桌面而不是原视频 App。配合 taskAffinity="" 让拦截页待在独立 task，
                // 结束后由系统自然回退到播放页，Activity 栈与进度原封不动。
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // 2.6.6：先直接 startActivity 并**记录结果**。电视 Android 11 上实测
        // fullScreenIntent 的通知渠道被 ROM 降级成 IMPORTANCE_MIN（mOriginalImp=1），
        // 顶不起页面；而本服务是前台服务，startActivity 通常是允许的。
        // 两条路都试，用日志说清哪条成了，不靠猜。
        boolean started = false;
        try {
            startActivity(it);
            started = true;
            android.util.Log.i("GateDiag", "openQuiz: startActivity 成功");
        } catch (Throwable t) {
            android.util.Log.w("GateDiag", "openQuiz: startActivity 失败 " + t.getClass().getSimpleName()
                    + " " + t.getMessage(), t);
        }
        // 2.9.x：startActivity 在 Android 10+ 后台启动被系统静默丢弃时**不抛异常**，
        // started 恒 true，原来的 `if (!started)` 兜底永远不触发，弹题页不出现。
        // 改为无条件补发 fullScreenIntent：两条路并行，哪条被系统放行哪条生效；
        // 同 task + SINGLE_TOP，两条都成功也只会复用同一个答题页，不会弹两份。
        postFullScreen("该答题啦", "答对才能继续看", it, NOTI_QUIZ);
    }

    /** 2.2.12：每日总量用完的拦截页（复用 RestActivity 的布局与口令流程）。 */
    private void openDayOver(GateState gate, String front) {
        gate.setReturnPkg(front);
        gate.setReturnTask(frontTaskId(front));
        android.util.Log.i("GateDiag", "DAYOVER due -> 拉日限页 today="
                + gate.todayWatchedMinutes() + "min limit=" + gate.dailyLimitMinutes() + "min");
        Intent it = new Intent(this, RestActivity.class)
                .putExtra(RestActivity.EXTRA_DAYOVER, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        postFullScreen("今天看够啦", "每日时长已用完，明天再来", it, NOTI_DAYOVER);
    }

    /** 3.9.16：滚动窗口超时的拦截页（复用 RestActivity 的布局与口令流程）。 */
    private void openWindowLock(GateState gate, String front) {
        gate.setReturnPkg(front);
        gate.setReturnTask(frontTaskId(front));
        android.util.Log.i("GateDiag", "WINDOW exceeded -> 拉滚动窗口锁页 used="
                + gate.windowUsedMs() + "ms limit=" + (gate.windowMinutes() * 60_000L) + "ms");
        Intent it = new Intent(this, RestActivity.class)
                .putExtra(RestActivity.EXTRA_WINDOW_LOCK, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        postFullScreen("看的时间到啦", "休息一下，稍后再看", it, NOTI_DAYOVER);
    }

    /** 3.9.18：时段锁（不在家长允许的时间段里）的拦截页，复用 RestActivity。 */
    private void openScheduleLock(GateState gate, String front) {
        gate.setReturnPkg(front);
        gate.setReturnTask(frontTaskId(front));
        android.util.Log.i("GateDiag", "SCHEDULE locked -> 拉时段锁页 day="
                + gate.scheduleDayIndex() + " next=" + gate.nextAllowedAt());
        Intent it = new Intent(this, RestActivity.class)
                .putExtra(RestActivity.EXTRA_SCHEDULE_LOCK, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        postFullScreen("现在是休息时间", "等家长设的时间到了就能继续看", it, NOTI_DAYOVER);
    }

    private void openRest(GateState gate, String front) {
        // g37：记住拉休息页前前台是谁，休息结束后回访（见 RestActivity.finish）。
        gate.setReturnPkg(front);
        // g38：同上，休息结束也要回到「刚才看到哪儿」，而不是应用首页。
        gate.setReturnTask(frontTaskId(front));
        android.util.Log.i("GateDiag", "REST due -> 拉休息页");
        Intent it = new Intent(this, RestActivity.class)
                // g39 同理：靠 fullScreenIntent 顶起，不直接 startActivity
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        postFullScreen("该休息眼睛了", "看满时间了，先歇一会儿", it, NOTI_REST);
    }

    /**
     * 2.6.4：后台启动 Activity 的唯一合法通道。
     *
     * <p>真机实测（2026-11-16）：电视端 `quizing=false` 但 `accumulated` 一路涨到 226 秒，
     * 弹题页始终不出现。原因与手机端 2.4.8 修的是同一个：
     * Android 10+ 禁止后台应用 startActivity，`openQuiz()` 里的 startActivity 被**静默丢弃**。
     * 系统允许的例外是 HIGH 通知 + setFullScreenIntent（来电/闹钟机制）。
     */
    private void postFullScreen(String title, String text, Intent target, int id) {
        postFullScreen(this, title, text, target, id);
    }

    /**
     * 2.9.x：抽成 static，供 {@link RemoteAgent#forceRestNow} 复用 —— 家长远程「强制休息」
     * 也必须走 fullScreenIntent 合法通道，否则孩子在第三方 App 时后台 startActivity 被
     * 静默丢弃，强制休息无效。
     */
    static void postFullScreen(Context ctx, String title, String text, Intent target, int id) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(CH_ALERT, "弹题与休息",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setShowBadge(true);
                nm.createNotificationChannel(ch);
            }
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(ctx, id, target, flags);
            Notification n = new Notification.Builder(ctx, CH_ALERT)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setPriority(Notification.PRIORITY_MAX)
                    .setContentIntent(pi)
                    .setFullScreenIntent(pi, true)
                    .build();
            nm.notify(id, n);
            android.util.Log.i("GateDiag", "fullScreenIntent 已发：" + title);
        } catch (Throwable t) {
            android.util.Log.w("GateDiag", "fullScreenIntent 发送失败", t);
        }
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "观看计时",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("答题守护运行中")
                .setContentText("看满时间会先答题")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setOngoing(true)
                .build();
        startForeground(NOTIFICATION_ID, n);
    }
}
