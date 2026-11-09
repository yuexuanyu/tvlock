#!/usr/bin/env bash
# 电视答题锁 · 授权算法对拍（发码器 vs Android 端）
#   ./scripts/verify_license.sh
#
# 目的：一条命令证明 tools/gen_license.py 与
#       app/src/main/java/com/gathin/tvhome/license/LicenseCrypto.java 的算法没有走偏。
#       谁哪天改了 LicenseCrypto 里的 SECRET、截断长度（CODE_MAC_BYTES）、Base32 位序或
#       msg 拼接格式（machine + "|" + expiry），这个脚本必须立刻红。
#
# 夹具（与 team-lead 已对拍过的记录逐字一致），机器码固定 A1B2-C3D4-E5F6：
#     --expiry 0      → 2JXN-ZJF2-DAL7-5BNB   （永久，99 元产品）
#     --expiry 20791  → GMOU-3L2W-QARR-52TT   （2026-12-04 到期）
#     --expiry 20756  → 2H2I-D6E7-UI4I-J45O   （2026-10-30，已过期）
#
# ★ 三组全部走**命令行**（`python3 tools/gen_license.py <机器码> --expiry <epochDay>`），
#   因为售后发码真实用的就是命令行，不是 import 模块。g33 早期这里用 importlib 调
#   compact_code()，只是因为当时 CLI 没有「指定 epochDay」的开关；g34 给发码器加了
#   `--expiry` 之后，唯一剩下的理由也没了，那段 importlib 已删除——
#   保留它等于「用一条售后永远不会走的路」去证明算法没走偏。
#
# 为什么能在电脑上跑 Android 端的算法：
#   LicenseCrypto.java 只 import java.io / java.nio.charset / java.security / java.util
#   + javax.crypto，零 android.* 依赖，所以可以用 javac 单独编译、用 java 直接调。
#   本脚本第 1 步会先 grep -E '^import android' 显式确认这一点；
#   哪天有人给它加了 android.util.Base64 之类，脚本会带明确提示红掉，而不是让你猜编译错。
#   （LicenseManager / LicenseActivity 依赖 Context，不能这样跑，本脚本也不碰。）
#
# 不跑 gradle、不碰 app/build —— 你可以和 engineer 的构建并行跑。
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
CRYPTO="$ROOT/KioskLauncher/app/src/main/java/com/gathin/tvhome/license/LicenseCrypto.java"
GEN="$ROOT/tools/gen_license.py"

PY="${PY:-python3}"
MACHINE="A1B2-C3D4-E5F6"

# 夹具：(epochDay, 期望激活码)，顺序与 Java 侧输出严格对应。三组都通过 --expiry 传给发码器。
DAYS=(0 20791 20756)
EXPECT=(
  "2JXN-ZJF2-DAL7-5BNB"
  "GMOU-3L2W-QARR-52TT"
  "2H2I-D6E7-UI4I-J45O"
)

die() { echo "ERROR: $*" >&2; exit 1; }
ok()  { echo "  [PASS] $*"; }
bad() { echo "  [FAIL] $*" >&2; }

# ---------- 找 JDK（与 scripts/build.sh 同一套逻辑） ----------
find_jdk() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ] && "$JAVA_HOME/bin/javac" -version >/dev/null 2>&1; then
    echo "$JAVA_HOME"; return
  fi
  local d
  for d in "$ROOT/toolchain/jdk/Contents/Home" "$ROOT/toolchain/jdk" \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/jdk/Contents/Home"; do
    [ -x "$d/bin/javac" ] && "$d/bin/javac" -version >/dev/null 2>&1 && echo "$d" && return
  done
  # macOS 上 /usr/bin/javac 可能只是桩程序（会报 Unable to locate a Java Runtime），
  # 所以必须真跑一次 -version 才算数。
  if command -v javac >/dev/null 2>&1 && javac -version >/dev/null 2>&1; then
    local p; p="$(command -v javac)"
    p="$(cd "$(dirname "$p")/.." && pwd)"
    [ -x "$p/bin/java" ] && echo "$p" && return
  fi
  if [ -x /usr/libexec/java_home ]; then /usr/libexec/java_home -v 17 2>/dev/null || true; fi
}

# 从发码器输出里取激活码那一行（形如「激活码         : XXXX-XXXX-XXXX-XXXX」）
code_of() { awk -F': *' '/激活码/ {print $2}' "$1"; }

echo "===== 0) 前置检查 ====="
command -v "$PY" >/dev/null 2>&1 || die "找不到 Python 解释器 '$PY'（可用 PY=python3.12 ./scripts/verify_license.sh 指定）"
"$PY" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 6) else 1)' \
  || die "$PY 版本过低，需要 3.6+"
[ -f "$GEN" ]    || die "缺少发码器：$GEN"
[ -f "$CRYPTO" ] || die "缺少 LicenseCrypto：$CRYPTO"

JDK="$(find_jdk || true)"
[ -n "$JDK" ] || die "没找到可用的 JDK（javac 跑不起来）。先跑 ./scripts/setup_toolchain.sh，或设置 JAVA_HOME。"
JAVAC="$JDK/bin/javac"
JAVA="$JDK/bin/java"
echo "  python : $("$PY" -c 'import sys; print(sys.executable, sys.version.split()[0])')"
echo "  javac  : $("$JAVAC" -version 2>&1)"
echo

echo "===== 1) 确认 LicenseCrypto 零 Android 依赖（否则不能在电脑上跑） ====="
ANDROID_IMPORTS="$(grep -nE '^[[:space:]]*import[[:space:]]+android' "$CRYPTO" || true)"
if [ -n "$ANDROID_IMPORTS" ]; then
  echo "$ANDROID_IMPORTS" >&2
  die "LicenseCrypto.java 出现了 android.* 依赖，无法脱离设备编译。请把它改回纯 java.*，或在此脚本里改用本地 Base32 复算（不要静默跳过）。"
fi
ok "LicenseCrypto.java 无 android.* import，可在桌面 JVM 直接编译运行"

# 发码器必须真的支持 --expiry（g34 新增）。没有就直接红，别让它退化成别的写法。
"$PY" "$GEN" --help 2>&1 | grep -qE '\-\-expiry[[:space:]]' \
  || die "tools/gen_license.py 没有 --expiry 开关（g34 引入）。本脚本的固定夹具依赖它，不能静默降级。"
ok "发码器支持 --expiry（固定夹具走真实命令行路径）"
echo

TMP="$(mktemp -d)"
cleanup() { rm -rf "$TMP"; }
trap cleanup EXIT INT TERM

echo "===== 2) 发码器（命令行）算三组激活码 ====="
PY_CODES=()
for i in 0 1 2; do
  d="${DAYS[$i]}"
  if ! "$PY" "$GEN" "$MACHINE" --expiry "$d" > "$TMP/py_$i.out" 2>&1; then
    cat "$TMP/py_$i.out" >&2
    die "发码器执行失败：--expiry $d"
  fi
  c="$(code_of "$TMP/py_$i.out")"
  [ -n "$c" ] || die "发码器输出里找不到「激活码」行（--expiry ${d}）：$(cat "$TMP/py_$i.out")"
  PY_CODES+=("$c")
  echo "  gen_license.py $MACHINE --expiry $d  →  $c"
done

# 附带：不给任何期限参数 == --expiry 0（两者都必须是永久码，语义与 LicenseManager 一致）
"$PY" "$GEN" "$MACHINE" > "$TMP/py_plain.out" 2>&1 || die "发码器执行失败：无期限参数"
PY_PLAIN="$(code_of "$TMP/py_plain.out")"
echo

echo "===== 3) Android 端（Java）算同样三组 + 验签语义 ====="
mkdir -p "$TMP/src/com/gathin/tvhome/license" "$TMP/classes"
cp "$CRYPTO" "$TMP/src/com/gathin/tvhome/license/LicenseCrypto.java"

cat > "$TMP/src/LicenseDriver.java" <<'JAVA'
import com.gathin.tvhome.license.LicenseCrypto;

/** 只调 LicenseCrypto 的公开方法，不碰 LicenseManager / 任何 Android 类。 */
public final class LicenseDriver {
    public static void main(String[] args) {
        String machine = args[0];
        // 1) 三组激活码（顺序与脚本里的 DAYS 一致）
        for (int i = 1; i < args.length; i++) {
            long day = Long.parseLong(args[i]);
            System.out.println("CODE\t" + day + "\t"
                    + LicenseCrypto.format(LicenseCrypto.encode(machine, day)));
        }
        // 2) 验签语义：永久码任何一天都 OK；未到期 OK；过了到期日必须 EXPIRED
        System.out.println("VERIFY\tpermanent@20791\t"
                + LicenseCrypto.verify(machine, "2JXN-ZJF2-DAL7-5BNB", 20791L).kind);
        System.out.println("VERIFY\t20791@20790\t"
                + LicenseCrypto.verify(machine, "GMOU-3L2W-QARR-52TT", 20790L).kind);
        System.out.println("VERIFY\t20756@20757\t"
                + LicenseCrypto.verify(machine, "2H2I-D6E7-UI4I-J45O", 20757L).kind);
        // 3) 机器码不符必须 BAD_MACHINE（换个机器的码不能通用）
        System.out.println("VERIFY\totherMachine\t"
                + LicenseCrypto.verify("FFFF-FFFF-FFFF", "2JXN-ZJF2-DAL7-5BNB", 20791L).kind);
    }
}
JAVA

"$JAVAC" -encoding UTF-8 -d "$TMP/classes" \
  "$TMP/src/com/gathin/tvhome/license/LicenseCrypto.java" \
  "$TMP/src/LicenseDriver.java" > "$TMP/javac.log" 2>&1 \
  || { cat "$TMP/javac.log" >&2; die "javac 编译 LicenseCrypto 失败（见上）"; }

"$JAVA" -cp "$TMP/classes" LicenseDriver "$MACHINE" "${DAYS[@]}" > "$TMP/java.out" 2>&1 \
  || { cat "$TMP/java.out" >&2; die "java 运行 LicenseDriver 失败（见上）"; }

JAVA_CODES=()
while IFS=$'\t' read -r tag a b; do
  [ "$tag" = "CODE" ] && JAVA_CODES+=("$b")
done < "$TMP/java.out"
[ "${#JAVA_CODES[@]}" -eq 3 ] || die "Java 侧输出行数异常（期望 3，实际 ${#JAVA_CODES[@]}）：$(cat "$TMP/java.out")"

echo "===== 4) 逐组对拍（Python 命令行 vs Android 端） ====="
FAILS=0
for i in 0 1 2; do
  d="${DAYS[$i]}"; want="${EXPECT[$i]}"; p="${PY_CODES[$i]}"; j="${JAVA_CODES[$i]}"
  if [ "$p" = "$want" ] && [ "$j" = "$want" ]; then
    ok "expiryEpochDay=$d  cli=$p  java=$j"
  else
    bad "expiryEpochDay=$d  期望=$want  cli=$p  java=$j"
    FAILS=$((FAILS + 1))
  fi
done

echo "===== 5) 发码器参数守护（g34 新增 --expiry 后必须守住的两条） ====="
# 5.1 不给期限参数 == --expiry 0（都是永久码）
if [ "$PY_PLAIN" = "${EXPECT[0]}" ] && [ "$PY_PLAIN" = "${PY_CODES[0]}" ]; then
  ok "无期限参数 == --expiry 0 == 永久码（${PY_PLAIN}）"
else
  bad "无期限参数 vs --expiry 0 不一致：无参数=$PY_PLAIN  --expiry 0=${PY_CODES[0]}  期望=${EXPECT[0]}"
  FAILS=$((FAILS + 1))
fi

# 5.2 --days 与 --expiry 同时给必须失败（exit 2），不许静默取其一
RC=0
"$PY" "$GEN" "$MACHINE" --days 30 --expiry 20791 > "$TMP/excl.out" 2>&1 || RC=$?
if [ "$RC" -eq 2 ] && grep -qE 'not allowed with' "$TMP/excl.out"; then
  ok "--days 与 --expiry 同时给 → 报错退出 2（不静默取其一）"
else
  bad "--days/--expiry 互斥失效：退出码=${RC}（期望 2）；输出：$(tr '\n' ' ' < "$TMP/excl.out")"
  FAILS=$((FAILS + 1))
fi

# 5.3 负数到期日必须被拒（否则会落进「机器码不匹配」分支，排障时极难定位）
RC=0
"$PY" "$GEN" "$MACHINE" --expiry -5 > "$TMP/neg.out" 2>&1 || RC=$?
if [ "$RC" -eq 2 ]; then
  ok "--expiry -5 → 报错退出 2"
else
  bad "--expiry 负数未被拒：退出码=${RC}（期望 2）"
  FAILS=$((FAILS + 1))
fi

echo "===== 6) 验签语义（Android 端） ====="
VERIFY_WANT=("OK" "OK" "EXPIRED" "BAD_MACHINE")
VERIFY_LABEL=("永久码@任意今天" "未到期码@到期前一天" "已过期码@到期后一天" "别人的机器码")
VI=0
while IFS=$'\t' read -r tag label got; do
  [ "$tag" = "VERIFY" ] || continue
  if [ "$got" = "${VERIFY_WANT[$VI]}" ]; then
    ok "验签 ${VERIFY_LABEL[$VI]} → $got"
  else
    bad "验签 ${VERIFY_LABEL[$VI]}：期望=${VERIFY_WANT[$VI]} 实际=$got"
    FAILS=$((FAILS + 1))
  fi
  VI=$((VI + 1))
done < "$TMP/java.out"
[ "$VI" -eq 4 ] || { bad "验签断言只跑到 $VI/4 条，输出不完整：$(cat "$TMP/java.out")"; FAILS=$((FAILS + 1)); }

echo
if [ "$FAILS" -ne 0 ]; then
  echo "授权算法对拍失败：$FAILS 项不一致（见上）。" >&2
  echo "常见原因：LicenseCrypto 的 SECRET / CODE_MAC_BYTES / Base32 位序 / msg 拼接被改动，" >&2
  echo "          或 tools/gen_license.py 的 SECRET / mac[:10] / --expiry 解析被改动。两侧必须同步改。" >&2
  exit 1
fi
echo "授权算法对拍 3/3 通过"
echo "（附参数守护 3/3、验签语义 4/4，共 10 项断言全绿）"
