package com.gathin.tvlock.guard;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

/**
 * 2.9.0：用无障碍服务顶起答题页 / 休息页。
 *
 * <p><b>为什么需要它</b>：Android 10（API 29）起禁止后台应用直接 startActivity，
 * Service 里的 startActivity 会被系统静默丢弃；`setFullScreenIntent` 又依赖
 * 通知渠道重要性不被 ROM 降级（MiTV/MIUI 上常被强制成 IMPORTANCE_MIN），
 * 于是「横屏全屏看视频/玩游戏时不弹题」反复复发。
 *
 * <p>无障碍服务是**系统授予的例外通道**：它被视为辅助功能，可以直接
 * {@code startActivity} 把全屏页面顶到任意前台应用之上，不需要
 * SYSTEM_ALERT_WINDOW，也不受后台启动限制。这是国内管控类 App 的标准做法。
 *
 * <p><b>使用边界（很重要，写清楚以免被误解为偷看内容）</b>：
 * <ul>
 *   <li>只在本 App 自己需要弹出答题/休息页时，由 {@link #requestLaunch} 主动调用；</li>
 *   <li>监听窗口事件仅为感知「当前前台是谁」，用于到点判断，**不读取、不记录
 *       任何界面文本内容**，也不转发任何数据；</li>
 *   <li>不调用 {@code setServiceInfo} 之外的任何自动化点击能力。</li>
 * </ul>
 */
public class QuizAccessibilityService extends AccessibilityService {

    private static final String TAG = "QuizA11y";

    /** 全局单例：服务连上后才有值，断开置 null。 */
    private static volatile QuizAccessibilityService INSTANCE;

    /** 主线程暂存：服务尚未连上时先记下意图，连上后补发。 */
    private static volatile Intent pendingIntent;

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        INSTANCE = this;
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                // 只要窗口状态变化（前台应用切换、横竖屏切换），
                // 不要内容变化 —— 我们不看内容。
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
                info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
                info.notificationTimeout = 0;
                info.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
                setServiceInfo(info);
            }
        } catch (Throwable t) {
            Log.w(TAG, "setServiceInfo failed", t);
        }
        Log.i(TAG, "无障碍服务已连接");
        // 连上时如果有暂存的启动意图，补发一次
        Intent p = pendingIntent;
        pendingIntent = null;
        if (p != null) {
            launchNow(p);
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        INSTANCE = null;
        Log.i(TAG, "无障碍服务已断开");
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 仅用于感知前台包名变化（供到点判断用），不读取事件文本。
        if (event == null) {
            return;
        }
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null) {
                String p = pkg.toString();
                // 应用切换才更新时间戳（同包重复回调不算"新鲜"）
                if (!p.equals(lastForegroundPkg)) {
                    lastForegroundAtMs = System.currentTimeMillis();
                }
                lastForegroundPkg = p;
                // 3.9.7：锁定态下禁止孩子溜进系统设置关权限/卸载。
                // 必须放在包名更新的后面（lastForegroundPkg 已是新值）。
                guardSensitiveSettings(p, event);
            }
        }
    }

    // ── 3.9.7：锁定时禁止改系统设置 ──────────────────────
    /** 系统设置包名（各家 ROM 都是它）。 */
    private static final String SETTINGS_PKG = "com.android.settings";
    /** 应用商店 / 应用市场包名前缀（防卸载）。 */
    private static final String[] MARKET_PKGS = {
            "com.android.vending",          // Google Play
            "com.miui.securitycenter",      // 小米安全中心（应用管理/卸载入口）
            "com.miui.appmanager",
            "com.huawei.appmarket",
            "com.huawei.systemmanager",
            "com.tencent.android.qqdownloader",
            "com.oppo.market", "com.vivo.market", "com.heytap.market"
    };
    /** 同一次入侵的拦截节流：2 秒内不重复弹 HOME/Toast。 */
    private static volatile long lastGuardAtMs = 0L;

    /**
     * 检测到前台进入敏感设置页时，若当前处于锁定态则按 HOME 踢回。
     *
     * <p>放行规则（绝不误伤家长）：
     * <ul>
     *   <li>开关关闭 / 未锁定 → 不管；</li>
     *   <li>{@link MainActivityGate#isInternalHop()}：家长在 App 内主动跳授权页 → 放行；</li>
     *   <li>{@link MainActivityGate#isParentUiReallyVisible()}：家长配置页在前台 → 放行。</li>
     * </ul>
     * 只有「孩子玩着玩着溜进设置」才拦。
     */
    private void guardSensitiveSettings(String pkg, AccessibilityEvent event) {
        if (pkg == null || !isSensitive(pkg, event)) {
            return;
        }
        if (MainActivityGate.isInternalHop() || MainActivityGate.isParentUiReallyVisible()) {
            return;
        }
        Context ctx = getApplicationContext();
        if (ctx == null || !GuardState.blockSettingsWhenLocked(ctx)
                || !GuardState.isLockedNow(ctx)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastGuardAtMs < 2_000L) {
            return;                       // 节流，避免设置页反复回调刷屏
        }
        lastGuardAtMs = now;
        Log.w(TAG, "锁定态检测到系统设置页(" + pkg + ")，踢回桌面");
        Toast.makeText(ctx, "现在是锁定时间，不能改设置", Toast.LENGTH_SHORT).show();
        try {
            performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable t) {
            Log.w(TAG, "踢回桌面失败", t);
        }
    }

    /** 是否是需要拦截的敏感页面：系统设置，或应用商店/安全中心（卸载入口）。 */
    private static boolean isSensitive(String pkg, AccessibilityEvent event) {
        if (SETTINGS_PKG.equals(pkg)) {
            return true;
        }
        for (String m : MARKET_PKGS) {
            if (m.equals(pkg)) {
                return true;
            }
        }
        // 部分 ROM 卸载确认框是系统级弹窗，className 里带 Uninstall/Delete 字样时也算。
        CharSequence cls = event.getClassName();
        if (cls != null) {
            String c = cls.toString();
            if (c.contains("Uninstall") || c.contains("DeleteApplication")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onInterrupt() {
        // 不需要连续朗读，空实现。
    }

    private static volatile String lastForegroundPkg = "";
    /** 2.9.60：最近一次**包名变化**的时刻（用于判断 a11y 记录是否还新鲜）。 */
    private static volatile long lastForegroundAtMs = 0L;

    /**
     * 2.9.60：无障碍记录的包名是否还新鲜。
     *
     * <p>为什么需要：应用一直停在同一个界面时，TYPE_WINDOW_STATE_CHANGED
     * 不会重复回调，记录会一直停在"上一次切应用时的包名"。
     * 超过窗口期就不可信，必须回退到其它判据。
     */
    public static boolean foregroundFresh(long windowMs) {
        return lastForegroundAtMs > 0L
                && System.currentTimeMillis() - lastForegroundAtMs <= windowMs;
    }

    /** 最近一次感知到的前台包名（可能为空）。 */
    public static String lastForegroundPkg() {
        return lastForegroundPkg == null ? "" : lastForegroundPkg;
    }

    /** 无障碍服务当前是否已连接（即家长是否已授权）。 */
    public static boolean isReady() {
        return INSTANCE != null;
    }

    /**
     * 请求顶起一个页面。
     *
     * @param intent 目标 Activity 的 Intent（调用方负责加 FLAG_ACTIVITY_NEW_TASK）
     * @return true 表示已受理（服务在线并已发出）；false 表示服务未授权，调用方应走兜底
     */
    public static boolean requestLaunch(Intent intent) {
        if (intent == null) {
            return false;
        }
        QuizAccessibilityService s = INSTANCE;
        if (s == null) {
            pendingIntent = intent;      // 等服务连上后补发
            return false;
        }
        return s.launchNow(intent);
    }

    private boolean launchNow(Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            Log.i(TAG, "无障碍服务已顶起页面: " + intent.getComponent());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "无障碍顶起失败", t);
            return false;
        }
    }

    /**
     * 2.9.27：**把当前前台应用踢到后台（按 HOME）**。
     *
     * <p>这是解决「横屏全屏视频弹不出题」的根本手段，不再跟悬浮窗层级死磕：
     * 到点时先用无障碍执行系统级 HOME（GLOBAL_ACTION_HOME 是系统 API，
     * 不受后台启动限制、不受通知渠道降级影响），视频 App 被切到后台、画面停住；
     * 然后再启动答题页，此时没有全屏 Surface 抢焦点，答题页能稳定显示。
     *
     * <p>只有真在违规（到点需答题/休息）时才调用，平时不碰用户当前应用。
     */
    public static boolean goHome() {
        QuizAccessibilityService s = INSTANCE;
        if (s == null) {
            Log.w(TAG, "goHome：无障碍服务未连接");
            return false;
        }
        return s.doGoHome();
    }

    private boolean doGoHome() {
        try {
            boolean ok = performGlobalAction(GLOBAL_ACTION_HOME);
            Log.i(TAG, "无障碍执行 HOME=" + ok + "（把视频切后台）");
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "无障碍 HOME 失败", t);
            return false;
        }
    }

    /**
     * 2.9.27：一步到位——先 HOME 把视频踢后台，再启动答题页。
     * 延迟 300ms 让 HOME 动画走完，避免答题页被系统一起划走。
     */
    public static boolean interruptAndLaunch(final Intent intent) {
        if (intent == null) {
            return false;
        }
        boolean homed = goHome();
        final Intent target = intent;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            requestLaunch(target);
        }, homed ? 400L : 0L);
        return homed;
    }
}
