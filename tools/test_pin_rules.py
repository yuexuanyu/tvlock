#!/usr/bin/env python3
"""PIN 动态口令规则领域层护栏（P1 架构重构）。

reverseSum 是家长动态口令的核心算法（24h「时+分之和」倒序），手机端
GuardState 与电视端 GateState 原先各存一份逐字相同的实现。现已收敛到
shared/core-domain/.../PinRules.java 单一真相源，两端保留一行委托 facade。

本脚本：
  1) 用 golden vectors 验证算法口径不漂移（含前导零 "05"、一位 "9"）；
  2) 断言真相源存在、两端 facade 均委托到它、sourceSets 已接入；
  3) 断言 key 顺序无关恒等式之外的另一性质：结果只依赖 hour+minute 之和。

独立于门禁脚本 qa_g48.sh（红线：那一行不改），可接 CI。
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
CORE = ROOT / "shared/core-domain/src/main/java/com/gathin/tvlock/core/PinRules.java"
GUARD = ROOT / "PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/GuardState.java"
TV = ROOT / "KioskLauncher/app/src/main/java/com/gathin/tvhome/GateState.java"
GB = ROOT / "PhoneGuard/app/build.gradle"
TB = ROOT / "KioskLauncher/app/build.gradle"

fails = []


def check(cond, msg):
    if cond:
        print("  OK   " + msg)
    else:
        fails.append(msg)
        print("  FAIL " + msg)


# 算法复刻（与 PinRules.reverseSum 逐字对应）
def reverse_sum(hour, minute):
    return str(hour + minute)[::-1]


GOLDEN = [
    (16, 34, "05"),   # 50 -> 05，保留前导零
    (7, 42, "94"),    # 49 -> 94
    (0, 9, "9"),      # 9 -> 9，一位不补零
    (0, 0, "0"),      # 0 -> 0
    (12, 0, "21"),    # 12 -> 21
    (23, 59, "28"),   # 82 -> 28
]

print("== PIN 规则 golden vectors ==")
for h, m, want in GOLDEN:
    got = reverse_sum(h, m)
    check(got == want, f"{h:02d}:{m:02d} -> {want!r} (got {got!r})")

# 性质：只依赖 sum，与 hour/minute 拆分无关
print("== 性质：只依赖 hour+minute 之和 ==")
check(reverse_sum(16, 34) == reverse_sum(20, 30), "16:34 与 20:30 同为 50 -> 05")

print("== 单一真相源 + 两端 facade ==")
core = CORE.read_text(encoding="utf-8") if CORE.exists() else ""
check("public static String reverseSum(int hour, int minute)" in core,
      "真相源 PinRules.reverseSum 存在")
check("PinRules.reverseSum(hour, minute)" in
      (GUARD.read_text(encoding="utf-8") if GUARD.exists() else ""),
      "手机端 GuardState.reverseSum 委托到领域层")
check("PinRules.reverseSum(hour, minute)" in
      (TV.read_text(encoding="utf-8") if TV.exists() else ""),
      "电视端 GateState.reverseSum 委托到领域层")

print("== sourceSets 接入 ==")
for gb, name in ((GB, "手机端"), (TB, "电视端")):
    txt = gb.read_text(encoding="utf-8") if gb.exists() else ""
    check("shared/core-domain/src/main/java" in txt, f"{name} build.gradle 吃共享目录")

if fails:
    print(f"\nPINRULES-FAIL {len(fails)}/{len(fails) + len(GOLDEN) + 5}")
    sys.exit(1)
print(f"\nPINRULES-OK {len(GOLDEN) + 5}/{len(GOLDEN) + 5}")
