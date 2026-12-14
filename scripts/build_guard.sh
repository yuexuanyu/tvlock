#!/usr/bin/env bash
# 手机端答题锁 · 一键构建（macOS / Linux）
#   ./scripts/build_guard.sh
# 产出：apk/TVLockGuard-1.0.0.apk，并打印版本号/签名指纹/SHA-256。
#
# 证书轮换（2.6.2）后线上 guard 用的是 keys-rotated/tvlock-release-v2.jks
# （alias tvlock-v2，指纹 e7f1a97e…），不是 PhoneGuard/keys/kiosk-release.jks。
# 这里默认读被 .gitignore 忽略的 keys-rotated/，并用同一目录的 .ota_secret
# 注入 TVLOCK_OTA_SECRET——否则 build.gradle 会回退到全 0 占位密钥，
# 包内 BuildConfig.OTA_SECRET_HEX 与服务端验签不符，资源/题库验签会失败。
# 三者都可用同名环境变量显式覆盖。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
PROJ="$ROOT/PhoneGuard"
ROTATED="$ROOT/keys-rotated"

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
[ -f "$PROJ/signing.properties" ] || die "缺 PhoneGuard/signing.properties"

export JAVA_HOME="$JDK"
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_SDK_ROOT="$SDK"
export ANDROID_HOME="$SDK"
printf 'sdk.dir=%s\n' "$SDK" > "$PROJ/local.properties"

# ── 签名证书：轮换证书优先，环境变量可覆盖 ──────────────────────────
if [ -z "${TVLOCK_KEYSTORE:-}" ] && [ -f "$ROTATED/tvlock-release-v2.jks" ] \
   && [ -f "$ROTATED/.passphrase" ]; then
  export TVLOCK_KEYSTORE="$ROTATED/tvlock-release-v2.jks"
  export TVLOCK_STORE_PASS="$(cat "$ROTATED/.passphrase")"
  export TVLOCK_KEY_ALIAS="tvlock-v2"
  export TVLOCK_KEY_PASS="$TVLOCK_STORE_PASS"
fi

# ── OTA 共享密钥：与服务端验签同源，环境变量可覆盖 ──────────────────
if [ -z "${TVLOCK_OTA_SECRET:-}" ] && [ -f "$ROTATED/.ota_secret" ]; then
  export TVLOCK_OTA_SECRET="$(tr -d '[:space:]' < "$ROTATED/.ota_secret")"
fi

echo "源目录: $PROJ"
echo "JDK   : $JAVA_HOME"
echo "SDK   : $ANDROID_SDK_ROOT"
echo "证书  : ${TVLOCK_KEYSTORE:-未指定（将用 signing.properties 旧证书）}"
echo "OTA密钥: $([ -n "${TVLOCK_OTA_SECRET:-}" ] && echo '已注入（32 字节）' || echo '未注入（包内会是全 0 占位符！）')"
echo

cd "$PROJ"
if ! ./gradlew --no-daemon --offline assembleRelease; then
  echo "离线构建失败，尝试联网重编…"
  ./gradlew --no-daemon assembleRelease
fi

OUT="$ROOT/apk/TVLockGuard-1.0.0.apk"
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
