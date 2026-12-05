#!/usr/bin/env python3
"""P5b 内联机制护栏：模块 payload 与部署单文件逐字节一致 + SVG / 判分功能等价。

验证三件事：
  1. tools/build_server.py --check：模块 payload 与 remote_server.py 内联区一致（无漂移）。
  2. 模块可独立 import 且 diagram_for / 判分函数可运行（开发态真相源本身是活代码）。
  3. 模块版与部署文件版对同一批输入输出逐字节相同 —— 证明
     「模块化 → 内联回单文件」没有改变线上行为。
"""
import importlib.util
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SERVER = os.path.join(ROOT, "server", "remote_server.py")
MODULES = {
    "diagram_svg": os.path.join(ROOT, "server", "modules", "diagram_svg.py"),
    "grading": os.path.join(ROOT, "server", "modules", "grading.py"),
}
CHECKS = []


def check(name, cond):
    CHECKS.append((name, bool(cond)))
    print("  %s %s" % ("✓" if cond else "✗", name))


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    # 模块顶层只有标准库 import 与函数/常量定义，安全执行
    spec.loader.exec_module(mod)
    return mod


def main():
    # 1. 漂移护栏
    rc = subprocess.call([sys.executable, os.path.join(ROOT, "tools", "build_server.py"), "--check"],
                         cwd=ROOT, stdout=subprocess.DEVNULL)
    check("build_server.py --check 无漂移", rc == 0)

    # 2. 模块可独立运行
    svg_mod = load(MODULES["diagram_svg"], "diagram_svg_mod")
    check("模块 diagram_for 可调用", callable(getattr(svg_mod, "diagram_for", None)))
    gr_mod = load(MODULES["grading"], "grading_mod")
    for fn in ("stars_of", "_safe_int", "normalize_answer_text", "is_write_qtype", "grade_write"):
        check("模块 %s 可调用" % fn, callable(getattr(gr_mod, fn, None)))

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
        a = svg_mod.diagram_for(q)
        b = srv.diagram_for(q)
        if a != b:
            same = False
            print("    差异 stem=%r\n      mod=%r\n      srv=%r" % (s, a[:80], b[:80]))
    check("模块版与部署版 SVG 逐字节等价（%d 组题干）" % len(stems), same)

    # 4. 判分功能等价（口径与 server/test_grading.py golden 一致，不改期望值）
    # stars_of：各档 + 边界
    star_cases = [(4, 4), (3, 4), (2, 4), (1, 4), (0, 4),
                  (10, 10), (7, 10), (5, 10), (4, 10), (3, 10),
                  (0, 0), (0, -1), (5, 5), (1, 1)]
    norm_cases = [None, "", "  你好，世界！  ", "ＡＢＣ", "Hello World!",
                  "1、2。3", "《三字经》", "can't", "　ａ　ｂ　"]
    grade_cases = [("apple", "apple"), ("Apple", "apple"), ("  apple  ", "apple"),
                   ("appIe", "apple"), ("aple", "apple"), ("apxle", "apple"),
                   ("appl", "apple"), ("你好", "你好"), ("你 好！", "你好"),
                   ("你坏", "你好"), ("", "apple"), ("apple", ""),
                   ("中文abc", "abc")]
    safe_cases = [(None, {}), ("", {}), ("abc", {}), ("12", {}),
                  ("-5", {"lo": 0}), ("99", {"hi": 10}), ("3.7", {}),
                  (0, {"default": 7}), ("", {"default": 7}),
                  ("50", {"lo": 0, "hi": 100})]
    qtype_cases = ["write_cn", "write_en", "choice", "", None, "WRITE_CN"]
    same = True
    for c, t in star_cases:
        same &= gr_mod.stars_of(c, t) == srv.stars_of(c, t)
    check("模块版与部署版 stars_of 等价（%d 组）" % len(star_cases), same)

    same = True
    for s in norm_cases:
        same &= gr_mod.normalize_answer_text(s) == srv.normalize_answer_text(s)
    check("模块版与部署版 normalize_answer_text 等价（%d 组）" % len(norm_cases), same)

    same = True
    for qt in qtype_cases:
        same &= gr_mod.is_write_qtype(qt) == srv.is_write_qtype(qt)
    check("模块版与部署版 is_write_qtype 等价（%d 组）" % len(qtype_cases), same)

    same = True
    for sub, exp in grade_cases:
        same &= gr_mod.grade_write(sub, exp) == srv.grade_write(sub, exp)
    check("模块版与部署版 grade_write 等价（英文模糊/中文逐字，%d 组）" % len(grade_cases), same)

    same = True
    for v, kw in safe_cases:
        same &= gr_mod._safe_int(v, **kw) == srv._safe_int(v, **kw)
    check("模块版与部署版 _safe_int 等价（%d 组）" % len(safe_cases), same)

    check("WRITE_TYPES 口径一致", gr_mod.WRITE_TYPES == srv.WRITE_TYPES == ("write_cn", "write_en"))

    bad = [n for n, ok in CHECKS if not ok]
    if bad:
        print("SERVER-INLINE-FAIL: %s" % ", ".join(bad))
        return 1
    print("SERVER-INLINE-OK 全绿 ✅")
    return 0


if __name__ == "__main__":
    sys.exit(main())
