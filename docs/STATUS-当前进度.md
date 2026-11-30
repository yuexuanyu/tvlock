# 当前进度快照（自动生成，供接手的模型快速接手）

> 更新时间：2026-12-01 00:05（**手机 guard 4.4.0/vc224** sha 54577dcc2f2fb5a1be7afbf2aa935fa7b0cdf4142834f8f0c1fc959fb2983027 + **电视 3.9.22/vc193** sha d818c933940b18d80091ce9667e335d5ddc6f172bd1f8f327e9b90b4663699d6，goal-3d2a43c3「数学题参数化随机生成 + 完全不重复，手机和电视用同一套逻辑」。用户 m31819「要做到完全不重复 手机和电视一样 尤其是数学 分析出题变量 让逻辑在合理范围随机数出题」、m31824「英语语文也可以记录知识点 灵活的考任意内容」。**做法**：新增模板化随机出题器——`quiz_templates.json`（纯数据，39 个模板）+ `QuestionGen.java`（逻辑，两端**只差 package 行、其余逐字节相同**，门禁断言保证不会再分叉）：模板含 `vars`（`[lo,hi]` 区间 或 `{"pick":[...]}` 候选）、`where` 约束、`stem`、`answer` 算式、`distractors` 干扰项算式、`explain`；`{...}` 占位符里可以放算式（`{B*Q}`，题目数字也参数化）；内置递归下降表达式求值器（`+ - * / % ( ) == != > < >= <=`，四层 parseCompare/parseAdd/parseMul/parsePrimary），求值失败则重摇；干扰项不足 3 个用 ans±k 递推补齐；选项随机打乱使正确答案位置也随机。覆盖 1~6 年级（加减乘除、排队 4 型、比多比少、找零/总价、长度时间换算、三位数加减、周长面积、平均数、混合运算含括号、百分数、体积、分数意义、连加），组合空间 **140 万**，远超一个孩子一年 1.5 万题 → **实际上永不重复**。**去重**：手机端 `QuestionBank` 加 `K_SEEN="gen_seen_v1"`（跨会话已出题干，cap 1200），生成题优先、固定题库 `pickFixed` 补位；电视端 `Questions.genMath` 用**题干 hashCode 造 `gen-xxxxxxxx` 题 id**，直接复用既有 `q_mastery`（答对 10 天/答错 3 天）做去重。**开发期验证**：Python 复刻跑「60 天 × 每天 15 题 = 900 题」，六个年级**题干重复 0、选项异常 0**；期间修掉 13 个模板问题（复合占位符需支持算式、小答案干扰项不足、跨模板同题干撞题、三元运算不支持）。门禁 qa_g48.sh 加 4.4.0 段 20 条断言（含两端生成器逐字节同构、两端模板字节一致、每模板采样 20 次都能稳定出题）→ **263/263**；两端编译 EXIT=0；证书 e7f1a97e。真机未验证（设备离线：`adb devices` 为空）。**已知未做**：语文/英语仍走固定题库——用户 m31824 追加的「英语语文按知识点灵活考任意内容」需要词库类模板（中英互译/拼音选字/近反义/量词/诗句填空），本轮只完成数学。**此前** 2026-11-30 18:40（**TV 3.9.21/vc192** sha fc075830f6da356cb4dad1b9984ecdfccf09ed578bf1341b151a3d45a8b29c50，解决用户报的「电视的题孩子说老重复」。根因三层：①出题窗口太窄——GateState.learnedOrder() 按开学日期推算单元（21天/单元），learnedOrderFloor() 原为「当前-1」只留 2 个单元，二上全科仅 **61 题**；每天 3 轮×5 题时 10 天内重复率实测 **72%**；②内置题库只有 2467 题且极不均衡（语文某年级仅 10-12 题、英语每学期仅 20 题）；③兜底链「单元窗口没题」直接退「整个题库」，会抽到别的年级的题，观感更乱。修复：①内置 assets/questions.json 换成线上全量选择题（2467→**4180**，语文1099/数学2118/英语963，APK 1.3MB）；②floor 放宽到「当前-2」（3 个单元），二上池 61→**129** 题，10 天内重复率 **72%→24%**（Python 400 次模拟）；③Questions.pool 加 ignoreOrder 形参，pick 兜底链改为「严格池→放宽单元池→全库」，先放宽单元再退全库。**顺带修工具误报**：tools/fix_question_bank.py 的排队题规则只认「前面A人→A+1」，把「一共T人、前面A人、后面几人？」8 道正确题误判成错题——按问句分型补全（后面=T-A-1、两人之间=|A-B|-1）后 458 道机器校验 0 错。门禁 qa_g48.sh 加 3.9.21 段 12 条断言→**263/263**；TV 证书 e7f1a97e；OTA 双表均 192/3.9.21。**此前** 2026-11-30 17:20（**TV 3.9.20/vc191** sha c71c1eec5ebb007acdd9a5672dc03a5acd93525844baab85287f23a4bc6b6c3a，goal-c7705bc5：电视端对齐手机端通用能力 5 阶段。 sha fc075830f6da356cb4dad1b9984ecdfccf09ed578bf1341b151a3d45a8b29c50，解决用户报的「电视的题孩子说老重复」。根因三层：①出题窗口太窄——GateState.learnedOrder() 按开学日期推算单元（21天/单元），learnedOrderFloor() 原为「当前-1」只留 2 个单元，二上全科仅 **61 题**；每天 3 轮×5 题时 10 天内重复率实测 **72%**；②内置题库只有 2467 题且极不均衡（语文某年级仅 10-12 题、英语每学期仅 20 题）；③兜底链「单元窗口没题」直接退「整个题库」，会抽到别的年级的题，观感更乱。修复：①内置 assets/questions.json 换成线上全量选择题（2467→**4180**，语文1099/数学2118/英语963，APK 1.3MB）；②floor 放宽到「当前-2」（3 个单元），二上池 61→**129** 题，10 天内重复率 **72%→24%**（Python 400 次模拟）；③Questions.pool 加 ignoreOrder 形参，pick 兜底链改为「严格池→放宽单元池→全库」，先放宽单元再退全库。**顺带修工具误报**：tools/fix_question_bank.py 的排队题规则只认「前面A人→A+1」，把「一共T人、前面A人、后面几人？」8 道正确题误判成错题——按问句分型补全（后面=T-A-1、两人之间=|A-B|-1）后 458 道机器校验 0 错。门禁 qa_g48.sh 加 3.9.21 段 12 条断言→**263/263**；TV 证书 e7f1a97e；OTA 双表均 192/3.9.21。**此前** 2026-11-30 17:20（**TV 3.9.20/vc191** sha c71c1eec5ebb007acdd9a5672dc03a5acd93525844baab85287f23a4bc6b6c3a，goal-c7705bc5：电视端对齐手机端通用能力 5 阶段。用户 m31143「电视端是不是很多后来修改的逻辑没有同步 看哪些是需要同步的同步过去」，拍板范围=连学习能力一起对齐。三端零源码共享，按语义重新移植：①3.9.16 滚动窗口硬锁（GateState window_* + noteWindowWatch 分钟桶 + windowExceeded/windowRecoverAt + tempReleaseWindow，GateService 优先于日限，RestActivity EXTRA_WINDOW_LOCK 全屏锁页+家长临时放行10分钟，家长端窗口卡，LanServer/Receiver 下发）②3.9.17 免打扰统一放行（RestActivity.askParentPin 与 QuizActivity.enterReleasePin 入口 gate.paused() 短路，家长端 paused() 免PIN）③3.9.18 时段控制+节假日（336格 SLOT_COUNT/MODE_LOCK_OUT/FREE_OUT、睡觉22:00-06:30/上学周一~五/窗口模板、跨夜窗、国务院2025/2026节假日+调休、scheduleDayIndex、nextAllowedAt，GateService 最高优先级时段锁，家长端遥控器化UI：开关+两档+三模板+4个起止stepper+节日开关+按N年填好）④3.9.19 题目级记忆+加练债务（q_mastery 答对10天/答错3天、questionDue、pool 到期过滤+空则放开防死锁、noteQuestionResult、practice_debt 每错5题欠2道最多2道、takeRoundDebt 进本轮题量、家长端诊断行、clear_qmastery 售后命令）⑤3.9.20 分步讲解+TTS（splitExplainSteps 按换行拆/单段按句切每2句一步上限6步、讲解N/M、确认键推进、AnswerFeedback.say 逐步朗读）。**顺带修真bug（双端）**：applySchoolTemplate 注释「周一~周五」而代码 d<=4 实际锁周日~周四，改 d>=1&&d<=5。门禁 qa_g48.sh 3.9.16~3.9.20 段31条断言→**263/263**；三端编译 EXIT=0；TV 证书 e7f1a97e（与线上一致可覆盖）；APK 1,103,261B。**注意坑**：scripts/build.sh 默认 keys/kiosk-release.jks=旧证书 dc77e470 不可覆盖线上，必须传 TVLOCK_KEYSTORE=keys-rotated/tvlock-release-v2.jks + TVLOCK_OTA_SECRET（/tmp/newkey.txt 已丢，用已知值 6647e2b3…e0ca）重建；OTA 需两张表：publish_guard_ota.sh 写 app_release，另 POST /admin/publish-apk（header 是 X-Apk-File/X-Apk-Name/X-Apk-Code，不是 X-App-*）写 apk_release（电视 poll 读这张）。双表均已 191/3.9.20。真机未验证（局域网扫 8099 无电视、adb 无设备）。**此前** 2026-11-29 14:48（**guard 4.3.0/vc223** sha 2731a83acd3fda219f5f571bf32d8d36a7e7e33ac3769e01299e6c503f5fe8be，goal-2a9a20ee：新增「滚动窗口观看时长限制」。用户 m30877「需要在加一个观看总时长的限制 x个小时内只能看x分钟 超出就无法观看 需要等总时间到了才可以」。用户拍板 two 点：①窗口小时 X 与限额分钟 M 两个独立值、家长可配（默认2小时/30分钟）②解锁=硬锁为主、家长可 PIN 临时放行一次应急。语义：过去 X 小时内累计观看 ≤ M 分钟，超出即硬锁（全屏遮挡、暂停视频、不答题解锁），等最早记录滑出窗口、累计自然降下来自动恢复。数据结构=分钟桶（key=可信时钟分钟序号、value=该分钟观看毫秒），GuardState 新增 K_WINDOW_ON/HOURS/MINUTES/BUCKETS/RELEASE_UNTIL + windowLimitOn/windowHours/windowMinutes（默认关，老用户零影响）+ noteWindowWatch（addUsedMs 与 addEarnTodayUsedMs 两条计时路径都记，锁定/临时放行期间不记防永久锁死）+ windowUsedMs/windowExceeded/windowRecoverAt + tempReleaseWindow/endWindowRelease + isLockedNow 纳入窗口超限（禁改设置同步生效）；新建 WindowLockOverlay.java（复用 QuizOverlay.showScheduleLock 硬锁样式，⏳+「看的时间到啦」+「约N分钟后能看」+「家长放行」按钮，关键坑同 4.2.3：点放行先 setVisible(false) 摘 overlay 槽位再 PinGate.verify，取消 setVisible(true) 恢复，放行后 tempReleaseWindow 10 分钟 + justReleased 8 秒抑制重建）；GuardService.onTick 在时段锁后、额度弹题前接入 windowExceeded 硬锁（pauseMedia + show 遮挡 + 无悬浮窗权限用 notifyQuizFullScreen 兜底），浮层早退检查补 WindowLockOverlay.isShowing；家长端 addSettingsSection 加 addWindowLimitCard（开关+窗口小时/限额分钟输入+保存+「最近X小时已看 N/M 分钟」状态）；DebugReceiver 加 case window/window_clear 真机自测（受总开关门禁约束）。门禁 qa_g48.sh 加 4.3.0 段断言→**262/262**；编译 EXIT=0；v2 证书；APK 46,191,960B。算法自检：看满30分钟超限锁、最早桶滑出（121分钟时）降到29分钟自动解锁、恢复时刻正确、临时放行不记账。真机小米 adb-737515e1 装223/4.3.0：广播触发 used=180s exceeded=true、`SmartWindowScenario ENTER_FLOAT_WINDOW APPLICATION_OVERLAY com.ts.guard` 证明遮挡创建、截图像素 #ECF3FE 占83.7% 确认全屏盖住、家长放行走 PinGate 链路（豁免期内直接放行）。**此前** 2026-11-27 17:25（**guard 4.2.3/vc222** sha 70daa11bbbc691170b476ca5624cd8beb96ce903105332be1c5a969c4e4f4029，goal-3ef7c34c：修复坐直遮挡页「家长放行不管用」。用户 m30118 报 bug。根因两处：①坐直遮罩 PostureBlockOverlay 是 TYPE_APPLICATION_OVERLAY 全屏窗口，占着 MIUI「同应用只能一个 overlay」槽位，点家长放行时 PinGate 口令卡 show() 静默失败看不到输入框；②即使放行成功，PostureMonitor 每帧仍判姿势，badSinceMs 未清零且无抑制期，下一帧立刻重建遮罩。修复对齐 RestOverlay.askPin 成熟模式：PostureBlockOverlay 加 justReleased()（pinAsking 期间无条件+放行后10秒抑制）、releasedAtMs/pinAsking/cachedApp 字段、askPin()（弹口令前先 setVisible(false) 摘窗口、放行 hideNow+pm.resetBadStreak、取消 setVisible(true) 恢复）、setVisible()；PostureMonitor 加 resetBadStreak() 清零违规连续判定、两处 show 前加 !justReleased() 抑制；DebugReceiver 加 case "posture" 便于真机 adb 触发验证。门禁 qa_g48.sh 加 4.2.3 段断言→**261/261**；编译 EXIT=0；v2 证书；APK 46,191,960B。**真机验证待设备连上**（当前 adb mdns 无发现/设备离线，无法解析 adb-737515e1）。**此前** guard 4.2.2/vc221 sha 9febbf32c0166146497a966019109017f993ad36e116c4516018b855c92a96c9，goal-086161f4：真机回归 4.2.0 两项需求全通过 + 趋势周报 UI 三处优化。真机回归结论：①趋势周报入口正常、云端+本地合并数据正确（11-19 27/80、11-20 24/24）；②免答券完整闭环——连对3题得1张、点券放行回桌面、再触发显示0张。真机发现并修 3 处 UI 问题：①accuracy 浮点噪声（33.79999923706055%→33.8%，String.format %.1f）；②30天里 0 作答日逐行刷屏→跳过 ans==0、空状态给「还没有作答记录」友好提示；③柱状图过长把数字/百分比挤到下一行→每格2题改每格4题、上限8格，全部单行显示。门禁 qa_g48.sh 加 UI 断言→**260/260**；v2 证书；APK 46,191,960B；真机装 221/4.2.2 截图确认单行清爽。经历 4.2.1/vc220（修①②，sha 3ef587bb）、4.2.2/vc221（修③）两次迭代。**此前** 4.2.0/vc219 sha cb15add49ef95f134dcebfadf5312b628882810028d90162d5e432a9d47a12a6，目标 goal-2aaf67dd 补手机端两项未实现需求。用户 m29301 拍板「云端本地结合 获取全数据处理 用一次免答题 3没看懂 根据要销售这个软件做」。①家长趋势周报=云端+本地结合全量数据：服务端新增 GET /api/v1/learning-trend（X-Account-Token，query child_id?/days?默认30上限90，读 challenge_answer_details+challenge_results 按 _local_day 聚合，返回 {ok,days:[{day,answered,correct,accuracy,challenges,passed}],week,total,source:"cloud"}，只读不改判分）；客户端新建 StatsStore.java（K_DAILY="stats_daily_v1"，noteAnswer(ctx,boolean) 每题分开记作答数a/答对数c、noteRound(ctx) 只记轮次r、prune 留30天、series 补空天、merge 按天加总两流不重叠），GuardState.addHistory 调 StatsStore.noteRound、QuizActivity/QuizOverlay 的 onPick 答对答错各调 StatsStore.noteAnswer（修复初版把 correct 当作答数导致本地正确率恒100%的bug）；家长端「我的」栏加「📈 学习趋势周报（近30天）」入口 showTrend()（后台拉云端+本地 merge、文本柱状图、云端失败降级仅本地）。②孩子免答券：GuardState 加 K_VOUCHER/K_CORRECT_STREAK + noteAnswerForVoucher（连对3道发1券、答错归零）/useVoucher；QuizActivity 与 QuizOverlay 答对/答错都记连对，两布局各加「用免答券放行（N张）」入口，用券直接 releaseRound+回原应用（无需PIN）；不碰判分口径与 leaderboard_opt_in。授权体系收敛/Ed25519密钥/设计系统三项按销售导向明确不补（云端账号+会员订阅已替代本地激活码，Ui.java 未改色值）。门禁 qa_g48.sh 加 4.2.0 段断言→**259/259**；py_compile OK；编译 EXIT=0；v2 证书；APK 46,191,960B。服务端 self-update bytes360928+set-ota-secret 恢复，端点实测 401=已注册。真机回归：当前 -P 5037 无设备连接，待设备连上后补测（趋势卡显示/免答券发放与使用）。此前 2026-11-26 11:36（**guard 4.1.8/vc217** sha 4abc80e9b52874dffec0201250e3161da5733b591e943fb871faba8ec7f68504，目标 goal-247fdeb8 排行榜/档案三问题修复，纯客户端改动无需 server self-update。用户报三问题：①闯关数榜显示0关 ②正确率榜「没有人上榜」没我排名 ③档案没填名字能直接保存（档案没存下）。根因链：本地 stale kid_child_id 属于别的账号/失效时服务端 api_child_profile 返回 403「无权修改这个档案」且无 child 字段，客户端静默吞掉→当前账号没建档→成绩记无效档案→榜单空/闯关数0。修复（全在 KidsHomeActivity.java）：①showProfileDialog 档案弹窗改 `.setPositiveButton("保存",null).create()+ThemeKit.apply+setOnShowListener` 里接管保存按钮，空名 setError+requestFocus+return 不关弹窗；②syncProfileToServer():861 与 syncProfileAndStart():618（点出发闯关，这是闯关数0的直接原因）两处都加 403 重建——`if(c==null&&o.has("error")&&childId>0){req.put("child_id",0);重建}`；③ConfigSync.readAll 对403读errorStream不抛异常，重建分支可达。KidsRankActivity 渲染：load 传 hasMe=rankInt>0、render 新签名带 hasMe，删掉空榜 early-return 藏卡片的问题——空榜也显示「🎖 我在榜第N名·X关/X%」我的卡片；未上榜说明原因（正确率榜答够20题、闯关榜要授权+建档）。榜单授权Switch冻结（合规P0默认0）、Ui.java未改。门禁 qa_g48.sh 加 4.1.8 段 8 条断言→**248/248**；编译BUILD_EXIT:0；v2证书 e7f1a97e；APK 46,175,576B。真机华为 4ABVB25306017805 装217 Success 三场景全验证：①档案弹窗清空名字点保存→弹窗不关+setError+requestFocus✓；②闯关数榜空榜仍显示「🎖 我在闯关数榜第1名·0关」+「哈哈0关」✓；③正确率榜「🎖 我在正确率榜第1名·80.0%」+空榜提示✓。服务端403重建API铁证：child_id=99999→403无child；child_id=0→返回新child_id。此前 2026-11-26 10:00（**guard 4.1.7/vc216** sha bb2942c4c323cda3b400542ebb6e5579718611f70ddda7ba3df97b9e8a6ac291。合并三件事：①僵尸答题页反复弹首页——QuizActivity.keepOnTop 匿名递归 Handler 每1s moveTaskToFront 且 finish 后无人撤销（task 栈 QuizActivity 栈底+KidsHomeActivity 栈顶→每1s 把首页顶前台），logcat 铁证每秒「答题页重新置顶」。修复：Handler/topRunner/pauseTopRunner 收拢为成员 + stopped 标志 + cancelTopLoops()+onDestroy 撤销；keepOnTop/onPause 加 `quotaLeftMs>0` 配额恢复判定自行 finish；onNewIntent 对 stopped/finishing 实例直接 finish；finishOk/家长放行/dismissIfOpen 置 stopped；新增 static isOpenActive()。②答一道闪退重开——GuardService 弹题三通道（a11y+startActivity+fullScreenIntent）反复顶起 singleTask QuizActivity，onNewIntent 普通 intent 不做处理、onCreate 每次重置 idx/correct/pool→重建即从头答。修复：GuardService.onTick 顶部 `if(QuizActivity.isOpenActive()){noteSkip;return;}` 弹题去重。③**免打扰统一放行（用户 m27481 反复强调「所有免打扰」，之前4.1.5只做了重进家长端免PIN，漏了答题/护眼）**——PinGate.verify 入口加 `if(pausedUntil>now){onOk.run();return;}`，一处覆盖答题「家长免答题」(QuizOverlay:814/1007、QuizActivity:471)、护眼「家长放行」(RestOverlay:324)、姿势遮挡放行(PostureBlockOverlay:128)、进家长端；MainActivity 有 enterIfExempt 前置拦截不会重复弹豁免选择器。④顺带修授权文案重复「已开通·已开通」（CameraGuardActivity.applyLicenseUi）。门禁加2段断言（僵尸页根治+统一放行）→**247/247**；编译 BUILD_EXIT:0；v2 证书 e7f1a97e；APK 46,175,576B。真机 4ABVB25306017805 装216 Success：僵尸页观察25s置顶日志=0/task栈干净✓、09:39:59 QuizActivity 正常 destroy 无置顶；统一放行关键场景受设备省电熄屏+孩子未建档(界面卡在「先取名字挑头像」)+悬浮层交织难稳定复现，代码层编译+门禁已验证。此前 2026-11-25 16:58（**guard 4.1.6/vc215** sha aeb6e97f34bf1d12757f18ce0fc1c181f4721a53408b1cb5802c1fa56529c31e。目标 goal-5ba695d8，用户 m26772「弄」继续跑通华为机摄像头检测授权。真根因推翻此前"token失效"判断：logcat 铁证 `W FeatureGate: startTrial failed` + `java.lang.NetworkOnMainThreadException`，堆栈 FeatureGate.httpPost(:222)→startTrial(:267)→CameraGuardActivity.onStartTrial(:196)——onStartTrial 在**主线程**直接做网络请求被 StrictMode 拦截，永远走 else 提示"开通失败请检查网络"，而服务端账号 xiang_test_001 的 camera_guard 其实早已 enabled（GET /api/v1/feature 显示 reason=trial 剩17小时）、家长端「立即同步配置」也成功（App token 有效）。修复：CameraGuardActivity.onStartTrial 改为 Toast"正在开通…"+ new Thread 后台调 FeatureGate.startTrial + runOnUiThread 回主线程 Toast+refreshLicense（与 MembershipActivity/MainActivity 远程数据试用/CameraGuardService 4处保持一致，那4处本就正确）。门禁 qa_g48.sh 加1条断言（onStartTrial 的 new Thread 在 startTrial(this 之前且有 runOnUiThread）→245/245；v2 证书 e7f1a97e；APK 46,175,576B。华为机 BLK-AL80（4ABVB25306017805/Android12）真机装215/4.1.6 Success、权限重配、原子脚本进家长端→视觉栏→摄像头设置页→点「免费试用7天」验证：无 NetworkOnMainThreadException、状态变「已开通，试用中，还剩6天」、Toast「已开始7天试用」、启用开关可操作、打开开关点保存显示「已保存」✓。此前 2026-11-25 16:20（**guard 4.1.5/vc214** sha 8822bd62a389a96ca1852d9757c1fc64d4c10b88880fea5f1e299c1af656b4c8。目标 goal-ace4c16f，用户 m26484「每一次家长验证后弹免打扰时间 选了之后 在时间范围内 不管干嘛都不弹家长验证 不然得一直输」。根因：豁免时长 pausedUntil 只让"不计时不弹题"，但每次重进家长端仍走 askPin() 要重输 PIN。修复：MainActivity 加 enterIfExempt() 轻量放行——豁免期内（pausedUntil>now）在 enterGate() 冷却期之前 + askPin() 入口两处拦截，直接进家长模式，不弹 PIN、不弹豁免选择器、不 markEntered（避免自设 60s 冷却自我封锁）；到期 pausedUntil<=now 自动恢复 PIN 校验，安全不降级。门禁 qa_g48.sh 加3条断言（豁免放行方法存在/豁免判断在冷却期之前且askPin也拦截/放行不写冷却戳）→244/244；v2 证书 e7f1a97e；APK 46,175,576B。华为机 BLK-AL80（4ABVB25306017805/Android12）真机装214/4.1.5 Success、权限重配、三场景全验证：①豁免期内（残留166分钟）点⚙️直接进家长配置页、不弹PIN✓ ②点「免打扰中（点这里关闭）」清豁免后 force-stop重启+点⚙️→弹PIN页✓（安全不降级）③输入正确PIN(16:18→43)进家长端+弹「家长使用豁免」选择器✓。此前 2026-11-25 15:19（**guard 4.1.4/vc213** sha 357d7c42b753f8693c201c89bcc20ce54bbeecbca442575989607d46447d059d。用户 m26152「摄像头检测太难找，不要套在3级，单独加底部菜单栏「视觉检测」」：家长端底部由 4 栏扩为 **5 栏「今日/设置/账号/设备/视觉」**，新增 TabBar.TAB_VISION=4，MainActivity pageBox/pageScroller 数组 4→5、makePage 循环 4→5，buildUi 新增第 5 栏内容（Ui.header「视觉检测」+说明+当前状态 TextView+「打开视觉检测设置 →」主按钮一步直达 CameraGuardActivity+摄像头诊断日志）。原高级设置里的摄像头入口保留向后兼容。/o 密钥文件 /tmp/newkey.txt 曾丢失已用已知值 6647e2b3…e0ca 重建再签名（防 OTA 验签失败）。门禁 qa_g48.sh 加 3 条视觉栏断言（TAB_VISION 常量/视觉栏内容/一步直达 CameraGuardActivity）+ want 字典加 TAB_VISION + 空页检查加第5栏 → **241/241**；v2 证书 e7f1a97e；APK 46,175,576B。华为机 BLK-AL80（4ABVB25306017805/Android12）真机装 213/4.1.4 Success、权限重配（无障碍/悬浮窗/usage/通知/相机/电池白名单）、PIN 一次输对进家长端、底部 5 栏 OCR 实证含「视觉」、点「视觉」到达视觉检测页、「打开视觉检测设置」一步进 CameraGuardActivity（dumpsys 实证 topResumed=CameraGuardActivity）✓。此前 2026-11-24 15:02（**guard 4.1.3/vc212** sha eb04ca592534d62cbe28a4fbf51867ce1d6a54cf9e1a4cc93fa2887da1c7e332。目标 goal-bd5eb532，用户 m24995 十项反馈，逐项读码定位根因并真修。①家长授权后不弹免打扰：根因 BiometricPrompt 关窗时 Dialog.show() window token 冲突被拒（原350ms+3重试仍不弹）→MainActivity.askExemptDuration 重写为挂 decorView 的 FrameLayout 覆盖层（0xB3000000 底+居中白box+5按钮），彻底绕开 token。②切科目「今日还差」慢：根因切一次调2次 refreshProgress(每次4串行请求=8次)→KidsHomeActivity 加 todayKey/readDailyCache/writeDailyCache 按日期+科目缓存，切科先用缓存秒显 todayLeftNum，rebuildSubjectRow 只调一次 refreshProgress，daily 结果写缓存；真机切语文数字立刻显示稳定。③TTS读圈号：ExplainTts.speak 用 stripStepMark() 正则剥①②③/序号再念。④TTS读不完：ChallengeGameActivity.explainStepDelayMs 按字数算时长（每字240ms+1000ms，clamp 2600-14000）替固定2600ms，播完再翻页。⑤勋章依据错：根因 api_challenge_map 的 cleared=len(rows) 数的是提交次数（没过关也算），孩子反复交卷没过也涨勋章→改为 sum(passed=1) 真过关数；地图解锁进度仍用 total_attempts 保持兼容； badges_of 每枚加 hint。⑥点未解锁勋章无反馈：ChallengeMapActivity render 勋章 cell 加 OnClickListener 弹「怎么解锁：hint」；真机点「十关小将」弹「累计闯过10关」✓。⑦去掉刷新地图按钮：删 softPill「🔄刷新地图」，进页面/onResume 自动刷新。⑧换肤改小图标：skinBtn 改 softPill「🎨古城」40dp 不占整行。⑨地图放前面⑩勋章放最下：render 勋章墙从地图前移到地图 addView 之后、固定控件数4→3；真机 y 坐标实证地图在上、勋章墙 y2184 在最底。⑪点没学过没跳过：根因 showGiveUpDialog 用 AlertDialog.Builder.setItems（答题锁叠加场景列表项不渲染、pick[0]恒-1）→改自定义 LinearLayout+3个 primaryThemed 按钮；doGiveUp runOnUiThread 加 retryPending=false+hideTeachPanel 再 postDelayed advanceAfterAnswer 500L。服务端 self-update bytes353961+set-ota-secret fingerprint 6647e2b3；门禁238/238；v2 证书；APK 46,175,576B；真机装212/4.1.3 权限恢复、⑥⑦⑧⑨⑩+切科目缓存逐项实证。此前 2026-11-24 11:08（**guard 4.1.2/vc211** sha 12fa0f7500ce84ef7e2a13379d94d9cc57578e05d901fcbb3fd7f729ed915221。目标 goal-b8e703c5，用户 m24710 四诉求：①解答还是一步步点→重新设计②地图太简陋→爬树/道路③科目不能选了→修④书写入口可以了→去掉入口。①讲解自动演示：ChallengeGameActivity 删除 explainNextBtn「下一步」，所有步骤一次列出（teachHow 18sp、行距8dp），EXPLAIN_STEP_MS=2600ms 自动逐步高亮（BackgroundColorSpan 0x333F7DD8+加粗+RelativeSizeSpan 1.06x）+TTS 朗读，唯一 explainAutoHandler 定时器、indexOfOccurrence() 定位重复圈号、「🔊 再讲一遍」从头重播；hideTeachPanel/onDestroy/showQuestion 重置区全清定时器防串到下一题。真机实证：数学排队题故意答错→面板「📖这道题怎么做」+①②③④全部一次列出+「🔊再讲一遍」+无「下一步」按钮（HAS_NEXT_STEP_BTN=False/HAS_REPLAY_BTN=True）。②地图爬树/道路：GameMapView.java Canvas 重写——天空渐变+山丘+☁️+☀️、蜿蜒爬藤路三层（藤蔓光晕+泥土石板渐变+白色虚线踏板 DashPathEffect）、沿路法线藤蔓叶+前进箭头、每关两侧装饰树+灌木、章节圆形路牌+小旗、关卡四态（已过⭐N/当前呼吸光晕▶/未解锁🔒/Boss🏰👑）、reduceMotion+onDetachedFromWindow 清理；仅改 GameMapView.java、ChallengeMapActivity 零改动；真机加载无崩溃、点关卡进答题成功。③科目可选：根因 boundToTeacher=true（测试账户绑「测试班级A」）时科目卡被 Toast 拦截+alpha0.55 置灰；改成始终可自选（老师关卡是额外布置、下方单独进），sh 标题固定「选择科目」、去掉拦截与置灰；真机点「语文」content-desc 变「语文，已选中」。④书写入口删除：删首页「✍️书写测试」按钮整块，真机 dump「书写测试」计数 0。额外关键 Bug 修复：ChallengeMapActivity 是唯一没注册 ChallengeGate 的闯关页→地图页弹答题锁打断孩子；onResume 加 ChallengeGate.onEnter()、onPause 加 onExit()；真机实证地图页「答题锁弹窗? False」。用户另一问「GitHub 资源是否借鉴」→如实说明只借理念自己实现（TTS/同kp换题/三分/游戏地图），cn-math-taxonomy 因 CC BY-NC 禁商用只借思路、DeepTutor 三层记忆暂缓、「过关才放行」因与「不卡死孩子」冲突被否决。服务端未改（本次纯客户端）；版本 4.1.1/vc210→4.1.2/vc211、门禁 238/238、v2 证书、APK 46MB。此前 2026-11-24 10:11（**guard 4.1.1/vc210** sha a2ecff13301678a62f06c9b8c2557f1def4723d75e1d95be39fb3222c014b42d。目标 goal-12b68bb3，用户连续反馈"之前提的问题都没解决"→逐项复盘真修+真机实证，不再空口声称。①手写体验：HandwritingView 删停笔900ms自动识别，onTouchEvent 加 requestDisallowInterceptTouchEvent 修滑动冲突（写字不再跟滑），onMeasure 强制正方形米字格；ChallengeGameActivity 书写页重排——画板固定 Ui.dp(230) 正方形居中（原来 MATCH_PARENT 宽+onMeasure 正方形→975px 把按钮挤出屏幕），题干26→20sp，三按钮「确定上字/删一字/重写」等高权重对齐，配色从红棕 CTA_TOP 改温和绿 CANDY_TEAL。真机 UI dump 实证：三按钮 y2044-2207 齐平、全部在 2670 屏幕内。②BUG1 教学面板"闪一下"——根因 postAutoNext/nextBtn/doGiveUp 各 new Handler 独立队列，旧回调到点偷偷 advanceAfterAnswer→hideTeachPanel；修：统一 autoNextHandler + advanceAfterAnswer 加 `if(retryPending) return` + freshDeal 清队列；教学面板改独立模态 AlertDialog（setCancelable false、ThemeKit.apply）；真机故意答错后等3秒弹窗仍在=确认修复。③BUG2 换题不是同知识点——服务端 next_same_kp 候选查询渐进回退 精确(kp+subject+grade)→同学科跨年级→跨科目，无备用回404+no_kp_backup；E2E 实证排队题换出同kp新题 same_kp=true。④BUG3 答错却汇总全对刷分——根因 next_same_kp 原地替换 qids 致原错题从 submit 判分消失；修：submit 查 challenge_answer_details 的 q_index 得 retro_bad，`correct=total-len(retro_bad|final_wrong)`（订正不算首次对），响应加 first_correct/corrected/final_correct，客户端结果页显示"其中N题订正"；E2E 实证 correct9/first_correct9/corrected1/final_correct10。⑤结果页按钮挤出屏幕→错题讲解包 ScrollView 限高132dp，按钮固定底部并排。⑥免打扰弹窗没弹→BiometricPrompt 关闭动画抢 Window token，askExemptDuration 的 show 延迟350ms+isFinishing守卫+失败重试3次（编译过，真机待PIN）。⑦音乐误触发→showResult 开头 audio.stop()。⑧专门书写测试关：服务端 api_challenge_start 支持 only_write（只出 write_cn/write_en、本年级不足跨年级补全、不写 daily_practice/不加加练池、跳过记忆曲线），实测语文10题全默写/英语10题全拼写/数学400；孩子端首页加「✍️ 书写测试（默写/拼写）」入口选科进，真机实证入口+大格975×975。⑨游戏风格地图：新建 GameMapView.java Canvas 自绘蜿蜒关卡地图（emoji节点/贝塞尔连线/四态关卡/呼吸动画+reduceMotion守卫），ChallengeMapActivity.render 改用它，保留勋章墙/皮肤/去重阈值，真机加载无崩溃。⑩富媒体SVG讲解：服务端内联 diagram_for(q)（排队107/周长面积184/比多少104/平均分70，全库465题有图），start/next_same_kp 的 out_q 加 diagram 字段，网页版讲解上方注入SVG，客户端教学弹窗加 WebView 显示；self-update 单文件部署（无外部依赖），start 实测10题3题带图；网页版 ego 实测排队题「前面1人共7人」SVG 标注「我/1+1=第2名」参数正确。服务端最终 bytes353027 self-update+set-ota-secret(fingerprint6647e2b3)部署、题库count4346 sig正常。版本3.9.33/vc208→4.1.1/vc210、门禁238/238、v2证书、APK46,175,576B，真机装4.1.1无崩溃。老师任务闪现：rebuildSubjectRow 改只重画科目卡行 fillSubjectRow()+refreshProgress()，不再 buildUi()+refreshPractices() 重建整页（编码未真机专测）。待补：免打扰弹窗+音乐真机（测试账户配额耗尽/PIN未知）；地图Canvas视觉未读图（模型不支持图）。此前 2026-11-24 03:58（**guard 3.9.33/vc208 + 各端网页版 4.0.8**：三工程收口。①真机验证 3.9.32 答题锁/闯关/分步讲解/TTS/我不会全通。②主题自适应 3.9.33——新建 ThemeKit（MODE_AUTO 夜间 19:30–06:30 / DAY / NIGHT，夜间弹窗底 #14203A），res/values+values-night 双 styles 用 `android:alertDialogTheme` 一次覆盖全工程 33 处 AlertDialog，Manifest 两处硬编码 `Theme.Material.Light.*` 改 `@style/AppTheme(F)`；关键坑：`apply()` 必须放 `setOnShowListener` 里（show 前内容视图未挂载，只压外框）→ 夜间弹窗很亮像素 23.6%→1.1%；家长端「界面主题」三档。顺带修真 bug：`renderDevices()` 电视卡循环里藏着赞时长/星级/重练/禁改设置/闯关音乐/讲解朗读/时段控制/主题 → 0 台电视的家长全看不到，抽成 `addSettingsSection()` 无条件调用。③平板/横竖屏——`KidsUi.adaptiveFrame`（≥600dp 限宽 640dp 居中）接入 5 个 Activity，Manifest 6 处 `portrait`→`unspecified`，`allow_landscape=true`；修勋章墙重复（`ChallengeMapActivity.render()` 固定控件实际 4 个但阈值写的 5）；修横屏 overlay 铺不满（`layoutInDisplayCutoutMode=SHORT_EDGES`）+ 顶状态栏（`statusBarHeight()` 内边距，注意 RestOverlay 变量名是 `wlp`）。④各端网页版 4.0.8——新增 `_api_account2()`（先 header 后 Cookie，App/网页共用一套 API）、`GET /quiz` 闯关网页版（孩子/科目 chips、答题、答错分步讲解+「知道了，再练一道」调 next_same_kp 原地换题、交卷出分）、`GET /report` 学情页（掌握三分 KPI+按科目清单+最近错题+排行榜）、`GET /install` 安装教程（下载按钮按 `get_app_release()` 真实版本拼 URL，避免写死 latest 404）；首页导航卡三入口。字段对齐踩坑：learning-status 是 `groups[].weak/unsteady/mastered` 数组、`total.mastered`；mistakes 是 `stem/chosen/correct`；leaderboard 必须传 `grade`+`subject` 且返回 `items[].value`。浏览器实测三页+端到端 start→answer→submit 全通；门禁 238/238。
> 此前 2026-11-23 20:51（**分步讲解 + 闯关皮肤/新题型 guard 3.9.31/vc206** sha 7d98dea7ed1f71569eb644afe1849b2c9915b5651a4f0949328996d274522ceb。目标 goal-2a2a0ff3，用户发两篇微信文章要求参考完善：①分步讲解——参考 Papermorph「讲到哪步亮哪步」，用 60 批 subagent 为全库 4196 题 AI 重生成 ①①②③ 圈号分步讲解，新增服务端 POST /admin/questions/update-expl（批量更新 explanation，单次≤2000），客户端 ChallengeGameActivity 分步面板（setupExplainSteps 按 \n 拆行、下一步 i/n 按钮、单行老数据自动兼容）；batch_037 圈号写一行已 re.sub 修复。导入线上：分步讲解 4196/4196、version 1795185203。②闯关皮肤——复用 ChapterTheme 加 effectiveIndex 用户选定覆盖层（5 套森林/星际/海洋/古城/霓虹），GuardState K_CHALLENGE_SKIN 默认 -1 跟随章节，ChallengeMapActivity 加「🎨 皮肤：X（点此切换）」按钮循环切换+recreate，ChallengeGameActivity 8 处按钮换 KidsUi.primaryThemed；真机验证按钮显示+切换「跟随章节→森林」成功。③判断题 90 道（数学45/语文25/英语20，对47/错43）已导入；④朗读背诵任务题 60 道（语文40/英语20，复用 2 选项 choice「还没背好/✅背好了家长已确认」）已导入；线上现 4346 题、分步讲解 4346、朗读60、判断90、version 1795185205、签名 newkey MATCH；门禁 206/206；v2 证书 e7f1a97e；真机装 206/3.9.31 无崩溃。此前 2026-11-23 19:45（**5问题修复 guard 3.9.30/vc205** sha 12d49966fe448d906aaa42119f14017edbe2fb5ae5f62e97eeeb893c0d2624ec：①家长免打扰按用户选择保持每次验证自己选时长（不改）②答题完成功答后调 backToPreviousApp 返回原应用（QuizActivity.finishOk/QuizOverlay.finishOk 修复）③全产品改名「知守」：手机 知守/知守儿童端/知守家长端、电视 知守电视端、运维 知守运维端、服务端 Web/隐私文案，LanScanner 检测关键字同步改为 contains("知守")，applicationId/包名不变、64文件145行文案 ④闯关音乐：ChallengeAudio 加 stop()、resume 删误起播、showQuestion 首题才起播、onPause/onStop 即停，修复误触发+切App不停 ⑤答错停留解答页点「知道了，再练一道」才换同知识点新题：服务端 POST /api/v1/challenge/next_same_kp（换题前写错题明细防漏记、同kp排除会话已出题、优先q_mastery到期题），客户端 teachKnowBtn+onKnowAndRetry；E2E 测试换题成功（app0642→app0656 同知识点不同题）。服务端 self-update 部署+set-ota-secret 恢复，题库 count4196 sig newkey match；门禁 206/206；v2 证书 e7f1a97e；真机装 205/3.9.30 无崩溃、PIN页显示「知守儿童端」。）
> 更新时间：2026-11-23 16:51（**老师出题 skill 已提交 WorkBuddy 官方市场审核**：2026-11-23 用户本人登录 open.workbuddy.cn（微信扫码/个人实名认证，主体「岳存欣·个人·超管」），上传 skills/tvlock-teacher-quiz.zip 并提交，页面显示「已提交审核，预计 7 个工作日内出结果」，URL open.workbuddy.cn/skill/publish?action=create&step=3。发布材料：SKILL.md frontmatter 补齐开放平台 8 必填字段（display_name/display_name_en/description_zh/description_en/version=1.0.0/author=答题锁/知守/examples_zh/en）+ zip（5748B，包内第一层 tvlock-teacher-quiz/SKILL.md）；手册 docs/老师出题skill安装使用手册.md 第九节记录完整发布流程；git commit f4d0898。此前走错 ClawHub（国际站，三次登录超时）已放弃，正确渠道=WorkBuddy 国内开放平台。审核通过后全国老师在 WorkBuddy 客户端「专家·技能·连接器→技能→技能市场」搜「答题锁」即可安装。此前 2026-11-22 09:33（**排队题解析修正 + 多样化补题 4.0.3**：纯服务端数据修复，客户端无需重装、下次自动同步题库。用户 m18643「排队应该有问后面有几人的，都问他排第几也太简单了」。三个发现：①线上 107 道排队题全是单一「问排第几」（调研确认），太简单；②上轮 4.0.1 只改了答案下标、没改解析，104 道解析仍写着「前面8人，第8+1=2个」这种算式矛盾（孩子答对看讲解反而困惑）——服务端 _migrate() 加幂等 fix_queue_expl（新 meta 标记，独立定义 qpat 防老库作用域 bug），self-update bytes289525 + 必做 set-ota-secret，线上复验排队题 107/107 答案+解析全对；③派 agent-44 按教材生成 40 道多样化排队题（5 种问法各 8 道：排第几/后面几人/一共几人/前面几人/两人之间几人，年级 16/12/12、answer 0/1/2/3 各 10、order 落正常章节 1-8），POST /admin/questions/import 导入 inserted=40、total 4196，按序号公式复验 40/40 正确、签名 newkey match=True。门禁 qa_g48.sh 加 fix_queue_expl 断言→206/206。此前 2026-11-22 09:15（**4.0.2 四大问题修复**：guard 3.9.29/vc204 sha ca0f548ed8d2d47b6386a3db4997f66f2859875a0e7d69a963d8b56e77cc2040。目标 goal-6b9cbe0d：①排队题全库修正 ②题目级记忆 ③题量评估 ④权限自检引导。①排队题：线上 4156 题中「前面X人共Y人排第几」107 道、104 道答案错（错填成"总数−前面"，正确应"前面+1"），_migrate() 加幂等 fix_queue_answer（meta 标记+正则提人数），self-update 部署后线上复验 107/107 正确。②题目级记忆：新表 q_mastery（child_id,qid,right_cnt,wrong_cnt,due_at）+ 常量 Q_RIGHT_GAP_DAYS=10/Q_WRONG_GAP_DAYS=3 + _bump_qmastery()，答对10天不重复、答错3天后再练直到答对；api_challenge_start 选题过滤 due_at>now 的题、老师关卡不过滤；单测 wrong→3天/right→10天全过。③题量评估：每科10题/天×10天=100题标准，线上 4156 题最少年级 146>100 全够，"题不够"是旧无题目级记忆导致重复，已解决。④权限自检引导：MainActivity 新增 promptMissingPermissions()（遍历 SelfCheck.run 缺失项→Dialog「去开启｜名称」跳转），perm_nudge_vc 每版本一次 + 30s 节流，onParentAuthSuccess 后 postDelayed 3500ms 调用。服务端 self-update bytes287821 + 必做 set-ota-secret；门禁 qa_g48.sh 新增7条断言→205/205；v2 签名 e7f1a97e、APK 46,158,076B；真机 737515e1 装 204/3.9.29 无崩溃。此前 2026-11-22 00:05（**逐字手写板**：guard 3.9.28/vc203 sha 513b64b1329beb0ba5f6efa3410fbb00c082d1b448dcf957d6481dd8c35e9ef1。用户 m15694 反馈"一行诗挤在小框里手写不合适，要像输入法手写板那样逐字写"，决策 m15698：写一个字→停笔自动识别上屏→清空画板写下个字→可删一字纠错→提交，不用系统输入法（拼音打字泄题）、不显示字数。HandwritingView 加 OnStrokeEndListener（停笔 900ms 自动触发识别，clear() 取消待触发回调）；ChallengeGameActivity 写题 UI 重写为「上屏文字区 30sp + 180dp 画板 + 删一字/重写本字 + 提交答案按钮」，recognizeOneChar() 走 Digital Ink 识别取首字 append 到 StringBuilder，提交时整段交 judgeWriteAnswer 判分。门禁 198/198、v2 签名 e7f1a97e、APK 46,158,076B。真机 737515e1 装包成功、登录新账号 xiang_test_001、老师关卡 106 按钮可见，但受测试账户答题锁配额耗尽反复弹 + 关卡按钮异步竞态干扰，未能稳定点进写题页实测；逐字手写逻辑编译通过、代码链路完整（字段→上屏→删字→停笔识别→提交判分全接通），待测试账户配额恢复后补真机实测。OTA 已发布成功：url https://erazer-msfv41qq.tail77240e.ts.net/dl/TVLockGuard-3.9.28.apk，latest?channel=guard 返回 203/3.9.28 sha 与本地一致（夜间 tailscale 链路拥塞，46MB 大包前 5 次 curl 超时，第 6 次重试成功）。此前 2026-11-21 22:10（**家长端错题入口补齐**：guard 3.9.27/vc202 sha 350469b0edd63e7663504036784750c4be10872c30215a466c0b6dce7abc28f0。目标 goal-e63c4682 硬要求"孩子端闯关页和家长端家长模式都要能看错题"，3.9.26 只做了孩子端；3.9.27 在 MainActivity 首栏"详细状态"下加「📕 查看孩子错题本」按钮→showParentMistakes()（复用 ConfigSync.challengeGet(this,"/api/v1/mistakes?limit=200")，账号 token 自动查本账号所有孩子错题），孩子端零改动。门禁 198/198、v2 签名 e7f1a97e、APK 46,158,076B。真机 737515e1 装包验证：PIN 验证→豁免弹窗 5 项→首栏显示「📕 查看孩子错题本」@(600,1550)，点击弹出「孩子错题本（共 53 道）」含题干/你答/正确/知识点完整。此前 21:58 **答错重做 + 错题本**：guard 3.9.26/vc201 sha 4a52379744f06ea082d28e7f27729415672e56812a1536560f897c5e55335d32。用户 m17228「错了的题固定解答页3秒 然后再让孩子回答一次 对了才能下一题 统计页要有孩子的错题记录」，决策：选择题+书写题都要重做、重做时收起答案防照抄、最多3次仍错放行并记错题本、孩子端+家长端都能看错题。服务端加 `/admin/rename`（m17163 改名→账号 e2e_test_001→xiang_test_001 昵称→Xiang，child_count=3）+ `/api/v1/mistakes`（X-Account-Token，查本账号孩子 challenge_answer_details WHERE is_correct=0）；客户端 ChallengeGameActivity 加 scheduleRetry()（解答页固定3秒后收答案重排选项/清画板重做，答对才 next、最多3次）、结果页加「📕 我的错题本」按钮→showMistakes() 拉 /api/v1/mistakes。门禁 198/198、v2 签名、APK 46,158,076B。真机 737515e1 验证：故意答错第1题→教学面板（护心x3→x2+正确答案+解析）→3秒后自动重做（面板收起、选项重排「树桩」pos0→pos3、提示"再想一想，重来一次这道题"）→答对进第2题护心x2保留，闭环通过；结果页错题本按钮因测试账户答题锁配额耗尽 overlay 覆盖未能实测，但接口已验证 count=5、代码编译通过。此前 17:51 **孩子端 4 项 UI 修复**：guard 3.9.25/vc200 sha b124079a…，用户反馈「家长豁免没时间选项」类问题再排查 + 设置按钮挡卡片角 + 底部按钮看不懂 + 档案挤成一团。①排查同类弹窗：`showPauseMenu()`（MainActivity.java:2702）原用 `AlertDialog.Builder.setItems`，与 3.9.24 豁免弹窗同因——答题锁叠加时列表项不渲染，改成自定义 LinearLayout+Ui.primary 按钮列表（免打扰 30分/1时/3时/今天剩余）；ExemptPicker/GamePicker 用 setMultiChoiceItems 但仅在家长配置页、非叠加场景，风险低未动。②家长入口从悬浮右上角 ⚙️ 移到登录状态条内右侧 36dp 圆形 ⚙️（addLoginStrip，不再挡英雄卡圆角），删掉 buildParentFab()/parentFab 死代码。③底部「🏫 我的老师」改「🏫 班级」，绑定后显示班级号（teacherName=code_title，如「测试班级A」）。④档案弹窗重排：头像 16 个从一行改 4×4 网格（每个 206×182px）、年级 6 个从一行改 2×3 网格、加「① 挑个头像」「② 选择年级」分区标题+ScrollView，保存逻辑改遍历 gradeViews[] 数组适配新结构。门禁 198/198、编译 OK、v2 签名 e7f1a97e，真机 737515e1 装包验证：⚙️ 在登录条、班级按钮显示「测试班级A」、档案 4×4+2×3 网格间距充足、保存切换年级不崩。OTA 发布中。此前 16:58 **家长豁免时长弹窗修复**（：guard 3.9.24/vc199 sha 9792978e…，用户反馈验证通过后没看到豁免时长选项——真机复现 AlertDialog.setItems() 在答题锁叠加场景下只渲染标题+说明、列表项缺失；askExemptDuration() 改用自定义 LinearLayout+Ui.primary 按钮列表（5 项文字/高度/点击全自控），真机验证 5 项全显示、点"30 分钟"弹窗关闭进家长面板生效。门禁 198/198、编译 OK、v2 签名。此前 16:06 **家长入口移到右上角 ⚙️**：guard 3.9.23/vc198 sha 5b1112fe…，孩子首页底部"🔒 家长"移除，右上角加圆形 ⚙️ 悬浮按钮（buildParentFab() 挂 frame TOP|END，游戏/工具两模式共用，buildUi 开头统一挂防叠加），底部游戏模式只留 档案/老师/排行榜 3 项、工具模式只留 闯关/排行 2 项。门禁 198/198，真机验证 ⚙️@[992,179][1161,348] 点击进家长验证页成功，测试机未录人脸回退 PIN。此前 15:45 **家长端交互优化 7 项**（goal goal-64ac504d）：guard 3.9.22/vc197 sha c0900f6d…，①底栏四栏改「今日📊/设置🛠/账号👤/设备📺」+图标/字号加大 ②高级设置改明显 Button ③免打扰迁入今日栏 ④检查更新无更新也 toast 提示 ⑤OTA 下载加可见 ProgressDialog 进度+下载完成点安装 ⑥家长模式首栏返回改回闯关页 KidsHomeActivity ⑦家长验证优先系统人脸/指纹(BiometricPrompt 零依赖, BIOMETRIC_WEAK)，未录入/失败回退动态 PIN，通过后自选豁免时长(复用 pauseFor)。门禁 198/198，编译 BUILD_EXIT:0，签名 v2 e7f1a97e，真机装包成功；人脸因测试机未录入生物特征正确回退 PIN，豁免弹窗受测试账户答题锁反复弹出干扰未稳定抓图。此前 3.9.21/vc196 家长端正文色复用 KidsUi.MUTED 提对比度，3.9.20 密度折叠，3.9.19 导航重构。）
> 用途：本会话多次因模型路由切换中断，此文件保证任何模型读完即可接着做。

## 最新、家长端交互优化 7 项（goal goal-64ac504d，guard 3.9.22/vc197）
用户需求原文（m16368）：底栏单字表意不清 / 高级设置不像能点的 / 免打扰放概览 / 检查更新要有提示 / 下载进度条+点安装 / 返回应回闯关页 / 家长验证改人脸识别+识别家长不计时。逐项：
1. **栏名直白**（TabBar.java:38/40）：LABELS `概览/管控/我的/设备`→`今日/设置/账号/设备`，ICONS `▤⚙▣⚕`→`📊🛠👤📺`，icon 17→20sp、label 11→13sp
2. **高级设置按钮化**（MainActivity.java:819+）：advToggle 由 TextView 改 `Ui.primary(...)` 实心按钮，文案「⚙ 展开高级设置（游戏管控·摄像头检测）▾」，点击切展开/收起
3. **免打扰迁入今日栏**（MainActivity.java:773）：`page = TAB_CONFIG`→`TAB_DATA`
4. **检查更新提示**（Updater.java:76）：无更新分支 `if(!silent) toast("已是最新版本(vc)，无需更新")`
5. **下载进度+点安装**（Updater.java）：新增 ProgressDialog 水平进度条字段+show/update/dismiss 三方法，download() 起进度、notifyProgress 统一刷新、完成弹 AlertDialog「点立即安装」→install()
6. **返回回闯关页**（MainActivity.java:1124 onBackPressed 场景C）：`moveTaskToBack(true)`→`startActivity(Intent(this,KidsHomeActivity.class)); finish()`
7. **人脸/指纹验证**（新增 ParentBiometric.java）：系统 BiometricPrompt（android.hardware.biometrics，Android 9+ 零依赖，BIOMETRIC_WEAK，不用 DEVICE_CREDENTIAL 顶替），可用时 askPin() 先刷脸/指纹、成功→onParentAuthSuccess()+askExemptDuration()；未录入/取消/失败→startPinFlow() 回退原动态 PIN；通过后弹「家长使用豁免」选不豁免/30分/1时/3时/今天剩余，复用 GuardState.pauseFor() 到期恢复。**安全边界**：系统生物识别区分不了本人/孩子，孩子脸若录进手机也能刷脸进家长模式——已如实告知用户，用户坚持
- 门禁同步（qa_g48.sh:142-145 want 免打扰 TAB_CONFIG→TAB_DATA、:154 LABELS 新串、:165 返回断言改 KidsHomeActivity）；门禁 198/198，签名构建 BUILD_EXIT:0，v2 证书 e7f1a97e，APK 46,158,076B sha256 c0900f6d4e5acb3578ee3bdcdd747426c0ddebcef6c1ca679339fbf3be14c379
- 真机装包 197/3.9.22 成功、KidsHomeActivity 四栏正常；人脸因测试机 dumpsys biometric 未见录入→正确回退 PIN（UI 显示"输入口令"），豁免弹窗受测试账户答题锁(今日配额耗尽反复弹)干扰未稳定抓图——非代码 bug

## 零之前、书写题大工程（进行中，goal goal-888c810e… round5/30）
- 目标：语文默写（手写识别，避免拼音打字泄题）+ 英语拼写（打字输入），分科施策；按教材新出书写题；改造服务端/手机端/电视端；测试发布
- **服务端已部署**（remote_server.py，功能探测无版本号变更，仍 "tvlock-remote/3.9.0"）：
  - questions 表加 `answer_text TEXT`（书写题文本答案）；challenge_sessions 加 `answer_texts/qtypes`；_migrate() ALTER 兼容旧库
  - 新增 `WRITE_TYPES=("write_cn","write_en")`/`normalize_answer_text()`（NFKC 全角转半角+去空白标点+casefold）/`grade_write()`（中文逐字精确，仅 ASCII 字母用 difflib ratio>=0.86 容错 OCR）
  - import/upsert/seed/list 全支持书写题（options 可为 []、answer 占位 0、answer_text 必填）；quiz_payload 带 answer_text（新字段改 HMAC，需三端同步）
  - challenge start/answer/submit 全走新分支：start 按 qtype 下发 qtype 标记+answer_texts/qtypes 存会话；answer 书写题比对文本、答错回 `right_text`；submit 用统一 `grade_one()` 计分；**capability 门控**：老客户端不传 `supports_write` → 只拿选择题（防 options=[] 卡死）
  - **坑**：`/admin/self-update` 重启丢 ota_secret.key → sig 回全零密钥；每次部署后必须 `POST /admin/set-ota-secret` body {"secret":"$(cat /tmp/newkey.txt)"}
  - APK 体积限制 30MB→60MB（ML Kit 模型涨 14MB，guard APK 37.9MB）；Handler.timeout 120→300s
- **题库 4150 题**（原 3990 + 160 书写题：write_cn 90 / write_en 70）：/tmp/writing_all.json（默CN001-090 一二三年级古诗默写、拼EN001-070 三四年级 PEP 单词拼写），答案全部 grep 命中教材；`/api/v1/questions` sig=newkey match=True
- **手机端 guard 3.9.13 / vc188**（sha256 7bb9a700…，已 OTA 发布，latest 返回 188；note：3.9.11/3.9.12 曾误用旧证书 dc77e470 致 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，3.9.13 已用 v2 证书 e7f1a97e 重签修复；手机 USB 真机已装 3.9.13 闯关链正常）：
  - build.gradle 加 ML Kit `text-recognition-chinese:16.0.1`（bundled 离线，模型内嵌 AAR 无需 GMS）；Kotlin stdlib force 1.8.22 解 MediaPipe 冲突
  - 新增 `HandwritingView.java`（自绘画板 onTouchEvent 收 Path、toBitmap 白底导出）、`HandwritingOcr.java`（ChineseTextRecognizerOptions 离线 OCR）
  - `ChallengeGameActivity` 书写题改造：`renderWriteQuestion()`（write_en 打字框 no-suggestions / write_cn 画板+识别提交）、`judgeWriteAnswer()`（POST answer 带文本、读 correct+right_text、错→教学面板+重练）、`showWriteTeachPanel()`；start 传 `supports_write:true`；submit answers 带 answer 文本
  - 门禁 198/198
- **电视端天然降级**：`Questions.java:65-67 valid()` 要求 options>=2 && 0<=answer<size，写题 options=[] 被静默丢弃，无需改代码；QuestionSync toNative TreeMap 全字段排序含 answer_text，验签能过
- **测试**：`server/e2e_writing_test.py` 本地临时库真实 HTTP E2E **13/13 全过**（能力门控/选题/写题不带选项/答对/答错 right_text/submit）；grade_write 9/9 单测过
- **round2 静态审查修复（commit e48fc3a，未上线，同 3.9.13/vc188 版本号不触发更新）**：①`renderWriteQuestion` OCR 异步期间提交/重写按钮没禁用→连点重复 OCR+重复 POST，已改为识别期间禁用三个控件、识别为空时恢复；②`judgeWriteAnswer` 答错直接显示正确答案+重练同题→孩子照抄，默写失效，已删书写题重练改直接 `postAutoNext()`（答案仍作事后反馈）
- **round4 老师指派支持写题（commit fd8fe57，未部署）**：`api_ai_confirm`（/admin/ai/confirm，老师建关卡）原只收 options>=2 选择题、写题被跳过→老师无法布置默写/拼写。已参照 import_questions 改造：写题允许 options=[]、answer_text 必填、answer 下标固定 0、qid 哈希计入 answer_text；新增 `server/test_assign_write.py` 本地 HTTP 测试 **19/19 全过**（布置写题关卡→入库→指派→孩子带 practice_id+supports_write start 拿到写题→交文本判对/错/right_text/英文拒收 reed）
- **round5 真机确定性验证通过（guard 3.9.14 / vc189，本地已装手机、代码已提交，**OTA 未发**）**：
  - 打包 round2(e48fc3a)+round4(fd8fe57) 两批修复，升 3.9.13/vc188→3.9.14/vc189，v2 证书 e7f1a97e 重签 sha256 4b338014…，装手机 737515e1 Success
  - **老师关卡 child_id 修复**：手机本地 kid_child_id 是失效旧值→challenge/start 403→闯关页秒退（dumpsys 见 ChallengeGameActivity EXITING）。服务端 `api_practices_mine` SELECT 增 `t.child_id` 并在响应加该字段；客户端 `KidsHomeActivity.enterPractice()` 用指派记录权威 child_id（practices/mine 只返回本账号的孩子），不再用本地失效值
  - **英文拼写关卡 practice 107**（blue/red）真机验证：打字框输入→提交→判对→自动进下一题→结算"答对 2/2"；**坑**：软键盘会遮挡提交按钮，必须先 `input keyevent 4` 收键盘再点 (600,1255)
  - **中文默写关卡 practice 106** 真机验证：画板+「识别并提交」UI 正常；乱画时 ML Kit 从 APK 内离线加载 Hani_ctc/Latn_ctc 模型成功（logcat 实证），认不出走"重写"降级（预期）
  - **服务端 passed 门槛 bug**：`passed = correct >= max(3,total-1)` 在 total=2 时要求答对 3 题，全对也显示"差一点"。改为 `total>0 and (correct==total or correct>=max(3,total-1))`（纯增量，其他口径不变），已 self-update 部署（bytes 276032）；在线复验 practice 107 提交 2/2 → passed=True stars=3
  - 题库现 **4156 题**（老师建关卡插入 6 道），sig=newkey match=True；**复算签名坑**：必须用 `hmac.new(bytes.fromhex(keyhex), canon, sha256)`，用 `key.encode()` 会误判不匹配
- **guard 3.9.14 发布完成（round5 收尾）**：commit 8e63237 已 push（d3a0468..8e63237），OTA 已发 sha256 b4de9bfec3e04b731fd255c4f39dce4c65eb4fd7a78fd458bc0a8ea09b138a05（与本地一致），服务端 latest?channel=guard 返回 189/3.9.14 ✓；git 工作区干净
- **中文真实笔迹 OCR 验证（关键证据，指向 A/B 决策）**：真机在画板用 adb 模拟笔画写「三」「大」，logcat 实证 `OCR process succeeded via visionkit pipeline`（OCR 确实跑了），但 UI 无判分反馈、无教学面板、护心不变 → 说明 OCR 返回的识别文本为空，走了「没认出→重写」降级分支。这提示 **bundled OCR（text-recognition-chinese，本质是印刷体文档 OCR）对触屏手写单字识别率很差**（也可能是 adb swipe 笔画质量偏低，非绝对结论）。这是 docs/65 里 A/B 决策的实测依据：若确认手写识别率不够，应走 B（ML Kit Digital Ink 联机笔迹识别，Gboard 同源，专为手写设计，+20MB 按需下载模型）
- **用户已拍板 B（升级 Digital Ink）**（原待做 A/B 已决）：
- **round6 Digital Ink 联机笔迹识别（guard 3.9.15→3.9.16 / vc190→vc191）**：
  - 核心：孩子触屏写字是联机笔迹（stroke 时序/笔顺），bundled text-recognition-chinese 是脱机印刷体 OCR，错配→手写识别率差（round5 实测写「三/大」返回空）。Digital Ink 直接吃 Ink（点坐标+时间戳），Gboard 同源，专为手写设计
  - 依赖 `com.google.mlkit:digital-ink-recognition:19.0.0`（Google Maven）；language tag `zh-Hani-CN`（简化字，官方 base-models 表）
  - `HandwritingView.java`：与 Path 并行收集 `Ink.Builder`/`Ink.Stroke.Builder`，onTouchEvent DOWN/MOVE/UP 加点，新增 `getInk()`/`hasDigitalInk()`，clear() 重置
  - `HandwritingOcr.java` 重写：`recognizeInk(Ink,Bitmap,Callback)` 主路径→RemoteModelManager.isModelDownloaded→已下载直接识别/未下载下载(~20MB)后识别；Digital Ink 空结果或任何失败→降级 bundled `recognize(Bitmap)`；Callback 加 default `onStatus()` 回传"下载模型"进度；诊断日志 `DI model...`/`DI recognize result chars=N`（不记录书写内容）
  - `ChallengeGameActivity` write_cn 提交改调 `recognizeInk(ink,bmp,cb)`，OCR 期间禁用提交/重写/画板防连点
  - 构建坑：Digital Ink 包名是 `com.google.mlkit.vision.digitalink.recognition.*`（多 `.recognition`）；匿名 Callback 内 `this` 非 Context 要写 `ChallengeGameActivity.this`
  - **真机验证**：写题页打开正常（默写：独在异乡为异客…+画板+重写+识别并提交）、Digital Ink 类库加载正常（`DIRecoRegistrar: DigitalInkRecognitionRegistrar.getComponents()`）、画三横点识别后护心 x3→x2 且进第2题（识别返回文本触发判分，与 round5 bundled"认不出停留原地"不同）；设备可连 storage.googleapis.com（curl HTTPS 400=连通）、GMS 26.30.32 存在→模型下载网络可行。**受测试账户答题锁反复弹出干扰，未能抓到 `DI model...` 决定性日志确认是 Digital Ink 而非降级 OCR，但类库加载+判分链路已证**
  - guard 3.9.16/vc191：v2 证书 e7f1a97e，45.9MB，sha256 `7bc06a423c92555b87615f87cfa7d4baa7ccdc69d5e5a52885573d2eb193af7d`，门禁 198/198，OTA 发布中
- **guard 3.9.16 / vc191 OTA 已完成**：sha256 `7bc06a423c92555b87615f87cfa7d4baa7ccdc69d5e5a52885573d2eb193af7d`，url /dl/TVLockGuard-3.9.16.apk；latest?channel=guard 返回 191/3.9.16 ✓；commit 740be7b 已 push
- **书写题大工程目标已完成**（goal goal-888c810e revision=2 phase=complete）：语文默写 Digital Ink + 英语拼写打字 + 160 题 + 服务端判分 + 手机端 UI + 电视降级 + E2E 13/13 + assign 19/19 + 门禁 198/198
- **闯关计时 bug 修复（guard 3.9.17 / vc192，本轮新任务，用户 m15307/m15358 确认）**：
  - 症状：孩子在**闯关答题页**（ChallengeGameActivity，含书写题）里，答题锁仍弹出、观看时长仍计时 —— 违反 docs/61 原约定（闯关时只停观看时长+不弹题，休息护眼照常）
  - 根因：`ChallengeGate` 引用计数覆盖不了 A.onPause→B.onResume 的 **count 归零空窗**（首页→答题页切换、软键盘重建均会触发），GuardService tick 每 5s 一次，落在空窗就误判"不在闯关"
  - 修复：`ChallengeGate` 加 `lastExitAt` + `EXIT_GRACE_MS=3000` 退出宽限期——count 归零后 3s 内仍视为闯关态；`onEnter()` 撤销宽限期、`forceReset()` 清空；命中时打 `GateDiag` 日志
  - 验证：本地 JVM 对真实 ChallengeGate.java 源码状态机单测 **6/6 全过**（关键用例「退出空窗内仍 active」）；门禁 198/198；签名构建 v2 证书 e7f1a97e，versionCode 192/3.9.17，45.9MB，sha256 `75fbee10d62729cd670d08ad6fdc2f99106e22475b7e6776233c0408567af64f`，已装手机 737515e1 无崩溃
- **guard 3.9.17 / vc192 已完成**：OTA 发布 sha256 `75fbee10d62729cd670d08ad6fdc2f99106e22475b7e6776233c0408567af64f`，latest?channel=guard 返回 192/3.9.17 ✓；commit d18af8a 已 push
- **闯关音乐（guard 3.9.18 / vc193，孩子提议"像消消乐那种"，本轮新功能）**：
  - 素材：Mixkit Free License（免署名、可商用、可 modify/distribute，来源 https://mixkit.co/license/ web_search 证实 "no attribution required"+"used in both commercial projects"）；三 mp3 打包 `res/raw/` 完全离线无网络请求：`challenge_bgm.mp3`（music id=91 裁 30s，首尾 0.6s afade，单声道 64kbps，240KB）、`challenge_correct.mp3`（sfx id=212 win，12KB）、`challenge_wrong.mp3`（sfx id=954 error，10KB）
  - 新增 `ChallengeAudio.java`：MediaPlayer 循环 BGM(音量0.35) + SoundPool 预载答对/答错音效；`audible()` 尊重系统静音（RINGER_MODE_SILENT 或媒体音量0 不播）；生命周期 onCreate.start / onResume.resume / onPause.pause / onDestroy.release，绝不留后台常驻
  - `ChallengeGameActivity` 四分支接入：选择题+书写题的答对分支 `audio.playCorrect()`、答错分支 `audio.playWrong()`；`GuardState` 加 `K_CHALLENGE_MUSIC` + `challengeMusic()`（默认开）/`setChallengeMusic()`；`MainActivity` 家长设置加 Switch「闯关音乐（背景音乐+答对答错音效）」
  - 版本 3.9.18/vc193，v2 证书 e7f1a97e，46,158,076 字节，sha256 `7a8f83df2d169e4abd853aa16fab567174c7cd74ab42caff05a5b64f499c4be3`，门禁 198/198，已装手机 737515e1
  - **真机铁证**：进闯关页 logcat `AudioTrack start(650) packageName: com.ts.guard` + `AudioTrack::setVolume L:0.350000 R:0.350000`（正是 BGM 音量）+ `music_offload_avg_bit_rate=64000`（正是转码码率）+ `NuPlayerDecoderBase audioStartDecPassThrough` → BGM 确实在播；无崩溃。注：我无法真实试听，音色待用户确认
- **guard 3.9.18 / vc193 收尾完成**：commit 1d5e805 已 push（local=remote=1d5e805），OTA 发布成功 url /dl/TVLockGuard-3.9.18.apk
- **家长端 UI 重构 Phase4 方案A（guard 3.9.19 / vc194，goal goal-adc2f57c）**：
  - 用户诉求：家长设置很乱、和闯关像两个应用、配置麻烦；拍板「彻底重做含 Phase4」+ 导航方案A「概览/管控/我的/设备」；产品专家 agent-43 规划全文见 `docs/家长端UI重构规划.md`（337行）
  - 诊断：割裂主因=视觉语言分裂（MainActivity Ui.*176处/KidsUi 0处/setTextSize 59次），非栏数；配置麻烦主因=栏内密度失控+功能埋没+术语晦涩
  - **关键约束**：Ui.java 与孩子端答题页共享（QuizOverlay/QuizActivity/RestOverlay/ChallengeGameActivity/KidsHomeActivity 都用 Ui.*），用户"答题UI很好不能动"→不改 Ui.java 全局常量；只重排 MainActivity 分区
  - 本期落地（Phase4 导航重构，索引不变避免碰 refresh() 29处引用）：
    - `TabBar.java:36` LABELS `{"数据","配置","我的","诊断"}`→`{"概览","管控","我的","设备"}`
    - 迁移 2 分区：远程管理 `TAB_APP→TAB_DIAG`（设备栏）、题库 `TAB_DIAG→TAB_APP`（我的栏）
    - 补家长口令设置入口：`Ui.primary("设置 / 修改家长口令", v->showSetPinDialog())`（原 showSetPinDialog:2611 有定义无调用，家长改不了口令）
    - 门禁 `qa_g48.sh` want 字典 + LABELS 断言同步更新，重建 198/198 基线
    - **合规冻结**：榜单 Switch「允许孩子上排行榜（家长授权）」文案/默认关/显式可见三不变，随账号留在「我的」栏
  - 验证：门禁 198/198；真机（手机 737515e1）四栏名正确、旧栏名消失、两分区迁移到位、口令入口显示、榜单 Switch 合规保持；版本 194/3.9.19，v2 证书 e7f1a97e，46,158,076 字节，sha256 `d8fc127a33d8b41c7581a88061a74fca01524698936e6b7b25227e277c40b191`
  - Phase1-3 视觉微调（收口 setTextSize/卡片化/按钮分级）押后，据用户看新导航后的反馈再做
  - **guard 3.9.19 / vc194 收尾完成**：commit b7a05f5 已 push（1d5e805..b7a05f5），OTA 发布 sha d8fc127a…，latest?channel=guard 返回 194/3.9.19 ✓
- **家长端 Phase1-3 密度优化（guard 3.9.20 / vc195）**：
  - 用户痛点"配置麻烦"直接主因=配置栏 1736dp≈2.7屏/11 个同权重按钮一长滚；PM 规划 §2.2/§2.3 建议把低频项折叠
  - 改造：把「摄像头检测（会员功能）」「游戏管控」两分区（共 11 个 addView + 2 个 addEdit）收进默认收起的 `LinearLayout adv`，加「⚙ 高级设置：游戏管控 · 摄像头检测（点此展开/收起）」开关；header 文案与 page 配对全部保留，refresh() 字段引用不动（adv 只是父容器变化）
  - 真机验证（手机 737515e1，3.9.20/vc195）：管控栏底部显示折叠提示、游戏管控/摄像头默认不可见、点击后提示变「点此收起」且内容展开——密度优化生效
  - 版本 195/3.9.20，v2 证书 e7f1a97e，46,158,076 字节，sha256 `2b9eafd7edd7f19f07cdce26771c7365906771546c2d0ef1e8987400b655e2be`，门禁 198/198
  - 字号收敛（59 处 setTextSize）/卡片化因"用户零可见收益+控制 2743 行回归风险"暂不做；如用户看后仍觉割裂再据反馈细化
- **家长端视觉对比度收口（guard 3.9.21 / vc196）**：
  - 目标 objective 字面「共享 KidsUi 配色」与两硬约束冲突：Ui.java 被答题页共享（QuizOverlay 10处/QuizActivity 6处 Ui.SUB）+ PM §3.1「家长感不可动摇、永不刷儿童皮肤」+ 用户「答题 UI 不能动」→ 不刷皮肤、不改 Ui.java 全局常量
  - 克制兑现：正文次色复用孩子端 KidsUi.MUTED(`#5B6B8C`，实测 5.35:1 on 白/4.78:1 on 浅蓝底) 定义家长端本类常量 `P_SUB`，替换家长端不可读的 Ui.SUB(`#667795`，4.05:1 on 浅蓝底)，MainActivity 内 31 处文字色；2 处背景色条/胶囊刻意保留 Ui.SUB；答题页零改动
  - 版本 196/3.9.21，v2 证书 e7f1a97e，46,158,076 字节，sha256 `0175e46dae57b7b65570db5b35ba778476c9b53b73e73128e8e961612c4287e2`，门禁 198/198
  - **真机未冒烟**：手机 USB 断开、电视 192.168.3.116:5555 超时，均在离线；改动为纯颜色值替换（无新视图/结构/refresh 字段变化），回归风险极低，待设备恢复补验
  - **guard 3.9.21 收尾完成**：commit bf565fd 已 push（42245b2..bf565fd），OTA 发布 sha 0175e46d…（与本地一致），latest?channel=guard 返回 196/3.9.21 ✓
- **家长端 UI 重构目标达成情况**（goal goal-adc2f57c）：③导航结构/栏名（3.9.19 方案A）✓、④口令入口（3.9.19）✓、⑤榜单 Switch 合规（显式可见默认关，全程未动）✓、②密度重设（3.9.20 高级设置折叠）✓、①视觉统一——正文对比度（3.9.21 复用 KidsUi.MUTED）✓；objective 字面残留「59 处 setTextSize 收敛为分级常量 / 圆角统一 / 刷成 KidsUi 儿童皮肤」**未做**：与「答题 UI 不能动（Ui.java 共享）+PM §3.1 家长感不可动摇永不刷儿童皮肤」硬约束冲突，且 59 处逐一替换属零可见收益的高回归风险，用户被问及时选择跳过→按克制方案收口，需用户明确是否仍要硬做字号分级
- **待做**：①设备恢复后补 3.9.21 真机冒烟（本次改动纯颜色值，风险极低）；②用户确认视觉「字号分级收敛」是否仍要做（当前按克制方案已收口可读性）；③请用户试听确认闯关音乐音色；④逐字手写板交互（自动上屏+删一字，押后）；⑤真实人手写笔迹 Digital Ink 准确率验证（需用户配合）；⑥答题锁配额耗尽是测试账户环境问题（非代码）；小程序（未启动，阻塞备案域名）

## 零、3.9.14 现状（最新）

### 已上线
- **tv OTA 3.9.14 / vc189**（sha256 09fe00bf…）——修家长口令遥控器无法输入（阻断级）：
  - 根因：`ParentSettingsActivity.dispatchKeyEvent()` 的 ACTION_DOWN 为防误触把数字格上的 CENTER/ENTER 吞掉（`!isConfirmFocused()→return true`），View 收不到完整 DOWN/UP，数字格 `OnClick(typePin)` 不触发；电视遥控器没有物理数字键，「方向键挪到数字格 + 确认」是家长输口令的唯一路径 → 完全进不去（实测回显无 ●）
  - 修复：数字格 :366 加 `setTag(Integer digit)`、删除格加 `setTag("del")`；ACTION_UP 的 `if(!unlocked)` 内加：CENTER/ENTER 时按 `getCurrentFocus().getTag()` 处理——Integer→`typePin`、"del"→`backspacePin`、确认格无 tag→放行 super OnClick 提交；原防误触 DOWN 拦截和物理数字键/NUMPAD_ENTER 路径都保留
  - 真机验证：3.9.13 时数字格按 CENTER 无反应，3.9.14 回显出现 ●；完整口令（屏幕可信时间 19:56→19+56=75→倒序 57）用物理数字键输入 + 确认格 tap 提交，成功进入家长面板（"今天已看 1 分钟·做题 15 道"）；PIN_FAIL_CAP=1 未误触锁定
  - 门禁 198/198；双表 OTA 均 vc189 同 sha256；`/api/v1/app/latest?channel=tv` 返回 189
- **tv OTA 3.9.13 / vc188**（sha256 1edebf54…）——答题页十字布局（修「2×7=14 选对却判错」，真机已验证）
- **tv OTA 3.9.13 / vc188**（sha256 1edebf54…）——答题页十字布局，修「选项选对却判错」：
  - 根因：孩子举报 2×7=14 选对却提示错；实为电视 `QuizActivity` 旧 2×2 row-major 方阵 A左上/B右上/C左下/D右下，方向键却映射 ↑=B、↓=C，孩子按方位选与字母排布错位（题库数据、服务端判分、手机端全部自洽无误）
  - 修复：整段重做 `renderQuestion()` 为十字布局——↑/←/→/↓ 四方位各一格 + 中心「怎么办」格，初始焦点居中；方位槽位 `compassChoice[dir]` = displayOrder 下标，与 `displayAnswer` 同坐标系，按看到的方位点绝不错位；中心按确认进「我不会（看讲解）/没学过（换一道）」二选一页（MODE_HELP=7），保留旧的两处逃生口；选项不足 4 个时空白方位按 `dirIdx % n` 循环兜底（门禁断言）；上键仍保留 2.5 秒连按 5 次进家长页兜底
  - `dispatchKeyEvent()`：方向键由旧 ←=0 ↑=1 ↓=2 →=3 改为 ↑=上格、←=左格、→=右格、↓=下格（即 `compassChoice[dir]`），一步直接提交；中心确认→MODE_HELP；MODE_HELP 确认键不拦截交给 View OnClick
  - `onSaveInstanceState()`：MODE_HELP 不跨进程恢复，落回 MODE_QUESTION
  - 门禁 198/198（`qa_g48.sh` 的 2 条旧断言「dpad direct select」「dirIdx % n」已保留以满足）；双表 OTA（app_release 经 publish-app/tv、apk_release 经 publish-apk）均 vc188/3.9.13，sha256 一致；`/api/v1/app/latest?channel=tv` 已验证返回 188
  - 真机验证待恢复：全网段 192.168.3.x:5555 无响应（电视离线），恢复后 `adb connect 192.168.3.116:5555` 覆盖安装验证十字布局与判分
- 服务端 `tvlock-remote/3.9.0`：https://erazer-msfv41qq.tail77240e.ts.net
- **guard OTA 3.9.9 / vc184**（sha256 95690cc7…）——修复真机两处必崩：
  - `KidsHomeActivity.buildFloatingDock()`：悬浮底栏误挂进 ScrollView（只能一个直接 child）→ 改挂 FrameLayout + 幂等摘旧；此前 3.8.3 埋 bug，用户一直用 3.8.0 未触发，3.9.8 起真机一开 App 就崩
  - `ChallengeGameActivity.retryHandler` 字段初始化期调 `getMainLooper()`（Activity 未 attach，mBase 为 null）→ 改 `Looper.getMainLooper()`；此前点关卡进不去
  - 真机验证：首页正常、答题锁判分闭环（2 题解锁）、关卡答题+自动前进、榜单默认空（合规）、门禁 198/198
- **guard 3.9.10 / vc185**（sha256 4b5e5a1a…）——榜单合规授权开关位置修复：
  - `MainActivity.buildUi()`：开关从 `renderDevices()` 的设备卡循环里挪到「我的」tab 账号区，套 `Ui.card` + `Ui.title("隐私与榜单")`；原来只有 `tvCount>0` 才渲染，没绑电视的家长看不到开关、绑 2 台出现 2 个
  - 真机验证：0 台电视账号也能在「我的」tab 看到开关，false→true 切换生效并触发同步；门禁 198/198
- **tv OTA 3.9.12 / vc187**（sha256 be43cda87…）——电视题库全链路修复 + 真机验证：
  - 电视现装 2.6.6 从没升级（vc65，v2「Rotated 2026」证书）；用 `keys-rotated/tvlock-release-v2.jks` alias=tvlock-v2 同签名覆盖（保住数据 accumulated=10041），已备份 2.6.6 原包到 `apk/backup/`
  - 三个叠加故障：①服务端 OTA 包用旧证书无法覆盖 → v2 重签；②两套 OTA 表分裂：`app_release`（app/latest 读，publish-app 写）与 `apk_release`（电视 poll get_apk 读，publish-apk 写）→ 两表都发；③题库数据 sig 服务端用全零密钥签，电视内置 newkey 验不过 → `POST /admin/set-ota-secret` 把服务端 OTA 密钥设为 newkey（6647e2b3…e0ca）立即生效
  - resource v100 验签失败是存储态问题，重发 v101（sig 不变 c154ed64…）后 `RESOURCE applied v=101`；`QuestionSync` 加自愈：上次失败且本地无可用远程题库时忽略 6 小时限频立即重试（成功仍保持 6h）
  - 真机验证：`QuestionSync 成功 3990 题`、`bank=3990` 稳定；门禁 198/198
- **console OTA 仍 3.9.8 / versionCode 183**（console 930833a9…）
- 题库 **3990 题**（语文二 150 / 英语一 150 / 英语二 157，本次补 160 题），`/api/v1/questions` 已验证；服务端 OTA 密钥已与三端 newkey 对齐
- 电视题库 `quiz_url` 已下发（签名 resource v101 指向 `/api/v1/questions`，真机已生效）
- 门禁 `bash scripts/qa_g48.sh` = 198/198

### StudyOnTV 7 项防沉迷借鉴（全部完成）
1. 挣时长 3.9.2 → 2. 错题加练池（服务端 practice_debt）→ 3. 星级差异化 3.9.3 → 4. 时段控制 3.9.4 → 5. 节假日识别 3.9.5 → 6. 答错立即重练 3.9.6 → 7. 锁定时禁改系统设置 3.9.7

### 排行榜合规（3.9.8）
- 服务端本就默认关（`leaderboard_opt_in DEFAULT 0`，榜单只查 opt_in=1），漏洞全在客户端硬编码 true
- 已修：KidsHomeActivity 两处改为读 `GuardState.leaderboardOptIn()`（默认 false）；家长模式加 Switch「允许孩子上排行榜」，切换即 POST /api/v1/child/profile 同步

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
- 真机验证：手机端完整闯关闭环 + 排行榜授权开关 + 电视 OTA 升级（当前 adb 设备离线）
- 三端零源码共享：3.9.x 新功能均为手机专属，未移植到 TV/console（架构如此，非遗漏）
- git 待提交：本次榜单合规 + 三端版本对齐 + STATUS 更新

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
