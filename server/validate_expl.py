#!/usr/bin/env python3
"""校验 AI 生成的分步讲解 JSON，并转成批量更新接口所需的格式。

用法：python3 validate_expl.py <生成文件> <原题文件> <输出文件>
生成文件: [{"id","explanation"},...]
原题文件: /tmp/q_expl.json 的 questions 数组或已抽取的样本数组
输出文件: 可直接 POST /admin/questions/update-expl 的数组
"""
import json
import re
import sys


def main():
    gen_path, src_path, out_path = sys.argv[1:4]
    gen = json.load(open(gen_path, encoding="utf-8"))
    src_raw = json.load(open(src_path, encoding="utf-8"))
    src = src_raw["questions"] if isinstance(src_raw, dict) else src_raw
    src_ids = {q["id"] for q in src}

    errors = []
    if not isinstance(gen, list):
        print("ERROR: 生成文件必须是 JSON 数组")
        sys.exit(1)

    # 圈号校验：至少要有 ②③（说明是多步），或明确单步老数据
    circle = re.compile(r"[①②③④⑤⑥⑦⑧⑨⑩]")
    seen = set()
    clean = []
    for i, item in enumerate(gen):
        if not isinstance(item, dict):
            errors.append("第%d项不是对象" % i)
            continue
        qid = str(item.get("id") or item.get("qid") or "").strip()
        expl = str(item.get("explanation") or "").strip()
        if not qid:
            errors.append("第%d项缺 id" % i)
            continue
        if qid not in src_ids:
            errors.append("第%d项 id 不在原题中: %s" % (i, qid))
            continue
        if qid in seen:
            errors.append("第%d项 id 重复: %s" % (i, qid))
            continue
        seen.add(qid)
        if not expl:
            errors.append("%s explanation 为空" % qid)
            continue
        steps = [ln.strip() for ln in expl.split("\n") if ln.strip()]
        if len(steps) < 2:
            errors.append("%s 只有 %d 步（期望多步）" % (qid, len(steps)))
        # 检查圈号覆盖：多步时应该有 ①②③ 至少前三个
        numbered = sum(1 for s in steps if circle.match(s))
        if len(steps) >= 3 and numbered < 2:
            errors.append("%s 步骤没有圈号开头" % qid)
        clean.append({"id": qid, "explanation": expl})

    missing = src_ids - seen
    print("生成条数: %d, 有效: %d, 缺失: %d" % (len(gen), len(clean), len(missing)))
    if missing:
        print("缺失 id 示例:", list(missing)[:10])
    if errors:
        print("错误 %d 条:" % len(errors))
        for e in errors[:30]:
            print("  -", e)
        # 有错也写出有效部分，方便人工修
    json.dump(clean, open(out_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("已写出有效讲解 %d 条 -> %s" % (len(clean), out_path))
    # 只有当缺失+错误都为0才算完全通过
    if not errors and not missing:
        print("VALIDATION_OK")
    else:
        print("VALIDATION_HAS_ISSUES")


if __name__ == "__main__":
    main()
