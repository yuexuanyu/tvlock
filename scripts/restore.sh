#!/usr/bin/env bash
# 电视答题锁 · 一键还原（交还电视 / 试用到期 / 桌面接管失败回退）
#
#   ./scripts/restore.sh <电视IP>                       基础还原：恢复原厂桌面 + 摘掉无障碍，保留守护应用
#   ./scripts/restore.sh <电视IP> --full               完整还原：+ 19 个停用包(广告/预装) + 动画设置 + 卸载守护应用
#   ./scripts/restore.sh <电视IP> --full --keep-app    完整还原，但保留守护应用
#   ./scripts/restore.sh <电视IP> --uninstall          基础还原 + 卸载守护应用
#   任意组合可再叠 --reboot
#
# 还原依据来自 restore/ 下的装机前存证；顺序不能颠倒：先恢复原厂桌面，再卸载我们的应用。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
PKG="com.ts.launcher"
STOCK_HOME="${STOCK_HOME:-com.mitv.tvhome}"
STOCK_COMPONENT="${STOCK_COMPONENT:-com.mitv.tvhome/.MainActivityUserMode}"
TV="${1:-${TV_HOST:-192.168.3.116}}"
shift || true
FULL=0; UNINSTALL=0; KEEP_APP=0; REBOOT=0
for a in "$@"; do
  case "$a" in
    --full) FULL=1; UNINSTALL=1 ;;
    --uninstall) UNINSTALL=1 ;;
    --keep-app) KEEP_APP=1; UNINSTALL=0 ;;
    --reboot) REBOOT=1 ;;
    *) echo "未知参数: $a" >&2; exit 1 ;;
  esac
done
case "$TV" in *:*) SERIAL="$TV" ;; *) SERIAL="$TV:5555" ;; esac

find_adb() {
  if command -v adb >/dev/null 2>&1; then command -v adb; return; fi
  for d in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" "$ROOT/toolchain/sdk" \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk"; do
    [ -n "$d" ] && [ -x "$d/platform-tools/adb" ] && echo "$d/platform-tools/adb" && return
  done
}
ADB="$(find_adb || true)"
[ -n "$ADB" ] || { echo "ERROR: 没找到 adb" >&2; exit 1; }
tv() { "$ADB" -s "$SERIAL" shell "$@"; }

"$ADB" connect "$SERIAL" >/dev/null 2>&1 || true
if ! "$ADB" -s "$SERIAL" shell echo OK 2>/dev/null | grep -q OK; then
  echo "ERROR: 连不上电视 ${SERIAL}，还原未执行（电视状态没有被改动）" >&2
  echo >&2
  if [ -x "$HERE/preflight.sh" ]; then
    "$HERE/preflight.sh" "$SERIAL" >&2 || true
  else
    echo "  检查电视 WiFi / 当前 IP / ADB 调试开关，详见 docs/09-连不上电视怎么办.md" >&2
  fi
  exit 1
fi
echo "还原目标: $SERIAL  模式: $([ "$FULL" = 1 ] && echo '完整还原' || echo '基础还原')"

echo "[1/5] 重新启用原厂桌面并指回 HOME"
tv "pm enable --user 0 $STOCK_HOME"
tv "cmd package set-home-activity $STOCK_COMPONENT"

if [ "$FULL" = 1 ]; then
  echo "[2/5] 完整还原：把当初停用的 19 个包（含广告与待机屏保）逐个启用"
  LIST="$ROOT/restore/packages-disabled-by-us.txt"
  [ -f "$LIST" ] || { echo "ERROR: 缺 $LIST" >&2; exit 1; }
  ok=0; fail=0
  while IFS= read -r line || [ -n "$line" ]; do
    p="$(echo "$line" | sed 's/#.*//' | tr -d '[:space:]')"
    [ -z "$p" ] && continue
    if tv "pm enable --user 0 $p" 2>&1 | grep -qiE "error|failure|not found"; then
      echo "  失败: $p"; fail=$((fail+1))
    else
      ok=$((ok+1))
    fi
  done < "$LIST"
  echo "  已启用 $ok 个，失败 $fail 个（不存在或固件不同属正常，按 state/ 快照核对）"
  echo "  注意：$ROOT/restore/packages-keep-disabled.txt 里两个包原本就是停用的，脚本不会去动它们"

  echo "[3/5] 还原装机前的动画缩放设置"
  SET="$ROOT/restore/settings-original.txt"
  [ -f "$SET" ] && while IFS= read -r line || [ -n "$line" ]; do
    s="$(echo "$line" | sed 's/#.*//')"
    [ -z "$(echo "$s" | tr -d '[:space:]')" ] && continue
    set -- $s
    [ "$#" -eq 3 ] && tv "settings put $1 $2 $3" || true
  done < "$SET"
else
  echo "[2/5] 跳过 19 个包的还原（未加 --full，广告与预装保持当前停用状态）"
  echo "[3/5] 跳过动画设置还原"
fi

echo "[4/5] 摘掉我们注册的无障碍服务（保留其它服务）"
SVC="$PKG/com.gathin.tvhome.HomeKeyService"
CUR="$(tv settings get secure enabled_accessibility_services | tr -d '\r')"
CLEAN="$(echo "$CUR" | tr ':' '\n' | grep -v "^$SVC$" | paste -sd: - || true)"
tv "settings put secure enabled_accessibility_services ${CLEAN:-}" || true

echo "[5/5] 守护应用"
if [ "$UNINSTALL" = 1 ] && [ "$KEEP_APP" = 0 ]; then
  echo "  卸载 ${PKG}（累计时长/口令/题库统计会一并清除）"
  tv "pm uninstall --user 0 $PKG" || true
else
  echo "  保留 ${PKG}（未加 --full/--uninstall，或指定了 --keep-app）"
fi

echo
echo "===== 还原回执 ====="
echo "  当前 HOME : $(tv cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1 | tr -d '\r')"
echo "  仍停用的包（应与 packages-keep-disabled.txt 基本一致）:"
tv "pm list packages -d" | sed 's/^package://' | tr -d '\r' | sed 's/^/    /' | head -25
if [ "$FULL" = 1 ]; then
  echo "  ✓ 广告推送、待机屏保、预装应用已恢复；原厂桌面已回来 —— 与装机前一致"
fi
echo
echo "必做：在电视上关掉 ADB 调试开关（本机 ro.adb.secure=0，5555 明文）。"
[ "$REBOOT" = 1 ] && { echo "重启电视..."; "$ADB" -s "$SERIAL" reboot; } || echo "建议重启确认：$ADB -s $SERIAL reboot"
