#!/usr/bin/env python3
"""判分纯函数 golden-vector（P5b「先测试后拆分」第一步）。

锁定 stars_of / normalize_answer_text / is_write_qtype / grade_write / _safe_int
的行为。这些函数是服务端权威判分口径，answer 端点与 submit 共用；
一旦 P5b 把它们搬到 server/domain/grading.py，本测试确保逐字节行为不变。
与 e2e/qa 独立，可单独跑。
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import remote_server as srv

fails = []


def check(name, got, want):
    ok = got == want
    print(("  ✓ " if ok else "  ✗ ") + name + ("" if ok else "  got=%r want=%r" % (got, want)))
    if not ok:
        fails.append(name)


print("== stars_of（4题星级）==")
# 口径：correct==total→3★；correct*4>=total*3→2★；correct*2>=total→1★；否则0★
for correct, total, want in [
    (4, 4, 3), (3, 4, 2), (2, 4, 1), (1, 4, 0), (0, 4, 0),
    (10, 10, 3), (7, 10, 1), (5, 10, 1), (4, 10, 0), (3, 10, 0),
    (0, 0, 0), (0, -1, 0), (5, 5, 3), (1, 1, 3),
]:
    check("stars_of(%d,%d)" % (correct, total), srv.stars_of(correct, total), want)

print("== normalize_answer_text（书写归一化）==")
for src, want in [
    (None, ""), ("", ""), ("  你好，世界！  ", "你好世界"),
    ("ＡＢＣ", "abc"), ("Hello World!", "helloworld"),
    ("1、2。3", "123"), ("《三字经》", "三字经"),
    ("can't", "cant"), ("　ａ　ｂ　", "ab"),
]:
    check("normalize(%r)" % src, srv.normalize_answer_text(src), want)

print("== is_write_qtype ==")
for qt, want in [("write_cn", True), ("write_en", True), ("choice", False),
                 ("", False), (None, False), ("WRITE_CN", False)]:
    check("is_write_qtype(%r)" % qt, srv.is_write_qtype(qt), want)

print("== grade_write（书写判分）==")
# 阈值 0.86：单字符错 ratio=0.8→False；单字符缺/多 ratio≈0.889→True
cases = [
    ("apple", "apple", True), ("Apple", "apple", True),
    ("  apple  ", "apple", True), ("appIe", "apple", False),  # 归一化 appie vs apple，0.8 → False
    ("aple", "apple", True),                                   # 1 删字 ratio≈0.889 → True
    ("apxle", "apple", False),                                 # 1 替换 ratio 0.8 → False
    ("appl", "apple", True),                                   # 1 缺字 ratio≈0.889 → True
    ("你好", "你好", True), ("你 好！", "你好", True),
    ("你坏", "你好", False),                                   # 中文不容错
    ("", "apple", False), ("apple", "", False),
    ("中文abc", "abc", False),
]
for sub, exp, want in cases:
    check("grade_write(%r,%r)" % (sub, exp), srv.grade_write(sub, exp), want)

print("== _safe_int（脏输入）==")
for v, kw, want in [
    (None, {}, 0), ("", {}, 0), ("abc", {}, 0), ("12", {}, 12),
    ("-5", {"lo": 0}, 0), ("99", {"hi": 10}, 10),
    ("3.7", {}, 0), (0, {"default": 7}, 0), ("", {"default": 7}, 7),
    ("50", {"lo": 0, "hi": 100}, 50),
]:
    check("_safe_int(%r,%r)" % (v, kw), srv._safe_int(v, **kw), want)

print()
if fails:
    print("失败 %d 项: %s" % (len(fails), fails))
    sys.exit(1)
print("GRADING-GOLDEN-OK 全绿 ✅")
