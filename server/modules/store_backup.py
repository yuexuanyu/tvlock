"""备份/迁移组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_backup:begin/end）。
class 壳只是让这些带 4 空格缩进的方法在模块里是合法 Python，运行时不实例化。
方法内引用 BACKUP_DIR / os / time / threading / sqlite3 均为模块级全局，内联回类后自然可见。
"""
class _Store_store_backup_Payload:
# @inline-payload:begin
    def backup(self):
        """把数据库热备到 <db目录>/backups/tvlock-YYYYMMDD.db，保留 14 天。

        用 sqlite3 的 backup() 而不是 copy 文件：WAL 模式下直接复制可能拿到不一致的快照。
        """
        base = os.path.join(os.path.dirname(os.path.abspath(self.path)), "backups")
        os.makedirs(base, exist_ok=True)
        dst = os.path.join(base, "tvlock-%s.db" % time.strftime("%Y%m%d"))
        tmp = dst + ".tmp"
        with self.lock:
            src = sqlite3.connect(self.path)
            try:
                out = sqlite3.connect(tmp)
                try:
                    with out:
                        src.backup(out)
                finally:
                    out.close()
            finally:
                src.close()
        os.replace(tmp, dst)
        # 只留最近 14 天
        try:
            files = sorted(f for f in os.listdir(base) if f.startswith("tvlock-") and f.endswith(".db"))
            for old in files[:-14]:
                os.remove(os.path.join(base, old))
        except OSError:
            pass
        return dst

    def _start_backup_loop(self):
        def loop():
            while True:
                time.sleep(6 * 3600)
                try:
                    self.backup()
                    print("[backup] ok %s" % time.strftime("%Y-%m-%d %H:%M:%S"), flush=True)
                except Exception as e:
                    print("[backup] 失败: %s" % e, flush=True)
        t = threading.Thread(target=loop, name="backup", daemon=True)
        t.start()

    def _migrate(self):
        """从 2.1.0 的「account TEXT」升到「account_id INTEGER」。

        老库里的 account 是手机号字符串，升级时自动建一个同名账号、密码设为
        随机值（登录不了，需要用户走「注册」重新建一个再重新绑定设备）。
        这么做而不是直接丢弃，是为了保留已绑定设备的历史状态不丢。
        """
        with self.lock, self.conn() as c:
            cols = [r["name"] for r in c.execute("PRAGMA table_info(devices)")]
            if "account_id" not in cols:
                c.execute("ALTER TABLE devices ADD COLUMN account_id INTEGER")
            if "account" in cols:
                for row in c.execute("SELECT DISTINCT account FROM devices "
                                     "WHERE account IS NOT NULL AND account<>''").fetchall():
                    old = row["account"]
                    if c.execute("SELECT 1 FROM accounts WHERE username=?", (old,)).fetchone():
                        continue
                    salt, pwd = hash_password(secrets.token_urlsafe(24))
                    cur = c.execute(
                        "INSERT INTO accounts(username,salt,pwd,created) VALUES(?,?,?,?)",
                        (old, salt, pwd, int(time.time())))
                    c.execute("UPDATE devices SET account_id=? WHERE account=?",
                              (cur.lastrowid, old))

            # 2.1.9：账号套餐/状态字段（只加字段，暂不参与任何判定，避免误停服务）
            acc_cols = [r["name"] for r in c.execute("PRAGMA table_info(accounts)")]
            for col, decl in (
                ("plan", "TEXT DEFAULT 'free'"),
                ("expires_at", "INTEGER DEFAULT 0"),
                ("status", "TEXT DEFAULT 'active'"),
                ("device_limit", "INTEGER DEFAULT 1"),
            ):
                if col not in acc_cols:
                    c.execute("ALTER TABLE accounts ADD COLUMN %s %s" % (col, decl))
            # 2.1.14：设备级授权（未绑定设备也能先开通）
            dev_cols = [r["name"] for r in c.execute("PRAGMA table_info(devices)")]
            if "grant_until" not in dev_cols:
                c.execute("ALTER TABLE devices ADD COLUMN grant_until INTEGER DEFAULT 0")
            # 2.1.9：命令审计 —— 记下下发者
            cmd_cols = [r["name"] for r in c.execute("PRAGMA table_info(commands)")]
            if "account_id" not in cmd_cols:
                c.execute("ALTER TABLE commands ADD COLUMN account_id INTEGER")

            # 2.1.12：订阅上线基线。**首年含在装机价里** —— 迁移时已存在的账号
            # 统一给一年，避免老用户升级后突然变成"未开通"。新注册账号默认 free。
            # 用 meta.sub_baseline 固定基准时刻，重复启动不会重复发放。
            c.execute("INSERT OR IGNORE INTO meta(key,value) "
                      "VALUES('sub_baseline', CAST(strftime('%s','now') AS INTEGER))")
            baseline = int(c.execute(
                "SELECT value FROM meta WHERE key='sub_baseline'").fetchone()[0])
            c.execute("UPDATE accounts SET expires_at=? "
                      "WHERE (expires_at IS NULL OR expires_at=0) "
                      "AND created IS NOT NULL AND created<=?",
                      (baseline + 365 * SUB_DAY, baseline))
            if "auto_renew" not in acc_cols:
                # 只预留字段，不启用：真实自动扣款要商户号/代扣签约/回调/对账，个人形态做不到。
                c.execute("ALTER TABLE accounts ADD COLUMN auto_renew INTEGER DEFAULT 0")
            # 2.6.1：account_config 增 rev（单调递增版本号，供客户端 LWW 仲裁）
            cfg_cols = {r["name"] for r in c.execute(
                "PRAGMA table_info(account_config)").fetchall()}
            if "rev" not in cfg_cols:
                c.execute("ALTER TABLE account_config ADD COLUMN rev INTEGER NOT NULL DEFAULT 0")

            # 4.0.0：书写题（语文默写手写识别 / 英语拼写打字）
            # 老库上加 answer_text 列；已有选择题保持 NULL，判分走原 choice 分支。
            q_cols = {r["name"] for r in c.execute(
                "PRAGMA table_info(questions)").fetchall()}
            if "answer_text" not in q_cols:
                c.execute("ALTER TABLE questions ADD COLUMN answer_text TEXT")
            sess_cols = {r["name"] for r in c.execute(
                "PRAGMA table_info(challenge_sessions)").fetchall()}
            if "answer_texts" not in sess_cols:
                c.execute("ALTER TABLE challenge_sessions ADD COLUMN answer_texts TEXT")
            if "qtypes" not in sess_cols:
                c.execute("ALTER TABLE challenge_sessions ADD COLUMN qtypes TEXT")

            # 4.0.1：修复「排队做操，前面X人共Y人排第几」历史错题。
            # 老数据把 answer 误填成「总数-前面」（应该是「前面+1」）。
            # 只改 answer 下标、不动选项，选项里本来就含正确答案；用 meta 标记幂等。
            if not c.execute("SELECT 1 FROM meta WHERE key='fix_queue_answer'").fetchone():
                qpat = re.compile(r"前面有\s*(\d+)\s*个人.*一共\s*(\d+)\s*个人.*排第几")
                nfix = 0
                for q in c.execute(
                        "SELECT qid, stem, options, answer FROM questions "
                        "WHERE stem LIKE '%排第几%'").fetchall():
                    m = qpat.search(q["stem"] or "")
                    if not m:
                        continue
                    correct = str(int(m.group(1)) + 1)  # 排第几 = 前面人数+1，与总数无关
                    try:
                        opts = json.loads(q["options"] or "[]")
                    except Exception:
                        continue
                    opts = [str(o) for o in opts]
                    if correct not in opts:
                        continue
                    new_ans = opts.index(correct)
                    if new_ans != (q["answer"] or 0):
                        c.execute("UPDATE questions SET answer=? WHERE qid=?",
                                  (new_ans, q["qid"]))
                        nfix += 1
                c.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('fix_queue_answer',?)",
                          (str(nfix),))
                print("[fix] 排队题答案修正 %d 道" % nfix, flush=True)

            # 4.0.3：上一轮只改了 answer 下标、没改解析，104 道排队题的解析仍写着
            # 「前面 8 人，第 8+1=2 个」这类算式错误（算成了「总数-前面」）。
            # 答案对了但解析自相矛盾，孩子看讲解会困惑。用新 meta 标记幂等重写解析。
            if not c.execute("SELECT 1 FROM meta WHERE key='fix_queue_expl'").fetchone():
                # qpat 可能未定义（老库已带 fix_queue_answer 标记时上面那段不会执行），这里独立定义
                qpat = re.compile(r"前面有\s*(\d+)\s*个人.*一共\s*(\d+)\s*个人.*排第几")
                nexp = 0
                for q in c.execute(
                        "SELECT qid, stem, explanation FROM questions "
                        "WHERE stem LIKE '%排第几%'").fetchall():
                    m = qpat.search(q["stem"] or "")
                    if not m:
                        continue
                    front = int(m.group(1))
                    right = front + 1
                    correct_expl = ("前面有 %d 人，小明就排在第 %d + 1 = %d 位"
                                    "（与这一队一共多少人无关）。" % (front, front, right))
                    if correct_expl != (q["explanation"] or ""):
                        c.execute("UPDATE questions SET explanation=? WHERE qid=?",
                                  (correct_expl, q["qid"]))
                        nexp += 1
                c.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('fix_queue_expl',?)",
                          (str(nexp),))
                print("[fix] 排队题解析修正 %d 道" % nexp, flush=True)

            # 4.0.7：一次性回填——从历史错题明细初始化 kp_status，避免学情看板刚上线全空。
            # 口径保守：有答错记录标「不稳」，不臆造「薄弱」（那需要确认题的二次错误证据）。
            # 用 meta 标记幂等，只跑一次；此后全靠判分链路增量维护。
            if not c.execute("SELECT 1 FROM meta WHERE key='kp_status_backfill'").fetchone():
                nback = 0
                try:
                    rows = c.execute(
                        "SELECT DISTINCT child_id, subject, grade, kp "
                        "FROM challenge_answer_details "
                        "WHERE is_correct=0 AND kp IS NOT NULL AND kp<>''").fetchall()
                    for r in rows:
                        c.execute("INSERT OR IGNORE INTO kp_status"
                                  "(child_id,subject,grade,kp,status,wrong_streak,right_streak,updated) "
                                  "VALUES(?,?,?,?,?,1,0,?)",
                                  (r["child_id"], r["subject"], r["grade"], r["kp"],
                                   "unsteady", int(time.time())))
                        nback += 1
                except Exception as e:
                    print("[kp_status] backfill skipped: %s" % str(e)[:100], flush=True)
                c.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('kp_status_backfill',?)",
                          (str(nback),))
                print("[fix] 三分学情历史回填 %d 条" % nback, flush=True)
# @inline-payload:end
