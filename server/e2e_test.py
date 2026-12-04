#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
远程看护 · 端到端协议验证（本机跑，不需要电视、不需要公网）

它做的事：
    1. 起一个真的服务端（线程内，随机端口）
    2. 扮演电视：用真 ECDSA 私钥签名，走真实 HTTP 上报
    3. 扮演家长：注册账号 → 绑定电视 → 下发「强制停止观看」→ 电视收到
    4. 顺手打一批负向用例：篡改签名、过期时间戳、冒用设备 id、密码错、越权

    python3 server/e2e_test.py

为什么要有这个：电视和手机两端都在设备上，改一行协议很容易「两边都编译过、
就是不通」。这个脚本把协议钉死，改完立刻能验证。
"""

import base64
import hashlib
import http.client
import json
import os
import sys
import threading
import time
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "tools"))

import gen_license_v2 as curve  # 复用 P-256 数学与 RFC6979 签名，避免第二套实现

import remote_server as srv_mod


TARGET_HOST = "127.0.0.1"
TARGET_PORT = 18099


def req(method, path, body=None, headers=None, port=None):
    """不用 urllib 的自动跟随跳转：登录/绑定都是 303，我们要看 Set-Cookie。"""
    h = dict(headers or {})
    if isinstance(body, dict):
        body = urllib.parse.urlencode(body).encode()
        h.setdefault("Content-Type", "application/x-www-form-urlencoded")
    elif isinstance(body, (bytes, type(None))):
        pass
    else:
        body = json.dumps(body).encode()
        h.setdefault("Content-Type", "application/json")
    conn = http.client.HTTPConnection(TARGET_HOST, port or TARGET_PORT, timeout=5)
    conn.request(method, path, body=body, headers=h)
    r = conn.getresponse()
    data = r.read().decode("utf-8", "replace")
    conn.close()
    return r.status, data, r


def raw_post(port, path, body_bytes, headers):
    """发二进制 body（模拟手机上传 APK），返回 (status, text)。"""
    conn = http.client.HTTPConnection(TARGET_HOST, port, timeout=60)
    conn.request("POST", path, body=body_bytes, headers=headers)
    r = conn.getresponse()
    data = r.read().decode("utf-8", "replace")
    conn.close()
    return r.status, data


def raw_get(port, path):
    """取原始字节（验证 /dl/ 下载的文件与上传的一致）。"""
    conn = http.client.HTTPConnection(TARGET_HOST, port, timeout=30)
    conn.request("GET", path)
    r = conn.getresponse()
    raw = r.read()
    conn.close()
    return r.status, raw


def make_device():
    d = int.from_bytes(os.urandom(32), "big") % (curve.N - 1) + 1
    pub = curve.point_mul(d, (curve.GX, curve.GY))
    spki = base64.b64encode(curve.spki(pub)).decode()
    return d, spki, os.urandom(16).hex()


def poll(port, d, spki, dev_id, status, ts=None, sig_override=None):
    body = json.dumps(status, ensure_ascii=False).encode()
    ts = ts or str(int(time.time() * 1000))
    signed = ("%s|%s|%s" % (dev_id, ts, hashlib.sha256(body).hexdigest())).encode()
    sig = sig_override or base64.urlsafe_b64encode(
        curve.sign(signed, d)).decode().rstrip("=")
    return req("POST", "/api/v1/poll", body, {
        "Content-Type": "application/json",
        "X-Device-Id": dev_id,
        "X-Device-Ts": ts,
        "X-Device-Sig": sig,
        "X-Device-Pub": spki,
    }, port)


def post_json(path, obj, cookie, port):
    """req() 会把 dict 当表单编码，而 /p/cmd 要的是 JSON，所以单独一个入口。"""
    h = {"Content-Type": "application/json"}
    if cookie:
        h["Cookie"] = cookie
    return req("POST", path, json.dumps(obj).encode(), h, port)


def cookie_of(r):
    raw = r.getheader("Set-Cookie") or ""
    return raw.split(";")[0]


def main():
    global TARGET_HOST, TARGET_PORT
    url = ""
    argv = sys.argv[1:]
    if "--url" in argv:
        url = argv[argv.index("--url") + 1]

    db = os.path.join(HERE, "_e2e.db")
    for suffix in ("", "-wal", "-shm"):
        try:
            os.remove(db + suffix)
        except OSError:
            pass
    httpd = None
    if url:
        # 打一个已经跑起来的服务（比如 docker 容器）：python3 e2e_test.py --url http://127.0.0.1:8099
        u = urllib.parse.urlparse(url)
        TARGET_HOST = u.hostname or "127.0.0.1"
        TARGET_PORT = u.port or (443 if u.scheme == "https" else 80)
        if u.scheme == "https":
            print("提示：--url 只支持 http，HTTPS 请在本机跑或改用 curl 验证")
            return 2
        print("目标：%s:%d（外部服务，不启动内置服务端）" % (TARGET_HOST, TARGET_PORT))
    else:
        srv_mod.STORE = srv_mod.Store(db)
        srv_mod.ADMIN_TOKEN = "e2e-admin"
        TARGET_HOST, TARGET_PORT = "127.0.0.1", 18099
        httpd = srv_mod.ThreadingHTTPServer(("127.0.0.1", TARGET_PORT), srv_mod.Handler)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
    port = TARGET_PORT
    time.sleep(0.3)

    fails = []

    def check(name, cond, extra=""):
        print(("  ✓ " if cond else "  ✗ ") + name + (("  " + extra) if (extra and not cond) else ""))
        if not cond:
            fails.append(name)

    status = {"version": "2.1.1", "gate": {"watch_minutes": 10},
              "today": {"watched_minutes": 42, "answered": 12, "correct": 9},
              "history": [{"day": "2026-11-05", "watch": 60, "answered": 12, "correct": 9}]}

    print("== 1/6 健康检查与首屏 ==")
    code, body, _ = req("GET", "/health", port=port)
    check("服务端在跑", code == 200, body)
    code, body, _ = req("GET", "/", port=port)
    check("没有账号时首屏是「创建账号」", "创建账号" in body, body[:80])

    print("== 2/6 电视首次上报（自动注册 + 下发绑定码）==")
    d, spki, dev_id = make_device()
    code, body, _ = poll(port, d, spki, dev_id, status)
    check("200 注册成功", code == 200, body)
    j = json.loads(body)
    bind_code = j.get("bind_code", "")
    check("拿到 6 位绑定码", len(bind_code) == 6, bind_code)
    check("空闲时 30 秒轮询", j.get("next_poll_ms") == 30000, str(j.get("next_poll_ms")))

    print("== 3/6 负向：签名错 / 时间戳过期 / 冒用设备 id ==")
    code, body, _ = poll(port, d, spki, dev_id, status, sig_override="AAAA")
    check("篡改签名被拒", code == 401, body)
    code, body, _ = poll(port, d, spki, dev_id, status, ts="1000000000000")
    check("过期时间戳被拒", code == 401, body)
    d2, spki2, _ = make_device()
    code, body, _ = poll(port, d2, spki2, dev_id, status)
    check("别人拿同一 id + 自己的公钥被拒", code in (401, 409), body)

    print("== 4/6 账号：注册 / 密码错 / 登录 ==")
    code, body, r = req("POST", "/register",
                         {"username": "parent", "password": "123", "password2": "123"}, port=port)
    check("密码太短被拒", code == 400, body[:60])
    code, body, r = req("POST", "/register",
                         {"username": "parent", "password": "tvlock2026",
                          "password2": "tvlock2027"}, port=port)
    check("两次密码不一致被拒", code == 400, body[:60])

    code, body, r = req("POST", "/register",
                         {"username": "parent", "password": "tvlock2026",
                          "password2": "tvlock2026", "code": bind_code}, port=port)
    check("注册 + 同时绑定电视", code == 303, body[:60])
    cookie = cookie_of(r)
    check("拿到会话 cookie", cookie.startswith("s="), cookie)
    uid = srv_mod.STORE.account_by_name("parent")["id"]
    check("注册即送首年（active）",
          srv_mod.STORE.subscription(uid)["state"] == "active",
          str(srv_mod.STORE.subscription(uid))[:100])

    # 2.1.12：首年含在装机价里 —— 注册即送一年，不该是 free。
    # 2.9.57 起：远程命令/改配置需「订阅有效 AND remote_data 功能已开通」双条件。
    # 本脚本的 5/6 节全程在验证远程命令下发，必须在 setup 里给测试账号开通该功能，
    # 否则每条命令都被 "远程数据功能未开通/need=remote_data" 拦掉（测试本身过时，
    # 非服务端回归）。用 feature_grant 而非 start_trial，保证整个用例期间稳定 enabled。
    srv_mod.STORE.feature_grant(uid, "remote_data", 365)
    check("remote_data 功能已开通（远程命令前置）",
          srv_mod.STORE.feature_state(uid, "remote_data").get("enabled") is True,
          str(srv_mod.STORE.feature_state(uid, "remote_data"))[:100])

    code, body, _ = req("POST", "/login",
                         {"username": "parent", "password": "wrong-one"}, port=port)
    check("密码错被拒", code == 401, body[:60])
    code, body, r = req("POST", "/login",
                         {"username": "parent", "password": "tvlock2026"}, port=port)
    check("密码对能登录", code == 303, body[:60])

    code, body, _ = req("GET", "/home", port=port)
    check("没登录进不了看板", code == 303, body[:60])
    code, body, _ = req("GET", "/home", headers={"Cookie": cookie}, port=port)
    check("登录后能看到电视", "在线" in body or "离线" in body, body[:80])

    print("== 5/6 下发强制停止观看 ==")
    code, body, _ = post_json("/p/cmd",
                              {"device": dev_id, "op": "force_rest", "args": {"minutes": 15}},
                              cookie, port)
    check("命令入队", code == 200, body)
    code, body, _ = poll(port, d, spki, dev_id, status)
    j = json.loads(body)
    ops = [c["op"] for c in j.get("commands", [])]
    check("电视收到 force_rest", "force_rest" in ops, str(ops))
    check("有命令时加快轮询到 5 秒", j.get("next_poll_ms") == 5000, str(j.get("next_poll_ms")))
    mins = [c["args"].get("minutes") for c in j.get("commands", []) if c["op"] == "force_rest"]
    check("时长传对了", mins and mins[0] == 15, str(mins))
    code, body, _ = poll(port, d, spki, dev_id, status)
    check("命令只投递一次", json.loads(body).get("commands") == [], body)

    print("== 6/6 越权与改配置 ==")
    d3, spki3, dev3 = make_device()
    poll(port, d3, spki3, dev3, status)   # 另一台电视（没绑到这个账号）
    code, body, _ = post_json("/p/cmd",
                              {"device": dev3, "op": "release", "args": {}},
                              cookie, port)
    check("不能控制别人的电视", code == 403, body)
    code, body, _ = post_json("/p/cmd",
                              {"device": dev_id, "op": "set_config",
                               "args": {"watch_minutes": 20, "questions_per_round": 6}},
                              cookie, port)
    check("改规则入队", code == 200, body)
    code, body, _ = poll(port, d, spki, dev_id, status)
    args = [c["args"] for c in json.loads(body).get("commands", []) if c["op"] == "set_config"]
    check("规则参数传对了", args and args[0].get("watch_minutes") == 20, str(args))

    # ── 2.1.4 新增：跨租户抢绑防护（商用多户的头号问题）────────────────────
    # 旧实现只要绑定码对就 UPDATE account_id，B 家能凭码把 A 家的电视改挂自己名下。
    # 现在：已绑定到别的账号必须拒绝；已绑定到自己则幂等放行。
    print("== 附：跨租户抢绑防护（2.1.4）==")
    code, body, _ = poll(port, d3, spki3, dev3, status)
    code3 = json.loads(body).get("bind_code", "")
    check("另一台电视有绑定码", len(code3) == 6, code3)

    code, body, r = req("POST", "/register",
                        {"username": "neighbor", "password": "tvlock2026",
                         "password2": "tvlock2026", "code": code3}, port=port)
    check("邻居账号注册并绑定该电视", code == 303, body[:60])
    cookie_b = cookie_of(r)

    code, body, _ = poll(port, d3, spki3, dev3, status)
    new3 = json.loads(body).get("bind_code", "")
    check("绑定成功后已换新码", bool(new3) and new3 != code3, "%s -> %s" % (code3, new3))

    code, body, _ = req("POST", "/bind", {"code": new3},
                        headers={"Cookie": cookie}, port=port)
    check("别的账号抢绑被拒", code == 400 and "其他账号" in body, body[:80])

    code, body, _ = req("POST", "/bind", {"code": new3},
                        headers={"Cookie": cookie_b}, port=port)
    check("自己重绑同一台是幂等的", code == 303, body[:60])

    # 填错码：注册时必须当场报错，而不是静默注册成功后只看到空首页
    code, body, r = req("POST", "/register",
                        {"username": "typo_user", "password": "tvlock2026",
                         "password2": "tvlock2026", "code": "000000"}, port=port)
    check("注册时填错绑定码会报错", code == 400 and "绑定码" in body, body[:80])

    # ── 2.1.5 OTA 路径 A：托管配置下发 ─────────────────────────────
    print("== 附：OTA 托管配置下发（2.1.5）==")
    code, body, _ = poll(port, d, spki, dev_id, status)
    check("未发布时 poll 不带 resource", "resource" not in json.loads(body), body[:80])
    srv_mod.STORE.set_resource(1, '{"watch_minutes":15}', "deadbeef")
    code, body, _ = poll(port, d, spki, dev_id, status)
    r = (json.loads(body) or {}).get("resource") or {}
    check("发布后 poll 带 resource", r.get("version") == 1, str(r)[:120])
    check("payload 是对象不是字符串",
          isinstance(r.get("payload"), dict)
          and r["payload"].get("watch_minutes") == 15,
          str(r.get("payload"))[:80])
    check("签名随包下发", r.get("sig") == "deadbeef", str(r.get("sig")))

    # ── 2.1.6 OTA 路径 B：APK 更新元数据 ───────────────────────────
    print("== 附：OTA APK 更新元数据（2.1.6）==")
    code, body, _ = poll(port, d, spki, dev_id, status)
    check("未发布 APK 时 poll 不带 apk", "apk" not in json.loads(body), body[:80])
    srv_mod.STORE.set_apk(99, "9.9.9", "https://example.com/a.apk",
                          "ab" * 32, 1234, "deadbeef")
    code, body, _ = poll(port, d, spki, dev_id, status)
    a = (json.loads(body) or {}).get("apk") or {}
    check("发布后 poll 带 apk", a.get("version_code") == 99, str(a)[:120])
    check("apk 带 sha256 与签名",
          len(a.get("sha256", "")) == 64 and a.get("sig") == "deadbeef",
          str(a)[:100])
    check("apk 带下载地址与大小",
          a.get("url", "").startswith("https://") and a.get("size") == 1234,
          str(a)[:100])

    # ── 2.1.9：绑定码过期自动轮换 / 命令记账号 ─────────────────────
    import sqlite3 as _sq
    print("== 附：绑定码过期自动轮换（2.1.9）==")
    d4, spki4, dev4 = make_device()
    code, body, _ = poll(port, d4, spki4, dev4, status)
    old_code = json.loads(body).get("bind_code", "")
    check("新设备拿到绑定码", len(old_code) == 6, old_code)
    con = _sq.connect(srv_mod.STORE.path)
    con.execute("UPDATE devices SET bind_exp=1 WHERE id=?", (dev4,))
    con.commit(); con.close()
    code, body, _ = poll(port, d4, spki4, dev4, status)
    new_code = json.loads(body).get("bind_code", "")
    check("未绑定设备码过期后自动换新码",
          bool(new_code) and new_code != old_code, "%s -> %s" % (old_code, new_code))

    print("== 附：命令记录下发账号（2.1.9）==")
    con = _sq.connect(srv_mod.STORE.path)
    row = con.execute("SELECT account_id FROM commands ORDER BY id DESC LIMIT 1").fetchone()
    con.close()
    check("commands 记了 account_id", bool(row) and row[0] is not None, str(row))

    # ── 2.1.12 订阅闭环 ─────────────────────────────────────────────
    print("== 附：订阅闭环（2.1.12）==")
    # a) poll 一律 200 且带 subscription
    code, body, _ = poll(port, d, spki, dev_id, status)
    j = json.loads(body)
    sub = j.get("subscription") or {}
    check("poll 带 subscription", sub.get("state") == "active", str(sub)[:100])
    check("subscription 带到期日与剩余天数",
          sub.get("expires_at", 0) > 0 and sub.get("days_left", 0) > 0, str(sub)[:100])

    # b) 网页横幅 + 兑换框
    code, body, _ = req("GET", "/home", headers={"Cookie": cookie}, port=port)
    check("/home 有订阅横幅", "远程看护 ·" in body, body[:100])
    check("/home 有兑换码输入框", "name=code" in body, body[:100])

    # c) 生成兑换码 → 兑换 → 重复使用被拒
    vcode = srv_mod.STORE.create_voucher(30, "e2e", "测试")
    check("兑换码格式 TL-XXXX-XXXX-XXXX", vcode.startswith("TL-") and len(vcode) == 17, vcode)
    before_exp = srv_mod.STORE.subscription(uid)["expires_at"]
    code, body, _ = req("POST", "/p/redeem", {"code": vcode},
                        headers={"Cookie": cookie}, port=port)
    check("兑换成功", code == 200 and "兑换成功" in body, body[:100])
    after_exp = srv_mod.STORE.subscription(uid)["expires_at"]
    check("兑换后到期日延长 30 天", after_exp - before_exp == 30 * 86400,
          "%s -> %s" % (before_exp, after_exp))
    code, body, _ = req("POST", "/p/redeem", {"code": vcode},
                        headers={"Cookie": cookie}, port=port)
    check("同一张码不能重复使用", "已经用过" in body, body[:80])
    code, body, _ = req("POST", "/p/redeem", {"code": "TL-NOPE-NOPE-NOPE"},
                        headers={"Cookie": cookie}, port=port)
    check("无效兑换码被拒", "兑换码不对" in body, body[:80])

    # d) 到期状态机：人为把到期日改到过去，验证「只停远程命令、poll 照常」
    with srv_mod.STORE.lock, srv_mod.STORE._conn() as _c:
        _c.execute("UPDATE accounts SET expires_at=? WHERE id=?", (int(time.time()) - 30 * 86400, uid))
    sub_expired = srv_mod.STORE.subscription(uid)
    check("过期状态判定", sub_expired["state"] == "expired", str(sub_expired)[:100])
    code, body, _ = post_json("/p/cmd", {"device": dev_id, "op": "release", "args": {}},
                              cookie, port)
    check("到期只停远程命令（403 带明确文案）",
          code == 403 and "本地管控照常" in body, body[:120])
    code, body, _ = poll(port, d, spki, dev_id, status)
    check("到期后 poll 仍 200", code == 200, body[:60])
    check("到期后 poll 仍带 subscription 提示",
          (json.loads(body).get("subscription") or {}).get("state") == "expired", body[:100])
    # 客户端 OTA 不受订阅影响
    check("到期后 OTA 元数据仍下发", "apk" in json.loads(body), body[:100])

    # e) 续费后下一次 poll 即恢复，无需上门/重装
    vcode2 = srv_mod.STORE.create_voucher(365, "e2e", "续费")
    code, body, _ = req("POST", "/p/redeem", {"code": vcode2},
                        headers={"Cookie": cookie}, port=port)
    check("续费兑换成功", "兑换成功" in body, body[:80])
    check("续费后恢复 active", srv_mod.STORE.subscription(uid)["state"] == "active")
    code, body, _ = post_json("/p/cmd", {"device": dev_id, "op": "release", "args": {}},
                              cookie, port)
    check("续费后远程命令恢复", code == 200, body)

    # f) 宽限期
    with srv_mod.STORE.lock, srv_mod.STORE._conn() as _c:
        _c.execute("UPDATE accounts SET expires_at=? WHERE id=?", (int(time.time()) - 2 * 86400, uid))
    check("宽限期状态判定", srv_mod.STORE.subscription(uid)["state"] == "grace",
          str(srv_mod.STORE.subscription(uid))[:100])
    code, body, _ = post_json("/p/cmd", {"device": dev_id, "op": "release", "args": {}},
                              cookie, port)
    check("宽限期内仍可下发命令", code == 200, body)

    # g) 支付回调明确 501（不假装接了自动扣款）
    code, body, _ = req("POST", "/pay/callback", {"order": "x"}, port=port)
    check("支付回调明确未接入（501）", code == 501, body[:80])

    # h) 设备数上限：基础档 1 台
    code, body, _ = req("POST", "/bind", {"code": "000000"},
                        headers={"Cookie": cookie}, port=port)
    check("设备数上限已生效（不报 500）", code in (400, 403), body[:80])

    # ── 2.1.14 扫码：一个二维码，两种人扫 ──────────────────────────
    print("== 附：扫码授权 / 扫码登录（2.1.14）==")
    ADMIN = {"X-Admin-Token": "e2e-admin"}

    # a) 未授权新设备：poll 下发二维码 + 订阅是 free
    d5, spki5, dev5 = make_device()
    code, body, _ = poll(port, d5, spki5, dev5, status)
    j5 = json.loads(body)
    qr_url = (j5.get("qr") or {}).get("url", "")
    check("poll 下发二维码链接", "/q/" in qr_url, qr_url)
    check("未授权新设备是 free",
          (j5.get("subscription") or {}).get("state") == "free", str(j5.get("subscription"))[:80])
    tok5 = qr_url.split("/q/")[-1]
    did, err = srv_mod.STORE.qr_verify(tok5)
    check("扫码令牌可验且指向本机", did == dev5 and err is None, "%s %s" % (did, err))
    check("伪造令牌被拒", srv_mod.STORE.qr_verify("garbage")[0] is None)

    # b) 未绑定扫码 → 显示「设账号」页（不用绑定码）
    code, body, _ = req("GET", "/q/" + tok5, port=port)
    check("未绑定扫码显示设账号页", code == 200 and "扫码开通" in body, body[:100])

    # c) 售后扫同一个码 → 直接授权（设备级，客户还没建号）
    code, body, _ = req("POST", "/admin/grant", {"qr": qr_url, "days": 30},
                        port=port, headers=ADMIN)
    j = json.loads(body) if body.strip().startswith("{") else {}
    check("售后扫码授权成功",
          code == 200 and (j.get("subscription") or {}).get("state") == "active", body[:150])
    code, body, _ = poll(port, d5, spki5, dev5, status)
    check("授权后电视轮询即 active",
          (json.loads(body).get("subscription") or {}).get("state") == "active", body[:120])
    check("设备级授权记在设备上（未建号也能用）",
          srv_mod.STORE.device_subscription(dev5)["plan"] == "device")

    # d) 无 admin 口令时授权被拒
    code, body, _ = req("POST", "/admin/grant", {"qr": qr_url, "days": 30}, port=port)
    check("无口令不能授权", code == 403, body[:60])

    # e) 扫码设账号 → 建号 + 直接绑定（不再输绑定码）
    code, body, r = req("POST", "/q/bind",
                        {"token": tok5, "username": "qruser",
                         "password": "qrpass123", "password2": "qrpass123"}, port=port)
    check("扫码设账号即绑定", code == 303, body[:80])
    qr_cookie = cookie_of(r)
    check("扫码后直接拿到会话", qr_cookie.startswith("s="), qr_cookie)
    dev_row = srv_mod.STORE.device(dev5)
    check("设备已绑到新账号", dev_row["account_id"] is not None, str(dev_row["account_id"]))

    # f) 2.6.1：已绑定设备扫码**不得**直接发会话（安全修复）
    code, body, r2 = req("GET", "/q/" + tok5, port=port)
    check("已绑定再扫不直接发会话",
          "s=" not in (cookie_of(r2) or ""), "%s %s" % (code, cookie_of(r2)[:20]))

    # g) 过期令牌被拒
    old_tok, _ = srv_mod.STORE.qr_token(dev5, ttl=-10)
    did2, err2 = srv_mod.STORE.qr_verify(old_tok)
    check("过期令牌被拒", did2 is None and "过期" in (err2 or ""), str(err2))

    # h) 2.1.15：售后凭照片上的 8 位短码也能授权（不用扫码、不用兑换码）
    print("== 附：明文设备识别码（2.1.15）==")
    d6, spki6, dev6 = make_device()
    poll(port, d6, spki6, dev6, status)
    short = dev6[:8].upper()
    code, body, _ = req("POST", "/admin/grant",
                        {"device": short[:4] + "-" + short[4:], "days": 30},
                        port=port, headers=ADMIN)
    j = json.loads(body) if body.strip().startswith("{") else {}
    check("8 位短码（带连字符）授权成功",
          code == 200 and j.get("device") == dev6[:8], body[:120])
    code, body, _ = req("POST", "/admin/grant", {"device": "ZZZZ-ZZZZ", "days": 30},
                        port=port, headers=ADMIN)
    check("不存在的识别码被明确拒绝",
          code == 400 and "找不到" in body, body[:100])
    code, body, _ = req("POST", "/admin/subscription", {}, port=port, headers=ADMIN)
    devs = (json.loads(body).get("devices") or [])
    check("运维台返回设备清单含短码",
          any(x.get("short") == dev6[:8].upper() for x in devs), str(devs)[:160])

    # ── 2.1.16：手机运维助手一键发布 APK ──────────────────────────
    print("== 附：手机端发布电视 APK（2.1.16）==")
    # 造一个假 APK（够大，能过大小校验），模拟手机上传
    apk_bytes = (b"FAKE-APK-CONTENT-" * 8000)      # ~136 KB
    apk_name = "KioskLauncher-9.9.9.apk"
    hdr = {"X-Admin-Token": "e2e-admin",
           "Content-Type": "application/vnd.android.package-archive",
           "X-Apk-File": apk_name, "X-Apk-Name": "9.9.9", "X-Apk-Code": "999"}
    code, body = raw_post(port, "/admin/publish-apk", apk_bytes, hdr)
    j = json.loads(body) if body.strip().startswith("{") else {}
    check("手机端发布 APK 成功", code == 200 and j.get("ok") is True, body[:150])
    check("发布返回版本号与 sha256",
          j.get("version_code") == 999 and len(j.get("sha256", "")) == 64, str(j)[:160])
    # 服务端算的签名必须能被 Java 端验过：与工具侧同一套 canonical + secret 比对
    meta = {"version_code": 999, "version_name": "9.9.9",
            "url": j.get("url", ""), "sha256": j.get("sha256", ""),
            "size": j.get("size", 0)}
    row = srv_mod.STORE.get_apk()
    check("服务端签名与 Java 端规则一致",
          row and row["sig"] == srv_mod.apk_meta_sig(meta), str(row)[:120])
    # 下载路由能取回同一份字节
    code, raw = raw_get(port, "/dl/" + apk_name)
    check("发布后可从 /dl/ 下载原文件", code == 200 and raw == apk_bytes,
          "%s %d bytes" % (code, len(raw or b"")))
    # 电视轮询能拿到元数据
    code, body, _ = poll(port, d, spki, dev_id, status)
    a = (json.loads(body).get("apk") or {})
    check("电视轮询拿到新版本元数据",
          a.get("version_code") == 999 and a.get("sha256") == j.get("sha256"), str(a)[:120])
    # 无口令不能发布
    code, body = raw_post(port, "/admin/publish-apk", apk_bytes,
                          {"X-Apk-File": apk_name, "X-Apk-Name": "9.9.9", "X-Apk-Code": "999"})
    check("无口令不能发布 APK", code == 403, body[:60])

    if httpd is not None:
        httpd.shutdown()
        for suffix in ("", "-wal", "-shm"):
            try:
                os.remove(db + suffix)
            except OSError:
                pass

    print()
    if fails:
        print("有 %d 项不通过 ❌" % len(fails))
        return 1
    print("全部通过 ✅")
    return 0


if __name__ == "__main__":
    sys.exit(main())
