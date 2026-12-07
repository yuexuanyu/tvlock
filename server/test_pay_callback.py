#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""支付回调契约测试（本机跑，不需要公网支付渠道）。

覆盖：未配置密钥=501（向后兼容）/ 正确签名入账 / 订单幂等 / 防重放 /
篡改签名 / 金额白名单 / 账号不存在。

    python3 server/test_pay_callback.py
"""
import hashlib
import hmac
import json
import os
import sys
import tempfile
import threading
import time
import urllib.request
import urllib.error

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import remote_server as srv

PORT = 18131
SECRET = "test-pay-secret-9f3a"
fails = []


def check(name, cond, extra=""):
    print(("  ✓ " if cond else "  ✗ ") + name + (("  " + str(extra)[:120]) if (extra and not cond) else ""))
    if not cond:
        fails.append(name)


def post(obj):
    data = json.dumps(obj).encode()
    req = urllib.request.Request(
        "http://127.0.0.1:%d/pay/callback" % PORT, data=data,
        headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=5) as r:
            return r.status, json.loads(r.read().decode())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read().decode())


def sign_for(trade, aid, fen, ts):
    canon = "%s|%d|%d|%d" % (trade, aid, fen, ts)
    return hmac.new(SECRET.encode(), canon.encode(), hashlib.sha256).hexdigest()


def main():
    db = os.path.join(tempfile.mkdtemp(prefix="paytest-"), "t.db")
    srv.STORE = srv.Store(db)
    srv.ADMIN_TOKEN = "pay-admin"
    httpd = srv.ThreadingHTTPServer(("127.0.0.1", PORT), srv.Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    time.sleep(0.2)
    try:
        # 造一个账号（create_account 直接返回 id）
        aid = srv.STORE.create_account("payer", "pw")
        before = srv.STORE.subscription(aid)["expires_at"]

        print("== 1. 未配置密钥 = 501（向后兼容）==")
        srv.PAY_SECRET = ""
        st, body = post({"out_trade_no": "x", "account_id": aid, "amount_fen": 990,
                         "timestamp": int(time.time()), "sign": "aa"})
        check("未配置→501", st == 501, (st, body))

        print("== 2. 正确签名入账 ==")
        srv.PAY_SECRET = SECRET
        trade = "PAY-%d-1" % int(time.time())
        ts = int(time.time())
        st, body = post({"out_trade_no": trade, "account_id": aid, "amount_fen": 990,
                         "timestamp": ts, "sign": sign_for(trade, aid, 990, ts)})
        check("签名正确→200 ok", st == 200 and body.get("ok") is True, (st, body))
        check("入账 30 天", body.get("days") == 30, body)
        after = srv.STORE.subscription(aid)["expires_at"]
        check("到期日延长", after >= before + 30 * srv.SUB_DAY - 1, (before, after))

        print("== 3. 订单幂等 ==")
        st2, body2 = post({"out_trade_no": trade, "account_id": aid, "amount_fen": 990,
                           "timestamp": int(time.time()),
                           "sign": sign_for(trade, aid, 990, int(time.time()))})
        # 注意：重放时间戳会不同，sign 用当前 ts 重算；幂等键是订单号，先看签名是否被防重放拦
        # 为避免防重放干扰，这里单独验证 DB 层幂等：用同一订单号、同一 ts 的签名再发
        st2, body2 = post({"out_trade_no": trade, "account_id": aid, "amount_fen": 990,
                           "timestamp": ts, "sign": sign_for(trade, aid, 990, ts)})
        check("重复订单→200 duplicate", st2 == 200 and body2.get("duplicate") is True, (st2, body2))
        after2 = srv.STORE.subscription(aid)["expires_at"]
        check("重复不重复加天数", after2 == after, (after, after2))

        print("== 4. 防重放 ==")
        old_ts = int(time.time()) - srv.PAY_REPLAY_WINDOW_S - 10
        t3 = "PAY-OLD"
        st, body = post({"out_trade_no": t3, "account_id": aid, "amount_fen": 990,
                         "timestamp": old_ts, "sign": sign_for(t3, aid, 990, old_ts)})
        check("过期回调→400", st == 400, (st, body))

        print("== 5. 篡改签名 ==")
        t4 = "PAY-BAD"
        st, body = post({"out_trade_no": t4, "account_id": aid, "amount_fen": 990,
                         "timestamp": int(time.time()), "sign": "0" * 64})
        check("错签名→401", st == 401, (st, body))

        print("== 6. 金额白名单 ==")
        t5 = "PAY-AMT"
        ts5 = int(time.time())
        st, body = post({"out_trade_no": t5, "account_id": aid, "amount_fen": 1,
                         "timestamp": ts5, "sign": sign_for(t5, aid, 1, ts5)})
        check("金额 1 分→400", st == 400, (st, body))

        print("== 7. 账号不存在 ==")
        t6 = "PAY-NOACC"
        ts6 = int(time.time())
        st, body = post({"out_trade_no": t6, "account_id": 999999, "amount_fen": 990,
                         "timestamp": ts6, "sign": sign_for(t6, 999999, 990, ts6)})
        check("无账号→400", st == 400, (st, body))

        print("== 8. 审计写 sub_events ==")
        with srv.STORE.lock, srv.STORE.conn() as c:
            row = c.execute("SELECT * FROM sub_events WHERE detail=? AND kind='pay'",
                            (trade,)).fetchone()
        check("pay 审计存在", row is not None)
    finally:
        httpd.shutdown()
    print()
    if fails:
        print("FAIL:", " / ".join(fails))
        return 1
    print("PAY-CALLBACK-OK 全部通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
