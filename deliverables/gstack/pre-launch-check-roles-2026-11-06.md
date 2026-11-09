# 电视答题锁 · 三角色上线前全检（运维 / 家长 / 孩子）

**日期**：2026-11-06
**场景**：上线前检查（代码审查 + 安全审计 + QA 测试 + 设计审查 + 链路根因）
**参与成员**：产品评审员（家长） + 安全官（运维） + QA 与发布（孩子） + 设计顾问（视觉横切） + 调查员（链路横切）
**受检版本**：源码 2.1.3 / versionCode 37 / 签名 `dc77e470…`
**重要前提**：电视上**实际安装的是 2.1.1**；2.1.2、2.1.3 均已编译但**未装机**（电视离线）。用户历次实测反馈全部来自 2.1.1，本轮所有走查均为代码层静态审查，无真机验证。

---

## 📌 TL;DR（执行摘要）

- 整体结论：🔴 **No-Go**。五份结论一致指向「当前形态不能交付」，其中 8 项属交付阻断。
- **运维**：4 条公网/鉴权口子属「暴露即不可撤回」；ADB 收尾只是提示不执行；回滚脚本会把电视还原到错误桌面。
- **家长**：手机管理页显示的口令算法与真实校验**不是一回事**，照着输必错且一次即锁；绑定码过期形成死结，远程首次绑定基本不成。结论是「不会愿意继续用」。
- **孩子**：2.1.3 新引入的「答对自动跳下一题」可被连点穿透、误交下一题；两列布局焦点有黑洞；免答券按钮按不动；而用户投诉的四项在实装的 2.1.1 上**一条都没生效**。
- 下一步：先修 8 项阻断 → 装机 2.1.3 → 按真机验收矩阵复检 → 再谈交付。

---

## 🎯 核心结论卡片

| 项目 | 内容 |
|------|------|
| Go / No-Go | 🔴 **No-Go**（安全官明确「运维侧不支持以当前形态交付」，产品评审员明确「家长不会愿意继续用」） |
| 严重度分布（去重合并后） | 🔴 8 / 🟠 14 / 🟡 4 ＝ 26 条 |
| 阻塞项 | 8 条，其中 4 条为公网/鉴权不可撤回类 |
| 关键行动项 | 5 条，见文末行动清单 |
| 回滚能力 | ⚠️ `scripts/restore.sh` **不足以精确还原**（详见「回滚预案」） |
| 建议负责人 | 公网服务与鉴权部分需安全负责人签字；其余由工程负责人复核 |

---

## 1. 各成员核心结论（转述，非原文）

### 🛡️ 运维人员（安全官，OWASP M1–M10 + STRIDE）
- 核心判断：4 项 🔴 属「发出/暴露即不可撤回」——ADB 收尾是空头提示、6 位弱 token + exported 广播可穷举、`remote_set` 可把设备劫持到任意服务器、Funnel 公网下绑定码枚举链（XFF 可伪造绕过限速）。明确**不支持以当前形态交付**。
- 关键建议：上线前关掉/改掉 8 类东西；`restore.sh` 需按装机前快照重写；服务端补 nonce 去重、先验签再注册、私钥入 Keystore。

### 👨‍👩‍👧 家长（产品评审员，Office Hours）
- 核心判断：**不会愿意继续用**——家长会归类为「连设置都进不去的坏电视」。三条硬阻断不修，其余体验优化根本不会被看见。
- 关键发现：`assets/admin.html:62,120` 仍按「今天日期各位数字相加取个位」显示「今天的口令」，而 `GateState.datePin()` 早已改成 `TrustedClock.hourOfDay() % 10`；家长照手机页给的数字输**必错**，`PIN_FAIL_CAP=1` 一次即锁，`:65` 还印着「连错 5 次锁 10 分钟」。
- 关键发现：绑定码只在首次注册时设 `bind_exp = now+600`，`touch()` 不续期，`api_poll` 每次回显同一个码 → 过期后「回电视刷新」拿到的是同一个过期码；`/register` 里 `STORE.bind(code, uid)` 返回值未检查，填错码静默注册成功。
- 关键发现：2.1.0 已下线授权，但 `ParentSettingsActivity:525` 仍留「授权码（售后/临时授权）」入口与 `:1015`「授权成功：1 小时内不弹题」；2.1.3 新增的「主动求助」卡建议「调年级/单元」，而 `:446-448` 明示进度按日期自动、只显示不可改。

### 🧒 孩子（QA 与发布，issue 分类学）
- 核心判断：用户投诉的四项在电视实装的 2.1.1 上**仍然存在**（该版本没有「答对了！」、TTS、「我不会」、MODE_FEEDBACK，答对仍进讲解页要再按确认）；2.1.3 的修复全是未装机的源码。任何真机结论必须先确认装的是哪一版，否则会把「没装」误判成「改坏了」。
- 关键发现（2.1.3 新引入）：`speedChecked` 被 `answer()` 与 `skipAnswer()` 共享，一次置 true 后本题所有入口免检；反馈页 900ms 内连点确认键，跳到新题后吞键失效，而新题 `selected` 默认 0 → 连点尾巴直接交出 A。
- 关键发现：两列布局里 C 的 `Down` 未设、两个求助键的 `Up` 都硬指 D，遥控器「下得去、上不对」；免答券 `usePass` 不在 `optionViews`、无 id/焦点链，且 `onSkip` 白名单不含它 → 确认键被 `answer(selected)` 拦走，按钮按不动。
- 其他：题库 2428 题＝2 选项 12 道（判断题 50%）+ 4 选项 2416 道，**无 3 选项**；「没学过」会 `lastKnowledge=null` 回常规池换题、不清 `rightStreak`、无次数上限，虽不能直接耗到放行但成了「换题券」。

### 🎨 视觉与交互（设计顾问，横切三角色）
- 核心判断：11 条（🔴5 / 🟠5 / 🟡1）。最值得先改三处：① 桌面 HUD 超宽 + 逐秒抖动（常驻、家长每帧可见，改动最小）；② 反馈页 900ms + 整块红底（决定孩子「愿意答」还是「怕」，非纯观感）；③ `Design` 令牌脱管（15 个 XML 与 Java 裸 sp/裸色绕开令牌表，是「高大上」收敛不了的根因）。
- 孩子侧：900ms 读不完 64sp 主 + 30sp 副 + 24sp 第三行且压 TTS；答错整块 `DANGER #C63C3C` 是惩罚色；`root` 无 `ScrollView`，64sp 块加 dp(60) padding 有裁切风险；两个求助键与 A/B/C/D 同 weight、同圆角，3 米外分不出，遥控器连按即第 5/6 个选项。
- 家长侧：HUD 一行 5 段用 `WRAP_CONTENT` 无 `maxWidth`/ellipsize，右端时钟与「⚠ 时间未校验」先被裁；比例字体位数变化让行宽逐秒跳（无 `TextUtils.equals` 防抖）；看板 11 个区块全 20–24sp 同款卡片、无主次；统计图表拿 `FOCUS` 蓝当数据色、无图例。
- 运维侧：`res/layout/*.xml` 有 10/11/12/14sp，Java 有 11/13/21/26/44/68sp 裸数字，**无一处引用 `Design.T_*`**；网页按钮约 34px 触控高度低于 44px，缺 `:focus-visible` 与错误态。

### 🔧 跨模块链路（调查员，只读根因）
- 核心判断：三个角色单独看不出来、串起来才炸的问题集中在**计时口径与时间源**。最大盲区：电视离线且实装 2.1.1，2.1.2/2.1.3 的播放进度、口令、免打扰、远程、反馈全部只存在于源码与未安装 APK，一条真机 logcat 都没跑过。
- 关键发现：免打扰期间心跳直接 return，`watching=true` 且 `settleElapsedMs` 不更新；校时失败也置 `lastSyncMs` 导致 30 分钟不重试；`files/gate.json` 覆盖层会盖掉 `gate_cfg` 让远程改规则静默失效；`force_rest` 绕过 tick 前置条件压在正在答的题上；HUD 每秒刷但业务数值 5 秒才推进；`LanServer.today()` 用 `new Date()`，与 `TrustedClock.day()` 是两套日历。

---

## 2. 综合审查发现（去重合并，按严重度排序）

> 每条均由主理人对照源码核实；`〔现〕`＝实装 2.1.1 即存在，`〔留〕`＝装 2.1.2/2.1.3 后仍在，`〔新〕`＝仅 2.1.3 源码引入。

| # | 严重度 | 类别 | 位置 | 问题 | 建议 | 来源 |
|---|--------|------|------|------|------|------|
| 1 | 🔴 | 安全·公网 | `remote_server.py:446-447,302-305,333-344,546` | `_ip()` 直接取 `X-Forwarded-For` 首值 → 换头绕过登录限速；`/bind`、`/register` 无限速；绑定码 6 位/10 分钟且 `api_poll` **每次回显**；命中即可下发 `force_rest`/改规则/放行。附带密码下限只 6 位（文档写 12）、Cookie 无 `Secure`、会话 30 天无撤销、`/p/cmd` 无 CSRF | XFF 只取可信代理追加值；`/bind`/`/register` 补限速 + 账号级锁定；绑定码 ≥8 位或 32bit token；绑定后不回显；Cookie 加 `Secure`；会话可撤销 | 安全官 + 家长 |
| 2 | 🔴 | 安全·鉴权 | `GateState.java:912`、`AndroidManifest.xml:252-254`、`GateCommandReceiver.java:50` | `adminToken()` 用 `new java.util.Random()` 生成 **6 位**、终身不变；receiver `exported=true` 无 permission、无失败计数/限流。`clear_pin_lock` 配合 `PIN_FAIL_CAP=1` 把「1 次机会」变成无限次试口令 | token 换 `SecureRandom` ≥128bit 且可轮换；receiver 加 signature 权限或 `exported=false`；广播失败全局限流 | 安全官 + 家长 |
| 3 | 🔴 | 安全·劫持 | `RemoteAgent.java:126-132`、`GateCommandReceiver.java:147-154` | `isAcceptableUrl()` 对**任意 `https://` 无条件放行**（无主机白名单/pinning）；`serverUrl()` 优先读 prefs 覆盖出厂域名；一条 `remote_set` 广播即可把设备指向攻击者服务器，且服务器→设备方向**无任何签名** | 出厂域名锁定/白名单；下行命令签名 + 时间戳；`remote_off` 后禁止远程改回 | 安全官 |
| 4 | 🔴 | 功能·家长阻断 | `assets/admin.html:62,120,65` / `GateState.java:700,1240` | 〔现+留〕手机管理页显示的「今天的口令」按「月日求和取个位」算，真实校验是 `hourOfDay()%10` → 家长照输必错，一次即锁 10 分钟；页面还印「连错 5 次」。2.1.2 只改了电视口令屏文案，**手机页完全没动** | 两端统一口径或删掉展示块改指交付卡；留可带走的口令卡；放宽为 3 次机会/锁 2 分钟；给自助解锁入口 | 家长 |
| 5 | 🔴 | 功能·绑定阻断 | `remote_server.py:298,312,339,546,581` | 〔现+留〕绑定码只在首次 INSERT 设 `bind_exp=now+600`，`touch()` 不续期，`api_poll` 回显同一个码 → 过期后「回电视刷新」拿到的是同一个过期码，形成死结；`/register` 的 `STORE.bind()` 返回值未检查，填错码静默注册成功，只见「还没有绑定电视」 | 过期自动换码并推送；注册/绑定失败显式报错；绑定码显示剩余有效期 | 家长 |
| 6 | 🔴 | 功能·计时 | `GateService.java:93-96`、`WatchClock.java:25,85-104`、`TrustedClock.java:50-58`、`LanServer.java:352` | 〔现+留〕免打扰期间心跳直接 return，`watching=true` 且 `settle` 不更新；因 `MAX_TRUSTED_ELAPSED_STEP_MS=12h`，**在视频 App 前台开启免打扰**后，恢复第一个 tick 会把整段（≤12h）一次计入观看 → 立刻弹题。叠加：校时失败也置 `lastSyncMs`（30 分钟不重试）、`hourOfDay()` 依赖默认时区、`LanServer.today()` 与 `TrustedClock.day()` 两套日历 | pause 开始/结束 `rebaseOnClockJump()` 重置基准不计费；失败置短重试；统一可信时间源并固定时区；`pin_lock_until`/`pauseUntilMs`/`rollDay` 同步改 | 调查员 + 主理人复核（比原报告更严重：是整段 12h 而非 5 分钟） |
| 7 | 🔴 | 运维·交付 | `scripts/deploy.sh` 末段、`scripts/preflight.sh`、`RemoteAgent.java:146-148` | 〔现+留〕ADB 收尾只是 `echo` 提示，不执行不验证；`ro.adb.secure=0` 下 5555 无授权 shell，而「断电重启自动关 ADB」迫使复检反复人工重开，客户极易长期开着。目标机**恰好是 IPv6-only**，但 `deploy.sh:54` 把 IPv6 当「已带端口」不补 `:5555`、`${SERIAL%:*}` 截断存证文件名，preflight 全程 IPv4、内网白名单不认 `fe80::/fd00::/::1` | 收尾改硬步骤（disconnect→关开关→`nc -z` 验证→不过则部署判失败）；复检走出站通道；`[addr]:5555` 方括号规范化 + IPv6 探测 | 安全官 |
| 8 | 🔴 | 功能·孩子 | `QuizActivity.java:96,576,1051,1106,1134,1145`、`renderFeedback()` | 〔新〕`speedChecked` 被 `answer()`/`skipAnswer()` 共享，一次置 true 后本题所有入口免检；反馈页吞键只覆盖 `MODE_FEEDBACK`，900ms 跳到新题后完全不设防，而新题 `selected` 默认 0 → 连点尾巴直接交出 A。这是「答对自动跳下一题」核心改动自带的新漏洞 | 新题加提交冷却、丢弃跳页后前 2 个确认键；`speedChecked` 改按时间窗每次都判而非每题一次 | QA |
| 9 | 🟠 | 运维·回滚 | `scripts/restore.sh:15,56,61` | 硬编码 `STOCK_HOME=com.mitv.tvhome`、不读 `restore/state/` 快照；最近快照 `192.168.1.185-20261106-100018.txt` 记的原 HOME 是 `com.xiaomi.mitv.settings/.entry.FallbackHome`，且 `com.mitv.tvhome` 原本就是停用包 → 还原到错误桌面；动画缩放/无障碍/appops/通知监听均未回写 | 改为读快照驱动的还原脚本 | 安全官 + 快照核实 |
| 10 | 🟠 | 运维·数据 | `scripts/deploy.sh:190-195`、`remote_server.py:307-309,511-512` | 签名变更触发卸载重装，注释只说丢「累计时长和口令」，实际连带丢 `gate_remote` 的 `priv_pkcs8` 与绑定码；换私钥后服务端判 `pub` 冲突返回 409，设备**永远注册不上**，排错表无此条 | 手册列全丢失项；服务端提供「运维换绑公钥」入口；装机前导出 PIN/绑定关系 | 安全官 |
| 11 | 🟠 | 安全·滥用 | `remote_server.py /p/cmd`、`GateState.java:622-623`、`RemoteAgent.java` `forceRestNow` | `/p/cmd` 只验登录 + 设备归属，args 原样入队无配额/冷却；`setPauseMinutes` **无 clamp**，一次 `pause` 可让闸门长期停摆；`force_rest` 直接 `startActivity` 绕过 tick 的「答题优先/away/quizVisible」守卫，可反复顶起休息页形成骚扰/DoS，也可能压在正在答的题上 | 服务端对 op 做频率/冷却/参数白名单；`pause` 加上限；高危操作二次确认；远程命令与本地心跳统一状态机 | 安全官 + 调查员 |
| 12 | 🟠 | 安全·重放 | `RemoteAgent.java:64,194-201`、`remote_server.py:499-504,506-526,317-326` | 设备私钥 Base64 明文存 SharedPreferences，未入 Android Keystore；`api_poll` 只校验 `|now-ts|≤10min`，**无 nonce/去重**；首次注册「先 upsert 后验签」；`pending()` 取走即置 `delivered=1`，拿到私钥可抢先取走命令使家长「立即停止」永不生效。（注：`_invn` 已正确用模群阶 N，不是缺陷） | 私钥入 Keystore 硬件绑定；加 nonce + 服务端去重缓存；先验签再注册；命令执行后回执 | 安全官 |
| 13 | 🟠 | 功能·配置 | `GateState.java:799` `readOverlayFile()`、`RemoteAgent.java` `applyConfig/buildStatus` | `files/gate.json` 覆盖层在 `loadConfig()` 最后盖掉 `gate_cfg` 同名键，导致广播/远程改阈值静默不生效；`applyConfig` 只支持 7 个键，缺 `pin`/`pin_mode`/`subjects`/`learned_order`/`term`（`GateCommandReceiver` 全支持），所谓「两端完全一致」不成立；`buildStatus` 不上报 `overlay` | 改配置前清覆盖层并回读生效值；补齐键；状态里加 `overlay_active` | 调查员 |
| 14 | 🟠 | 功能·HUD | `MainActivity.java:540-568`（2.1.2 新增） | 〔留〕HUD 每秒 `setText`，三个业务数值取自 `accumulatedMs()`/`restAccumulatedMs()`/`todayWatchedMs()`，**只在 5 秒心跳推进** → 秒位每 5 秒跳 5 格，只有末尾 `HH:mm:ss` 是真每秒。用户要的「实时在变」只修了一半 | 用 `elapsedRealtime` 差值本地插值补齐秒位，或把业务数值只显示到分 | 调查员 + 主理人确认（本轮自己写的代码） |
| 15 | 🟠 | 功能·残留 | `ParentSettingsActivity.java:525,925-1019`、`LicenseManager.java` | 〔现+留〕授权已下线，规则页仍留「授权码（售后/临时授权）」按钮与「报 8 位机器码换 4 位码」文案，`:1015`「授权成功：1 小时内不弹题」仍是绕过管控的口子；家长读成还要另买授权 | 删入口或明确标「仅售后」；清理 `LicenseManager` 试用/激活文案 | 家长 |
| 16 | 🟠 | 功能·统计 | `ParentSettingsActivity.java:688,446-448`、`LanServer.java:290`、`admin.html:115` | 〔新〕「主动求助」卡建议「调年级/单元」，但进度按日期自动、只显示不可改，**单元没有入口**；卡片不可点；「我不会」完全无建议；`LanServer.state()` 已上报 `skip_*`，但 `admin.html` 的 `render()` 不渲染，手机端看不到（与 `docs/27` 说法不符） | 改成可点直达按钮、两类分别给动作；手机端补显示或改文档 | 家长 + 主理人确认（本轮自己写的代码） |
| 17 | 🟠 | 功能·反馈 | `remote_server.py:644,674,773` | 〔留〕「立即停止观看」点下去只 `alert('已下发，电视最多 30 秒内执行')`，命令仅入队即返回 ok，离线也照样弹「已下发」，无执行回执、页面状态不刷新 | 回显「已执行 / 离线待下发」+ 状态轮询 + 命令 ack | 家长 + 安全官 |
| 18 | 🟠 | 功能·口径 | `ParentSettingsActivity.java:673,751,757`、`StatsStore.java:159,222` | 〔留〕同屏三个区间两个百分比：「今天」用 gate 实时账、`weeklyText` 是滚动 7 天却叫「本周总结」、`weekReport` 是上周且带「前一周 Y%」，家长无法判断哪个是当前 | 统一标注区间或只留一个主口径 | 家长 |
| 19 | 🟠 | UI·孩子 | `QuizActivity.java:636-704,133-138,544-569,526-566` | 〔新〕900ms 读不完 64sp+30sp+24sp 三行且压 TTS；答错整块 `DANGER` 是惩罚色、与「让孩子愿意答」相悖；`root` 无 `ScrollView` 有裁切风险；两个求助键与 A/B/C/D 同 weight 同圆角、仅 24sp vs 30sp 弱差异，遥控器连按即第 5/6 个选项；两列布局 C 的 `Down` 未设、两个求助键 `Up` 都硬指 D → 焦点黑洞 | 反馈 1800ms + TTS 完成回调；答错改 `AMBER_BG` 或红仅作 4dp 左边条、底回 `SURFACE`；求助键改胶囊 + 描边 + 与选项隔 32dp；按列几何重接焦点 | 设计 + QA |
| 20 | 🟠 | UI·家长 | `MainActivity.java:530-566`、`ParentSettingsActivity.java:611-776,250` | 〔留+新〕HUD `WRAP_CONTENT`、一行 5 段、无 `maxWidth`/ellipsize，右端时钟与警告易被裁；比例字体位数变化使行宽逐秒跳（无 `TextUtils.equals` 防抖）；看板 11 区块全 20–24sp 同款卡片无主次，周报卡与求助卡同外观；「只有 1 次机会」这类最高后果规则却用 18sp `note` | 拆 3 个等宽 `TextView` + MONOSPACE + `MATCH_PARENT` + 防抖；今日数字升 46sp；次级卡降 `SURFACE_2`；高危规则升 24sp + WARN 底条 | 设计 |
| 21 | 🟠 | 功能·奖励 | `QuizActivity.java:452-462,1101-1126,1072-1079` | 〔现+新〕免答券 `usePass` 不在 `optionViews`、无 id/焦点链，且 `onSkip` 白名单不含它 → 确认键被 `answer(selected)` 拦走，攒到券也按不动；「没学过」令 `lastKnowledge=null` 回常规池换题、不进 `extra_cap`、不清 `rightStreak`（连对攒券不被打断）、无次数上限，成了「换题券」；但 `correct` 不涨，**不能直接耗到放行** | `usePass` 纳入白名单 + 二次确认 + 防连点；skip 时清 `rightStreak`、限单轮换题数 | QA |
| 22 | 🟠 | UI·一致性 | `res/layout/*`（15 个）、`Design.java:17`、`server/remote_server.py:703-714` | 〔留〕XML 有 10/11/12/14sp，Java 有 11/13/21/26/44/68sp 裸数字，**无一处引用 `Design.T_*`**，改令牌不生效；裸色 `0xCC8A4B00`（＝AMBER_BG 却重写）、`0x1FFFFFFF`、`0xD9FFFFFF`；`paint()` 不用 `Design.round()`；统计图表拿「焦点唯一蓝」`FOCUS` 当数据色且无图例；网页按钮约 34px < 44px 触控下限、缺 `:focus-visible` 与错误态 | `T_*` 落 `dimens.xml`，XML 改 `@dimen/`、Java 改 `Design.T_*`；新增 `DATA`/`LINE` 令牌并补图例；按钮 min-height 44px | 设计 |
| 23 | 🟡 | 运维·脚本 | `scripts/deploy.sh:2,30-48,261,317` | 头部注释仍写「交付包 g37 / versionCode 19」；20 级 APK 回退链会在主产物缺失时**静默装旧版**；`:261` 读历史 logcat 未先清缓冲，上一轮「被拒」行会让本次正确 token 误判复位失败；没带口令时 `[核]` 整段跳过，release 包 run-as 又读不到 prefs | 注释更新；回退链 fail-fast；第 6 步前 `logcat -c`；提供无需 token 的只读状态入口 | 安全官 |
| 24 | 🟡 | UI·细节 | `QuizActivity.java:1296-1317,1372`、`ParentSettingsActivity.java:831` | 进度条仅 dp(10) 高、圆角硬编码 5，3 米外看不见；`foot` 20sp、「还差 N 道」24sp 偏小；「还差 N 道」不因 skip 变化而 `asked` 却涨，看起来像卡死；菜单键任意 mode 进 PIN 页打断答题，`modeBeforePin=MODE_FEEDBACK` 时进程重建落成 `MODE_EXPLAIN` | 进度条 dp(16) + 右侧「3/5」；次要文字 ≥24sp；出题页屏蔽菜单键；给「已换 X 道」可见反馈 | 设计 + QA |
| 25 | 🟡 | 内容 | `assets/questions.json` | 2428 题＝2 选项 12 道（判断题 50%）+ 4 选项 2416 道（25%），无 3 选项；答错会讲解 + 同知识点补题且每题重排，穷举成本不低，但判断题配合「换题券」可刷 | 判断题降权或补足为 4 选项 | QA |
| 26 | 🟡 | 验证 | 全局 | 电视实装 2.1.1；2.1.2（口令屏删提示、HUD 每秒刷新）与 2.1.3（反馈页、两个新选项、独立统计）**一条都没上机**。用户报的「口令进不去 / 分钟数不变 / 反馈不明显」都是旧版现象；`deploy.sh` 无装机版本断言，云端无 `expected_version` 告警 | 先装机 2.1.3 再逐条验收；报告里所有「已修复」标注为「代码层修复、待真机确认」；deploy 加版本断言 | 调查员 + QA |

---

## 🚫 阻塞项清单（上线前必须关掉 / 改掉）

1. **公网绑定码枚举链**（发现 1）：修 XFF 限速绕过；`/bind`、`/register` 补限速 + 账号级锁定；绑定码升位、绑定后不回显、过期自动换码；密码下限提到 12 位并强制；Cookie 加 `Secure`；会话可撤销。
2. **弱 token + exported 广播**（发现 2）：`adminToken` 换强随机且可轮换；receiver 加 signature 权限或 `exported=false`；广播失败限流。
3. **`remote_set` 域名劫持**（发现 3）：出厂域名白名单 + 下行命令签名；或交付默认 `remote_off`（当前 `enabled()` 出厂即开、未配对先上报）。
4. **家长进不去**（发现 4、5）：手机页与电视端口令口径统一或删展示块；留口令卡与自助解锁；放宽为 3 次机会/锁 2 分钟；绑定链路失败显式报错。
5. **计时与时间源**（发现 6）：免打扰 `rebaseOnClockJump`、可信时间失败重试、统一日历与固定时区。
6. **ADB 与 IPv6 交付**（发现 7）：收尾改脚本强制 + 验证；`[addr]:5555` 规范化与 IPv6 探测；确认 Tailscale 节点归属与 ACL。
7. **2.1.3 连点穿透**（发现 8）：新题提交冷却 + 丢弃跳页后前 2 个确认键 + `speedChecked` 改时间窗判定。
8. **cleartext / 参数 / 私钥**（发现 11、12）：`usesCleartextTraffic` 收成 `networkSecurityConfig` 白名单；`pause`/`force_rest` clamp 与冷却；私钥入 Keystore；poll 加 nonce；先验签再注册。
9. **凭据脱敏**：token 不进 `am broadcast` 命令行（会进 shell 历史与回执）。
10. **回滚脚本**（发现 9）：按快照重写后再列入交付 SOP。

---

## 🔙 回滚预案（依据 `restore/state/` 快照，精确到装机前）

前置：人工重开 ADB（重启会自动关），按 `<电视IP>-<时间戳>` 选**本次装机前**那份快照（现有 19 份、跨 `.106`/`.185` 两 IP，须按时间对齐）。

1. **恢复 HOME**：用快照 `--- 原 HOME ---` 的真实组件 `cmd package set-home-activity`，**不要**用 `restore.sh:15` 的硬编码 `com.mitv.tvhome`。
2. **包状态**：以快照 `--- 原本已停用的包 ---` 为白名单，只 `pm enable` 我们本次停用的包；白名单里的保持停用，避免误启用广告/预装。
3. **动画缩放**：按快照三行 `global <key> <value>` 逐条 `settings put`。
4. **补脚本未存证项**：`accessibility_enabled` 总开关、`enabled_accessibility_services` 剔除 `HomeKeyService` 后写回原列表、appops `GET_USAGE_STATS`/`SYSTEM_ALERT_WINDOW` 原值、`pm grant` 的权限、`cmd notification` 监听列表。
5. **顺序**：恢复 HOME → 启包 → 摘无障碍/监听 → `pm uninstall com.ts.launcher`（会清空累计时长/PIN/题库/统计/激活码/设备私钥与绑定码，交还前先向客户导出并确认）→ `adb disconnect` → 关 ADB 开关 → `reboot` 验证首屏与 5555 closed。
6. **服务端收尾**：删 `tvlock.db` 中该设备记录与命令队列（否则残留设备继续轮询）；撤销家长账号会话。

> 结论：当前 `restore.sh` **不足以精确还原**，按 1–6 重写前不应列入交付 SOP。

---

## ✅ 行动清单

| # | 行动 | 负责方 | 紧急度 | 期望完成 |
|---|------|--------|--------|---------|
| 1 | 修发现 1–3（公网限速/绑定码/弱 token/receiver 权限/域名白名单），安全负责人复核签字 | 安全负责人 | P0 | 交付前 |
| 2 | 修发现 4–5（家长口令口径统一、绑定链路失败显式报错、放宽试错次数），让家长第一次就能进 | 客户端 + 服务端 | P0 | 交付前 |
| 3 | 修发现 7、9、23（ADB 收尾硬步骤、IPv6、回滚脚本读快照、deploy 版本断言与 fail-fast） | 运维 | P0 | 装机前 |
| 4 | 修发现 6、8、13、14、16（免打扰基准、连点穿透、覆盖层、HUD 秒位插值、求助卡入口），重编译 2.1.4 | 客户端 | P1 | 装机前 |
| 5 | 装机 2.1.4 并按三角色验收矩阵逐条复检（家长能否进/绑、孩子能否绕过、运维能否回滚、3 米可读性与 TTS 体感） | QA | P0 | 交付前 |

---

## ⚠️ 待完善 / 已知局限

- 电视离线，**本轮全部为代码层静态走查，无真机验证**；所有「已修复」表述均应标注为「代码层修复、待真机确认」。
- 3 米可读性、色弱/低亮度下绿红可辨、HUD 是否真超 1920px、TTS 与 900ms 体感，均需 S55 真机确认。
- 服务端已在用户另一台 Win11 机器上部署（Tailscale Funnel），本报告**未对运行实例做任何探测或攻击验证**，安全结论基于源码。
- 服务端 `remote_server.py` 的 24 项 `e2e_test.py` 此前已全过，但那是功能链路测试，不覆盖本轮的限速绕过、CSRF、绑定码枚举等对抗场景。
- 语文英语跟教材单元同步、CSV 导出、周末/假期规则、内容分级、暂停一周等 2.2 残留项不在本次全检范围。
- 所有阻塞项修完前，2.1.2/2.1.3 不建议装机到客户电视。

---

## 📚 成员产出索引

- `gstack-security-officer`（运维 / 安全官）：10 条发现（4🔴 5🟠 1🟡）+ 上线前必关清单 + 回滚预案；只读，未改文件/未连真机。
- `gstack-product-reviewer`（家长 / Office Hours）：10 条（4🔴 5🟠 1🟡）+ Top3 +「不会愿意继续用」判断；只读。
- `gstack-qa-lead`（孩子 / QA issue 分类学）：10 条（2🔴 4🟠 4🟡）+ 5 个疑点结论 + Top3 + 版本界（V1/V3）；只读。
- `gstack-designer`（视觉交互横切）：11 条（5🔴 5🟠 1🟡）+ 6 个怀疑点结论 + 最值得先改 3 处；只读。
- `gstack-investigator`（跨模块链路）：5 条链路漏洞 + 最大验证盲区判断；只读。
- 主理人复核：对全部关键断言逐条对照源码核实，其中 2 条修正了成员原文的严重程度（免打扰是整段 ≤12h 而非 5 分钟；HUD 秒位问题确认存在于本轮自己写的代码中），并合并重复项后形成 26 条综合发现。

---

> 本报告由软件工坊 AI 协作生成，关键决策请由工程负责人复核。
