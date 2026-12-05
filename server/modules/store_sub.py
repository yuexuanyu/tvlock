"""订阅/ voucher 组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_sub:begin/end）。
class 壳只是让这些带 4 空格缩进的方法在模块里是合法 Python，运行时不实例化。
方法内引用 SUB_DAY / time / sqlite3 / self.conn() / self.subscription() 均为模块级全局或类内方法，内联回类后自然可见。
"""
class _Store_store_sub_Payload:
# @inline-payload:begin
    def subscription(self, account_id):
        """订阅状态机。只在这里判定，客户端永远不判「欠费」——
        这是「没续费也不锁死电视」红线最便宜的实现。

        free    未订阅（新注册账号默认）
        active  有效
        grace   到期后 7 天宽限，仍可用远程看护
        expired 宽限期也过了
        disabled 运维手动停用
        """
        with self.lock, self.conn() as c:
            acc = c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()
        if acc is None:
            return None
        now = int(time.time())
        exp = int(acc["expires_at"] or 0)
        status = acc["status"] or "active"
        if status == "disabled":
            state = "disabled"
        elif exp <= 0:
            state = "free"
        elif exp > now:
            state = "active"
        elif exp + GRACE_DAYS * SUB_DAY > now:
            state = "grace"
        else:
            state = "expired"
        # 2.9.69：剩余天数「向下取整」，与 device_subscription 口径一致
        # （原来向上取整会让"剩 6 天 20 小时"显示成 7 天）。
        days_left = max(0, (exp - now) // SUB_DAY)
        grace_left = max(0, (exp + GRACE_DAYS * SUB_DAY - now + SUB_DAY - 1) // SUB_DAY)
        sub = {
            "state": state,
            "expires_at": exp,
            "days_left": days_left,
            "grace_left": grace_left,
            "plan": acc["plan"] or "free",
            "device_limit": int(acc["device_limit"] or 1),
        }
        sub["notice"] = sub_notice(sub)
        # 提醒分级：15 天起 info（蓝）、7 天内 warn（黄）、2 天内或已过期 urgent（红）。
        # 文案每天随 days_left 变化，等于每天提醒一次，不用额外定时任务。
        if state == "active" and days_left > 7:
            sub["notice_level"] = "info"
        elif state == "active" and days_left > 2:
            sub["notice_level"] = "warn"
        else:
            sub["notice_level"] = "urgent"
        return sub

    def create_voucher(self, days, batch="", note=""):
        """运维生成一次性兑换码。码只是随机串，状态存在服务端 DB，
        不依赖客户端可信、也不怕被猜（12 位 hex = 48bit）。"""
        raw = secrets.token_hex(6).upper()
        code = "TL-%s-%s-%s" % (raw[0:4], raw[4:8], raw[8:12])
        with self.lock, self.conn() as c:
            c.execute("INSERT INTO vouchers(code,days,batch,created,note) VALUES(?,?,?,?,?)",
                      (code, int(days), batch, int(time.time()), note))
        return code

    def redeem_voucher(self, code, account_id):
        """家长自助兑换：一次性、写审计、时间叠加（不覆盖已有到期日）。"""
        code = (code or "").strip().upper()
        with self.lock, self.conn() as c:
            v = c.execute("SELECT * FROM vouchers WHERE code=?", (code,)).fetchone()
            if v is None:
                return None, "兑换码不对，请检查有没有输错"
            if v["used_by"] is not None:
                return None, "这张兑换码已经用过了"
            now = int(time.time())
            acc = c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()
            if acc is None:
                return None, "账号异常，请重新登录"
            base = max(int(acc["expires_at"] or 0), now)
            days = int(v["days"])
            new_exp = base + days * SUB_DAY
            c.execute("UPDATE vouchers SET used_by=?, used_at=? WHERE code=?",
                      (account_id, now, code))
            c.execute("UPDATE accounts SET expires_at=?, plan='paid', status='active' "
                      "WHERE id=?", (new_exp, account_id))
            c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                      "VALUES(?,?,?,?,?)", (account_id, "redeem", days, code, now))
        return self.subscription(account_id), "兑换成功，远程看护已延长 %d 天（到 %s）。" % (
            days, _fmt_date(new_exp))

    def set_subscription_days(self, account_id, days, kind, detail=""):
        """运维直接调整到期日（装机首年、补时、纠错）。写审计。"""
        with self.lock, self.conn() as c:
            acc = c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()
            if acc is None:
                return None
            now = int(time.time())
            base = max(int(acc["expires_at"] or 0), now)
            new_exp = base + int(days) * SUB_DAY
            c.execute("UPDATE accounts SET expires_at=? WHERE id=?", (new_exp, account_id))
            c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                      "VALUES(?,?,?,?,?)", (account_id, kind, int(days), detail, now))
        return self.subscription(account_id)

    def devices_of(self, account_id):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM devices WHERE account_id=? ORDER BY created",
                             (account_id,)).fetchall()

    def device_owned(self, dev_id, account_id):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM devices WHERE id=? AND account_id=?",
                             (dev_id, account_id)).fetchone()
# @inline-payload:end
