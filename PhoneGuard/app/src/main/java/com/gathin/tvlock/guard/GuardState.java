package com.gathin.tvlock.guard;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 手机知守的状态与配置。
 *
 * <h3>计时口径：亮屏即计时</h3>
 * 不再判断「前台是哪个 App」。理由：
 * <ul>
 *   <li>家长的心智是「手机亮着就是在用」，而不是「开了某个包名才算」</li>
 *   <li>不需要 PACKAGE_USAGE_STATS 权限，装机少一步授权</li>
 *   <li>孩子换个 App 就绕过的问题不存在了</li>
 * </ul>
 * 排除两种情况：① 屏幕熄灭 ② 我们自己的答题页/休息页在前台（否则答题时间也被计时）。
 *
 * <h3>不需要配包名</h3>
 * 默认全管控。真要豁免某个 App（比如网课），走「豁免应用」高级项，
 * 从已安装列表里勾选，用户看不到包名。
 */
public final class GuardState {

    private GuardState() {
    }

    private static final String PREFS = "guard";
    private static final String K_ENABLED = "enabled";
    private static final String K_MINUTES = "watch_minutes";
    private static final String K_QUESTIONS = "questions_per_round";
    /** 3.9.2：挣时长模式开关。true = 答对赚时长（StudyOnTV 模式）。 */
    private static final String K_EARN_MODE = "earn_mode";
    /** 3.9.2：挣到的时间余额（毫秒）。只在 earn_mode 下有意义。 */
    private static final String K_BALANCE_MS = "balance_ms";
    /** 3.9.2：今日「挣时长」模式下今日实际消耗（分钟，统计用）。 */
    private static final String K_EARN_TODAY_MS = "earn_today_ms";
    /** 3.9.2：每日赚时长上限（分钟），0 = 不设上限。 */
    private static final String K_EARN_CAP_MIN = "earn_cap_min";
    private static final String K_EARN_USED_MS = "earn_used_ms";
    /** 3.9.6：答错立即重练（同组内重来同一题，选项重排）。默认开。 */
    private static final String K_RETRY_ON_WRONG = "retry_on_wrong";
    /** Phase2：答错后跳过讲解面板直接换下一题（继续推进不重练同题）。默认开。 */
    private static final String K_AUTO_SKIP_WRONG = "auto_skip_wrong";
    /** 3.9.7：锁定时禁止改系统设置（防孩子关权限/卸载）。默认开。 */
    private static final String K_BLOCK_SETTINGS = "block_settings_when_locked";
    /** 合规 P0：是否允许孩子出现在公开排行榜。默认关，须家长在家长模式显式开启。 */
    private static final String K_LEADERBOARD_OPT_IN = "leaderboard_opt_in";
    /** 4.2.0：免答券张数（连续答对 3 道得 1 张，用一次直接放行一轮答题锁）。 */
    private static final String K_VOUCHER = "quiz_voucher";
    /** 4.2.0：连续答对计数（答错归零；跨轮累计，满 3 发一张券并清零重数）。 */
    private static final String K_CORRECT_STREAK = "quiz_correct_streak";
    /** 4.3.0：滚动窗口观看限制开关（默认关，不影响老用户）。 */
    private static final String K_WINDOW_ON = "window_limit_on";
    /** 4.3.0：窗口长度（小时），默认 2。 */
    private static final String K_WINDOW_HOURS = "window_hours";
    /** 4.3.0：窗口内观看上限（分钟），默认 30。 */
    private static final String K_WINDOW_MINUTES = "window_minutes";
    /** 4.3.0：观看流水（分钟桶："分桶序号:毫秒,..."）。 */
    private static final String K_WINDOW_BUCKETS = "window_buckets";
    /** 4.3.0：家长 PIN 临时放行截止时刻（毫秒，可信时钟）。 */
    private static final String K_WINDOW_RELEASE_UNTIL = "window_release_until";
    /** 3.9.18：闯关背景音乐+答对答错音效（像消消乐），家长可关。默认开。 */
    private static final String K_CHALLENGE_MUSIC = "challenge_music";
    private static final String K_EXPLAIN_TTS = "explain_tts";
    /** 闯关皮肤：用户选定的皮肤索引，-1 = 跟随章节自动（默认）。 */
    private static final String K_CHALLENGE_SKIN = "challenge_skin";
    private static final String K_REST_EVERY = "rest_every_minutes";
    private static final String K_REST_MINUTES = "rest_minutes";
    private static final String K_USED_MS = "used_ms";
    private static final String K_REST_MS = "rest_acc_ms";
    private static final String K_TODAY_MS = "today_ms";
    private static final String K_TODAY_QA = "today_qa";
    private static final String K_DAY = "day";
    private static final String K_LAST_QUIZ_MS = "last_quiz_ms";
    private static final String K_PIN = "parent_pin";
    private static final String K_PAUSED_UNTIL = "paused_until";
    private static final String K_EXEMPT = "exempt";
    // 2.2.5 游戏管控
    private static final String K_GAME_CTRL = "game_control";
    private static final String K_GAME_MS = "game_ms";
    private static final String K_GAME_DEBT = "game_debt";
    private static final String K_GAME_PKG = "game_pkg";
    private static final String K_GAME_LAST_MS = "game_last_ms";
    private static final String K_GAME_PKGS = "game_pkgs";
    private static final String K_GAME_START = "game_start_ms";
    private static final String K_GAME_PER_MIN = "game_minutes_per";
    private static final String K_GAME_PER_Q = "game_questions_per";
    private static final String K_GRADE = "quiz_grade";
    private static final String K_SUBJECTS = "quiz_subjects";
    private static final String K_HISTORY = "quiz_history";
    // 2.3.0 距离与姿势提醒（摄像头在端侧跑，不上传、不落盘）
    private static final String K_CAM_ON = "cam_on";
    private static final String K_CAM_DISTANCE = "cam_distance_cm";
    private static final String K_CAM_POSTURE = "cam_posture";
    private static final String K_CAM_WALK = "cam_walk";
    private static final String K_CAM_EAT = "cam_eat";
    /** 2.3.2 自检：服务心跳（每 tick 落盘），用来判断「服务到底活没活」。 */
    private static final String K_HB = "svc_heartbeat";
    /** 2.3.2 自检：最近一次答题页弹失败的原因。 */
    private static final String K_QUIZ_FAIL = "quiz_fail_reason";

    /** 服务端根地址（账号配置、题库都挂在它下面）。 */
    public static final String DEFAULT_SERVER =
            ServerAddr.get();

    /** 默认题库地址。家长可在设置里改（{@code quiz_url}）。 */
    public static final String DEFAULT_QUIZ_URL = DEFAULT_SERVER + "/api/v1/questions";

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ── 开关 ──────────────────────────────────────────────
    public static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean(K_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_ENABLED, on).apply();
    }

    // ── 规则（交付默认：看满 45 分钟弹题、答对 5 道放行、每 30 分钟强制休息 10 分钟）────
    // board card-19102c7e：测试期把规则压成了 3 分钟 / 3 道 / 2 分钟 / 1 分钟，
    // 直接装到客户家会让「45 分钟休息」变成 2 分钟一次，必须把代码默认改回交付值，
    // 再用 applyDeliveryRules() 在升级后把设备上残留的测试值一次性抹回。
    public static final int DEFAULT_WATCH_MINUTES = 45;
    public static final int DEFAULT_QUESTIONS_PER_ROUND = 5;
    public static final int DEFAULT_REST_EVERY_MINUTES = 30;
    public static final int DEFAULT_REST_MINUTES = 10;

    public static int watchMinutes(Context ctx) {
        return Math.max(1, prefs(ctx).getInt(K_MINUTES, DEFAULT_WATCH_MINUTES));
    }

    public static void setWatchMinutes(Context ctx, int m) {
        prefs(ctx).edit().putInt(K_MINUTES, Math.max(1, Math.min(600, m))).apply();
        markLocalEdit(ctx);
    }

    // ── 2.3.6：本地修改时间戳 ──────────────────────────────
    // 问题：家长在手机上把阈值从 45 改成 3，30 秒内 ConfigSync.pull 会把服务端的
    // 旧值 45 写回本地，家长看到的就是「改了没用」；锁定时长也跟着错。
    // 解法：本地一改就记时间戳；拉服务端配置时，如果本地改得比服务端新，就跳过。
    private static final String K_LOCAL_EDIT_AT = "local_edit_at";
    /** 2.3.6：弹答题/休息前正在用的 App，放行后要回到它，而不是露出桌面。 */
    private static final String K_RETURN_PKG = "return_pkg";

    public static void setReturnPkg(Context ctx, String pkg) {
        prefs(ctx).edit().putString(K_RETURN_PKG,
                pkg == null ? "" : pkg.trim()).apply();
    }

    public static String returnPkg(Context ctx) {
        String s = prefs(ctx).getString(K_RETURN_PKG, "");
        return s == null ? "" : s;
    }

    /**
     * 放行后把用户送回刚才那个 App。
     *
     * <p>为什么需要：真机反馈「答题放行后直接回到桌面」。原因是答题页是独立 Activity
     * （或悬浮窗），关掉它之后没有任何东西顶上来，系统自然露出桌面。
     * 这里记住弹页前的前台包名，放行时 relaunch 它。
     * 拿不到包名（没授权使用情况访问）时安静失败，不报错、不假装成功。
     */
    /**
     * 放行后回到之前的 App。
     *
     * <p>2.8.18 真机修复：旧版只 `startActivity(之前的App)` —— 后台启动会被系统拦截，
     * 而且 returnPkg 为空时直接 return 什么都不做。结果：浮层 hide 了，但知守的
     * MainActivity 还停在前台，家长看到"放行后还是知守界面"。
     * 现在：先尝试拉回原 App，无论如何都用 HOME intent 兜底，把知守推到后台。
     */
    /**
     * 2.9.8：答完题 / 家长放行后，恢复之前暂停的视频播放。
     *
     * <p>与 {@code GuardService.pauseMedia()} 对应：弹题时发了媒体暂停键，
     * 这里发播放键。只在「当初确实暂停过」时才发 —— 用 {@link #mediaPaused()}
     * 标记，避免给本来没在播放的应用发按键、导致莫名其妙开始放音乐。
     */
    public static void resumeMediaIfPaused(Context ctx) {
        if (!mediaPaused(ctx)) {
            return;
        }
        // 2.9.38：记录调用来源，定位"答题页自己关掉"的真凶
        diag(ctx, "resumeMedia 调用栈尾: " + android.util.Log.getStackTraceString(
                new Throwable()).split("\\n")[2]);
        setMediaPaused(ctx, false);
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            long now = android.os.SystemClock.uptimeMillis();
            // 先发一次 PAUSE 再发 PLAY 更稳：部分播放器只认"切换"语义
            android.view.KeyEvent d1 = new android.view.KeyEvent(now, now,
                    android.view.KeyEvent.ACTION_DOWN,
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY, 0);
            android.view.KeyEvent u1 = new android.view.KeyEvent(now, now,
                    android.view.KeyEvent.ACTION_UP,
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY, 0);
            am.dispatchMediaKeyEvent(d1);
            am.dispatchMediaKeyEvent(u1);
            android.util.Log.i("Guard", "已发送媒体播放键（恢复）");
        } catch (Throwable ignored) {
        }
    }

    private static final String K_MEDIA_PAUSED = "media_paused_by_guard";

    /** 标记「这次暂停是知守发的」，只有它才负责恢复。 */
    /**
     * 2.9.19：把关键状态写进 CAM_DIAG.log（含 logcat），
     * 用于定位「放行后又弹回」这类只在真机出现的时序问题。
     * 只记状态数值，不记任何隐私内容。
     */
    public static void diag(android.content.Context context, String msg) {
        android.util.Log.i("Guard", msg);
        try {
            android.content.Context c = context == null ? null : context.getApplicationContext();
            if (c == null) {
                return;
            }
            java.io.File dir = c.getExternalFilesDir(null);
            if (dir == null) {
                dir = c.getFilesDir();
            }
            java.io.File f = new java.io.File(dir, "CAM_DIAG.log");
            if (f.length() > 512 * 1024L) {
                return;
            }
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            try {
                w.write(new java.text.SimpleDateFormat("HH:mm:ss.SSS",
                        java.util.Locale.US).format(new java.util.Date()));
                w.write(" [state] ");
                w.write(msg);
                w.write('\n');
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    public static void setMediaPaused(Context ctx, boolean paused) {
        prefs(ctx).edit().putBoolean(K_MEDIA_PAUSED, paused).apply();
    }

    public static boolean mediaPaused(Context ctx) {
        return prefs(ctx).getBoolean(K_MEDIA_PAUSED, false);
    }

    public static void backToPreviousApp(Context ctx) {
        boolean launched = false;
        String pkg = returnPkg(ctx);
        if (!pkg.isEmpty()) {
            try {
                android.content.Intent i = ctx.getPackageManager()
                        .getLaunchIntentForPackage(pkg);
                if (i != null) {
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    ctx.startActivity(i);
                    launched = true;
                }
            } catch (Throwable ignored) {
            }
        }
        // 兜底：回桌面。startActivity(HOME) 是系统允许前台应用调用的，
        // 能把知守的 Activity 彻底推到后台，家长不会再看到它。
        if (!launched) {
            try {
                android.content.Intent home = new android.content.Intent(
                        android.content.Intent.ACTION_MAIN);
                home.addCategory(android.content.Intent.CATEGORY_HOME);
                home.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(home);
            } catch (Throwable ignored) {
            }
        }
        prefs(ctx).edit().putString(K_RETURN_PKG, "").apply();
    }

    public static void markLocalEdit(Context ctx) {
        prefs(ctx).edit().putLong(K_LOCAL_EDIT_AT, now()).apply();
    }

    public static long localEditAt(Context ctx) {
        return prefs(ctx).getLong(K_LOCAL_EDIT_AT, 0L);
    }

    /** 2.6.1：账号配置的 rev（服务端单调版本号），用于 last-write-wins 仲裁。 */
    private static final String K_CONFIG_REV = "config_rev";

    public static long configRev(Context ctx) {
        return prefs(ctx).getLong(K_CONFIG_REV, -1L);
    }

    public static void setConfigRev(Context ctx, long rev) {
        prefs(ctx).edit().putLong(K_CONFIG_REV, rev).apply();
    }

    public static int questionsPerRound(Context ctx) {
        return Math.max(1, prefs(ctx).getInt(K_QUESTIONS, DEFAULT_QUESTIONS_PER_ROUND));
    }

    public static void setQuestionsPerRound(Context ctx, int n) {
        prefs(ctx).edit().putInt(K_QUESTIONS, Math.max(1, Math.min(10, n))).apply();
    }

    public static int restEveryMinutes(Context ctx) {
        return Math.max(0, prefs(ctx).getInt(K_REST_EVERY, DEFAULT_REST_EVERY_MINUTES));
    }

    public static void setRestEveryMinutes(Context ctx, int m) {
        prefs(ctx).edit().putInt(K_REST_EVERY, Math.max(0, Math.min(600, m))).apply();
    }

    public static int restMinutes(Context ctx) {
        return Math.max(1, prefs(ctx).getInt(K_REST_MINUTES, DEFAULT_REST_MINUTES));
    }

    /**
     * 交付默认迁移（board card-19102c7e）：把测试期留在设备上的短阈值一次性抹回 45/5/30/10。
     *
     * <p>为什么不能只改代码默认：{@code getInt} 只在**键不存在**时用默认值，
     * 而测试期的 {@code watch_minutes / rest_every_minutes / rest_minutes} 已经写进
     * prefs，升级后旧值会一直盖住新默认。所以这里用标记 {@code delivery_rules_4510}：
     * 只认**测试期那组特征值**（看 ≤5 分钟 + 每 2 分钟休 + 每次休 1 分钟，见
     * {@code docs/43} 的测试记录）才改写，家长自设的其它节奏（如每 30 分钟休 10 分钟、
     * 每 20 分钟休 5 分钟）不受影响。
     *
     * <p>标记不是「跑过就永不重来」：{@code ConfigSync.apply} 之后会再调一次，因为
     * 服务端账号可能存着测试期的值，一次新的配置下发会把 45/10 又盖回 3/2/1。
     * 判断条件是「已干净（不 test-like）且标记已置位」才跳过；一旦又被写成短值，
     * 仍然改回交付默认。这保证「同步回滚」不会把迁移成果吃掉。
     */
    public static void applyDeliveryRules(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx);
            int w = watchMinutes(ctx);
            int re = restEveryMinutes(ctx);
            int rm = restMinutes(ctx);
            boolean testLike = w <= 5 && re == 2 && rm == 1;
            boolean alreadyClean = p.getBoolean("delivery_rules_4510", false) && !testLike;
            if (alreadyClean) {
                return;
            }
            if (testLike) {
                prefs(ctx).edit()
                        .putInt(K_MINUTES, DEFAULT_WATCH_MINUTES)
                        .putInt(K_QUESTIONS, DEFAULT_QUESTIONS_PER_ROUND)
                        .putInt(K_REST_EVERY, DEFAULT_REST_EVERY_MINUTES)
                        .putInt(K_REST_MINUTES, DEFAULT_REST_MINUTES)
                        .putBoolean("delivery_rules_4510", true)
                        .apply();
                android.util.Log.i("Guard", "交付默认迁移：规则已改回 "
                        + DEFAULT_WATCH_MINUTES + "/" + DEFAULT_REST_EVERY_MINUTES
                        + "/" + DEFAULT_REST_MINUTES
                        + "（原 " + w + "/" + re + "/" + rm + "）");
            } else {
                prefs(ctx).edit().putBoolean("delivery_rules_4510", true).apply();
            }
        } catch (Throwable ignored) {
            // 迁移失败不阻断启动；最坏情况保持旧值，和修复前一样
        }
    }

    public static void setRestMinutes(Context ctx, int m) {
        prefs(ctx).edit().putInt(K_REST_MINUTES, Math.max(1, Math.min(120, m))).apply();
    }

    // ── 距离与姿势提醒 ───────────────────────────────────
    /** 摄像头提醒总开关。默认关：这是有隐私感的权限，必须家长主动开。 */
    public static boolean camOn(Context ctx) {
        // 隐私合规：摄像头出厂默认必须关闭，由家长在设置里显式开启（门禁 qa G74 锁定）。
        return prefs(ctx).getBoolean(K_CAM_ON, false);
    }

    public static void setCamOn(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_CAM_ON, on).apply();
    }

    /** 距离阈值（厘米），低于它就提醒。默认 30（儿童胳膊长度附近）。 */
    public static int camDistanceCm(Context ctx) {
        return Math.max(15, Math.min(60, prefs(ctx).getInt(K_CAM_DISTANCE, 30)));
    }

    public static void setCamDistanceCm(Context ctx, int cm) {
        prefs(ctx).edit().putInt(K_CAM_DISTANCE, Math.max(15, Math.min(60, cm))).apply();
    }

    /** 姿势提醒（躺着看、低头趴着看）。 */
    public static boolean camPosture(Context ctx) {
        return prefs(ctx).getBoolean(K_CAM_POSTURE, true);
    }

    /**
     * 2.8.0：是否要求「必须有人脸在画面里且姿势正确」才能看手机。
     *
     * <p>不开启时（默认）：人离开画面 = 不检测，放行。
     * 开启后：离开画面 / 看不到脸，一律视为"无法确认姿势"，按违规处理
     * ——防止孩子把手机架在侧边、人躲出画面继续看。
     */
    private static final String K_CAM_REQUIRE_FACE = "cam_require_face";

    public static boolean camRequireFace(Context ctx) {
        return prefs(ctx).getBoolean(K_CAM_REQUIRE_FACE, false);
    }

    public static void setCamRequireFace(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_CAM_REQUIRE_FACE, on).apply();
    }

    public static void setCamPosture(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_CAM_POSTURE, on).apply();
    }

    /** 走路看手机提醒。 */
    public static boolean camWalk(Context ctx) {
        return prefs(ctx).getBoolean(K_CAM_WALK, true);
    }

    public static void setCamWalk(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_CAM_WALK, on).apply();
    }

    /** 边吃边看提醒（默认关：误报率高于前三条，家长自己决定要不要）。 */
    public static boolean camEat(Context ctx) {
        return prefs(ctx).getBoolean(K_CAM_EAT, false);
    }

    public static void setCamEat(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_CAM_EAT, on).apply();
    }

    // ── 2.3.2 自检（家长能自己看出卡在哪一条）────────────
    public static void heartbeat(Context ctx) {
        prefs(ctx).edit().putLong(K_HB, now()).apply();
    }

    /** 距离上次心跳多少毫秒；0 = 从没跑过。 */
    public static long heartbeatAgoMs(Context ctx) {
        long hb = prefs(ctx).getLong(K_HB, 0L);
        return hb <= 0L ? -1L : Math.max(0L, now() - hb);
    }

    public static void setQuizFailReason(Context ctx, String reason) {
        prefs(ctx).edit().putString(K_QUIZ_FAIL, reason == null ? "" : reason).apply();
    }

    public static String quizFailReason(Context ctx) {
        return prefs(ctx).getString(K_QUIZ_FAIL, "");
    }

    // ── 家长口令 ──────────────────────────────────────────
    /**
     * 2.2.12：手机端只保留「时间动态口令」，与电视端完全一致。
     *
     * <p>2.2.7~2.2.11 期间手机端允许家长设 4~6 位固定口令，等于把「每分钟变一次」
     * 这条防线整条拆掉（孩子看一眼、记一次，之后永久失效）。现改为固定口令一律不认，
     * 老版本存下的值由 {@link #clearLegacyPin(Context)} 在启动时清除。
     */
    public static final boolean ONLY_DYNAMIC_PIN = true;

    /** 清掉历史遗留的自定义口令（2.2.12 起手机端不再支持固定口令）。 */
    public static void clearLegacyPin(Context ctx) {
        if (prefs(ctx).contains(K_PIN)) {
            prefs(ctx).edit().remove(K_PIN).apply();
        }
    }

    public static String parentPin(Context ctx) {
        return prefs(ctx).getString(K_PIN, "");
    }

    /** 是否已设置「自定义家长口令」——2.2.12 起恒为 false（只认时间动态口令）。 */
    public static boolean hasParentPin(Context ctx) {
        return !ONLY_DYNAMIC_PIN && !parentPin(ctx).isEmpty();
    }

    /** 设置 / 清除自定义家长口令；传空字符串即恢复为时间动态口令。 */
    public static void setParentPin(Context ctx, String pin) {
        prefs(ctx).edit().putString(K_PIN, pin == null ? "" : pin.trim()).apply();
    }

    /**
     * 家长口令校验：
     * <ul>
     *   <li>若家长设置了自定义口令 —— 直接比对（支持多位数字）；</li>
     *   <li>否则回退到与电视端同一套「时间动态口令」—— 24 小时制「小时+分钟」之和倒序，
     *       给 ±1 分钟容差。</li>
     * </ul>
     */
    public static boolean checkPin(Context ctx, String input) {
        String custom = ONLY_DYNAMIC_PIN ? "" : parentPin(ctx);
        if (!custom.isEmpty()) {
            return custom.equals(input == null ? "" : input.trim());
        }
        // 2.4.0：与电视端同一套规则 ——「时 + 分」之和倒过来输入，1~2 位，±1 分钟容差。
        return pinExact(input);
    }

    /**
     * 2.4.0 口令候选（与电视端 GateState.pinCandidates() 必须完全一致）：
     * 24 小时制「小时 + 分钟」之和，把和的数字倒过来。
     * 例：07:42 → 49 → "94"；09:07 → 16 → "61"；16:34 → 50 → "05"；00:09 → 9 → "9"。
     *
     * <p>为什么改掉「和的个位」：个位只有 10 种可能，孩子随手按一下就 1/10 概率蒙对；
     * 倒过来绝大多数时候是 2 位，瞎按命中率降到 1/100 量级，家长心算并没有变难。
     * 这仍然只是「防顺手蒙」，不是密码学密钥；真正的防线是 PIN_FAIL_CAP=1 + 锁定时长=观看阈值。
     */
    public static String[] pinCandidates() {
        return pinCandidates(now());
    }

    /**
     * 以 {@code baseMs} 为基准的候选。2.4.1：口令卡打开时把时刻「锚定」下来，
     * 家长看到几点就按几点算 —— 否则边看边算、输到一半跨了分钟，正确答案就
     * 从候选里滑走，一次输入直接锁 10 分钟。锚点超过 2 分钟视为过期，退回实时。
     */
    public static String[] pinCandidates(long baseMs) {
        long base = Math.abs(now() - baseMs) > 120_000L ? now() : baseMs;
        long[] deltas = new long[]{-60_000L, 0L, 60_000L};
        java.util.List<String> out = new java.util.ArrayList<>();
        for (long d : deltas) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(base + d);
            int h24 = c.get(java.util.Calendar.HOUR_OF_DAY);
            int m = c.get(java.util.Calendar.MINUTE);
            // 2.4.2：24 小时制与 12 小时制**都接受**。
            // 用户反馈「按 12 小时制算出来也能通过」——手机状态栏常显示 12 小时制，
            // 家长照着「下午 3:20」算 3+20=23→32，而当年钟是 15 点，算出来对不上，
            // 一次就锁。既然两种读法在我们自己的界面上都合理，就都认。
            addPin(out, h24, m);
            int h12 = h24 % 12;
            if (h12 != h24) {           // 只有下午才会不同，上午 12 小时制 = 24 小时制
                addPin(out, h12, m);
            }
            // 12 点整的两种读法：0 点 / 12 点
            if (h24 == 0 || h24 == 12) {
                addPin(out, 12, m);
            }
        }
        return out.toArray(new String[0]);
    }

    private static void addPin(java.util.List<String> out, int hour, int minute) {
        String pin = reverseSum(hour, minute);
        if (!out.contains(pin)) {
            out.add(pin);
        }
        // 同一时刻的「省略前导零」写法也接受：家长按 5 或按 0、5 都放行。
        String loose = relaxed(pin);
        if (loose != null && !out.contains(loose)) {
            out.add(loose);
        }
    }

    /**
     * 「时 + 分」之和的十进制写法倒过来：49 → "94"，9 → "9"，50 → "05"。
     *
     * <p>**保留前导零**，与电视端 {@code GateState.reverseSum}、家长交付卡、知识库完全一致
     * （04 端统一口径：16:34 → 50 → 05）。「点一次就说不对」不是零的问题，是**输入歧义**：
     * 家长看到文档写 05 会按 0、5；凭直觉补算会只按 5。所以歧义在**接受输入时**消除 ——
     * {@link #pinCandidates(long)} 对同一个时刻同时给出 "05" 与 "5" 两种可接受写法，
     * 家长按哪一种都放行，而规则说明、交付卡、电视端一个字都不用改。
     */
    static String reverseSum(int hour, int minute) {
        return com.gathin.tvlock.core.PinRules.reverseSum(hour, minute);
    }

    /** 一位写法：去掉前导零（"05" → "5"）；本身没有前导零就返回 null。 */
    private static String relaxed(String pin) {
        int i = 0;
        while (i < pin.length() - 1 && pin.charAt(i) == '0') {
            i++;
        }
        return i == 0 ? null : pin.substring(i);
    }

    /** 输入是否完整命中某个候选（1~2 位）。 */
    public static boolean pinExact(String typed) {
        return pinExact(typed, now());
    }

    public static boolean pinExact(String typed, long baseMs) {
        String t = typed == null ? "" : typed.trim();
        if (t.isEmpty()) {
            return false;
        }
        for (String c : pinCandidates(baseMs)) {
            if (c.equals(t)) {
                return true;
            }
        }
        return false;
    }

    /** 是否还存在更长的候选以 typed 为前缀（例如 1 与 18）。 */
    public static boolean pinHasLonger(String typed) {
        return pinHasLonger(typed, now());
    }

    public static boolean pinHasLonger(String typed, long baseMs) {
        String t = typed == null ? "" : typed.trim();
        if (t.isEmpty()) {
            return false;
        }
        for (String c : pinCandidates(baseMs)) {
            if (c.length() > t.length() && c.startsWith(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 输入是否还是某个候选的前缀 —— 决定「继续等下一位」还是「立刻判错」。
     * 口令可能 1 位也可能 2 位，所以不能再「按一位就定生死」。
     */
    public static boolean pinPrefix(String typed) {
        return pinPrefix(typed, now());
    }

    public static boolean pinPrefix(String typed, long baseMs) {
        String t = typed == null ? "" : typed.trim();
        if (t.isEmpty()) {
            return true;
        }
        for (String c : pinCandidates(baseMs)) {
            if (c.startsWith(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 口令屏上显示的时间（24 小时制 HH:mm）。
     *
     * <p>2.2.8：改走 {@link TrustedClock}。之前用系统墙钟，孩子把手机时间拨一下
     * 就能让屏上数字和口令对上 —— 校过时后墙钟被改也不影响。
     */
    public static String pinClock() {
        return TrustedClock.hhmm24();
    }

    /**
     * 可信的「现在」。
     *
     * <p>2.2.8：所有限速、冷却、免打扰、换日判断都必须走这里，不能直接读
     * {@code System.currentTimeMillis()} —— 否则每一项都能靠改系统时间绕过。
     */
    public static long now() {
        return TrustedClock.now();
    }

    /**
     * 口令输错后的锁定时长 = 观看阈值分钟数，下限 10 分钟。
     *
     * <p>与电视端 {@code GateState.pinLockMs()} 同一口径。2.2.7 里硬编码成 30 秒，
     * 而动态口令只有 1 位数字（10 种可能），30 秒的锁根本拦不住穷举。
     */
    public static long pinLockMs(Context ctx) {
        // 2.3.6：锁定跟随**当前**配置，不再固定 10 分钟。
        // 家长反馈「锁定时间没跟着配置变」——根因有三层：
        //   ① 老代码 Math.max(10, w) 让 <10 分钟的配置一律按 10 分钟锁；
        //   ② 规则保存后 30 秒内 ConfigSync.pull 会把服务端旧值写回本地，
        //      锁定用的是「被回滚后的」阈值；
        //   ③ 锁定那一刻才计算，家长改完配置如果没等同步就被锁，用的是旧值。
        // 现在的口径：锁定分钟数 = 当前观看阈值，下限 1 分钟（完全跟随配置）（不是 10）。
        // 为什么下限是 3 而不是 1：1 位数口令只有 10 种可能，锁 1 分钟等于没有防线。
        // 但 10 分钟对「按 3 分钟节奏用」的家庭又太重，3 分钟是折中。
        return Math.max(1, watchMinutes(ctx)) * 60_000L;
    }

    /** 锁定时长（分钟），给界面提示用，和 pinLockMs 同源。 */
    public static int pinLockMinutes(Context ctx) {
        return (int) (pinLockMs(ctx) / 60_000L);
    }

    /** 口令锁还剩多少毫秒；0 = 没锁。 */
    public static long pinLockLeftMs(Context ctx) {
        return Math.max(0L, pinLockUntil(ctx) - now());
    }

    /** 只接受单个数字字符。 */
    private static int parseDigit(String s) {
        if (s == null) {
            return -1;
        }
        s = s.trim();
        if (s.length() != 1) {
            return -1;
        }
        char c = s.charAt(0);
        return (c >= '0' && c <= '9') ? (c - '0') : -1;
    }

    // ── 输错限速：单数字只有 10 种可能，不能让人无限试 ──
    public static int pinFails(Context ctx) {
        return prefs(ctx).getInt("pin_fails", 0);
    }

    public static long pinLockUntil(Context ctx) {
        return prefs(ctx).getLong("pin_lock_until", 0L);
    }

    /**
     * 记一次口令输错。
     *
     * <p>2.2.8 修正（对齐电视端 {@code PIN_FAIL_CAP=1}）：
     * <ul>
     *   <li>试错机会 = <b>1 次</b>，输错立即锁定（原来是「连错 3 次才锁」）；</li>
     *   <li>锁定时长 = {@link #pinLockMs(Context)}（观看阈值，下限 10 分钟），
     *       原来是硬编码 30 秒 —— 1 位数字只有 10 种可能，30 秒挡不住穷举。</li>
     * </ul>
     */
    public static void notePinFail(Context ctx) {
        int n = pinFails(ctx) + 1;
        SharedPreferences.Editor ed = prefs(ctx).edit().putInt("pin_fails", n);
        if (n >= PIN_FAIL_CAP) {
            ed.putLong("pin_lock_until", now() + pinLockMs(ctx));
            ed.putInt("pin_fails", 0);
        }
        ed.apply();
    }

    /** 输错几次即锁定。与电视端一致：只有 1 次机会。 */
    public static final int PIN_FAIL_CAP = 1;

    // ── 进家长模式的冷却：1 分钟内不能进第二次 ──
    //
    // 为什么需要：原来「5 分钟内重开免输口令」是为了方便，但等于家长刚设完
    // 规则离开、孩子马上重开就进去了。现在改成：进过一次就要等 60 秒，
    // 且不再有免输窗口 —— 每次进来都要重新按口令。
    private static final long ENTER_COOLDOWN_MS = 60_000L;

    public static long lastEnterAt(Context ctx) {
        return prefs(ctx).getLong("last_enter_at", 0L);
    }

    public static void markEntered(Context ctx) {
        prefs(ctx).edit().putLong("last_enter_at", now()).apply();
    }

    /** 还要等多少毫秒才能再次进入；0 = 可以进。 */
    public static long enterCooldownLeft(Context ctx) {
        long last = lastEnterAt(ctx);
        if (last <= 0L) {
            return 0L;
        }
        long left = last + ENTER_COOLDOWN_MS - now();
        return Math.max(0L, left);
    }

    public static void clearPinFails(Context ctx) {
        prefs(ctx).edit().putInt("pin_fails", 0).putLong("pin_lock_until", 0L).apply();
    }

    // ── 家长界面暂停计时（2.6.2）─────────────────────────
    /**
     * 家长在配置页 / 相机预览对照页时，不该继续累计"孩子使用时长"，
     * 也不该到点弹题把调试页盖住。用独立布尔标志，不复用免打扰的
     * paused_until（那是家长设的按时长，冲掉会出 bug）。
     */
    // 内存标志：进程被杀后自然归 false，绝不会留下「永远不计时」的死状态
    private static volatile boolean parentUiPaused = false;

    // ── 进程级「家长已验证」信任（4.x）────────────────────────────
    // 用户要求：任意一处通过家长验证后，只要不退出程序就一直放行——
    // 连续进出家长端不再等冷却、跳出去改系统权限再回来也不再弹 PIN；
    // 只有进程被杀 / 真正退出程序后才恢复验证。
    // 纯内存静态量正好满足：进程活着 → 一直 true；进程死 → 自然归 false，
    // 不落盘，避免「永远不用再验证」的死状态。安全权衡已如实告知用户。
    private static volatile boolean parentVerified = false;

    /** 任意一处家长验证成功后置位（进程级，进程重启自动清零）。 */
    public static void markParentVerified(Context ctx) {
        parentVerified = true;
    }

    /** 本次进程内是否已经验证过家长身份。 */
    public static boolean isParentVerified(Context ctx) {
        return parentVerified;
    }

    /** 强制清空（仅排查/测试用，一般无需调用；正常靠进程重启归零）。 */
    public static void clearParentVerified() {
        parentVerified = false;
    }

    /** 2.9.17：家长界面暂停标志的最后刷新时刻（用于超时自动过期）。 */
    private static volatile long parentUiPausedAt = 0L;

    public static void setParentUiPaused(Context ctx, boolean on) {
        parentUiPaused = on;
        parentUiPausedAt = on ? System.currentTimeMillis() : 0L;
    }

    public static boolean parentUiPaused(Context ctx) {
        // 2.9.17：**超时自动过期**。
        // 真机 bug「本轮剩 49s 四分钟不变、一直不弹题」：
        // 前台明明是 B 站，但 parentUiPaused 卡在 true（MIUI 多窗口/PiP 下
        // MainActivity 的 onPause 没回调），导致计时被永久跳过。
        // 家长界面在前台时 onResume 会保持 true，这里加 2 分钟过期作为兜底：
        // 即使生命周期事件丢了，最多 2 分钟后也能自动恢复计时。
        if (parentUiPaused && parentUiPausedAt > 0L
                && System.currentTimeMillis() - parentUiPausedAt > 2 * 60_000L) {
            parentUiPaused = false;
            parentUiPausedAt = 0L;
        }
        return parentUiPaused;
    }

    // ── 免打扰 ────────────────────────────────────────────
    public static long pausedUntil(Context ctx) {
        return prefs(ctx).getLong(K_PAUSED_UNTIL, 0L);
    }

    public static void pauseFor(Context ctx, int minutes) {
        prefs(ctx).edit()
                .putLong(K_PAUSED_UNTIL, now() + minutes * 60_000L)
                .apply();
    }

    public static void clearPause(Context ctx) {
        prefs(ctx).edit().putLong(K_PAUSED_UNTIL, 0L).apply();
    }

    public static boolean paused(Context ctx) {
        // 2.9.26：**不再用 parentUiPaused 布尔标志**，改用 MainActivityGate 引用计数。
        // 真机反复事故：MIUI 下 MainActivity.onPause 不回调 → parentUiPaused 卡 true
        // → 计时永久停摆、再也不弹题。引用计数的好处：进程被杀/崩溃时静态量自然归零，
        // 不会留下"永远不计时"的死状态；且 GuardService 里还有 60s 泄漏兜底。
        // 保留 parentUiPaused(ctx) 仅在它超时未过期时才算（双重保险）。
        return (parentUiPaused(ctx) && MainActivityGate.isParentUiReallyVisible())
                || pausedUntil(ctx) > now();
    }

    public static int pausedLeftMinutes(Context ctx) {
        long left = pausedUntil(ctx) - now();
        return left <= 0 ? 0 : (int) ((left + 59_999) / 60_000);
    }

    // ── 豁免应用（高级，默认空 = 全管控）──────────────────
    public static String exemptRaw(Context ctx) {
        return prefs(ctx).getString(K_EXEMPT, "");
    }

    public static void setExemptRaw(Context ctx, String s) {
        prefs(ctx).edit().putString(K_EXEMPT, s == null ? "" : s.trim()).apply();
    }

    public static boolean isExempt(Context ctx, String pkg) {
        String raw = exemptRaw(ctx);
        if (raw.isEmpty() || pkg == null) {
            return false;
        }
        for (String p : raw.split(",")) {
            String t = p.trim();
            if (!t.isEmpty() && (pkg.equals(t) || pkg.startsWith(t))) {
                return true;
            }
        }
        return false;
    }

    /** 豁免应用包名集合（不管控这些 App）。 */
    public static java.util.Set<String> exemptPkgs(Context ctx) {
        String raw = exemptRaw(ctx);
        java.util.Set<String> out = new java.util.HashSet<>();
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split(",")) {
                if (!s.trim().isEmpty()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }

    public static void setExemptPkgs(Context ctx, java.util.Collection<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (String p : pkgs) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(p);
        }
        setExemptRaw(ctx, sb.toString());
    }

    // ── 今日统计 ──────────────────────────────────────────
    private static String today() {
        // 2.2.8：换日也走可信时钟，改系统时间刷「今日统计」无效
        return TrustedClock.dayCompact();
    }

    private static void rollDay(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String d = today();
        if (!d.equals(p.getString(K_DAY, ""))) {
            p.edit().putString(K_DAY, d)
                    .putLong(K_TODAY_MS, 0L)
                    .putLong(K_USED_MS, 0L)
                    .putLong(K_REST_MS, 0L)
                    .putInt(K_TODAY_QA, 0)
                    // 3.9.2：挣时长模式按天重置今日消耗与当日赚得记录
                    .putLong(K_EARN_TODAY_MS, 0L)
                    .putLong(K_EARN_USED_MS, 0L)
                    // 2.9.32：跨天清掉休息会话，避免隔夜残留进度被恢复
                    .putBoolean(K_REST_SESSION_ON, false)
                    .putLong(K_REST_SESSION_MS, 0L)
                    .putLong(K_REST_SESSION_TOTAL, 0L)
                    .apply();
        }
    }

    public static long todayMs(Context ctx) {
        rollDay(ctx);
        return prefs(ctx).getLong(K_TODAY_MS, 0L);
    }

    public static long usedMs(Context ctx) {
        rollDay(ctx);
        return prefs(ctx).getLong(K_USED_MS, 0L);
    }

    public static long restAccMs(Context ctx) {
        rollDay(ctx);
        return prefs(ctx).getLong(K_REST_MS, 0L);
    }

    public static int todayAnswered(Context ctx) {
        rollDay(ctx);
        return prefs(ctx).getInt(K_TODAY_QA, 0);
    }

    // ── 3.9.2：挣时长模式（对比 StudyOnTV 的核心差距） ────────────
    // 旧模型：固定 45 分钟 = watch_minutes，用一点少一点，做完题没奖励 → 孩子没有
    // 「为了多玩一会而做题」的动力。
    // 新模型：balance_ms 是可消费的余额，答对一题按星级加分钟，用完为止。
    // 两种模式靠 earn_mode 开关并存，老用户默认 false（行为不变）。

    /** 是否开启挣时长模式。 */
    public static boolean earnMode(Context ctx) {
        return prefs(ctx).getBoolean(K_EARN_MODE, false);
    }

    /** 开启/关闭挣时长。关闭时余额归零，回到固定额度模型。 */
    public static void setEarnMode(Context ctx, boolean on) {
        SharedPreferences.Editor e = prefs(ctx).edit().putBoolean(K_EARN_MODE, on);
        if (!on) {
            e.putLong(K_BALANCE_MS, 0L);
        }
        e.apply();
    }

    /** 每日赚得时长上限（分钟）。0 = 不设上限。 */
    public static int earnCapMin(Context ctx) {
        return Math.max(0, prefs(ctx).getInt(K_EARN_CAP_MIN, 120));
    }

    public static void setEarnCapMin(Context ctx, int minutes) {
        prefs(ctx).edit().putInt(K_EARN_CAP_MIN, Math.max(0, minutes)).apply();
    }

    // ── 3.9.6：答错立即重练 ──────────────────────────────
    /** 答错后是否立刻重来同一题（换个选项顺序）直到答对。默认开。 */
    public static boolean retryOnWrong(Context ctx) {
        return prefs(ctx).getBoolean(K_RETRY_ON_WRONG, true);
    }

    public static void setRetryOnWrong(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_RETRY_ON_WRONG, on).apply();
    }

    // ── Phase2：答错自动换题 ──────────────────────────────
    /**
     * 答错后是否跳过讲解面板直接换下一题（继续推进，不重练同题）。
     * 默认开：孩子答错时只看到「正确答案是 X」一行，自动进下一题，不卡流程。
     * 与 retryOnWrong 独立：retryOnWrong 是「同题重练」，autoSkipWrong 是「答错不卡直接换」。
     */
    public static boolean autoSkipWrong(Context ctx) {
        return prefs(ctx).getBoolean(K_AUTO_SKIP_WRONG, true);
    }

    public static void setAutoSkipWrong(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_AUTO_SKIP_WRONG, on).apply();
    }

    // ── 3.9.7：锁定时禁止改系统设置 ──────────────────────
    /** 锁定态下是否禁止孩子进入系统设置改权限/卸载。默认开。 */
    public static boolean blockSettingsWhenLocked(Context ctx) {
        return prefs(ctx).getBoolean(K_BLOCK_SETTINGS, true);
    }

    public static void setBlockSettingsWhenLocked(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_BLOCK_SETTINGS, on).apply();
    }

    // ── 合规 P0：排行榜公开授权 ──────────────────────
    /**
     * 是否允许孩子出现在公开排行榜。默认关——孩子档案的公开必须家长显式同意。
     * 只有家长在家长模式里打开开关、且成功写回服务端后才会置 true。
     */
    public static boolean leaderboardOptIn(Context ctx) {
        return prefs(ctx).getBoolean(K_LEADERBOARD_OPT_IN, false);
    }

    public static void setLeaderboardOptIn(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_LEADERBOARD_OPT_IN, on).apply();
    }

    /** 3.9.18：闯关音乐开关，默认开。关了 BGM 与答对/答错音效都不发。 */
    public static boolean challengeMusic(Context ctx) {
        return prefs(ctx).getBoolean(K_CHALLENGE_MUSIC, true);
    }

    public static void setChallengeMusic(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_CHALLENGE_MUSIC, on).apply();
    }

    /** 分步讲解朗读开关（默认开）。 */
    public static boolean explainTts(Context ctx) {
        return prefs(ctx).getBoolean(K_EXPLAIN_TTS, true);
    }

    public static void setExplainTts(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_EXPLAIN_TTS, on).apply();
    }

    /**
     * 闯关皮肤索引：-1 = 跟随章节自动（默认），0~4 = 用户选定的皮肤。
     * 存的是原始值，越界由 ChapterTheme.effectiveIndex 收口。
     */
    public static int challengeSkin(Context ctx) {
        return prefs(ctx).getInt(K_CHALLENGE_SKIN, -1);
    }

    public static void setChallengeSkin(Context ctx, int skin) {
        prefs(ctx).edit().putInt(K_CHALLENGE_SKIN, skin).apply();
    }

    /**
     * 3.9.7：当前是否处于「锁定态」——需要在无障碍服务里拦截系统设置页。
     *
     * <p>命中任一即为锁定：
     * <ol>
     *   <li>时段控制把当前时段锁住（硬规则，答多少题都不解锁）；</li>
     *   <li>额度耗尽（quotaLeftMs ≤ 0，挣时长模式下余额为 0）；</li>
     *   <li>答题页或休息页浮层正在显示（孩子正被要求答题/休息）。</li>
     * </ol>
     * 只在这些时刻才拦，平时不碰家长/孩子的正常设置操作。
     */
    public static boolean isLockedNow(Context ctx) {
        if (!enabled(ctx) || ConsentSync.needsConsent(ctx)) {
            return false;
        }
        if (scheduleLockedNow(ctx)) {
            return true;
        }
        if (quotaLeftMs(ctx) <= 0L) {
            return true;
        }
        // 4.3.0：滚动窗口超限也是锁定态（禁改设置同样生效）。
        if (windowExceeded(ctx)) {
            return true;
        }
        if (QuizOverlay.isShowing() || RestOverlay.isShowing()) {
            return true;
        }
        return false;
    }

    /** 挣到但还没花掉的时间余额。 */
    public static long balanceMs(Context ctx) {
        rollDay(ctx);
        return Math.max(0L, prefs(ctx).getLong(K_BALANCE_MS, 0L));
    }

    /** 3.9.2：挣时长模式下今日「已消耗」的毫秒（统计用，不影响余额）。 */

    public static long addEarnTodayUsedMs(Context ctx, long delta) {
        if (delta <= 0) {
            return earnTodayUsedMs(ctx);
        }
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        long v = p.getLong(K_EARN_USED_MS, 0L) + delta;
        p.edit().putLong(K_EARN_USED_MS, v).apply();
        noteWindowWatch(ctx, delta);   // 4.3.0：挣时长模式同样受滚动窗口约束
        return v;
    }

    public static long earnTodayUsedMs(Context ctx) {
        rollDay(ctx);
        return prefs(ctx).getLong(K_EARN_USED_MS, 0L);
    }

    public static long earnTodayMs(Context ctx) {
        rollDay(ctx);
        return prefs(ctx).getLong(K_EARN_TODAY_MS, 0L);
    }

    /** 今日还能赚多少毫秒。cap=0 表示不限。 */
    public static long earnRemainingTodayMs(Context ctx) {
        int cap = earnCapMin(ctx);
        if (cap <= 0) {
            return Long.MAX_VALUE;
        }
        long capMs = cap * 60_000L;
        return Math.max(0L, capMs - earnTodayMs(ctx));
    }

    /**
     * 答对一题，往余额里加时间。
     *
     * @param minutes 要加的分钟数（0 或负数不加）
     * @return 实际入账的毫秒数（受每日上限截断）
     */
    public static long earnMinutes(Context ctx, long minutes) {
        if (minutes <= 0) {
            return 0L;
        }
        long deltaMs = minutes * 60_000L;
        long room = earnRemainingTodayMs(ctx);
        if (room <= 0L) {
            return 0L;
        }
        deltaMs = Math.min(deltaMs, room);
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        p.edit()
                .putLong(K_BALANCE_MS, p.getLong(K_BALANCE_MS, 0L) + deltaMs)
                .putLong(K_EARN_TODAY_MS, p.getLong(K_EARN_TODAY_MS, 0L) + deltaMs)
                .apply();
        return deltaMs;
    }

    /**
     * 3.9.2：挣时长模式下，切到受控应用且亮屏时从余额里扣时间。
     *
     * <p><b>StudyOnTV 的关键口径：答题、家长验证、桌面、锁屏、熄屏都不扣。</b>
     * 孩子答 10 道题的 5 分钟不该算在他玩的时间头上 —— 那是负激励。
     * 所以本方法只应由 {@code GuardService} 在"确证切到受控应用"时调用；
     * {@code addUsedMs}（旧路径）在挣时长模式下不应再被调用。
     *
     * @return 实际扣掉的毫秒数（余额不足时扣到 0）
     */
    public static long spendFromBalance(Context ctx, long delta) {
        if (!earnMode(ctx) || delta <= 0) {
            return 0L;
        }
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        long left = p.getLong(K_BALANCE_MS, 0L);
        long used = Math.min(left, delta);
        if (used > 0) {
            p.edit().putLong(K_BALANCE_MS, left - used).apply();
        }
        return used;
    }

    /**
     * 计时：同时累加「本轮」「今日」「距离下次休息」。
     *
     * <p><b>3.9.2 起按 earn_mode 分流：</b>
     * 开启挣时长时，亮屏时间记进 {@code K_EARN_USED_MS}（统计/休息计数用），
     * <b>不动余额</b>；余额只在 {@link #spendFromBalance} 里被 GuardService
     * 在"确证切到受控应用"时扣。这样孩子答题的 5 分钟不会白玩掉他挣的时间。
     * 固定时长模式行为完全不变。
     */
    public static void addUsedMs(Context ctx, long delta) {
        if (delta <= 0) {
            return;
        }
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor e = p.edit()
                .putLong(K_USED_MS, p.getLong(K_USED_MS, 0L) + delta)
                .putLong(K_TODAY_MS, p.getLong(K_TODAY_MS, 0L) + delta)
                .putLong(K_REST_MS, p.getLong(K_REST_MS, 0L) + delta);
        if (earnMode(ctx)) {
            e.putLong(K_EARN_USED_MS, p.getLong(K_EARN_USED_MS, 0L) + delta);
        }
        e.apply();
        // 4.3.0：同一段观看也记进滚动窗口（开关关时 noteWindowWatch 内部直接返回）。
        noteWindowWatch(ctx, delta);
    }

    /**
     * 4.4.16：只推进「距离下次休息」的累计（{@link #restAccMs}），不动观看时长/余额。
     *
     * <p>背景：{@link #addUsedMs} 是唯一写 {@code K_REST_MS} 的地方，而
     * {@code GuardService} 在闯关（{@code inChallenge}）和挣时长（{@link #addEarnTodayUsedMs}）
     * 两条路径上都不会调 {@code addUsedMs}，导致这两种情况下休息倒计时被冻结，
     * 与「闯关时护眼/休息仍生效」的实现承诺相反（2026-12-23 phone-timer 取证发现）。
     * 这两个场景下观看时长本来就不该累计，但休息累计必须继续走，故拆出此方法单独调用。
     *
     * <p>不调用 {@code noteWindowWatch}：窗口累计只属于观看时长，由调用方按各自路径负责。
     */
    public static void addRestMs(Context ctx, long delta) {
        if (delta <= 0) {
            return;
        }
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        p.edit().putLong(K_REST_MS, p.getLong(K_REST_MS, 0L) + delta).apply();
    }

    /**
     * 剩余可用毫秒。
     * 挣时长模式 = balance（可能为 0，此时该锁）；
     * 固定模式 = watch_minutes - used_ms（旧行为，不变）。
     */
    public static long quotaLeftMs(Context ctx) {
        if (earnMode(ctx)) {
            return balanceMs(ctx);
        }
        long total = watchMinutes(ctx) * 60_000L;
        return Math.max(0L, total - usedMs(ctx));
    }

    // ── 4.3.0：滚动窗口观看时长限制 ──────────────────────────────
    // 语义：过去 X 小时内累计观看 ≤ M 分钟；超出即硬锁，等最早的记录滑出窗口、
    // 累计自然降下来自动恢复（不用答题）。家长可 PIN 临时放行一次应急。
    // 记账用「分钟桶」：key = 分钟序号（可信时钟 now/60000），value = 该分钟观看毫秒。
    // 锁定期间不再记桶（否则每 tick 都补新桶 → 永远恢复不了）。

    /** 是否启用滚动窗口限制。默认关——老用户行为完全不变。 */
    public static boolean windowLimitOn(Context ctx) {
        return prefs(ctx).getBoolean(K_WINDOW_ON, false);
    }

    public static void setWindowLimitOn(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_WINDOW_ON, on).apply();
    }

    /** 窗口长度（小时），1~24，默认 2。 */
    public static int windowHours(Context ctx) {
        return clamp(prefs(ctx).getInt(K_WINDOW_HOURS, 2), 1, 24);
    }

    public static void setWindowHours(Context ctx, int hours) {
        prefs(ctx).edit().putInt(K_WINDOW_HOURS, clamp(hours, 1, 24)).apply();
        pruneWindowBuckets(ctx, now());
    }

    /** 窗口内观看上限（分钟），1~1440，默认 30。 */
    public static int windowMinutes(Context ctx) {
        return clamp(prefs(ctx).getInt(K_WINDOW_MINUTES, 30), 1, 1440);
    }

    public static void setWindowMinutes(Context ctx, int minutes) {
        prefs(ctx).edit().putInt(K_WINDOW_MINUTES, clamp(minutes, 1, 1440)).apply();
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 家长 PIN 临时放行截止时刻（毫秒，可信时钟）。 */
    public static long windowReleaseUntil(Context ctx) {
        return prefs(ctx).getLong(K_WINDOW_RELEASE_UNTIL, 0L);
    }

    /** 临时放行是否仍有效。 */
    public static boolean windowReleaseActive(Context ctx) {
        return windowReleaseUntil(ctx) > now();
    }

    /** 家长临时放行一段时间（分钟）。 */
    public static void tempReleaseWindow(Context ctx, int minutes) {
        prefs(ctx).edit().putLong(K_WINDOW_RELEASE_UNTIL,
                now() + Math.max(1, minutes) * 60_000L).apply();
    }

    public static void endWindowRelease(Context ctx) {
        prefs(ctx).edit().putLong(K_WINDOW_RELEASE_UNTIL, 0L).apply();
    }

    /** 窗口长度（毫秒）。 */
    private static long windowMs(Context ctx) {
        return windowHours(ctx) * 3_600_000L;
    }

    /**
     * 记一段观看时长进当前分钟桶。
     *
     * <p>锁定期间与家长临时放行期间都不记：
     * 前者防止「锁了还在累加 → 永不恢复」，后者是给家长的应急放行让路。
     */
    public static void noteWindowWatch(Context ctx, long delta) {
        if (!windowLimitOn(ctx) || delta <= 0) {
            return;
        }
        long at = now();
        if (windowReleaseActive(ctx) || windowExceeded(ctx)) {
            return;
        }
        SharedPreferences p = prefs(ctx);
        long minute = at / 60_000L;
        java.util.LinkedHashMap<Long, Long> buckets = readWindowBuckets(ctx);
        long val = buckets.containsKey(minute) ? buckets.get(minute) : 0L;
        buckets.put(minute, val + delta);
        long cutoff = at - windowMs(ctx);
        java.util.Iterator<java.util.Map.Entry<Long, Long>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getKey() * 60_000L <= cutoff) {
                it.remove();
            }
        }
        p.edit().putString(K_WINDOW_BUCKETS, serializeBuckets(buckets, cutoff)).apply();
    }

    /** 窗口内已观看毫秒数（顺带清理过期桶）。 */
    public static long windowUsedMs(Context ctx) {
        if (!windowLimitOn(ctx)) {
            return 0L;
        }
        long at = now();
        long cutoff = at - windowMs(ctx);
        java.util.LinkedHashMap<Long, Long> buckets = readWindowBuckets(ctx);
        long sum = 0L;
        boolean changed = false;
        java.util.Iterator<java.util.Map.Entry<Long, Long>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<Long, Long> e = it.next();
            if (e.getKey() * 60_000L <= cutoff) {
                it.remove();
                changed = true;
            } else {
                sum += e.getValue();
            }
        }
        if (changed) {
            prefs(ctx).edit().putString(K_WINDOW_BUCKETS, serializeBuckets(buckets, cutoff)).apply();
        }
        return sum;
    }

    /** 是否已超出窗口上限（锁定态）。 */
    public static boolean windowExceeded(Context ctx) {
        if (!windowLimitOn(ctx) || windowReleaseActive(ctx)) {
            return false;
        }
        return windowUsedMs(ctx) >= windowMinutes(ctx) * 60_000L;
    }

    /**
     * 预计恢复时刻（毫秒，可信时钟）；0 表示当前未超限或无法估算。
     *
     * <p>按分钟从旧到新丢桶，直到累计 ≤ 上限；最后一个被丢掉的桶的过期时刻即恢复点。
     */
    public static long windowRecoverAt(Context ctx) {
        if (!windowExceeded(ctx)) {
            return 0L;
        }
        long limit = windowMinutes(ctx) * 60_000L;
        long winMs = windowMs(ctx);
        java.util.LinkedHashMap<Long, Long> buckets = readWindowBuckets(ctx);
        long sum = 0L;
        for (java.util.Map.Entry<Long, Long> e : buckets.entrySet()) {
            sum += e.getValue();
        }
        long recover = 0L;
        for (java.util.Map.Entry<Long, Long> e : buckets.entrySet()) {
            if (sum <= limit) {
                break;
            }
            sum -= e.getValue();
            recover = (e.getKey() + 1) * 60_000L + winMs;
        }
        return recover;
    }

    private static void pruneWindowBuckets(Context ctx, long at) {
        long cutoff = at - windowMs(ctx);
        java.util.LinkedHashMap<Long, Long> b = readWindowBuckets(ctx);
        java.util.Iterator<Long> it = b.keySet().iterator();
        while (it.hasNext()) {
            if (it.next() * 60_000L <= cutoff) {
                it.remove();
            }
        }
        prefs(ctx).edit().putString(K_WINDOW_BUCKETS, serializeBuckets(b, cutoff)).apply();
    }

    private static java.util.LinkedHashMap<Long, Long> readWindowBuckets(Context ctx) {
        java.util.LinkedHashMap<Long, Long> out = new java.util.LinkedHashMap<>();
        String raw = prefs(ctx).getString(K_WINDOW_BUCKETS, "");
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        String[] parts = raw.split(",");
        java.util.ArrayList<long[]> tmp = new java.util.ArrayList<>();
        for (String part : parts) {
            int colon = part.indexOf(':');
            if (colon <= 0 || colon >= part.length() - 1) {
                continue;
            }
            try {
                long m = Long.parseLong(part.substring(0, colon));
                long v = Long.parseLong(part.substring(colon + 1));
                if (m > 0 && v > 0) {
                    tmp.add(new long[]{m, v});
                }
            } catch (NumberFormatException ignored) {
            }
        }
        java.util.Collections.sort(tmp, (a, b) -> Long.compare(a[0], b[0]));
        for (long[] kv : tmp) {
            out.put(kv[0], kv[1]);
        }
        return out;
    }

    private static String serializeBuckets(java.util.LinkedHashMap<Long, Long> buckets, long cutoff) {
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<Long, Long> e : buckets.entrySet()) {
            if (e.getKey() * 60_000L <= cutoff) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        return sb.toString();
    }

    /**
     * 上次「账已结清」的墙钟时刻（毫秒）。
     *
     * <p>为什么需要它：进程被 MIUI 杀掉后重启，`lastTickAt` 从 0 开始，被冻住/被杀掉
     * 那几分钟的观看就整段丢了 —— 家长看到的仍然是「随便用、不计时」。所以在每次
     * 计时落账后把墙钟写进 prefs，服务启动时用使用情况事件把「上次落账 → 现在」
     * 的亮屏时长补记回来（同样封顶 15 分钟，并跳过 1 分钟以内的正常重启）。
     */
    public static long lastTickWall(Context ctx) {
        return prefs(ctx).getLong("last_tick_wall", 0L);
    }

    public static void setLastTickWall(Context ctx, long wallMs) {
        prefs(ctx).edit().putLong("last_tick_wall", wallMs).apply();
    }

    /**
     * 答对一轮：本轮清零、今日答题 +1（这里记的是轮次，统计用）。
     *
     * <p><b>2.2.20：不再清零休息计时。</b>原来这里把 {@code rest_acc_ms} 也归零，
     * 而默认规则是「亮屏 3 分钟弹一轮题」——每轮都清零，45 分钟的休息阈值
     * <b>永远到不了</b>，休息功能等于死代码（真机 09:57 实测：答完一轮，
     * 「下次休息」始终从 45 分钟重新数起）。休息数的是「连续用眼时长」，
     * 只应在真的休息过之后归零（{@link #resetRest}），与答题轮次无关。
     *
     * <p><b>3.9.2：挣时长模式</b>下这里额外按「答对题数 × 每题星级分钟数」
     * 往余额里加时间。{@code stars} 是 0-3 星；星级分钟数可在设置里改。
     */
    public static void completeRound(Context ctx) {
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        p.edit()
                .putLong(K_USED_MS, 0L)
                .putInt(K_TODAY_QA, p.getInt(K_TODAY_QA, 0) + 1)
                .apply();
        if (earnMode(ctx)) {
            // 3.9.3：按星级分别计价（1/2/3 星各自的单价，支持小数）
            if (earnedStars > 0) {
                int stars = (int) Math.min(3L, earnedStars);
                settleStarReward(ctx, 0, 0, stars);
                earnedStars = 0;
            }
        }
    }

    /** 3.9.2：最近一次答对累计的星级，由服务端结算时喂进来。 */
    private static long earnedStars = 0L;

    /**
     * 3.9.3：星级差异化奖励 —— 1 星 / 2 星 / 3 星分别值多少分钟。
     *
     * <p>为什么按星级分价：同样是「答对」，3 星那局孩子是又快又准，
     * 1 星那局是磕磕绊绊。给一样的时长等于告诉孩子「凑够就行」，
     * 按星级给价才把「认真做对」和「蒙对」分开（借鉴 StudyOnTV）。
     *
     * <p>用十分之一分钟为单位的整数存（{@code *_tenth}），避免 SharedPreferences
     * 没有 double 还得自己序列化；{@link #earnStarTenths(int)} 直接给整数，
     * 界面显示时除以 10。
     */
    private static final String[] STAR_KEYS = {
            "earn_star1_tenth", "earn_star2_tenth", "earn_star3_tenth"};

    /** 默认 1 星 = 1 分钟、2 星 = 3 分钟、3 星 = 5 分钟（越准越值钱）。 */
    private static final int[] STAR_DEFAULT_TENTHS = {10, 30, 50};

    // ── Phase2：星级每日独立上限 ──
    /** 每日每星级最多累计多少分钟（0 = 不设上限）。键名跨天重置由 rollDay 负责。 */
    private static final String[] STAR_CAP_KEYS = {
            "earn_star1_cap_min", "earn_star2_cap_min", "earn_star3_cap_min"};
    /** 默认上限：1 星 5 分钟、2 星 15 分钟、3 星 25 分钟 —— 鼓励追求高星。 */
    private static final int[] STAR_CAP_DEFAULT_MIN = {5, 15, 25};
    /** 今日已累计各星级入账毫秒数（跨 TrustedClock.day() 重置）。 */
    private static final String[] STAR_TODAY_KEYS = {
            "earn_star1_today_ms", "earn_star2_today_ms", "earn_star3_today_ms"};

    private static int starIdx(int stars) {
        return Math.min(3, Math.max(1, stars));      // 1..3
    }

    public static int earnStarTenths(Context ctx, int stars) {
        int i = starIdx(stars) - 1;
        return Math.max(0, prefs(ctx).getInt(STAR_KEYS[i], STAR_DEFAULT_TENTHS[i]));
    }

    public static void setEarnStarTenths(Context ctx, int stars, int tenths) {
        int i = starIdx(stars) - 1;
        prefs(ctx).edit().putInt(STAR_KEYS[i], Math.max(0, tenths)).apply();
    }

    // ── Phase2：星级每日独立上限（每星级自己的每日额度，0 表示不设上限）──
    /** 某星级的每日上限分钟数（0 = 不设上限）。 */
    public static int earnStarCapMin(Context ctx, int stars) {
        int i = starIdx(stars) - 1;
        return Math.max(0, prefs(ctx).getInt(STAR_CAP_KEYS[i], STAR_CAP_DEFAULT_MIN[i]));
    }

    public static void setEarnStarCapMin(Context ctx, int stars, int minutes) {
        int i = starIdx(stars) - 1;
        prefs(ctx).edit().putInt(STAR_CAP_KEYS[i], Math.max(0, minutes)).apply();
    }

    /** 今日已累计某星级入账毫秒数。 */
    public static long earnStarTodayMs(Context ctx, int stars) {
        int i = starIdx(stars) - 1;
        return prefs(ctx).getLong(STAR_TODAY_KEYS[i], 0L);
    }

    /** 手动清零某星级今日累计（调试/重置用）。 */
    public static void resetStarTodayMs(Context ctx, int stars) {
        int i = starIdx(stars) - 1;
        prefs(ctx).edit().putLong(STAR_TODAY_KEYS[i], 0L).apply();
    }

    /** 兼容旧设置：把「每分钟/星」当作 1 星单价写进去。 */
    public static int earnPerStarMinutes(Context ctx) {
        return Math.max(0, prefs(ctx).getInt("earn_star_min", 1));
    }

    public static void setEarnPerStarMinutes(Context ctx, int minutes) {
        prefs(ctx).edit().putInt("earn_star_min", Math.max(0, minutes)).apply();
    }

    /** 3.9.2：结算时把本局拿到的星级喂进来，下次 completeRound 生效。 */
    public static void noteStarsEarned(Context ctx, int stars) {
        if (!earnMode(ctx) || stars <= 0) {
            return;
        }
        earnedStars += stars;
    }

    /** 3.9.3：兼容老调用 —— 单局拿到的星级整颗入账。 */
    public static long settleStars(Context ctx, int stars) {
        if (stars <= 0) {
            return 0L;
        }
        int s3 = stars >= 3 ? 1 : 0;
        int s2 = stars == 2 ? 1 : 0;
        int s1 = stars == 1 ? 1 : 0;
        return settleStarReward(ctx, s1, s2, s3);
    }

    /**
     * 3.9.3：星级差异化结算 —— 把本局 1/2/3 星各几颗换成分钟。
     *
     * <p>Phase2 新增：每星级独立的每日上限（starCapMin）。先按星级分别算可入账量，
     * 各星级自己截断后合并成总毫秒数，再走 {@link #earnMs} 叠加总额度 cap。
     * 两层截断互不干扰：某星达到上限后不再入账，但其他星级正常；全部都到上限后
     * settleStarReward 返回 0，余额不再增加。
     *
     * @return 本次入账的毫秒数（可能被每星级独立上限或总额度截断）
     */
    public static long settleStarReward(Context ctx, int oneStar, int twoStar, int threeStar) {
        if (!earnMode(ctx)) {
            return 0L;
        }
        rollDay(ctx);
        // Phase2：每星级独立上限 —— 分别算、分别截断
        long msByStar[] = new long[3];     // [0]=1星, [1]=2星, [2]=3星
        int counts[] = {Math.max(0, oneStar), Math.max(0, twoStar), Math.max(0, threeStar)};
        for (int i = 0; i < 3; i++) {
            int stars = counts[i];
            if (stars <= 0) continue;
            int starNum = i + 1;
            long totalTenths = (long) stars * earnStarTenths(ctx, starNum);
            long totalMs = totalTenths * 6000L;
            int capMin = earnStarCapMin(ctx, starNum);
            if (capMin > 0) {
                long today = earnStarTodayMs(ctx, starNum);
                long remain = capMin * 60_000L - today;
                if (remain <= 0L) {
                    totalMs = 0L;
                } else {
                    totalMs = Math.min(totalMs, remain);
                }
            }
            if (totalMs > 0) {
                prefs(ctx).edit().putLong(STAR_TODAY_KEYS[i],
                        earnStarTodayMs(ctx, starNum) + totalMs).apply();
                msByStar[i] = totalMs;
            }
        }
        long total = msByStar[0] + msByStar[1] + msByStar[2];
        if (total <= 0L) return 0L;
        return earnMs(ctx, total);
    }

    /** 3.9.3：按毫秒入账（{@link #earnMinutes} 只收整分钟，这里要小数）。 */
    public static long earnMs(Context ctx, long ms) {
        if (ms <= 0) {
            return 0L;
        }
        long cap = earnCapMin(ctx);
        rollDay(ctx);
        long today = earnTodayMs(ctx);
        long allow = ms;
        if (cap > 0) {
            long remain = cap * 60_000L - today;
            if (remain <= 0L) {
                return 0L;
            }
            allow = Math.min(allow, remain);
        }
        SharedPreferences p = prefs(ctx);
        p.edit()
                .putLong(K_BALANCE_MS, balanceMs(ctx) + allow)
                .putLong(K_EARN_TODAY_MS, today + allow)
                .apply();
        return allow;
    }

    public static void resetRest(Context ctx) {
        // 2.9.1：除了清零累计，还要通知 GuardService 重置 tick 基准。
        // 真机 bug「家长放行后又卡死」：resetRest 清零了 K_REST_MS，但
        // GuardService 的 lastTickAt 仍停在放行前，下一次 tick 的 delta 会把
        // 放行前那段时间重新补记回去（addUsedMs），restLeftMs 立刻又归零
        // → 又判定该休息 → 休息页被重建，看起来就是"卡死"。
        prefs(ctx).edit()
                .putLong(K_REST_MS, 0L)
                .putLong("rest_reset_at", System.currentTimeMillis())
                .apply();
    }

    // ── 2.9.31：休息会话进度持久化 ────────────────────────────
    // 真机 bug「休息提示了19秒，再进就重新计时」：restedMs 只在 RestOverlay
    // 的静态内存里，show() 每次无条件清零、finish() 也不落盘，所以退出即丢。
    // 现在把「本次休息已休息多少」以及总时长写进 prefs，show() 优先恢复。
    private static final String K_REST_SESSION_ON = "rest_session_on";
    private static final String K_REST_SESSION_MS = "rest_session_ms";
    private static final String K_REST_SESSION_TOTAL = "rest_session_total_ms";

    /** 保存本次休息进度（ticker 里周期调用 + 退出前调用）。 */
    public static void saveRestSession(Context ctx, long restedMs, long totalMs) {
        if (ctx == null) {
            return;
        }
        prefs(ctx).edit()
                .putBoolean(K_REST_SESSION_ON, true)
                .putLong(K_REST_SESSION_MS, Math.max(0L, restedMs))
                .putLong(K_REST_SESSION_TOTAL, Math.max(0L, totalMs))
                .apply();
    }

    /** 是否有进行中的休息会话。 */
    public static boolean restSessionOn(Context ctx) {
        return prefs(ctx).getBoolean(K_REST_SESSION_ON, false);
    }

    /** 已休息毫秒（进行中会话）。 */
    public static long restSessionMs(Context ctx) {
        return prefs(ctx).getLong(K_REST_SESSION_MS, 0L);
    }

    /** 本次休息总时长毫秒。 */
    public static long restSessionTotalMs(Context ctx) {
        return prefs(ctx).getLong(K_REST_SESSION_TOTAL, 0L);
    }

    /** 结束会话（休息真正完成 or 家长放行时调用）。 */
    public static void clearRestSession(Context ctx) {
        if (ctx == null) {
            return;
        }
        prefs(ctx).edit()
                .putBoolean(K_REST_SESSION_ON, false)
                .putLong(K_REST_SESSION_MS, 0L)
                .putLong(K_REST_SESSION_TOTAL, 0L)
                .apply();
    }

    /** 上次 resetRest 的时刻（0 = 从未放过行）。 */
    public static long restResetAt(Context ctx) {
        return prefs(ctx).getLong("rest_reset_at", 0L);
    }

    /** 临时放行一轮：只清本轮累计，不动今日统计，**也不清休息计时**（放行的是答题，不是眼睛）。 */
    public static void releaseRound(Context ctx) {
        prefs(ctx).edit()
                .putLong(K_USED_MS, 0L)
                .apply();
    }

    public static void resetToday(Context ctx) {
        prefs(ctx).edit()
                .putLong(K_USED_MS, 0L)
                .putLong(K_TODAY_MS, 0L)
                .putLong(K_REST_MS, 0L)
                .putInt(K_TODAY_QA, 0)
                .putString(K_DAY, today())
                .apply();
    }

    /** 距离下一次弹题还剩多少毫秒。 */
    public static long leftMs(Context ctx) {
        long total = watchMinutes(ctx) * 60_000L;
        return Math.max(0L, total - usedMs(ctx));
    }

    /** 距离下一次强制休息还剩多少毫秒；未开启休息返回 -1。 */
    public static long restLeftMs(Context ctx) {
        int every = restEveryMinutes(ctx);
        if (every <= 0) {
            return -1L;
        }
        return Math.max(0L, every * 60_000L - restAccMs(ctx));
    }

    public static long lastQuizMs(Context ctx) {
        return prefs(ctx).getLong(K_LAST_QUIZ_MS, 0L);
    }

    /**
     * 2.7.4：记录「我不会 / 没学过」的跳过次数，与电视端 StatsStore.noteSkip 对齐。
     * 按天累计（跟今日答题轮次同一套日切逻辑）。
     */
    public static void noteQuizSkip(Context ctx, String kind) {
        String key = "skip_" + kind + "_" + today();
        prefs(ctx).edit().putInt(key, prefs(ctx).getInt(key, 0) + 1).apply();
    }

    public static int quizSkipCount(Context ctx, String kind) {
        return prefs(ctx).getInt("skip_" + kind + "_" + today(), 0);
    }

    public static void markQuiz(Context ctx) {
        prefs(ctx).edit().putLong(K_LAST_QUIZ_MS, now()).apply();
    }

    // ── 2.2.6 年级（与电视端一致）─────────────────────────
    /** 出题年级。空 = 不限年级。 */
    public static String grade(Context ctx) {
        return prefs(ctx).getString(K_GRADE, "二年级");
    }

    public static void setGrade(Context ctx, String g) {
        prefs(ctx).edit().putString(K_GRADE, g == null ? "" : g).apply();
    }

    /** 出题科目，逗号分隔；空 = 不限（与电视端一致）。 */
    public static java.util.Set<String> subjects(Context ctx) {
        String raw = prefs(ctx).getString(K_SUBJECTS, "");
        java.util.Set<String> out = new java.util.HashSet<>();
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split(",")) {
                if (!s.trim().isEmpty()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }

    public static void setSubjects(Context ctx, java.util.Collection<String> subs) {
        StringBuilder sb = new StringBuilder();
        for (String x : subs) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(x);
        }
        prefs(ctx).edit().putString(K_SUBJECTS, sb.toString()).apply();
    }

    // ── 2.2.9 答题记录与学习进度 ──────────────────────────
    /** 记一轮答题。最多留 50 条，够看趋势也不占地方。 */
    public static void addHistory(Context ctx, int correct, int need) {
        try {
            String raw = prefs(ctx).getString(K_HISTORY, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("ts", now());
            o.put("c", correct);
            o.put("n", need);
            arr.put(o);
            org.json.JSONArray out = new org.json.JSONArray();
            for (int i = Math.max(0, arr.length() - 50); i < arr.length(); i++) {
                out.put(arr.get(i));
            }
            prefs(ctx).edit().putString(K_HISTORY, out.toString()).apply();
            // 4.2.0：同时按天归档——这里只记「轮次」；逐题作答在 onPick 里记（answer/正确分开存）。
            StatsStore.noteRound(ctx);
        } catch (Throwable ignored) {
        }
    }

    // ── 4.2.0 免答券：连续答对 3 道得 1 张，用一次直接放行一轮 ──────────
    /** 当前持有的免答券张数。 */
    public static int voucherCount(Context ctx) {
        return prefs(ctx).getInt(K_VOUCHER, 0);
    }

    /** 当前连续答对数（答错归零，满 3 发券后归零重数）。 */
    public static int correctStreak(Context ctx) {
        return prefs(ctx).getInt(K_CORRECT_STREAK, 0);
    }

    /**
     * 记一道题的作答结果，维护连续答对计数并在满 3 道时发 1 张券。
     *
     * @return true 表示本次「刚刚挣到 1 张券」（UI 可弹提示），false 表示没有新券。
     */
    public static boolean noteAnswerForVoucher(Context ctx, boolean correct) {
        try {
            int streak = correct ? correctStreak(ctx) + 1 : 0;
            int vouchers = voucherCount(ctx);
            boolean earned = false;
            if (streak >= 3) {
                streak = 0;
                vouchers += 1;
                earned = true;
            }
            prefs(ctx).edit()
                    .putInt(K_CORRECT_STREAK, streak)
                    .putInt(K_VOUCHER, vouchers)
                    .apply();
            return earned;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 花掉 1 张免答券。成功返回 true；没有券返回 false（不扣负数）。 */
    public static boolean useVoucher(Context ctx) {
        int n = voucherCount(ctx);
        if (n <= 0) {
            return false;
        }
        prefs(ctx).edit().putInt(K_VOUCHER, n - 1).apply();
        return true;
    }

    private static org.json.JSONArray history(Context ctx) {
        try {
            return new org.json.JSONArray(prefs(ctx).getString(K_HISTORY, "[]"));
        } catch (Throwable e) {
            return new org.json.JSONArray();
        }
    }

    /** 最近几轮的文字记录，新的在前。 */
    public static String historyText(Context ctx, int max) {
        org.json.JSONArray arr = history(ctx);
        StringBuilder sb = new StringBuilder();
        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA);
        int n = 0;
        for (int i = arr.length() - 1; i >= 0 && n < max; i--, n++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            sb.append(f.format(new java.util.Date(o.optLong("ts"))))
                    .append("　答对 ").append(o.optInt("c"))
                    .append("/").append(o.optInt("n")).append(" 道\n");
        }
        return sb.length() == 0 ? "还没有答题记录" : sb.toString();
    }

    /** 累计答对题数（用于学习进度）。 */
    public static int totalCorrect(Context ctx) {
        org.json.JSONArray arr = history(ctx);
        int sum = 0;
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o != null) {
                sum += o.optInt("c");
            }
        }
        return sum;
    }

    /**
     * 学习进度：每累计答对 20 道升一级，1~6 级。
     * 出题时只取「单元序号 ≤ 当前等级」的题，答得越稳放得越宽。
     * 这是电视端 learned_order 的简化版（电视按日历周推，手机按正确量推）。
     */
    public static int learnedOrder(Context ctx) {
        return Math.max(1, Math.min(6, 1 + totalCorrect(ctx) / 20));
    }

    // ── 2.2.5 游戏管控 ───────────────────────────────────
    //
    // 两种模式：
    //   开：游戏中到点直接弹答题页，答完才能继续玩（和普通使用一样拦）
    //   关：不拦游戏，但记时长；退出游戏后按「每满 1 分钟 = 1 道题」补答

    /** 是否管控游戏。关掉时走「事后补题」。 */
    public static boolean gameControl(Context ctx) {
        return prefs(ctx).getBoolean(K_GAME_CTRL, false);
    }

    public static void setGameControl(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_GAME_CTRL, on).apply();
    }

    /** 本次游戏已玩毫秒（退出游戏后结算，结算完清零）。 */
    public static long gameMs(Context ctx) {
        return prefs(ctx).getLong(K_GAME_MS, 0L);
    }

    public static void addGameMs(Context ctx, long delta) {
        long v = gameMs(ctx) + Math.max(0L, delta);
        prefs(ctx).edit().putLong(K_GAME_MS, v).apply();
    }

    public static void setGameMs(Context ctx, long ms) {
        prefs(ctx).edit().putLong(K_GAME_MS, Math.max(0L, ms)).apply();
    }

    public static void resetGameMs(Context ctx) {
        prefs(ctx).edit().putLong(K_GAME_MS, 0L).apply();
    }

    /** 欠下的题数（玩 15 分钟 = 15 道）。 */
    public static int gameDebt(Context ctx) {
        return Math.max(0, prefs(ctx).getInt(K_GAME_DEBT, 0));
    }

    public static void setGameDebt(Context ctx, int n) {
        prefs(ctx).edit().putInt(K_GAME_DEBT, Math.max(0, n)).apply();
    }

    public static void addGameDebt(Context ctx, int n) {
        setGameDebt(ctx, gameDebt(ctx) + Math.max(0, n));
    }

    /** 上次看到的游戏包名，用于判断「还在同一个游戏里」还是「已经退出」。 */
    public static String gamePkg(Context ctx) {
        return prefs(ctx).getString(K_GAME_PKG, "");
    }

    public static void setGamePkg(Context ctx, String pkg) {
        prefs(ctx).edit().putString(K_GAME_PKG, pkg == null ? "" : pkg).apply();
    }

    /**
     * 家长手工勾选的「游戏应用」包名集合。
     *
     * <p>为什么不能靠自动识别：Android 的 {@code ApplicationInfo.category} 只有
     * 应用市场收录的 App 才会被打上 GAME，国内游戏基本都不打（王者荣耀就没有）。
     * 所以让家长在列表里勾一下，最准。
     */
    public static java.util.Set<String> gamePkgs(Context ctx) {
        String raw = prefs(ctx).getString(K_GAME_PKGS, "");
        java.util.Set<String> out = new java.util.HashSet<>();
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split(",")) {
                if (!s.trim().isEmpty()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }

    public static void setGamePkgs(Context ctx, java.util.Collection<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (String p : pkgs) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(p);
        }
        prefs(ctx).edit().putString(K_GAME_PKGS, sb.toString()).apply();
    }

    /** 游戏每「多少分钟」换算一次。 */
    public static int gameMinutesPer(Context ctx) {
        return Math.max(1, prefs(ctx).getInt(K_GAME_PER_MIN, 1));
    }

    public static void setGameMinutesPer(Context ctx, int n) {
        prefs(ctx).edit().putInt(K_GAME_PER_MIN, Math.max(1, Math.min(120, n))).apply();
    }

    /** 每换算一次补「多少道题」。 */
    public static int gameQuestionsPer(Context ctx) {
        return Math.max(1, prefs(ctx).getInt(K_GAME_PER_Q, 1));
    }

    public static void setGameQuestionsPer(Context ctx, int n) {
        prefs(ctx).edit().putInt(K_GAME_PER_Q, Math.max(1, Math.min(50, n))).apply();
    }

    /**
     * 把游戏时长按家长配的比例换算成题数。
     *
     * <p>规则：{@code 题数 = 分钟数 × 每次题数 ÷ 每次分钟数}。
     * 默认 1 分钟 1 道，玩 15 分钟就是 15 道；
     * 配成「每 5 分钟 2 道」，玩 15 分钟就是 6 道。
     */
    public static int gameMinutesToQuestions(Context ctx, long playedMs) {
        int mins = (int) (playedMs / 60_000L);
        if (mins <= 0) {
            return 0;
        }
        int per = gameMinutesPer(ctx);
        int q = gameQuestionsPer(ctx);
        return (int) ((long) mins * q / per);
    }

    public static long gameLastTickMs(Context ctx) {
        return prefs(ctx).getLong(K_GAME_LAST_MS, 0L);
    }

    public static void setGameLastTickMs(Context ctx, long ms) {
        prefs(ctx).edit().putLong(K_GAME_LAST_MS, ms).apply();
    }

    /** 本次进入游戏的时刻（wall clock）。0 表示当前不在游戏里。 */
    public static long gameStartMs(Context ctx) {
        return prefs(ctx).getLong(K_GAME_START, 0L);
    }

    public static void setGameStartMs(Context ctx, long ms) {
        prefs(ctx).edit().putLong(K_GAME_START, ms).apply();
    }

    /**
     * 退出游戏时结算：把本次游戏时长换算成待答题目数。
     * 每满 1 分钟记 1 道，不足 1 分钟的零头丢弃（避免玩 10 秒也要答题）。
     *
     * @return 本次新增的题数
     */
    public static int settleGame(Context ctx) {
        // 用「进入时刻 → 现在」的墙钟差，而不是逐 tick 累加。
        // 原因：MIUI 的游戏加速会把我们的后台服务冻住，游戏期间一次 tick 都跑不了，
        // 累加式计时会永远得 0。墙钟差不受冻结影响。
        long start = gameStartMs(ctx);
        long ms = start > 0 ? Math.max(0L, now() - start) : gameMs(ctx);
        setGameStartMs(ctx, 0L);
        int mins = (int) (ms / 60_000L);
        resetGameMs(ctx);
        if (mins <= 0) {
            return 0;
        }
        addGameDebt(ctx, mins);
        return mins;
    }

    // ── 3.9.4：时段控制（借鉴 StudyOnTV 的七×四十八格子） ────────────
    //
    // 把一星期切成 7 × 48 个 30 分钟格子。家长点格子决定「这个时段允许用手机」。
    // 三种语义：
    //   MODE_LOCK_OUT  ：允许时段内可正常用；允许时段外锁定（不许用）
    //   MODE_FREE_OUT  ：允许时段内答题解锁；允许时段外自由看（不锁）
    //   MODE_LOCK_IN   ：允许时段内需答题锁；允许时段外完全不锁（Phase2 新增）
    //                    —— 反了 FREE_OUT 的语义：时段外不锁答题，时段内才锁答题
    // 默认关闭（scheduleOn = false），不开就等于行为不变。

    /** 格子总数：7 天 × 48 个半小时。 */
    public static final int SLOT_COUNT = 7 * 48;
    /** 允许时段内可正常用，时段外锁定。 */
    public static final int MODE_LOCK_OUT = 0;
    /** 允许时段内答题解锁，时段外自由看。 */
    public static final int MODE_FREE_OUT = 1;
    /** Phase2：允许时段内需答题锁，时段外完全不锁。 */
    public static final int MODE_LOCK_IN = 2;

    private static final String K_SCHEDULE_ON = "schedule_on";
    private static final String K_SCHEDULE_MODE = "schedule_mode";
    private static final String K_SCHEDULE_SLOTS = "schedule_slots";
    /** 节假日/调休日按「周末时间」走（StudyOnTV 的做法）。 */
    private static final String K_SCHEDULE_HOLIDAY = "schedule_holiday_weekend";
    /** 法定节假日日期表（家长可编辑，逗号分隔 yyyy-MM-dd）。 */
    private static final String K_SCHEDULE_HOLIDAY_DAYS = "schedule_holiday_days";
    /** 调休上班日（虽然是周六日但要上学，按工作日走）。 */
    private static final String K_SCHEDULE_WORKDAYS = "schedule_workdays";

    public static boolean scheduleOn(Context ctx) {
        return prefs(ctx).getBoolean(K_SCHEDULE_ON, false);
    }

    public static void setScheduleOn(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_SCHEDULE_ON, on).apply();
    }

    public static int scheduleMode(Context ctx) {
        return prefs(ctx).getInt(K_SCHEDULE_MODE, MODE_LOCK_OUT);
    }

    public static void setScheduleMode(Context ctx, int mode) {
        int v;
        if (mode == MODE_FREE_OUT) v = MODE_FREE_OUT;
        else if (mode == MODE_LOCK_IN) v = MODE_LOCK_IN;
        else v = MODE_LOCK_OUT;
        prefs(ctx).edit().putInt(K_SCHEDULE_MODE, v).apply();
    }

    /** 读格子：返回 336 个字符的串（'1' 允许 / '0' 不允许），长度不足自动补齐。 */
    private static String slotsRaw(Context ctx) {
        String raw = prefs(ctx).getString(K_SCHEDULE_SLOTS, "");
        if (raw == null || raw.length() != SLOT_COUNT) {
            StringBuilder sb = new StringBuilder(SLOT_COUNT);
            for (int i = 0; i < SLOT_COUNT; i++) {
                sb.append('1');      // 默认全允许（家长没动过就不该挡孩子）
            }
            return sb.toString();
        }
        return raw;
    }

    public static boolean slotAllowed(Context ctx, int day, int slot) {
        if (day < 0 || day > 6 || slot < 0 || slot > 47) {
            return true;
        }
        return slotsRaw(ctx).charAt(day * 48 + slot) == '1';
    }

    public static void setSlot(Context ctx, int day, int slot, boolean allowed) {
        if (day < 0 || day > 6 || slot < 0 || slot > 47) {
            return;
        }
        char[] arr = slotsRaw(ctx).toCharArray();
        arr[day * 48 + slot] = allowed ? '1' : '0';
        prefs(ctx).edit().putString(K_SCHEDULE_SLOTS, new String(arr)).apply();
    }

    /** 整行（一天）一起设，界面上「整行点一下」用。 */
    public static void setDaySlots(Context ctx, int day, boolean allowed) {
        if (day < 0 || day > 6) {
            return;
        }
        char[] arr = slotsRaw(ctx).toCharArray();
        for (int i = 0; i < 48; i++) {
            arr[day * 48 + i] = allowed ? '1' : '0';
        }
        prefs(ctx).edit().putString(K_SCHEDULE_SLOTS, new String(arr)).apply();
    }

    /** 常用模板：睡觉时间（22:00-06:30）全禁 —— 家长最常用的一键。 */
    public static void applySleepTemplate(Context ctx) {
        char[] arr = slotsRaw(ctx).toCharArray();
        for (int d = 0; d < 7; d++) {
            for (int i = 0; i < 48; i++) {
                // 22:00 = 第 44 格；06:30 = 第 13 格
                boolean night = i >= 44 || i < 13;
                arr[d * 48 + i] = night ? '0' : '1';
            }
        }
        prefs(ctx).edit().putString(K_SCHEDULE_SLOTS, new String(arr)).apply();
    }

    /** 常用模板：上学日（周一~周五 07:00-21:30），周末放开。 */
    public static void applySchoolTemplate(Context ctx) {
        char[] arr = slotsRaw(ctx).toCharArray();
        for (int d = 0; d < 7; d++) {
            for (int i = 0; i < 48; i++) {
                // 0=周日：真正的「周一~周五」是 1~5。旧版写成 d <= 4（周日~周四），
                // 与本方法注释「周一~周五」差一天，会把周日误锁、把周五误放开。
                boolean weekday = d >= 1 && d <= 5;
                // 07:00 = 第 14 格；21:30 = 第 43 格（含）
                boolean win = i >= 14 && i <= 43;
                arr[d * 48 + i] = (!weekday || win) ? '1' : '0';
            }
        }
        prefs(ctx).edit().putString(K_SCHEDULE_SLOTS, new String(arr)).apply();
    }

    // ---------- 节假日识别 ----------
    //
    // 为什么需要：只按星期几分工作日/周末，一到寒假、国庆就全错 ——
    // 放假第一天孩子还在按上学日 07:00-21:30 被限制，或者反过来
    // 调休的周六（要上学）被当成周末放开。所以额外记两张表：
    //   节假日表：这些日期按周末规则
    //   调休日表：这些日期按工作日规则（优先于节假日表）
    // 表是本地手填的（不自动联网：孩子手机不该为了这个去请求网络），
    // 家长模式下可以粘贴一段日期，或者用「按今年填好」一键生成。

    /** 节假日是否按周末时间（默认开）。 */
    public static boolean holidayAsWeekend(Context ctx) {
        return prefs(ctx).getBoolean(K_SCHEDULE_HOLIDAY, true);
    }

    public static void setHolidayAsWeekend(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_SCHEDULE_HOLIDAY, on).apply();
    }

    public static String holidayDaysRaw(Context ctx) {
        String v = prefs(ctx).getString(K_SCHEDULE_HOLIDAY_DAYS, "");
        return v == null ? "" : v;
    }

    public static void setHolidayDaysRaw(Context ctx, String csv) {
        prefs(ctx).edit().putString(K_SCHEDULE_HOLIDAY_DAYS, normDayList(csv)).apply();
    }

    public static String workdaysRaw(Context ctx) {
        String v = prefs(ctx).getString(K_SCHEDULE_WORKDAYS, "");
        return v == null ? "" : v;
    }

    public static void setWorkdaysRaw(Context ctx, String csv) {
        prefs(ctx).edit().putString(K_SCHEDULE_WORKDAYS, normDayList(csv)).apply();
    }

    /** 把用户粘贴的乱七八糟的日期整理成 `yyyy-MM-dd,yyyy-MM-dd`。 */
    private static String normDayList(String csv) {
        if (csv == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String part : csv.split("[,，;；\\s]+")) {
            String d = normalizeDay(part);
            if (d == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(d);
        }
        return sb.toString();
    }

    /** `2026-1-5`、`2026/01/05`、`20260105` 都认；不合法返回 null。 */
    private static String normalizeDay(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        if (t.isEmpty()) {
            return null;
        }
        int y, m, d;
        try {
            if (t.indexOf('-') > 0 || t.indexOf('/') > 0) {
                String[] p = t.split("[-/]");
                if (p.length != 3) {
                    return null;
                }
                y = Integer.parseInt(p[0].trim());
                m = Integer.parseInt(p[1].trim());
                d = Integer.parseInt(p[2].trim());
            } else if (t.length() == 8) {
                y = Integer.parseInt(t.substring(0, 4));
                m = Integer.parseInt(t.substring(4, 6));
                d = Integer.parseInt(t.substring(6, 8));
            } else {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        if (y < 2000 || y > 2100 || m < 1 || m > 12 || d < 1 || d > 31) {
            return null;
        }
        return String.format(java.util.Locale.US, "%04d-%02d-%02d", y, m, d);
    }

    private static String todayKey() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now());
        return String.format(java.util.Locale.US, "%04d-%02d-%02d",
                cal.get(java.util.Calendar.YEAR),
                cal.get(java.util.Calendar.MONTH) + 1,
                cal.get(java.util.Calendar.DAY_OF_MONTH));
    }

    /** 今天是不是调休上班日（周六日但要上学）。 */
    public static boolean isMakeupWorkday(Context ctx) {
        String t = todayKey();
        for (String d : workdaysRaw(ctx).split(",")) {
            if (d.equals(t)) {
                return true;
            }
        }
        return false;
    }

    /** 今天是不是节假日（法定假日/寒暑假等，按家长填的表）。 */
    public static boolean isHolidayToday(Context ctx) {
        if (isMakeupWorkday(ctx)) {
            return false;      // 调休优先
        }
        String t = todayKey();
        for (String d : holidayDaysRaw(ctx).split(",")) {
            if (d.equals(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 今天在时段控制里按哪一天走。
     *
     * <p>正常返回真实星期几（0=周日）；如果今天被标成节假日且「节假日按周末」开着，
     * 返回 6（周六）—— 用周六那一行；调休上班日且今天是周末则返回 1（周一）。
     */
    public static int scheduleDayIndex(Context ctx) {
        int raw = dayOfWeekNow();
        if (!holidayAsWeekend(ctx)) {
            return raw;
        }
        if (isMakeupWorkday(ctx) && (raw == 0 || raw == 6)) {
            return 1;          // 调休：借周一的规则
        }
        if (isHolidayToday(ctx) && raw != 0 && raw != 6) {
            return 6;          // 假日：借周六的规则
        }
        return raw;
    }

    /**
     * 一键把某年的法定节假日 + 调休日填进表。
     *
     * <p>写死的是国务院公布的安排；没有联网所以不会自动更新，
     * 新的一年需要家长手动补（或改这里）。只做「少见的例外」，
     * 寒暑假请家长自己加日期区间。
     */
    public static void fillHolidayTable(Context ctx, int year) {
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
        prefs(ctx).edit()
                .putString(K_SCHEDULE_HOLIDAY_DAYS, holidays)
                .putString(K_SCHEDULE_WORKDAYS, workdays)
                .apply();
    }

    /** 现在是星期几（0=周日，与 java Calendar 一致）。 */
    private static int dayOfWeekNow() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now());
        return cal.get(java.util.Calendar.DAY_OF_WEEK) - 1;
    }

    private static int slotOfNow() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now());
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 2
                + (cal.get(java.util.Calendar.MINUTE) >= 30 ? 1 : 0);
    }

    /** 当前这个半小时格子允不允许用。 */
    public static boolean allowedNow(Context ctx) {
        // 3.9.5：用 scheduleDayIndex 而不是 dayOfWeekNow ——
        // 节假日/调休日要借周末/工作日的规则（StudyOnTV 同款）。
        return slotAllowed(ctx, scheduleDayIndex(ctx), slotOfNow());
    }

    /**
     * 时段控制是否应该「现在锁住」。
     *
     * <p>三档语义：
     * <ul>
     *   <li>{@link #MODE_LOCK_OUT} (0)：时段外锁定，时段内不锁。{@code return !allowedNow()}</li>
     *   <li>{@link #MODE_FREE_OUT} (1)：时段内外都不锁（时段外自由，时段内答题解锁 = 无硬锁）。</li>
     *   <li>{@link #MODE_LOCK_IN} (2)：Phase2 新档，只在「允许时段内」锁答题，时段外完全不锁。
     *       反 FREE_OUT 的语义：{@code return allowedNow()} —— 允许的时段反而锁，不允许的时段放开。</li>
     * </ul>
     */
    public static boolean scheduleLockedNow(Context ctx) {
        if (!scheduleOn(ctx)) {
            return false;
        }
        int mode = scheduleMode(ctx);
        if (mode == MODE_FREE_OUT) {
            return false;
        }
        if (mode == MODE_LOCK_IN) {
            // Phase2：只在允许时段内锁，时段外自由
            return allowedNow(ctx);
        }
        // MODE_LOCK_OUT：时段外锁，时段内不锁（反 allowedNow）
        return !allowedNow(ctx);
    }

    // ==================== 题目级间隔记忆（对齐 TV GateState:1285-1371） ====================

    /** 答对后多少天内不再出这道题（10 天）。 */
    private static final long Q_RIGHT_GAP_MS = 10L * 24 * 3600 * 1000;
    /** 答错后多少天内不再出这道题（3 天）。 */
    private static final long Q_WRONG_GAP_MS = 3L * 24 * 3600 * 1000;
    /** 题目记忆条目的自愈上限：超过就整批清掉重来（防止 prefs 无限长大）。 */
    private static final int Q_MASTERY_CAP = 3000;

    /**
     * 记一条作答结果（题目级记忆的写入口）。
     *
     * <p>记忆写失败绝不影响判分流程（catch RuntimeException 吞掉）。
     */
    public static void noteQuestionResult(Context ctx, String qid, boolean correct) {
        if (qid == null || qid.isEmpty()) {
            return;
        }
        try {
            long now = TrustedClock.now();
            long gap = correct ? Q_RIGHT_GAP_MS : Q_WRONG_GAP_MS;
            int r = 0;
            int w = 0;
            String prev = prefs(ctx).getString("qm_" + qid, "");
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
            int total = prefs(ctx).getInt("qm_total", 0);
            if (total >= Q_MASTERY_CAP) {
                wipeQuestionMastery(ctx);
                total = 0;
            }
            prefs(ctx).edit()
                    .putString("qm_" + qid, (now + gap) + "," + r + "," + w)
                    .putInt("qm_total", total + 1)
                    .commit();
        } catch (RuntimeException ignored) {
            // 记忆写失败只是复习节奏不准，绝不允许影响判分/放行
        }
    }

    /** 这道题现在是不是「该复习了」（没记录过 = 该出）。 */
    public static boolean questionDue(Context ctx, String qid) {
        if (qid == null || qid.isEmpty()) {
            return true;
        }
        String v = prefs(ctx).getString("qm_" + qid, "");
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
    public static int questionMasteryCount(Context ctx) {
        return prefs(ctx).getInt("qm_total", 0);
    }

    /** 清空全部题目级记忆（家长端/售后命令用）。 */
    public static void clearLearningMemory(Context ctx) {
        wipeQuestionMastery(ctx);
    }

    private static void wipeQuestionMastery(Context ctx) {
        try {
            java.util.Map<String, ?> all = prefs(ctx).getAll();
            SharedPreferences.Editor e = prefs(ctx).edit();
            for (String k : all.keySet()) {
                if (k.startsWith("qm_")) {
                    e.remove(k);
                }
            }
            e.putInt("qm_total", 0).commit();
        } catch (RuntimeException ignored) {
        }
    }

    /** 下一个允许时段的开始时刻（毫秒），给界面提示「X 点后才能用」；找不到返回 0。 */
    public static long nextAllowedAt(Context ctx) {
        if (!scheduleOn(ctx)) {
            return 0L;
        }
        int d0 = scheduleDayIndex(ctx);
        int s0 = slotOfNow();
        for (int step = 1; step <= SLOT_COUNT; step++) {
            int idx = (d0 * 48 + s0 + step) % SLOT_COUNT;
            int d = idx / 48;
            int sl = idx % 48;
            if (slotAllowed(ctx, d, sl)) {
                int daysAhead = step / SLOT_COUNT;
                long base = now() + (long) daysAhead * 24L * 3600L * 1000L;
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.setTimeInMillis(base);
                cal.set(java.util.Calendar.HOUR_OF_DAY, sl / 2);
                cal.set(java.util.Calendar.MINUTE, (sl % 2) * 30);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                return cal.getTimeInMillis();
            }
        }
        return 0L;
    }
}
