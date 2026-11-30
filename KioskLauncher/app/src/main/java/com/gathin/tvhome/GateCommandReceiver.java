package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;

/**
 * GateCommandReceiver —— 闸门配置的写入口。
 *
 * 为什么用广播而不是配置文件：Android 11 之后 shell 连不上
 * /sdcard/Android/data/<包名>/files（实测 Permission denied），
 * 而这条通道以后就是"局域网控制端"落到电视内部的落点。
 *
 * g32 鉴权收紧：receiver 是 exported=true，旧版在"没设 PIN"时无条件放行，
 * 电视上任意 App 都能广播 reset_now 直接调 GateState.release() 解锁，或把
 * questions_per_round 写成 1。现在一律要求 token（管理端口令或家长固定口令）。
 * 首次部署时若没带 token，复位广播会被拒绝，但默认值就是 10 分钟 / 5 道，
 * 且全新安装本来就没有累计时长，不影响部署；需要复位已装设备时传 PIN=<固定口令>。
 */
public class GateCommandReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.ts.launcher.action.GATE_CONFIG";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (!ACTION.equals(intent.getAction())) {
            return;
        }
        SharedPreferences cfg = ctx.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE);
        String storedPin = readString(cfg, "pin", "");
        GateState gate = GateState.get(ctx);
        String adminToken = gate.adminToken();
        String token = readToken(intent);
        boolean ok = adminToken.equals(token)
                || (!storedPin.isEmpty() && storedPin.equals(token));
        // g35：这里**曾经**加过一条「也接受当天日期口令」，已撤销，不要再加回来。
        //
        // 为什么撤销：日期口令的值域是 0-9，一共只有 10 种；而本 receiver 在
        // AndroidManifest.xml:246-252 是 android:exported="true" 且**没有** android:permission，
        // 电视上任何 App 都能发这条广播（g32 就是为这个才改成一律要 token）。把日期口令
        // 也算成 token，等于开一道 10 次就能穷举完的闸门 —— 一条 am broadcast 循环就能把阈值
        // 改成 1 道、把累计清零，孩子那边完全无感。
        //
        // 现场那个真实需求（日期模式下 storedPin 为空、部署/售后拿不到能过 token 的东西，
        // 只能跳过复位，导致 accumulated 一路涨到 638 分钟、quiz_pending 永远为真）改用
        // 「家长设置 → 规则页 → 恢复默认阈值」按钮解决：能走到那一屏就说明已经过口令了，
        // 不需要任何 token，也不用给广播开口子。
        if (!ok) {
            android.util.Log.w("GateDiag", "GATE_CONFIG 被拒：token 不对");
            return;
        }
        SharedPreferences.Editor e = cfg.edit();
        putInt(e, intent, "watch_minutes", 1, 600);
        putInt(e, intent, "questions_per_round", GateState.MIN_QUESTIONS_PER_ROUND,
                GateState.MAX_QUESTIONS_PER_ROUND);
        putInt(e, intent, "pass_percent", 1, 100);
        putInt(e, intent, "rest_minutes", 0, 240);
        putInt(e, intent, "rest_every_minutes", 0, 600);
        putInt(e, intent, "extra_cap", 0, 10);
        putInt(e, intent, "learned_order", GateState.MIN_LEARNED_ORDER, GateState.MAX_LEARNED_ORDER);
        // 3.9.16：滚动窗口观看时长限制（最近 N 小时最多看 M 分钟）
        putInt(e, intent, "window_hours", 1, 24);
        putInt(e, intent, "window_minutes", 1, 1440);
        putString(e, intent, "grade");
        putString(e, intent, "term");
        putString(e, intent, "subjects");
        putString(e, intent, "pin");
        // g33：在线题库源地址（空 = 关闭联网，只用内置题库）
        putString(e, intent, "quiz_url");
        // 3.9.16：滚动窗口开关（"true"/"false"，readBoolean 认字符串）
        putString(e, intent, "window_limit_on");
        // 3.9.18：时段控制 + 节假日（adb 下发便于真机验证；schedule_slots 是 336 格串）
        putString(e, intent, "schedule_on");
        putInt(e, intent, "schedule_mode", 0, 1);
        putString(e, intent, "schedule_slots");
        putInt(e, intent, "schedule_wday_start", 0, 23);
        putInt(e, intent, "schedule_wday_end", 0, 23);
        putInt(e, intent, "schedule_wend_start", 0, 23);
        putInt(e, intent, "schedule_wend_end", 0, 23);
        putString(e, intent, "schedule_holiday_on");
        e.commit();
        // g32：改完立刻重读，不用等服务下一次 5 秒心跳（也不会把新值写脏）。
        GateState.get(ctx).refresh();
        if (intent.hasExtra("reset_now")) {
            // 修 g30 的复位失效：累计时长存在 GateState 的 "gate" prefs 里，
            // 原来写的是 "gate_cfg"，闸门根本读不到，ADB 复位等于没做。
            GateState.get(ctx).release();   // 清零累计值、清触发门闩、立刻落盘
        }
        // ===== g34：售后命令统一入口（同一个 cmd 分支）=====
        // 三条纪律：
        //   1. 位置必须在 token 校验之后（上面 ok==false 已 return）——否则等于给局域网里
        //      任何人一个「无限次试口令」「随便读配置」的口子。
        //   2. 位置必须在所有写操作之后——这样同一条广播里带了 reset_now / watch_minutes 时，
        //      report_cfg 回读的是**最终生效值**，而不是写之前的值。
        //   3. 只写一个 cmd 分支，不要拆成几处独立的 if：以后加命令只改这一处，
        //      不会出现「某条命令忘了鉴权」或「放错位置读不到最终值」。
        String cmd = readCmd(intent);
        if ("clear_qmastery".equals(cmd)) {
            // 3.9.19：清空题目级记忆与加练欠账（换年级/换学期时用，让题库重新全是新题）。
            GateState.get(ctx).clearLearningMemory();
            android.util.Log.i("GateDiag", "GATE_CONFIG clear_qmastery done");
        }
        if ("clear_pin_lock".equals(cmd)) {
            // 2.1.2：PIN_FAIL_CAP=1，家长口令**只错 1 次**就写 pin_lock_until，
            // 锁定 = watchMinutes 分钟（默认 10 分钟，不是写死的）；锁定期间
            // ParentSettingsActivity.confirmPin() 第一句就把按键吞掉 ——
            // 用户报的「我录入后也进不去」就是这个（还以为要输一串密码，连点几下第一次就锁死）。
            //   adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \
            //       --es cmd clear_pin_lock --es token <管理口令或家长固定口令>
            GateState.get(ctx).clearPinFails();
            android.util.Log.i("GateDiag", "PIN 锁已清除（clear_pin_lock）");
        } else if ("report_cfg".equals(cmd)) {
            // 把「真实生效的配置」打进日志。为什么需要它：release 包不是 debuggable，
            // `adb shell run-as com.ts.launcher cat shared_prefs/gate_cfg.xml` 会直接报
            // "Package ... is not debuggable"，现场拿不到生效值就只能猜。用户报的
            // 「要求答 5 题、答对一道就出去了」就是靠这条命令确诊的：
            // 设备上 questions_per_round 实际是 1（早期测试改过，而家长设置又打不开，改不回来）。
            //   adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \
            //       --es cmd report_cfg --es token <管理口令或家长固定口令>
            // 格式固定成单行 key=value（空格分隔），scripts/deploy.sh 的 [核] 步骤会
            // `grep -E "questions_per_round=[0-9]+"` 抠数字。只读，不写任何 prefs。
            GateState g = GateState.get(ctx);
            g.refresh();
            // GateState 没有 quizUrl() 这个 getter（只在 QuestionSync 和 LanServer 里直接读
            // gate_cfg 的 quiz_url），这里就地读一次，不为回读去新增 getter。
            String quizUrl = "";
            try {
                quizUrl = ctx.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE)
                        .getString("quiz_url", "");
            } catch (RuntimeException ignored) {
            }
            android.util.Log.i("GateDiag", "===== 生效配置 =====");
            android.util.Log.i("GateDiag", "  watch_minutes=" + g.watchMinutesValue()
                    + " questions_per_round=" + g.questionsPerRound()
                    + " pass_percent=" + g.passPercent()
                    + " rest_every_minutes=" + g.restEveryMinutes()
                    + " rest_minutes=" + g.restMinutes()
                    + " learned_order=" + g.learnedOrder()
                    + " extra_cap=" + g.extraCap());
            android.util.Log.i("GateDiag", "  pin_mode=" + g.pinModeName()
                    + " has_fixed_pin=" + g.hasFixedPin()
                    + " pin_locked=" + g.pinLocked()
                    + " pin_fails_left=" + g.pinFailsLeft());
            android.util.Log.i("GateDiag", "  today_minutes=" + g.todayMinutes()
                    + " boot_grace=" + g.inBootGrace()
                    + " overlay=" + overlayActive(ctx)
                    + " quiz_url=" + (quizUrl == null || quizUrl.isEmpty() ? "(关闭)" : quizUrl));
            android.util.Log.i("GateDiag", "===== 配置结束 =====");
        } else if ("clear_overlay".equals(cmd)) {
            // files/gate.json 是「覆盖层」：GateState.loadConfig() 读完 gate_cfg 之后还会读它，
            // 同名项被它盖掉（GateState:477 readOverlayFile）。所以设备上若留着这个文件，
            // 广播把 questions_per_round 写回 5 也**不会生效**，回读仍然是 1 ——
            // 现场会误判成「广播被拒」。这条命令就是给那种情况准备的。
            //   adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \
            //       --es cmd clear_overlay --es token <管理口令或家长固定口令>
            boolean removed = false;
            try {
                java.io.File f = new java.io.File(ctx.getFilesDir(), "gate.json");
                removed = f.isFile() && f.delete();
            } catch (RuntimeException ignored) {
            }
            GateState.get(ctx).refresh();
            android.util.Log.i("GateDiag", "覆盖层已清除（clear_overlay）removed=" + removed);
        } else if ("remote_set".equals(cmd)) {
            // 2.1.0：配置远程看护服务器。安装/售后人员在电脑上跑一次即可。
            //   adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \
            //       --es cmd remote_set --es token <管理口令> --es url https://tv.example.com
            String url = readStringExtra(intent, "url");
            String err = RemoteAgent.configure(ctx, url);
            android.util.Log.i("GateDiag", "REMOTE_SET ok=" + err.isEmpty()
                    + (err.isEmpty() ? "" : " reason=" + err) + " url=" + url);
        } else if ("remote_off".equals(cmd)) {
            RemoteAgent.disable(ctx);
            android.util.Log.i("GateDiag", "REMOTE_OFF ok=true");
        } else if ("remote_status".equals(cmd)) {
            // 回读远程通道状态，deploy.sh / smoke.sh 直接 grep
            android.util.Log.i("GateDiag", "REMOTE_STATUS server=" + RemoteAgent.serverUrl(ctx)
                    + " bind_code=" + RemoteAgent.bindCode(ctx)
                    + " last_ok_ms=" + RemoteAgent.lastOkMs(ctx)
                    + " last_err=" + RemoteAgent.lastError(ctx));
        } else if ("activate".equals(cmd)) {
            // 2.0.0：v2 激活码有 119 个字符，电视上那个 32 键小键盘输不了，所以给一条
            // 命令行入口。安装/售后人员在电脑上跑一次即可，家长侧不用碰。
            //   adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \
            //       --es cmd activate --es token <管理口令> --es code 'TV2.xxx'
            // 老码（16 位）也走这条，行为与在电视上输入完全一致。
            String code = readStringExtra(intent, "code");
            if (code.isEmpty()) {
                android.util.Log.w("GateDiag", "ACTIVATE 被拒：没带 code");
            } else {
                com.gathin.tvhome.license.LicenseManager.ActivateResult r =
                        com.gathin.tvhome.license.LicenseManager.get(ctx).activate(code);
                // 单行固定格式，deploy.sh / smoke.sh 直接 grep ACTIVATE
                android.util.Log.i("GateDiag", "ACTIVATE ok=" + r.ok + " reason=" + r.reason);
            }
        }
    }

    /** 按类型读字符串 extra，adb 把 --es 误写成 --ei 时不要让 receiver 崩掉。 */
    private static String readStringExtra(Intent intent, String key) {
        try {
            Bundle extras = intent.getExtras();
            Object v = extras == null ? null : extras.get(key);
            return v == null ? "" : String.valueOf(v).trim();
        } catch (RuntimeException unreadable) {
            return "";
        }
    }

    private static void putInt(SharedPreferences.Editor e, Intent i, String key, int lo, int hi) {
        if (!i.hasExtra(key)) {
            return;
        }
        try {
            int v = i.getIntExtra(key, -1);
            if (v >= lo && v <= hi) {
                e.putInt(key, v);
            }
        } catch (ClassCastException wrongType) {
            // adb 把 --ei 误写成 --es 时不要让 receiver 崩掉
            android.util.Log.w("GateDiag", "GATE_CONFIG " + key + " 类型不对，已忽略");
        }
    }

    private static void putString(SharedPreferences.Editor e, Intent i, String key) {
        String v = i.getStringExtra(key);
        if (v != null && !v.isEmpty()) {
            e.putString(key, v);
        }
    }

    /** token 若被写成 --ei（数字）也不能让 receiver 崩掉。 */
    private static String readToken(Intent intent) {
        try {
            Bundle extras = intent.getExtras();
            Object v = extras == null ? null : extras.get("token");
            return v == null ? "" : String.valueOf(v);
        } catch (RuntimeException unreadable) {
            return "";
        }
    }

    /** g34：cmd 同样按类型读，adb 把 --es 误写成 --ei 时不要让 receiver 崩掉。 */
    private static String readCmd(Intent intent) {
        try {
            Bundle extras = intent.getExtras();
            Object v = extras == null ? null : extras.get("cmd");
            return v == null ? "" : String.valueOf(v);
        } catch (RuntimeException unreadable) {
            return "";
        }
    }

    /**
     * 覆盖层 files/gate.json 是否存在（g34）。
     *
     * <p>为什么回读必须带上这一项：{@code GateState.loadConfig()} 读完 gate_cfg 之后还会
     * {@code readOverlayFile()}，同名项会被覆盖层盖掉。所以「prefs 写的是 5、回读却是 1」
     * 只有一个解释——覆盖层在起作用。不带这项，现场只能看到矛盾的数字，查不出原因。
     */
    private static boolean overlayActive(Context ctx) {
        try {
            return new java.io.File(ctx.getFilesDir(), "gate.json").isFile();
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /** 历史配置可能把 pin 写成数字，按类型读，避免 ClassCastException 打断广播。 */
    private static String readString(SharedPreferences p, String key, String fallback) {
        try {
            Object v = p.getAll().get(key);
            return v == null ? fallback : String.valueOf(v);
        } catch (RuntimeException unreadable) {
            return fallback;
        }
    }
}
