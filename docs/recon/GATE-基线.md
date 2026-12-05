# 门禁面基线清单（qa_g48.sh 不可碰面）

> 生成时间：2026-12-05　基线 commit：b276db6　门禁：通过 266 / 失败 0
> 用途：P3/P4/P5 每阶段改完后，重新生成此清单并 diff，确认门禁面（类名/方法/字面量）零变化。
> 门禁脚本 qa_g48.sh 本身一行不改。

## 一、锁定的源码文件（$G/ 引用）
$G/AppCrash.java
$G/CameraGuardActivity.java
$G/CameraGuardService.java
$G/CameraPreviewActivity.java
$G/ConfigSync.java
$G/DebugReceiver.java
$G/FeatureGate.java
$G/GuardService.java
$G/GuardState.java
$G/KidsHomeActivity.java
$G/KidsRankActivity.java
$G/MainActivity.java
$G/MainActivityGate.java
$G/ModelAsset.java
$G/NudgeOverlay.java
$G/PinGate.java
$G/PostureBlockOverlay.java
$G/PostureMonitor.java
$G/QuizActivity.java
$G/QuizOverlay.java
$G/RemoteSync.java
$G/SelfCheck.java
$G/StatsStore.java
$G/TabBar.java
$G/Updater.java
$G/WindowLockOverlay.java

## 二、按文件分组的断言原文（grep -n 全量）
30:if grep -qiE "http://|https://|OkHttp|upload.*(frame|bitmap|image)|post.*bitmap" "$G/PostureMonitor.java" "$G/NudgeOverlay.java" "$G/CameraGuardService.java"; then
62:has "$G/NudgeOverlay.java" "FLAG_NOT_FOCUSABLE" && ok "提醒条不抢焦点" || no "提醒条会抢焦点"
63:has "$G/NudgeOverlay.java" "SHOW_MS = 4000L" && ok "提醒条 4 秒自动消失" || no "提醒条不会自动消失"
73:has "$G/GuardState.java" 'K_CAM_ON = "cam_on"' && ok "有 cam_on 键" || no "缺 cam_on 键"
74:awk '/public static boolean camOn/,/^    }/' "$G/GuardState.java" | grep -q 'false' && ok "摄像头默认关闭" || no "摄像头不是默认关闭"
82:has "$G/GuardService.java" "private String notiText()" && ok "有 notiText 动态正文" || no "缺动态正文"
83:has "$G/GuardService.java" "休息眼睛还剩" && ok "显示休息剩余" || no "缺休息剩余"
84:has "$G/GuardService.java" "还能看" && ok "显示观看剩余" || no "缺观看剩余"
85:has "$G/GuardService.java" "private void refreshNotification()" && ok "有节流刷新" || no "缺节流刷新"
86:has "$G/GuardService.java" "setOnlyAlertOnce(true)" && ok "不重复响铃" || no "通知会反复响"
94:has "$G/GuardService.java" "GuardState.heartbeat(this)" && ok "服务心跳落盘" || no "缺心跳"
95:has "$G/QuizOverlay.java" "lastError = \"没有悬浮窗权限" && ok "弹页前显式判权限" || no "缺权限预判"
96:has "$G/GuardService.java" "GuardState.setQuizFailReason" && ok "记录弹页失败原因" || no "没记录失败原因"
97:has "$G/MainActivity.java" "renderSelfCheck()" && ok "设置页渲染自检" || no "设置页没接自检"
107:has "$G/RemoteSync.java" 'o.put("crash", crash)' && ok "崩溃随状态上报" || no "未上报崩溃"
108:has "$G/RemoteSync.java" "AppCrash.drain(ctx)" && ok "上报成功才清" || no "缺 drain"
109:has "$G/GuardService.java" "AppCrash.install(this)" && ok "服务启动即装处理器" || no "未安装"
112:has "$G/GuardService.java" "ensureTickerAlive" && ok "ticker 假死自愈" || no "缺自愈"
113:has "$G/GuardService.java" "BigTextStyle" && ok "通知一行+展开详情" || no "通知未做一行"
115:has "$G/MainActivity.java" "tabBar.goBack()" && ok "返回键先回首栏" || no "返回键未接管"
117:has "$G/MainActivity.java" "showChangelog" && ok "版本说明入口" || no "缺版本说明"
122:M="$G/MainActivity.java"
157:has "$G/MainActivity.java" 'Ui.header(this, "视觉检测")' && ok "视觉检测独立栏内容" || no "视觉栏无内容"
173:has "$G/GuardState.java" "Math.max(1, watchMinutes(ctx))" && ok "手机锁定完全跟随配置（1 分钟生效）" || no "锁定没跟随配置"
175:has "$G/GuardState.java" "markLocalEdit" && ok "本地修改时间戳" || no "缺时间戳"
176:has "$G/ConfigSync.java" "remoteRev <= GuardState.configRev(ctx)" && ok "配置按 rev 做 LWW（不再靠时间窗猜）" || no "配置仲裁仍不可靠"
177:has "$G/GuardState.java" "backToPreviousApp" && ok "放行后回原应用" || no "放行后露桌面"
178:has "$G/GuardService.java" "setReturnPkg" && ok "弹页前记住前台" || no "未记住前台"
179:has "$G/MainActivity.java" "startActivity(new Intent(this, KidsHomeActivity.class))" && ok "首栏返回闯关页" || no "首栏返回未回闯关页"
182:has "$G/MainActivity.java" "pageScroller" && ok "四栏各自持有 ScrollView" || no "仍靠 getParent 反推"
183:has "$G/MainActivity.java" "removeView(sv)" && ok "切栏前摘除旧父（防 already has a parent）" || no "会因重复挂载崩溃"
184:has "$G/MainActivity.java" "sv = makePage(tab)" && ok "缺页时兜底重建" || no "缺页会 NPE"
223:has "$G/PostureBlockOverlay.java" "MAX_HOLD_MS" && ok "遮挡有超时兜底" || no "遮挡可能永久卡死"
224:has "$G/PostureBlockOverlay.java" "PinGate.verify" && ok "遮挡可家长放行" || no "遮挡没有出口"
228:has "$G/MainActivity.java" "revokeEntry" && ok "离开即失效（防免密进入）" || no "退出后仍免密"
232:has "$G/GuardState.java" "int h12 = h24 % 12" && ok "手机端接受 12 小时制口令" || no "手机端只认 24 小时制"
237:has "$G/GuardService.java" "MainActivityGate.isParentUiReallyVisible" && ok "弹题不再被 selfInForeground 静默吞掉" || no "看视频不弹题根因未修"
238:has "$G/GuardService.java" "noteSkip" && ok "每条跳过路径留可查原因" || no "仍有静默拦截"
252:has "$G/GuardService.java" "CH_ALERT" && ok "提醒与常驻拆成两个渠道" || no "共用一个 LOW 渠道"
253:grep -q "IMPORTANCE_HIGH" "$G/GuardService.java" && ok "提醒渠道 HIGH（会横幅弹出）" || no "提醒仍不弹出"
254:has "$G/GuardService.java" "setFullScreenIntent" && ok "到点全屏顶起答题页" || no "仍需下拉通知栏"
266:has "$G/GuardService.java" "isLandscapeFullscreen" && ok "检测横屏全屏" || no "未检测横屏"
267:has "$G/GuardService.java" "notifyQuizFullScreen" && ok "全屏场景走 fullScreenIntent" || no "仍直接 startActivity"
269:has "$G/GuardService.java" 'putExtra("force_rest", true)' && ok "休息通知带全屏意图" || no "休息仍无兜底"
280:has "$G/GuardService.java" "setFullScreenIntent(pi, true)" && ok "全屏通知带 fullScreenIntent" || no "后台起不了 Activity"
281:has "$G/GuardService.java" "postFullScreen" && ok "答题与休息共用全屏通道" || no "休息仍走普通通知"
282:! grep -q "startActivity(home)" "$G/GuardService.java" && ok "去掉无效的后台 startActivity(home)" || no "游戏场景仍靠失效的 HOME 跳转"
283:has "$G/QuizActivity.java" "force_rest" && ok "休息通知能真的打开休息页" || no "force_rest 是死参数"
285:has "$G/MainActivity.java" "showCrashIfAny" && ok "家长直接看到崩溃原因" || no "要翻菜单才看得到"
462:has "$G/MainActivity.java" "private boolean enterIfExempt()" && ok "豁免轻量放行方法存在" || no "缺 enterIfExempt"
463:python3 - "$G/MainActivity.java" <<'PYEND' && ok "豁免期内跳过 PIN 且不被冷却期拦" || no "豁免放行逻辑不对"
475:python3 - "$G/MainActivity.java" <<'PYEND' && ok "豁免放行不写冷却时间戳（避免自我封锁）" || no "豁免放行污染冷却期"
501:python3 - "$G/QuizActivity.java" "$G/GuardService.java" <<'PYEND' && ok "QuizActivity 停止标志+撤销轮询+配额判定+弹题去重齐全" || no "两 bug 修复点不全"
534:python3 - "$G/KidsHomeActivity.java" "$G/KidsRankActivity.java" <<'PYEND' && ok "档案空名不关弹窗+403重建档案+榜单空榜保留我的卡片" || no "4.1.8 三问题修复断言失败"
562:has "$G/GuardState.java" 'StatsStore.noteRound(ctx)' && ok "答题轮次写入本地归档" || no "addHistory 未记本地归档"
564:python3 - "$G/QuizActivity.java" "$G/QuizOverlay.java" <<'PYEND' && ok "两答题页都逐题归档作答" || no "逐题归档钩子不全"
572:has "$G/GuardState.java" 'noteAnswerForVoucher' && ok "连续答对发券逻辑存在" || no "缺 noteAnswerForVoucher"
573:has "$G/GuardState.java" 'static boolean useVoucher(Context ctx)' && ok "用券放行方法存在" || no "缺 useVoucher"
574:python3 - "$G/QuizActivity.java" "$G/QuizOverlay.java" <<'PYEND' && ok "答题页/悬浮窗都记录连对且提供用券入口" || no "免答券 UI 钩子不全"
586:python3 - "$G/MainActivity.java" <<'PYEND' && ok "家长端趋势周报入口+云端合并展示存在" || no "趋势周报入口缺"
596:python3 - "$G/MainActivity.java" <<'PYEND' && ok "趋势周报 Canvas 柱图+空状态提示存在" || no "趋势周报 Canvas UI 缺"
608:python3 - "$G/PostureBlockOverlay.java" "$G/PostureMonitor.java" "$G/DebugReceiver.java" <<'PYEND' && ok "坐直放行先摘窗口+抑制重建+取消恢复齐全" || no "坐直放行修复缺"
626:python3 - "$G/GuardState.java" "$G/GuardService.java" "$G/WindowLockOverlay.java" "$G/MainActivity.java" <<'PYEND' && ok "滚动窗口限制完整(记账+硬锁+家长放行+设置项)" || no "滚动窗口限制缺"
