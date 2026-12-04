#!/usr/bin/env python3
"""signature 算法 golden-vector 护栏（P1 架构重构）。

背景：QuestionGen.Tpl.signature(id, env) 生成题目的稳定去重键，线上题库的题目 ID、
q_mastery 记忆曲线的间隔节奏全部依赖它。算法一旦被无意改动，全部题目 ID 漂移，
孩子的历史作答/掌握度对不上号——而且这种漂移不会报错，只会悄悄发生。

本脚本把算法语义冻结成 golden vectors：
  - 复刻 signature 算法（与 Java 端逐字对应）
  - 对一组代表性 (tplId, env) 生成签名，硬编码为期望值
  - 同时断言真相源 QuestionGen.java 里 signature 方法体的关键语句仍在

用法：
    python3 tools/test_question_signature.py            # 校验（CI/门禁可接）
    python3 tools/test_question_signature.py --update   # 重算 golden（人工 review 后）
"""
import argparse
import hashlib
import re
import sys

import os
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "shared", "core-domain", "QuestionGen.java")
GOLD = os.path.join(ROOT, "tools", "signature_golden.json")


def signature(tpl_id, env):
    """与 Java Tpl.signature 逐字对应：按 key 排序拼 id|k=v。"""
    keys = sorted(env.keys())
    sb = [tpl_id]
    for k in keys:
        v = env[k]
        sb.append("|" + k + "=" + (str(v).lower() if isinstance(v, bool) else str(v)))
    return "".join(sb)


# 代表性输入：覆盖整数、字符串、多 key 排序、空 env
CASES = [
    {"id": "math-add-2", "env": {"a": 12, "b": 7}},
    {"id": "math-add-2", "env": {"b": 7, "a": 12}},          # 顺序颠倒 → 应同签名
    {"id": "cn-poem-1", "env": {"word": "春", "line": 3}},
    {"id": "en-word-3", "env": {"unit": 4, "word": "pear", "idx": 2}},
    {"id": "find-change", "env": {"paid": 100, "cost": 37, "back": 63}},
    {"id": "no-var", "env": {}},
]

# signature 方法体的关键语句（防止算法被改而 golden 未 update）
SOURCE_MARKERS = [
    "String signature(Map<String, Object> env)",
    "Collections.sort(keys)",
    "sb.append('|').append(k).append('=').append(env.get(k))",
]


def load_golden():
    import json
    if not os.path.exists(GOLD):
        return None
    with open(GOLD, encoding="utf-8") as f:
        return json.load(f)


def save_golden(data):
    import json
    with open(GOLD, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--update", action="store_true")
    args = ap.parse_args()

    with open(SRC, encoding="utf-8") as f:
        src = f.read()

    # 1. 源码关键语句断言
    missing = [m for m in SOURCE_MARKERS if m not in src]
    if missing:
        print("FAIL 真相源 signature 方法体缺失关键语句：")
        for m in missing:
            print("   - " + m)
        return 1

    # 2. golden vectors
    actual = [signature(c["id"], c["env"]) for c in CASES]
    if args.update:
        save_golden({"cases": CASES, "signatures": actual})
        print("已更新 golden：%s (%d vectors)" % (GOLD, len(actual)))
        for c, s in zip(CASES, actual):
            print("   %-28s -> %s" % (c["id"], s))
        return 0

    gold = load_golden()
    if gold is None:
        print("FAIL 缺少 golden 文件，请先 --update：%s" % GOLD)
        return 1

    bad = 0
    for i, (c, s) in enumerate(zip(CASES, actual)):
        want = gold["signatures"][i] if i < len(gold["signatures"]) else None
        ok = s == want
        print("%s case%d %-22s -> %s" % ("OK  " if ok else "FAIL", i, c["id"], s))
        bad += not ok

    # 顺序无关性恒等断言（a=12,b=7 与 b=7,a=12 必须同签名）
    if actual[0] != actual[1]:
        print("FAIL signature 不是 key 顺序无关的（case0 != case1）")
        bad += 1

    print("\nSIG-OK %d/%d" % (len(CASES) - bad, len(CASES)) if not bad
          else "\nSIG-FAIL %d" % bad)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
