#!/usr/bin/env bash
# 电视答题锁 · v2 授权码对拍（本机，不需要电视）
#
#   ./scripts/verify_license_v2.sh
#
# 干三件事：
#   1. 用 tools/gen_license_v2.py 自检密钥对与自验签
#   2. 用 Python 签发 4 条码（永久 / 一年 / 别人机器 / 篡改）
#   3. 用 APK 里同一份 LicenseV2.java 去验，断言结果符合预期
#
# 退出码 0 = 全部符合预期。改过 LicenseV2 或 gen_license_v2.py 之后必须跑一遍。
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"

find_jdk() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then echo "$JAVA_HOME"; return; fi
  for d in "$ROOT/toolchain/jdk/Contents/Home" "$ROOT/toolchain/jdk" \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/jdk/Contents/Home"; do
    [ -x "$d/bin/javac" ] && echo "$d" && return
  done
}
JDK="$(find_jdk || true)"
[ -n "$JDK" ] || { echo "没找到 JDK 17（javac）。设置 JAVA_HOME 后重跑。" >&2; exit 1; }

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

echo "== 1/3 密钥自检 =="
python3 "$ROOT/tools/gen_license_v2.py" --self-test || exit 1

echo
echo "== 2/3 编译 LicenseV2 + 对拍工具 =="
"$JDK/bin/javac" -d "$OUT" \
    "$ROOT/KioskLauncher/app/src/main/java/com/gathin/tvhome/license/LicenseV2.java" \
    "$ROOT/tools/VerifyLicenseV2.java" || exit 1
echo "编译通过"

echo
echo "== 3/3 签发 ↔ 验签 =="
M="A1B2-C3D4-E5F6"
TODAY=$(( $(date +%s) / 86400 ))
C_PERM="$(python3 "$ROOT/tools/gen_license_v2.py" --machine "$M" | grep '^TV2\.')"
C_YEAR="$(python3 "$ROOT/tools/gen_license_v2.py" --machine "$M" --days 365 | grep '^TV2\.')"
C_OTHER="$(python3 "$ROOT/tools/gen_license_v2.py" --machine "9999-8888-7777" | grep '^TV2\.')"
C_TAMPER="${C_PERM%?}A"

run() {  # run <期望:pass|fail> <说明> <码>
  local want="$1" label="$2" code="$3" got
  got="$("$JDK/bin/java" -cp "$OUT" VerifyLicenseV2 "$M" "$TODAY" "$code" 2>&1 | head -1)"
  case "$got" in PASS*) got=PASS ;; FAIL*) got=FAIL ;; *) got=ERR ;; esac
  if [ "$got" = "$want" ] || { [ "$want" = "pass" ] && [ "$got" = "PASS" ]; } \
     || { [ "$want" = "fail" ] && [ "$got" = "FAIL" ]; }; then
    echo "  ✓ $label"
  else
    echo "  ✗ $label（期望 $want，实际 $got）"
    echo "    $("$JDK/bin/java" -cp "$OUT" VerifyLicenseV2 "$M" "$TODAY" "$code" 2>&1 | head -2)"
    FAILED=1
  fi
}

FAILED=0
run pass "永久码"          "$C_PERM"
run pass "一年期码"        "$C_YEAR"
run fail "别人机器的码"    "$C_OTHER"
run fail "签名末位篡改"    "$C_TAMPER"

echo
if [ "$FAILED" = "0" ]; then
  echo "全部符合预期 ✅"
  exit 0
fi
echo "有不符合预期的用例 ❌" >&2
exit 1
