#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""离线生成学习模块内容（知守 · TV 学习模块 · 教-练-记闭环）。

来源只有本机既有资产，全程不联网、不调用任何大模型：
  1) KioskLauncher/app/src/main/assets/questions.json —— 题库（知识点、题面、解析）；
  2) KioskLauncher/app/src/main/assets/quiz_templates.json —— 模板讲解（数学为主）；
  3) server/modules/diagram_svg.anim_for(q) —— 例题分步动画（与服务端同一份生成逻辑）。

产出 KioskLauncher/app/src/main/assets/learn_content.json，TV 端 LearnActivity 直接读，
不再依赖服务端。每个知识点条目：
  teach     —— 知识点讲解（模板 explain 优先，否则用例题解析，附练习提示）；
  example   —— 例题（完整题面 + 解析 + anim 动画数据；无动画则 anim=null）；
  practice  —— 变式练习题 id 列表（优先同知识点，不足时按同年级/同科目补齐）。

纯标准库 + 复用 diagram_svg，确定性输出（固定种子，重复运行字节一致）。
"""
import json
import os
import random
import sys
import unicodedata

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BANK = os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "assets", "questions.json")
TEMPLATES = os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "assets", "quiz_templates.json")
OUT = os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "assets", "learn_content.json")

sys.path.insert(0, os.path.join(ROOT, "server"))
from modules.diagram_svg import anim_for  # noqa: E402

VERSION = 1
SEED = 20261223
PRACTICE_PER_KP = 4
SUBJECTS = ["数学", "语文", "英语"]


def _load(path):
    with open(path, "r", encoding="utf-8") as fh:
        return json.load(fh)


def _clean_kp(name):
    """把知识点名压成可比对的稳定形式：去空白、去全角括号、小写。"""
    if not name:
        return ""
    s = unicodedata.normalize("NFKC", str(name))
    s = "".join(ch for ch in s if not ch.isspace() and ch not in "（）()【】[]《》<>、,，。.")
    return s.lower()


def _is_valid(q):
    opts = q.get("options") or []
    ans = q.get("answer", -1)
    return isinstance(ans, int) and 0 <= ans < len(opts) and len(opts) >= 2 and bool(q.get("stem"))


def _explanation(q):
    return (q.get("explanation") or q.get("tip") or "").strip()


def _template_explain(subject, kp, templates):
    """按科目+知识点找模板讲解：先精确，再包含（如 购物找零 ↔ 购物与找零）。"""
    want = _clean_kp(kp)
    for t in templates:
        if t.get("subject") != subject:
            continue
        if _clean_kp(t.get("kp", "")) == want:
            return t.get("explain", "").strip()
    for t in templates:
        if t.get("subject") != subject:
            continue
        tn = _clean_kp(t.get("kp", ""))
        if tn and (tn in want or want in tn):
            return t.get("explain", "").strip()
    return ""


def _build_points(bank, templates):
    by_kp = {}
    order = {}
    for q in bank:
        if not _is_valid(q):
            continue
        subj = q.get("subject", "")
        kp = (q.get("knowledge_point") or "").strip() or "未分类"
        by_kp.setdefault((subj, kp), []).append(q)
        order[(subj, kp)] = q.get("order", 0)

    rng = random.Random(SEED)
    points = []
    for (subj, kp), qs in sorted(by_kp.items(), key=lambda kv: (kv[0][0], SUBJECTS.index(kv[0][0]) if kv[0][0] in SUBJECTS else 99, order[kv[0]], kv[0][1])):
        qs_sorted = sorted(qs, key=lambda q: (q.get("order", 0), q.get("id", "")))
        # 例题：优先带分步动画的题；没有动画的知识点取第一道。
        example = next((q for q in qs_sorted if anim_for(q)), qs_sorted[0])
        ex_anim = anim_for(example)
        example_obj = {
            "id": example.get("id"),
            "subject": subj,
            "knowledge_point": kp,
            "grade": example.get("grade", ""),
            "term": example.get("term", ""),
            "stem": example.get("stem", ""),
            "options": example.get("options", []),
            "answer": example.get("answer"),
            "explanation": _explanation(example),
            "anim": ex_anim,
        }

        # 讲解：模板优先，否则用例题解析。
        teach = _template_explain(subj, kp, templates) or _explanation(example)
        if not teach:
            teach = "先看例题，跟着步骤把方法看明白，再做后面的变式练习。"
        teach += " 先跟着例题把方法看明白，再做变式练习，答错的题会自动记进错题本。"

        # 变式练习：优先同知识点其余题；不足时按同年级同科目/同科目补齐。
        want_ids = [q.get("id") for q in qs_sorted if q.get("id") != example.get("id")]
        rng.shuffle(want_ids)
        pool_ids = want_ids[:PRACTICE_PER_KP]
        grade = example.get("grade", "")
        term = example.get("term", "")
        bank_by_id = {q.get("id"): q for q in bank}
        if len(pool_ids) < PRACTICE_PER_KP:
            fillers = [q.get("id") for q in bank
                       if _is_valid(q) and q.get("subject") == subj
                       and (q.get("grade", "") == grade if grade else True)
                       and (q.get("term", "") == term if term else True)
                       and q.get("id") not in pool_ids and q.get("id") != example.get("id")]
            rng.shuffle(fillers)
            pool_ids.extend(fillers[:PRACTICE_PER_KP - len(pool_ids)])
        if len(pool_ids) < PRACTICE_PER_KP:
            fillers = [q.get("id") for q in bank
                       if _is_valid(q) and q.get("subject") == subj
                       and q.get("id") not in pool_ids and q.get("id") != example.get("id")]
            rng.shuffle(fillers)
            pool_ids.extend(fillers[:PRACTICE_PER_KP - len(pool_ids)])
        practice = []
        for pid in pool_ids:
            if pid and pid not in practice:
                practice.append(pid)
        points.append({
            "id": "kp:" + subj + "|" + kp,
            "subject": subj,
            "knowledge_point": kp,
            "grade": grade,
            "term": term,
            "teach": teach,
            "example": example_obj,
            "practice": practice,
        })
    return points


def build():
    bank = _load(BANK)
    templates = _load(TEMPLATES).get("templates", [])
    points = _build_points(bank, templates)
    with_anim = sum(1 for p in points if (p.get("example") or {}).get("anim"))
    return {
        "version": VERSION,
        "source": "tools/gen_learn_content.py（离线，复用 diagram_svg.anim_for）",
        "subjects": SUBJECTS,
        "points": points,
        "stats": {
            "points": len(points),
            "with_anim": with_anim,
            "practice_min": min((len(p.get("practice", [])) for p in points), default=0),
            "practice_max": max((len(p.get("practice", [])) for p in points), default=0),
        },
    }


def main():
    doc = build()
    tmp = OUT + ".tmp"
    with open(tmp, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=1, sort_keys=False)
        fh.write("\n")
    os.replace(tmp, OUT)
    st = doc["stats"]
    print("learn_content.json -> %s" % OUT)
    print("points=%d with_anim=%d practice[%d,%d]" % (st["points"], st["with_anim"], st["practice_min"], st["practice_max"]))


if __name__ == "__main__":
    main()