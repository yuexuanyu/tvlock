#!/usr/bin/env python3
"""P5b 内联机制护栏：模块 payload 与部署单文件逐字节一致 + SVG / 判分 / 勋章订阅纯函数功能等价。

验证三件事：
  1. tools/build_server.py --check：模块 payload 与 remote_server.py 内联区一致（无漂移）。
  2. 模块可独立 import 且 diagram_for / 判分 / 勋章订阅函数可运行（开发态真相源本身是活代码）。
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
    "progress": os.path.join(ROOT, "server", "modules", "progress.py"),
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
    pg_mod = load(MODULES["progress"], "progress_mod")
    for fn in ("badges_of", "kp_due_score", "remote_allowed", "_fmt_date", "sub_notice"):
        check("模块 progress.%s 可调用" % fn, callable(getattr(pg_mod, fn, None)))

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

    # 5. progress 功能等价（口径与 server/test_progress.py golden 一致，不改期望值）
    # NOTICE_DAYS 随 payload 搬迁：模块版与部署版同值，测试 srv.NOTICE_DAYS 口径不变。
    check("NOTICE_DAYS 口径一致", pg_mod.NOTICE_DAYS == srv.NOTICE_DAYS == 15)

    badge_cases = [(0, 0, 0), (1, 3, 1), (10, 20, 3), (30, 60, 7), (5, 45, 0)]
    same = True
    for cleared, stars, streak in badge_cases:
        same &= pg_mod.badges_of(cleared, stars, streak) == srv.badges_of(cleared, stars, streak)
    check("模块版与部署版 badges_of 等价（%d 组）" % len(badge_cases), same)

    score_rows = [
        (None, 1000000),
        ({"wrong_cnt": 2, "right_cnt": 1, "box": 1, "due_at": 0}, 1000000),
        ({"wrong_cnt": 0, "right_cnt": 5, "box": 5, "due_at": 1000000}, 1000000),
        ({"wrong_cnt": 3, "right_cnt": 0, "box": 0, "due_at": 900000}, 1000000),
    ]
    same = True
    for row, now in score_rows:
        same &= pg_mod.kp_due_score(row, now) == srv.kp_due_score(row, now)
    check("模块版与部署版 kp_due_score 等价（%d 组）" % len(score_rows), same)

    sub_cases = [None, {}, {"state": "active"}, {"state": "grace"},
                 {"state": "expired"}, {"state": "free"}, {"state": "banned"}]
    same = True
    for sub in sub_cases:
        same &= pg_mod.remote_allowed(sub) == srv.remote_allowed(sub)
    check("模块版与部署版 remote_allowed 等价（%d 组）" % len(sub_cases), same)

    ts_cases = [0, 1000000, 1600000000]
    same = True
    for ts in ts_cases:
        same &= pg_mod._fmt_date(ts) == srv._fmt_date(ts)
    check("模块版与部署版 _fmt_date 等价（%d 组）" % len(ts_cases), same)

    notice_cases = [
        None,
        {"state": "free", "expires_at": 1000000, "days_left": 0, "grace_left": 0},
        {"state": "active", "expires_at": 1000000, "days_left": 1, "grace_left": 0},
        {"state": "active", "expires_at": 1000000, "days_left": 16, "grace_left": 0},
        {"state": "grace", "expires_at": 1000000, "days_left": 0, "grace_left": 3},
        {"state": "expired", "expires_at": 1000000, "days_left": 0, "grace_left": 0},
        {"state": "banned", "expires_at": 1000000, "days_left": 0, "grace_left": 0},
        {"state": "active", "expires_at": 0, "days_left": 15, "grace_left": 0},
    ]
    same = True
    for sub in notice_cases:
        same &= pg_mod.sub_notice(sub) == srv.sub_notice(sub)
    check("模块版与部署版 sub_notice 等价（%d 组）" % len(notice_cases), same)

    bad = [n for n, ok in CHECKS if not ok]
    if bad:
        print("SERVER-INLINE-FAIL: %s" % ", ".join(bad))
        return 1
    print("SERVER-INLINE-OK 全绿 ✅")
    return 0


if __name__ == "__main__":
    sys.exit(main())
