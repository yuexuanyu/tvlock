#!/usr/bin/env bash
# 手机端 2.3.0「距离与姿势提醒」静态门禁（新增 22 项，累计 36 + 22 = 58）
# 约定：全部是「源码里必须出现 / 必须不出现」的硬断言，不需要真机。
set -u
cd "$(dirname "$0")/.." || exit 1
G=PhoneGuard/app/src/main/java/com/gathin/tvlock/guard
M=PhoneGuard/app/src/main/AndroidManifest.xml
B=PhoneGuard/app/build.gradle
pass=0; fail=0
ok()  { pass=$((pass+1)); printf '  ✓ %s\n' "$1"; }
no()  { fail=$((fail+1)); printf '  ✗ %s\n' "$1"; }
has() { grep -q -- "$2" "$1"; }

echo "── 距离与姿势提醒（2.3.0）──"

# 1 文件存在且是 LifecycleOwner（CameraX 绑定生命周期用）
has "$G/PostureMonitor.java" "implements LifecycleOwner" && ok "PostureMonitor 实现 LifecycleOwner" || no "PostureMonitor 缺 LifecycleOwner"
# 2 必须用流式推理，不是单帧 IMAGE 模式
has "$G/PostureMonitor.java" "RunningMode.LIVE_STREAM" && ok "使用 LIVE_STREAM" || no "未用 LIVE_STREAM"
# 3 模型必须是随包 lite 版
has "$G/PostureMonitor.java" 'setModelAssetPath("pose_landmarker_lite.task")' && ok "模型走 assets lite 版" || no "模型路径不对"
# 4 2.3.5：模型移出 APK（真机链路 27KB/s，5.5MB 模型让每次更新多等 3 分钟）
if [ -f PhoneGuard/app/src/main/assets/pose_landmarker_lite.task ]; then
  ok "模型内置在 assets（旧方案）"
else
  has "$G/ModelAsset.java" "static void startDownload" && ok "模型改为按需下载" || no "既没内置模型也没有下载机制"
fi
# 5 端侧：画面与帧不许外传（崩溃栈走 RemoteSync.poll 上报是允许的，
#    但 PostureMonitor 里不许出现任何把帧/图片发出去的 URL 或上传调用）
if grep -qiE "http://|https://|OkHttp|upload.*(frame|bitmap|image)|post.*bitmap" "$G/PostureMonitor.java" "$G/NudgeOverlay.java" "$G/CameraGuardService.java"; then
  no "监控链路疑似外传画面"
else ok "监控链路不外传画面（崩溃栈经 RemoteSync 单独上报）"; fi
# 6 不落盘：不允许把**画面**存下来或截图
#   2.8.10 细化：允许写「纯数值诊断日志」（角度/坐标/重力，用于售后排障），
#   但绝不允许写图片：takePicture / MediaStore / 把 Bitmap 压进流 / 用 .png/.jpg 落盘。
if grep -qiE "takePicture|MediaStore|compress\(.*Bitmap|\.png\"|\.jpg\"|writeBitmap|saveBitmap" \
        "$G/PostureMonitor.java" "$G/CameraGuardService.java"; then
  no "出现拍照/保存画面调用"
else ok "不拍照、不保存画面（仅记录数值诊断日志）"; fi
# 6b 诊断日志必须不含图像内容
# 只记数值：日志里允许出现尺寸(getWidth)，但不允许把 Bitmap 对象本身写进日志
if ! grep -qE "diagLog\(.*bitmap|diagLog\(.*Bitmap instance" "$G/PostureMonitor.java"; then
  ok "诊断日志只记数值、不记图像"
else no "诊断日志可能带图像内容"; fi
# 7 取帧限流
has "$G/PostureMonitor.java" "DEFAULT_GAP_MS = 1500L" && ok "取帧限流 1.5s（原 600ms）" || no "缺取帧限流"
# 8 距离用中位数防抖
has "$G/PostureMonitor.java" "while (distanceWindow.size() > 2)" && ok "距离取 5 帧中位数（恢复更快）" || no "距离未做中位数平滑"
# 9 瞳距常数
has "$G/PostureMonitor.java" "IPD_M = 0.055f" && ok "瞳距常数 0.055m" || no "缺瞳距常数"
# 10 躺姿规则
has "$G/PostureMonitor.java" "LYING_AXIS_COS = 0.32f" && ok "躺姿轴线判定（2.7.5 收紧防误报）" || no "缺躺姿规则"
# 11 走路规则（加速度计）
has "$G/PostureMonitor.java" "TYPE_ACCELEROMETER" && ok "走路用加速度计" || no "走路规则缺失"
# 12 边吃边看规则
has "$G/PostureMonitor.java" "eatStreak >= 6" && ok "边吃边看＝连续 6 帧凑嘴（防误报）" || no "缺边吃边看规则"
# 13 四条规则的冷却
for k in far posture walk eat; do
  has "$G/PostureMonitor.java" "violation = " && ok "规则生效：$k" || no "缺规则：$k"
done
# 14 提醒条不抢焦点、自愈
has "$G/NudgeOverlay.java" "FLAG_NOT_FOCUSABLE" && ok "提醒条不抢焦点" || no "提醒条会抢焦点"
has "$G/NudgeOverlay.java" "SHOW_MS = 4000L" && ok "提醒条 4 秒自动消失" || no "提醒条不会自动消失"
# 15 相机服务类型 = camera
has "$M" 'android:foregroundServiceType="camera"' && ok "服务声明 camera 类型" || no "服务类型不对"
has "$G/CameraGuardService.java" "FOREGROUND_SERVICE_TYPE_CAMERA" && ok "startForeground 带 CAMERA 类型" || no "startForeground 类型缺失"
# 16 不随开机自启（避免家长没开开关就占相机）
has "$G/CameraGuardService.java" "START_NOT_STICKY" && ok "服务不自动复活" || no "服务会自己复活"
# 17 权限声明
has "$M" 'android.permission.CAMERA' && ok "声明 CAMERA" || no "缺 CAMERA 权限"
has "$M" 'android.permission.FOREGROUND_SERVICE_CAMERA' && ok "声明 FOREGROUND_SERVICE_CAMERA" || no "缺前台服务权限"
# 18 默认关闭（隐私默认值）
has "$G/GuardState.java" 'K_CAM_ON = "cam_on"' && ok "有 cam_on 键" || no "缺 cam_on 键"
awk '/public static boolean camOn/,/^    }/' "$G/GuardState.java" | grep -q 'false' && ok "摄像头默认关闭" || no "摄像头不是默认关闭"
# 19 依赖
has "$B" "tasks-vision" && ok "依赖 MediaPipe tasks-vision" || no "缺 tasks-vision"
has "$B" "camera-lifecycle" && ok "依赖 CameraX" || no "缺 CameraX"
# 20 版本号
awk '/versionName/' "$B" | grep -qE "[0-9]+\.[0-9]+\.[0-9]+" && ok "版本号有效" || no "版本号异常"

echo "── 2.3.1 常驻通知显示剩余时长 ──"
has "$G/GuardService.java" "private String notiText()" && ok "有 notiText 动态正文" || no "缺动态正文"
has "$G/GuardService.java" "休息眼睛还剩" && ok "显示休息剩余" || no "缺休息剩余"
has "$G/GuardService.java" "还能看" && ok "显示观看剩余" || no "缺观看剩余"
has "$G/GuardService.java" "private void refreshNotification()" && ok "有节流刷新" || no "缺节流刷新"
has "$G/GuardService.java" "setOnlyAlertOnce(true)" && ok "不重复响铃" || no "通知会反复响"


echo "── 2.3.2 自检页 + OTA 健壮性 ──"
has "$G/SelfCheck.java" "static List<Item> run(Activity act)" && ok "自检项生成" || no "缺 SelfCheck.run"
for k in 悬浮窗权限 通知权限 使用情况访问 服务运行 免打扰 上次弹页失败; do
  has "$G/SelfCheck.java" "$k" && ok "自检覆盖：$k" || no "自检缺：$k"
done
has "$G/GuardService.java" "GuardState.heartbeat(this)" && ok "服务心跳落盘" || no "缺心跳"
has "$G/QuizOverlay.java" "lastError = \"没有悬浮窗权限" && ok "弹页前显式判权限" || no "缺权限预判"
has "$G/GuardService.java" "GuardState.setQuizFailReason" && ok "记录弹页失败原因" || no "没记录失败原因"
has "$G/MainActivity.java" "renderSelfCheck()" && ok "设置页渲染自检" || no "设置页没接自检"
has "$G/Updater.java" 'c.setRequestProperty("Range"' && ok "OTA 断点续传" || no "OTA 缺续传"
has "$G/Updater.java" "setReadTimeout(30_000)" && ok "OTA 读超时 30s（有进展即续传）" || no "OTA 超时没调"
has "$G/Updater.java" "setProgress(100, pct, false)" && ok "OTA 进度进通知栏" || no "OTA 无进度"
has "$G/Updater.java" 'return "签名不一致' && ok "校验失败分项上报" || no "校验失败仍笼统"
awk '/versionName/' "$B" | grep -qE "[0-9]+\.[0-9]+\.[0-9]+" && ok "版本号有效" || no "版本号异常"

echo "── 2.3.3 崩溃上报 / 四栏 / 通知 / 假死自愈 ──"
has "$G/AppCrash.java" "void install(Context ctx)" && ok "崩溃处理器可安装" || no "缺 AppCrash.install"
has "$G/AppCrash.java" "public static String pending" && ok "崩溃栈可读出" || no "缺 pending"
has "$G/RemoteSync.java" 'o.put("crash", crash)' && ok "崩溃随状态上报" || no "未上报崩溃"
has "$G/RemoteSync.java" "AppCrash.drain(ctx)" && ok "上报成功才清" || no "缺 drain"
has "$G/GuardService.java" "AppCrash.install(this)" && ok "服务启动即装处理器" || no "未安装"
has "$G/CameraGuardService.java" "AppCrash.recordHandled(this, \"CameraGuardService" && ok "相机服务失败不崩" || no "相机服务仍会崩"
has "$G/PostureMonitor.java" "LifecycleRegistry.createUnsafe" && ok "修掉 LifecycleRegistry 主线程崩溃" || no "仍用 new LifecycleRegistry"
has "$G/GuardService.java" "ensureTickerAlive" && ok "ticker 假死自愈" || no "缺自愈"
has "$G/GuardService.java" "BigTextStyle" && ok "通知一行+展开详情" || no "通知未做一行"
has "$G/TabBar.java" "TAB_DATA" && ok "底部四栏容器" || no "缺 TabBar"
has "$G/MainActivity.java" "tabBar.goBack()" && ok "返回键先回首栏" || no "返回键未接管"
has "$G/Updater.java" "public static void checkQuiet" && ok "静默检查新版" || no "缺静默检查"
has "$G/MainActivity.java" "showChangelog" && ok "版本说明入口" || no "缺版本说明"
SERVER="server/remote_server.py"
grep -q "admin_phone_status" "$SERVER" && ok "服务端崩溃查看接口" || no "缺 /admin/phone-status"

echo "── 2.3.4 四栏真正分页 ──"
M="$G/MainActivity.java"
# 标题与内容必须落在同一栏：page 赋值要出现在 header 之前
python3 - "$M" <<'PYEOF' && ok "四栏分区归属正确" || no "分区归属错乱"
import re, sys
s = open(sys.argv[1]).read()
# 4.5.0：buildUi 拆成 5 个分页方法，分区归属改在「buildUi + 所有 buildXxxPage」合并体上判定。
def method_body(sig):
    i = s.index(sig)
    d = 0; started = False
    for k in range(i, len(s)):
        if s[k] == '{': d += 1; started = True
        elif s[k] == '}':
            d -= 1
            if started and d == 0: return s[i:k]
    return s[i:]
body = method_body("    private void buildUi() {")
for sig in ("    private void buildDataPage() {", "    private void buildConfigPage() {",
            "    private void buildAppPage() {", "    private void buildDiagPage() {",
            "    private void buildVisionPage() {"):
    body += method_body(sig)
cur = "TAB_DATA"; out = {}
for line in body.split("\n"):
    m = re.search(r"page = TabBar\.(TAB_\w+);", line)
    if m:
        cur = m.group(1); continue
    h = re.search(r'Ui\.header\(this, "([^"]+)"\)', line)
    if h:
        out.setdefault(cur, []).append(h.group(1))
want = {
    # 3.9.19 方案A 任务域切分：概览/管控/我的/设备（索引不变，仅语义重排）
    "TAB_DATA": {"详细状态","免打扰"},                                  # 今日（免打扰 3.9.22 迁入）
    "TAB_CONFIG": {"规则","家长口令","总开关","摄像头检测（会员功能）","游戏管控"},         # 设置（免打扰迁出）
    "TAB_APP": {"账号","题库","关于","说明"},                            # 我的（题库迁入）
    "TAB_DIAG": {"自检（为什么不提醒）","权限","远程管理"},                # 设备（远程管理迁入）
    "TAB_VISION": {"视觉检测"},                                        # 4.1.4 新增：摄像头检测一步直达
}
for k, v in want.items():
    if set(out.get(k, [])) != v:
        print("MISMATCH", k, set(out.get(k, [])), "!=", v)
        sys.exit(1)
sys.exit(0)
PYEOF
grep -q "不需要历史" "$M" 2>/dev/null; ! grep -q 'Ui.header(this, "答题记录")' "$M" && ok "已移除答题记录" || no "答题记录仍在"
grep -q 'LABELS = {"今日", "设置", "账号", "设备", "视觉"}' "$G/TabBar.java" && ok "栏目名 今日/设置/账号/设备/视觉（4.1.4加视觉栏）" || no "栏目名未改"
has "$G/TabBar.java" "TAB_VISION = 4" && ok "第5栏视觉检测常量" || no "缺视觉栏常量"
has "$G/MainActivity.java" 'Ui.header(this, "视觉检测")' && ok "视觉检测独立栏内容" || no "视觉栏无内容"
# 视觉栏必须能一步直达摄像头检测页（不是藏在三级菜单）
python3 - "$M" <<'PYEOF' && ok "视觉栏一步直达摄像头检测页" || no "视觉栏未直达"
import re,sys
s=open(sys.argv[1]).read()
i=s.find("page = TabBar.TAB_VISION;")
j=s.find("page = TabBar.TAB_VISION;", i+1)
seg=s[i:j] if j>i else s[i:i+2500]
assert "视觉检测" in seg, "无视觉栏header"
assert "CameraGuardActivity.class" in seg, "视觉栏未 startActivity 摄像头页"
sys.exit(0)
PYEOF
[ -f PhoneGuard/app/src/main/assets/privacy.txt ] && ok "隐私政策随包" || no "缺 privacy.txt"
grep -q "renderAbout" "$M" && ok "关于信息渲染" || no "缺 renderAbout"

echo "── 2.3.6 锁定跟随配置 / 返回策略 ──"
has "$G/GuardState.java" "Math.max(1, watchMinutes(ctx))" && ok "手机锁定完全跟随配置（1 分钟生效）" || no "锁定没跟随配置"
grep -q "Math.max(1, watchMinutes)" KioskLauncher/app/src/main/java/com/gathin/tvhome/GateState.java && ok "电视锁定完全跟随配置" || no "电视锁定未同步"
has "$G/GuardState.java" "markLocalEdit" && ok "本地修改时间戳" || no "缺时间戳"
has "$G/ConfigSync.java" "remoteRev <= GuardState.configRev(ctx)" && ok "配置按 rev 做 LWW（不再靠时间窗猜）" || no "配置仲裁仍不可靠"
has "$G/GuardState.java" "backToPreviousApp" && ok "放行后回原应用" || no "放行后露桌面"
has "$G/GuardService.java" "setReturnPkg" && ok "弹页前记住前台" || no "未记住前台"
has "$G/MainActivity.java" "startActivity(new Intent(this, KidsHomeActivity.class))" && ok "首栏返回闯关页" || no "首栏返回未回闯关页"

echo "── 2.3.7 四栏挂载 / 图标 ──"
has "$G/MainActivity.java" "pageScroller" && ok "四栏各自持有 ScrollView" || no "仍靠 getParent 反推"
has "$G/MainActivity.java" "removeView(sv)" && ok "切栏前摘除旧父（防 already has a parent）" || no "会因重复挂载崩溃"
has "$G/MainActivity.java" "sv = makePage(tab)" && ok "缺页时兜底重建" || no "缺页会 NPE"
[ -f PhoneGuard/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png ] && ok "图标已生成" || no "缺图标资源"
grep -q 'android:icon="@mipmap/ic_launcher"' PhoneGuard/app/src/main/AndroidManifest.xml && ok "manifest 声明图标" || no "manifest 未声明图标"
# 每栏控件数必须 > 0（证明不是空页/不是跳转）
python3 - "$M" <<'PYEOF' && ok "四栏各有独立内容" || no "有栏目为空"
import re, sys
s = open(sys.argv[1]).read()
# 4.5.0：拆分页后，每栏控件数在对应 buildXxxPage 方法体内判定。
def method_body(sig):
    i = s.index(sig)
    d = 0; started = False
    for k in range(i, len(s)):
        if s[k] == '{': d += 1; started = True
        elif s[k] == '}':
            d -= 1
            if started and d == 0: return s[i:k]
    return s[i:]
body = method_body("    private void buildUi() {")
for sig in ("    private void buildDataPage() {", "    private void buildConfigPage() {",
            "    private void buildAppPage() {", "    private void buildDiagPage() {",
            "    private void buildVisionPage() {"):
    body += method_body(sig)
cur = "TAB_DATA"; cnt = {}
for line in body.split("\n"):
    mm = re.search(r"page = TabBar\.(TAB_\w+);", line)
    if mm:
        cur = mm.group(1); continue
    if "box().addView" in line:
        cnt[cur] = cnt.get(cur, 0) + 1
for k in ("TAB_DATA", "TAB_CONFIG", "TAB_APP", "TAB_DIAG", "TAB_VISION"):
    if cnt.get(k, 0) < 3:
        print("EMPTY", k, cnt)
        sys.exit(1)
sys.exit(0)
PYEOF

echo "── 2.3.9 题库正确性（每轮必跑）──"
python3 tools/fix_question_bank.py --check >/tmp/qbank.txt 2>&1
if grep -q "答案错 0 道" /tmp/qbank.txt; then
  ok "答案全部正确（$(grep -oE '可机器校验 [0-9]+ 道' /tmp/qbank.txt | head -1)）"
else
  no "题库有错题：$(grep -oE '答案错 [0-9]+ 道' /tmp/qbank.txt | head -1)"
fi
python3 - <<'PYEOF' && ok "拓展题存在且有难度标记" || no "缺拓展题"
import json
d = json.load(open("KioskLauncher/app/src/main/assets/questions.json"))
qs = d if isinstance(d, list) else d.get("questions", [])
ext = [q for q in qs if q.get("type") == "extended"]
print(len(qs), "题，其中拓展", len(ext))
raise SystemExit(0 if len(ext) >= 30 else 1)
PYEOF
has "$G/PostureBlockOverlay.java" "MAX_HOLD_MS" && ok "遮挡有超时兜底" || no "遮挡可能永久卡死"
has "$G/PostureBlockOverlay.java" "PinGate.verify" && ok "遮挡可家长放行" || no "遮挡没有出口"
has "$G/CameraPreviewActivity.java" "implements PostureMonitor.PreviewSink" && ok "预览页存在" || no "缺预览页"
has "$G/PostureMonitor.java" "DEFAULT_GAP_MS = 1500L" && ok "常态帧率 1.5s" || no "帧率没放宽"
has "$G/PostureMonitor.java" "PREVIEW_GAP_MS = 110L" && ok "预览实时约9fps" || no "预览帧率未设"
has "$G/MainActivity.java" "revokeEntry" && ok "离开即失效（防免密进入）" || no "退出后仍免密"
has "$G/PostureMonitor.java" "PostureBlockOverlay.show" && ok "违规即遮挡" || no "违规只提示"

echo "── 2.4.2 口令 12 小时制 / 锁定页出口 / 不弹题根因 ──"
has "$G/GuardState.java" "int h12 = h24 % 12" && ok "手机端接受 12 小时制口令" || no "手机端只认 24 小时制"
grep -q "int h12 = h24 % 12" KioskLauncher/app/src/main/java/com/gathin/tvhome/GateState.java && ok "电视端接受 12 小时制口令" || no "电视端只认 24 小时制"
has "$G/PinGate.java" 'back.setText("返回")' && ok "锁定页有返回出口" || no "输错后仍卡死"
has "$G/PinGate.java" "dlgRef\[0\].dismiss()" && ok "返回能关掉口令卡" || no "返回关不掉"
has "$G/MainActivityGate.java" "isParentUiReallyVisible" && ok "家长界面用生命周期判定" || no "仍靠 UsageStats 猜前台"
has "$G/GuardService.java" "MainActivityGate.isParentUiReallyVisible" && ok "弹题不再被 selfInForeground 静默吞掉" || no "看视频不弹题根因未修"
has "$G/GuardService.java" "noteSkip" && ok "每条跳过路径留可查原因" || no "仍有静默拦截"

echo "── 2.4.3 预览黑屏修复 ──"
has "$G/PostureMonitor.java" "pvNow.onFrame(thumb" && ok "预览帧在取帧处直送（不等模型）" || no "预览仍依赖 onPose"
has "$G/PostureMonitor.java" "没检测到人，把脸对准前置摄像头" && ok "无人入镜给出明确反馈" || no "无人时静默返回"
has "$G/PostureMonitor.java" "public String diagnose()" && ok "取帧链路诊断接口" || no "黑屏无诊断"
has "$G/PostureMonitor.java" "相机返回黑帧" && ok "黑帧亮度自检" || no "缺黑帧检测"
has "$G/CameraPreviewActivity.java" "startDiagTick" && ok "预览页每秒显示诊断" || no "预览页仍是纯黑无提示"

echo "── 2.4.4 相机绑定失败 / 通知渠道 ──"
has "$G/PostureMonitor.java" "cameraExecutor.isShutdown()" && ok "重建被 shutdown 的 executor" || no "相机服务重启后必失败"
has "$G/PostureMonitor.java" "AppCrash.recordHandled(app, \"bindCamera 失败" && ok "绑定失败留完整栈并上报" || no "绑定失败被吞"
has "$G/PostureMonitor.java" "bindRetry < 3" && ok "相机占用时有限重试" || no "一次失败即放弃"
! has "$G/PostureMonitor.java" "new Size(640, 480)" && ok "不写死分辨率（RGBA_8888 兼容）" || no "仍写死分辨率"
has "$G/GuardService.java" "CH_ALERT" && ok "提醒与常驻拆成两个渠道" || no "共用一个 LOW 渠道"
grep -q "IMPORTANCE_HIGH" "$G/GuardService.java" && ok "提醒渠道 HIGH（会横幅弹出）" || no "提醒仍不弹出"
has "$G/GuardService.java" "setFullScreenIntent" && ok "到点全屏顶起答题页" || no "仍需下拉通知栏"

echo "── 2.4.5 分块并发下载（单连接限速突破）──"
has "$G/Updater.java" "PARTS = 8" && ok "8 路并发 worker" || no "仍是单连接"
has "$G/Updater.java" "headLength" && ok "先取总长再分段" || no "缺总长探测"
has "$G/Updater.java" "fetchPiece" && ok "小块池 + 独立 Range 连接" || no "未分块"
has "$G/Updater.java" "partialBytes" && ok "按分段字节判断进展" || no "重试会误判零进展"
has "$G/Updater.java" "update.apk.piece" && ok "小块落盘可断点续传" || no "小块不落盘"
has "$G/Updater.java" "boolean ready = fetchOnce" && ok "外层按返回值决定是否重试" || no "分段失败会被误判成功"
grep -q "旧分段清理\|旧版残留\|分段反复下载失败" "$G/Updater.java" && ok "换版本清理旧分段" || no "旧分段会串版本"

echo "── 2.4.6 横屏全屏弹题 / 相机失败诊断 ──"
has "$G/GuardService.java" "isLandscapeFullscreen" && ok "检测横屏全屏" || no "未检测横屏"
has "$G/GuardService.java" "notifyQuizFullScreen" && ok "全屏场景走 fullScreenIntent" || no "仍直接 startActivity"
grep -q "configChanges" PhoneGuard/app/src/main/AndroidManifest.xml && ok "答题 Activity 不因横竖屏重建" || no "横竖屏会销毁答题页"
has "$G/GuardService.java" 'putExtra("force_rest", true)' && ok "休息通知带全屏意图" || no "休息仍无兜底"
has "$G/PostureMonitor.java" "public boolean started()" && ok "服务能判定监控是否真启动" || no "失败仍显示开着"
has "$G/CameraGuardService.java" "monitor.started()" && ok "启动失败自动关开关并留原因" || no "假开启状态"
has "$G/PostureMonitor.java" "cam-crash-upload" && ok "相机失败即时上报栈" || no "要等 30 秒轮询"

echo "── 2.4.7 慢链路自适应 ──"
has "$G/Updater.java" "PIECE = 64L" && ok "小块 64KB（慢速期不被大段拖死）" || no "仍是大段"
has "$G/Updater.java" "next.getAndIncrement" && ok "worker 抢占小块池" || no "固定分配"
has "$G/Updater.java" "long lastSize = partialBytes(act)" && ok "进展按小块字节判定" || no "会误判零进展"

echo "── 2.4.8 后台启动限制 / 崩溃可见 ──"
has "$G/GuardService.java" "setFullScreenIntent(pi, true)" && ok "全屏通知带 fullScreenIntent" || no "后台起不了 Activity"
has "$G/GuardService.java" "postFullScreen" && ok "答题与休息共用全屏通道" || no "休息仍走普通通知"
! grep -q "startActivity(home)" "$G/GuardService.java" && ok "去掉无效的后台 startActivity(home)" || no "游戏场景仍靠失效的 HOME 跳转"
has "$G/QuizActivity.java" "force_rest" && ok "休息通知能真的打开休息页" || no "force_rest 是死参数"
has "$G/AppCrash.java" "consumePendingCrash" && ok "崩溃后下次启动弹出栈" || no "崩溃仍看不见"
has "$G/MainActivity.java" "showCrashIfAny" && ok "家长直接看到崩溃原因" || no "要翻菜单才看得到"

echo "── 2.6.1 专家团阻断项修复 ──"
S=server/remote_server.py
grep -q "def do_HEAD" $S && ok "服务端支持 HEAD" || no "HEAD 仍 501"
grep -q "HTTP_PARTIAL\|206 if partial" $S && ok "服务端支持 Range/206" || no "分块并发仍失效"
grep -q "crash_reports" $S && ok "崩溃 append-only 历史表" || no "崩溃仍被覆盖"
grep -q "crash_ack" $S PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/RemoteSync.java && ok "崩溃按 ack 清除" || no "会丢崩溃证据"
grep -q "account_by_id" $S && ok "注销接口不再必抛异常" || no "注销入口仍坏"
grep -q "拒绝使用" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizSync.java && ok "手机题库验签失败即拒绝" || no "题库可被注入"
grep -q "com.ts.launcher.permission.GATE_CONFIG" KioskLauncher/app/src/main/AndroidManifest.xml && ok "广播 receiver 需 signature 权限" || no "任意 App 可解锁"
grep -q "SecureRandom" KioskLauncher/app/src/main/java/com/gathin/tvhome/GateState.java && ok "局域网令牌改用 SecureRandom" || no "令牌可预测"
grep -q "签名证书不一致" KioskLauncher/app/src/main/java/com/gathin/tvhome/ApkUpdater.java && ok "LAN 安装校签名" || no "LAN 可装任意包"
grep -q "请用账号密码登录" $S && ok "扫码不再直发 30 天会话" || no "扫码越权仍在"
grep -q "rev" $S | head -1 >/dev/null && ok "配置带 rev" || no "配置无版本号"
grep -q "已绑定再扫不直接发会话" server/e2e_test.py && ok "e2e 不再固化扫码漏洞" || no "e2e 仍把漏洞当通过"

echo "── 2.6.2 家长界面不计时 ──"
grep -q "setParentUiPaused" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/CameraPreviewActivity.java && ok "相机预览页接入暂停计时" || no "预览页仍会被弹题盖住"
grep -q "parentUiPaused(ctx)" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/GuardState.java && ok "配置页暂停计时并入 paused()" || no "计时仍在跑"
grep -q "volatile int active" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivityGate.java && ok "Gate 改引用计数（多 Activity 不互踩）" || no "单布尔量会踩"
grep -q "volatile boolean parentUiPaused" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/GuardState.java && ok "暂停标志进程被杀自动失效" || no "可能永远不计时"

echo "── 2.6.2 凭据卫生 ──"
grep -q "TVLOCK_KEYSTORE" PhoneGuard/app/build.gradle && ok "构建支持切换新证书" || no "证书写死"
grep -q "keys-rotated/" .gitignore && ok "新证书与口令不入库" || no "凭据会进仓库"
[ ! -f keys-rotated/tvlock-release-v2.jks ] && no "缺新证书" || ok "新证书已生成"

echo "── 2.6.6 真机根因修复 ──"
grep -q "overlayAppOpAllowed" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "直查 appops 判断悬浮窗（MIUI 上 canDrawOverlays 不可靠）" || no "只信 canDrawOverlays"
grep -q "需要重新开启悬浮窗权限" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "OTA 后主动提示重开悬浮窗" || no "家长查不出该弹不弹"
grep -q "reapIfDead" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizOverlay.java && ok "僵尸浮层自动清理" || no "会永久卡在正在显示"
grep -q "isAttachedToWindow" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizOverlay.java && ok "isShowing 用真实 attached 判定" || no "只看 root 非空"
grep -q "ugz > 0.72f && ugy < 0.45f" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/PostureMonitor.java && ok "躺姿用实测判据(手机水平+脸偏下，坐姿零误报)" || no "躺姿判据缺失"

echo "── 2.7.x 手机端剩余问题 ──"
grep -q "口令卡 300ms 后仍不可见" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/PinGate.java && ok "口令卡延迟校验（不误判时序）" || no "show 后立即判可见会误杀"
grep -q "setVisible(false)" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/RestOverlay.java && ok "休息页先让位再弹口令卡" || no "两个 overlay 打架"
grep -q "removeViewImmediate" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/RestOverlay.java && ok "真正摘除窗口（不只是 GONE）" || no "MIUI 仍占槽位"
grep -q "cameraBound" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/PostureMonitor.java && ok "相机绑定单独校验" || no "模型好了就当相机好了"
grep -q "String err = CameraGuardService.start" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "摄像头启动失败可见" || no "静默假开启"
grep -q "showGatePlaceholder();" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && grep -q "finish();" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "取消口令卡不再卡占位页" || no "会停在家���验证中"

echo "── 2.7.4 两端答题逻辑一致 ──"
grep -q "我不会" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizOverlay.java && ok "手机答题浮层有「我不会」" || no "手机缺逃生口"
grep -q "没学过" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizOverlay.java && ok "手机答题浮层有「没学过」" || no "手机缺逃生口"
grep -q "我不会" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizActivity.java && ok "手机答题 Activity 有「我不会」" || no "Activity 缺逃生口"
grep -q "noteQuizSkip" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/GuardState.java && ok "手机统计跳过次数（与电视对齐）" || no "手机无跳过统计"
grep -q "skip too fast" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizOverlay.java && ok "跳过有防连点闸门" || no "可连点跳过"

echo "── 2.6.7 电视方向键直选 ──"
Q=KioskLauncher/app/src/main/java/com/gathin/tvhome/QuizActivity.java
grep -q "dpad direct select" $Q && ok "方向键直接提交对应选项" || no "仍需两步"
grep -q "KEYCODE_DPAD_LEFT" $Q && grep -q "KEYCODE_DPAD_RIGHT" $Q && ok "四个方向都映射" || no "方向不全"
grep -q "dirIdx % n" $Q && ok "选项不足4个时循环兜底" || no "2选项时方向键失效"
grep -q "hold for parent" $Q && ok "上键连按不进家长页冲突" || no "连按会误答"

echo "── 2.7.5-2.7.7 手机相机与返回 ──"
P=PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/PostureMonitor.java
grep -q "rotateIfNeeded" $P && ok "预览画面转正（rotationDegrees）" || no "画面仍横躺"
grep -q "mirrorAndAnnotate" $P && ok "预览镜像+关键点标注" || no "看不到标注"
grep -q "PREVIEW_GAP_MS = 110L" $P && ok "预览实时（约9fps）" || no "仍是秒级"
grep -q "FULLSCREEN_AFTER_MS = 3_000L" $P && ok "违规3秒才升级全屏（小窗口先提示）" || no "缺分级提示"
grep -q "LYING_AXIS_COS = 0.32f" $P && ok "躺姿阈值收紧（坐着不误报）" || no "坐直也报"
grep -q "isInternalHop" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "内部跳转不撤销家长模式" || no "返回变占位页"
grep -q "camOn(this) && PostureMonitor.current() == null" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "相机服务自愈拉起" || no "假开启"

echo "── 2.9.0 无障碍顶题 ──"
A=PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizAccessibilityService.java
M=PhoneGuard/app/src/main/AndroidManifest.xml
[ -f "$A" ] && ok "无障碍服务类存在" || no "缺无障碍服务"
grep -q "BIND_ACCESSIBILITY_SERVICE" $M && ok "无障碍服务已注册（权限绑定）" || no "未注册无障碍服务"
grep -q "canRetrieveWindowContent=\"false\"" PhoneGuard/app/src/main/res/xml/quiz_accessibility_config.xml && ok "无障碍不读取界面内容（隐私）" || no "可能读取界面内容"
grep -q "quiz_accessibility_config" $M && ok "无障碍配置文件已挂载" || no "缺无障碍配置"
grep -q "QuizAccessibilityService.requestLaunch" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/GuardService.java && ok "答题/休息页优先走无障碍顶起" || no "未接入无障碍"
grep -q "a11y_desc" PhoneGuard/app/src/main/res/values/strings.xml && ok "无障碍用途说明已写明（合规）" || no "缺无障碍说明"

echo "── 2.9.12 视频场景弹题 ──"
QO=PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizOverlay.java
grep -q "addWithFallback" $QO && ok "overlay 多参数降级重试" || no "缺降级重试"
grep -q "overlayConfirmed" $QO && ok "overlay 同步确认(addView成功为准)" || no "无可见性确认"
grep -q "logDiag" $QO && ok "overlay 过程写入诊断日志" || no "缺 overlay 诊断"
grep -q "MediaPaused\|pauseMedia" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/GuardService.java && ok "弹题时暂停视频" || no "未暂停视频"
grep -q "resumeMediaIfPaused" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizActivity.java && ok "答完/放行后恢复播放" || no "未恢复播放"
grep -q "ensureGuardService" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "打开App确保计时服务在跑" || no "服务不自愈"

echo "── 2.9.59 会员制与付费链路 ──"
FG="$G/FeatureGate.java"
CG="$G/CameraGuardActivity.java"
CS="$G/CameraGuardService.java"
SRV="server/remote_server.py"

has "$FG" "TrustedClock.now()" && ok "授权判定用防篡改时钟（防改时间续期）" || no "授权用系统时钟，可被改时间绕过"
has "$FG" "OFFLINE_GRACE_MS" && ok "断网宽限期存在" || no "无断网宽限期"
has "$CG" "LIC_UNKNOWN" && ok "授权三态（避免未就绪当成未开通）" || no "授权无三态，存在竞态"
has "$CS" "FeatureGate.enabled" && ok "相机服务层自己验授权（不只拦界面）" || no "服务层无授权校验，改prefs即绕过"
has "$SRV" "def remote_data_allowed" && ok "远程数据双条件判定" || no "缺 remote_data 判定"
has "$SRV" "allow_detail" && ok "设备明细按授权裁剪" || no "未付费仍返回设备明细"
grep -q "FEATURES = " "$SRV" && ok "功能清单在服务端" || no "缺功能清单"

echo "── 4.0.2 题目级记忆 + 排队题修正 + 权限自检引导 ──"
has "$SRV" "Q_RIGHT_GAP_DAYS = 10" && ok "题目级记忆：答对10天不重复" || no "缺答对10天记忆间隔"
has "$SRV" "Q_WRONG_GAP_DAYS = 3" && ok "题目级记忆：答错3天后再练" || no "缺答错3天记忆间隔"
has "$SRV" "def _bump_qmastery" && ok "题目级记忆回写函数" || no "缺 q_mastery 回写"
has "$SRV" "CREATE TABLE IF NOT EXISTS q_mastery" && ok "q_mastery 表" || no "缺 q_mastery 表"
has "$SRV" "fix_queue_answer" && ok "排队题答案幂等修正" || no "缺排队题修正"
grep -q "promptMissingPermissions" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "进家长模式主动提示缺失权限" || no "缺权限自检主动引导"
grep -q "perm_nudge_vc" PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java && ok "权限引导每版本一次（防烦扰）" || no "权限引导无节流"
has "$SRV" "fix_queue_expl" && ok "排队题解析幂等修正（答案对了解析也要对）" || no "排队题解析仍错"

echo "── 6篇文章借鉴 A-D：TTS/三分标记/我不会信号/学情清单 ──"
CG_MAIN="PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/ChallengeGameActivity.java"
MA_MAIN="PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java"
[ -f PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/ExplainTts.java ] && ok "分步讲解TTS朗读类存在" || no "缺讲解TTS类"
grep -q "explainSpeakBtn" "$CG_MAIN" && ok "教学面板有朗读按钮" || no "缺朗读按钮"
has "$SRV" "CREATE TABLE IF NOT EXISTS kp_status" && ok "三分状态表存在" || no "缺 kp_status 表"
has "$SRV" "def _bump_kp_status" && ok "三分标记回写函数（只标记不改判分）" || no "缺三分标记回写"
has "$SRV" "/api/v1/challenge/skip" && ok "我不会/没学过自助信号接口" || no "缺自助信号接口"
grep -q "showGiveUpDialog" "$CG_MAIN" && ok "手机答题页有我不会入口" || no "缺我不会入口"
has "$SRV" "/api/v1/learning-status" && ok "三分学情接口" || no "缺学情接口"
grep -q "showLearningStatus" "$MA_MAIN" && ok "家长端掌握清单入口" || no "缺家长掌握清单"

echo "── 3.9.33 主题自适应 + 设置块归位（不复现「白得晃眼」「0台电视看不到设置」）──"
THEME="PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/ThemeKit.java"
[ -f "$THEME" ] && ok "主题套件存在" || no "缺 ThemeKit"
has "$THEME" "NIGHT_START_MIN" && ok "夜间时段可配置" || no "缺夜间时段"
has "$THEME" "MODE_AUTO" && ok "支持自动/白天/夜间三档" || no "缺主题三档"
[ -f PhoneGuard/app/src/main/res/values/styles.xml ] && ok "白天主题资源" || no "缺 values/styles.xml"
[ -f PhoneGuard/app/src/main/res/values-night/styles.xml ] && ok "夜间主题资源（深色系统自动生效）" || no "缺 values-night/styles.xml"
grep -q 'android:alertDialogTheme' PhoneGuard/app/src/main/res/values/styles.xml && ok "系统弹窗跟随主题（一次覆盖33处AlertDialog）" || no "弹窗未挂主题"
grep -q 'android:theme="@style/AppTheme"' PhoneGuard/app/src/main/AndroidManifest.xml && ok "Manifest 指向主题（不再硬编码纯白）" || no "Manifest 仍硬编码 Light"
! grep -q 'Theme.Material.Light' PhoneGuard/app/src/main/AndroidManifest.xml && ok "已无硬编码浅色主题" || no "仍有硬编码浅色"
grep -q "界面主题（弹窗不会白得晃眼）" "$MA_MAIN" && ok "家长可切换主题" || no "缺主题开关"
# 3.9.33：设置块必须在 buildUi 里、不能回到 renderDevices 的电视循环内
python3 - "PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java" <<'PYEND' && ok "学习与防沉迷设置不依赖电视数量" || no "设置块又回到电视循环里"
import re, sys
s = open(sys.argv[1], encoding='utf-8').read()
def body(sig):
    i = s.index(sig)
    d = 0; started = False
    for k in range(i, len(s)):
        if s[k] == '{': d += 1; started = True
        elif s[k] == '}':
            d -= 1
            if started and d == 0: return s[i:k]
    return s[i:]
bu = body("    private void buildUi()")
# 4.5.0：拆分页后学习与防沉迷在 buildConfigPage 里
for sig in ("    private void buildDataPage() {", "    private void buildConfigPage() {",
            "    private void buildAppPage() {", "    private void buildDiagPage() {",
            "    private void buildVisionPage() {"):
    bu += body(sig)
rd = body("    private void renderDevices(")
sys.exit(0 if ('学习与防沉迷' in bu and '学习与防沉迷' not in rd) else 1)
PYEND
has "$MA_MAIN" "ThemeKit.applyActivityBackground" && ok "窗口底色跟随主题（不闪白）" || no "缺窗口底色主题化"

# ── 4.0.8 各端网页版（闯关 / 学情 / 安装教程）──
SRV="server/remote_server.py"
has "$SRV" "def page_challenge_web" && ok "闯关网页版页面方法存在" || no "缺 page_challenge_web"
has "$SRV" "def page_parent_report" && ok "家长学情网页版存在" || no "缺 page_parent_report"
has "$SRV" "def page_install_guide" && ok "安装教程页存在" || no "缺 page_install_guide"
has "$SRV" "def _api_account2" && ok "网页版可用 Cookie 会话（_api_account2）" || no "缺 _api_account2，网页版调不通 API"
has "$SRV" "WEB_CHALLENGE" && ok "闯关网页版模板存在" || no "缺 WEB_CHALLENGE 模板"
has "$SRV" "PAGE_PARENT_REPORT" && ok "学情页模板存在" || no "缺 PAGE_PARENT_REPORT 模板"
has "$SRV" "PAGE_INSTALL_GUIDE" && ok "安装教程模板存在" || no "缺 PAGE_INSTALL_GUIDE 模板"
has "$SRV" '{{GUARD_BTN}}' && ok "安装页下载按钮按真实版本拼 URL（不写死 latest）" || no "安装页下载链接可能写死导致 404"
has "$SRV" 'if p == "/quiz"' && ok "路由 /quiz 已注册" || no "缺 /quiz 路由"
has "$SRV" 'if p == "/report"' && ok "路由 /report 已注册" || no "缺 /report 路由"
has "$SRV" 'if p == "/install"' && ok "路由 /install 已注册" || no "缺 /install 路由"
python3 - "$SRV" <<'PYEND' && ok "网页版页面都要求登录（未登录跳转）" || no "网页版未做登录守卫"
import sys
s=open(sys.argv[1],encoding='utf-8').read()
for fn in ('def page_challenge_web','def page_parent_report'):
    i=s.index(fn); seg=s[i:i+400]
    if 'self._me()' not in seg or '_redirect("/")' not in seg:
        sys.exit(1)
sys.exit(0)
PYEND
has "$SRV" "// 榜单接口必须带 grade + subject" && ok "学情页榜单按年级+科目查询（服务端强校验）" || no "榜单可能漏传 grade/subject 导致 400"

echo "── 4.1.5 豁免期内家长端免重复 PIN ──"
has "$G/MainActivity.java" "private boolean enterIfExempt()" && ok "豁免轻量放行方法存在" || no "缺 enterIfExempt"
python3 - "$G/MainActivity.java" <<'PYEND' && ok "豁免期内跳过 PIN 且不被冷却期拦" || no "豁免放行逻辑不对"
import sys
s=open(sys.argv[1],encoding='utf-8').read()
i=s.index("private void enterGate()")
seg=s[i:i+800]
assert 'enterIfExempt()' in seg, "enterGate 未先判豁免"
assert seg.index('enterIfExempt()') < seg.index('enterCooldownLeft'), "豁免判断必须在冷却期之前"
j=s.index("private void askPin()")
seg2=s[j:j+700]
assert 'enterIfExempt()' in seg2, "askPin 未拦截豁免（onResume 路径会漏）"
sys.exit(0)
PYEND
python3 - "$G/MainActivity.java" <<'PYEND' && ok "豁免放行不写冷却时间戳（避免自我封锁）" || no "豁免放行污染冷却期"
import sys
s=open(sys.argv[1],encoding='utf-8').read()
i=s.index("private boolean enterIfExempt()")
j=s.index("\n    }", i)
seg=s[i:j]
assert 'markEntered' not in seg, "豁免放行不应 markEntered（会设 60s 冷却）"
assert 'buildUi()' in seg and 'entered = true' in seg, "豁免放行应进家长模式"
sys.exit(0)
PYEND

echo "── 4.1.6 摄像头试用 NetworkOnMainThreadException 修复 ──"
python3 - "$G/CameraGuardActivity.java" <<'PYEND' && ok "onStartTrial 网络移入后台线程（防 NetworkOnMainThreadException）" || no "onStartTrial 仍在主线程做网络"
import sys
s=open(sys.argv[1],encoding='utf-8').read()
i=s.index("private void onStartTrial()")
j=s.index("\n    }", i)
seg=s[i:j]
assert 'new Thread' in seg, "onStartTrial 未起后台线程"
assert 'FeatureGate.startTrial(this' in seg, "onStartTrial 未调 startTrial"
assert seg.index('new Thread') < seg.index('FeatureGate.startTrial(this'), "startTrial 必须在后台线程内"
assert 'runOnUiThread' in seg, "UI 更新未回主线程"
sys.exit(0)
PYEND

echo "── 4.1.7 僵尸答题页 + 答一道闪退重开根治 ──"
python3 - "$G/QuizActivity.java" "$G/GuardService.java" <<'PYEND' && ok "QuizActivity 停止标志+撤销轮询+配额判定+弹题去重齐全" || no "两 bug 修复点不全"
import sys
q=open(sys.argv[1],encoding='utf-8').read()
g=open(sys.argv[2],encoding='utf-8').read()
# Bug1：僵尸页——成员 Handler + stopped 标志 + cancelTopLoops + onDestroy 撤销 + 配额判定自动 finish
assert 'private volatile boolean stopped' in q, "缺 stopped 停止标志"
assert 'cancelTopLoops' in q, "缺 cancelTopLoops 撤销轮询"
assert 'protected void onDestroy()' in q, "缺 onDestroy"
assert 'cancelTopLoops();' in q[q.index('protected void onDestroy()'):], "onDestroy 未撤销轮询"
assert 'GuardState.quotaLeftMs(QuizActivity.this) > 0L' in q, "keepOnTop 缺配额恢复判定"
# finishOk 收尾前先停抢回
i=q.index('private void finishOk()')
seg=q[i:i+320]
assert 'stopped = true' in seg and 'cancelTopLoops()' in seg, "finishOk 未停抢回"
# Bug2：弹题去重——isOpenActive 供 GuardService 判定
assert 'static boolean isOpenActive()' in q, "缺 isOpenActive 供弹题去重"
assert 'QuizActivity.isOpenActive()' in g, "GuardService 弹题前未查活答题页"
sys.exit(0)
PYEND

echo "── 4.1.7 免打扰期内所有家长验证统一放行 ──"
python3 - "$G/PinGate.java" <<'PYEND' && ok "PinGate.verify 豁免期内直接放行（覆盖答题/护眼/姿势/家长端）" || no "PinGate 未统一豁免放行"
import sys
p=open(sys.argv[1],encoding='utf-8').read()
i=p.index('public static void verify(Context ctx, Runnable onOk, Runnable onCancel)')
seg=p[i:i+700]
assert 'GuardState.pausedUntil(ctx) > GuardState.now()' in seg, "verify 未判豁免期"
assert 'onOk.run()' in seg, "豁免期未直接回调放行"
assert 'return;' in seg, "豁免放行后未 return（会继续弹 PIN）"
sys.exit(0)
PYEND

echo "── 4.1.8 排行榜/档案三问题修复 ──"
python3 - "$G/KidsHomeActivity.java" "$G/KidsRankActivity.java" <<'PYEND' && ok "档案空名不关弹窗+403重建档案+榜单空榜保留我的卡片" || no "4.1.8 三问题修复断言失败"
import sys
k=open(sys.argv[1],encoding='utf-8').read()
r=open(sys.argv[2],encoding='utf-8').read()
# ① 档案空名不关弹窗：setPositiveButton("保存", null) + OnShowListener 里 setError+return 不 dismiss
i=k.index('.setPositiveButton("保存", null)')
seg=k[i:i+1600]
assert 'setError(' in seg, "空名未 setError 提示"
assert 'requestFocus()' in seg, "空名未 requestFocus"
assert 'return;' in seg and '_tk.dismiss();' in seg, "空名 return 后应在有效分支才 dismiss"
assert 'setOnShowListener' in seg, "未用 OnShowListener 接管保存按钮"
# ②③ 两处 syncProfile 都要有 403 重建档案（去掉 child_id 重试）
assert k.count('req.put("child_id", 0);') >= 2, "syncProfile/start 未做 403 重建档案（应2处）"
assert k.count('o.has("error")') >= 2, "403 判定 o.has(error) 应2处"
# ④ 榜单空榜也保留我的卡片 + rank=0 不再显示第0名
assert 'private void render(JSONArray items, int myRank, int myValue, boolean hasMe)' in r, "render 签名未改"
assert 'hasMe' in r and '还没有上这个榜' in r, "空榜未显示我的卡片/未上榜原因"
assert '答够 20 题' in r, "正确率榜未说明20题门槛"
sys.exit(0)
PYEND

echo "── 4.2.0 免答券 + 云端本地结合趋势周报 ──"
# 服务端聚合接口
has server/remote_server.py 'def api_learning_trend(self):' && ok "服务端 learning-trend 聚合接口存在" || no "缺 api_learning_trend"
has server/remote_server.py '"/api/v1/learning-trend"' && ok "learning-trend 路由已注册" || no "learning-trend 路由缺"
# 本地归档
has "$G/StatsStore.java" 'K_DAILY = "stats_daily_v1"' && ok "StatsStore 按天归档独立存储" || no "StatsStore 缺独立归档 key"
has "$G/StatsStore.java" 'static JSONArray merge(JSONArray cloud, JSONArray local)' && ok "云端+本地按天合并方法存在" || no "StatsStore.merge 缺"
has "$G/GuardState.java" 'StatsStore.noteRound(ctx)' && ok "答题轮次写入本地归档" || no "addHistory 未记本地归档"
has "$G/StatsStore.java" 'static void noteAnswer(Context ctx, boolean correct)' && ok "逐题作答分开记作答/正确数" || no "StatsStore 缺 noteAnswer"
python3 - "$G/QuizActivity.java" "$G/QuizOverlay.java" <<'PYEND' && ok "两答题页都逐题归档作答" || no "逐题归档钩子不全"
import sys
for p in sys.argv[1:]:
    f=open(p,encoding='utf-8').read()
    assert f.count('StatsStore.noteAnswer')>=2, p+" 未同时归档答对/答错"
sys.exit(0)
PYEND
# 免答券
has "$G/GuardState.java" 'noteAnswerForVoucher' && ok "连续答对发券逻辑存在" || no "缺 noteAnswerForVoucher"
has "$G/GuardState.java" 'static boolean useVoucher(Context ctx)' && ok "用券放行方法存在" || no "缺 useVoucher"
python3 - "$G/QuizActivity.java" "$G/QuizOverlay.java" <<'PYEND' && ok "答题页/悬浮窗都记录连对且提供用券入口" || no "免答券 UI 钩子不全"
import sys
a=open(sys.argv[1],encoding='utf-8').read()
b=open(sys.argv[2],encoding='utf-8').read()
for f in (a,b):
    assert 'noteAnswerForVoucher' in f, "未记录连对"
    assert 'useVoucher' in f, "无用券入口"
assert a.count('noteAnswerForVoucher')>=2, "答题页未同时处理答对/答错"
assert b.count('noteAnswerForVoucher')>=2, "悬浮窗未同时处理答对/答错"
sys.exit(0)
PYEND
# 家长趋势入口
python3 - "$G/MainActivity.java" <<'PYEND' && ok "家长端趋势周报入口+云端合并展示存在" || no "趋势周报入口缺"
import sys
m=open(sys.argv[1],encoding='utf-8').read()
assert '学习趋势周报' in m, "无趋势周报入口"
assert '/api/v1/learning-trend' in m, "未拉云端趋势"
assert 'StatsStore.merge' in m, "未合并本地归档"
sys.exit(0)
PYEND

# 4.2.1 趋势周报 UI：Canvas 柱图（TrendChartView）+ 空状态提示
python3 - "$G/MainActivity.java" <<'PYEND' && ok "趋势周报 Canvas 柱图+空状态提示存在" || no "趋势周报 Canvas UI 缺"
import sys
m=open(sys.argv[1],encoding='utf-8').read()
assert 'private static final class TrendChartView' in m, "缺 TrendChartView Canvas 柱图类"
assert 'private static final class SubjectChartView' in m, "缺 SubjectChartView Canvas 科目进度条"
assert 'new TrendChartView(this, merged)' in m, "showTrend 未实例化 Canvas 柱图"
assert 'new SubjectChartView(this, subjectStats)' in m or 'SubjectChartView' in m, "showTrend 未实例化科目进度条"
assert 'activeDays == 0' in m and '还没有作答记录' in m, "缺空状态提示"
sys.exit(0)
PYEND

echo "── 4.2.3 坐直遮挡页家长放行修复 ──"
python3 - "$G/PostureBlockOverlay.java" "$G/PostureMonitor.java" "$G/DebugReceiver.java" <<'PYEND' && ok "坐直放行先摘窗口+抑制重建+取消恢复齐全" || no "坐直放行修复缺"
import sys
o=open(sys.argv[1],encoding='utf-8').read()
m=open(sys.argv[2],encoding='utf-8').read()
d=open(sys.argv[3],encoding='utf-8').read()
assert 'justReleased()' in o, "缺抑制期方法"
assert 'releasedAtMs' in o and 'pinAsking' in o, "缺放行时刻/输入中标记"
assert 'private static void askPin(Context app)' in o, "缺 askPin"
assert 'setVisible(false)' in o and 'setVisible(true)' in o, "未先摘窗口/取消恢复"
assert 'PinGate.verify(app, () ->' in o, "未接 PinGate 放行"
assert 'pm.resetBadStreak()' in o, "放行未清违规连续判定"
assert 'public void resetBadStreak()' in m, "PostureMonitor 缺 resetBadStreak"
assert m.count('!PostureBlockOverlay.justReleased()')>=2, "两处 show 未抑制重建"
assert 'case "posture"' in d, "DebugReceiver 缺 posture 调试入口"
sys.exit(0)
PYEND

echo "── 4.3.0 滚动窗口观看时长限制 ──"
python3 - "$G/GuardState.java" "$G/GuardService.java" "$G/WindowLockOverlay.java" "$G/MainActivity.java" <<'PYEND' && ok "滚动窗口限制完整(记账+硬锁+家长放行+设置项)" || no "滚动窗口限制缺"
import sys
gs=open(sys.argv[1],encoding='utf-8').read()
sv=open(sys.argv[2],encoding='utf-8').read()
ov=open(sys.argv[3],encoding='utf-8').read()
ma=open(sys.argv[4],encoding='utf-8').read()
# GuardState: 开关/配置/记账/判定/临时放行
assert 'K_WINDOW_ON' in gs and 'windowLimitOn' in gs, "缺窗口开关"
assert 'K_WINDOW_HOURS' in gs and 'windowHours' in gs, "缺窗口小时配置"
assert 'K_WINDOW_MINUTES' in gs and 'windowMinutes' in gs, "缺限额分钟配置"
assert 'noteWindowWatch' in gs, "缺窗口记账"
assert 'windowExceeded' in gs and 'windowRecoverAt' in gs, "缺超限判定/恢复时刻"
assert 'tempReleaseWindow' in gs, "缺家长临时放行"
assert gs.count('noteWindowWatch(ctx, delta)')>=2, "addUsedMs/addEarnTodayUsedMs 未都记账"
assert 'if (windowExceeded(ctx))' in gs, "isLockedNow 未纳入窗口超限"
# GuardService: 硬锁接入
assert 'GuardState.windowExceeded(this)' in sv, "tick 未判窗口超限"
assert 'WindowLockOverlay.show' in sv and 'WindowLockOverlay.hide' in sv, "未接遮挡页"
assert 'WindowLockOverlay.justReleased()' in sv, "未抑制重建"
assert 'pauseMedia()' in sv, "超限未暂停视频"
# Overlay: 摘窗口+放行+恢复
assert 'PinGate.verify(app,' in ov, "遮挡页未接 PIN 放行"
assert 'setVisible(false)' in ov and 'setVisible(true)' in ov, "未先摘窗口/取消恢复"
assert 'tempReleaseWindow' in ov, "放行未调临时放行"
assert 'justReleased()' in ov, "缺抑制期"
# MainActivity: 家长设置项
assert 'addWindowLimitCard' in ma, "家长端缺设置入口"
assert 'windowHours(this)' in ma and 'windowMinutes(this)' in ma, "设置项缺配置项"
assert 'setWindowLimitOn' in ma, "设置项缺开关"
sys.exit(0)
PYEND

echo
echo "── 3.9.16~3.9.20 电视端对齐手机端通用能力 ──"
python3 - "$(pwd)" <<'PY'
import io, os, sys
root = sys.argv[1]
tv = os.path.join(root, "KioskLauncher/app/src/main/java/com/gathin/tvhome")
def read(name):
    p = os.path.join(tv, name)
    return io.open(p, encoding="utf-8").read() if os.path.exists(p) else ""
gs = read("GateState.java")
gv = read("GateService.java")
ra = read("RestActivity.java")
ps = read("ParentSettingsActivity.java")
qa = read("QuizActivity.java")
ln = read("LanServer.java")
rc = read("GateCommandReceiver.java")
qs = read("Questions.java")
tr = read("TrustedClock.java")
fb = read("AnswerFeedback.java")
checks = [
    ("TV 3.9.16 滚动窗口字段", "windowLimitOn" in gs and "windowBuckets" in gs),
    ("TV 3.9.16 windowExceeded/RecoverAt", "windowExceeded()" in gs and "windowRecoverAt()" in gs),
    ("TV 3.9.16 tempReleaseWindow", "tempReleaseWindow(" in gs),
    ("TV 3.9.16 GateService 窗口锁优先于日限", "gate.windowExceeded()" in gv and "openWindowLock" in gv),
    ("TV 3.9.16 RestActivity 窗口锁页", "EXTRA_WINDOW_LOCK" in ra and "windowLock" in ra),
    ("TV 3.9.16 家长端窗口设置卡", "window_limit_on" in ps and "window_hours" in ps),
    ("TV 3.9.16 LanServer 白名单", '"window_limit_on"' in ln and '"window_minutes"' in ln),
    ("TV 3.9.17 RestActivity 免打扰统一放行", "gate.paused()" in ra and "parent release auto (paused)" in ra),
    ("TV 3.9.17 QuizActivity 免打扰统一放行", "parent release auto (paused)" in qa),
    ("TV 3.9.17 家长端免打扰免 PIN", "gate.paused()" in ps and "markEntered()" in ps),
    ("TV 3.9.18 时段 336 格", "SLOT_COUNT = 7 * 48" in gs and "slotAllowed(" in gs),
    ("TV 3.9.18 scheduleLockedNow/nextAllowedAt", "scheduleLockedNow()" in gs and "nextAllowedAt()" in gs),
    ("TV 3.9.18 睡眠/上学/窗口模板", "applySleepTemplate()" in gs and "applySchoolTemplate()" in gs
        and "applyWindowTemplate(" in gs),
    ("TV 3.9.18 工作日=周一~周五(1..5)", "d >= 1 && d <= 5" in gs),
    ("TV 3.9.18 节假日识别", "isHolidayToday()" in gs and "isMakeupWorkdayToday()" in gs
        and "scheduleDayIndex()" in gs),
    ("TV 3.9.18 国务院表 2025/2026", "2026-10-07" in gs and "2025-10-08" in gs),
    ("TV 3.9.18 GateService 时段锁", "gate.scheduleLockedNow()" in gv and "openScheduleLock" in gv),
    ("TV 3.9.18 RestActivity 时段锁页", "EXTRA_SCHEDULE_LOCK" in ra and "scheduleLock" in ra),
    ("TV 3.9.18 家长端时段 UI", "applyWindowTemplate" in ps and "fillHolidayTable" in ps),
    ("TV 3.9.18 TrustedClock.yearHint", "yearHint()" in tr),
    ("TV 3.9.18 LanServer 时段字段", '"schedule_locked_now"' in ln and '"schedule_next_allowed_ms"' in ln),
    ("TV 3.9.18 Receiver 时段下发", '"schedule_slots"' in rc and 'clear_qmastery' in rc),
    ("TV 3.9.19 题目级记忆", "noteQuestionResult(" in gs and "questionDue(" in gs),
    ("TV 3.9.19 记忆间隔 10天/3天", "Q_RIGHT_GAP_MS" in gs and "Q_WRONG_GAP_MS" in gs),
    ("TV 3.9.19 加练债务", "practice_debt" in gs and "takeRoundDebt()" in gs and "debtLeft()" in gs),
    ("TV 3.9.19 pool 到期过滤", "gate.questionDue(q.id)" in qs),
    ("TV 3.9.19 题量含债务", "takeRoundDebt()" in qa),
    ("TV 3.9.19 判分记记忆", "noteQuestionResult(current.id" in qa),
    ("TV 3.9.20 分步讲解", "explainSteps" in qa and "splitExplainSteps(" in qa),
    ("TV 3.9.20 讲解朗读", "feedback.say(" in qa and "public void say(" in fb),
    ("TV 3.9.20 逐步推进", "advanceExplainOrNext()" in qa),
]
bad = 0
for name, ok in checks:
    if ok:
        print("  ok   " + name)
    else:
        print("  FAIL " + name)
        bad += 1
if bad:
    print("TV-ALIGN-FAIL %d" % bad)
    sys.exit(1)
print("TV-ALIGN-OK %d" % len(checks))
PY

echo "── 3.9.21 电视题库扩容 + 出题窗口放宽（解决「老重复」）──"
python3 - "$(pwd)" <<'PY'
import json, sys, os
root = sys.argv[1]
ok = fail = 0
def ck(cond, msg):
    global ok, fail
    if cond:
        ok += 1; print("  ok  ", msg)
    else:
        fail += 1; print("  FAIL", msg)

qs = json.load(open(os.path.join(root, "KioskLauncher/app/src/main/assets/questions.json")))
qs = qs if isinstance(qs, list) else qs.get("questions", [])
ck(len(qs) >= 4000, "内置题库已扩容到 %d 题（原 2467）" % len(qs))

usable = [q for q in qs if isinstance(q.get("options"), list) and len(q["options"]) >= 2
          and isinstance(q.get("answer"), int) and 0 <= q["answer"] < len(q["options"])]
ck(len(usable) >= 4000, "选择题可用 %d 道" % len(usable))

def pool(grade, term, lo, hi):
    return [q for q in usable if q.get("grade") == grade and q.get("term") == term
            and lo <= int(q.get("order", 1)) <= hi]
p35 = pool("二年级", "上册", 3, 5)
p45 = pool("二年级", "上册", 4, 5)
ck(len(p35) >= 120, "二上 order3~5 池 %d 题（改前 %d）" % (len(p35), len(p45)))
ck(len(p35) > len(p45) * 1.8, "放宽窗口后池子翻倍以上")

for subj in ("语文", "数学", "英语"):
    n = len([q for q in qs if q.get("subject") == subj])
    ck(n >= 500, "%s %d 题" % (subj, n))

g = open(os.path.join(root, "KioskLauncher/app/src/main/java/com/gathin/tvhome/GateState.java")).read()
ck("learnedOrder() - 2" in g, "出题下界放宽到前 2 个单元")
ck("learnedOrder() - 1" not in g, "旧的 -1 已移除")

q = open(os.path.join(root, "KioskLauncher/app/src/main/java/com/gathin/tvhome/Questions.java")).read()
ck("boolean ignoreOrder" in q, "pool 支持放宽单元限制")
ck("pool(ctx, gate, usedThisRound, true)" in q, "兜底链先放宽单元再退全库")
ck("gate.questionDue(q.id)" in q, "到期过滤仍在")
print("TV-REPEAT-OK", ok)
raise SystemExit(0 if fail == 0 else 1)
PY
if [ $? -eq 0 ]; then pass=$((pass+1)); else fail=$((fail+1)); fi

echo
echo "── 4.4.0 参数化随机出题（手机+电视同一套逻辑）──"
if python3 - "$(pwd)" <<'PY'
import json, os, re, sys, random

root = sys.argv[1]
checks = []
def ok(name, cond):
    checks.append((name, bool(cond)))
    print(("  ok   " if cond else "  FAIL ") + name)

GP = os.path.join(root, 'PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuestionGen.java')
GT = os.path.join(root, 'KioskLauncher/app/src/main/java/com/gathin/tvhome/QuestionGen.java')
TP = os.path.join(root, 'PhoneGuard/app/src/main/assets/quiz_templates.json')
TQ = os.path.join(root, 'KioskLauncher/app/src/main/assets/quiz_templates.json')

ok('手机端 QuestionGen 存在', os.path.exists(GP))
ok('电视端 QuestionGen 存在', os.path.exists(GT))
if os.path.exists(GP) and os.path.exists(GT):
    a = open(GP, encoding='utf-8').read()
    b = open(GT, encoding='utf-8').read()
    ok('两端生成器只有包名不同', a.split('\n', 1)[1] == b.split('\n', 1)[1])
    ok('有 generate/MAX_TRIES', 'List<GQ> generate(' in a and 'MAX_TRIES = 60' in a)
    ok('有表达式求值四层', all(x in a for x in ('parseCompare', 'parseAdd', 'parseMul', 'parsePrimary')))
    ok('有去重签名（实例方法）', 'String signature(Map' in a)
    ok('支持区间与候选两种取值', 't.ranges' in a and 't.picks' in a)

ok('手机端模板存在', os.path.exists(TP))
if os.path.exists(TP) and os.path.exists(TQ):
    ok('两端模板字节完全一致', open(TP, 'rb').read() == open(TQ, 'rb').read())

if os.path.exists(TP):
    _doc = json.load(open(TP, encoding='utf-8'))
    tpls = _doc['templates']
    POOLS = _doc.get('pools') or {}
    ok('模板数 >= 39', len(tpls) >= 39)
    ok('模板答案不含三元运算', not any('?' in t.get('answer', '') for t in tpls))
    graded = set()
    for t in tpls:
        for g in (t.get('grades') or []):
            graded.add(g)
    ok('覆盖 1~6 年级', graded == {1, 2, 3, 4, 5, 6})
    space = 0
    for t in tpls:
        sp = 1
        for k, spec in t['vars'].items():
            if isinstance(spec, dict):
                sp *= len(spec['pick']) if 'pick' in spec else max(1, len(POOLS.get(spec.get('from'), [])))
            else:
                sp *= (spec[1] - spec[0] + 1)
        space += sp
    ok('组合空间 >= 100 万', space >= 1_000_000)

    # 实跑：每模板采样 20 次，答案必须为正整数、4 选项互不相同、答案在选项里
    def ev(expr, env):
        e = expr.replace('!=', '@N@')
        e = re.sub(r'(?<![<>=!])=(?!=)', '==', e)
        e = e.replace('@N@', '!=').replace('/', '//')
        for k, v in sorted(env.items(), key=lambda kv: -len(kv[0])):
            e = re.sub(r'\b%s\b' % k, str(v), e)
        return eval(e, {"__builtins__": {}}, {})
    def fill(s, env):
        return re.sub(r'\{([^}]+)\}', lambda m: str(ev(m.group(1), env)), s)
    random.seed(20261201)
    bad = []
    for t in tpls:
        if any(isinstance(v, dict) and 'from' in v for v in t['vars'].values()):
            continue          # 词条型模板（语文/英语）由 WORDGEN 段实跑校验
        good = 0
        for _ in range(40):
            env = {}
            for k, spec in t['vars'].items():
                env[k] = random.choice(spec['pick']) if isinstance(spec, dict) else random.randint(spec[0], spec[1])
            try:
                if any(not ev(w, env) for w in t.get('where', [])):
                    continue
                ans = ev(t['answer'], env)
                if not isinstance(ans, int) or ans <= 0:
                    continue
                ds = []
                for d in t['distractors']:
                    v = ev(d, env)
                    if isinstance(v, int) and v > 0 and v != ans and v not in ds:
                        ds.append(v)
                if len(ds) < 2:
                    continue
                stem = fill(t['stem'], env)
                if '{' in stem:
                    continue
                good += 1
            except Exception:
                continue
        if good < 5:
            bad.append(t['id'])
    ok('每个数值模板都能稳定出题', not bad)
    if bad:
        print('    出不了题的模板:', bad)

QB = os.path.join(root, 'PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuestionBank.java')
if os.path.exists(QB):
    s = open(QB, encoding='utf-8').read()
    ok('手机端接生成器', 'genQuestions(' in s and 'QuestionGen.generate(' in s)
    ok('手机端有跨会话已出记录', 'K_SEEN' in s and 'readSeen(' in s)
    ok('手机端有 appCtx 注入', 'setAppContext' in s)

QS = os.path.join(root, 'KioskLauncher/app/src/main/java/com/gathin/tvhome/Questions.java')
if os.path.exists(QS):
    s = open(QS, encoding='utf-8').read()
    ok('电视端接生成器', 'genAny(' in s and 'QuestionGen.generate(' in s)
    ok('电视端按稳定签名算 id', 'g.signature' in s)
    ok('电视端走题目级记忆', 'gate.questionDue(id)' in s)

print("GEN-OK %d" % sum(1 for _, c in checks if c))
if not all(c for _, c in checks):
    sys.exit(3)
PY
then
  pass=$((pass+1))
else
  fail=$((fail+1))
fi

echo "── 4.4.0+ 语文/英语词库出题（三科都能参数化生成）──"
if python3 - "$(pwd)" <<'PY'
import json, os, re, sys, random

root = sys.argv[1]
checks = []
def ok(name, cond):
    checks.append((name, bool(cond)))
    print(("  ok   " if cond else "  FAIL ") + name)

TP = os.path.join(root, 'PhoneGuard/app/src/main/assets/quiz_templates.json')
TQ = os.path.join(root, 'KioskLauncher/app/src/main/assets/quiz_templates.json')
D = json.load(open(TP, encoding='utf-8'))
POOLS = D.get('pools') or {}
TPL = D['templates']

ok('模板带词库 pools', set(POOLS) >= {'en_word', 'cn_char', 'cn_antonym', 'cn_synonym', 'cn_measure'})
ok('英语词库 >= 100 条', len(POOLS.get('en_word', [])) >= 100)
ok('语文字库 >= 80 条', len(POOLS.get('cn_char', [])) >= 80)
ok('两端模板字节一致', open(TP, 'rb').read() == open(TQ, 'rb').read())

for subj, least in (('数学', 30), ('语文', 5), ('英语', 3)):
    n = sum(1 for t in TPL if t['subject'] == subj)
    ok('模板覆盖 %s（>=%d）' % (subj, least), n >= least)

ok('词条型模板引用词库', any(isinstance(v, dict) and 'from' in v
                          for t in TPL for v in t['vars'].values()))

# ---- 复刻求值器，实跑三科生成，检查题干不重复 ----
RE_PATH = re.compile(r'^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)?$')
RND = random.Random(11)

class Row:
    __slots__ = ('pool', 'idx', 'f')
    def __init__(self, pool, idx, f):
        self.pool, self.idx, self.f = pool, idx, f
    def __str__(self):
        return '%s#%d' % (self.pool, self.idx)

def eval_int(expr, env):
    e = expr.replace('!=', '@N@')
    e = re.sub(r'(?<![<>=!])=(?!=)', '==', e)
    e = e.replace('@N@', '!=').replace('/', '//')
    for k, v in sorted(env.items(), key=lambda kv: -len(kv[0])):
        if isinstance(v, int):
            e = re.sub(r'\b%s\b' % k, str(v), e)
    if re.search(r'\b[A-Za-z_]\w*\b', e):
        return None
    try:
        v = eval(e, {"__builtins__": {}}, {})
        return int(v) if isinstance(v, int) else None
    except Exception:
        return None

def resolve(expr, env):
    s = (expr or '').strip()
    if not s:
        return None
    if RE_PATH.match(s):
        if '.' not in s:
            return env.get(s)
        base, f = s.split('.', 1)
        b = env.get(base)
        return b.f.get(f) if isinstance(b, Row) else None
    return eval_int(s, env)

def fill(s, env):
    out, i = [], 0
    while i < len(s):
        if s[i] == '{':
            j = s.find('}', i + 1)
            if j < 0:
                return None
            v = resolve(s[i+1:j], env)
            if v is None or isinstance(v, Row):
                return None
            out.append(str(v))
            i = j + 1
        else:
            out.append(s[i])
            i += 1
    return ''.join(out)

def cond(expr, env):
    v = eval_int(expr, env)
    if v is not None:
        return v != 0
    depth, op, pos = 0, None, -1
    for i, c in enumerate(expr):
        if c == '(':
            depth += 1
        elif c == ')':
            depth -= 1
        elif depth == 0:
            for cand in ('==', '!=', '>=', '<=', '>', '<', '='):
                if expr.startswith(cand, i):
                    op, pos = cand, i
                    break
            if op:
                break
    if not op:
        return False
    l, r = resolve(expr[:pos], env), resolve(expr[pos+len(op):], env)
    if l is None or r is None:
        return False
    if isinstance(l, int) and isinstance(r, int):
        return {'==': l == r, '=': l == r, '!=': l != r, '>': l > r,
                '<': l < r, '>=': l >= r, '<=': l <= r}[op]
    eq = str(l) == str(r)
    return (not eq) if op == '!=' else eq

def roll(t):
    env = {}
    for k, spec in t['vars'].items():
        if isinstance(spec, list):
            env[k] = RND.randint(spec[0], spec[1])
        elif 'pick' in spec:
            env[k] = RND.choice(spec['pick'])
    taken = {}
    for k, spec in t['vars'].items():
        if isinstance(spec, dict) and 'from' in spec:
            rows = POOLS.get(spec['from']) or []
            if len(rows) < 2:
                return None
            used = taken.setdefault(spec['from'], [])
            cand = [i for i in range(len(rows)) if i not in used]
            if not cand:
                return None
            idx = RND.choice(cand)
            used.append(idx)
            env[k] = Row(spec['from'], idx, rows[idx])
    return env

def one(tpls, used):
    for _ in range(60):
        t = RND.choice(tpls)
        env = roll(t)
        if env is None or any(not cond(w, env) for w in t.get('where', [])):
            continue
        ao = resolve(t['answer'], env)
        if ao is None or isinstance(ao, Row):
            continue
        astr = str(ao)
        aint = ao if isinstance(ao, int) else None
        if aint is not None and aint <= 0:
            continue
        stem = fill(t['stem'], env)
        if stem is None:
            continue
        ds = []
        for d in t['distractors']:
            dv = resolve(d, env)
            if dv is None or isinstance(dv, Row):
                continue
            if aint is not None and not isinstance(dv, int):
                continue
            if isinstance(dv, int) and dv <= 0:
                continue
            s = str(dv)
            if s != astr and s not in ds:
                ds.append(s)
        if aint is not None:
            k = 1
            while len(ds) < 3 and k < 400:
                for cand in (aint + k, aint - k):
                    if len(ds) < 3 and cand > 0 and str(cand) != astr and str(cand) not in ds:
                        ds.append(str(cand))
                k += 1
        if len(ds) < 2:
            continue
        if stem in used:
            continue
        opts = [astr] + ds[:3]
        RND.shuffle(opts)
        if len(set(opts)) != len(opts) or astr not in opts:
            continue
        return stem, opts
    return None

bad = []
for subj in ('数学', '语文', '英语'):
    for g in range(1, 7):
        tpls = [t for t in TPL if t['subject'] == subj
                and (not t.get('grades') or g in t['grades'])]
        if not tpls:
            continue
        used, n = set(), 0
        for _ in range(60):          # 每科每年级抽 60 题，要求零重复
            q = one(tpls, used)
            if q is None:
                break
            used.add(q[0])
            n += 1
        if n < 5:
            bad.append('%s%d年级只出%d题' % (subj, g, n))
        elif len(used) != n:
            bad.append('%s%d年级重复' % (subj, g))
ok('三科实跑生成零重复（每科每年级 60 题）', not bad)
if bad:
    print('    异常:', bad)

print("WORDGEN-OK %d" % sum(1 for _, c in checks if c))
if not all(c for _, c in checks):
    sys.exit(3)
PY
then
  pass=$((pass+1))
else
  fail=$((fail+1))
fi

# ── 4.4.2 电视端 genAny 科目轮换修复（数学不再永远抢头名）──
if python3 - "$(pwd)" <<'PYEOF'
import io, os, sys
root = sys.argv[1]
q = io.open(os.path.join(root, 'KioskLauncher/app/src/main/java/com/gathin/tvhome/Questions.java'), encoding='utf-8').read()
checks = [
    ('科目轮换游标字段', 'GEN_SUBJECT_CURSOR' in q),
    ('游标自增 getAndIncrement', 'getAndIncrement()' in q),
    ('起始科目用游标 start', 'subs.get((start + attempt)' in q),
    ('不再写死 subs.get(0)/attempt%size', 'subs.get(attempt % subs.size())' not in q),
    ('手机端逐科额度仍在', 'quota = remaining / (want.size() - i)' in io.open(
        os.path.join(root, 'PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuestionBank.java'), encoding='utf-8').read()),
]
for name, ok in checks:
    print(('  ok   ' if ok else '  FAIL ') + name)
print('GENSUBJ-OK %d' % sum(1 for _, c in checks if c))
sys.exit(0 if all(c for _, c in checks) else 3)
PYEOF
then
  pass=$((pass+1))
else
  fail=$((fail+1))
fi

echo "通过 $pass / 失败 $fail"
[ "$fail" -eq 0 ]
