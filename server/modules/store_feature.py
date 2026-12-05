"""功能级授权组（会员制：基础免费，两个高级功能需会员或试用）Store 方法开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_feature:begin/end）。
下面这个 class 只是让这些带 4 空格缩进的方法在模块里是合法 Python，
运行时不实例化、不参与任何逻辑。

类常量 FEATURES / TRIAL_DAYS 与全局 SUB_DAY / time 在内联回 class 后自然可见，
模块壳里不需要重复定义。
"""
class _StoreFeaturePayload:
# @inline-payload:begin
    # 基础功能（计时、答题、休息）永久免费；
    # 两个高级功能需要会员开通或 7 天免费试用：
    #   camera_guard 摄像头距离/姿势检测
    #   remote_data  家长远程看数据
    FEATURES = ("camera_guard", "remote_data")
    TRIAL_DAYS = 7

    def feature_state(self, account_id, feature):
        """返回该功能状态：{enabled, reason, trial_left_ms, granted_until}。

        reason 取值：granted（已开通）/ trial（试用中）/ trial_expired（试用已结束）
                    / not_started（从未试用，可开始试用）
        """
        now = int(time.time())
        con = self._conn()
        try:
            r = con.execute(
                "SELECT trial_start,granted_until FROM feature_grants "
                "WHERE account_id=? AND feature=?", (account_id, feature)).fetchone()
        finally:
            con.close()
        trial_start = int(r["trial_start"] or 0) if r else 0
        granted = int(r["granted_until"] or 0) if r else 0
        # 会员开通优先
        if granted > now:
            return {"enabled": True, "reason": "granted",
                    "trial_left_ms": 0, "granted_until": granted}
        if trial_start > 0:
            end = trial_start + self.TRIAL_DAYS * SUB_DAY
            if end > now:
                return {"enabled": True, "reason": "trial",
                        "trial_left_ms": (end - now) * 1000, "granted_until": granted}
            return {"enabled": False, "reason": "trial_expired",
                    "trial_left_ms": 0, "granted_until": granted}
        return {"enabled": False, "reason": "not_started",
                "trial_left_ms": self.TRIAL_DAYS * SUB_DAY * 1000,
                "granted_until": granted}

    def feature_start_trial(self, account_id, feature):
        """开始试用（只记首次时刻，重复调用不延长）。"""
        now = int(time.time())
        con = self._conn()
        try:
            con.execute(
                "INSERT INTO feature_grants(account_id,feature,trial_start,granted_until) "
                "VALUES(?,?,?,0) ON CONFLICT(account_id,feature) DO UPDATE SET "
                "trial_start=CASE WHEN trial_start=0 THEN ? ELSE trial_start END",
                (account_id, feature, now, now))
            con.commit()
        finally:
            con.close()
        return self.feature_state(account_id, feature)

    def feature_grant(self, account_id, feature, days):
        """手动开通/续期（管理员用）。days<=0 表示取消开通。"""
        now = int(time.time())
        until = now + days * SUB_DAY if days > 0 else 0
        con = self._conn()
        try:
            con.execute(
                "INSERT INTO feature_grants(account_id,feature,trial_start,granted_until) "
                "VALUES(?,?,0,?) ON CONFLICT(account_id,feature) DO UPDATE SET "
                "granted_until=?", (account_id, feature, until, until))
            con.commit()
        finally:
            con.close()
        return self.feature_state(account_id, feature)

    def features_all(self, account_id):
        return {f: self.feature_state(account_id, f) for f in self.FEATURES}
# @inline-payload:end
