#!/usr/bin/env bash
# g47 / 2.2.12 静态门禁：借鉴 StudyOnTV 的三项优化（错题复习 / 上键兜底 / 每日上限）。
# 只做静态断言——真机行为另见 docs/44。
set -u
J=KioskLauncher/app/src/main/java/com/gathin/tvhome
pass=0; fail=0
ok() { pass=$((pass+1)); printf '  ✓ %s\n' "$1"; }
ng() { fail=$((fail+1)); printf '  ✗ %s\n' "$1"; }
chk() { if eval "$2"; then ok "$1"; else ng "$1"; fi; }

echo "── 错题本（间隔重复）──"
chk "GateState 有 WRONG_CAP 上限" "grep -q 'WRONG_CAP = 60' $J/GateState.java"
chk "GateState.noteWrong 入池" "grep -q 'public void noteWrong(String id)' $J/GateState.java"
chk "GateState.clearWrong 出池" "grep -q 'public boolean clearWrong(String id)' $J/GateState.java"
chk "Questions 有 wrongReview 抽错题" "grep -q 'private static Q wrongReview' $J/Questions.java"
chk "pick() 里错题优先（本轮首题必复习）" "grep -q 'roundStart || RANDOM.nextInt(4) == 0' $J/Questions.java"
chk "答对出池 / 答错入池 都接了" "grep -q 'gate.clearWrong(current.id)' $J/QuizActivity.java && grep -q 'gate.noteWrong(current.id)' $J/QuizActivity.java"

echo "── 家长入口兜底（上键连按 5 次）──"
chk "QuizActivity 有 enterReleasePin()" "grep -q 'private void enterReleasePin()' $J/QuizActivity.java"
chk "上键 5 次进放行页" "grep -q 'KEYCODE_DPAD_UP' $J/QuizActivity.java && grep -q 'upTaps >= 5' $J/QuizActivity.java"
chk "菜单键仍走同一条入口（口径一致）" "awk '/KEYCODE_MENU/,/return true;/' $J/QuizActivity.java | grep -q enterReleasePin"

echo "── 每日上限 ──"
chk "GateState 有 dailyLimitMinutes 配置字段" "grep -q 'private int dailyLimitMinutes = 0' $J/GateState.java"
chk "readInt 解析 daily_limit_minutes" "grep -q 'readInt(cfg, \"daily_limit_minutes\"' $J/GateState.java"
chk "LanServer JSON 也认 daily_limit_minutes" "grep -q 'j.optInt(\"daily_limit_minutes\"' $J/GateState.java"
chk "dailyLimitDue() 判定" "grep -q 'public boolean dailyLimitDue()' $J/GateState.java"
chk "跨天清额度（rollDay）" "grep -q 'daily_grant_ms\", 0L' $J/GateState.java"
chk "GateService 日限优先于弹题" "awk '/dailyLimitDue/,/openQuiz/' $J/GateService.java | grep -q openDayOver"
chk "openDayOver 带 EXTRA_DAYOVER" "grep -q 'RestActivity.EXTRA_DAYOVER, true' $J/GateService.java"
chk "RestActivity 支持 dayover 文案" "grep -q '今天的时间用完了' $J/RestActivity.java"
chk "家长放行 = 加 30 分钟额度" "grep -q 'addDailyGrantMs(30L' $J/RestActivity.java"
chk "规则页有「每天最多看」旋钮" "grep -q 'daily_limit_minutes\", v' $J/ParentSettingsActivity.java"

echo
echo "通过 $pass 项，失败 $fail 项"
[ "$fail" -eq 0 ]
