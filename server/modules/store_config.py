"""账号级统一配置组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_config:begin/end）。
下面这个 class 只是让这些带 4 空格缩进的方法在模块里是合法 Python，
运行时不实例化、不参与任何逻辑。

类常量 CONFIG_KEYS 与全局 json / time 在内联回 class 后自然可见，
模块壳里不需要重复定义。
"""
class _StoreConfigPayload:
# @inline-payload:begin
    CONFIG_KEYS = ("grade", "subjects", "watch_minutes", "questions_per_round",
                   "rest_every_minutes", "rest_minutes",
                   "game_minutes_per", "game_questions_per", "game_control")

    def get_account_config(self, account_id, with_meta=False):
        """2.6.1：返回配置；with_meta=True 时带 rev/updated_at 供客户端做 LWW 仲裁。"""
        con = self._conn()
        try:
            r = con.execute("SELECT cfg,updated,rev FROM account_config WHERE account_id=?",
                            (account_id,)).fetchone()
        finally:
            con.close()
        if not r or not r["cfg"]:
            return {"cfg": {}, "rev": 0, "updated_at": 0} if with_meta else {}
        try:
            cfg = json.loads(r["cfg"])
            cfg = cfg if isinstance(cfg, dict) else {}
        except Exception:
            cfg = {}
        if with_meta:
            return {"cfg": cfg, "rev": int(r["rev"] or 0),
                    "updated_at": int(r["updated"] or 0)}
        return cfg

    def save_account_config(self, account_id, patch):
        """合并写入账号配置，只接受白名单字段。返回合并后的完整配置。"""
        cur = self.get_account_config(account_id)
        for k in self.CONFIG_KEYS:
            if k in patch and patch[k] is not None:
                cur[k] = patch[k]
        con = self._conn()
        try:
            # rev 单调递增：客户端据此判断"服务端这份是否比本地新"
            row = con.execute("SELECT rev FROM account_config WHERE account_id=?",
                              (account_id,)).fetchone()
            rev = (int(row["rev"]) + 1) if row else 1
            con.execute("INSERT OR REPLACE INTO account_config(account_id,cfg,updated,rev)"
                        " VALUES(?,?,?,?)",
                        (account_id, json.dumps(cur, ensure_ascii=False), int(time.time()), rev))
            con.commit()
        finally:
            con.close()
        return cur

    def get_phone_status(self, account_id):
        con = self._conn()
        try:
            r = con.execute("SELECT status,updated FROM phone_status WHERE account_id=?",
                            (account_id,)).fetchone()
        finally:
            con.close()
        if not r:
            return None
        try:
            st = json.loads(r["status"] or "{}")
        except Exception:
            st = {}
        st["_updated"] = r["updated"] or 0
        return st

    def account_devices(self, account_id):
        con = self._conn()
        try:
            rows = con.execute("SELECT id FROM devices WHERE account_id=?",
                               (account_id,)).fetchall()
        finally:
            con.close()
        return [r["id"] for r in rows]

    def quiz_stats(self):
        con = self._conn()
        try:
            rows = con.execute(
                "SELECT subject, grade, COUNT(*) c FROM questions WHERE enabled=1"
                " GROUP BY subject, grade").fetchall()
            total = con.execute("SELECT COUNT(*) c FROM questions WHERE enabled=1").fetchone()["c"]
        finally:
            con.close()
        return {"total": total, "rows": [dict(r) for r in rows]}
# @inline-payload:end
