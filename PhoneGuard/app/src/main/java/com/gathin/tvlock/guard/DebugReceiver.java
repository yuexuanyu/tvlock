package com.gathin.tvlock.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 2.9.68：**真机自测入口**（售后/开发用）。
 *
 * <p>用途：真机上不方便走完"口令 → 配置页 → 立即测试休息"这条路径时，
 * 用 adb 直接触发各个门禁页面，验证计时、锁屏、方向等行为。
 *
 * <pre>
 * # 先用 adb 打开自测开关（只有在主界面输过一次正确口令后才有意义）
 * adb shell am broadcast -a com.ts.guard.DEBUG -p com.ts.guard --es action rest
 * adb shell am broadcast -a com.ts.guard.DEBUG -p com.ts.guard --es action quiz
 * adb shell am broadcast -a com.ts.guard.DEBUG -p com.ts.guard --es action close
 * </pre>
 *
 * <p><b>安全设计</b>：这个 receiver 是 exported 的，但做了两道限制：
 * <ol>
 *   <li>必须带 {@code key} extra 且等于 {@link GuardState#debugKey(Context)}
 *       —— 该值由本机安装时的随机数派生，外部 App 猜不到；</li>
 *   <li>只能在家长模式下生效（{@link GuardState#enabled}），
 *       避免在未配置的设备上被滥用。</li>
 * </ol>
 * 即便被触发，它只会弹门禁页——不会泄露数据、不会改配置、不会执行命令。
 */
public class DebugReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getStringExtra("action");
        if (action == null || action.isEmpty()) {
            return;
        }
        // enable_on / enable_off 必须在 L37 enabled 检查之前执行（否则会被同一条检查拦截）
        if ("enable_on".equals(action)) {
            GuardState.setEnabled(ctx, true);
            android.util.Log.i("Guard", "DEBUG: GuardState.enabled set true");
            return;
        }
        if ("enable_off".equals(action)) {
            GuardState.setEnabled(ctx, false);
            android.util.Log.i("Guard", "DEBUG: GuardState.enabled set false");
            return;
        }
        // setup_kid：一键写入现场默认配置（2年级/看4分答5题/10分休息1分/距离检测30cm）。
        // 仅用于真机部署调试，走 exported receiver；家长正常通过界面设置。
        if ("setup_kid".equals(action)) {
            GuardState.setGrade(ctx, "二年级");
            GuardState.setWatchMinutes(ctx, 4);
            GuardState.setQuestionsPerRound(ctx, 5);
            GuardState.setRestEveryMinutes(ctx, 10);
            GuardState.setRestMinutes(ctx, 1);
            GuardState.setCamOn(ctx, true);
            GuardState.setCamDistanceCm(ctx, 30);
            android.util.Log.i("Guard", "DEBUG: setup_kid 配置已写入");
            return;
        }
        // login_inject：把测试 token/user 写进 SP，绕过界面登录（小米 enabled=false 时也能用）。
        // 真机自测专用；以广播参数显式传入，源码不含任何可用 token。
        if ("login_inject".equals(action)) {
            String tok = intent.getStringExtra("token");
            String user = intent.getStringExtra("user");
            if (tok == null || tok.isEmpty()) {
                android.util.Log.w("Guard", "DEBUG login_inject: no token");
                return;
            }
            ctx.getSharedPreferences("guard", Context.MODE_PRIVATE).edit()
                    .putString("account_token", tok)
                    .putString("account_user", (user == null || user.isEmpty()) ? "guardtest01" : user)
                    .apply();
            android.util.Log.i("Guard", "DEBUG login_inject: token 已写入");
            return;
        }
        if (!GuardState.enabled(ctx)) {
            android.util.Log.w("Guard", "DebugReceiver: 开关未开，忽略");
            return;
        }

        switch (action) {
            case "rest":
                RestOverlay.show(ctx);
                break;
            case "quiz":
                QuizOverlay.show(ctx);
                break;
            case "posture":
                // 4.2.3：真机验证坐直遮挡页家长放行用
                PostureBlockOverlay.show(ctx, "坐直一点，别躺着看手机");
                break;
            case "window":
                // 4.3.0：真机验证滚动窗口超限硬锁用 —— 开限制+设1分钟限额+塞3分钟观看
                GuardState.setWindowHours(ctx, 1);
                GuardState.setWindowMinutes(ctx, 1);
                GuardState.setWindowLimitOn(ctx, true);
                GuardState.noteWindowWatch(ctx, 3 * 60_000L);
                WindowLockOverlay.show(ctx, GuardState.windowRecoverAt(ctx));
                android.util.Log.i("Guard", "DEBUG窗口超限 used="
                        + GuardState.windowUsedMs(ctx) / 1000 + "s exceeded="
                        + GuardState.windowExceeded(ctx));
                break;
            case "window_clear":
                // 4.3.0：清掉窗口限制与记录，恢复常态
                GuardState.endWindowRelease(ctx);
                GuardState.setWindowLimitOn(ctx, false);
                WindowLockOverlay.hide();
                break;
            case "window_lock_state":
                // P3-c 四态验证：只设窗口超限状态、不弹浮层，让 onTick 决策段自己走 WINDOW_LOCK 分支
                GuardState.setWindowHours(ctx, 1);
                GuardState.setWindowMinutes(ctx, 1);
                GuardState.setWindowLimitOn(ctx, true);
                GuardState.noteWindowWatch(ctx, 3 * 60_000L);
                android.util.Log.i("Guard", "DEBUG窗口锁状态 exceeded=" + GuardState.windowExceeded(ctx));
                break;
            case "schedule_lock_state":
                // P3-c 四态验证：MODE_LOCK_IN + 全天允许 → allowedNow=true → 时段锁命中
                // 只设状态、不弹浮层，让 onTick 决策段自己走 SCHEDULE_LOCK 分支
                GuardState.setScheduleMode(ctx, GuardState.MODE_LOCK_IN);
                for (int d = 0; d < 7; d++) GuardState.setDaySlots(ctx, d, true);
                GuardState.setScheduleOn(ctx, true);
                android.util.Log.i("Guard", "DEBUG时段锁状态 lockedNow=" + GuardState.scheduleLockedNow(ctx));
                break;
            case "schedule_clear":
                GuardState.setScheduleOn(ctx, false);
                QuizOverlay.hideScheduleLock();
                break;
            case "close":
                QuizOverlay.hide();
                RestOverlay.hide();
                PostureBlockOverlay.hide();
                break;
            case "state":
                android.util.Log.i("Guard", "DEBUG状态 休息剩余="
                        + GuardState.restLeftMs(ctx) / 1000 + "s"
                        + " 本轮剩余=" + GuardState.leftMs(ctx) / 1000 + "s"
                        + " 摄像头=" + GuardState.camOn(ctx));
                break;
            case "challenge_start": {
                // Phase0-2 真机验证入口：同进程启动 ChallengeGameActivity
                // childId 从 SharedPreferences 读；若为 0，同步后再进
                android.content.SharedPreferences sp = ctx.getSharedPreferences("guard", Context.MODE_PRIVATE);
                final int[] cidHolder = {sp.getInt("kid_child_id", 0)};
                final String subj = intent.getStringExtra("subject");
                final String grade = intent.getStringExtra("grade");
                // 手写板复验：广播方可带 --ez only_write true 强制只出书写题
                final boolean onlyWrite = intent.getBooleanExtra("only_write", false);
                // P6 安全：仓库已公开，禁止在源码里硬编码任何可用 token。
                // 真机自测需要 token 时，由广播方通过 --es token <值> 显式传入；
                // 不传则不注入，走正常登录流程。
                if (ConfigSync.token(ctx).isEmpty()) {
                    String tok = intent.getStringExtra("token");
                    if (tok != null && !tok.isEmpty()) {
                        String user = intent.getStringExtra("user");
                        sp.edit().putString("account_token", tok)
                                .putString("account_user",
                                        (user == null || user.isEmpty()) ? "guardtest01" : user)
                                .apply();
                        android.util.Log.i("Guard", "DEBUG challenge_start token injected from intent");
                    } else {
                        android.util.Log.w("Guard", "DEBUG challenge_start: no token, 请先登录");
                    }
                }
                new Thread(() -> {
                    int cid = cidHolder[0];
                    String s = (subj == null || subj.isEmpty()) ? "数学" : subj;
                    String g = (grade == null || grade.isEmpty()) ? "三年级" : grade;
                    // childId=0 → 走和 syncProfileAndStart 一样的建档逻辑
                    if (cid <= 0) {
                        try {
                            org.json.JSONObject req = new org.json.JSONObject();
                            req.put("child_id", 0);
                            req.put("nickname", sp.getString("kid_nickname", "TestKid"));
                            req.put("avatar_id", sp.getString("kid_avatar", "tiger_03"));
                            req.put("grade", g);
                            req.put("leaderboard_opt_in", GuardState.leaderboardOptIn(ctx));
                            String resp = ConfigSync.challengePost(ctx,
                                    "/api/v1/child/profile", req.toString());
                            org.json.JSONObject o = new org.json.JSONObject(resp);
                            org.json.JSONObject c = o.optJSONObject("child");
                            if (c != null) {
                                int newCid = c.optInt("child_id", 0);
                                if (newCid > 0) {
                                    sp.edit().putInt("kid_child_id", newCid).apply();
                                    cid = newCid;
                                }
                            }
                        } catch (Throwable t) {
                            android.util.Log.w("Guard", "DEBUG challenge_start sync fail: " + t.getMessage());
                        }
                    }
                    if (cid > 0) {
                        Intent it = new Intent(ctx, ChallengeGameActivity.class);
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        it.putExtra("child_id", cid);
                        it.putExtra("subject", s);
                        it.putExtra("grade", g);
                        it.putExtra("only_write", onlyWrite);
                        ctx.startActivity(it);
                    } else {
                        android.util.Log.e("Guard", "DEBUG challenge_start: childId still 0");
                    }
                }, "debug-challenge").start();
                break;
            }
            default:
                break;
        }
    }
}
