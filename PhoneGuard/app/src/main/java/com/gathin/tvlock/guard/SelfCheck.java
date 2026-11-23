package com.gathin.tvlock.guard;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/**
 * 自检页的数据部分（2.3.2）。
 *
 * <p>为什么需要它：家长最常见的投诉是「从来不提醒」。真正的原因可能有三四种——
 * 悬浮窗权限被系统回收、通知权限没给、免打扰还开着、服务被 ROM 杀掉没起来。
 * 以前只能连电脑看 logcat 才知道，现在家长打开 App 就能看到每一项是绿是红，
 * 并且每一项都能点一下直接跳到对应的系统设置。
 *
 * <p>这里刻意只做「判定 + 文案」，不碰 UI：判定逻辑要能被单元测试和静态门禁盯住。
 */
final class SelfCheck {

    private SelfCheck() {
    }

    /** 一项检查结果。 */
    static final class Item {
        final String name;
        final boolean ok;
        /** 红的时候该做什么；绿的时候是状态说明。 */
        final String detail;
        /** 需要跳转的系统设置；null 表示不需要跳转。 */
        final String action;

        Item(String name, boolean ok, String detail, String action) {
            this.name = name;
            this.ok = ok;
            this.detail = detail;
            this.action = action;
        }
    }

    static final String A_OVERLAY = "overlay";
    static final String A_NOTIFY = "notify";
    static final String A_USAGE = "usage";
    static final String A_BATTERY = "battery";
    static final String A_TV = "tv";

    /** 跑全部检查。顺序按「最容易出问题、影响最大」排。 */
    static List<Item> run(Activity act) {
        List<Item> out = new ArrayList<>();

        // 1 开关
        boolean enabled = GuardState.enabled(act);
        out.add(new Item("知守守护开关", enabled,
                enabled ? "已开启" : "关着，什么都不管。上面点「开启知守守护」", null));

        // 2 隐私同意
        boolean consent = !ConsentSync.needsConsent(act);
        out.add(new Item("隐私说明同意", consent,
                consent ? "已同意，可以开始计时" : "没同意就不计时、不弹题（合规要求）", null));

        // 3 悬浮窗：弹不出答题页的头号原因
        boolean overlay = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(act);
        out.add(new Item("悬浮窗权限", overlay,
                overlay ? "已允许，能弹答题页"
                        : "未允许 → 答题页弹不出来，只剩一条通知（很多人因此以为没提醒）",
                A_OVERLAY));

        // 4 通知权限：安卓 13+ 默认要申请，不给则连兜底通知都看不到
        boolean notify = true;
        if (Build.VERSION.SDK_INT >= 33) {
            notify = act.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        out.add(new Item("通知权限", notify,
                notify ? "已允许（常驻通知显示剩余时长）"
                        : "未允许 → 看不到剩余时长，答题页弹失败时也没有兜底提示",
                A_NOTIFY));

        // 5 使用情况访问：判断前台应用/游戏要用
        boolean usage = GameWatcher.hasPermission(act);
        out.add(new Item("使用情况访问", usage,
                usage ? "已允许，能识别前台应用与游戏"
                        : "未允许 → 识别不了游戏、免修不了网课（计时仍按亮屏走）",
                A_USAGE));

        // 6 服务心跳：最直接地证明「服务活着」
        long ago = GuardState.heartbeatAgoMs(act);
        boolean alive = ago >= 0L && ago < 3L * 60_000L;
        String aliveDetail;
        if (ago < 0L) {
            aliveDetail = "服务从没跑起来过。点下面的按钮打开开关（或重启手机）";
        } else if (ago < 90_000L) {
            aliveDetail = "运行中，最近一次心跳 " + (ago / 1000L) + " 秒前";
        } else if (ago < 3600_000L) {
            aliveDetail = "上次心跳在 " + (ago / 60_000L) + " 分钟前 → 服务被杀了，"
                    + "请把本应用加入「自启动」与「省电策略：无限制」";
        } else {
            aliveDetail = "上次心跳在 " + (ago / 3600_000L) + " 小时前 → 服务早就被杀了";
        }
        out.add(new Item("服务运行", alive, aliveDetail, A_BATTERY));

        // 7 后台限制（MIUI 专属入口；其他 ROM 会落到「应用信息」页）
        out.add(new Item("省电/自启动设置", alive,
                "小米：设置 → 应用 → 知守 → 省电策略「无限制」+ 允许自启动；"
                        + "其他品牌找「电池优化」里把我们设成不受限", A_BATTERY));

        // 8 免打扰
        boolean paused = GuardState.paused(act);
        out.add(new Item("免打扰", !paused,
                paused ? "开着，还剩 " + GuardState.pausedLeftMinutes(act)
                        + " 分钟（这段时间不弹题、不计时）"
                        : "没开", null));

        // 9 计时推进
        long usedMin = GuardState.usedMs(act) / 60_000L;
        long leftSec = GuardState.leftMs(act) / 1000L;
        out.add(new Item("计时", usedMin > 0 || leftSec > 0,
                "今天已用 " + usedMin + " 分钟；这一轮还剩 " + leftSec + " 秒就弹题", null));

        // 10 最近一次弹页失败的原因（有记录才显示）
        String fail = GuardState.quizFailReason(act);
        if (fail != null && !fail.isEmpty()) {
            out.add(new Item("上次弹页失败", false, fail, A_OVERLAY));
        }

        // 11 题库
        int bank = QuestionBank.poolSize();
        out.add(new Item("题库", bank > 0, "可用题目 " + bank + " 道"
                + (QuestionBank.usingRemote() ? "（云端）" : "（内置）"), null));

        return out;
    }

    /** 把一项检查跳转到对应的系统设置页。 */
    static void open(Activity act, String action) {
        if (action == null) {
            return;
        }
        try {
            switch (action) {
                case A_OVERLAY:
                    act.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + act.getPackageName())));
                    break;
                case A_NOTIFY:
                    if (Build.VERSION.SDK_INT >= 26) {
                        act.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, act.getPackageName()));
                    } else {
                        openAppInfo(act);
                    }
                    break;
                case A_USAGE:
                    act.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                    break;
                case A_BATTERY:
                    // 国产 ROM 的「应用详情」页就是自启动/省电策略的入口
                    openAppInfo(act);
                    break;
                default:
                    break;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void openAppInfo(Context ctx) {
        ctx.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + ctx.getPackageName())));
    }

    /** 给常驻通知用的一句话总结：哪几项是红的。 */
    static String shortSummary(Activity act) {
        StringBuilder sb = new StringBuilder();
        for (Item it : run(act)) {
            if (!it.ok) {
                if (sb.length() > 0) {
                    sb.append("、");
                }
                sb.append(it.name);
            }
        }
        return sb.toString();
    }
}
