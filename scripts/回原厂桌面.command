#!/bin/bash
# 电视答题锁 · 临时回到原厂桌面（双击运行）
#
# 为什么需要它：
#   部署时我们把原厂桌面 com.mitv.tvhome 用 `pm disable-user` 停用了、并把自己设成默认 HOME。
#   普通 App 没有权限再把它启用回来（CHANGE_COMPONENT_ENABLED_STATE 是系统权限），
#   所以「回原厂桌面」这件事在电视上做不到，只能由电脑这边走 adb 完成。
#
# 它做什么（任何一步失败都不装死，会告诉你卡在哪）：
#   1. pm enable --user 0 com.mitv.tvhome      （把原厂桌面解冻）
#   2. cmd package set-home-activity <原厂>     （把默认 HOME 指回原厂）
#   3. am start -a MAIN -c HOME                （当场切过去）
#   4. am force-stop com.ts.launcher           （停掉答题锁进程，免得它把画面抢回去）
#   还原：改完再双击 scripts/回答题锁桌面.command
#
# 用法：双击。或 ./scripts/回原厂桌面.command [电视IP]

cd "$(dirname "$0")/.." || exit 1

if [ -z "${TVLOCK_TEE:-}" ]; then
  export TVLOCK_TEE=1
  mkdir -p logs
  LOG="logs/home-stock-$(date +%Y%m%d-%H%M%S).log"
  printf '%s\n' "${PWD}/${LOG}" > logs/latest-home.txt
  exec > >(tee -a "${LOG}") 2>&1
fi

BOLD=$'\033[1m'; RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; DIM=$'\033[2m'; OFF=$'\033[0m'
STOCK_HOME="${STOCK_HOME:-com.mitv.tvhome}"
PKG="com.ts.launcher"
OUR_HOME="${PKG}/com.gathin.tvhome.MainActivity"

pause_exit() {
  echo
  if [ -n "${LOG:-}" ]; then
    printf '%s本次日志：%s%s\n' "${DIM}" "${PWD}/${LOG}" "${OFF}"
  fi
  printf '%s按回车键关闭窗口…%s' "${DIM}" "${OFF}"
  read -r _ || true
  exit "${1:-0}"
}

clear
echo "${BOLD}===========================================${OFF}"
echo "${BOLD}  回到原厂桌面（临时）${OFF}"
echo "${BOLD}===========================================${OFF}"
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
[ -n "${ADB}" ] || { echo "${RED}没找到 adb${OFF}"; pause_exit 1; }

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
SERIAL="${TV%:5555}:5555"
echo "电视: ${TV}"

"${ADB}" start-server >/dev/null 2>&1 || true
CONN="$("${ADB}" connect "${SERIAL}" 2>&1)"
echo "connect: ${CONN}"
STATE="$("${ADB}" devices 2>/dev/null | awk -v s="${SERIAL}" '$1==s{print $2}')"
if [ "${STATE}" = "unauthorized" ]; then
  echo "${YELLOW}电视要求授权：请在电视屏幕上点「允许」，然后重跑本脚本。${OFF}"
  pause_exit 1
fi
if [ "${STATE}" != "device" ]; then
  echo "${RED}连不上（状态=${STATE}）。先跑 ./scripts/preflight.sh ${TV} 定位。${OFF}"
  pause_exit 1
fi
tv() { "${ADB}" -s "${SERIAL}" shell "$@" 2>/dev/null | tr -d '\r'; }
echo "${GREEN}✓ 已连接${OFF}"
echo

# ---------- 1. 解冻原厂桌面 ----------
echo "[1/3] 解冻原厂桌面 ${STOCK_HOME}"
if tv "pm list packages" | grep -qx "package:${STOCK_HOME}"; then
  tv "pm enable --user 0 ${STOCK_HOME}" | sed 's/^/      /'
else
  echo "${RED}      ✗ 这台电视上没有 ${STOCK_HOME}${OFF}"
  echo "      可能型号不同。先看当前 HOME 是谁："
  tv "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME" | sed 's/^/      /'
  pause_exit 1
fi

# ---------- 2. 摸清原厂桌面的 HOME 组件 ----------
echo "[2/3] 找原厂桌面的 HOME Activity"
STOCK_ACT=""
Q="$(tv "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME")"
STOCK_ACT="$(printf '%s\n' "${Q}" | grep "${STOCK_HOME}" | head -1 | awk '{print $NF}')"
if [ -n "${STOCK_ACT}" ]; then
  echo "      ${STOCK_ACT}"
else
  # 退回 dumpsys 里找一遍（有些固件的 query-activities 输出格式不一样）
  STOCK_ACT="$(tv "dumpsys package ${STOCK_HOME}" \
      | grep -oE "${STOCK_HOME}/[A-Za-z0-9_.\$]+" | head -1)"
  [ -n "${STOCK_ACT}" ] && echo "      （从 dumpsys 兜底取到）${STOCK_ACT}"
fi

if [ -n "${STOCK_ACT}" ]; then
  echo "      设为默认 HOME…"
  tv "cmd package set-home-activity ${STOCK_ACT}" | sed 's/^/      /'
else
  echo "${YELLOW}      ⚠ 没解析到 HOME 组件名，跳过「设为默认」，改为直接拉起原厂桌面${OFF}"
fi

# ---------- 3. 切过去 ----------
echo "[3/3] 切到原厂桌面"
if [ -n "${STOCK_ACT}" ]; then
  tv "am start -a android.intent.action.MAIN -c android.intent.category.HOME -n ${STOCK_ACT}" | sed 's/^/      /'
else
  tv "am start -a android.intent.action.MAIN -c android.intent.category.HOME" | sed 's/^/      /'
fi
sleep 1

# 关键一步：把答题锁进程停掉。
# 不停的话它还在跑心跳，一旦它认为"该出题了"就会 goHome() 把画面抢回答题锁 ——
# 家长正在改系统设置，屏幕突然自己跳走，看起来像"电视抽风"。
# force-stop 之后弹题、计时、拉回全停；回答题锁桌面.command 里 am start 会把它拉回来。
echo "        停掉答题锁进程（否则它可能把画面抢回去）"
tv "am force-stop ${PKG}" | sed 's/^/      /'
sleep 2

echo
echo "--- 现在的 HOME 是谁 ---"
NOW="$(tv "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")"
printf '%s\n' "${NOW}" | sed 's/^/      /'
case "${NOW}" in
  *"${STOCK_HOME}"*)
    echo
    echo "${GREEN}${BOLD}✓ 已回到原厂桌面。${OFF}"
    echo "  现在电视就是一台普通电视：能进系统设置、原厂应用都在。"
    echo "  答题锁进程已停：这段期间不计时、不弹题、也不会把画面抢回去。"
    echo "  ⚠ 改完请双击 ${BOLD}scripts/回答题锁桌面.command${OFF} 把闸门恢复。"
    ;;
  *"${PKG}"*)
    echo
    echo "${RED}${BOLD}✗ 默认 HOME 还是答题锁。${OFF}"
    echo "  原厂桌面可能没有可启动的 HOME Activity，或 set-home-activity 被系统拒了。"
    echo "  把上面 [2/3] 和 [3/3] 的输出发我，我按这台固件的实际情况改。"
    pause_exit 1
    ;;
  *)
    echo
    echo "${YELLOW}无法判断当前 HOME（输出格式不常见），请看电视屏幕是否已经是原厂桌面。${OFF}"
    ;;
esac

pause_exit 0
