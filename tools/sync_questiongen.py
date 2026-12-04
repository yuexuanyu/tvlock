#!/usr/bin/env python3
"""把 shared/core-domain/QuestionGen.java 同步到手机端与电视端。

背景（P1 架构重构）：两端 QuestionGen.java 此前是两份 864 行手工同步的副本，
qa_g48.sh L791 强制「除第 1 行 package 外逐字节相同」，L794/L791 还要求
MAX_TRIES = 60 / parseCompare / String signature(Map / t.ranges / t.picks
这些实现标记留在 app 层文件里。所以不能把实现抽空成薄壳，改为「单一真相源 +
确定性生成」：真相源在 shared/core-domain/QuestionGen.java（首行 package __PKG__），
本脚本把它生成到两端，只替换首行 package。

用法：
    python3 tools/sync_questiongen.py            # 生成两端
    python3 tools/sync_questiongen.py --check    # 校验两端与真相源一致（不改文件）
"""
import argparse
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "shared", "core-domain", "QuestionGen.java")

TARGETS = {
    "phone": (
        "com.gathin.tvlock.guard",
        os.path.join(ROOT, "PhoneGuard", "app", "src", "main", "java",
                     "com", "gathin", "tvlock", "guard", "QuestionGen.java"),
    ),
    "tv": (
        "com.gathin.tvhome",
        os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "java",
                     "com", "gathin", "tvhome", "QuestionGen.java"),
    ),
}


def render(package):
    with open(SRC, encoding="utf-8") as f:
        text = f.read()
    first, _, rest = text.partition("\n")
    if "__PKG__" not in first:
        sys.exit("真相源首行必须是 'package __PKG__;'，实际：%r" % first)
    return first.replace("__PKG__", package) + "\n" + rest


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只校验不写文件")
    args = ap.parse_args()

    if not os.path.isfile(SRC):
        sys.exit("找不到真相源：%s" % SRC)

    bad = False
    for name, (package, dest) in TARGETS.items():
        want = render(package)
        if not os.path.exists(dest):
            sys.exit("找不到目标文件：%s" % dest)
        with open(dest, encoding="utf-8") as f:
            have = f.read()
        if args.check:
            ok = have == want
            print("%s %s: %s" % ("OK  " if ok else "FAIL", name, dest))
            bad = bad or not ok
        else:
            if have != want:
                with open(dest, "w", encoding="utf-8") as f:
                    f.write(want)
                print("已同步 %s: %s" % (name, dest))
            else:
                print("无变化 %s" % name)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
