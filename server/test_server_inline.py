#!/usr/bin/env python3
"""P5b 内联机制护栏：模块 payload 与部署单文件逐字节一致 + SVG 功能等价。

验证三件事：
  1. tools/build_server.py --check：模块 payload 与 remote_server.py 内联区一致（无漂移）。
  2. 模块可独立 import 且 diagram_for 可运行（开发态真相源本身是活代码）。
  3. 模块版 diagram_for 与部署文件版对同一批题干输出逐字节相同的 SVG —— 证明
     「模块化 → 内联回单文件」没有改变线上行为。
"""
import importlib.util
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SERVER = os.path.join(ROOT, "server", "remote_server.py")
MODULE = os.path.join(ROOT, "server", "modules", "diagram_svg.py")
CHECKS = []


def check(name, cond):
    CHECKS.append((name, bool(cond)))
    print("  %s %s" % ("✓" if cond else "✗", name))


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    # 模块顶层只有 import re 与函数/常量定义，安全执行
    spec.loader.exec_module(mod)
    return mod


def main():
    # 1. 漂移护栏
    rc = subprocess.call([sys.executable, os.path.join(ROOT, "tools", "build_server.py"), "--check"],
                         cwd=ROOT, stdout=subprocess.DEVNULL)
    check("build_server.py --check 无漂移", rc == 0)

    # 2. 模块可独立运行
    mod = load(MODULE, "diagram_svg_mod")
    check("模块 diagram_for 可调用", callable(getattr(mod, "diagram_for", None)))

    # 3. 部署文件版
    srv = load(SERVER, "remote_server_mod")

    stems = [
        "小明前面有3个人，这一队一共10个人，小明排第几？",
        "一个长方形长8米宽5米，面积是多少？",
        "5个苹果分给3个小朋友，每人几个？",
        "甲数是12，乙数比甲数多5，乙数是多少？",
        "完全不相关的题目文字，不该画图",
        "",
    ]
    same = True
    for s in stems:
        q = {"stem": s}
        a = mod.diagram_for(q)
        b = srv.diagram_for(q)
        if a != b:
            same = False
            print("    差异 stem=%r\n      mod=%r\n      srv=%r" % (s, a[:80], b[:80]))
    check("模块版与部署版 SVG 逐字节等价（%d 组题干）" % len(stems), same)

    bad = [n for n, ok in CHECKS if not ok]
    if bad:
        print("SERVER-INLINE-FAIL: %s" % ", ".join(bad))
        return 1
    print("SERVER-INLINE-OK 全绿 ✅")
    return 0


if __name__ == "__main__":
    sys.exit(main())
