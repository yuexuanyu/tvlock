#!/usr/bin/env python3
"""题库答案校验与修复（2026-11-14）。

背景：用户真机发现「排队问题答案不对」。一查发现是**批量生成时公式写错**：
  排队做操，小明前面有 A 个人 → 正确答案是 A+1，但生成器写成了 A 或别的值。
  107 道排队题里 104 道错，另有 40 道纯算式题答案错位。

这个脚本做两件事：
  1. 校验：对**可机器验证**的题型（排队、纯算式、时钟）重算答案并与题库比对；
  2. 修复：把答案索引改到正确选项上，并把 explanation 一起改对
     （原来的解析也写错了，比如「前面 5 人，小明就是第 5+1=5 个」）。

不可机器验证的题型（阅读理解、常识）只统计，不猜。

用法：
    python3 tools/fix_question_bank.py --check       # 只报告
    python3 tools/fix_question_bank.py --fix         # 就地修复
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from pathlib import Path

BANK = Path("KioskLauncher/app/src/main/assets/questions.json")


def answer_of(q):
    """返回该题的正确值（字符串），无法判定时返回 None。"""
    stem = q.get("stem", "")

    # ① 排队：先按「问的是什么」分型，再套各自公式。
    #    2026-11-30 修：旧版只认「前面有 A 个人 → A+1」，把「一共 T 人、前面 A 人、
    #    后面几人？」这类题误判成错题（正确答案是 T-A-1），导致门禁 8 道红。
    #    问法不同公式不同，必须按问句判定，不能只看前半句。
    total_m = re.search(r"一共(?:有)?\s*(\d+)\s*个人", stem)
    front_m = re.search(r"前面有\s*(\d+)\s*个人", stem)
    if front_m:
        front = int(front_m.group(1))
        total = int(total_m.group(1)) if total_m else None
        if "后面" in stem:
            if total is not None:
                back = total - front - 1
                return str(back), ("一共 %d 人，前面 %d 人，减去小明自己，"
                                   "所以后面有 %d 人。" % (total, front, back))
        elif "一共" in stem and total is None:
            pass
        else:
            # 「排第几」「前面几人」类：小明自己算一个
            return str(front + 1), ("前面 %s 人，再加上小明自己，"
                                    "所以排第 %d 个。"
                                    % (front_m.group(1), front + 1))

    # ①b 排队：两人之间隔几人 = |A-B|-1
    m = re.search(r"排第\s*(\d+)\s*(?:个|位).{0,20}?排第\s*(\d+)\s*(?:个|位)", stem)
    if m and "之间" in stem:
        a, b = int(m.group(1)), int(m.group(2))
        n = abs(a - b) - 1
        if n >= 0:
            return str(n), ("第 %d 和第 %d 之间还有 %d 个人。" % (a, b, n))

    # ② 纯算式 a op b = ?
    m = re.fullmatch(r"\s*(\d+)\s*([+\-×x*÷/])\s*(\d+)\s*=\s*[?？]\s*", stem)
    if m:
        a, op, b = int(m.group(1)), m.group(2), int(m.group(3))
        if op == "+":
            return str(a + b), "%d 加 %d 等于 %d。" % (a, b, a + b)
        if op == "-":
            return str(a - b), "%d 减 %d 等于 %d。" % (a, b, a - b)
        if op in "×x*":
            return str(a * b), "%d 乘 %d 等于 %d。" % (a, b, a * b)
        if op in "÷/" and b:
            if a % b == 0:
                return str(a // b), "%d 除以 %d 等于 %d。" % (a, b, a // b)

    # ③ 时钟：时针在 H 和 H+1 之间，分针指 P → H:(P*5)
    m = re.search(r"时针指在\s*(\d+)\s*和\s*(\d+)\s*之间，分针指着\s*(\d+)", stem)
    if m:
        h, p = int(m.group(1)), int(m.group(3))
        minute = 0 if p == 12 else p * 5
        val = "%d:%02d" % (h, minute)
        note = ("分针指 12 是整点，指 6 是半点，所以是 %d 点%s，写成 %s。"
                % (h, "" if minute == 0 else "半" if minute == 30 else "%d分" % minute, val))
        return val, note

    return None, None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fix", action="store_true")
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--bank", default=str(BANK))
    a = ap.parse_args()

    path = Path(a.bank)
    data = json.loads(path.read_text(encoding="utf-8"))
    qs = data if isinstance(data, list) else data.get("questions", [])

    checked = bad = no_option = 0
    fixes = []
    for q in qs:
        want, note = answer_of(q)
        if want is None:
            continue
        checked += 1
        opts = [str(o).strip() for o in q.get("options", [])]
        ans = q.get("answer")
        got = opts[ans] if isinstance(ans, int) and 0 <= ans < len(opts) else None
        if got == want:
            continue
        bad += 1
        if want not in opts:
            no_option += 1
            print("  选项里没有正确答案，跳过：%s → 应为 %s，选项 %s"
                  % (q.get("id"), want, opts))
            continue
        fixes.append((q, opts.index(want), note))

    print(f"\n可机器校验 {checked} 道，答案错 {bad} 道"
          f"（其中 {no_option} 道连正确选项都没有，需人工补）")

    if not a.fix:
        for q, idx, note in fixes[:10]:
            opts = [str(o).strip() for o in q["options"]]
            print("  %s: 现答「%s」→ 应为「%s」"
                  % (q.get("id"), opts[q.get("answer")], opts[idx]))
        print("\n（加 --fix 就地修复）")
        return 1 if bad else 0

    if not fixes:
        print("无需修复")
        return 0

    backup = path.with_suffix(".json.bak")
    shutil.copy2(path, backup)
    for q, idx, note in fixes:
        q["answer"] = idx
        if note:
            q["explanation"] = note
    path.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"\n已修复 {len(fixes)} 道，备份在 {backup}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
