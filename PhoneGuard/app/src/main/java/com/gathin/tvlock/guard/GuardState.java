package com.gathin.tvlock.guard;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 手机答题锁的状态与配置。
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

    // ── 规则（默认值与电视端一致）────────────────────────
    public static int watchMinutes(Context ctx) {
        return Math.max(1, prefs(ctx).getInt(K_MINUTES, 15));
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
     * 而且 returnPkg 为空时直接 return 什么都不做。结果：浮层 hide 了，但答题锁的
     * MainActivity 还停在前台，家长看到"放行后还是答题锁界面"。
     * 现在：先尝试拉回原 App，无论如何都用 HOME intent 兜底，把答题锁推到后台。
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

    /** 标记「这次暂停是答题锁发的」，只有它才负责恢复。 */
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
        // 能把答题锁的 Activity 彻底推到后台，家长不会再看到它。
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
        return Math.max(1, prefs(ctx).getInt(K_QUESTIONS, 3));
    }

    public static void setQuestionsPerRound(Context ctx, int n) {
        prefs(ctx).edit().putInt(K_QUESTIONS, Math.max(1, Math.min(10, n))).apply();
    }

    public static int restEveryMinutes(Context ctx) {
        return Math.max(0, prefs(ctx).getInt(K_REST_EVERY, 45));
    }

    public static void setRestEveryMinutes(Context ctx, int m) {
        prefs(ctx).edit().putInt(K_REST_EVERY, Math.max(0, Math.min(600, m))).apply();
    }

    public static int restMinutes(Context ctx) {
        return Math.max(1, prefs(ctx).getInt(K_REST_MINUTES, 10));
    }

    public static void setRestMinutes(Context ctx, int m) {
        prefs(ctx).edit().putInt(K_REST_MINUTES, Math.max(1, Math.min(120, m))).apply();
    }

    // ── 距离与姿势提醒 ───────────────────────────────────
    /** 摄像头提醒总开关。默认关：这是有隐私感的权限，必须家长主动开。 */
    public static boolean camOn(Context ctx) {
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
        String s = String.valueOf(hour + minute);
        return new StringBuilder(s).reverse().toString();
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

    /** 计时：同时累加「本轮」「今日」「距离下次休息」。 */
    public static void addUsedMs(Context ctx, long delta) {
        if (delta <= 0) {
            return;
        }
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        p.edit()
                .putLong(K_USED_MS, p.getLong(K_USED_MS, 0L) + delta)
                .putLong(K_TODAY_MS, p.getLong(K_TODAY_MS, 0L) + delta)
                .putLong(K_REST_MS, p.getLong(K_REST_MS, 0L) + delta)
                .apply();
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
     */
    public static void completeRound(Context ctx) {
        rollDay(ctx);
        SharedPreferences p = prefs(ctx);
        p.edit()
                .putLong(K_USED_MS, 0L)
                .putInt(K_TODAY_QA, p.getInt(K_TODAY_QA, 0) + 1)
                .apply();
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
        } catch (Throwable ignored) {
        }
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
}
