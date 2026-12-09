"""宠物陪伴系统 Store 组（开发态真相源）。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_pet:begin/end）。
class 壳只是让这些带 4 空格缩进的方法在模块里是合法 Python，运行时不实例化。

所有方法引用 self.lock / self.conn() / time / json 均为类内方法或模块级全局，
内联回类后自然可见。属性结算严禁自行加锁/开连接——调用方（submit 等）已持
STORE.lock + cursor，重复加锁会死锁（threading.Lock 不可重入）。
"""
class _Store_store_pet_Payload:
# @inline-payload:begin
    # 宠物等级：每级所需经验（累积到下一级）
    PET_LEVEL_EXP = 20          # level = 1 + exp // 20（简单线性，P0 够用）
    PET_EVOLVE_LEVELS = (1, 2, 8, 15)  # 四形态对应等级（第一次进化早点，给孩子正反馈）
    PET_DAILY_TALK_LIMIT = 30   # 每日聊天上限（防沉迷 + 控成本）
    PET_DAILY_REST_LIMIT = 8    # 每日休息打卡上限（护眼值防刷）

    def pet_ensure(self, child_id):
        """取宠物，没有就建一只（懒创建）。返回 sqlite Row。"""
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM child_pet WHERE child_id=?",
                            (child_id,)).fetchone()
            if row is None:
                now = int(time.time())
                c.execute("INSERT INTO child_pet(child_id,created,updated) VALUES(?,?,?)",
                          (child_id, now, now))
                row = c.execute("SELECT * FROM child_pet WHERE child_id=?",
                                (child_id,)).fetchone()
            return row

    def pet_state(self, child_id):
        """给客户端的宠物状态（含派生等级/形态/今日互动次数）。"""
        row = self.pet_ensure(child_id)
        exp = int(row["exp"] or 0)
        level = 1 + exp // self.PET_LEVEL_EXP
        evolved = self._pet_form_of(level, int(row["attr_bond"] or 0))
        with self.lock, self.conn() as c:
            today = time.strftime("%Y-%m-%d", time.localtime())
            talk_n = c.execute(
                "SELECT COUNT(*) FROM pet_interactions "
                "WHERE child_id=? AND kind='talk' AND date(created,'unixepoch','localtime')=?",
                (child_id, today)).fetchone()[0]
            rest_n = c.execute(
                "SELECT COUNT(*) FROM pet_interactions "
                "WHERE child_id=? AND kind='rest' AND date(created,'unixepoch','localtime')=?",
                (child_id, today)).fetchone()[0]
        return {
            "species": row["species"], "name": row["name"],
            "level": level, "exp": exp, "evolved": evolved,
            "attrs": {
                "learn": int(row["attr_learn"] or 0),
                "bond": int(row["attr_bond"] or 0),
                "eye": int(row["attr_eye"] or 0),
                "energy": int(row["attr_energy"] or 0),
                "brave": int(row["attr_brave"] or 0),
            },
            "talk_today": int(talk_n),
            "talk_limit": self.PET_DAILY_TALK_LIMIT,
            "rest_today": int(rest_n),
            "rest_limit": self.PET_DAILY_REST_LIMIT,
            "abilities": self._pet_abilities(level, evolved),
            "phrase": self._pet_phrase(evolved, int(row["attr_bond"] or 0)),
        }

    def _pet_form_of(self, level, bond):
        forms = self.PET_EVOLVE_LEVELS
        form = 1
        for i, lv in enumerate(forms, start=1):
            if level >= lv:
                form = i
        # 最终形态额外要亲密≥60
        if form == 4 and bond < 60:
            form = 3
        return form

    def _pet_abilities(self, level, evolved):
        """能力解锁（反哺孩子：提示/陪玩/话术/鼓励）。"""
        return {
            "hint": level >= 2,          # 学识：卡关提示（只给思路）
            "eye_game": evolved >= 2,    # 守护值：护眼小游戏
            "cheer": level >= 3,         # 勇气：专属鼓励话术
            "deep_talk": evolved >= 3,   # 亲密：更懂孩子的话题
        }

    def _pet_phrase(self, evolved, bond):
        """本地话术库（AI 不可用时的降级，P0 只用本地）。"""
        phrases = {
            1: ["你好呀，我是你的新朋友！", "今天想一起学点什么？", "我会一直陪着你的～"],
            2: ["我们又见面啦，开心！", "你昨天好棒哦，我还记得呢～", "陪我一起看看窗外好不好？"],
            3: ["你是我的最好伙伴！", "有你在，我什么都不怕～", "我们一起去闯关吧！"],
            4: ["我会永远守护你！", "你的每一点进步我都看见啦✨", "今天也一起加油吧！"],
        }
        pool = phrases.get(evolved, phrases[1])
        return pool[bond % len(pool)]

    def pet_reward(self, child_id, reward, kind, content=None, locked=False):
        """结算奖励（服务端权威）。locked=True 表示调用方已持 STORE.lock+cursor。

        reward 形如 {"exp":2,"learn":1,"brave":1}。防刷由 kind 的每日上限约束
        （talk 上限 PET_DAILY_TALK_LIMIT，rest 每日上限 PET_DAILY_REST_LIMIT，
        其余靠调用点一次性触发 + 会话防重）。
        """
        now = int(time.time())
        if locked:
            c = self._conn()
            try:
                self._pet_reward_row(c, child_id, reward, kind, content, now)
                c.commit()
            finally:
                c.close()
            return
        with self.lock, self.conn() as c:
            self._pet_reward_row(c, child_id, reward, kind, content, now)

    def _pet_reward_row(self, c, child_id, reward, kind, content, now):
        # 确保宠物存在（用同一 cursor，避免嵌套连接）
        row = c.execute("SELECT * FROM child_pet WHERE child_id=?", (child_id,)).fetchone()
        if row is None:
            c.execute("INSERT INTO child_pet(child_id,created,updated) VALUES(?,?,?)",
                      (child_id, now, now))
        exp = int(reward.get("exp", 0) or 0)
        sets = ["exp=exp+?", "updated=?"]
        vals = [exp, now]
        for col, key in (("attr_learn", "learn"), ("attr_bond", "bond"),
                         ("attr_eye", "eye"), ("attr_energy", "energy"),
                         ("attr_brave", "brave")):
            v = int(reward.get(key, 0) or 0)
            if v:
                sets.append(col + "=" + col + "+?")
                vals.append(v)
        vals.append(child_id)
        c.execute("UPDATE child_pet SET " + ",".join(sets) + " WHERE child_id=?", vals)
        c.execute("INSERT INTO pet_interactions(child_id,kind,content,reward,created) "
                  "VALUES(?,?,?,?,?)",
                  (child_id, kind, content or "", json.dumps(reward, ensure_ascii=False), now))
# @inline-payload:end
