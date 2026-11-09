#!/usr/bin/env bash
# 手机端运维助手 · 一键构建（macOS / Linux）
#   ./scripts/build_phone.sh
# 产出：apk/TVLockConsole-1.0.0.apk，并打印版本号/签名指纹/SHA-256。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
PROJ="$ROOT/PhoneConsole"

die() { echo "ERROR: $*" >&2; exit 1; }

find_jdk() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then echo "$JAVA_HOME"; return; fi
  for d in "$ROOT/toolchain/jdk/Contents/Home" "$ROOT/toolchain/jdk" \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/jdk/Contents/Home"; do
    [ -x "$d/bin/java" ] && echo "$d" && return
  done
  if command -v java >/dev/null 2>&1; then
    local p
    p="$(command -v java)"
    p="$(cd "$(dirname "$p")/.." && pwd)"
    [ -x "$p/bin/javac" ] && echo "$p" && return
  fi
  if [ -x /usr/libexec/java_home ]; then /usr/libexec/java_home -v 17 2>/dev/null || true; fi
}

find_sdk() {
  for d in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" "$ROOT/toolchain/sdk" \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk"; do
    [ -n "$d" ] && [ -d "$d/platforms/android-34" ] && echo "$d" && return
  done
}

JDK="$(find_jdk || true)"
SDK="$(find_sdk || true)"
[ -n "$JDK" ] || die "没找到 JDK 17。"
[ -n "$SDK" ] || die "没找到 Android SDK 34。"
[ -f "$PROJ/signing.properties" ] || die "缺 PhoneConsole/signing.properties"

export JAVA_HOME="$JDK"
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_SDK_ROOT="$SDK"
export ANDROID_HOME="$SDK"
printf 'sdk.dir=%s\n' "$SDK" > "$PROJ/local.properties"

echo "源目录: $PROJ"
echo "JDK   : $JAVA_HOME"
echo "SDK   : $ANDROID_SDK_ROOT"
echo

cd "$PROJ"
if ! ./gradlew --no-daemon --offline assembleRelease; then
  echo "离线构建失败，尝试联网重编…"
  ./gradlew --no-daemon assembleRelease
fi

OUT="$ROOT/apk/TVLockConsole-1.0.0.apk"
mkdir -p "$ROOT/apk"
cp app/build/outputs/apk/release/app-release.apk "$OUT"

AAPT="$(find "$SDK/build-tools" -name aapt -type f 2>/dev/null | sort | tail -1)"
echo
echo "===== 交付产物 ====="
ls -lh "$OUT"
if [ -n "$AAPT" ]; then
  "$AAPT" dump badging "$OUT" 2>/dev/null | head -2
fi
echo "签名指纹:"
"$SDK/build-tools/34.0.0/apksigner" verify --print-certs "$OUT" 2>/dev/null \
  | grep -i "SHA-256 digest" | head -1 || true
echo "SHA-256:"
shasum -a 256 "$OUT"
echo
echo "下一步：把这个 APK 发到手机安装（设置里允许「安装未知来源的应用」）。"
