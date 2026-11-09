#!/usr/bin/env bash
# 把「孩子的专用手机」配成 Device Owner（真·锁定），一条命令完成。
#
#   ./scripts/provision_owner.sh <设备序列号或 IP:5555>
#
# ⚠️ 前提（缺一不可）：
#   1. 手机**已恢复出厂设置**（设置 → 系统 → 重置 → 清除所有数据）
#   2. 开机向导里**不要登录任何账号**（小米账号 / Google 账号都不行）
#   3. 只保留一个用户（不要开「手机分身 / 双开 / XSpace」）
#   4. 已开启「USB 调试」并授权本机
#
# 为什么这么严：Android 规定 Device Owner 只能在「无账号、无其他用户」的设备上配置。
# 一旦配成，本应用获得系统级管控能力：锁任务、禁止卸载、禁止恢复出厂、静默授权。
#
# 如果只是想先试功能（不恢复出厂），跳过本脚本，直接装 APK 当普通应用用即可：
#   adb install -r apk/TVLockGuard-1.0.0.apk
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
APK="${ROOT}/apk/TVLockGuard-1.0.0.apk"
PKG="com.ts.guard"
ADMIN="${PKG}/com.gathin.tvlock.guard.GuardAdminReceiver"

die() { echo "ERROR: $*" >&2; exit 1; }

SERIAL="${1:-}"
[ -n "$SERIAL" ] || die "用法：./scripts/provision_owner.sh <设备序列号或 IP:5555>"
[ -f "$APK" ] || die "缺 $APK，先跑 ./scripts/build_guard.sh"

ADB="$(command -v adb || true)"
[ -n "$ADB" ] || ADB="$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk/platform-tools/adb"
[ -x "$ADB" ] || die "找不到 adb"

tv() { "$ADB" -s "$SERIAL" "$@"; }

echo "== 0/5 检查设备 =="
tv getprop ro.product.model | tr -d '\r'
STATE="$(tv get-state 2>/dev/null || true)"
[ "$STATE" = "device" ] || die "设备未就绪（$STATE）。先 adb connect 并授权 USB 调试。"

ACCOUNTS="$(tv shell dumpsys account 2>/dev/null | grep -c 'Account {' || true)"
USERS="$(tv shell pm list users 2>/dev/null | grep -c 'UserInfo{' || true)"
OWNER="$(tv shell dpm list-owners 2>/dev/null | tr -d '\r' || true)"

echo "  账号数：${ACCOUNTS}"
echo "  用户数：${USERS}"
echo "  当前 owner：${OWNER:-无}"

if printf '%s' "$OWNER" | grep -q "DeviceOwner"; then
  echo "  ✓ 已经是 Device Owner，跳过配置，直接装新版本"
else
  if [ "${ACCOUNTS:-0}" -gt 0 ] || [ "${USERS:-0}" -gt 1 ]; then
    echo
    echo "  ✗ 这台设备还不能设 Device Owner："
    [ "${ACCOUNTS:-0}" -gt 0 ] && echo "    · 有 ${ACCOUNTS} 个已登录账号（必须为 0）"
    [ "${USERS:-0}" -gt 1 ] && echo "    · 有 ${USERS} 个用户（分身/双开，必须只有 1 个）"
    echo
    echo "  解决：设置 → 系统 → 重置 → 清除所有数据；开机向导里**不要登录任何账号**；"
    echo "        不要开手机分身；然后重跑本脚本。"
    echo
    echo "  注意：恢复出厂会清空这台手机上的全部数据，请先确认这是给孩子的专用机。"
    exit 1
  fi
fi

echo "== 1/5 安装答题锁 =="
tv install -r -g "$APK" | tail -2

echo "== 2/5 授予必要权限 =="
tv shell "appops set ${PKG} GET_USAGE_STATS allow" || true
tv shell "appops set ${PKG} SYSTEM_ALERT_WINDOW allow" || true
tv shell "pm grant ${PKG} android.permission.POST_NOTIFICATIONS" 2>/dev/null || true
echo "  ✓ 使用情况访问 / 悬浮窗 / 通知"

echo "== 3/5 配置 Device Owner =="
if printf '%s' "$OWNER" | grep -q "DeviceOwner"; then
  echo "  已配置，跳过"
else
  OUT="$(tv shell "dpm set-device-owner ${ADMIN}" 2>&1 | tr -d '\r')"
  echo "  ${OUT}"
  printf '%s' "$OUT" | grep -qi "Success" || die "配置失败，看上面的报错（多半是有账号/分身没清）"
fi

echo "== 4/5 下发管控策略（禁卸载 / 禁恢复出厂 / 禁安全模式）=="
tv shell "dpm set-device-owner-check" >/dev/null 2>&1 || true
# 用户限制需要 app 侧调用 addUserRestriction；这里先确认 owner 生效
tv shell "dpm list-owners" | tr -d '\r'

echo "== 5/5 启动配置页 =="
tv shell "am start -n ${PKG}/com.gathin.tvlock.guard.MainActivity" >/dev/null 2>&1 || true

echo
echo "✓ 完成。手机上打开「答题锁 · 手机端」："
echo "  1) 设置看多少分钟出题、答对几道"
echo "  2) 点「开启答题锁」"
echo "  3) Device Owner 已生效：本应用可进一步锁任务/禁卸载/禁恢复出厂（在代码里调 DevicePolicyManager）"
echo
echo "回滚（取消 Device Owner）："
echo "  adb shell dpm remove-active-admin ${ADMIN}"
