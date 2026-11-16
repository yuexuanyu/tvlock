# 电视答题锁 · 交付工程（多模块；当前状态见 `docs/00-项目交接总览`）

孩子看电视先累计观看时长，到点弹出与学习进度匹配的题目，答对才继续看；家长在电视或手机上管规则，不在家也能远程看护。
这是一个**服务型交付产品**（上门装机 + 托管复检 + 远程看护订阅），不是零售 App。

> 📌 **换工具 / 换人接手，只读一份就够了：`docs/00-项目交接总览.md`**（2026-11-09 维护，入口 + 版本 + 编译 + 接口 + 数据模型 + 坑 + 待办，全在这里）。本 README 顶部的旧版本表（`3.7-g37 / versionCode 19`）是 **g37 历史冻结基线**，不代表当前交付物；下方 g31→g40 的逐版本记录保留作过程档案。

## 当前版本（2026-11-09，权威值，与 `KioskLauncher/app/build.gradle` 一致）

| 端 | 模块目录 | applicationId | 当前版本 |
|---|---|---|---|
| 电视桌面 | `KioskLauncher/` | `com.ts.launcher` | **g47 / vc47 / 2.2.3** |
| 手机管控（孩子端） | `PhoneGuard/` | `com.ts.guard` | **2.2.7 / vc10** |
| 手机运维助手 | `PhoneConsole/` | `com.ts.console` | **2.2.4 / vc3** |
| 鸿蒙端 | `HarmonyKiosk/` | `com.gathin.tvlock` | 2.2.5（**已停投**，四条官方路径全封死，详见 `docs/36`） |
| 服务端 | `server/remote_server.py` | — | **tvlock-remote/2.3.0** |

- **统一签名（四端同钥匙）**：`CN=Taiyuan Home`，SHA-256 `e7f1a97e581ac2822c1055820688b69b7e3dc0c1d77f8e51921baae1c8598d6f`。换电脑必须带走 `keys/` + `signing.properties`，否则覆盖安装会丢累计数据。
- **最新交付物（磁盘实测）**：`apk/答题锁-tv-g47.apk`（sha256 `6582befa…`）、`apk/答题锁-guard-2.2.7.apk`（`dbd66b19…`）、`apk/TVLockConsole-1.0.0.apk`（手机运维助手）。
- ⚠️ **版本漂移提醒**：`docs/知识库-电视答题锁.md`（2026-11-08）写的是 TV `2.2.1 / vc45`、服务端 `2.1.16`——那份是**旧快照**，已被本表与 `docs/00` 覆盖。以本表 + `docs/00` + `build.gradle` 为准。

## 历史交付基线（g37，2026-11-05 冻结，勿动、勿重打包）

| 项 | 值 |
|---|---|
| 应用包名 | `com.ts.launcher`（小米 S55 固件 HOME 白名单认可的身份） |
| Java 源码包名 | `com.gathin.tvhome`（上游 CleanYourTV 启动器 fork，保持不变） |
| 版本（g37 基线） | `3.7-g37` / versionCode 19 |
| 平台 | minSdk 26 / targetSdk 34 / compileSdk 34，纯 Java + AndroidX |
| 构建 | JDK 17 + Gradle 8.9 + Android SDK 34 + build-tools 34.0.0 |
| g37 交付 APK | `apk/KioskLauncher-g37.apk`，1,066,686 B，sha256 `c2812f8e…` |
| g37 交付包 | `../电视答题锁-交付包-g37.zip`，2,805,611 B，sha256 `71b12f16…` |

> **产物身份核对（2026-11-05，国际版接手）**：上表体积/哈希按磁盘实产物实测写入。历史文档出现过的 `dcbe6097…`、`aab09230…` 等旧哈希**已过期作废**，不得再作为身份闸门。Android 构建不可复现：**除非发现确凿不一致，不要 `RERUN=1` 全量重编**——重建只会再改一次 APK 哈希，并连带使交付包哈希失配。`docs/00` 才是当前权威版本源，本基线表仅供 g37 历史对照。

## g38 修订（2026-11-05，按真机反馈修复）

用户装到电视实测后提了两条，均为源码级缺陷，已修好并另出新包 `apk/KioskLauncher-g38.apk`（versionCode 20 / `3.8-g38`）：

1. **答题后、放松眼睛后都回到原状态**：`GateState.resumePreviousApp()` 原先用 `getLaunchIntentForPackage()` 冷启动应用，播放页/进度/「广告已播完」状态全丢。改为在弹页前记下原应用的 task id（`GateService.frontTaskId()`），结束时用 `ActivityManager.moveTaskToFront()` 把**整个任务栈**带回前台；新增 `REORDER_TASKS` 权限。拿不到 task id 的固件才退回启动意图，并在 logcat 标 `mode=launch(fallback)`。
2. **家长放行界面与进管理端一致**：`RestActivity.askParentPin()` 原是「最多 6 位逐位累积 + ● 密码框」，但日期口令只需 1 位（`parseDigit` 要求长度恰为 1），界面却像要输一串密码，多按一位就永远失败、5 次锁 10 分钟；九宫格还没设焦点链。现改为九宫格**选一个数字 → 确定**（例如 11/5 算出来是 7，选 7 确定即放行），家长自设多位固定口令时仍逐位累积。同时修 `QuizActivity` 九宫格 `zero` 未 `setId` 导致的焦点链断裂与 `paintPin()` 按下标高亮错位。
3. 顺带修 `LanServer.java` 的 `Content-Length` off-by-one（原 `substring(17)` 把 `103` 读成 `3`，手机端「保存规则 / 导入题库」POST 必挂），并加 1MB 上限。

> 上表、`apk/KioskLauncher-g37.apk` 与 `电视答题锁-交付包-g37.zip` 是 **g37 冻结基线，未改动、未重打包**，哈希保持不变。g37 交付包因上线前全检 NO-GO（内含签名材料与密钥）**不得对外分发**。`deploy.sh` 已改为优先取 g38、回退 g37；签名仍是同一把 `CN=Taiyuan Home`，可覆盖安装、累计时长/家长口令/题库统计不清零。

## g39 修订（2026-11-05，ADB 直连真机按 logcat 重做）

已直连电视 `192.168.1.185:5555` 抓到确证：装的确实是 `3.8-g38`，但 `17:03:10` 与 `17:04:43` 两次回访都是 `RESUME prev app=com.cibn.tv mode=launch(fallback)` —— 这台小米 S55 拿不到别的 app 的 taskId，`moveTaskToFront` 从未执行、仍走冷启动；家长放行全程无 `REST parent release ok`，而同一次会话进管理端按数字能直接进看板。

1. **回原状态**：`GateState.resumePreviousApp()` **彻底删除** `getLaunchIntentForPackage()` 冷启动兜底；给 `QuizActivity` / `RestActivity` 加 `taskAffinity=""`、`openQuiz/openRest` 去掉 `CLEAR_TOP`，让拦截页待在独立 task，`finish()` 后由系统自然回退到原视频 App 的播放页（栈与进度不动）。拿得到 taskId 时仍优先 `moveTaskToFront`。日志以 `mode=task` / `mode=natural` 区分，不再有 `mode=launch(fallback)`。
2. **家长放行**：改成和进家长设置**完全一致**的「点一个数字立即校验」——今天 11/5 算出来是 7，遥控器移到 7 按确定键就放行；去掉多余的屏幕「确定」键、去掉 ● 密码框、去掉 `AlertDialog` 的系统按钮栏（它在电视上抢焦点），补齐九宫格显式焦点链。家长自设多位固定口令时才逐位累积 + 确定。
3. 新增日志 `REST pin key=<n> mode=date`、`REST pin reject ... left=<n>`、`REST parent release ok (parent pin)`，现场一眼可查。

> 新包 `apk/KioskLauncher-g39.apk` / versionCode 21 / `3.9-g39`，签名同为 `CN=Taiyuan Home`。g37、g38 产物与交付包均保持原样。

## g40 修订（2026-11-05，真机三条反馈一起修）

用户在 g39 上实测又报了三条，均已用 ADB logcat / dumpsys 定位，不是猜测：

1. **家长放行「选了退不出来」**：`18:52` 的 `RELEASE` 调用栈来自 `QuizActivity...onClick`，说明卡点在**答题页**的家长入口。g39 只重写了 `RestActivity`；`QuizActivity.MODE_PIN` 仍是「选数字 → 点屏幕确定」两步，且 `confirmPin()` 成功后 `mode = MODE_ADMIN`（进管理页）而非放行。现改为九宫格**点一个数字立即校验并放行**（`gate.clearPinFails() → release() → released=true → finish()`），管理页改独立入口且仍需再验一次口令（地址含长期 token，不能靠单选数字暴露），并修好管理页 BACK 原先被吞、进程重建后不再恢复 MODE_ADMIN/MODE_PIN。
2. **护眼等 5 分钟没启动**：`REST reset on home was=65219` 把休息累计清零，答题页期间 `watching=false`、`rest=0/300000` 不涨；`watch_minutes=1` 每分钟弹一次题，形成死循环。休息累计改为按累计观看时长推进，不再被每次 HOME / 前台切换抹掉，只有真正做完休息或家长放行才清零。
3. **回到视频最开始、没有播放进度**：g39 的 `mode=natural` 其实成功了（`mResumedActivity` hash 前后一致），但当时验证用的是酷喵**首页**、本来没有进度。真机 `dumpsys` 显示酷喵 task #114 是 `sz=2`（`HomeActivity` + `DetailActivity`）；全屏不透明拦截页让底层视频 `onStop()`、播放器释放，回来就重播片头广告。**根因在遮挡期间，不在回访那一刻**——继续改 `resumePreviousApp()` 无效（g37/g38/g39 三次都修错了层面）。

> 本轮改到「遮挡」这一层：`QuizActivity` / `RestActivity` 改用 `Theme.GateTranslucent`（半透明窗口，仿工程里 `QuickSettingsActivity` 的 `taskAffinity="" + Translucent` 先例），删掉 `screenOrientation`（API 26 translucent 会崩）、删掉沉浸式三旗标（避免 insets 变化触发底层 SurfaceView 重建）、加 `FLAG_KEEP_SCREEN_ON`（防 10 分钟休息期间屏保把视频压到 `onStop`）。下面的视频 App 保持 `visible`（只 `onPause`、不 `onStop`），播放器与广告状态不丢。`resumePreviousApp()` 一行未动。
>
> **Go/No-Go 闸门（装机后一次判定）**：闸门期间酷喵 `DetailActivity` 必须 `stopped=false / visible=true`、logcat 无播放器 `release/prepareAsync`；结束后回到同一 ActivityRecord 且播放位置不归零、不重播广告。若出现 `state=STOPPED` 或位置归零，说明该 App 在 `onPause()` 就释放播放器，半透明方案无效，需切 `TYPE_APPLICATION_OVERLAY` 覆盖层（由 GateService 直接 addView、完全不启动 Activity）。

新包 `apk/KioskLauncher-g40.apk` / versionCode 22 / `3.10-g40`，签名同为 `CN=Taiyuan Home`。g37/g38/g39 产物与交付包均保持冻结。

## 目录

```
电视答题锁/
├── README.md                 本文件（顶部版本表已更新；历史 g31→g40 记录保留）
├── docs/00-项目交接总览.md   ★ 换工具接手只看这份（版本/编译/接口/数据模型/坑/待办）
├── docs/知识库-电视答题锁.md   运维命令速查（注意：TV 行较旧，以 docs/00 为准）
├── KioskLauncher/            电视桌面 Android 工程（com.ts.launcher，g47/vc47/2.2.3）
│   ├── app/src/main/         java / res / AndroidManifest.xml
│   ├── app/build.gradle      固定 applicationId 与 release 签名
│   ├── signing.properties    签名口令（仅交付方保管）
│   └── keys/                 固定 keystore（必须长期复用、随工程走）
├── PhoneGuard/               手机端答题锁（孩子端）Android 工程（com.ts.guard，2.2.7/vc10）
├── PhoneConsole/             手机端运维助手 Android 工程（com.ts.console，2.2.4/vc3）
├── HarmonyKiosk/             鸿蒙端（已停投，APK 不随交付）
├── server/                   服务端（remote_server.py 单文件 + supervisor + Docker，tvlock-remote/2.3.0）
├── tools/                    OTA 发布 / 兑换码 / 授权 / 题库 等运维脚本
├── apk/                      编译产物（电视 g37→g47、guard 2.2.7、console 1.0.0）
├── scripts/
│   ├── setup_toolchain.sh    首次装 JDK17 + SDK34 + adb（免 sudo，装进 toolchain/）
│   ├── build.sh              编译电视 APK（KioskLauncher）
│   ├── build_phone.sh        编译手机运维助手 → apk/TVLockConsole-1.0.0.apk
│   ├── build_guard.sh        编译手机答题锁 → apk/TVLockGuard-1.0.0.apk
│   ├── 一键部署.command      ★ 双击就跑：自动找电视 IP → 自检 → 部署 → 结束不关窗口
│   ├── preflight.sh          部署前连通性自检：mDNS 定位电视 → ARP 判在线 → 探端口 → 分支结论
│   ├── deploy.sh             一键部署：存证、授权、卸载参照物、装包、复位阈值、接管 HOME、回读生效配置
│   ├── 诊断.command          电视出问题先跑它：八段现场取证，日志落 logs/diag-*.log
│   ├── 回原厂桌面.command    ★ 双击就回小米原厂桌面
│   ├── 回答题锁桌面.command  ★ 双击就切回答题锁桌面
│   ├── provision_owner.sh    专用机 → Device Owner 一键配置
│   ├── restore.sh            一键还原：基础还原 / --full 完整还原
│   ├── package.sh            打交付包（UTF-8 文件名、剪掉本机产物）
│   ├── check_doc_anchors.py  docs/ 里 `Foo.java:123` 式行号引用体检
│   └── qa_g37_assertions.sh  g37 包体断言（26 条 + 负向对照 9 条）
├── restore/                  装机前存证 + 完整还原清单（务必长期保留）
│   ├── evidence/             原厂包状态、HOME、动画设置、recovery JSON
│   ├── state/                每次 deploy.sh 自动生成的装机前快照
│   ├── packages-disabled-by-us.txt   本产品停用的包
│   ├── packages-keep-disabled.txt    原本就停用、还原时绝不能误开的两个包
│   └── settings-original.txt         装机前 3 个动画缩放原值
└── docs/                     设计/方案/交付说明（00–38 + 口播脚本等，见 docs/00 §11 索引）
```

## 快速开始

**最省事（推荐）：Finder 里双击 `scripts/一键部署.command`**
它会自动通过 mDNS 找到电视、做连通性自检、再部署，窗口结束前不关闭，看得见每一步。

手动版（在 Mac 自带「终端.app」里执行，**不要在 AI 助手的对话里让我代跑**）：

```bash
export JAVA_HOME="$HOME/ohos-tools/jdk/jdk-17.jdk/Contents/Home"   # 系统默认没装 JDK 17
export PATH="$JAVA_HOME/bin:$HOME/ohos-tools/platform-tools:$PATH" # adb 在同目录
cd KioskLauncher && ./gradlew assembleRelease   # 电视 APK → app/build/outputs/apk/release/app-release.apk
# 手机端：cd PhoneGuard && ./gradlew assembleRelease ；cd PhoneConsole && ./gradlew assembleRelease
# 旧封装脚本（仍可用）：./scripts/build.sh（电视）/ build_phone.sh（运维助手）/ build_guard.sh（孩子端）
./scripts/preflight.sh <电视IP>        # 先自检；打印电视当前 IP、MAC 和端口状态
ADMIN_TOKEN=<家长设置页6位口令> ./scripts/deploy.sh <电视IP>   # 电视需先打开「ADB 调试 → 允许」
ADMIN_TOKEN=<6位口令> ./scripts/诊断.command <电视IP>          # 电视出问题先跑它，日志落 logs/diag-*.log
./scripts/restore.sh <电视IP> --full  # 交还电视时完整还原（含广告、初始桌面）
```

> **服务端（单文件 Python，无第三方依赖）**：`python3 server/remote_server.py --port 8099 --db ./data/tvlock.db`。
> 线上推送代码更新（不用传文件）：`cd tools && python3 push_server.py --upload https://erazer-msfv41qq.tail77240e.ts.net --admin-token <TVLOCK_ADMIN_TOKEN> --expect-version tvlock-remote/<版本>`。

**给客户/自己留档**：`./scripts/package.sh g37` 打出的 `电视答题锁-交付包-g37.zip` 就是完整交付物
（源码 + 文档 + APK + 脚本，UTF-8 文件名，不含本机产物）。改了任何文件都要重打一次。

> **为什么必须人在终端里跑**：AI 助手的执行进程跑在受限沙箱内，出站到同网段主机会被拦，
> 连电视自己 mDNS 广播的 `6088` 端口都连不上（网关和公网却正常）。这不是网络故障，
> 详见 `docs/09-连不上电视怎么办.md` 第零节。

改代码后重新跑 `build.sh` 即可，签名固定、可直接覆盖安装。
连不上电视时先看 `docs/09-连不上电视怎么办.md`，别急着重装 APK。

## 三条硬约束（写进合同/SOP 的那种）

1. **每次断电重启，这台小米 S55 会自动关闭 ADB 端口（已实测两次）**。远程管不了重启后的机器：要么客户配合开一次 ADB，要么上门。这条必须写进托管服务条款，否则将来就是扯皮点。
2. **`ro.adb.secure = 0`**：5555 端口明文、局域网内任何设备连上就能下命令且不弹授权。交付完成后必须关掉 ADB 调试开关，或把电视放在隔离网段。
3. **`keys/` + `signing.properties` 是这个产品的长期身份**。换电脑必须一起带走；签名变了就只能卸载重装，客户的累计观看时长、家长口令、题库统计会全部清零。绝不要把这两个文件随 APK 发给客户。

## 文档索引

> ⚠️ **docs/ 现有 40+ 份**，多为过程记录。真正权威入口只有一份：**`docs/00-项目交接总览.md`**（版本 / 编译 / 接口 / 数据模型 / 坑 / 待办）。新接手先读它，其余按需查。

| 文件 | 内容 |
|---|---|
| **`docs/00-项目交接总览.md`** | **★ 权威入口**：四个端 + 服务端总览、编译、核心机制、接口清单、数据模型、坑、待办、文档索引 |
| `docs/知识库-电视答题锁.md` | 运维命令速查（注意：TV 版本行较旧，以 docs/00 为准） |
| `docs/01-软件逻辑与架构.md` | 产品模型、三层架构、计时与断电不丢、出题放行、保活自愈、组件速查 |
| `docs/02-g31-变更说明.md` | 本次三个用户反馈的根因与逐条修法、顺带修的交付缺陷、签名变更 |
| `docs/03-部署与验收.md` | 部署前置、授权清单、验收清单（含 2026-11-04 实测缺陷复验项）、日志排查 |
| `docs/04-还原单.md` | 交还电视 / 桌面接管失败的回退 |
| `docs/05-机型适配与合规红线.md` | 适配分级、宣传口径、法律与安全红线 |
| `docs/06-服务型交付SOP.md` | 装机流程、托管条款、复检清单 |
| `docs/07-经验总结与知识库.md` | 全部踩坑、设计决策、可复用经验、跨平台继续开发指引 |
| `docs/08-授权与完整还原规格.md` | 30 天试用 / 15 天提醒 / 到期禁用 / 99 元永久授权 / 完整还原的技术边界（**阶段 2 已于 g33 落地，规格 vs 实际的 14 条差异见其 §0 对照表**） |
| `docs/09-连不上电视怎么办.md` | ADB 通道四种故障的判别、现场标准动作、IP 漂移 / MAC 反查、「随时调用」为何必须改 pull |
| `docs/10-g32-缺陷排查与修复.md` | 本轮 4 个实测缺陷的根因与逐条修法、主动审计发现 |
| `docs/11-回归测试报告.md` | QA 回归验证结论与遗留风险 |
| `docs/12-历次要求核查对照表.md` | 从接手至今每一条要求的状态核查（含被真机通道阻塞的项） |
| `docs/14-g33-试用授权与激活.md` | 30 天试用 / 激活码算法与发码器 / 试用横幅 / 到期只停管控 / 已知取舍 / 售后话术（**g33 实现说明 + 验收清单**） |
| `docs/15-g34-口令屏与远程解锁.md` | 「家长设置打不开」「答一道就出去」两条实测缺陷的真因与修法、`report_cfg` / `clear_overlay` / `clear_pin_lock` 三条远程命令的 SOP、五分支判读表 |
| `docs/16-g35-实测缺陷修复.md` | g35 的 12 条实测反馈逐条根因与修法：答题页崩溃、口令屏泄题、磁贴无反应、焦点丢失、两本时长账、科目选择、系统设置入口、两个切桌面脚本，附 16 条真机验收清单 |
| `docs/17-g36-家长设置与用眼休息.md` | **本轮 5 条实测需求**：口令九宫格、长按连跳、界面紧凑、保存键上移、休息误触发（第三个计时账本）、家长放行、休息期间禁桌面键，附 18 项断言与 11 条验收清单 |
| `docs/18-g37-独立验收.md` | **g37 独立验收报告（主）**：4 条用户新需求（休息放行=家长口令、答完/休息完回原应用、手机管理地址旁加二维码只写版本号、家长设置首页改统计看板+配置按钮）的逐条 PASS/FAIL 与字节级证据。扩展版（含构建/dex/断言脚本/负向对照）见 `docs/18-g37-统计看板与回到原应用.md` |
| `docs/19-国际版接手说明.md` | **2026-11-05 国际版接手记录**：接手范围、g37 产物一致性核对结果、回答「可以安装了吗」（结论 + ADB 前置 / ADMIN_TOKEN / 回原厂桌面.command 回退 / 装机后才能确认的验收项）、三条硬约束与下一步待办 |

## 路线图（原计划：g31 验收通过后开工）

> **状态更新（2026-11-04）：两个阶段都已落地，但都还没有真机验收。** 原计划描述保留在下面，前面加实际状态。

1. **阶段 1 — 云端题库：已落地，默认不启用、真机零验证。** 云端版本化题库（带签名）+ 本地缓存 + 内置题库兜底已实现，代码在 `sync/QuestionSync.java` / `sync/SignedJson.java`，入口 `GateService.onCreate` 的 `requestSync(this,false)`。**默认关闭**：`gate_cfg.quiz_url` 为空就不联网，交付时不主动出站。**「配置下发 / 远程指令 / 日志回传」三条通道仍未做**，所以「电视随时调用」这个目标还没成立。
2. **阶段 2 — 授权：已落地、真机零验证。** `LicenseManager` + 机器码 + 离线验签激活码 + 本地发码器，详见 `docs/14-g33-试用授权与激活.md`；规格与实际的偏离见 `docs/08` §0。

「先验收 g31 再开工」的约定已解除。逐条要求与缺口以 `docs/12-历次要求核查对照表.md` 为准，电视端逐条点检用 `docs/11` §9 的清单。

## 授权说明

工程底座来自 CleanYourTV 启动器（开源），本产品在其之上做了闸门与家长管理的二次开发，交付前请按其许可证保留署名与许可文本（工程根目录的 `FONT-LICENSE-OFL.txt`、`ICONS-LICENSE-FLUENT-EMOJI.txt` 及上游 LICENSE）。
开发期参照物「题了个题 / StudyOnTV」为 **Personal Use Only** 授权，已从桌面屏蔽并由部署脚本卸载，**不得随产品分发**。
