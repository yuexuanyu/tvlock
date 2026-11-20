#!/usr/bin/env python3
"""2.9.69 回填 challenge_answer_details 的空题干。

早期版本写入明细时没带上题干快照，老师看明细只见 qid，看不到题目。
明细里已有 qid，questions 表有 stem/options/answer，可关联补全。

只补空值，不覆盖已有内容；可重复执行（幂等）。
用法：python3 tools/backfill_stems.py [db路径]
"""
import json
import os
import sqlite3
import sys

DB = sys.argv[1] if len(sys.argv) > 1 else "tvlock.db"


def main():
    if not os.path.exists(DB):
        print("库不存在：%s" % DB)
        return
    con = sqlite3.connect(DB)
    con.row_factory = sqlite3.Row
    cur = con.cursor()

    rows = cur.execute(
        "SELECT id, qid, subject, grade, chosen_index, correct_index "
        "FROM challenge_answer_details "
        "WHERE stem_snapshot IS NULL OR stem_snapshot = ''"
    ).fetchall()

    fixed = 0
    missed = 0
    for r in rows:
        q = cur.execute(
            "SELECT stem, options, answer FROM questions WHERE qid=?",
            (r["qid"],)).fetchone()
        if not q or not q["stem"]:
            missed += 1
            continue
        # 补题干
        cur.execute("UPDATE challenge_answer_details SET stem_snapshot=? WHERE id=?",
                    (q["stem"], r["id"]))
        # 顺带把选项文本、正确答案补上（如果之前是空的）
        try:
            opts = json.loads(q["options"] or "[]")
        except Exception:
            opts = []
        if opts and r["correct_index"] is not None:
            ctext = opts[r["correct_index"]] if 0 <= r["correct_index"] < len(opts) else ""
            cur.execute("UPDATE challenge_answer_details SET correct_text=? WHERE id=? AND "
                        "(correct_text IS NULL OR correct_text='')",
                        (ctext, r["id"]))
        if opts and r["chosen_index"] is not None:
            ttext = opts[r["chosen_index"]] if 0 <= r["chosen_index"] < len(opts) else ""
            cur.execute("UPDATE challenge_answer_details SET chosen_text=? WHERE id=? AND "
                        "(chosen_text IS NULL OR chosen_text='')",
                        (ttext, r["id"]))
        if q["kp"]:
            cur.execute("UPDATE challenge_answer_details SET kp=? WHERE id=? AND "
                        "(kp IS NULL OR kp='')", (q["kp"], r["id"]))
        fixed += 1

    con.commit()
    print("回填完成：补上题干 %d 条，题库里找不到对应题 %d 条" % (fixed, missed))
    con.close()


if __name__ == "__main__":
    main()
