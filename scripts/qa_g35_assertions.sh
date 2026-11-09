#!/usr/bin/env bash
# 电视答题锁 · g35 包体断言闸门
#   ./scripts/qa_g35_assertions.sh [APK]        默认 apk/KioskLauncher-g35.apk
#
# 干什么：证明「g35 的新东西真的进了包」+「g34 的泄题文案真的没了」。
#        全部基于**包体字节**与 aapt/apksigner 输出，不读源码，可对任何一份 APK 复跑。
#
# 怎么读结果：每条打印 ✓/✗ + **实际值**（不是只说 pass/fail）；
#            末尾 `N/M 通过`；有任何 ✗ 退出码 1。
#
# ★ 用法要求：拿 g34 也跑一遍。**g34 上必须大面积 ✗**——否则说明断言是空的，
#   不是 g34 干净。A/B 区分力见 docs/11 与交付说明。
#
# 用法：
#   ./scripts/qa_g35_assertions.sh                                  # 验 g35
#   ./scripts/qa_g35_assertions.sh apk/KioskLauncher-g34.apk        # 验对照包（期望大量 ✗）
#   AAPT=/path/aapt APKSIGNER=/path/apksigner ./scripts/...         # 显式指定工具
set -uo pipefail   # 故意不加 -e：断言失败要跑完全部再汇总

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
APK="${1:-$ROOT/apk/KioskLauncher-g35.apk}"

PASS=0; FAIL=0
ok()   { PASS=$((PASS+1)); echo "  ✓ $*"; }
bad()  { FAIL=$((FAIL+1)); echo "  ✗ $*"; }
die()  { echo "ERROR: $*" >&2; exit 2; }

# ---------------- 找工具（macOS 上 /usr/bin 没有 aapt，必须用 SDK 里的） ----------------
find_bt() {
  [ -n "${BUILD_TOOLS:-}" ] && [ -x "$BUILD_TOOLS/aapt" ] && { echo "$BUILD_TOOLS"; return; }
  local d
  for d in "$ROOT/toolchain/sdk/build-tools"/* \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/sdk/build-tools"/*; do
    [ -x "$d/aapt" ] && { echo "$d"; return; }
  done
  # 最后再退回 PATH
  command -v aapt >/dev/null 2>&1 && dirname "$(command -v aapt)" && return
  echo ""
}
BT="$(find_bt)"
[ -n "$BT" ] || die "找不到 build-tools（需要 aapt / aapt2 / apksigner）。用 BUILD_TOOLS=<dir> 指定。"
AAPT="${AAPT:-$BT/aapt}"
AAPT2="${AAPT2:-$BT/aapt2}"
APKSIGNER="${APKSIGNER:-$BT/apksigner}"
[ -f "$APK" ] || die "找不到 APK：${APK}（默认 apk/KioskLauncher-g35.apk；可用第 1 个参数指定）"
APK="$(cd "$(dirname "$APK")" && pwd)/$(basename "$APK")"   # 统一绝对路径：后面若有 cd，相对路径会失效
[ -x "$AAPT" ] || die "找不到 aapt：$AAPT"
PY="${PY:-python3}"
command -v "$PY" >/dev/null 2>&1 || die "找不到 python3（dex 字节计数用它，避免 grep 的 locale 坑）"

echo "===== 0) 被测包 ====="
echo "  APK   : $APK"
echo "  size  : $(wc -c < "$APK" | tr -d ' ') 字节"
echo "  sha256: $("$PY" -c 'import hashlib,sys;print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$APK")"
echo "  tools : $BT"
echo

TMP="$(mktemp -d)"
cleanup() { rm -rf "$TMP"; }
trap cleanup EXIT INT TERM

# ---------------- A) 版本与签名 ----------------
echo "===== A) 版本与签名 ====="
BADGING="$("$AAPT" dump badging "$APK" 2>/dev/null | head -1)"
VC="$(printf '%s' "$BADGING" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p")"
VN="$(printf '%s' "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")"
PKG="$(printf '%s' "$BADGING" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")"
[ "$VC" = "17" ] && [ "$VN" = "3.5-g35" ] \
  && ok "A1 版本 versionCode='$VC' versionName='$VN'（package=${PKG}）" \
  || bad "A1 版本不对：versionCode='${VC:-空}' versionName='${VN:-空}'（期望 17 / 3.5-g35）"

WANT_CERT="dc77e47036817194300f4ed345fa45ba0a291ca5bf14b7f812a0f585a018dfa7"
# apksigner 是 java 程序：不给 JAVA_HOME 就报 "Unable to locate a Java Runtime"（macOS 上 /usr/bin/java 只是桩）。
find_jdk() {
  [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ] && { echo "$JAVA_HOME"; return; }
  local d
  for d in "$ROOT/toolchain/jdk/Contents/Home" \
           "$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/jdk/Contents/Home"; do
    [ -x "$d/bin/javac" ] && { echo "$d"; return; }
  done
  [ -x /usr/libexec/java_home ] && /usr/libexec/java_home -v 17 2>/dev/null
}
JDK="$(find_jdk || true)"
CERT=""
if [ -n "$JDK" ]; then
  CERT_LINE="$(JAVA_HOME="$JDK" "$APKSIGNER" verify --print-certs "$APK" 2>&1 \
      | grep -E 'certificate SHA-256 digest' | head -1)"
  CERT="$(printf '%s' "$CERT_LINE" | sed -n 's/.*digest: *//p' | tr -d '\r')"
fi
if [ "$CERT" = "$WANT_CERT" ]; then
  ok "A2 签名证书 SHA-256 = ${CERT:0:8}…${CERT: -8}（与 g31–g34 同一把，可覆盖安装）"
elif [ -z "$JDK" ]; then
  bad "A2 无法验证签名：找不到 JDK（apksigner 本身是 java 程序）。设 JAVA_HOME 后重跑"
else
  bad "A2 签名证书不符：实际='${CERT:-取不到}' 期望=${WANT_CERT}（换签名 = 卸载重装 = 客户数据全丢）"
fi
echo

# ---------------- B/C/D) dex 字节计数 ----------------
echo "===== 拆 dex ====="
unzip -o -q "$APK" 'classes*.dex' -d "$TMP" || die "拆 dex 失败（APK 结构坏了？先跑 unzip -t）"
echo "  $(ls -1 "$TMP"/classes*.dex | wc -l | tr -d ' ') 个 dex，合计 $(cat "$TMP"/classes*.dex | wc -c | tr -d ' ') 字节"

# 计数用 python 读字节，**不用 awk / grep 做字符串比较**：
#   ① 中文在 dex 字符串池里就是 UTF-8 字节，grep 受 locale/BSD 差异影响（本项目 16 号坑）；
#   ② 更要紧：macOS 的 BSD awk 在 UTF-8 上 `$1==k` 会**把不同的中文串判成相等**
#      （实测 length($1)=36 却 eq=1），据此取数会静默串位——本脚本第一版就踩了；
#   ③ macOS 自带 bash 只有 3.2，没有关联数组（declare -A 直接报错），也没法按 key 存。
# 所以：把 dex 拼成一个文件，每个断言串单独问 python 一次要**精确出现次数**。
cat "$TMP"/classes*.dex > "$TMP/all.dex"
count_of() {  # count_of <字符串> → 该字节序列在全部 dex 里的出现次数
  "$PY" - "$TMP/all.dex" "$1" <<'PY'
import sys
blob = open(sys.argv[1], "rb").read()
print(blob.count(sys.argv[2].encode("utf-8")))
PY
}

echo
echo "===== B) g35 必须命中的新串（9 条必检 + 4 条附带取证） ====="
# 格式：字符串|下限|为什么
B_CASES=(
  "进入系统设置|1|规则页新增「进入系统设置」入口"
  "PS refocus on window focus|1|口令屏焦点丢失后自愈（本轮新增；替代旧清单里那条 PS render pin focus，后者在包里是 0 次）"
  "练习题科目（不选＝不限）|1|科目多选行"
  "CFG subjects=|1|subjects 回读字段"
  "回到系统桌面（临时）|1|临时回桌面入口"
  "今天已看 |2|答题页 header + 桌面规则条各一处（注意末尾有空格）"
  "恢复默认阈值|4|规则页按钮 + 文案（多处复用）"
  "PS focus giveup|1|三级焦点兜底全失败时的证据日志"
  "TILE click pkg=|1|磁贴点击日志"
  "QUIZ render mode=|1|答题页每次重画的取证行"
  "QUIZ bad question id=|1|坏题降级页的取证行（防「打开应用就崩」）"
  "CFG local reset watch_minutes=|1|规则页「恢复默认阈值」的本地复位日志"
  "pin_set=|1|诊断串改报「有没有设过口令」，替代旧的 pin=<当前口令>（后者会泄口）"
)
for row in "${B_CASES[@]}"; do
  s="${row%%|*}"; rest="${row#*|}"; min="${rest%%|*}"; why="${rest#*|}"
  n="$(count_of "$s")"; n="${n:-0}"
  if [ "$n" -ge "$min" ]; then ok "B 「${s}」= ${n}（≥${min}）—— $why"
  else bad "B 「${s}」= ${n}（期望 ≥${min}）—— $why"; fi
done

echo
echo "===== C) g34 的泄题旧文案必须清零（本轮「口令屏不许泄题」的唯一客观证据） ====="
C_CASES=(
  "把「月」和「日」的各位数字相加|0|旧算法行（g34 屏幕上直接印算法）"
  "这一版还叠加了当前小时|0|旧「带小时模式」提示"
  "随便按一个数字试一次|0|旧引导语（「按一下就会显示完整算法」的等效表述）"
)
for row in "${C_CASES[@]}"; do
  s="${row%%|*}"; rest="${row#*|}"; max="${rest%%|*}"; why="${rest#*|}"
  n="$(count_of "$s")"; n="${n:-0}"
  if [ "$n" -le "$max" ]; then ok "C 「${s}」= ${n}（必须 ${max}）—— $why"
  else bad "C 「${s}」= ${n}（必须 ${max}）—— ${why}：句子还在包里"; fi
done

echo
echo "===== D) 安全串必须为 0（防「修一个坏一个」） ====="
D_CASES=(
  "当前口令|0|口令明文不许出现在任何串里"
  "口令算法|0|算法说明不许回归"
  "日期数字相加|0|同日期的另一写法"
  "例如|0|例题引导词"
)
for row in "${D_CASES[@]}"; do
  s="${row%%|*}"; rest="${row#*|}"; max="${rest%%|*}"; why="${rest#*|}"
  n="$(count_of "$s")"; n="${n:-0}"
  if [ "$n" -le "$max" ]; then ok "D 「${s}」= ${n}（必须 ${max}）—— $why"
  else bad "D 「${s}」= ${n}（必须 ${max}）—— $why"; fi
done

echo
echo "===== E) 结构：家长设置入口没被误删 ====="
# 注意：release 包开了资源文件名混淆，**APK 里根本没有 res/layout/activity_main.xml 这个名字**
# （实际是 res/v9.xml 之类）。所以必须用 aapt2 反查「资源名 → 实际文件」，不能按文件名找。
LAYOUT_FILE="$("$AAPT2" dump resources "$APK" 2>/dev/null \
  | awk '/layout\/activity_main$/{f=1;next} f&&/\(file\)/{print $3; exit}' | tr -d '\r')"
if [ -n "$LAYOUT_FILE" ]; then
  ok "E1 资源表里有 layout/activity_main → 实际文件 ${LAYOUT_FILE}（文件名被混淆，这是正常现象）"
  HIT="$(unzip -p "$APK" "$LAYOUT_FILE" 2>/dev/null | "$PY" -c 'import sys;print(sys.stdin.buffer.read().count("家长设置".encode()))')"
  [ "${HIT:-0}" -ge 1 ] \
    && ok "E2 $LAYOUT_FILE 里含「家长设置」× ${HIT}（顶栏入口文案在，没被误删）" \
    || bad "E2 $LAYOUT_FILE 里找不到「家长设置」（实际 $HIT 次）——入口文案被误删/改名了"
else
  bad "E1 资源表里找不到 layout/activity_main（aapt2 输出为空，或该布局被删）"
fi

echo
TOTAL=$((PASS+FAIL))
echo "===== 汇总：$PASS/$TOTAL 通过，$FAIL 项失败 ====="
if [ "$FAIL" -ne 0 ]; then
  echo "判定：这个包**没有满足 g35 断言清单**（见上面每条 ✗ 的实际值）。" >&2
  exit 1
fi
echo "判定：g35 断言清单全过。"
# 提醒：拿 g34 跑同一条命令时，B 段应大面积 ✗、C 段应全 ✗；若 g34 也全过，说明断言是空的。
