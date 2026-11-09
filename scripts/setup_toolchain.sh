#!/usr/bin/env bash
# 电视答题锁 · 首次准备编译工具链（免 sudo、不动系统、全部装进本目录 toolchain/）
#   ./scripts/setup_toolchain.sh
# 需要网络；装过一次后 build.sh 可完全离线运行。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
TC="$ROOT/toolchain"
mkdir -p "$TC"

OS="$(uname -s)"
ARCH="$(uname -m)"
case "$OS" in Darwin) JDK_OS=mac; SDK_OS=mac; TOOLS_ZIP=commandlinetools-mac-11076708_latest.zip ;;
         Linux)  JDK_OS=linux; SDK_OS=linux; TOOLS_ZIP=commandlinetools-linux-11076708_latest.zip ;;
         *) echo "只支持 macOS / Linux；Windows 请用 WSL" >&2; exit 1 ;; esac
case "$ARCH" in arm64|aarch64) JDK_ARCH=aarch64 ;; x86_64|amd64) JDK_ARCH=x64 ;;
         *) echo "未识别架构 $ARCH" >&2; exit 1 ;; esac

echo "[1/3] JDK 17 (清华 Adoptium 镜像)"
if [ ! -x "$TC/jdk/Contents/Home/bin/java" ] && [ ! -x "$TC/jdk/bin/java" ]; then
  URL="https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/${JDK_ARCH}/${JDK_OS}/OpenJDK17U-jdk_${JDK_ARCH}_${JDK_OS}_hotspot_17.0.21_9.tar.gz"
  curl -fL --retry 3 -o "$TC/jdk17.tar.gz" "$URL"
  mkdir -p "$TC/jdk"
  tar xzf "$TC/jdk17.tar.gz" -C "$TC/jdk" --strip-components=1
  rm -f "$TC/jdk17.tar.gz"
fi
if [ -x "$TC/jdk/Contents/Home/bin/java" ]; then JDK_HOME="$TC/jdk/Contents/Home"; else JDK_HOME="$TC/jdk"; fi
export JAVA_HOME="$JDK_HOME"
export PATH="$JAVA_HOME/bin:$PATH"
"$JAVA_HOME/bin/java" -version 2>&1 | head -1

echo "[2/3] Android cmdline-tools"
if [ ! -d "$TC/sdk/cmdline-tools/latest/bin" ]; then
  curl -fL --retry 3 -o "$TC/cmdline.zip" "https://dl.google.com/android/repository/$TOOLS_ZIP"
  mkdir -p "$TC/sdk/cmdline-tools"
  unzip -q -o "$TC/cmdline.zip" -d "$TC/sdk/cmdline-tools"
  [ -d "$TC/sdk/cmdline-tools/latest" ] || mv "$TC/sdk/cmdline-tools/cmdline-tools" "$TC/sdk/cmdline-tools/latest"
  rm -f "$TC/cmdline.zip"
fi
SDKM="$TC/sdk/cmdline-tools/latest/bin/sdkmanager"
export ANDROID_SDK_ROOT="$TC/sdk"
export ANDROID_HOME="$TC/sdk"

echo "[3/3] platform-tools(adb) + platform-34 + build-tools 34.0.0"
yes | "$SDKM" --sdk_root="$TC/sdk" --licenses > /dev/null 2>&1 || true
"$SDKM" --sdk_root="$TC/sdk" "platform-tools" "platforms;android-34" "build-tools;34.0.0"

echo
echo "工具链就绪：$TC"
echo "  adb      : $TC/sdk/platform-tools/adb"
echo "  下一步   : ./scripts/build.sh"
