#!/usr/bin/env python3
"""P5b 前置 golden-vector：勋章 / 知识点复习分 / 订阅提示 纯函数行为锁定。

策略与 test_grading.py 相同 —— 先锁定**当前真实行为**，再抽取到内联模块。
抽取后本测试应保持全绿，证明「模块化 → 内联回单文件」不改变线上口径。

注意：这些函数全部只读入参、无 I/O、无全局可变状态（sub_notice 只读 NOTICE_DAYS
与 _fmt_date），是继 SVG / 判分之后第三批低风险抽取候选。
"""
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "server"))
import remote_server as srv  # noqa: E402

CHECKS = []


def check(name, got, want):
    ok = got == want
    CHECKS.append(ok)
    print("  %s %-52s got=%r want=%r" % ("✓" if ok else "✗", name, got, want) if not ok
          else "  ✓ %s" % name)


def main():
    # 1. badges_of：7 枚勋章，按 cleared / total_stars / best_streak 授予
    print("badges_of:")
    for cleared, stars, streak, want_keys in [
        (0, 0, 0, set()),
        (1, 3, 1, {"first", "perfect"}),
        (10, 20, 3, {"first", "ten", "star15", "boss", "perfect"}),
        (30, 60, 7, {"first", "ten", "thirty", "star15", "star45", "boss", "perfect"}),
    ]:
        got = {b["key"] for b in srv.badges_of(cleared, stars, streak) if b["got"]}
        check("badges_of(%d,%d,%d)" % (cleared, stars, streak), got, want_keys)
    # 每枚都必须有 hint（4.1.3 家长端「怎么解锁」）
    all_badges = srv.badges_of(30, 60, 7)
    check("badges 数量=7", len(all_badges), 7)
    check("badges 全带 hint", all(bool(b.get("hint")) and bool(b.get("name")) and bool(b.get("icon"))
                                  for b in all_badges), True)

    # 2. kp_due_score：错得多 / 久未见 / 盒子低 → 分数高
    print("kp_due_score:")
    check("kp_due_score(None)", srv.kp_due_score(None, 1000000), 0.0)
    row = {"wrong_cnt": 2, "right_cnt": 1, "box": 1, "due_at": 0}
    check("kp_due_score(错2对1盒1无到期)", round(srv.kp_due_score(row, 1000000), 2), 16.25)
    row2 = {"wrong_cnt": 0, "right_cnt": 5, "box": 5, "due_at": 1000000}
    check("kp_due_score(全对盒满刚复习)", round(srv.kp_due_score(row2, 1000000), 2), 0.5)

    # 3. remote_allowed：只有 active / grace 允许
    print("remote_allowed:")
    for sub, want in [
        (None, False), ({}, False), ({"state": "active"}, True),
        ({"state": "grace"}, True), ({"state": "expired"}, False),
        ({"state": "free"}, False),
    ]:
        check("remote_allowed(%r)" % (sub,), srv.remote_allowed(sub), want)

    # 4. sub_notice：只描述「不在家暂时看不了」，不写威胁式催费
    print("sub_notice:")
    exp = 1000000
    cases = [
        ("free", 0, 0, "远程看护还没有开通"),
        ("active", 1, 0, "远程看护将于"),
        ("active", srv.NOTICE_DAYS + 5, 0, ""),
        ("grace", 0, 3, "还有 3 天宽限期"),
        ("expired", 0, 0, "输入兑换码即可恢复"),
    ]
    for st, dl, gl, frag in cases:
        sub = {"state": st, "expires_at": exp, "days_left": dl, "grace_left": gl}
        got = srv.sub_notice(sub)
        check("sub_notice(%s,%d,%d) 含%r" % (st, dl, gl, frag), frag in got, True)
    # 禁用词：通知里不能出现「已停用」「立即续费」
    bad = srv.sub_notice({"state": "expired", "expires_at": exp, "days_left": 0, "grace_left": 0})
    check("sub_notice 无威胁式催费词", ("立即续费" not in bad and "已停用" not in bad), True)

    bad_n = len([x for x in CHECKS if not x])
    if bad_n:
        print("PROGRESS-GOLDEN-FAIL %d/%d" % (bad_n, len(CHECKS)))
        return 1
    print("PROGRESS-GOLDEN-OK %d/%d 全绿 ✅" % (len(CHECKS), len(CHECKS)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
