#!/usr/bin/env bash
# 把手机端（guard 频道）或运维助手（console）的新 APK 发到服务器，供 App 内 OTA。
#
# 为什么单独写这个：服务端的 /admin/publish-app 已在，但没有客户端 UI（运维助手的「发布」
# 按钮只发电视包 tv 频道）。所以手机端发版只能走这条命令行。
#
# 用法：
#   TVLOCK_ADMIN_TOKEN=xxxxxx ./scripts/publish_guard_ota.sh guard apk/答题锁-phone-2.3.0-vc25-arm64.apk
#   TVLOCK_ADMIN_TOKEN=xxxxxx ./scripts/publish_guard_ota.sh console apk/运维助手-2.3.0.apk
#
# 口令来源：家长设置 → 手机管理地址 ?t= 后面那 6 位（或服务器 env 的 TVLOCK_ADMIN_TOKEN）。
set -euo pipefail
CHANNEL="${1:?用法: publish_guard_ota.sh <guard|console|tv> <apk>}"
APK="${2:?缺 APK 路径}"
SERVER="${TVLOCK_SERVER:-https://erazer-msfv41qq.tail77240e.ts.net}"
TOKEN="${TVLOCK_ADMIN_TOKEN:-}"

[ -f "$APK" ] || { echo "找不到 APK：$APK" >&2; exit 1; }
[ -n "$TOKEN" ] || { echo "缺 TVLOCK_ADMIN_TOKEN（不要写进仓库，用环境变量传）" >&2; exit 1; }
case "$CHANNEL" in guard|console|tv) ;; *) echo "频道只能是 guard / console / tv" >&2; exit 1 ;; esac

# 服务端上限 60MB（3.9.11 书写题 bundled OCR 让 guard APK ~38MB）；本地先拦一次
SIZE=$(stat -f%z "$APK")
LIMIT=$((60 * 1024 * 1024))
if [ "$SIZE" -le 102400 ] || [ "$SIZE" -gt "$LIMIT" ]; then
  echo "APK 大小 $((SIZE / 1048576))MB 不在服务端允许范围（100KB–60MB）" >&2
  exit 1
fi

# 顺带把 SDK 里的 aapt2 找出来（本机 SDK 不在默认位置，见 scripts/build_guard.sh 的 find_sdk）
SDK_DIR=""
for d in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" "$HOME/Projects/tvlock/toolchain/sdk" \
         "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk"; do
  [ -n "$d" ] && [ -d "$d/build-tools" ] && SDK_DIR="$d" && break
done
AAPT="$(ls -d "$SDK_DIR"/build-tools/*/aapt2 2>/dev/null | tail -1)"

# versionCode / versionName 优先从参数或环境变量取。
# 为什么不再从 APK 里读：本机没有 Android SDK 的 build-tools（无 aapt2），
# 之前那版 ls 通配符失败后 AAPT 变空、脚本静默退出，白排查半天。
# 现在允许显式传：publish_guard_ota.sh <channel> <apk> [vc] [vn]
NAME="$(basename "$APK")"
VC="${3:-${TVLOCK_APP_CODE:-}}"
VN="${4:-${TVLOCK_APP_NAME:-}}"
# 没传版本号时，用 aapt2 从 APK 里读（比文件名可靠）
if { [ -z "$VC" ] || [ -z "$VN" ]; } && [ -x "${AAPT:-}" ]; then
  # 注意不能写 `| head -1`：pipefail 下 aapt2 的 SIGPIPE 会让整个脚本 141 静默退出。
  BAD="$(timeout 30 "$AAPT" dump badging "$APK" 2>/dev/null || true)"
  if [ -z "$VC" ]; then VC="$(printf '%s\n' "$BAD" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -1)"; fi
  if [ -z "$VN" ]; then VN="$(printf '%s\n' "$BAD" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)"; fi
  echo "(read from APK: v$VN / vc$VC)"
fi
if [ -z "$VC" ] || [ -z "$VN" ]; then
  echo "缺版本号。用法：publish_guard_ota.sh <guard|console|tv> <apk> <versionCode> <versionName>" >&2
  echo "例：publish_guard_ota.sh guard apk/guard-phone-2.3.0.apk 25 2.3.0" >&2
  exit 1
fi
# 文件名必须是 ASCII：服务端正则 [A-Za-z0-9._-]{1,80}\.apk，中文名直接 400
case "$NAME" in
  *[!A-Za-z0-9._-]*) echo "文件名只能用 ASCII 字母数字 . _ -（当前：$NAME）" >&2; exit 1 ;;
esac

echo "→ $CHANNEL  $NAME  v$VN (vc$VC)  $((SIZE / 1024)) KB"
curl -sS --max-time 600 -X POST "$SERVER/admin/publish-app" \
  -H "X-Admin-Token: $TOKEN" \
  -H "Content-Type: application/vnd.android.package-archive" \
  -H "X-App-Channel: $CHANNEL" \
  -H "X-App-File: $NAME" \
  -H "X-App-Name: $VN" \
  -H "X-App-Code: $VC" \
  --data-binary @"$APK" | python3 -c 'import json,sys
d=json.load(sys.stdin)
if d.get("ok"):
    print("✓ 已发布  v%s (vc%s)" % (d.get("version_name"), d.get("version_code")))
    print("  url    ", d.get("url"))
    print("  sha256 ", d.get("sha256"))
    print("  手机端打开 App → 设置 → 检查更新，即可拉到")
else:
    print("✗ 失败:", d); sys.exit(1)'
