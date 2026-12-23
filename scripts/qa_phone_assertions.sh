#!/usr/bin/env bash
# 知守·手机端静态断言（可在无真机时跑，作为提交前门禁）
# 用法：bash scripts/qa_phone_assertions.sh
set -u
cd "$(dirname "$0")/.."
G=PhoneGuard/app/src/main/java/com/gathin/tvlock/guard
PASS=0; FAIL=0
ok () { PASS=$((PASS+1)); printf '  ✓ %s\n' "$1"; }
no () { FAIL=$((FAIL+1)); printf '  ✗ %s\n' "$1"; }
chk () { if eval "$2" >/dev/null 2>&1; then ok "$1"; else no "$1"; fi; }

echo "── 1. 口令规则（与知识库 §三 唯一权威版一致）"
chk "PIN_FAIL_CAP = 1（试错 1 次即锁）"        "grep -q 'PIN_FAIL_CAP = 1' $G/GuardState.java"
chk "锁定时长 = max(1, 观看阈值) 分钟"         "grep -q 'Math.max(1, watchMinutes' $G/GuardState.java"
chk "答题轮次不清休息计时（休息功能不会被饿死）" "! awk '/public static void completeRound/,/^    }/' $G/GuardState.java | grep -q 'K_REST_MS'"
chk "进程重启用墙钟补记（跨重启不丢计时）"       "grep -q 'catchUpAfterRestart' $G/GuardService.java && grep -q 'last_tick_wall' $G/GuardState.java"
chk "熄屏 ≥5 分钟视作休息"                    "grep -q 'screenOffAt' $G/GuardService.java"
chk "门禁页有中性占位页（防白屏）"              "grep -q 'showGatePlaceholder' $G/MainActivity.java"
chk "Home 离开时收起口令卡（不残留悬浮窗）"     "grep -q 'onUserLeaveHint' $G/MainActivity.java"
chk "答错反馈在选项正下方且停留 1.6s"          "grep -q '1600' $G/QuizOverlay.java"
chk "口令 = 时+分之和倒序"                     "grep -q 'reverseSum' $G/GuardState.java"
chk "口令口径与电视端一致（50 → 05）"         "grep -q 'return new StringBuilder(s).reverse().toString();' shared/core-domain/src/main/java/com/gathin/tvlock/core/PinRules.java && grep -q 'PinRules.reverseSum' $G/GuardState.java"
chk "同时接受省略前导零的写法（05 或 5 都放行）" "grep -q 'String loose = relaxed(pin);' $G/GuardState.java"
chk "支持 1~2 位歧义等待（pinHasLonger）"      "grep -q 'pinHasLonger' $G/GuardState.java"
chk "口令基准可锚定（跨分钟不误判）"           "grep -q 'pinCandidates(long baseMs)' $G/GuardState.java"
chk "PinGate 打开时锚定时刻"                   "grep -q 'final long pinBase = GuardState.now()' $G/PinGate.java"
chk "使用可信时间 TrustedClock（改系统时间无效）" "grep -q 'TrustedClock' $G/GuardState.java"

echo "── 2. 红线：不泄露规则 / 不暴露试错预算"
chk "不出现「请家长按当前时间计算口令」"       "! grep -rq '按当前时间计算口令' $G/"
chk "不出现「还能试 N 次」文案（注释除外）"     "! grep -rq '\"还能试' $G/"
chk "不出现「锁 30 秒」文案（注释除外）"       "! grep -rq '\"锁 30 秒' $G/"
chk "失败提示只有「口令不对」"                 "grep -q '\"口令不对\"' $G/PinGate.java"

echo "── 3. 界面：卡片式、无系统弹窗标题、无取消按钮"
chk "PinGate 不再是裸 AlertDialog 标题栏"      "! grep -q 'setTitle(\"家长验证\")' $G/PinGate.java"
chk "已移除「取消」按钮（返回键退出即 finish）" "! grep -q 'cancel.setText(\"取消\")' $G/PinGate.java"
chk "返回键退出走 onCancel 回调而非白屏"       "grep -q 'setOnCancelListener' $G/PinGate.java"
# 2.3.3：取消口令不再 finish（那样会直接退回桌面），改成回到中性占位页
chk "口令卡取消/自愈回调正确绑定"              "grep -q 'showGatePlaceholder()' $G/MainActivity.java"
chk "按 Home 仅在未通过口令时退出"                "grep -q 'if (!entered)' $G/MainActivity.java"
chk "锁定态柔红配色（不用刺眼正红）"           "grep -q 'LOCK_BG = Color.parseColor(\"#FFF0F2\")' $G/PinGate.java"

echo "── 4. 计时与防冻结（「随便用、不限时长」的根因修复）"
chk "看门狗 30 秒+精确闹钟降级"              "grep -q 'WATCHDOG_INTERVAL_MS = 30L' $G/GuardService.java"
chk "冻结后按亮屏事件补记（screenOnMs）"       "grep -q 'public static long screenOnMs' $G/GameWatcher.java"
chk "补记封顶 15 分钟，防跨夜灌爆"             "grep -q 'MAX_CATCHUP_MS = 15L' $G/GuardService.java"
chk "被划掉最近任务后自愈重启"                 "grep -q 'onTaskRemoved' $G/GuardService.java"
chk "onDestroy 保留看门狗"                     "grep -q 'scheduleWatchdog();' $G/GuardService.java"
chk "前台是自家 App 时不弹题（家长改设置不被挡）" "grep -q 'selfInForeground' $G/GuardService.java"

echo "── 5. 权限与合规"
chk "Manifest 声明 PACKAGE_USAGE_STATS"        "grep -q 'PACKAGE_USAGE_STATS' PhoneGuard/app/src/main/AndroidManifest.xml"
chk "Manifest 声明 SYSTEM_ALERT_WINDOW"        "grep -q 'SYSTEM_ALERT_WINDOW' PhoneGuard/app/src/main/AndroidManifest.xml"
chk "前台服务类型 specialUse + 子类型说明"      "grep -q 'parental_screen_time_guard' PhoneGuard/app/src/main/AndroidManifest.xml"
chk "权限面板同时校验悬浮窗与使用情况访问"      "grep -q 'GameWatcher.hasPermission(this)' $G/MainActivity.java"

echo "── 6. 无明文服务器地址残留"
chk "GuardState 用 ServerAddr.get()"           "grep -q 'ServerAddr.get()' $G/GuardState.java"
chk "源码内无 ts.net 明文"                      "! grep -rq 'ts.net' $G/"

echo
printf '  合计：通过 %d 项，失败 %d 项\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ] || exit 1
