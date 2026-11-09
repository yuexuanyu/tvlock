#!/bin/bash
# 电视答题锁 · 回到答题锁桌面（双击运行）
#
# 与 scripts/回原厂桌面.command 成对使用：
#   回原厂桌面后，电视是普通电视（不弹题、不计时）。改完系统设置再双击本脚本，
#   把默认 HOME 指回答题锁、并重新停用原厂桌面 —— 闸门立刻恢复。
#
# 用法：双击。或 ./scripts/回答题锁桌面.command [电视IP]

cd "$(dirname "$0")/.." || exit 1

if [ -z "${TVLOCK_TEE:-}" ]; then
  export TVLOCK_TEE=1
  mkdir -p logs
  LOG="logs/home-lock-$(date +%Y%m%d-%H%M%S).log"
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
echo "${BOLD}  回到答题锁桌面${OFF}"
echo "${BOLD}===========================================${OFF}"
echo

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

# ---------- 0. 答题锁还在不在 ----------
echo "[0/3] 确认答题锁已安装"
if ! tv "pm list packages" | grep -qx "package:${PKG}"; then
  echo "${RED}      ✗ 电视上没有 ${PKG}，先跑 ./scripts/一键部署.command${OFF}"
  pause_exit 1
fi
echo "      ✓ ${PKG} 在"

# ---------- 1. 默认 HOME 指回答题锁 ----------
echo "[1/3] 把默认 HOME 指回答题锁"
tv "cmd package set-home-activity ${OUR_HOME}" | sed 's/^/      /'

# ---------- 2. 重新停用原厂桌面 ----------
echo "[2/3] 停用原厂桌面 ${STOCK_HOME}"
tv "pm disable-user --user 0 ${STOCK_HOME}" | sed 's/^/      /'

# ---------- 3. 拉起来 ----------
echo "[3/3] 拉起答题锁桌面"
tv "am start -a android.intent.action.MAIN -c android.intent.category.HOME -n ${OUR_HOME}" | sed 's/^/      /'
sleep 2

echo
echo "--- 现在的 HOME 是谁 ---"
NOW="$(tv "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")"
printf '%s\n' "${NOW}" | sed 's/^/      /'
echo "--- 原厂桌面状态 ---"
if tv "pm list packages -d" | grep -qx "package:${STOCK_HOME}"; then
  echo "      ✓ ${STOCK_HOME} 已停用"
else
  echo "${YELLOW}      ⚠ ${STOCK_HOME} 没停用成功，按 HOME 可能还会回原厂桌面${OFF}"
fi

echo
case "${NOW}" in
  *"${PKG}"*)
    echo "${GREEN}${BOLD}✓ 已回到答题锁桌面。${OFF}"
    echo "  闸门恢复：离开桌面即计时，到点弹题。"
    ;;
  *)
    echo "${RED}${BOLD}✗ 默认 HOME 不是答题锁。${OFF} 把上面的输出发我。"
    pause_exit 1
    ;;
esac

pause_exit 0
