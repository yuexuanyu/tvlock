#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
题库工程（2.2）· 把「程序化算术」降级成口算热身，其余换成情境应用题

问题（来自产品复盘）：
    1.x 的数学题几乎全是「45 + 28 = ?」这种裸算式，孩子答得再多也只是练计算，
    跟「在电视上看动画片要付出一点学习成本」这个产品意图不匹配——它不产生
    「我学会了」的感觉，只产生「我又被卡住了」的感觉。

这次改什么：
    - 给每道题打 type：drill（口算）/ applied（情境应用）/ language（语文英语）
    - 数学里 drill 占比压到 20% 以内，其余用情境应用题补足
    - 每个 (年级, 册) 补到 TARGET_PER_BOOK 道
    - 语文英语**不凑数**：宁可少而准（用户原话），只做分类与单元标注

怎么跑：
    python3 tools/build_bank.py --dry-run     # 只报告，不写文件
    python3 tools/build_bank.py               # 写入 assets/questions.json
    python3 tools/build_bank.py --target 200  # 改每册目标

设计上的两个取舍：
    1. 情境题用「模板 + 随机数值」生成。同一个模板会产出几十道题，读起来是
       「买苹果/买铅笔/分糖果」同一类情境的不同数值。这是刻意的：小学应用题的
       练习本质就是这样（一本练习册里 40 道同类型题），而随机数值保证了答案
       不重复、孩子不能靠记答案。
    2. 选项由正确答案 + 3 个「合理错解」构成（进/退位错、单位错、运算错），
       不是随机数字——随机数字会让正确答案明显偏大/偏小，孩子靠猜也能对。
"""

import argparse
import hashlib
import json
import os
import random
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
BANK = os.path.join(HERE, "..", "KioskLauncher", "app", "src", "main", "assets", "questions.json")

GRADES = ["一年级", "二年级", "三年级", "四年级", "五年级", "六年级"]
TERMS = ["上册", "下册"]

# 裸算式：只有数字、运算符、等号、问号
DRILL_RE = re.compile(r"^[\d\s.+\-×÷*/()（）=＝?？]+$")


# ────────────────────────── 情境题模板 ──────────────────────────
# 每个模板签名： fn(rng) -> (stem, correct, [3 个错解], explanation)
# 数值范围按年级递进，避免一年级出现三位数乘除法。

# 非数值答案（如 8:30）没法靠 ±1 补错解时的兜底干扰项。
# 这三个是中文试卷里真实存在的干扰项，不是凑数——孩子要能判断「条件不足」本身也是一种能力。
FILLER = ["无法确定", "以上都不对", "条件不足"]


def _opts(correct, wrongs):
    """正确答案 + 恰好 3 个互不相同的错解。

    必须凑够 3 个：只有 3 个选项（1 正确 + 2 干扰）时孩子瞎猜的命中率从 25% 升到 33%，
    而 2 个选项（判断题）更是 50%。生成的题一律 4 选 1，不给运气留空间。
    """
    out = []
    seen = {correct}
    for w in wrongs:
        if w not in seen and len(out) < 3:
            out.append(w)
            seen.add(w)

    # 数值答案：用邻近值补（+1/-1/+2…），保持「看起来都像答案」
    numeric = None
    try:
        numeric = float(correct)
    except (TypeError, ValueError):
        numeric = None
    step = 1
    while numeric is not None and len(out) < 3 and step <= 50:
        for cand in ("%g" % (numeric + step), "%g" % (numeric - step)):
            if cand not in seen and len(out) < 3:
                out.append(cand)
                seen.add(cand)
        step += 1

    # 非数值答案：用固定干扰项兜底
    for f in FILLER:
        if len(out) >= 3:
            break
        if f not in seen:
            out.append(f)
            seen.add(f)
    return out


def t_add_goods(rng, hi=20, unit="颗"):
    a, b = rng.randint(3, hi - 3), rng.randint(2, hi - a)
    ans = a + b
    return (f"小明有 {a} {unit}糖，妈妈又给了他 {b} {unit}，现在一共有多少{unit}？",
            str(ans), [str(ans - 1), str(ans + 1), str(a + b + 10)],
            f"{a} + {b} = {ans}，个位相加满十要向十位进 1。")


def t_share(rng, hi=30, unit="块"):
    total = rng.randint(6, hi)
    parts = rng.choice([2, 3, 4])
    if total % parts:
        total = parts * rng.randint(2, hi // parts)
    ans = total // parts
    return (f"{total} {unit}饼干平均分给 {parts} 个小朋友，每人分到几{unit}？",
            str(ans), [str(ans + 1), str(ans - 1), str(total - parts)],
            f"{total} ÷ {parts} = {ans}，想乘法口诀：{parts} × {ans} = {total}。")


def t_multi_box(rng, a_hi=9, b_hi=9, unit="支"):
    a, b = rng.randint(2, a_hi), rng.randint(2, b_hi)
    ans = a * b
    return (f"每盒铅笔有 {a} {unit}，{b} 盒一共有多少{unit}？",
            str(ans), [str(a + b), str(ans + a), str(ans - b)],
            f"{a} × {b} = {ans}，口诀「{a}乘{b}得{ans}」。")


def t_change(rng, budget=50):
    price = rng.randint(3, 19)
    count = rng.randint(2, 4)
    cost = price * count
    pay = budget if cost < budget else cost + rng.randint(1, 9)
    ans = pay - cost
    return (f"一支笔 {price} 元，买 {count} 支，付了 {pay} 元，应找回多少元？",
            str(ans), [str(cost), str(ans + price), str(pay - price)],
            f"先算总价 {price} × {count} = {cost} 元，再算找零 {pay} - {cost} = {ans} 元。")


def t_perimeter(rng, hi=30):
    a, b = rng.randint(3, hi), rng.randint(2, hi)
    ans = 2 * (a + b)
    return (f"一个长方形花坛，长 {a} 米，宽 {b} 米，它的周长是多少米？",
            str(ans), [str(a + b), str(a * b), str(ans + 2)],
            f"长方形周长 =（长 + 宽）× 2 =（{a} + {b}）× 2 = {ans} 米。")


def t_elapsed(rng):
    h1 = rng.randint(7, 10)
    m1 = rng.choice([0, 10, 20, 30])
    dur = rng.choice([30, 40, 45, 60, 90])
    total = h1 * 60 + m1 + dur
    h2, m2 = total // 60, total % 60
    return (f"小明 {h1}:{m1:02d} 开始写作业，写了 {dur} 分钟，几点写完？",
            f"{h2}:{m2:02d}",
            [f"{h2}:{(m2 + 10) % 60:02d}", f"{h1}:{(m1 + dur) % 60:02d}", f"{h2 + 1}:{m2:02d}"],
            f"{dur} 分钟 = {dur // 60} 小时 {dur % 60} 分，"
            f"{h1}:{m1:02d} 加上后是 {h2}:{m2:02d}。")


def t_area(rng, hi=20):
    a, b = rng.randint(3, hi), rng.randint(2, hi)
    ans = a * b
    return (f"一块长方形菜地长 {a} 米、宽 {b} 米，面积是多少平方米？",
            str(ans), [str(2 * (a + b)), str(ans + a), str(a + b)],
            f"长方形面积 = 长 × 宽 = {a} × {b} = {ans} 平方米。")


def t_unit_price(rng):
    price = round(rng.uniform(1.5, 9.5), 1)
    n = rng.randint(2, 6)
    ans = round(price * n, 2)
    s = ("%g" % ans)
    return (f"苹果每千克 {'%g' % price} 元，买 {n} 千克要多少钱？",
            s, ["%g" % round(price + n, 2), "%g" % round(ans + price, 2), "%g" % round(ans / n, 2)],
            f"总价 = 单价 × 数量 = {'%g' % price} × {n} = {s} 元。")


def t_percent(rng):
    total = rng.choice([40, 50, 60, 80, 100, 120, 150, 200, 240, 300])
    pct = rng.choice([10, 15, 20, 25, 30, 40, 50, 60, 75, 80])
    ans = total * pct // 100
    return (f"一件衣服原价 {total} 元，打 {100 - pct} 折（降价 {pct}%），现价多少元？",
            str(ans), [str(total - pct), str(total + ans), str(total * pct // 10)],
            f"降价 {pct}% 就是便宜了 {total} × {pct}% = {total * pct // 100} 元，"
            f"现价 {total} - {total * pct // 100} = {ans} 元。")


def t_circle(rng):
    r = rng.randint(2, 20)
    ans = round(2 * 3.14 * r, 2)
    s = "%g" % ans
    return (f"一个圆形花坛半径 {r} 米，绕它走一圈是多少米？（π 取 3.14）",
            s, ["%g" % round(3.14 * r * r, 2), "%g" % round(3.14 * r, 2), "%g" % round(2 * 3.14 * r + r, 2)],
            f"圆的周长 = 2πr = 2 × 3.14 × {r} = {s} 米。")


def t_fraction_of(rng):
    den = rng.choice([3, 4, 5, 6, 7, 8, 9, 10])
    num = rng.randint(1, den - 1)
    total = den * rng.randint(2, 15)
    ans = total * num // den
    return (f"一本书共 {total} 页，小明看了全书的 {num}/{den}，看了多少页？",
            str(ans), [str(total // den), str(total - ans), str(ans + num)],
            f"求一个数的几分之几用乘法：{total} × {num}/{den} = {ans} 页。")


def t_ratio(rng):
    a, b = rng.randint(1, 7), rng.randint(1, 7)
    if a == b:
        b += 1
    k = rng.randint(2, 15)
    ans = a * k
    return (f"果汁和水的比是 {a}:{b}，现在有 {b * k} 毫升水，需要多少毫升果汁？",
            str(ans), [str(b * k), str(a + b), str(ans + k)],
            f"比是 {a}:{b}，水是 {b} 份共 {b * k} 毫升，一份 {k} 毫升，"
            f"果汁 {a} 份就是 {a} × {k} = {ans} 毫升。")


def t_equation(rng):
    x = rng.randint(3, 20)
    add = rng.randint(2, 30)
    ans = x
    return (f"解方程：x + {add} = {x + add}，x 是多少？",
            str(ans), [str(ans + add), str(x + add), str(ans - 1)],
            f"两边同时减去 {add}：x = {x + add} - {add} = {ans}。")


def t_more_less(rng, hi=20):
    a = rng.randint(5, hi)
    b = rng.randint(1, a - 1)
    ans = a - b
    return (f"小红折了 {a} 只纸鹤，小刚比小红少折 {b} 只，小刚折了多少只？",
            str(ans), [str(a + b), str(b), str(ans + 1)],
            f"比…少就用减法：{a} - {b} = {ans} 只。")


def t_queue(rng, hi=20):
    n = rng.randint(4, hi)
    k = rng.randint(2, n - 1)
    ans = n - k + 1
    return (f"排队做操，小明前面有 {k - 1} 个人，这一队一共 {n} 个人，小明排第几？",
            str(ans), [str(k), str(n - k), str(ans + 1)],
            f"前面 {k - 1} 人，小明就是第 {k - 1} + 1 = {ans} 个。")


def t_clock(rng):
    h = rng.randint(1, 12)
    m = rng.choice([0, 30])
    text = f"{h} 点" + ("半" if m == 30 else "整")
    ans = f"{h}:{m:02d}"
    return (f"钟面上时针指在 {h} 和 {h + 1 if h < 12 else 1} 之间，分针指着 {'6' if m else '12'}，是几点？",
            ans, [f"{h}:{'00' if m else '30'}", f"{h + 1 if h < 12 else 1}:{m:02d}", f"{h}:15"],
            f"分针指 12 是整点，指 6 是半点，所以是 {text}，写成 {ans}。")


def t_money(rng):
    a = rng.choice([1, 2, 3, 4, 5, 8, 10])
    b = rng.choice([1, 2, 3, 5, 6])
    ans = a * 10 + b          # ⚠ 不是 a + b：1 元 = 10 角，这是本题唯一的坑
    return (f"小明有 {a} 元 {b} 角，合起来是多少角？",
            str(ans), [str(a + b), str(a * 10), str(ans + 10)],
            f"1 元 = 10 角，{a} 元 = {a * 10} 角，{a * 10} + {b} = {ans} 角。")


def t_speed(rng):
    v = rng.choice([40, 50, 60, 70, 80])
    t = rng.randint(2, 6)
    ans = v * t
    return (f"一辆汽车每小时行 {v} 千米，{t} 小时行多少千米？",
            str(ans), [str(v + t), str(v * (t + 1)), str(ans // 2)],
            f"路程 = 速度 × 时间 = {v} × {t} = {ans} 千米。")


def t_average(rng):
    n = rng.randint(3, 5)
    base = rng.randint(70, 95)
    vals = [base + rng.randint(-6, 6) for _ in range(n)]
    s = sum(vals)
    if s % n:
        vals[0] += n - s % n
        s = sum(vals)
    ans = s // n
    return (f"{n} 次测验的成绩分别是 {'、'.join(map(str, vals))} 分，平均分是多少？",
            str(ans), [str(ans + 1), str(ans - 2), str(s)],
            f"平均数 = 总数 ÷ 个数 = {s} ÷ {n} = {ans} 分。")


def t_volume(rng):
    a, b, h = rng.randint(2, 15), rng.randint(2, 15), rng.randint(2, 15)
    ans = a * b * h
    return (f"一个长方体木箱，长 {a} 分米、宽 {b} 分米、高 {h} 分米，体积是多少立方分米？",
            str(ans), [str(a * b), str(2 * (a * b + a * h + b * h)), str(ans + a)],
            f"长方体体积 = 长 × 宽 × 高 = {a} × {b} × {h} = {ans} 立方分米。")


# 每个年级每个学期配 4 个模板（2.2 第一批）。数值范围随年级递进。
TEMPLATES = {
    ("一年级", "上册"): [
        ("20以内加法", lambda r: t_add_goods(r, 10)), ("平均分", t_share),
        ("比多比少", t_more_less), ("排队问题", t_queue),
        ("认识时间", t_clock), ("元角分", t_money),
        ("20以内加法", lambda r: t_add_goods(r, 20, "个")), ("认识时间", t_clock)],
    ("一年级", "下册"): [
        ("100以内加法", lambda r: t_add_goods(r, 100, "本")), ("平均分", t_share),
        ("购物与找零", t_change), ("比多比少", t_more_less),
        ("排队问题", t_queue), ("认识时间", t_clock),
        ("元角分", t_money), ("100以内加法", lambda r: t_add_goods(r, 50, "元"))],
    ("二年级", "上册"): [
        ("表内乘法", t_multi_box), ("购物与找零", t_change),
        ("100以内加法", lambda r: t_add_goods(r, 100, "元")), ("平均分", t_share),
        ("比多比少", t_more_less), ("排队问题", t_queue),
        ("认识时间", t_clock), ("元角分", t_money)],
    ("二年级", "下册"): [
        ("表内乘法", t_multi_box), ("购物与找零", t_change),
        ("经过时间", t_elapsed), ("平均分", t_share),
        ("元角分", t_money), ("排队问题", t_queue),
        ("表内乘法", lambda r: t_multi_box(r, 9, 9, "张")), ("比多比少", t_more_less)],
    ("三年级", "上册"): [
        ("两位数乘法", lambda r: t_multi_box(r, 9, 9, "本")), ("长方形周长", t_perimeter),
        ("经过时间", t_elapsed), ("购物与找零", t_change),
        ("平均数", t_average), ("元角分", t_money),
        ("比多比少", t_more_less), ("排队问题", t_queue)],
    ("三年级", "下册"): [
        ("长方形周长", t_perimeter), ("长方形面积", t_area),
        ("经过时间", t_elapsed), ("两位数乘法", lambda r: t_multi_box(r, 9, 12, "个")),
        ("平均数", t_average), ("速度时间路程", t_speed),
        ("购物与找零", t_change), ("平均分", t_share)],
    ("四年级", "上册"): [
        ("长方形面积", t_area), ("长方形周长", t_perimeter),
        ("经过时间", t_elapsed), ("三位数乘法", lambda r: t_multi_box(r, 12, 12, "千克")),
        ("平均数", t_average), ("速度时间路程", t_speed),
        ("购物与找零", t_change), ("小数乘法", t_unit_price)],
    ("四年级", "下册"): [
        ("长方形面积", t_area), ("小数乘法", t_unit_price),
        ("经过时间", t_elapsed), ("长方形周长", t_perimeter),
        ("平均数", t_average), ("速度时间路程", t_speed),
        ("简易方程", t_equation), ("三位数乘法", t_multi_box)],
    ("五年级", "上册"): [
        ("小数乘法", t_unit_price), ("长方形面积", t_area),
        ("简易方程", t_equation), ("分数应用", t_fraction_of),
        ("平均数", t_average), ("速度时间路程", t_speed),
        ("长方形周长", t_perimeter), ("购物与找零", t_change)],
    ("五年级", "下册"): [
        ("小数乘法", t_unit_price), ("分数应用", t_fraction_of),
        ("简易方程", t_equation), ("长方形面积", t_area),
        ("长方体体积", t_volume), ("速度时间路程", t_speed),
        ("平均数", t_average), ("比与比例", t_ratio)],
    ("六年级", "上册"): [
        ("分数应用", t_fraction_of), ("百分数", t_percent),
        ("圆的周长", t_circle), ("比与比例", t_ratio),
        ("长方体体积", t_volume), ("速度时间路程", t_speed),
        ("平均数", t_average), ("简易方程", t_equation)],
    ("六年级", "下册"): [
        ("百分数", t_percent), ("圆的周长", t_circle),
        ("比与比例", t_ratio), ("分数应用", t_fraction_of),
        ("长方体体积", t_volume), ("速度时间路程", t_speed),
        ("平均数", t_average), ("小数乘法", t_unit_price)],
}

KNOWLEDGE = {
    "一年级": "20以内加减法",
    "二年级": "表内乘除法",
    "三年级": "周长与经过时间",
    "四年级": "面积与总价",
    "五年级": "小数与分数",
    "六年级": "百分数与圆",
}


def is_drill(q):
    stem = (q.get("stem") or "").strip()
    return q.get("subject") == "数学" and bool(DRILL_RE.match(stem)) and not re.search(r"[\u4e00-\u9fff]", stem)


def build(target_per_book, seed=20261106, variants_per_template=40):
    with open(BANK, "r", encoding="utf-8") as f:
        items = json.load(f)

    # 分类
    for q in items:
        if q.get("subject") != "数学":
            q["type"] = "language"
        elif is_drill(q):
            q["type"] = "drill"
        else:
            q["type"] = "applied"

    rng = random.Random(seed)
    by_book = {}
    for q in items:
        by_book.setdefault((q.get("grade"), q.get("term")), []).append(q)

    added = 0
    report = []
    for grade in GRADES:
        for term in TERMS:
            book = by_book.setdefault((grade, term), [])
            drills = [q for q in book if q.get("type") == "drill"]
            others = [q for q in book if q.get("type") != "drill"]

            # 先按「口算最多占 20%」反推情境题该有多少，再生成——
            # 顺序不能反：先保口算再补情境，会出现「情境题被口算挤掉」或「口算超配额」。
            # 口算配额取「20% 上限」与「实际有多少口算题」的较小值：
            # 六年级一道裸算式都没有，若仍按 40 道预留，就会出现「为了留位置给不存在的题，
            # 硬生生少 40 道」的窟窿。
            allowed_drill = min(max(1, int(target_per_book * 0.2)), len(drills))
            target_applied = max(1, target_per_book - allowed_drill)
            drills.sort(key=lambda q: len(q.get("stem", "")))   # 题干最短的留下，短=更像热身
            kept_drills = drills[:allowed_drill]

            need = target_applied - len(others)
            new = []
            if need > 0:
                tpls = TEMPLATES.get((grade, term)) or []
                if tpls:
                    seen = {q.get("stem") for q in others}
                    guard = 0
                    # 轮转下标必须用独立的 attempt，不能写 len(new)：
                    # 一旦某个模板的数值空间被抽干（新题不再增长），len(new) 就冻住，
                    # 于是永远只试同一个模板、永远抽不出新题——这里踩过，别改回去。
                    attempt = 0
                    while len(new) < need and guard < need * 40:
                        guard += 1
                        kp, tpl = tpls[attempt % len(tpls)]
                        attempt += 1
                        try:
                            stem, correct, wrongs, exp = tpl(rng)
                        except Exception:
                            continue
                        if stem in seen:
                            continue
                        seen.add(stem)
                        opts = _opts(correct, wrongs) + [correct]
                        rng.shuffle(opts)
                        new.append({
                            "id": "app%04d" % (added + len(new) + 1),
                            "subject": "数学",
                            "grade": grade,
                            "term": term,
                            "order": rng.randint(1, 8),
                            "knowledge_point": kp,
                            "stem": stem,
                            "options": opts,
                            "answer": opts.index(correct),
                            "explanation": exp,
                            "type": "applied",
                        })
            added += len(new)
            total_applied = len(others) + len(new)
            # 最后再卡一次：口算不能超过最终总量的 20%（含刚生成的情境题）
            drill_cap = min(len(kept_drills), int(total_applied * 0.25))
            kept_drills = kept_drills[:drill_cap]
            by_book[(grade, term)] = others + kept_drills + new
            report.append((grade, term, len(others), len(kept_drills), len(new),
                           total_applied + len(kept_drills)))

    out = []
    for grade in GRADES:
        for term in TERMS:
            out.extend(by_book.get((grade, term), []))

    # 去重按「年级 + 册 + 题干」：同一道题出现在一年级上册和下册是可以接受的
    # （不同学期本来就会重复练），但同一册里重复就是 bug。
    seen = set()
    deduped = []
    for q in out:
        key = hashlib.md5(("%s|%s|%s" % (q.get("grade"), q.get("term"),
                                         q.get("stem"))).encode()).hexdigest()
        if key in seen:
            continue
        seen.add(key)
        deduped.append(q)

    return items, deduped, report, added


def check():
    """题库体检：结构、答案一致性、同册重复、分布。改完题库必须跑一遍。"""
    with open(BANK, "r", encoding="utf-8") as f:
        items = json.load(f)
    problems = []
    for q in items:
        o = q.get("options") or []
        if len(o) not in (2, 4):
            problems.append("%s 选项数 %d" % (q.get("id"), len(o)))
        elif len(set(o)) != len(o):
            problems.append("%s 选项重复" % q.get("id"))
        elif not (0 <= q.get("answer", -1) < len(o)):
            problems.append("%s 答案下标越界" % q.get("id"))
        elif not (q.get("stem") or "").strip():
            problems.append("%s 题干为空" % q.get("id"))
    gen = [q for q in items if str(q.get("id", "")).startswith("app")]
    for q in gen:
        if q["options"][q["answer"]] not in (q.get("explanation") or ""):
            problems.append("%s 讲解里没有正确答案" % q["id"])

    seen = {}
    dup = 0
    for q in items:
        k = (q.get("grade"), q.get("term"), q.get("stem"))
        if k in seen:
            dup += 1
        seen[k] = 1

    from collections import Counter
    c = Counter((q.get("grade"), q.get("term")) for q in items)
    types = Counter(q.get("type") for q in items)
    drill_ratio = types.get("drill", 0) * 100.0 / max(1, len(items))

    print("总题数：%d　生成题：%d" % (len(items), len(gen)))
    print("类型：%s" % dict(types))
    print("口算占比：%.1f%%" % drill_ratio)
    print("最小册题量：%d　最大：%d" % (min(c.values()) if c else 0, max(c.values()) if c else 0))
    print("同册重复题干：%d" % dup)
    if problems:
        print("结构问题 %d 条：" % len(problems))
        for one in problems[:10]:
            print("  " + one)
        return 1
    if drill_ratio > 20.0:
        print("口算占比超过 20%")
        return 1
    print("体检通过")
    return 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--target", type=int, default=200, help="每个 (年级, 册) 的目标题量")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--check", action="store_true", help="只体检已写入的题库")
    a = ap.parse_args()

    if a.check:
        return check()

    before, after, report, added = build(a.target)

    print("年级　册　　原有非口算　保留口算　新生成　合计")
    for r in report:
        print("%-5s %-3s %8d %9d %7d %5d" % r)
    print()
    print("题量：%d → %d（新增 %d，去重后）" % (len(before), len(after), added))
    drill = sum(1 for q in after if q.get("type") == "drill")
    print("口算占比：%.1f%%（目标 ≤ 20%%）" % (drill * 100.0 / max(1, len(after))))
    short = [r for r in report if r[5] < a.target]
    if short:
        print("未达 %d 道的册：%s" % (a.target, "、".join("%s%s(%d)" % (r[0], r[1], r[5]) for r in short)))

    if a.dry_run:
        return 0
    with open(BANK, "w", encoding="utf-8") as f:
        json.dump(after, f, ensure_ascii=False, indent=1)
    print("已写入 %s（%.0f KB）" % (BANK, os.path.getsize(BANK) / 1024))
    return 0


if __name__ == "__main__":
    sys.exit(main())
