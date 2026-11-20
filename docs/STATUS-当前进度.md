# 当前进度快照（自动生成，供接手的模型快速接手）

> 更新时间：2026-11-20 07:40（3.9.0 已发布：每日 10 题记忆曲线 + 教材下载 + 老师绑定决定科目）
> 用途：本会话多次因模型路由切换中断，此文件保证任何模型读完即可接着做。

## 零、3.9.0 现状（最新）

### 已上线
- 服务端 `tvlock-remote/3.9.0`：https://erazer-msfv41qq.tail77240e.ts.net
- guard 3.9.0 / versionCode 176，已发布 OTA
- 门禁 `bash scripts/qa_g48.sh` = 198/198

### 3.9.0 的核心：每日 10 题记忆曲线
- 表：`daily_practice`（每天每科那 10 题 + 对错）、`kp_mastery`（记忆盒 0-5 + 错误次数 + 下次复习时间）
- 配比：70%（7 题）最近学的 + 30%（3 题）以前学的 + 错题知识点加权重现（最多 3 名）
- 记忆盒间隔：`BOX_GAP_DAYS = [1, 2, 4, 7, 15, 30]`，答对升盒，答错回 0（明天必练）
- 函数：`_local_day()`、`kp_due_score()`、`_bump_mastery()`、`pick_daily_questions()`
- 接口：`GET /api/v1/challenge/daily`（今日进度 + 待复习 kp）、`GET /api/v1/teacher/mine`（绑了谁）
- 客户端：护心 3 颗、不因护心用完中止；标题「🌱 今天练一练」；进度「今天第 N / 10 题」；结果页不判过关
- 首页数据条显示「📚 今日还差 N」；绑了老师后科目卡置灰 + 「科目由 XX 安排哦」

### 教材
- `scripts/fetch_textbooks.py`：从国家中小学智慧教育平台官方 CDN 直接下（**不用爬网页**）
- 索引 `https://s-file-1.ykt.cbern.com.cn/zxx/ndrs/resources/tch_material/version/data_version.json` → part_100~103.json
- 详情 `.../ndrv2/resources/tch_material/details/{rid}.json`；PDF 下载**必须带 `Range: bytes=0-`**，否则 403
- 已下 49 本（人教版语数英、苏教版数学、沪教版英语），存 `教学资料/`，**未入库**（1.5G + 版权限制）
- 缺册：沪教版英语无一二年级（平台按三年级起点收录）、人教版英语无一二年级和六下、人教版数学只有四五六年级

### 待办
- 题库补齐中：语文一/四/五/六年级、英语三/四/五/六年级各 100 题（5 个 agent 并行出题）
- GitHub 推送受阻（网络），本地积压 6 个提交
- TV / console 端版本号仍 3.8.x，未对齐 3.9.0

---

## 一、正在做的事

用户要求：「分角色把各个功能页面都测试一次，我随便点点都是问题」+「要测操作后的结果是否正确」+「闯关没有闯关感」+「横屏竖屏是否有问题」。

已派 4 个角色并行测试，全部返回：
- agent-33 真机全页面乱点测试 → 5 个真问题
- agent-34 服务端 API 全面测试 → 10 类问题（4 P0）
- agent-35 UI/可访问性审查 → 字体/对比度/触控区/文案问题
- agent-36 代码逻辑走查 → 4 类崩溃隐患
- agent-38 游戏设计专家 → 闯关感诊断（缺关卡状态机/星星/连击/爱心/boss）
- agent-37 UI Finish-Gate → 横竖屏问题（无方向锁、旋转丢进度）

## 二、已修复（本地已改，**尚未全部编译验证与发布**）

### 服务端 remote_server.py（版本已改 3.5.5，已部署过 3.5.5 但含部分修复）
1. ✅ `api_challenge_config_set` 调用不存在的 `set_account_config` → 改 `save_account_config`（原必 500）
2. ✅ 48 处 `with self._conn() as c` 连接泄漏 → 新增 `Store.conn()` 上下文管理器（contextmanager + finally close），全部替换
3. ✅ 补 `import urllib.request` / `import urllib.error`（AI 接口 except 里 NameError → 502）
4. ✅ `_ai_key_crypt` 解密时未 base64 解码 → 修（密钥永远解不出来）
5. ✅ 脏输入 502：新增 `_safe_int()`，用于 ord 转换 2 处；elapsed 非 list 降级；practice 关卡题数<4 时 `random.choice([])` → 加保护
6. ✅ 正确率榜 `accuracy` 只存最近一轮 → 改累计 `correct/answered`
7. ✅ `max_ord` 客户端可传 99999 绕过难度曲线 → 改服务端从本局题目 ord 推导（qmeta 扩为 5 元组含 ord）

### 客户端
8. ✅ `MainActivity` 闯关入口按钮在 `refresh()` 里每次 addView → 无限累加；改字段 + 先 remove 再 add
9. ✅ 错别字「输入框关成绩」→「闯关成绩」
10. ✅ `elapsed[]` 恒为 0（questionShownAt 设了不用）→ next()/submit() 计算
11. ✅ `ChallengeGate` 单 boolean → 引用计数 + 心跳（避免页面切换中间窗口误判、长答题被误判僵尸）
12. ✅ 打卡保存可无限刷星 → 加 `starsSettledToday` 只补差额
13. ✅ 交卷无防重入 → AtomicBoolean `submitting`
14. ✅ 结果页卡死（关弹窗后 current>=length 反复 submit）→ 加 `finished` 标志
15. ✅ 排行榜重复叠加（`getChildCount() > 5` 魔法数 + 快速切榜旧回调）→ `rankBox` 容器 + `loadSeq` 丢弃过期回调
16. ✅ 年级选择 bug（只给自己打 sel 标记不清其他）→ 清除全部再设 + 改背景色
17. ✅ 登录入口前置到闯关页首屏（`addLoginStrip`）

## 三、3.7.0 已完成（闯关感核心，真机验证）

- ✅ **单题即时判分**：新增 `POST /api/v1/challenge/answer`，与交卷同口径。
  客户端答对弹跳+连击、答错抖动+标绿正确项；作答后选项全部锁定防改。
- ✅ **关卡地图页** `ChallengeMapActivity`：章节 + 节点三态（⭐已过 / ▶当前 / 🔒锁定）+ 👾Boss。
  `GET /api/v1/challenge/map`，按历史成绩算每关最高星。首页「出发闯关」改为进地图。
- ✅ 答错讲解展示（只列错题）
- ✅ 档案改名同步服务端、退出登录清 kid_*、排行榜空态/tab选中/横排布局
- ✅ 「下一题」与选项隔离（提示文字+间距+未选置灰）

## 六、3.8.0 已完成（爱心/勋章/老师端真机闭环）

- ✅ **爱心机制**：每关 1 颗护心，答错扣、扣完按钮变「结算」；
  与"4 题对 3 题才过关"规则严格对齐，不欺骗孩子。真机验证：答错后显示"💔 护心用完了"。
- ✅ **勋章墙**：7 种成就（初出茅庐/十关小将/三十而立/星光闪闪/星海遨游/Boss克星/全对达人）
  由服务端自动授予，未获得的置灰显示 🔒。真机验证：显示"我的勋章（1/7）"。
- ✅ **老师端完整闭环真机验证**：生成班级码 → 出题建关卡 → 指派给孩子 →
  孩子端查到 → 老师看汇总表 + 明细 + 绑定学生。
- ✅ 明细数据完整：题干、孩子所选、正确答案、每题耗时均正确入库
  （线上早期记录为空的属历史遗留，新数据已正常）。

## 七、**待修**（agent 报告但还没改的）

### 高优先
- [ ] **配置数字框无校验**：输入 22 位超大数能保存并破坏数据（agent-33 问题4）→ 需在 MainActivity 保存规则时 clamp
- [x] ~~闯关感~~ 已落地关卡标题/宝石/连击/星星结果页/地图（爱心体力、Boss HP 未做）
- [x] 首页「⭐星级」已从 map 汇总真实星数
- [ ] **横竖屏**：三个儿童 Activity 无 `screenOrientation`、无 `onSaveInstanceState` → 旋转丢整局进度；建议 Manifest 加 `portrait`
- [ ] **RestOverlay 倒计时对比度 1.71:1**（几乎看不清）→ 改 `Ui.PRIMARY` 或 `KidsUi.INK`
- [ ] **总开关橙色底白字 1.80:1** → 改深橙 `#B15C00`
- [ ] `QuizActivity`/`PinGate` 用 DisplayMetrics 判横屏（MIUI 恒竖屏，是错的）→ 改用 `Display.getRotation()`

### 中优先
- [ ] 会员中心文案矛盾（「剩 0 天」+「还有 7 天」）+ 日期算错
- [ ] 排行榜空态/失败态、tab 选中态不更新
- [ ] `KidsRankActivity`/`ChallengeGameActivity` 全用 `Ui.*` 没用 KidsUi（儿童端视觉不统一）
- [ ] 触控区 <48dp 一批（PinGate 横屏数字键 40dp、返回 31dp 等）
- [ ] `logout()` 不清 `kid_*` 字段 → 换账号后 child_id 残留导致 403
- [ ] token 过期无 401 处理，一直显示已登录
- [ ] `saveProfile()` 不调 `/api/v1/child/profile` → 改名后服务端/老师端看到的还是旧名字
- [ ] `leaderboard_opt_in` 硬编码 true（隐私）
- [ ] 答题页结果不显示解析（explanation 已下发但没用）
- [ ] accuracy 显示口径（10000 制 vs 100 制）需统一

## 八、关键文件

- 服务端：`server/remote_server.py`（3.5.5）
- 儿童端 UI：`KidsUi.java`(设计系统)、`KidsHomeActivity`(首页)、`ChallengeGameActivity`(答题)、`KidsRankActivity`(排行)
- 门禁：`ChallengeGate.java`、`GuardService.java`
- 家长端：`MainActivity.java`、`PinGate.java`
- 文档：`docs/59`(兼容)、`docs/60`(玩法)、`docs/61`(闯关)、`docs/62`(老师端IA)、`docs/63`(AI出题)、`docs/64`(小程序)、`docs/65`(年龄分档)

## 九、验证方式

- 构建：`export TVLOCK_KEYSTORE=...; export TVLOCK_STORE_PASS=$(cat keys-rotated/.passphrase); export TVLOCK_KEY_ALIAS=tvlock-v2; export TVLOCK_KEY_PASS="$TVLOCK_STORE_PASS"; bash scripts/build_guard.sh`
- 门禁：`bash scripts/qa_g48.sh`（应 198/198）
- 真机：`/Users/yxy/ohos-tools/platform-tools/adb -P 5038 -s 737515e1`
- 线上：`https://erazer-msfv41qq.tail77240e.ts.net`，admin token `j_ykNbvhicFOjCALSXSQhyEIUyS5ieSHvS0UJlTcZdc`
