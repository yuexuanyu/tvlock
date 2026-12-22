"""题库组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_quiz:begin/end）。
下面这个 class 只是让这些带 4 空格缩进的方法在模块里是合法 Python，
运行时不实例化、不参与任何逻辑。
"""
class _StoreQuizPayload:
# @inline-payload:begin
    def _seed_questions(self):
        """题库为空时，从同目录的 questions_seed.json 灌入种子。已有数据则跳过。"""
        con = self._conn()
        try:
            n = con.execute("SELECT COUNT(*) c FROM questions").fetchone()["c"]
            if n > 0:
                return
            seed = os.path.join(os.path.dirname(os.path.abspath(__file__)), "questions_seed.json")
            if not os.path.isfile(seed):
                print("[quiz] 找不到 %s，题库保持为空" % seed, flush=True)
                return
            with open(seed, "r", encoding="utf-8") as f:
                items = json.load(f)
            now = int(time.time())
            rows = []
            for q in items:
                qtype = (q.get("type") or "").strip()
                rows.append((
                    str(q.get("id") or ""),
                    q.get("subject") or "",
                    q.get("grade") or "",
                    q.get("term") or "",
                    int(q.get("order") or 0),
                    q.get("knowledge_point") or "",
                    q.get("stem") or "",
                    json.dumps(q.get("options") or [], ensure_ascii=False),
                    int(q.get("answer") or 0),
                    str(q.get("answer_text") or "").strip() if is_write_qtype(qtype) else None,
                    q.get("explanation") or "",
                    qtype,
                    now,
                ))
            rows = [r for r in rows if r[0] and r[6] and (r[7] != "[]" or is_write_qtype(r[11]))]
            con.executemany(
                "INSERT OR IGNORE INTO questions"
                "(qid,subject,grade,term,ord,kp,stem,options,answer,answer_text,explanation,qtype,updated)"
                " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", rows)
            con.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('quiz_version','1')")
            con.commit()
            print("[quiz] 已导入 %d 道种子题" % len(rows), flush=True)
        finally:
            con.close()

    def _backfill_detail_stems(self):
        """2.9.69：回填 challenge_answer_details 的空题干快照（幂等）。

        早期版本写入明细时没带题干，老师看明细只见 qid。明细里已有 qid，
        questions 表有 stem/options/answer，可关联补全。只补 NULL/空串，
        不覆盖已有内容，所以每次启动跑一次是安全的。
        """
        con = self._conn()
        try:
            rows = con.execute(
                "SELECT id, qid, chosen_index, correct_index FROM challenge_answer_details "
                "WHERE stem_snapshot IS NULL OR stem_snapshot = ''").fetchall()
            if not rows:
                return
            n = 0
            for r in rows:
                q = con.execute(
                    "SELECT stem, options, answer, kp FROM questions WHERE qid=?",
                    (r["qid"],)).fetchone()
                if not q or not q["stem"]:
                    continue
                con.execute(
                    "UPDATE challenge_answer_details SET stem_snapshot=?, kp=? WHERE id=?",
                    (q["stem"], q["kp"] or "", r["id"]))
                try:
                    opts = json.loads(q["options"] or "[]")
                except Exception:
                    opts = []
                ci = r["correct_index"]
                if isinstance(ci, int) and 0 <= ci < len(opts):
                    con.execute(
                        "UPDATE challenge_answer_details SET correct_text=? WHERE id=?",
                        (opts[ci], r["id"]))
                chi = r["chosen_index"]
                if isinstance(chi, int) and 0 <= chi < len(opts):
                    con.execute(
                        "UPDATE challenge_answer_details SET chosen_text=? WHERE id=?",
                        (opts[chi], r["id"]))
                n += 1
            con.commit()
            print("[backfill] 已回填 %d 条明细题干" % n, flush=True)
        finally:
            con.close()

    def quiz_version(self):
        con = self._conn()
        try:
            r = con.execute("SELECT value FROM meta WHERE key='quiz_version'").fetchone()
            return int(r["value"]) if r else 1
        finally:
            con.close()

    def bump_quiz_version(self):
        con = self._conn()
        try:
            v = con.execute("SELECT value FROM meta WHERE key='quiz_version'").fetchone()
            nv = (int(v["value"]) if v else 0) + 1
            con.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('quiz_version',?)", (str(nv),))
            con.commit()
            return nv
        finally:
            con.close()

    def list_questions(self):
        """按客户端 schema 返回全部启用题目。"""
        con = self._conn()
        try:
            rows = con.execute(
                "SELECT * FROM questions WHERE enabled=1 ORDER BY grade, subject, ord, qid"
            ).fetchall()
        finally:
            con.close()
        out = []
        for r in rows:
            qtype = r["qtype"] or ""
            is_write = is_write_qtype(qtype)
            try:
                opts = json.loads(r["options"])
            except Exception:
                opts = []
            if not isinstance(opts, list):
                opts = []
            # 选择题必须有 >=2 个选项；书写题选项为空是正常的
            if not is_write and len(opts) < 2:
                continue
            item = {
                "id": r["qid"],
                "subject": r["subject"] or "",
                "grade": r["grade"] or "",
                "term": r["term"] or "",
                "order": r["ord"] or 0,
                "knowledge_point": r["kp"] or "",
                "stem": r["stem"],
                "options": opts,
                "answer": int(r["answer"] or 0),
                "explanation": r["explanation"] or "",
                "type": qtype or "choice",
            }
            if is_write:
                item["answer_text"] = r["answer_text"] or ""
            # 3.9.28：数学题分步动画（只有匹配题型才带，其余题不增加包体）。
            try:
                an = anim_for(r)
            except Exception:
                an = None
            if an:
                item["anim"] = an
            out.append(item)
        return out

    def quiz_payload(self):
        """返回带签名的题库信封。签名算法与电视端 SignedJson 逐字节一致。"""
        qs = self.list_questions()
        if not qs:
            return None
        return {
            "version": self.quiz_version(),
            "count": len(qs),
            "questions": qs,
            "sig": apk_meta_sig(qs),
        }

    def import_questions(self, items):
        """批量导入题库（只在空库时用，或补题）。已存在的 qid 跳过。

        <p>为什么需要这个：服务端自更新只推 remote_server.py，不推同目录的
        questions_seed.json，所以线上容器里没有种子文件，_seed_questions 灌不进去。
        用这个接口把种子从开发机 POST 过去。
        """
        con = self._conn()
        try:
            now = int(time.time())
            rows = []
            for q in items:
                if not isinstance(q, dict):
                    continue
                qid = str(q.get("id") or "").strip()
                stem = (q.get("stem") or "").strip()
                opts = q.get("options") or []
                qtype = (q.get("type") or q.get("qtype") or "").strip()
                is_write = is_write_qtype(qtype)
                ans_text = str(q.get("answer_text") or "").strip()
                if not qid or not stem:
                    continue
                if not isinstance(opts, list):
                    continue
                if is_write:
                    # 书写题：选项可空，但必须有文本答案
                    if not ans_text:
                        continue
                    answer_idx = 0
                else:
                    if len(opts) < 2:
                        continue
                    answer_idx = int(q.get("answer") or 0)
                rows.append((qid, q.get("subject") or "", q.get("grade") or "",
                             q.get("term") or "", int(q.get("order") or 0),
                             q.get("knowledge_point") or "", stem,
                             json.dumps(opts, ensure_ascii=False),
                             answer_idx, ans_text if is_write else None,
                             q.get("explanation") or "", qtype, now))
            before = con.execute("SELECT COUNT(*) c FROM questions").fetchone()["c"]
            con.executemany(
                "INSERT OR IGNORE INTO questions"
                "(qid,subject,grade,term,ord,kp,stem,options,answer,answer_text,explanation,qtype,updated)"
                " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", rows)
            con.commit()
            after = con.execute("SELECT COUNT(*) c FROM questions").fetchone()["c"]
        finally:
            con.close()
        added = after - before
        if added > 0:
            self.bump_quiz_version()
        return {"received": len(items), "valid": len(rows), "inserted": added, "total": after}

    def upsert_question(self, q):
        """新增/覆盖一道题，并让题库版本 +1（各端下次同步就能拿到）。"""
        qid = (q.get("id") or "").strip()
        stem = (q.get("stem") or "").strip()
        opts = q.get("options") or []
        qtype = (q.get("type") or q.get("qtype") or "").strip()
        is_write = is_write_qtype(qtype)
        ans_text = str(q.get("answer_text") or "").strip()
        if not qid or not stem or not isinstance(opts, list):
            raise ValueError("id / stem 必填，options 必须是数组")
        if is_write:
            if not ans_text:
                raise ValueError("书写题必须提供 answer_text")
            ans = 0
        else:
            if len(opts) < 2:
                raise ValueError("选择题至少需要两个选项")
            ans = int(q.get("answer", 0))
            if ans < 0 or ans >= len(opts):
                raise ValueError("answer 必须是 0 基下标且在选项范围内")
        con = self._conn()
        try:
            con.execute(
                "INSERT OR REPLACE INTO questions"
                "(qid,subject,grade,term,ord,kp,stem,options,answer,answer_text,explanation,qtype,enabled,updated)"
                " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,1,?)",
                (qid, q.get("subject") or "", q.get("grade") or "", q.get("term") or "",
                 int(q.get("order") or 0), q.get("knowledge_point") or "", stem,
                 json.dumps(opts, ensure_ascii=False), ans,
                 ans_text if is_write else None,
                 q.get("explanation") or "", qtype, int(time.time())))
            con.commit()
        finally:
            con.close()
        return self.bump_quiz_version()

    def delete_question(self, qid):
        con = self._conn()
        try:
            cur = con.execute("DELETE FROM questions WHERE qid=?", (qid,))
            con.commit()
            ok = cur.rowcount > 0
        finally:
            con.close()
        if ok:
            self.bump_quiz_version()
        return ok

    def batch_update_explanations(self, items):
        """批量覆盖已有题目的讲解（分步讲解重生成用）。

        import_questions 对已存在 qid 是跳过不覆盖的，重生成讲解必须走这里。
        items: [{"id"/"qid": "...", "explanation": "① ...\n② ..."}, ...]
        只更新确实存在的 qid，返回 {received, updated, missing}。
        全部处理完再 bump_quiz_version 一次（各端下次同步拿到新讲解）。
        """
        received = updated = missing = 0
        con = self._conn()
        try:
            for it in items:
                if not isinstance(it, dict):
                    continue
                received += 1
                qid = str(it.get("qid") or it.get("id") or "").strip()
                expl = str(it.get("explanation") or "").strip()
                if not qid or not expl:
                    missing += 1
                    continue
                cur = con.execute(
                    "UPDATE questions SET explanation=?, updated=? WHERE qid=?",
                    (expl, int(time.time()), qid))
                if cur.rowcount > 0:
                    updated += 1
                else:
                    missing += 1
            con.commit()
        finally:
            con.close()
        if updated:
            self.bump_quiz_version()
        return {"received": received, "updated": updated, "missing": missing}
# @inline-payload:end
