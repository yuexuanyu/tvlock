#!/bin/bash
# 电视答题锁 · 现场诊断（双击运行）
#
# 为什么需要它：AI 的执行进程跑在受限沙箱里，出站到同网段电视会被拦，
# 没法自己连电视取日志；而电视挂墙上、不方便接 USB、ADB 每次重启还会自动关。
# 所以由人双击这个脚本，用**人的终端**去连电视，把诊断一次抓全，
# 结果同时写到 logs/diag-<时间>.log —— AI 直接读这个文件即可，不用人肉复制窗口。
#
# 用法：双击。或在终端里 ./scripts/诊断.command [电视IP]
#   想连带回读设备上真实生效的配置（阈值/覆盖层/今日累计），带口令跑：
#   ADMIN_TOKEN=<家长设置页显示的 6 位口令> ./scripts/诊断.command [电视IP]
#   （不带口令也能跑，只跳过第 7b 段回读，其余七段照旧）

cd "$(dirname "$0")/.." || exit 1

if [ -z "${TVLOCK_TEE:-}" ]; then
  export TVLOCK_TEE=1
  mkdir -p logs
  LOG="logs/diag-$(date +%Y%m%d-%H%M%S).log"
  printf '%s\n' "${PWD}/${LOG}" > logs/latest-diag.txt
  exec > >(tee -a "${LOG}") 2>&1
fi

BOLD=$'\033[1m'; RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; DIM=$'\033[2m'; OFF=$'\033[0m'

finish() {
  echo
  if [ -n "${LOG:-}" ]; then
    printf '%s诊断日志：%s%s\n' "${DIM}" "${PWD}/${LOG}" "${OFF}"
    printf '%s把这一行发我即可，我自己去读。%s\n' "${DIM}" "${OFF}"
  fi
  printf '%s按回车键关闭窗口…%s' "${DIM}" "${OFF}"
  read -r _ || true
  exit "${1:-0}"
}

clear
echo "${BOLD}=========================================${OFF}"
echo "${BOLD}  电视答题锁 · 现场诊断${OFF}"
echo "${BOLD}=========================================${OFF}"
echo

# ---------- 找 adb ----------
ADB=""
if command -v adb >/dev/null 2>&1; then
  ADB="$(command -v adb)"
else
  for d in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" \
           "${PWD}/toolchain/sdk" \
           "/Users/yxy/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk"; do
    if [ -n "${d}" ] && [ -x "${d}/platform-tools/adb" ]; then
      ADB="${d}/platform-tools/adb"
      break
    fi
  done
fi
[ -n "${ADB}" ] || { echo "${RED}没找到 adb${OFF}"; finish 1; }
echo "adb: ${ADB}"

# ---------- 找电视 ----------
TV="${1:-}"
if [ -z "${TV}" ]; then
  BROWSE="$( (dns-sd -B _airkan._tcp local 2>&1 & P=$!; sleep 4; kill ${P} 2>/dev/null) || true )"
  INST="$(printf '%s\n' "${BROWSE}" | awk '/ Add /{print $NF}' | head -1)"
  [ -z "${INST}" ] && INST="电视"
  LOOK="$( (dns-sd -L "${INST}" _airkan._tcp local 2>&1 & P=$!; sleep 5; kill ${P} 2>/dev/null) || true )"
  HOST="$(printf '%s\n' "${LOOK}" | sed -n 's/.*can be reached at \([^:]*\)\.local.*/\1/p' | head -1)"
  if [ -n "${HOST}" ]; then
    A="$( (dns-sd -G v4 "${HOST}.local" 2>&1 & P=$!; sleep 5; kill ${P} 2>/dev/null) || true )"
    TV="$(printf '%s\n' "${A}" | awk '/Add/{print $6}' | grep -Eo '([0-9]{1,3}\.){3}[0-9]{1,3}' | head -1)"
  fi
fi
if [ -z "${TV}" ]; then
  echo -n "没自动找到电视，请手动输入 IP（设置 → 关于 → 网络信息）："
  read -r TV
fi
echo "电视: ${TV}"
SERIAL="${TV%:5555}:5555"
echo

# ---------- 连上 ----------
"${ADB}" start-server >/dev/null 2>&1 || true
CONN="$("${ADB}" connect "${SERIAL}" 2>&1)"
echo "connect: ${CONN}"
STATE="$("${ADB}" devices 2>/dev/null | awk -v s="${SERIAL}" '$1==s{print $2}')"
echo "设备状态: ${STATE:-<未列出>}"
if [ "${STATE}" = "unauthorized" ]; then
  echo "${YELLOW}电视要求授权：请在电视屏幕上点「允许」，然后重跑本脚本。${OFF}"
  finish 1
fi
if [ "${STATE}" != "device" ]; then
  echo "${RED}连不上（状态=${STATE}）。先跑 ./scripts/preflight.sh ${TV} 定位。${OFF}"
  finish 1
fi
echo "${GREEN}✓ 已连接${OFF}"
echo

tv() { "${ADB}" -s "${SERIAL}" shell "$@"; }

sec() { echo; echo "${BOLD}──── $* ────${OFF}"; }

# ---------- 1. 设备与版本 ----------
sec "1. 设备与版本"
echo "ro.product.model  : $(tv getprop ro.product.model | tr -d '\r')"
echo "ro.build.version  : $(tv getprop ro.build.version.release | tr -d '\r') (SDK $(tv getprop ro.build.version.sdk | tr -d '\r'))"
echo "ro.adb.secure     : $(tv getprop ro.adb.secure | tr -d '\r')"
echo "本应用版本        : $(tv dumpsys package com.ts.launcher | grep -E 'versionName|versionCode' | head -2 | tr -d '\r' | tr '\n' ' ')"
echo "安装路径          : $(tv pm path com.ts.launcher | tr -d '\r')"
echo "原厂桌面状态      : $(tv pm list packages -d | tr -d '\r' | grep -E 'mitv.tvhome|tvhome' || echo '(未停用!)')"

# ---------- 2. 当前前台与页面栈 ----------
sec "2. 当前前台（用遥控器停在哪一屏，这里就显示哪一屏）"
tv "dumpsys window" 2>/dev/null | grep -E "mCurrentFocus|mFocusedApp" | head -4 | tr -d '\r'
echo "--- 栈顶 5 个 Activity ---"
tv "dumpsys activity activities" 2>/dev/null | grep -E "Hist #|ActivityRecord" | head -8 | tr -d '\r'

# ---------- 3. 关键授权 ----------
sec "3. 授权状态（缺一项功能就会残）"
for op in GET_USAGE_STATS SYSTEM_ALERT_WINDOW; do
  echo "appops ${op}: $(tv appops get com.ts.launcher "${op}" 2>&1 | tr -d '\r' | head -1)"
done
echo "无障碍服务: $(tv settings get secure enabled_accessibility_services | tr -d '\r')"
echo "无障碍开关: $(tv settings get secure accessibility_enabled | tr -d '\r')"
echo "通知监听  : $(tv settings get secure enabled_notification_listeners | tr -d '\r')"

# ---------- 4. 本应用自己的诊断（家长设置里的「写入日志」或崩溃栈都在这） ----------
sec "4. 应用日志 GateDiag / GateCrash（最近 300 行）"
tv "logcat -d -t 300 -s GateDiag:I GateCrash:E AndroidRuntime:E" 2>/dev/null | tr -d '\r' | tail -120

# ---------- 5. 崩溃记录 ----------
sec "5. 崩溃缓冲区（如果有，就是它）"
tv "logcat -d -b crash -t 200" 2>/dev/null | tr -d '\r' | tail -60

# ---------- 6. 主动试开「家长设置」，看它到底报什么 ----------
sec "6. 主动试开家长设置（关键一步）"
OPEN="$(tv am start -W -n com.ts.launcher/com.gathin.tvhome.ParentSettingsActivity 2>&1 | tr -d '\r')"
echo "${OPEN}"
sleep 2
echo "--- 试开之后的栈顶 ---"
tv "dumpsys activity activities" 2>/dev/null | grep -E "mResumedActivity|topResumedActivity|Hist #0" | head -4 | tr -d '\r'
echo "--- 试开之后 3 秒内的日志 ---"
tv "logcat -d -t 80 -s GateCrash:E AndroidRuntime:E ActivityManager:E" 2>/dev/null | tr -d '\r' | tail -40

# ---------- 7. 闸门状态 ----------
sec "7. 闸门与服务状态"
echo "GateService 是否在跑: $(tv dumpsys activity services com.ts.launcher 2>/dev/null | grep -c 'com.gathin.tvhome.GateService') 处引用"
echo "LanServer 8099 监听: $(tv netstat -an 2>/dev/null | grep -c ':8099')"

# ---------- 7b. 设备上真实生效的配置 ----------
# 为什么单开一段：release 包不是 debuggable，
#   adb shell run-as com.ts.launcher cat shared_prefs/gate_cfg.xml
# 只会报 "Package com.ts.launcher is not debuggable"，现场根本拿不到"生效值"。
# 而「要求答 5 道，答对一道就出去了」这类事故，光读代码永远是对的 ——
# 必须看设备上真正生效的那个数字。g34 起 GateCommandReceiver 支持 report_cfg，
# 把生效配置打进 GateDiag，这里抠出来。
#
# 三个坑（deploy.sh 那边踩过，搬过来免得重犯）：
#   1. report_cfg 打的是多行：questions_per_round 在配置行、overlay 在状态行。
#      只抓一次取一个变量，overlay 永远匹配不到。
#   2. 这里**故意不 logcat -c**（第 4 段刚打完历史日志，现场可能还要人工翻缓冲区），
#      改用「广播前后计数比对」判断这一行是不是本次广播产生的。
#      拿不到新行就如实说"未取证"，绝不把上一轮留下的旧行当本次结果 ——
#      "没证据却报 ✓" 是这类脚本最容易犯的病，比没有这段更糟。
#   3. bash 3.2（macOS 自带）：不用数组、不用 ${A[@]}，一律标量。
echo
echo "--- 生效配置（设备实测值，不是文档默认值） ---"
ADMIN="${ADMIN_TOKEN:-${PIN:-}}"
if [ -z "${ADMIN}" ]; then
  echo "  · 未提供管理口令，跳过回读（release 包不是 debuggable，run-as 读不到 prefs）"
  DM="$(date +%m%d)"; SUM=0; i=0
  while [ "${i}" -lt "${#DM}" ]; do SUM=$((SUM + ${DM:$i:1})); i=$((i + 1)); done
  echo "    要回读：ADMIN_TOKEN=<6位口令> ./scripts/诊断.command ${TV}"
  echo "    口令只有一个来源：电视「家长设置」→ 过口令屏 →「规则页」→「手机管理地址」里 ?t= 后面那 6 位。"
  echo "    ⚠ 口令屏上那个当天日期口令（今天 $(date +%-m) 月 $(date +%-d) 日 = $((SUM % 10))）只能用来进家长设置，"
  echo "      不是部署/回读口令：它是一位数，接收端要 6 位，填了必被拒「GATE_CONFIG 被拒：token 不对」。"
else
  snap_gate() { tv "logcat -d -t 400 -s GateDiag" 2>/dev/null | tr -d '\r'; }
  D0="$(snap_gate)"
  BROADCAST_OUT="$(tv am broadcast -a com.ts.launcher.action.GATE_CONFIG \
      -n com.ts.launcher/com.gathin.tvhome.GateCommandReceiver \
      --es cmd report_cfg --es token "${ADMIN}" 2>&1 | tr -d '\r')"
  sleep 1
  D1="$(snap_gate)"
  CFG_BEFORE="$(printf '%s\n' "${D0}" | grep -cE 'questions_per_round=[0-9]+' || true)"
  CFG_AFTER="$(printf '%s\n' "${D1}" | grep -cE 'questions_per_round=[0-9]+' || true)"
  REJ_AFTER="$(printf '%s\n' "${D1}" | grep -cE 'GATE_CONFIG 被拒' || true)"
  REJ_BEFORE="$(printf '%s\n' "${D0}" | grep -cE 'GATE_CONFIG 被拒' || true)"
  CFG_LINE="$(printf '%s\n' "${D1}" | grep -E 'questions_per_round=[0-9]+' | tail -1 || true)"
  OVL_LINE="$(printf '%s\n' "${D1}" | grep -E 'overlay=(true|false)' | tail -1 || true)"
  QPR="$(printf '%s' "${CFG_LINE}" | grep -oE 'questions_per_round=[0-9]+' | head -1 | cut -d= -f2 || true)"
  if [ "${CFG_AFTER:-0}" -gt "${CFG_BEFORE:-0}" ] && [ -n "${CFG_LINE}" ]; then
    # 三行全打：现场核对时 overlay / pin_locked 和阈值一样重要。
    # 必须**逐行各取 tail -1**：缓冲里可能留着上一次部署的三行，
    # `grep -E 'a=|b=|c=' | tail -3` 会取到混着新旧的三行（实测出现过
    # today/watch/today 这种顺序，人看了会以为配置在乱跳）。
    for k in watch_minutes= pin_mode= today_minutes=; do
      ONE="$(printf '%s\n' "${D1}" | grep -E "(^| )${k}" | tail -1 || true)"
      [ -n "${ONE}" ] && echo "    ${ONE}"
    done
    echo "  ── 判读 ──"
    if [ -n "${QPR}" ] && [ "${QPR}" -lt 2 ] 2>/dev/null; then
      echo "  ⚠ 生效的「要答对几道题」= ${QPR} —— 这就是「答对一道就出去」的直接原因。"
      if printf '%s' "${OVL_LINE}" | grep -qE 'overlay=true'; then
        echo "    回读显示 overlay=true：设备上有 files/gate.json 覆盖层，"
        echo "    GateState.loadConfig() 读完 prefs 还会读它、同名项被盖掉，写 prefs 写多少次都没用。"
        echo "    本脚本只诊断不改：清覆盖层用 ./scripts/deploy.sh ${TV}（会自动清并二次回读）。"
      else
        echo "    无覆盖层：prefs 里就是 ${QPR}，进「家长设置 → 要答对几道题」手动调到 5，"
        echo "    或带口令跑 ./scripts/deploy.sh ${TV} 让它写回并回读确认。"
      fi
    else
      echo "  ✓ 出题阈值正常（questions_per_round=${QPR:-?}）"
    fi
    if printf '%s' "${OVL_LINE}" | grep -qE 'overlay=true'; then
      echo "  ⚠ overlay=true（存在 files/gate.json 覆盖层，会盖掉上面部分数字）"
    else
      echo "  ✓ 无覆盖层（overlay=false）"
    fi
    # 累计观看光看代码看不出来，这里直接取闸门自己报的今日累计
    TM="$(printf '%s\n' "${D1}" | grep -oE 'today_minutes=[0-9]+' | tail -1 | cut -d= -f2 || true)"
    echo "  今日已累计观看: ${TM:-?} 分钟"
  else
    echo "  · 未取证：广播已发，但日志里没有本次产生的配置行 —— 不能据此断言任何值。"
    if [ "${REJ_AFTER:-0}" -gt "${REJ_BEFORE:-0}" ]; then
      echo "    成因明确：接收端打了「GATE_CONFIG 被拒：token 不对」—— 口令不对，回读没执行。"
      echo "    口令看「家长设置 → 手机管理地址」里 ?t= 后面那 6 位。"
    else
      echo "    没有「被拒」日志，多半是设备上还跑着 g33 或更早的包（那些版本没有 report_cfg），"
      echo "    或广播没投递到。am broadcast 输出：$(printf '%s' "${BROADCAST_OUT:-<空>}" | tr '\n' ' ')"
    fi
  fi
fi

echo
echo "${BOLD}===== 采集完成 =====${OFF}"
echo "把上面「诊断日志」那一行路径发我即可。"
finish 0
