"""设备组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_device:begin/end）。
class 壳只是让这些带 4 空格缩进的方法在模块里是合法 Python，运行时不实例化。

方法内引用 secrets / time 及 self.conn() 均为模块级全局 / 基类设施，内联回类后自然可见。
"""
class _StoreDevicePayload:
# @inline-payload:begin
    def device(self, dev_id):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM devices WHERE id=?", (dev_id,)).fetchone()

    def upsert_device(self, dev_id, pub):
        with self.lock, self.conn() as c:
            row = c.execute("SELECT id, pub FROM devices WHERE id=?", (dev_id,)).fetchone()
            if row is None:
                code = "%06d" % secrets.randbelow(1000000)
                c.execute(
                    "INSERT INTO devices(id,pub,bind_code,bind_exp,created) VALUES(?,?,?,?,?)",
                    (dev_id, pub, code, int(time.time()) + 600, int(time.time())))
                return code
            if row["pub"] != pub:
                # 公钥变了 = 换了设备或有人冒用 id。拒绝，不静默改绑。
                return None
            return c.execute("SELECT bind_code FROM devices WHERE id=?", (dev_id,)).fetchone()["bind_code"]

    # ── 2.1.4 OTA：托管配置包 ──────────────────────────────────────────
    def get_resource(self):
        """当前要下发的托管配置；没有发布过就返回 None。"""
        with self.lock, self.conn() as c:
            return c.execute(
                "SELECT version,payload,sig FROM resource WHERE id=1").fetchone()

    def set_resource(self, version, payload_text, sig_hex):
        """运维发布一份新的托管配置（由 tools/publish_resource.py 调用）。"""
        with self.lock, self.conn() as c:
            c.execute(
                "INSERT OR REPLACE INTO resource(id,version,payload,sig,updated) "
                "VALUES(1,?,?,?,?)",
                (int(version), payload_text, sig_hex, int(time.time())))
            return True

    # ── 2.1.6 OTA 路径 B：APK 更新元数据 ──────────────────────────────
    def get_apk(self):
        with self.lock, self.conn() as c:
            return c.execute(
                "SELECT version_code,version_name,url,sha256,size,sig "
                "FROM apk_release WHERE id=1").fetchone()

    def set_apk(self, version_code, version_name, url, sha256, size, sig_hex):
        with self.lock, self.conn() as c:
            c.execute(
                "INSERT OR REPLACE INTO apk_release"
                "(id,version_code,version_name,url,sha256,size,sig,updated) "
                "VALUES(1,?,?,?,?,?,?,?)",
                (int(version_code), version_name, url, sha256, int(size),
                 sig_hex, int(time.time())))
            return True

    def rotate_bind_code(self, dev_id):
        """给「未绑定」设备换一张新码并续期 10 分钟。已绑定的不动。"""
        with self.lock, self.conn() as c:
            code = "%06d" % secrets.randbelow(1000000)
            cur = c.execute(
                "UPDATE devices SET bind_code=?, bind_exp=? "
                "WHERE id=? AND account_id IS NULL",
                (code, int(time.time()) + 600, dev_id))
            return code if cur.rowcount else None

    def touch(self, dev_id, status_json):
        with self.lock, self.conn() as c:
            c.execute("UPDATE devices SET last_seen=?, status=? WHERE id=?",
                      (int(time.time()), status_json, dev_id))

    def pending(self, dev_id, limit=10):
        with self.lock, self.conn() as c:
            rows = c.execute(
                "SELECT id,op,args FROM commands WHERE device_id=? AND delivered=0 "
                "ORDER BY id LIMIT ?", (dev_id, limit)).fetchall()
            if rows:
                ids = [r["id"] for r in rows]
                c.execute("UPDATE commands SET delivered=1 WHERE id IN (%s)"
                          % ",".join("?" * len(ids)), ids)
            return rows

    def enqueue(self, dev_id, op, args, account_id=None):
        with self.lock, self.conn() as c:
            # 2.1.9：记下是哪个账号下的命令。多户后「谁把孩子电视锁了」要查得到。
            c.execute("INSERT INTO commands(device_id,op,args,created,account_id) "
                      "VALUES(?,?,?,?,?)",
                      (dev_id, op, json.dumps(args or {}, ensure_ascii=False),
                       int(time.time()), account_id))

    def bind_code_ok(self, code):
        """注册前预检绑定码：不落库，只回答「这个码现在能不能用」。

        2.1.4：注册流程原来是「建账号 → bind → 丢弃返回值」，填错码也照样注册成功，
        家长登录后只看到「还没有绑定电视」，不知道是自己输错了。先预检就能当场报错。
        """
        with self.lock, self.conn() as c:
            row = c.execute("SELECT bind_exp FROM devices WHERE bind_code=?", (code,)).fetchone()
            if row is None:
                return "绑定码不对，或者已经在别处用过了"
            if row["bind_exp"] < int(time.time()):
                return "绑定码已过期，请回到电视「家长设置」页刷新后重试"
            return None

    def bind(self, code, account_id):
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM devices WHERE bind_code=?", (code,)).fetchone()
            if row is None:
                return "绑定码不对，或者已经在别处用过了"
            if row["bind_exp"] < int(time.time()):
                return "绑定码已过期，请回到电视「家长设置」页刷新后重试"
            # 2.1.4：**跨租户抢绑防护**（商用多户的头号问题）。
            # 旧实现只要码对就直接 UPDATE account_id —— 已经绑在 A 家的电视，
            # 只要 B 家拿到/枚举到它当前的码，就能把归属改成 B，A 家 devices_of()
            # 立刻查不到、完全无感，之后还能对这台电视下发 force_rest/release。
            # 现在：已绑定到**别的**账号一律拒绝；已绑定到**自己**则幂等放行（重扫同一台不报错）。
            owner = row["account_id"]
            if owner is not None and int(owner) != int(account_id):
                return "这台电视已绑定其他账号，请联系售后解绑后再绑定"
            # 2.1.12：套餐设备数上限。基础档 1 台，第二台起加钱。
            lim = c.execute("SELECT device_limit FROM accounts WHERE id=?",
                            (account_id,)).fetchone()
            limit = int(lim["device_limit"] or 1) if lim else 1
            used = c.execute("SELECT COUNT(*) n FROM devices WHERE account_id=?",
                             (account_id,)).fetchone()["n"]
            if owner is None and used >= limit:
                return "当前套餐最多绑定 %d 台电视，需要加设备请联系售后" % limit
            # 一次性：绑完立刻换新码，旧码失效
            new_code = "%06d" % secrets.randbelow(1000000)
            c.execute("UPDATE devices SET account_id=?, bind_code=?, bind_exp=? WHERE id=?",
                      (account_id, new_code, int(time.time()) + 600, row["id"]))
            return None

    def unbind_device(self, dev_id):
        """运维解绑：把设备从当前账号摘下来（account_id 置空），旧绑定码同时作废。

        2.1.4 加了归属校验后，没有解绑入口就会「换家长 / 二手转卖 / 装错户」全部卡死。
        运维用 `python3 -c` 或 sqlite3 直接调即可，见 server/README-部署.md。
        """
        with self.lock, self.conn() as c:
            cur = c.execute(
                "UPDATE devices SET account_id=NULL, bind_code=NULL, bind_exp=0 WHERE id=?",
                (dev_id,))
            return cur.rowcount > 0
# @inline-payload:end
