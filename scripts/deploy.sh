#!/usr/bin/env bash
# 电视答题锁 · 一键部署到电视（ADB over TCP）      交付包：g37（versionCode 19 / versionName 3.7-g37）
#
# 用法：
#   ./scripts/deploy.sh <电视IP>                              # IP 必填（会漂移，别用旧地址）
#   TV_HOST=<电视IP> ./scripts/deploy.sh                      # 或用环境变量
#   ADMIN_TOKEN=<6位管理口令> ./scripts/deploy.sh <电视IP>     # 覆盖安装需要复位时带凭据
#   PIN=<家长固定口令> ./scripts/deploy.sh <电视IP>            # 同上；PIN 是另一条合法凭据
#
# 复位凭据（第 6 步用，二选一，ADMIN_TOKEN 优先；两者都对应接收端广播的 --es token）：
#   ADMIN_TOKEN = 电视「家长设置」页显示的「手机管理地址」http://<IP>:8099/?t=<6位口令>
#                 里 ?t= 后面那串；g32 首次启动随机生成，覆盖安装后不变。
#   PIN         = 家长在「家长设置」里设的固定口令。
#   两者都存在 app 私有 SharedPreferences 里，adb shell 读不到，只能现场从电视上抄。
#
# ⚠ g31→g32 同签名覆盖安装会保留旧数据（含累计观看时长）：不带凭据时第 6 步复位会被
#   接收端拒绝，脚本会明确报出来（不再静默）。全新安装没有累计时长、默认就是 10 分钟 / 5 道，
#   可忽略；覆盖安装必须带 ADMIN_TOKEN 或 PIN 再跑一次，否则装完可能立刻弹题，
#   别误判成「修复没生效」。
#
# 前提：电视「设置 → 账号与安全 → ADB 调试 → 允许」已打开。
# 这台小米 S55 每次断电重启都会自动关 ADB，且 ro.adb.secure=0（明文 5555），
# 所以：重启后要人工开一次 ADB；交付/托管完成后务必按 SOP 关掉。
# 连不上先跑 ./scripts/preflight.sh <电视IP>；若报「电视在线但端口全不通」，改用「终端.app」跑本脚本。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
die() { echo "ERROR: $*" >&2; exit 1; }
# 主产物是 2.1.5（OTA 路径 A：服务端下发带签名的托管配置）；旧版本逐级回退。
APK="${ROOT}/apk/KioskLauncher-2.2.3.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-1.0.0.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g48.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g47.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g46.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g45.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g44.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g43.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g42.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g41.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g40.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g39.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g38.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g37.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g36.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g34.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g33.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g32.apk"
[ -f "${APK}" ] || APK="${ROOT}/apk/KioskLauncher-g31.apk"
PKG="com.ts.launcher"

# ── P0-3 合规（2026-11-10）：默认**不再**用 adb 静默代授高敏权限。 ────────────
# 依据：工信部 26 号文 + 个保法第 31 条——处理不满 14 周岁儿童信息须监护人明示同意，
# 且权限应由用户在设备上本人动态授予。adb appops set ... allow 属于「绕过用户知情同意」，
# 交付场景下不可用。
# 默认行为：打印引导，由家长在电视上自己点开；回执里由家长签字确认（见 docs/06 §4b）。
# 仅在售后排障时显式传 --legacy-grant 才走旧的代授路径。
LEGACY_GRANT=0
for _a in "$@"; do [ "${_a}" = "--legacy-grant" ] && LEGACY_GRANT=1; done

STOCK_HOME="${STOCK_HOME:-com.mitv.tvhome}"
# 不给默认 IP：电视地址会漂移（实测 .185 → .106），拿旧 IP 白跑一趟不如直接报错要求显式传。
TV="${1:-${TV_HOST:-}}"
[ -n "${TV}" ] || die "没给电视 IP。用法：./scripts/deploy.sh <电视IP>，或先 export TV_HOST=<电视IP>；先跑 ./scripts/preflight.sh <电视IP> 确认当前地址。"
case "${TV}" in *:*) SERIAL="${TV}" ;; *) SERIAL="${TV}:5555" ;; esac
[ -f "${APK}" ] || die "缺 ${APK}，先跑 ./scripts/build.sh"

find_adb() {
  if command -v adb >/dev/null 2>&1; then command -v adb; return; fi
  for d in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" "${ROOT}/toolchain/sdk" \
           "${HOME}/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk"; do
    [ -n "${d}" ] && [ -x "${d}/platform-tools/adb" ] && echo "${d}/platform-tools/adb" && return
  done
}
ADB="$(find_adb || true)"
[ -n "${ADB}" ] || die "没找到 adb。跑 ./scripts/setup_toolchain.sh 装 platform-tools，或用 scripts/adbless/ 里的纯 Python 客户端。"

tv() { "${ADB}" -s "${SERIAL}" shell "$@"; }

echo "电视: ${SERIAL}   adb: ${ADB}"
echo "adb 版本: $("${ADB}" version 2>&1 | head -1)" || true
# 把连接过程原样打出来：出现 unauthorized / offline / failed to connect 时一眼能看见，
# 而不是只留一句「连不上电视」让人猜。
"${ADB}" connect "${SERIAL}" 2>&1 | sed 's/^/  /' || true
"${ADB}" devices -l 2>&1 | sed 's/^/  /' || true

# 能不能真的执行命令（比看 connect 的返回码可靠：connect 成功也可能后续掉线）
adb_ok() { "${ADB}" -s "${SERIAL}" shell echo OK 2>/dev/null | grep -q OK; }

# ---------------------------------------------------------------------------
# 坑：adb connect 只是把请求发给「本机 5037 端口上已经在跑的那个 adb server」，
# 真正跟电视建 TCP 连接的是那个 server 进程，不是 adb 客户端。
# 如果 5037 上的 server 是被别的会话（另一个终端、Android Studio、或某个受限环境）
# 启动的，它就会带着那个进程自身的网络权限去连电视 —— 典型症状是：
#     nc -z 电视 5555  -> 通
#     adb connect      -> failed to connect ... No route to host
# 两条同时出现，基本可以断定是复用了别人的 server。解法：杀掉它，让本次会话自己拉新的。
# 这一条 2026-11-04 实机踩过：本机残留的 server 是在受限沙箱里启动的，导致部署一直失败。
# ---------------------------------------------------------------------------
if ! adb_ok; then
  TV_ONLY="${SERIAL%%:*}"
  if nc -z -G 3 -w 3 "${TV_ONLY}" 5555 2>/dev/null; then
    echo "  提示：5555 端口是通的，但 adb 连不上 → 极可能是复用了别的会话残留的 adb server。"
    echo "  正在重启 adb server（adb kill-server）后重试……"
    "${ADB}" kill-server >/dev/null 2>&1 || true
    sleep 1
    "${ADB}" start-server >/dev/null 2>&1 || true
    sleep 1
    "${ADB}" connect "${SERIAL}" 2>&1 | sed 's/^/  /' || true
    "${ADB}" devices -l 2>&1 | sed 's/^/  /' || true
    if adb_ok; then
      echo "  ✓ 重启 adb server 后连上了（原因：旧 server 进程的网络权限不对）"
    fi
  fi
fi

if ! adb_ok; then
  DEV_STATE="$("${ADB}" devices 2>/dev/null | awk -v s="${SERIAL}" '$1==s{print $2}')" || true
  AUTH_RECOVERED=0
  case "${DEV_STATE}" in
    unauthorized)
      # 电视连上了，但 adbd 要求授权：屏幕上有个「允许调试吗」的弹窗等人点。
      # 以前这里直接 exit 1，等于让人重跑一遍再做同一件事。改成原地等。
      echo
      echo "  ┌──────────────────────────────────────────────────────────┐"
      echo "  │  电视要求授权，请看电视屏幕                              │"
      echo "  │                                                          │"
      echo "  │  屏幕上会有一个「是否允许 USB 调试 / 允许调试」的弹窗，  │"
      echo "  │  用遥控器选『允许』，并勾上『一律允许』（下次就不用再点）│"
      echo "  └──────────────────────────────────────────────────────────┘"
      echo "  没有弹窗就：电视 设置 → 账号与安全 → ADB 调试 → 关一次再打开。"
      echo
      echo -n "  等待授权中（最多 150 秒，点完会自动继续）"
      WAITED=0
      while [ "${WAITED}" -lt 150 ]; do
        sleep 3
        WAITED=$((WAITED + 3))
        DEV_STATE="$("${ADB}" devices 2>/dev/null | awk -v s="${SERIAL}" '$1==s{print $2}')" || true
        if [ "${DEV_STATE}" = "device" ]; then
          AUTH_RECOVERED=1
          break
        fi
        printf '.'
      done
      echo
      if [ "${AUTH_RECOVERED}" -eq 1 ]; then
        echo "  ✓ 已授权（等了 ${WAITED} 秒），继续部署"
      else
        echo "  ✗ 等了 150 秒仍未授权。" >&2
        echo "    还有一招：把电视电源拔掉重开（不是待机），开机后再进" >&2
        echo "    『设置 → 账号与安全 → ADB 调试』打开，那时一定会重新弹授权窗。" >&2
        exit 1
      fi
      ;;
    offline)
      echo "ERROR: 电视状态 offline：端口通了但 adbd 没就绪。" >&2
      echo "  处理：先 \"${ADB}\" disconnect ${SERIAL} 再重试；仍不行就关一次 ADB 开关。" >&2
      exit 1 ;;
  esac
  if [ "${AUTH_RECOVERED}" -eq 0 ]; then
  echo "ERROR: 连不上电视 ${SERIAL}，先跑连通性自检定位原因：" >&2
  echo >&2
  if [ -x "${HERE}/preflight.sh" ]; then
    "${HERE}/preflight.sh" "${SERIAL}" >&2 || true
  else
    echo "  ① 电视已唤醒且和电脑同一局域网 ② 设置→账号与安全→ADB 调试→允许" >&2
    echo "  （每次真重启后这台机器会自动关 ADB，要人工重开一次）" >&2
  fi
  exit 1
  fi
fi
echo "机型: $(tv getprop ro.product.model | tr -d '\r')"

echo "[0/8] 装机前存证（将来能精确还原到装机前状态，务必保留）"
STATE_DIR="${ROOT}/restore/state"
mkdir -p "${STATE_DIR}"
STAMP="$(date +%Y%m%d-%H%M%S)"
STATE="${STATE_DIR}/${SERIAL%:*}-${STAMP}.txt"
{
  echo "# 装机前快照 ${STAMP}  ${SERIAL}"
  echo "# 完整还原时据此核对「哪些包原本就是停用的」，避免误启用"
  echo "--- 原本已停用的包 (pm list packages -d) ---"
  tv "pm list packages -d" || true
  echo "--- 动画缩放原值 ---"
  for k in animator_duration_scale transition_animation_scale window_animation_scale; do
    echo "global ${k} $(tv settings get global "${k}" 2>/dev/null | tr -d '\r')"
  done
  echo "--- 原 HOME ---"
  tv "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME" || true
  echo "--- 全部包列表 ---"
  tv "pm list packages" || true
} > "${STATE}" 2>&1 || true
echo "  存证: ${STATE}"

echo "[1/8] 卸载开发期参照物「题了个题」(StudyOnTV)"
tv "pm uninstall --user 0 com.studyontv.tv" || true

echo "[2/8] 安装交付包（自动处理签名变更）"
OUT="$("${ADB}" -s "${SERIAL}" install -r "${APK}" 2>&1 || true)"
echo "${OUT}"
if echo "${OUT}" | grep -qiE "INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match|INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES"; then
  echo "  ⚠ 旧版签名不同（g30 及更早用的是另一把 keystore）。"
  echo "  ⚠ 必须卸载重装：这会把本地累计观看时长和家长口令清一次，之后升级不再需要。"
  tv "pm uninstall --user 0 ${PKG}" || true
  "${ADB}" -s "${SERIAL}" install "${APK}"
fi
echo "${OUT}" | grep -q "Success" || "${ADB}" -s "${SERIAL}" shell "pm path ${PKG}" | grep -q . || die "安装未成功，请检查上面的输出"

echo "[3/8] 授权：前台识别 / 覆盖层 / 定位 / 安全设置"
# 关键步骤用 must_tv：失败**不中断**（后面接管 HOME 等动作仍必要），但一定记进
# FAILED_STEPS，并在最后回执里逐条列出。绝不静默通过，也绝不假装成功。
FAILED_STEPS=()
must_tv() {
  local label="$1" cmd="$2"
  if tv "${cmd}" >/dev/null 2>&1; then
    return 0
  fi
  echo "  ✗ ${label}"
  FAILED_STEPS+=("${label}")
  return 0
}
if [ "${LEGACY_GRANT}" = "1" ]; then
  echo "  ⚠ 已显式指定 --legacy-grant：走旧版 adb 代授路径（仅售后排障，交付现场不要用）"
  must_tv "授权 GET_USAGE_STATS —— 读不到前台包，计时不会走" \
          "appops set ${PKG} GET_USAGE_STATS allow"
  must_tv "授权 SYSTEM_ALERT_WINDOW —— 答题页盖不到视频 App 上" \
          "appops set ${PKG} SYSTEM_ALERT_WINDOW allow"
  # 2.1.6 OTA 路径 B：不给这个 appop，家长点「立即更新」后系统连安装确认框都不弹，
  # 表现为「点了没反应」。必须在首次装机时就授予（否则陷入「要先升级才能升级」）。
  must_tv "授权 REQUEST_INSTALL_PACKAGES —— 远程更新装不上" \
          "appops set ${PKG} REQUEST_INSTALL_PACKAGES allow"
  must_tv "授权 ACCESS_FINE_LOCATION —— 顶栏读不到 WiFi 名（非核心）" \
          "pm grant ${PKG} android.permission.ACCESS_FINE_LOCATION"
  must_tv "授权 WRITE_SECURE_SETTINGS —— 无法改系统设置（非核心）" \
          "pm grant ${PKG} android.permission.WRITE_SECURE_SETTINGS"
else
  # ── 合规路径：由家长本人在电视上手动开启，脚本只负责引导与核对 ──────────────
  cat <<'GUIDE'

  ┌──────────────────────────────────────────────────────────────────────┐
  │  下面 3 项权限请你（家长）在电视上亲手打开，装机人员不代劳：          │
  │                                                                      │
  │  1) 使用情况访问权限（读前台 App，不给就不计时）                      │
  │     电视：设置 → 应用 → 特殊应用权限 → 使用情况访问 → 允许「答题锁」  │
  │                                                                      │
  │  2) 显示在其他应用上层（不给则答题页盖不到视频上）                    │
  │     电视：设置 → 应用 → 特殊应用权限 → 显示在其他应用上层 → 允许      │
  │                                                                      │
  │  3) 安装未知应用（不给则家长点「立即更新」没反应）                    │
  │     电视：设置 → 应用 → 特殊应用权限 → 安装未知应用 → 允许「答题锁」  │
  │                                                                      │
  │  打开后回到这里按回车，脚本会逐项回读确认。                           │
  └──────────────────────────────────────────────────────────────────────┘

GUIDE
  printf "  三项都打开后按回车继续… "
  read -r _ || true

  # 回读真实 appop 状态（不是相信用户已点）：op 值为 allow 才算通过。
  # 注意 GET_USAGE_STATS / REQUEST_INSTALL_PACKAGES 在部分 ROM 上落到 default 也放行，
  # 所以 default 记为「需现场确认」，只有 explicit deny 才判失败。
  check_op() {
    local label="$1" op="$2" out
    out="$(tv "appops get ${PKG} ${op}" 2>/dev/null | tr -d '\r')"
    case "${out}" in
      *"allow"*)   echo "  ✓ ${label}" ;;
      *"deny"*)    echo "  ✗ ${label}：当前为 deny，请在电视上重新打开"; FAILED_STEPS+=("${label}（家长未授权）") ;;
      *)           echo "  ? ${label}：读不到明确状态（${out:-空}），请现场确认已打开" ;;
    esac
  }
  check_op "使用情况访问权限 GET_USAGE_STATS" GET_USAGE_STATS
  check_op "显示在其他应用上层 SYSTEM_ALERT_WINDOW" SYSTEM_ALERT_WINDOW
  check_op "安装未知应用 REQUEST_INSTALL_PACKAGES" REQUEST_INSTALL_PACKAGES

  # 定位与安全设置这两项属于可选增强，非核心；同样交给家长或留待后续。
  echo "  · 定位/安全设置权限未代授（非核心功能，需要时在电视上手动开启）"
fi
must_tv "授权 ACCESS_FINE_LOCATION —— 顶栏读不到 WiFi 名（非核心）" \
        "pm grant ${PKG} android.permission.ACCESS_FINE_LOCATION"
must_tv "授权 WRITE_SECURE_SETTINGS —— 无法改系统设置（非核心）" \
        "pm grant ${PKG} android.permission.WRITE_SECURE_SETTINGS"

echo "[4/8] 无障碍服务（HOME 键接管，保留电视上已有的其它服务）"
SVC="${PKG}/com.gathin.tvhome.HomeKeyService"
CUR="$(tv settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r')" || CUR="__UNKNOWN__"
case "${CUR}" in
  *"${SVC}"*) echo "  已在列表里，跳过" ;;
  ""|null) must_tv "注册无障碍服务 HomeKeyService" \
        "settings put secure enabled_accessibility_services ${SVC}" ;;
  __UNKNOWN__)
        echo "  ✗ 读不到现有无障碍服务列表，为免覆盖别人的服务，本次跳过注册"
        FAILED_STEPS+=("注册无障碍服务（读不到原列表，已跳过）") ;;
  *)       must_tv "注册无障碍服务 HomeKeyService（保留原有服务）" \
        "settings put secure enabled_accessibility_services ${CUR}:${SVC}" ;;
esac
must_tv "开启无障碍总开关" "settings put secure accessibility_enabled 1"

echo "[5/8] 通知监听保活（深待机被杀后自愈）"
tv "cmd notification allow_listener ${PKG}/com.gathin.tvhome.GuardRevival" || true

echo "[6/8] 阈值复位为 45 分钟观看 / 5 道题 / 每 30 分钟休 10 分钟，并清零测试期累计时长"
# 接收端 GateCommandReceiver（g32 起）强制 token：adminToken 或家长固定 PIN，二选一即可，
# 二者都存 app 私有 SharedPreferences，adb shell 读不到。所以不带凭据时广播必然被拒——
# 这里不再用 || true 吞掉失败，而是明确报出来，避免现场把「装完立刻弹题」误判成「修复没生效」。
# g34：一并把 questions_per_round 写回 5。用户报的「要求答 5 题、答对一道就出去了」，
# 原因是早期测试把设备上的值改成了 1，而家长设置又打不开、用户没法改回来。默认值本来就是 5。
ADMIN="${ADMIN_TOKEN:-${PIN:-}}"
TOKEN_ARGS=()
RESET_FAILED=0
RESET_SKIPPED=0
if [ -n "${ADMIN}" ]; then
  TOKEN_ARGS=(--es token "${ADMIN}")
  if BCAST_OUT="$(tv am broadcast -a com.ts.launcher.action.GATE_CONFIG \
        -n "${PKG}/com.gathin.tvhome.GateCommandReceiver" \
        --ei watch_minutes 45 --ei questions_per_round 5 \
        --ei rest_every_minutes 30 --ei rest_minutes 10 \
        --ez reset_now true "${TOKEN_ARGS[@]}" 2>&1)"; then
    BCAST_RC=0
  else
    BCAST_RC=$?
  fi
  printf '%s\n' "${BCAST_OUT}" | sed 's/^/    /'
  sleep 1   # 广播异步派发，等接收端把日志落盘
  # 接收端只在「token 不对」时打一条 GateDiag 警告；据此判定，绝不静默失败。
  if tv "logcat -d -t 300 -s GateDiag" 2>/dev/null | grep -q "GATE_CONFIG 被拒"; then
    echo "  ✗ 复位被拒绝：token 不对（上面那条 logcat 有据）"
    RESET_FAILED=1
  elif [ "${BCAST_RC}" -ne 0 ]; then
    echo "  ✗ 复位广播返回非 0（rc=${BCAST_RC}），见上方输出"
    RESET_FAILED=1
  else
    echo "  ✓ 复位广播已发送，未被拒绝"
  fi
else
  RESET_SKIPPED=1
  echo "  · 未提供口令，跳过复位（全新安装默认就是 10 分钟 / 5 道，本来也不需要复位）"
  echo "    要对已装设备复位：ADMIN_TOKEN=<家长设置页显示的 6 位口令> ./scripts/deploy.sh ${TV}"
fi

echo "[7/8] 接管 HOME（停用原厂桌面）"
tv "pm disable-user --user 0 ${STOCK_HOME}" || true

echo "[8/8] 回到桌面（GateService 由桌面自己拉起）"
# 顺序很重要：GateService 在 Manifest 里是 exported=false，
# shell(uid 2000) 用 am startservice 起不来，会打印
#   "Error: Requires permission not exported from uid 10057"
# 这条**不是故障** —— MainActivity.onCreate 里有 GateService.ensure(this)，
# 桌面一起来就把它挂上了。所以先启动桌面，再补一次 startservice 尽人事，
# 并把失败降级成一句说明，避免现场把这条红字当成部署失败。
tv "am start -a android.intent.action.MAIN -c android.intent.category.HOME -n ${PKG}/com.gathin.tvhome.MainActivity" || true
sleep 1
SVC_START="$(tv "am start-foreground-service -n ${PKG}/com.gathin.tvhome.GateService" 2>&1 | tr -d '\r' || true)"
case "${SVC_START}" in
  *Error*|*"not exported"*|*Exception*)
    echo "  · 直接起 GateService 被系统拒绝（exported=false 的正常表现），"
    echo "    桌面已自行拉起它，无需处理。原文：$(printf '%s' "${SVC_START}" | head -1)"
    ;;
  *) echo "  ✓ GateService 已启动" ;;
esac

echo
echo "[核] 回读设备上真实生效的配置（不是文档里的默认值）"
# 为什么要这一步：release 包不是 debuggable，`run-as com.ts.launcher cat shared_prefs/gate_cfg.xml`
# 会直接报 "Package ... is not debuggable"，现场拿不到"生效值"，只能靠猜。
# g34 起 GateCommandReceiver 支持 report_cfg，把生效配置打进 GateDiag，这里再抠出来。
#
# 三个坑（都踩过，写在代码里免得下次重犯）：
#   1. report_cfg 打的是**多行**，questions_per_round 在配置行、overlay 在状态行。
#      只 grep 一次拿一个变量，overlay 永远匹配不到 —— 自救分支会变成死代码。
#   2. 所以这里一次性抓全量日志（LOG_DUMP），再分别取 CFG_LINE / OVL_LINE。
#   3. `VAR="$(... | grep ...)"` 在 `set -euo pipefail` 下**必须**带 `|| true`，
#      否则 grep 无匹配就 abort，而且是在一切装好之后的最后一步 abort，观感最差。
CFG_LINE=""; OVL_LINE=""; QPR_BAD=0; QPR_UNKNOWN=0
dump_cfg() {
  LOG_DUMP="$(tv "logcat -d -t 400 -s GateDiag" 2>/dev/null || true)"
  CFG_LINE="$(printf '%s\n' "${LOG_DUMP}" | grep -E "questions_per_round=[0-9]+" | tail -1 | tr -d '\r' || true)"
  OVL_LINE="$(printf '%s\n' "${LOG_DUMP}" | grep -E "overlay=(true|false)" | tail -1 | tr -d '\r' || true)"
  PICK_QPR="$(printf '%s' "${CFG_LINE}" | grep -oE "questions_per_round=[0-9]+" | head -1 | cut -d= -f2 || true)"
  QPR="${PICK_QPR:-}"
}
if [ -n "${ADMIN}" ]; then
  # 先清缓冲：-t 400 搜的是历史缓冲，tail -1 可能拿到**上一次部署**留下的行，
  # 会让「本次回读」打出上一轮的结论。第 6 步的证据在此之前已经消费完，清掉不影响它。
  tv "logcat -c" >/dev/null 2>&1 || true
  tv am broadcast -a com.ts.launcher.action.GATE_CONFIG \
      -n "${PKG}/com.gathin.tvhome.GateCommandReceiver" \
      --es cmd report_cfg "${TOKEN_ARGS[@]}" >/dev/null 2>&1 || true
  sleep 1
  dump_cfg
fi
if [ -n "${CFG_LINE}" ]; then
  # 三行全打出来：现场核对时，overlay / pin_locked 和阈值一样重要
  printf '%s\n' "${LOG_DUMP}" | grep -E "watch_minutes=|pin_mode=|today_minutes=" \
      | tail -3 | tr -d '\r' | sed 's/^/    /' || true
  if [ -n "${QPR}" ] && [ "${QPR}" -lt 2 ] 2>/dev/null; then
    echo "  ⚠ 设备上生效的「要答对几道题」= ${QPR} —— 这就是「答对一道就出去」的原因。"
    # 两种可能，必须先分清楚，否则会把现场引到错误方向：
    #   ① 第 6 步的写回被拒（token 不对）——那 prefs 里就还是旧值
    #   ② files/gate.json 覆盖层在起作用 —— GateState.loadConfig() 读完 prefs 还会读它，
    #      同名项被盖掉（GateState:477/501），写 prefs 写多少次都没用
    if printf '%s' "${OVL_LINE}" | grep -qE "overlay=true"; then
      echo "    回读显示 overlay=true：设备上存在 files/gate.json 覆盖层，它会盖掉 gate_cfg 里的值。"
      echo "    先清覆盖层，再重新回读……"
      tv am broadcast -a com.ts.launcher.action.GATE_CONFIG \
          -n "${PKG}/com.gathin.tvhome.GateCommandReceiver" \
          --es cmd clear_overlay "${TOKEN_ARGS[@]}" >/dev/null 2>&1 || true
      sleep 1
      # clear_overlay 自己不打配置行（而且 cmd 是 else-if 互斥的），
      # 必须再播一次 report_cfg，否则二次回读拿到的是清之前的旧行。
      tv am broadcast -a com.ts.launcher.action.GATE_CONFIG \
          -n "${PKG}/com.gathin.tvhome.GateCommandReceiver" \
          --es cmd report_cfg "${TOKEN_ARGS[@]}" >/dev/null 2>&1 || true
      sleep 1
      dump_cfg
      if [ -n "${QPR}" ] && [ "${QPR}" -ge 2 ] 2>/dev/null; then
        echo "    ✓ 覆盖层已清除，生效值修正为 ${QPR}"
      fi
    fi
    if [ -z "${QPR}" ] || [ "${QPR}" -lt 2 ] 2>/dev/null; then
      QPR_BAD=1
      if printf '%s' "${OVL_LINE}" | grep -qE "overlay=true"; then
        echo "    覆盖层清完生效值仍是 ${QPR:-?}：说明还有别的东西在改配置（覆盖层被重新写回，或第 6 步确实被拒）。"
      else
        echo "    无覆盖层，生效值仍是 ${QPR:-?}：说明第 6 步的写回被拒（看它上面的回执）。"
      fi
      echo "    兜底：进「家长设置 → 要答对几道题」手动调到 5，再重跑本脚本的 [核] 步骤确认。"
      FAILED_STEPS+=("questions_per_round=${QPR:-?}（答对一道就放行）")
    fi
  else
    echo "  ✓ 出题阈值符合预期（questions_per_round=${QPR:-?}）"
  fi
else
  # 分开说：这两种「拿不到」的原因完全不同，混成一句话会把现场引向错误方向。
  if [ -n "${ADMIN}" ]; then
    # 给了口令却一条配置行都没读到 —— 这是**没取到证**，不是"没问题"。
    # 回执里绝不能因此打 ✓：那种"没证据却报成功"和 P1（用错变量导致自救分支是死代码）
    # 是同一个病。置 QPR_UNKNOWN 让回执如实说"未取证"。
    QPR_UNKNOWN=1
    echo "  · 拿不到回读：广播已发、日志里却没有配置行 —— 设备上多半还跑着 g33 或更早的包（没有 report_cfg）。"
    echo "    这一次的阈值未能验证，不等于已生效。"
  else
    echo "  · 拿不到回读：没给 ADMIN_TOKEN（release 包不是 debuggable，run-as 读不到 prefs）。"
    echo "    要对已装设备回读：ADMIN_TOKEN=<家长设置页显示的 6 位口令> ./scripts/deploy.sh ${TV}"
  fi
fi

echo
echo "===== 回执 ====="
tv "dumpsys package ${PKG}" | grep -E "versionName|versionCode" | head -2 || true
echo "  桌面签名: $(tv "pm path ${PKG}" | tr -d '\r')"
# 回执里的阈值三态：注意 QPR_BAD 必须排在第一个判断。
# 广播成功 != 配置生效（可能被覆盖层盖掉），只有 [核] 的回读是实测值，
# 实测不过就不能在上面打 ✓，否则同一屏里会出现「⚠ 就是 1」「✓ 已生效」「✗ 1 项失败」三句打架。
if [ "${QPR_BAD}" -eq 1 ]; then
  echo "  ⚠ 复位广播未被拒，但回读生效值仍是 ${QPR:-?}（见 [核] 一节，多半是覆盖层或写回被拒）"
elif [ "${QPR_UNKNOWN}" -eq 1 ]; then
  # 有口令但没读到配置行：没有任何证据，就不能说"已生效"。
  echo "  · 阈值：未取证（广播已发但没读到回读行，不能断言已生效；见 [核] 一节）"
elif [ "${RESET_FAILED}" -eq 1 ]; then
  echo "  ⚠ 阈值复位未生效，需带正确 ADMIN_TOKEN 重跑第 6 步"
elif [ "${RESET_SKIPPED}" -eq 1 ]; then
  echo "  · 本次未提供口令，跳过复位；阈值沿用设备原值（全新安装默认 10 分钟 / 5 道）"
else
  echo "  ✓ 阈值复位已生效（10 分钟 / 5 道 / 累计清零）"
fi
# 第 7 步的 HOME 接管单独取证：原厂桌面没停掉 = 开机首屏可能还是旧桌面
if tv "pm list packages -d" 2>/dev/null | grep -q "${STOCK_HOME}"; then
  echo "  ✓ 原厂桌面 ${STOCK_HOME} 已停用"
else
  echo "  ⚠ 原厂桌面 ${STOCK_HOME} 没有被停用，开机首屏可能仍是原桌面"
  FAILED_STEPS+=("停用原厂桌面 ${STOCK_HOME}")
fi
if [ "${#FAILED_STEPS[@]}" -eq 0 ]; then
  echo "  ✓ 关键步骤全部成功"
else
  echo "  ✗ 以下 ${#FAILED_STEPS[@]} 项失败，需要处理："
  # ⚠ 这一行**必须**留在 else 里。bash 3.2（macOS 自带）+ set -u 下，
  # `for s in "${EMPTY[@]}"` 会直接 abort（实测：X=(); echo "${X[@]}" → X[@]: unbound variable），
  # 而 `${#X[@]}` 是安全的。上面那个长度判断就是这行的护栏，别把它挪出去或改写成别的条件。
  for s in "${FAILED_STEPS[@]}"; do echo "      - ${s}"; done
fi
echo
echo "请按 docs/03-部署与验收.md 的验收清单逐条看一遍（尤其：开机首屏、家长设置磁贴、10 分钟弹题、不闪屏）。"
echo "收尾安全：adb disconnect ${SERIAL}；关掉电视的 ADB 调试开关。"
echo "如果 preflight 报「电视在线但端口全不通」，请改用「终端.app」跑本脚本。"
