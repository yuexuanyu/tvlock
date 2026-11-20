#!/usr/bin/env python3
"""老师指派关卡支持写题——本地临时库真实 HTTP 测试。

覆盖（与 A/B 手写方案无关，纯服务端判分 + 关卡下发）：
  1. 老师用 /admin/practice/assign 布置一道 write_cn + 一道 write_en；
  2. 两道题真的入库（带 answer_text，options=[]）；
  3. 生成关卡，assigned_practice_items 有这两题；
  4. 孩子用 practice_id + supports_write start，拿到的关卡题里含写题；
  5. 交文本答案判分对/错正确，答错回 right_text。

用法：python3 server/test_assign_write.py
"""
import os, sys, json, time, threading, http.client

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import remote_server as srv

PORT = 18112
HOST = "127.0.0.1"
ADMIN = "assign-write-admin"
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


def req(method, path, body=None, token=None, admin=False):
    h = {}
    if body is not None:
        raw = json.dumps(body, ensure_ascii=False).encode()
        h["Content-Type"] = "application/json"
    else:
        raw = None
    if token:
        h["X-Account-Token"] = token
    if admin:
        h["X-Admin-Token"] = ADMIN
    conn = http.client.HTTPConnection(HOST, PORT, timeout=10)
    conn.request(method, path, body=raw, headers=h)
    r = conn.getresponse()
    data = r.read().decode("utf-8", "replace")
    conn.close()
    return r.status, data


def jreq(method, path, body=None, token=None, admin=False):
    st, data = req(method, path, body, token, admin)
    try:
        return st, json.loads(data)
    except Exception:
        return st, {"_raw": data}


def main():
    global PASS, FAIL
    db = os.path.join(HERE, "_assign_write.db")
    for suf in ("", "-wal", "-shm"):
        try:
            os.remove(db + suf)
        except OSError:
            pass
    srv.STORE = srv.Store(db)
    srv.ADMIN_TOKEN = ADMIN
    httpd = srv.ThreadingHTTPServer((HOST, PORT), srv.Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    time.sleep(0.3)

    try:
        # 账号 + 孩子档案
        st, r = jreq("POST", "/api/v1/register",
                     {"username": "assign_write_001", "password": "test123456"})
        check("注册", st == 200 and r.get("token"), str(r)[:200])
        token = r["token"]
        st, r = jreq("POST", "/api/v1/child/profile",
                     {"nickname": "小美", "avatar_id": "fox_01", "grade": "一年级",
                      "leaderboard_opt_in": False}, token)
        check("建档", st == 200, str(r)[:200])
        con = srv.STORE._conn()
        cid = con.execute("SELECT id FROM child_profiles ORDER BY id DESC LIMIT 1").fetchone()["id"]
        con.close()
        check("拿到 child_id", cid > 0, "cid=%s" % cid)

        # 老师布置关卡：一道语文默写 + 一道英语拼写
        assign_body = {
            "title": "书写小测",
            "subject": "语文",
            "grade": "一年级",
            "kp": "默写+拼写",
            "questions": [
                {"stem": "默写：白毛浮绿水，红掌拨清波。请写出下一句的前四个字",
                 "answer_text": "白毛浮绿水", "qtype": "write_cn",
                 "explanation": "出自骆宾王《咏鹅》", "term": "上册"},
                {"stem": "拼出英文单词：红色",
                 "answer_text": "red", "qtype": "write_en",
                 "explanation": "red = 红色", "term": "上册"},
            ],
        }
        st, r = jreq("POST", "/admin/ai/confirm", assign_body, admin=True)
        check("老师布置关卡 200", st == 200 and r.get("ok"), str(r)[:300])
        pid = r.get("practice_id", 0)
        check("关卡含 2 道题", r.get("total") == 2, str(r)[:200])
        check("两道题都新插入", r.get("inserted") == 2, str(r)[:200])

        # 校验入库：answer_text 在、options=[]
        con = srv.STORE._conn()
        rows = con.execute(
            "SELECT qid,qtype,answer_text,options FROM questions "
            "WHERE qtype IN ('write_cn','write_en')").fetchall()
        items = con.execute("SELECT qid FROM assigned_practice_items WHERE practice_id=?",
                            (pid,)).fetchall()
        con.close()
        check("写题已入库", len(rows) == 2, "rows=%d" % len(rows))
        check("入库带 answer_text", all(x["answer_text"] for x in rows),
              str([dict(x) for x in rows])[:300])
        check("入库 options 为空", all(json.loads(x["options"]) == [] for x in rows))
        check("关卡指派含 2 题", len(items) == 2, "items=%d" % len(items))

        # 把关卡指派给这个孩子
        st, r = jreq("POST", "/admin/practice/assign",
                     {"practice_id": pid, "child_ids": [cid]}, admin=True)
        check("指派给孩子", st == 200 and r.get("ok"), str(r)[:200])

        # 孩子 start（带 practice_id + supports_write）
        st, r = jreq("POST", "/api/v1/challenge/start",
                     {"child_id": cid, "subject": "语文",
                      "practice_id": pid, "supports_write": True}, token)
        check("孩子 start 关卡 200", st == 200, str(r)[:300])
        qs = r.get("questions", [])
        wq = [q for q in qs if str(q.get("qtype", "")).startswith("write")]
        check("关卡里拿到写题", len(wq) == 2, "写题数=%d/%d" % (len(wq), len(qs)))
        tok = r.get("token", "")

        if wq:
            by_type = {q["qtype"]: q for q in wq}
            cnq = by_type.get("write_cn")
            enq = by_type.get("write_en")
            check("写题无选项", all(q.get("options") == [] for q in wq))
            if cnq:
                st, r = jreq("POST", "/api/v1/challenge/answer",
                             {"token": tok, "qid": cnq["qid"], "answer": "白毛浮绿水"}, token)
                check("语文默写判对", st == 200 and r.get("correct") is True, str(r)[:200])
                st, r = jreq("POST", "/api/v1/challenge/answer",
                             {"token": tok, "qid": cnq["qid"], "answer": "错误"}, token)
                check("语文默写判错", st == 200 and r.get("correct") is False, str(r)[:200])
                check("判错回 right_text", r.get("right_text") == "白毛浮绿水", str(r)[:200])
            if enq:
                st, r = jreq("POST", "/api/v1/challenge/answer",
                             {"token": tok, "qid": enq["qid"], "answer": " red "}, token)
                check("英文拼写判对(带空格)", st == 200 and r.get("correct") is True, str(r)[:200])
                # reed 是另一个真实单词（芦苇），拼写练习里应判错，不能当 red 的笔误放过；
                # 模糊阈值 0.86 也恰好把它挡在门外（reed~red=0.857）。这是期望行为。
                st, r = jreq("POST", "/api/v1/challenge/answer",
                             {"token": tok, "qid": enq["qid"], "answer": "reed"}, token)
                check("英文拼写拒收另一个单词(reed≠red)", st == 200 and r.get("correct") is False,
                      str(r)[:200])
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
