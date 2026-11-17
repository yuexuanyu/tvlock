package com.gathin.tvlock.guard;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Intent;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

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
                lastForegroundPkg = pkg.toString();
            }
        }
    }

    @Override
    public void onInterrupt() {
        // 不需要连续朗读，空实现。
    }

    private static volatile String lastForegroundPkg = "";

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
}
