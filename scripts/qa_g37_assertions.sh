#!/usr/bin/env bash
# 电视答题锁 · g37 包体断言闸门
#   ./scripts/qa_g37_assertions.sh [APK]        默认 apk/KioskLauncher-g37.apk
#
# 干什么：证明「g37 这轮 4 条用户需求的落地痕迹真的进了包」+「g36 的修复没被改回去」。
#        全部基于**包体字节**与 aapt/apksigner 输出，不读源码，可对任何一份 APK 复跑。
#
# 怎么读结果：每条打印 ✓/✗ + **实际值**（不是只说 pass/fail）；末尾 `N/M 通过`；
#            有任何 ✗ 退出码 1。
#
# ★ 用法要求（负向对照）：拿 g36 也跑一遍（`./scripts/qa_g37_assertions.sh apk/KioskLauncher-g36.apk`）。
#   **g36 上 B 段必须全为 0**——否则说明断言是空的，不是 g37 修好了。
#   （已实测：RESUME prev app= / 今天总共看了 / 今天做题：/ 配置（规则…）/ ← 返回统计看板 /
#    QR encode ok len= / com.google.zxing 在 g36 全部为 0；只有「手机管理地址：」「REST due -> 拉休息页」
#    这两处在 g36 已存在，所以它们只作"存在性"检查，不作"g37 新增"判定。）
#
# 关于 APK sha256：Android 构建**不可复现**（zip 写入时间戳、资源排序），同一份源码两次
#   ./gradlew assembleRelease 产出的 APK 文件哈希一定不同，只有 zip 元数据不同、dex 内容一致。
#   因此本脚本**不把"固定 sha256"作为硬闸门**（那样任何一次干净重建都会误判失败），
#   而是把"版本号 + 签名证书 + dex 功能字节"作为真正的身份闸门，并打印实际 sha256 供人工比对
#   文档里写的参考值 dcbe6097…（工程师交付物）与本地重建值不同属正常现象。
#
# 关于 dex 里的符号名：proguard-rules.pro 用了 -dontobfuscate（保留类名/方法名），但 R8 仍会
#   **内联**只被调用一次的小方法。实测 g37 里 setReturnPkg / todaySubjectStats / buildAddressCard /
#   QrBitmap / VERSION_NAME 这几个名字已被内联掉、**不在 dex 字符串池里**，但它们的"效果"通过
#   存活的日志/界面字面量可证（见 B_inline 段）。所以断言一律用**字面量**，不用被内联掉的方法名。
#
# 用法：
#   ./scripts/qa_g37_assertions.sh                                    # 验 g37
#   ./scripts/qa_g37_assertions.sh apk/KioskLauncher-g36.apk          # 负向对照（期望 B 段全 ✗）
#   BUILD_TOOLS=/path/to/34.0.0 ./scripts/qa_g37_assertions.sh        # 显式指定工具链
set -uo pipefail   # 故意不加 -e：断言失败要跑完全部再汇总

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
APK="${1:-$ROOT/apk/KioskLauncher-g37.apk}"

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
  command -v aapt >/dev/null 2>&1 && dirname "$(command -v aapt)" && return
  echo ""
}
BT="$(find_bt)"
[ -n "$BT" ] || die "找不到 build-tools（需要 aapt / aapt2 / apksigner）。用 BUILD_TOOLS=<dir> 指定。"
AAPT="${AAPT:-$BT/aapt}"
AAPT2="${AAPT2:-$BT/aapt2}"
APKSIGNER="${APKSIGNER:-$BT/apksigner}"
[ -f "$APK" ] || die "找不到 APK：${APK}（默认 apk/KioskLauncher-g37.apk；可用第 1 个参数指定）"
APK="$(cd "$(dirname "$APK")" && pwd)/$(basename "$APK")"   # 统一绝对路径：后面若有 cd，相对路径会失效
[ -x "$AAPT" ] || die "找不到 aapt：$AAPT"
PY="${PY:-python3}"
command -v "$PY" >/dev/null 2>&1 || die "找不到 python3（dex 字节计数用它，避免 grep 的 locale 坑）"

echo "===== 0) 被测包 ====="
echo "  APK   : $APK"
echo "  size  : $(wc -c < "$APK" | tr -d ' ') 字节"
ACT_SHA="$("$PY" -c 'import hashlib,sys;print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$APK")"
echo "  sha256: $ACT_SHA   （文档参考值 dcbe6097…；Android 构建不可复现，本地重建值不同属正常）"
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
[ "$VC" = "19" ] && [ "$VN" = "3.7-g37" ] && [ "$PKG" = "com.ts.launcher" ] \
  && ok "A1 版本 versionCode='$VC' versionName='$VN' package='$PKG'（期望 19 / 3.7-g37 / com.ts.launcher）" \
  || bad "A1 版本不对：versionCode='${VC:-空}' versionName='${VN:-空}' package='${PKG:-空}'（期望 19 / 3.7-g37 / com.ts.launcher）"

WANT_CERT="dc77e47036817194300f4ed345fa45ba0a291ca5bf14b7f812a0f585a018dfa7"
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
  ok "A2 签名证书 SHA-256 = ${CERT:0:8}…${CERT: -8}（与 g31–g36 同一把，可覆盖安装）"
elif [ -z "$JDK" ]; then
  bad "A2 无法验证签名：找不到 JDK（apksigner 本身是 java 程序）。设 JAVA_HOME 后重跑"
else
  bad "A2 签名证书不符：实际='${CERT:-取不到}' 期望=${WANT_CERT}（换签名 = 卸载重装 = 客户数据全丢）"
fi
echo

# ---------------- dex 字节计数 ----------------
echo "===== 拆 dex ====="
unzip -o -q "$APK" 'classes*.dex' -d "$TMP" || die "拆 dex 失败（APK 结构坏了？先跑 unzip -t）"
echo "  $(ls -1 "$TMP"/classes*.dex | wc -l | tr -d ' ') 个 dex，合计 $(cat "$TMP"/classes*.dex | wc -c | tr -d ' ') 字节"

cat "$TMP"/classes*.dex > "$TMP/all.dex"
count_of() {  # count_of <字符串> → 该字节序列在全部 dex 里的出现次数
  "$PY" - "$TMP/all.dex" "$1" <<'PY'
import sys
blob = open(sys.argv[1], "rb").read()
print(blob.count(sys.argv[2].encode("utf-8")))
PY
}

echo
echo "===== B) g37 必须命中的新串（10 条，来自本轮 4 条需求；负向对照：g36 上应全为 0） ====="
# 格式：字符串|下限|为什么
B_CASES=(
  "RESUME prev app=|1|需求②：resumePreviousApp 把前台交还给原 App 的取证行（GateState 内）"
  "今天总共看了 |1|需求④：renderDash 首行「今天总共看了 N 分钟」"
  "今天做题：|1|需求④：renderDash 分科统计「今天做题：数学 答X 错Y … 共错 Z 道」"
  "配置（规则 / 科目 / 授权 / 诊断）|1|需求④：renderDash 的「配置」入口按钮文案"
  "← 返回统计看板|1|需求④：renderRules 左上「← 返回统计看板」回到首页看板"
  "QR encode ok len=|1|需求③：QrBitmap.encode 成功取证行（二维码工具真编得出）"
  "com/google/zxing|1|需求③：zxing core-3.5.3.jar 的类确实进了 dex（离线二维码依赖生效）"
  "resumePreviousApp|1|需求②：R8 保留了该方法名（未被内联，少数被保留的名字之一）"
  "renderDash|1|需求④：R8 保留了 renderDash 方法名"
  "pinMatches|1|需求①②：休息页与家长设置共用同一套 pinMatches 校验（dex 里仍在）"
)
for row in "${B_CASES[@]}"; do
  s="${row%%|*}"; rest="${row#*|}"; min="${rest%%|*}"; why="${rest#*|}"
  n="$(count_of "$s")"; n="${n:-0}"
  if [ "$n" -ge "$min" ]; then ok "B 「${s}」= ${n}（≥${min}）—— $why"
  else bad "B 「${s}」= ${n}（期望 ≥${min}）—— $why"; fi
done

echo
echo "===== B_inline) 被 R8 内联掉、但『效果』可由存活字面量证伪的方法 ====="
echo "  （这些名字本身不在 dex 里，所以只做『存在性』旁证，不计入 PASS/FAIL）"
inline_note() {  # inline_note <方法名> <证伪字面量> <实测字面量次数>
  echo "  · $1 ：名字未出现在 dex（已被内联）—— 其效果由字面量「$2」= $3 证实仍在"
}
inline_note "setReturnPkg"   "RESUME prev app= / REST due -> 拉休息页" "$(count_of 'RESUME prev app=') / $(count_of 'REST due -> 拉休息页')"
inline_note "todaySubjectStats" "今天做题：" "$(count_of '今天做题：')"
inline_note "buildAddressCard" "手机管理地址：" "$(count_of '手机管理地址：')"
inline_note "QrBitmap"        "QR encode ok len=" "$(count_of 'QR encode ok len=')"
inline_note "VERSION_NAME"    "版本 " "$(count_of '版本 ')"

echo
echo "===== B2) g36 的既有修复必须仍在（防「这轮改回去」） ====="
B2_CASES=(
  "今天已看 |1|g36 规则页仍显示当日已看分钟"
  "家长放行（输入口令）|1|g36 休息页常驻的家长放行按钮"
  "REST parent release ok|1|g36 休息页家长放行成功的取证行"
  "练习题科目（不选＝不限）|1|g36 科目多选行"
  "手机管理地址：|1|地址卡（g36 起就在，g37 仅挪到看板）"
  "REST due -> 拉休息页|1|拉休息页（g36 起就在，g37 仅补了 setReturnPkg）"
)
for row in "${B2_CASES[@]}"; do
  s="${row%%|*}"; rest="${row#*|}"; min="${rest%%|*}"; why="${rest#*|}"
  n="$(count_of "$s")"; n="${n:-0}"
  if [ "$n" -ge "$min" ]; then ok "B2 「${s}」= ${n}（≥${min}）—— $why"
  else bad "B2 「${s}」= ${n}（期望 ≥${min}）—— $why"; fi
done

echo
echo "===== C) 安全串必须为 0（口令/泄题算法不进包） ====="
C_CASES=(
  "当前口令|0|口令明文不许出现在任何串里"
  "口令算法|0|算法说明不许回归"
  "日期数字相加|0|同日期的另一写法"
  "把「月」和「日」的各位数字相加|0|g34 泄题的旧算法行"
  "这一版还叠加了当前小时|0|g34 的旧「带小时模式」提示"
  "随便按一个数字试一次|0|g34 的旧引导语"
)
for row in "${C_CASES[@]}"; do
  s="${row%%|*}"; rest="${row#*|}"; max="${rest%%|*}"; why="${rest#*|}"
  n="$(count_of "$s")"; n="${n:-0}"
  if [ "$n" -le "$max" ]; then ok "C 「${s}」= ${n}（必须 ${max}）—— $why"
  else bad "C 「${s}」= ${n}（必须 ${max}）—— ${why}：句子还在包里"; fi
done

echo
echo "===== C2) 口令明文泄漏复检（pin= 的唯一一次是 has_fixed_pin= 的子串） ====="
N_PIN="$(count_of "pin=")"
N_HFP="$(count_of "has_fixed_pin=")"
EXTRA=$((N_PIN - N_HFP))
if [ "$EXTRA" -le 0 ]; then
  ok "C2 pin= 出现 ${N_PIN} 次，其中 ${N_HFP} 次来自 has_fixed_pin= → 独立 pin=<值> = 0（口令数字不进日志）"
else
  bad "C2 pin= 出现 ${N_PIN} 次、has_fixed_pin= 只有 ${N_HFP} 次 → 有 ${EXTRA} 处独立的 pin=<值>，口令可能又被写进日志了"
fi

echo
echo "===== D) 结构：家长设置入口没被误删 ====="
N_PS="$(count_of "家长设置")"
if [ "${N_PS:-0}" -ge 1 ]; then
  ok "D  dex 里含「家长设置」× ${N_PS}（renderDash 标题，入口文案在，没被误删）"
else
  bad "D  dex 里找不到「家长设置」（实际 ${N_PS} 次）——入口文案被误删/改名了"
fi

echo
TOTAL=$((PASS+FAIL))
echo "===== 汇总：$PASS/$TOTAL 通过，$FAIL 项失败 ====="
if [ "$FAIL" -ne 0 ]; then
  echo "判定：这个包**没有满足 g37 断言清单**（见上面每条 ✗ 的实际值）。" >&2
  exit 1
fi
echo "判定：g37 断言清单全过。"
echo "备注：拿 g36 跑同一条命令时，B 段须全 ✗（各 0 次）；若 g36 也全过，说明断言是空的。"
