"""扫码授权组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_qr:begin/end）。
class 壳只是让这些带 4 空格缩进的方法在模块里是合法 Python，运行时不实例化。
方法内引用 secrets / time / self.conn() / self._qr_secret() / self.device_subscription() / self.subscription() 均为模块级全局或类内方法，内联回类后自然可见。
"""
class _Store_store_qr_Payload:
# @inline-payload:begin
    def _qr_secret(self):
        """二维码签名密钥：首次生成后存 meta，重启不变。"""
        with self.lock, self.conn() as c:
            row = c.execute("SELECT value FROM meta WHERE key='qr_secret'").fetchone()
            if row:
                return row["value"]
            v = secrets.token_hex(32)
            c.execute("INSERT OR IGNORE INTO meta(key,value) VALUES('qr_secret',?)", (v,))
            row = c.execute("SELECT value FROM meta WHERE key='qr_secret'").fetchone()
            return row["value"] if row else v

    def qr_token(self, dev_id, ttl=86400):
        """给一台设备签发扫码令牌（默认 24 小时）。内容不可伪造：HMAC(secret, id|exp)。"""
        exp = int(time.time()) + ttl
        msg = "%s|%d" % (dev_id, exp)
        sig = hmac.new(bytes.fromhex(self._qr_secret()), msg.encode(),
                       hashlib.sha256).hexdigest()[:32]
        raw = "%s|%d|%s" % (dev_id, exp, sig)
        return base64.urlsafe_b64encode(raw.encode()).decode().rstrip("="), exp

    def qr_verify(self, token):
        """验扫码令牌。返回 (dev_id, None) 或 (None, 中文错误)。"""
        token = (token or "").strip()
        try:
            raw = base64.urlsafe_b64decode(token + "=" * (-len(token) % 4)).decode()
            dev_id, exp_s, sig = raw.rsplit("|", 2)
            exp = int(exp_s)
        except Exception:
            return None, "二维码格式不对，请在电视上重新打开"
        if exp < int(time.time()):
            return None, "二维码已过期，请在电视上刷新后重新扫码"
        msg = "%s|%d" % (dev_id, exp)
        want = hmac.new(bytes.fromhex(self._qr_secret()), msg.encode(),
                        hashlib.sha256).hexdigest()[:32]
        if not hmac.compare_digest(want, sig):
            return None, "二维码无效"
        return dev_id, None

    def device_subscription(self, dev_id):
        """设备的订阅态：已绑定看账号，未绑定看设备级授权（grant_until）。"""
        with self.lock, self.conn() as c:
            d = c.execute("SELECT account_id, grant_until FROM devices WHERE id=?",
                          (dev_id,)).fetchone()
        if d is None:
            return None
        if d["account_id"]:
            return self.subscription(d["account_id"])
        now = int(time.time())
        g = int(d["grant_until"] or 0)
        if g <= 0:
            state = "free"
        elif g > now:
            state = "active"
        elif g + GRACE_DAYS * SUB_DAY > now:
            state = "grace"
        else:
            state = "expired"
        # 2.9.69：剩余天数改为「向下取整」。
        # 原来向上取整会让"还剩 6 天 20 小时"显示成 7 天，与 notice 的精确天数不一致，
        # 家长看到"剩 0 天"却同时写"还有 7 天"。向下取整后两者同源。
        days_left = max(0, (g - now) // SUB_DAY)
        grace_left = max(0, (g + GRACE_DAYS * SUB_DAY - now + SUB_DAY - 1) // SUB_DAY)
        sub = {"state": state, "expires_at": g, "days_left": days_left,
               "grace_left": grace_left, "plan": "device", "device_limit": 1}
        sub["notice"] = sub_notice(sub)
        sub["notice_level"] = ("info" if state == "active" and days_left > 7
                               else "warn" if state == "active" and days_left > 2
                               else "urgent")
        return sub

    def resolve_device_id(self, text):
        """把售后读到的「设备识别码」解析成完整 device_id。

        支持完整 16 位、前 8 位短码（电视屏上显示的 XXXX-XXXX）、以及带连字符写法。
        短码不唯一时明确报错，绝不随便选一台授权。
        """
        t = (text or "").strip().lower().replace("-", "")
        if not t:
            return None, "设备识别码为空"
        with self.lock, self.conn() as c:
            row = c.execute("SELECT id FROM devices WHERE lower(id)=?", (t,)).fetchone()
            if row:
                return row["id"], None
            rows = c.execute(
                "SELECT id FROM devices WHERE lower(substr(id,1,?))=?",
                (len(t), t)).fetchall()
        if len(rows) == 1:
            return rows[0]["id"], None
        if len(rows) > 1:
            return None, "这个识别码有多台设备匹配，请用完整识别码"
        return None, "找不到这个设备识别码，请确认电视已联网上报过"

    def list_devices_summary(self):
        """运维台设备清单：短码、归属、在线、订阅状态。售后可对着客户照片核对。"""
        with self.lock, self.conn() as c:
            rows = c.execute(
                "SELECT id,account_id,last_seen FROM devices ORDER BY last_seen DESC").fetchall()
            accs = {r["id"]: r["username"]
                    for r in c.execute("SELECT id,username FROM accounts")}
        now = int(time.time())
        out = []
        for r in rows:
            sub = self.device_subscription(r["id"])
            out.append({
                "device": r["id"],
                "short": r["id"][:8].upper(),
                "account": accs.get(r["account_id"], "") if r["account_id"] else "",
                "bound": r["account_id"] is not None,
                "online": (now - int(r["last_seen"] or 0)) < 90,
                "state": sub["state"] if sub else "free",
                "days_left": sub["days_left"] if sub else 0,
            })
        return out

    def grant_device(self, dev_id, days, detail=""):
        """给设备授权。已绑定 → 记到账号；未绑定 → 记到设备（grant_until）。"""
        with self.lock, self.conn() as c:
            d = c.execute("SELECT account_id, grant_until FROM devices WHERE id=?",
                          (dev_id,)).fetchone()
            if d is None:
                return None
            now = int(time.time())
            if d["account_id"]:
                acc = c.execute("SELECT expires_at FROM accounts WHERE id=?",
                                (d["account_id"],)).fetchone()
                base = max(int(acc["expires_at"] or 0), now) if acc else now
                new_exp = base + int(days) * SUB_DAY
                c.execute("UPDATE accounts SET expires_at=?, plan='paid', status='active' "
                          "WHERE id=?", (new_exp, d["account_id"]))
                c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                          "VALUES(?,?,?,?,?)",
                          (d["account_id"], "qr_grant", int(days), detail or dev_id[:8], now))
            else:
                base = max(int(d["grant_until"] or 0), now)
                c.execute("UPDATE devices SET grant_until=? WHERE id=?",
                          (base + int(days) * SUB_DAY, dev_id))
        return self.device_subscription(dev_id)

    def bind_by_device(self, dev_id, account_id):
        """扫码注册时直接绑定设备（不走绑定码）。已绑到别人则拒绝。"""
        with self.lock, self.conn() as c:
            d = c.execute("SELECT account_id FROM devices WHERE id=?", (dev_id,)).fetchone()
            if d is None:
                return "设备不存在"
            if d["account_id"] is not None and int(d["account_id"]) != int(account_id):
                return "这台电视已绑定其他账号"
            lim = c.execute("SELECT device_limit FROM accounts WHERE id=?",
                            (account_id,)).fetchone()
            limit = int(lim["device_limit"] or 1) if lim else 1
            used = c.execute("SELECT COUNT(*) n FROM devices WHERE account_id=?",
                             (account_id,)).fetchone()["n"]
            if d["account_id"] is None and used >= limit:
                return "当前套餐最多绑定 %d 台电视" % limit
            c.execute("UPDATE devices SET account_id=?, bind_code=NULL, bind_exp=0 WHERE id=?",
                      (account_id, dev_id))
            return None
# @inline-payload:end
