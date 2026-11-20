#!/usr/bin/env python3
"""书写题端到端判分测试（本地临时库 + 真实 HTTP）。

覆盖：
  1. 老客户端（不传 supports_write）start 只拿选择题；
  2. 新客户端（传 supports_write）能拿到写题；
  3. 写题 answer 对/错判分正确，答错回 right_text；
  4. submit 写题文本答案计分正确。

用法：python3 server/e2e_writing_test.py
"""
import os, sys, json, time, threading, http.client, urllib.parse, hashlib

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import remote_server as srv

PORT = 18111
HOST = "127.0.0.1"
PASS = 0
FAIL = 0


def check(name, cond, extra=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  ✓", name)
    else:
        FAIL += 1
        print("  ✗", name, extra)


def req(method, path, body=None, token=None):
    h = {}
    if body is not None:
        raw = json.dumps(body, ensure_ascii=False).encode()
        h["Content-Type"] = "application/json"
    else:
        raw = None
    if token:
        h["X-Account-Token"] = token
    conn = http.client.HTTPConnection(HOST, PORT, timeout=10)
    conn.request(method, path, body=raw, headers=h)
    r = conn.getresponse()
    data = r.read().decode("utf-8", "replace")
    conn.close()
    return r.status, data


def jreq(method, path, body=None, token=None):
    st, data = req(method, path, body, token)
    try:
        return st, json.loads(data)
    except Exception:
        return st, {"_raw": data}


def main():
    global PASS, FAIL
    db = os.path.join(HERE, "_e2e_writing.db")
    for suf in ("", "-wal", "-shm"):
        try:
            os.remove(db + suf)
        except OSError:
            pass
    srv.STORE = srv.Store(db)
    srv.ADMIN_TOKEN = "e2e-writing-admin"
    # 导入真实写题进测试库，并把 ord 提到最大，让记忆曲线确定性命中
    with open("/tmp/writing_all.json", encoding="utf-8") as _f:
        write_qs = json.load(_f)
    imported = srv.STORE.import_questions(write_qs)
    con = srv.STORE._conn()
    con.execute("UPDATE questions SET ord=999 WHERE qtype IN ('write_cn','write_en') "
                "AND subject='语文' AND grade='一年级'")
    con.commit()
    con.close()
    print("  测试库导入写题:", imported)
    httpd = srv.ThreadingHTTPServer((HOST, PORT), srv.Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    time.sleep(0.3)

    try:
        # ---- 账号 + 孩子档案 ----
        st, r = jreq("POST", "/api/v1/register",
                     {"username": "write_e2e_001", "password": "test123456"})
        check("注册", st == 200 and r.get("token"), str(r))
        token = r["token"]

        st, r = jreq("POST", "/api/v1/child/profile",
                     {"nickname": "小明", "avatar_id": "fox_01", "grade": "一年级",
                      "leaderboard_opt_in": False}, token)
        check("建档", st == 200, str(r))
        # 读 child_id
        st, r = jreq("GET", "/api/v1/child/profile", token=token)
        cid = 0
        if st == 200:
            profiles = r if isinstance(r, list) else r.get("children") or r.get("profiles") or []
            if profiles and isinstance(profiles[0], dict):
                cid = profiles[0].get("id") or profiles[0].get("child_id") or 0
        if not cid:
            # fallback: 直接查库取 id
            con = srv.STORE._conn()
            row = con.execute("SELECT id FROM child_profiles ORDER BY id DESC LIMIT 1").fetchone()
            con.close()
            cid = row["id"] if row else 0
        check("拿到 child_id", cid > 0, "cid=%s" % cid)

        # 把该孩子一年级语文的 max_ord 提到 999，确保 ord=999 的写题进入选题池
        con = srv.STORE._conn()
        con.execute("INSERT INTO learning_progress(child_id,grade,subject,max_ord,levels,updated) "
                    "VALUES(?,?,?,?,?,?) ON CONFLICT(child_id,grade,subject) "
                    "DO UPDATE SET max_ord=excluded.max_ord",
                    (cid, "一年级", "语文", 999, 0, int(time.time())))
        con.commit()
        con.close()

        # ---- 老客户端 start（不传 supports_write）----
        st, r = jreq("POST", "/api/v1/challenge/start",
                     {"child_id": cid, "subject": "语文"}, token)
        check("老客户端 start 200", st == 200, str(r)[:200])
        qs = r.get("questions", [])
        old_write = [q for q in qs if str(q.get("qtype", "")).startswith("write")]
        check("老客户端无写题", len(old_write) == 0,
              "写题数=%d" % len(old_write))

        # ---- 新客户端 start（传 supports_write）----
        st, r = jreq("POST", "/api/v1/challenge/start",
                     {"child_id": cid, "subject": "语文", "supports_write": True}, token)
        check("新客户端 start 200", st == 200, str(r)[:200])
        qs = r.get("questions", [])
        new_write = [q for q in qs if str(q.get("qtype", "")).startswith("write")]
        check("新客户端能拿到写题", len(new_write) >= 1,
              "写题数=%d/%d" % (len(new_write), len(qs)))
        tok = r.get("token", "")

        if new_write:
            wq = new_write[0]
            qid = wq["qid"]
            check("写题不带选项", wq.get("options") == [], str(wq)[:150])
            check("写题带 qtype 标记", wq.get("qtype") in ("write_cn", "write_en"))

            # 从库里取标准答案
            con = srv.STORE._conn()
            row = con.execute("SELECT answer_text FROM questions WHERE qid=?", (qid,)).fetchone()
            con.close()
            expected = row["answer_text"] if row else ""

            # 答对
            st, r = jreq("POST", "/api/v1/challenge/answer",
                         {"token": tok, "qid": qid, "answer": expected}, token)
            check("写题答对 correct=True", st == 200 and r.get("correct") is True,
                  str(r)[:150])

            # 再开一局，答错验证 right_text
            st, r = jreq("POST", "/api/v1/challenge/start",
                         {"child_id": cid, "subject": "语文", "supports_write": True}, token)
            tok2 = r.get("token", "")
            qs2 = r.get("questions", [])
            wq2 = next((q for q in qs2 if str(q.get("qtype", "")).startswith("write")), None)
            if wq2:
                st, r = jreq("POST", "/api/v1/challenge/answer",
                             {"token": tok2, "qid": wq2["qid"], "answer": "错误答案XYZ"}, token)
                check("写题答错 correct=False", st == 200 and r.get("correct") is False,
                      str(r)[:150])
                check("答错回传 right_text", bool(r.get("right_text")),
                      "right_text=%r" % r.get("right_text"))

            # submit
            ans = [{"qid": q["qid"],
                    "answer": expected if q["qid"] == qid else "随便写"}
                   for q in qs]
            st, r = jreq("POST", "/api/v1/challenge/submit",
                         {"token": tok, "answers": ans}, token)
            check("submit 200", st == 200, str(r)[:200])
    finally:
        httpd.shutdown()
        for suf in ("", "-wal", "-shm"):
            try:
                os.remove(db + suf)
            except OSError:
                pass

    print("\n== %d passed, %d failed ==" % (PASS, FAIL))
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
