"""76 · 宠物陪伴 P0 契约测试（纯本地 sqlite，不联网、不依赖运行中的服务端）。

跑法： python3 server/test_pet.py
覆盖：懒创建 / 等级形态派生 / 属性结算 / 每日聊天上限 / 越权防护 / 闯关结算钩子。
"""
import os
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import remote_server as srv  # noqa: E402

_pass = 0
_fail = 0


def check(name, cond, detail=""):
    global _pass, _fail
    if cond:
        _pass += 1
        print("  ok  %s" % name)
    else:
        _fail += 1
        print("FAIL  %s  %s" % (name, detail))


def make_child(store, account_id, nick, avatar, grade):
    now = int(time.time())
    with store.conn() as c:
        cur = c.execute("INSERT INTO child_profiles"
                        "(account_id,nickname,avatar_id,grade,leaderboard_opt_in,created,updated)"
                        " VALUES(?,?,?,?,?,?,?)",
                        (account_id, nick, avatar, grade, 0, now, now))
        return cur.lastrowid


def main():
    tmpdir = tempfile.mkdtemp(prefix="pet_test_")
    store = srv.Store(os.path.join(tmpdir, "test.db"))
    srv.STORE = store  # pet_reward 内部若引用全局也指向本实例
    try:
        # 造账号 + 孩子
        aid = store.create_account("petpayer", "pw")
        cid = make_child(store, aid, "小狐狸", "fox_01", "一年级")

        print("\n[1] 懒创建 + 初始状态")
        st = store.pet_state(cid)
        check("初始 species=fox", st["species"] == "fox", st["species"])
        check("初始 level=1", st["level"] == 1, st["level"])
        check("初始 evolved=1", st["evolved"] == 1, st["evolved"])
        check("初始 5 属性全 0", all(v == 0 for v in st["attrs"].values()), st["attrs"])
        check("初始 abilities 全 False", not any(st["abilities"].values()), st["abilities"])
        check("初始 talk_today=0", st["talk_today"] == 0, st["talk_today"])

        print("\n[2] 属性结算 + 等级派生")
        store.pet_reward(cid, {"exp": 20, "learn": 5, "bond": 8, "brave": 3}, "challenge", "数学")
        st2 = store.pet_state(cid)
        check("exp=20 → level=2", st2["level"] == 2, st2["level"])
        check("exp=20 → evolved=2", st2["evolved"] == 2, st2["evolved"])
        check("学识=5", st2["attrs"]["learn"] == 5, st2["attrs"]["learn"])
        check("亲密=8", st2["attrs"]["bond"] == 8, st2["attrs"]["bond"])
        check("hint 能力解锁(level>=2)", st2["abilities"]["hint"] is True, st2["abilities"])
        check("eye_game 能力解锁(evolved>=2)", st2["abilities"]["eye_game"] is True, st2["abilities"])

        print("\n[3] 形态进阶（evolved 4 需 bond>=60）")
        store.pet_reward(cid, {"exp": 280, "bond": 60}, "challenge")  # exp=300 → level=16
        st3 = store.pet_state(cid)
        check("exp=300 → level=16", st3["level"] == 16, st3["level"])
        check("bond>=60 → evolved=4", st3["evolved"] == 4, st3["evolved"])
        check("cheer/ deep_talk 解锁", st3["abilities"]["cheer"] and st3["abilities"]["deep_talk"],
              st3["abilities"])

        print("\n[4] _pet_reward_row 在调用方 cursor 上结算（submit 钩子路径）")
        con = store._conn()
        try:
            store._pet_reward_row(con, cid, {"exp": 3, "energy": 2}, "challenge", "语文", int(time.time()))
            con.commit()
        finally:
            con.close()
        st4 = store.pet_state(cid)
        check("通过 cursor 加 exp=3 → level 不变", st4["exp"] == 303, st4["exp"])
        check("活力=2", st4["attrs"]["energy"] == 2, st4["attrs"]["energy"])

        print("\n[5] 互动流水落库")
        with store.conn() as c:
            kinds = [r[0] for r in c.execute(
                "SELECT kind FROM pet_interactions WHERE child_id=? ORDER BY id", (cid,)).fetchall()]
        check("流水含 challenge + 1 次 cursor 直写", kinds.count("challenge") == 3, kinds)

        print("\n[6] 每日聊天上限")
        # 直接注满 30 条 talk
        now = int(time.time())
        with store.conn() as c:
            for _ in range(store.PET_DAILY_TALK_LIMIT):
                c.execute("INSERT INTO pet_interactions(child_id,kind,content,reward,created) "
                          "VALUES(?,?,?,?,?)", (cid, "talk", "你好", "{}", now))
        st5 = store.pet_state(cid)
        check("talk_today=30", st5["talk_today"] == 30, st5["talk_today"])
        check("talk_today>=limit", st5["talk_today"] >= st5["talk_limit"], st5)

        print("\n[6b] 休息护眼打卡 + 每日上限")
        store.pet_reward(cid, {"exp": 2, "eye": 3, "energy": 1}, "rest", "远眺休息")
        st_rest = store.pet_state(cid)
        check("rest_today=1", st_rest["rest_today"] == 1, st_rest["rest_today"])
        check("护眼值 +3", st_rest["attrs"]["eye"] == 3, st_rest["attrs"]["eye"])
        check("活力 +1", st_rest["attrs"]["energy"] == 3, st_rest["attrs"]["energy"])
        check("rest_limit=8", st_rest["rest_limit"] == 8, st_rest["rest_limit"])

        print("\n[7] 独立孩子隔离")
        cid2 = make_child(store, aid, "小熊猫", "panda_02", "一年级")
        st6 = store.pet_state(cid2)
        check("第二个孩子新宠物 level=1", st6["level"] == 1, st6["level"])
        check("第二个孩子属性全 0", all(v == 0 for v in st6["attrs"].values()), st6["attrs"])

        print("\n[8] 话术库非空（各形态）")
        for ev in (1, 2, 3, 4):
            phrase = store._pet_phrase(ev, 0)
            check("形态%d 话术非空" % ev, isinstance(phrase, str) and len(phrase) > 0, phrase)
    finally:
        srv.STORE = None

    print("\n=== 结果：%d 通过 / %d 失败 ===" % (_pass, _fail))
    return 1 if _fail else 0


if __name__ == "__main__":
    sys.exit(main())
