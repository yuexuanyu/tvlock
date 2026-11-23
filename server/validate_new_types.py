#!/usr/bin/env python3
"""校验判断题/朗读背诵任务题并输出清洗后的导入文件。

用法：python3 server/validate_new_types.py <输入.json> <类型:judge|recite> <输出_clean.json>
"""
import json
import re
import sys


JUDGE_OPTS = ["对", "错"]
RECITE_OPTS = ["还没背好，等会儿再试", "✅ 背好了，家长已确认"]
CIRCLED = re.compile(r"[①②③④⑤⑥⑦⑧⑨⑩]")


def validate(path, kind):
    data = json.load(open(path, encoding="utf-8"))
    if not isinstance(data, list):
        return None, ["顶层不是数组"]
    errors = []
    ids = set()
    ans_dist = {0: 0, 1: 0}
    clean = []
    expected_opts = JUDGE_OPTS if kind == "judge" else RECITE_OPTS
    for i, q in enumerate(data):
        tag = q.get("id", "#%d" % i)
        if tag in ids:
            errors.append("%s: id 重复" % tag)
        ids.add(tag)
        for field in ("id", "subject", "grade", "term", "order", "knowledge_point", "stem", "options", "answer", "explanation", "type"):
            if field not in q:
                errors.append("%s: 缺字段 %s" % (tag, field))
        if q.get("options") != expected_opts:
            errors.append("%s: options 不符（应为 %s）" % (tag, expected_opts))
        ans = q.get("answer")
        if kind == "judge":
            if ans not in (0, 1):
                errors.append("%s: answer 非 0/1" % tag)
            else:
                ans_dist[ans] += 1
        else:
            if ans != 1:
                errors.append("%s: 朗读题 answer 应为 1" % tag)
        expl = q.get("explanation", "")
        lines = [ln for ln in expl.split("\n") if ln.strip()]
        if len(lines) < 2 or not any(CIRCLED.search(ln) for ln in lines):
            errors.append("%s: explanation 非圈号分步" % tag)
        if not q.get("stem") or len(q["stem"]) < 5:
            errors.append("%s: stem 太短" % tag)
        if q.get("type") != "choice":
            errors.append("%s: type 应为 choice" % tag)
        clean.append(q)
    print("输入 %d 条，唯一 id %d，answer 分布 %s" % (len(data), len(ids), ans_dist))
    if errors:
        print("错误 %d 条:" % len(errors))
        for e in errors[:30]:
            print("  -", e)
        return clean, errors
    print("VALIDATION_OK")
    return clean, []


if __name__ == "__main__":
    path, kind, out = sys.argv[1], sys.argv[2], sys.argv[3]
    clean, errors = validate(path, kind)
    if clean is not None:
        json.dump(clean, open(out, "w", encoding="utf-8"), ensure_ascii=False)
        print("已写出", out, len(clean), "条")
    sys.exit(1 if errors else 0)
