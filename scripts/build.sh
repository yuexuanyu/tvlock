#!/usr/bin/env bash
# 电视答题锁 · 一键构建（macOS / Linux）
#   ./scripts/build.sh
# 产出：apk/KioskLauncher-g37.apk（g31–g36 是各轮真实产物，保持原样不动），
#       并打印包名、版本、签名指纹、SHA-256。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
PROJ="$ROOT/KioskLauncher"

die() { echo "ERROR: $*" >&2; exit 1; }

# ---------- 找 JDK 17 ----------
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

# ---------- 找 Android SDK ----------
find_sdk() {
  for d in "${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" "$ROOT/toolchain/sdk" \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk"; do
    [ -n "$d" ] && [ -d "$d/platforms/android-34" ] && echo "$d" && return
  done
}

JDK="$(find_jdk || true)"
SDK="$(find_sdk || true)"
[ -n "$JDK" ] || die "没找到 JDK 17。先跑 ./scripts/setup_toolchain.sh，或设置 JAVA_HOME。"
[ -n "$SDK" ] || die "没找到 Android SDK 34。先跑 ./scripts/setup_toolchain.sh，或设置 ANDROID_SDK_ROOT。"
[ -f "$PROJ/signing.properties" ] || die "缺 signing.properties（签名配置）"
[ -f "$PROJ/keys/kiosk-release.jks" ] || die "缺 keys/kiosk-release.jks（固定签名钥匙，必须随工程保管）"

export JAVA_HOME="$JDK"
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_SDK_ROOT="$SDK"
export ANDROID_HOME="$SDK"
printf 'sdk.dir=%s\n' "$SDK" > "$PROJ/local.properties"

echo "JDK : $JAVA_HOME"
echo "SDK : $ANDROID_SDK_ROOT"
echo "工程: $PROJ"
echo

cd "$PROJ"
# 收口构建请用 RERUN=1：并行/多次构建共用 app/build 时，Gradle 会给出全 UP-TO-DATE 的
# 假绿（APK mtime 早于源码），交付前必须 --rerun-tasks 全量重编一次才算数。见 docs/07 第 17 条。
#
# 这里刻意用「标量 + 不引号展开」而不是数组：bash 3.2（macOS 自带）+ set -u 下，
# 空数组写成 "${ARR[@]}" 会直接 abort（实测 `X=(); echo "${X[@]}"` → X[@]: unbound variable，
# 而 ${#X[@]} 是安全的）。不带 RERUN 跑构建是最常见的用法，绝不能炸。
EXTRA_ARGS=""
[ "${RERUN:-0}" = "1" ] && EXTRA_ARGS="--rerun-tasks"
# 优先离线（交付现场常常没网），离线缺依赖时再联网重试。
if ! ./gradlew --no-daemon --offline ${EXTRA_ARGS} assembleRelease; then
  echo "离线构建失败，尝试联网获取依赖..."
  ./gradlew --no-daemon ${EXTRA_ARGS} assembleRelease
fi

APK="$PROJ/app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || die "构建结束但没找到产物：$APK"
mkdir -p "$ROOT/apk"
OUT="$ROOT/apk/KioskLauncher-2.2.3.apk"
cp "$APK" "$OUT"
# g39 起产出新文件名：g37 / g38 都是各自那一轮的真实产物，重编译绝不覆盖。
# deploy.sh 已改为优先取 g39、逐级回退。
# 刻意**不**把新包覆盖成 g31–g37 的名字：那几份是各自那一轮的真实产物，
# 文档里引用的哈希（尤其 g34 = 6bbbcfae…）指的就是它们本身。
# 覆盖成同字节副本会让"文档写的哈希"和"apk/ 里的文件"对不上 —— 之前就是这么埋过坑。
# deploy.sh 的回退链是 g37 → g36 → g35 …，旧版本原样留着反而更安全。

BT="$(find "$SDK/build-tools" -maxdepth 1 -mindepth 1 -type d | sort | tail -1)"
echo
echo "===== 交付产物 ====="
ls -lh "$OUT"
"$BT/aapt" dump badging "$OUT" 2>/dev/null | head -1
"$BT/apksigner" verify --print-certs "$OUT" 2>&1 | grep "SHA-256" | head -1
shasum -a 256 "$OUT" 2>/dev/null || sha256sum "$OUT"
echo
echo "下一步：./scripts/deploy.sh <电视IP>  （首次部署前请先看 docs/03-部署与验收.md）"
