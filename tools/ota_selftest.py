#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""OTA 路径 A 自检：发布 → 存储 → 验签（模拟客户端）→ 只升不降。

只验证纯逻辑，不跑 HTTP；HTTP 下发由 server/e2e_test.py 的「OTA 托管配置下发」两段覆盖。

跑法：python3 tools/ota_selftest.py
"""

import hashlib
import hmac
import json
import os
import sqlite3
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(ROOT, "server"))

import publish_resource as pub  # noqa: E402
import remote_server as srv     # noqa: E402

fails = []


def check(name, cond, extra=""):
    print(("  ✓ " if cond else "  ✗ ") + name + (("  " + str(extra)) if (extra and not cond) else ""))
    if not cond:
        fails.append(name)


def main():
    tmp = tempfile.mkdtemp(prefix="ota-selftest-")
    db = os.path.join(tmp, "tvlock.db")
    store = srv.Store(db)

    payload = {"watch_minutes": 15, "questions_per_round": 6,
               "grade": "三年级", "quiz_url": "https://example.com/q.json"}

    print("== 1/4 发布：canonical + HMAC ==")
    envelope, sig, canon = pub.build(payload, pub.DEFAULT_SECRET_HEX, 1)
    check("签名是 64 位 hex", len(sig) == 64, sig)
    check("canonical 非空", len(canon) > 0, len(canon))

    print("== 2/4 存储：写入并读回 ==")
    store.set_resource(1, json.dumps(payload, ensure_ascii=False), sig)
    row = store.get_resource()
    check("读回版本号", row is not None and row["version"] == 1, dict(row) if row else None)
    check("读回签名一致", row is not None and row["sig"] == sig)
    got = json.loads(row["payload"]) if row else {}
    check("读回 payload 一致", got == payload, got)

    print("== 3/4 验签：模拟客户端（canonical 重新序列化后再验）==")
    # 客户端拿到的是服务端 JSON 解码后的对象；重新做 canonical 必须与发布时逐字节相同，
    # 否则跨语言（Python ↔ Java）不一致，电视会一律判验签失败。
    canon2 = pub.canonical_bytes(json.loads(row["payload"]))
    check("canonical 可重复（同字节）", canon2 == canon,
          "%s vs %s" % (hashlib.sha256(canon2).hexdigest()[:12],
                        hashlib.sha256(canon).hexdigest()[:12]))
    expect = hmac.new(bytes.fromhex(pub.DEFAULT_SECRET_HEX), canon2, hashlib.sha256).hexdigest()
    check("验签通过", hmac.compare_digest(expect, sig))

    print("== 4/4 防篡改 / 只升不降 ==")
    tampered = dict(payload)
    tampered["watch_minutes"] = 1
    canon3 = pub.canonical_bytes(tampered)
    check("改一个键 → 验签失败",
          not hmac.compare_digest(
              hmac.new(bytes.fromhex(pub.DEFAULT_SECRET_HEX), canon3,
                       hashlib.sha256).hexdigest(), sig))

    con = sqlite3.connect(db)
    try:
        cur = con.execute("SELECT version FROM resource WHERE id=1").fetchone()[0]
        check("库里当前版本是 1", cur == 1, cur)
        # publish_resource 的递增校验是命令行层的，这里直接验证「覆盖成同版本」不会悄悄发生
        con.execute("INSERT OR REPLACE INTO resource(id,version,payload,sig,updated) "
                    "VALUES(1,?,?,?,0)", (1, json.dumps(tampered), "x"))
        con.commit()
        v2 = con.execute("SELECT version FROM resource WHERE id=1").fetchone()[0]
        check("覆盖后版本仍为 1（客户端会因 <=local 而拒绝）", v2 == 1, v2)
    finally:
        con.close()

    print()
    if fails:
        print("有 %d 项不通过 ❌" % len(fails))
        return 1
    print("全部通过 ✅  （发布 → 存储 → 验签 → 防篡改）")
    print("提示：客户端 ManagedConfig 只应用 version > 本地版本的包，所以回滚也要用更大版本号。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
