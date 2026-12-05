"""账号/会话/监护人同意组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:account:begin/end）。
下面这个 class 只是让这些带 4 空格缩进的方法在模块里是合法 Python，
运行时不实例化、不参与任何逻辑。

方法内引用 hash_password / SUB_DAY / SESSION_DAYS / RETENTION_MONTHS /
secrets / sqlite3 均为模块级全局，内联回 class 后自然可见。
"""
class _StoreAccountPayload:
# @inline-payload:begin
    def account_count(self):
        with self.lock, self.conn() as c:
            return c.execute("SELECT COUNT(*) n FROM accounts").fetchone()["n"]

    def account_by_name(self, username):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM accounts WHERE username=?", (username,)).fetchone()

    def account_by_id(self, account_id):
        """2.6.1：注销用，sessions 行只有 account_id，按 id 查账号。"""
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()

    def create_account(self, username, password):
        salt, pwd = hash_password(password)
        with self.lock, self.conn() as c:
            try:
                now = int(time.time())
                # 2.9.55：**新账号只送 7 天试用**（原来是 365 天首年赠送）。
                # 用户明确要求：新账号不送一年了，只送 7 天。
                # 试用期满需开通；两个付费功能另有各自的 7 天试用（feature_grants）。
                TRIAL_DAYS = 7
                cur = c.execute(
                    "INSERT INTO accounts(username,salt,pwd,created,expires_at,plan,status) "
                    "VALUES(?,?,?,?,?,?,?)",
                    (username, salt, pwd, now, now + TRIAL_DAYS * SUB_DAY, "trial", "active"))
                uid = cur.lastrowid
                c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                          "VALUES(?,?,?,?,?)", (uid, "trial", TRIAL_DAYS, "新账号 7 天试用", now))
                return uid
            except sqlite3.IntegrityError:
                return None

    # ---------- 会话 ----------
    def new_session(self, account_id):
        tok = secrets.token_urlsafe(32)
        now = int(time.time())
        with self.lock, self.conn() as c:
            c.execute("INSERT INTO sessions(token,account_id,created,expires) VALUES(?,?,?,?)",
                      (tok, account_id, now, now + SESSION_DAYS * 86400))
        return tok

    def session(self, tok):
        if not tok:
            return None
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM sessions WHERE token=?", (tok,)).fetchone()
            if row is None:
                return None
            if row["expires"] < int(time.time()):
                c.execute("DELETE FROM sessions WHERE token=?", (tok,))
                return None
            return row

    def drop_session(self, tok):
        with self.lock, self.conn() as c:
            c.execute("DELETE FROM sessions WHERE token=?", (tok,))

    # ---------- 监护人同意 / 账号注销（P0-2 合规） ----------
    def record_consent(self, account_id, version, method):
        with self.lock, self.conn() as c:
            # INSERT OR REPLACE：同一账号重新同意时覆盖，保留最新版本与时间
            c.execute(
                "INSERT OR REPLACE INTO consents(account_id,version,method,created) "
                "VALUES(?,?,?,?)",
                (account_id, version, method, int(time.time())))

    def get_consent(self, account_id):
        with self.lock, self.conn() as c:
            row = c.execute(
                "SELECT version,method,created FROM consents WHERE account_id=?",
                (account_id,)).fetchone()
            return dict(row) if row else None

    def delete_account_data(self, account_id):
        """注销账号并删除该账号下全部儿童相关数据（P0-2：监护人删除权）。"""
        with self.lock, self.conn() as c:
            dev_ids = [r["id"] for r in c.execute(
                "SELECT id FROM devices WHERE account_id=?", (account_id,)).fetchall()]
            if dev_ids:
                ph = ",".join("?" * len(dev_ids))
                c.execute("DELETE FROM commands WHERE device_id IN (%s)" % ph, dev_ids)
            c.execute("DELETE FROM commands WHERE device_id=?", ("phone:%d" % account_id,))
            c.execute("DELETE FROM sub_events WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM account_config WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM phone_status WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM devices WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM consents WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM accounts WHERE id=?", (account_id,))

    def purge_expired_children_data(self, months=None):
        """按留存期限清理过期儿童数据（个保法第 47 条：必要的最短时间）。

        统计口径：每张表的**行为发生时间**（优先 created，其次 ts/updated/time）早于
        now - RETENTION_MONTHS*30 天即删除。月份按 30 天近似——留存期限是对家长承诺的
        「不超过 X 个月」，近似取整只会更早删除，不会更晚，方向安全。
        返回 {表名: 删除行数}，没有删除时返回空 dict。
        """
        months = RETENTION_MONTHS if months is None else int(months)
        cutoff = int(time.time()) - months * 30 * 86400
        removed = {}
        with self.lock, self.conn() as c:
            # 2.9.70：只清理「行为/临时数据」表。account_config 是账号当前配置
            # （无行为时间语义，误删会让账号静默回默认配置）、consents 是监护人
            # 同意记录（个保法要求留存，删除即销毁合规证据），两张表都不在清理范围。
            for t in ("commands", "sub_events", "phone_status"):
                try:
                    cols = [r["name"] for r in
                            c.execute("PRAGMA table_info(%s)" % t).fetchall()]
                except Exception:
                    continue
                col = next((x for x in ("created", "ts", "updated", "time")
                            if x in cols), None)
                if col is None:
                    continue          # 该表没有时间列，无法判断年龄，跳过（不冒险删）
                cur = c.execute("DELETE FROM %s WHERE %s < ?" % (t, col), (cutoff,))
                if cur.rowcount:
                    removed[t] = cur.rowcount
        return removed
# @inline-payload:end
