# 存量项目一次性重构 · 分模块改造 Diff + 完整源码

> 配套《#1 全局盘点报告》：`docs/70-存量重构-全局盘点报告.md`
> 完整 diff 见工作区 `git diff`（16 files +395/-99），本文按模块逐处标注改动类型。
> **「修改完成后的完整源码」= 各文件在本仓库工作区中的当前内容**（本次全部改动已落盘并编译通过），路径见各小节标题。

---

## 0. 改动类型图例

- `[bug修复]` ❌ 逻辑错误 / 异常报错 / 边界漏洞
- `[补需求]` ⭕ 补齐原需求未实现部分
- `[设计优化]` 🟡 产品/代码设计缺陷整改

---

## 1. server/remote_server.py（8 处）

### 1.1 `Store._conn()` — `[设计优化]`
**文件**：`server/remote_server.py:1365-1374`

```python
def _conn(self):
    # 2.9.79：WAL + busy_timeout。WAL 让读写不再互相阻塞（答题交卷/心跳/题库
    # 导入并发时明显），busy_timeout 兜底「锁竞争」而非立即 SQLITE_BUSY 报错。
    con = sqlite3.connect(self.path, timeout=10)
    con.row_factory = sqlite3.Row
    try:
        con.execute("PRAGMA journal_mode=WAL")
        con.execute("PRAGMA busy_timeout=10000")
    except sqlite3.DatabaseError:
        # 只读挂载 / 特殊文件系统上 WAL 可能失败，降级到默认 journal 不致命
        pass
    return con
```
**原问题**：无 `journal_mode=WAL` / `busy_timeout`，并发读写会 `SQLITE_BUSY`。
**收益**：读写不互斥、锁竞争兜底等待；只读挂载自动降级不报错。

### 1.2 `purge_expired_children_data()` — `[bug修复]`
**文件**：`server/remote_server.py:2137-2140`

```python
# 2.9.70：只清理「行为/临时数据」表。account_config 是账号当前配置
# （无行为时间语义，误删会让账号静默回默认配置）、consents 是监护人
# 同意记录（个保法要求留存，删除即销毁合规证据），两张表都不在清理范围。
for t in ("commands", "sub_events", "phone_status"):
```
**原问题**：清理表含 `account_config`（误删→账号静默回默认）与 `consents`（销毁合规证据）。
**修复**：收敛为 `commands` / `sub_events` / `phone_status`。

### 1.3 `subscription()` days_left — `[bug修复]`
**文件**：`server/remote_server.py:2502-2504`

```python
# 2.9.69：剩余天数「向下取整」，与 device_subscription 口径一致
# （原来向上取整会让"剩 6 天 20 小时"显示成 7 天）。
days_left = max(0, (exp - now) // SUB_DAY)
```
**原问题**：向上取整，与 `device_subscription` 向下取整口径不一致，同账号两端差 1 天。

### 1.4 `admin_self_update` 冷却 + 去重 — `[设计优化]`
**文件**：`server/remote_server.py:2645-2666`（新增设施）+ `:3369-3376`（调用点）

```python
# 2.9.79：self-update 冷却。接口已受 X-Admin-Token 保护，但令牌一旦泄露，
# 冷却能阻止「连发重推制造重启风暴」；sha256 去重则拦住「重复推同一份代码」。
SELF_UPDATE_COOLDOWN_S = 30
_last_self_update = [0.0, ""]  # [ts, sha256]

def _self_update_guard(src_sha):
    now = time.time()
    if now - _last_self_update[0] < SELF_UPDATE_COOLDOWN_S:
        return False, "冷却中，%d 秒后再试" % int(SELF_UPDATE_COOLDOWN_S - (now - _last_self_update[0]))
    if src_sha and src_sha == _last_self_update[1]:
        return False, "内容与上次推送完全一致，无需重复更新"
    return True, ""

def _note_self_update(src_sha):
    _last_self_update[0] = time.time()
    _last_self_update[1] = src_sha
```
调用点（compile 校验后）：
```python
import hashlib
src_sha = hashlib.sha256(src).hexdigest()
go, why = _self_update_guard(src_sha)
if not go:
    return self._json(429, {"error": why})
```
**原问题**：`admin_self_update` 无任何限速，鉴权通过即可反复覆盖重启。
**收益**：30s 冷却 + sha256 去重，阻断重启风暴与重复推送。

### 1.5 `api_ai_generate` count — `[bug修复]`
**文件**：`server/remote_server.py:5679`

```python
count = _safe_int(b.get("count"), 4, 1, 20)
```
**原问题**：`int(b.get("count") or 4)` 对 `{"count":"abc"}` 抛 `ValueError` → 500。
**修复**：复用全文件已有的 `_safe_int` 工具。

### 1.6 `api_practice_assign` 连接泄漏 — `[bug修复]`
**文件**：`server/remote_server.py:5996-5997`

```python
with STORE.conn() as c:
    pr = c.execute("SELECT id FROM assigned_practices WHERE id=?", (pid,)).fetchone()
```
**原问题**：`_conn()` + `execute` + `close()` 在 try 外，异常时连接泄漏（唯一无 finally 的写路径）。

### 1.7 `api_challenge_config_get/set` 假开关 — `[bug修复]`
**文件**：`server/remote_server.py:6177-6194`

```python
def api_challenge_config_get(self):
    ...
    return self._json(200, {"ok": True, "config": {
        "questions_per_round": int(cfg.get("questions_per_round", 4)),
        # challenge_daily_limit 从未有消费者：每日题数由 DAILY_TOTAL 固定
        # （记忆曲线设计）。这里改为如实返回服务器常量作只读信息，不再伪装成
        # account_config 里可读写的配置项（那两键根本写不进白名单）。
        "challenge_daily_limit": DAILY_TOTAL}})
```
```python
def api_challenge_config_set(self):
    ...
    # 只接受真正落在 account_config 白名单里的键（CONFIG_KEYS）。
    # challenge_daily_limit 无消费者（每日题数 DAILY_TOTAL 固定），
    # leaderboard_opt_in 的真落点是 child_profiles（走 /api/v1/child/profile），
    # 这两键此前被静默丢弃却仍返 200 —— 假开关，现在明确不接受。
    for k in ("questions_per_round",):
        if k in b:
            allowed[k] = b[k]
```
**原问题**：接口收三键但白名单只含 `questions_per_round`，后两键静默丢弃仍返 200（假开关）。
**兼容**：三端 + 网页版均无代码调此接口（全仓库 grep 确认），唯一破坏点是外部手工调接口者 —— 迁移方案见 #1 ⚠️ 章节。

### 1.8 `main()` `--purge` 参数 — `[bug修复]`
**文件**：`server/remote_server.py:7301-7316`

```python
ap.add_argument("--purge", action="store_true",
                help="只清理一次过期儿童数据后退出（供外部 cron 每天调用）")
...
if a.purge:
    try:
        _rm = STORE.purge_expired_children_data()
        print("[retention] 已按 %d 个月期限清理过期儿童数据：%s"
               % (RETENTION_MONTHS, _rm))
    except Exception as _e:
        print("[retention] 清理失败：%s" % _e)
    return
```
**原问题**：注释指导 cron 调 `--purge`，但 argparse 无此参数 → `unrecognized arguments`。

---

## 2. PhoneGuard（手机知守，5 处）

### 2.1 `ConfigSync` 401 会话过期处理 — `[bug修复]`
**文件**：`PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/ConfigSync.java`

新增内部异常类（:46-56）：
```java
/**
 * 会话过期专用异常：带 token 的请求收到 401 时抛出，用于上层触发登出。
 * 不带 token 的登录/注册请求收到 401（密码错）**不**抛，照常读 body 展示错误。
 */
private static final class AuthExpiredException extends Exception {
    AuthExpiredException() {
        super("登录已过期，请重新登录");
    }
}
```
`challengePost`/`challengeGet`/`getForMembership` 包 try/catch（:89-115）：
```java
public static String challengePost(Context ctx, String path, String json) throws Exception {
    try {
        return post(base(ctx) + path, json, token(ctx));
    } catch (AuthExpiredException e) {
        logout(ctx);
        throw e;
    }
}
```
`get`/`post` 传 authed 标志（:318/:332-343）：
```java
return readAll(c, tok != null && !tok.isEmpty());
...
boolean authed = tok != null && !tok.isEmpty();
if (authed) {
    c.setRequestProperty("X-Account-Token", tok);
}
...
return readAll(c, authed);
```
`readAll` 两参版（:348-357）：
```java
private static String readAll(HttpURLConnection c, boolean auth) throws Exception {
    int code = c.getResponseCode();
    if (auth && code == 401) {
        throw new AuthExpiredException();
    }
    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
    ...
}
```
**原问题**：`readAll` 全程不检查 401，`loggedIn()` 只判 token 非空 → token 过期后界面一直显示「已登录」，所有请求静默失败。
**修复**：带 token 请求遇 401 抛 `AuthExpiredException` → 上层 `logout()` 并重抛；登录/注册（无 token）的 401 照常读 body 展示「密码错」。

### 2.2 `PinGate` 横屏判断 + 触控高度 — `[bug修复]`
**文件**：`PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/PinGate.java`

:255-264：
```java
// 2.9.30：横屏判断改用 Display.getRotation()。
// 真机坑：MIUI 固定 wm size 恒竖屏，getDisplayMetrics().widthPixels>heightPixels
// 在横屏时仍返回 false，导致键盘按竖屏高度(62dp)画在横屏上挤压窗口。
boolean landNow = isLandscape(ctx);
LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(
        0, Ui.dp(ctx, landNow ? 48 : 62), 1f);
```
类尾新增 `isLandscape(Context)`（:548-573）：
```java
private static boolean isLandscape(Context app) {
    try {
        android.view.WindowManager wm =
                (android.view.WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        android.view.Display d = wm == null ? null : wm.getDefaultDisplay();
        if (d != null) {
            int rot = d.getRotation();
            return rot == android.view.Surface.ROTATION_90
                    || rot == android.view.Surface.ROTATION_270;
        }
    } catch (Throwable ignored) {
    }
    try {
        return app.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    } catch (Throwable ignored) {
    }
    return false;
}
```
**原问题**：① 横屏判断用 `getDisplayMetrics().widthPixels>heightPixels`（MIUI 恒竖屏错判）；② 横屏数字键 40dp < 48dp 无障碍下限。
**修复**：改用 `Display.getRotation()`（与 QuizOverlay.isLandscape 同源）；横屏键高 40dp→48dp。

### 2.3 `QuizActivity` 横屏判断 + 可用高度 — `[bug修复]`
**文件**：`PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/QuizActivity.java`

:366-371（删 `DisplayMetrics` import）：
```java
// 2.9.30：getRealMetrics 在 MIUI 上恒返回竖屏尺寸，改用 Display.getRotation()。
boolean land = isLandscape();
android.graphics.Point real = new android.graphics.Point();
getWindowManager().getDefaultDisplay().getRealSize(real);
int availH0 = land ? Math.min(real.x, real.y) : Math.max(real.x, real.y);
```
:400：`int availH = availH0 - Ui.dp(this, land ? 40 : 110);`
类尾新增 `isLandscape()` 实例方法（:646-668）。
**原问题**：`getRealMetrics` 在 MIUI 恒竖屏，`availH` 计算失准，横屏答题页布局错乱。

### 2.4 `MembershipActivity` 换行转义 — `[bug修复]`
**文件**：`PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MembershipActivity.java:105`

```java
hint.setText("开通 / 续期：把账号发给售后即可，无需在这里付款。\n"
        + "订阅状态每 30 天自动从服务器刷新一次。");
```
**原问题**：源码 `\\n` 双反斜杠 → 运行时显示字面 `\n` 而非换行。

---

## 3. KioskLauncher（电视端，6 处）

### 3.1 `GateService.openQuiz` 后台启动静默丢弃 — `[bug修复]`
**文件**：`KioskLauncher/app/src/main/java/com/gathin/tvhome/GateService.java:522-529`

```java
// 2.9.x：startActivity 在 Android 10+ 后台启动被系统静默丢弃时**不抛异常**，
// started 恒 true，原来的 `if (!started)` 兜底永远不触发，弹题页不出现。
// 改为无条件补发 fullScreenIntent：两条路并行，哪条被系统放行哪条生效；
// 同 task + SINGLE_TOP，两条都成功也只会复用同一个答题页，不会弹两份。
postFullScreen("该答题啦", "答对才能继续看", it, NOTI_QUIZ);
```
**原问题**：先 `startActivity` 只 catch 异常才兜底，Android 10+ 后台启动静默丢弃不抛异常 → 兜底永不触发 → 到点不弹答题页。

### 3.2 `GateService.postFullScreen` 抽 static + `NOTI_REST` 改 static — `[设计优化]`
**文件**：`KioskLauncher/app/src/main/java/com/gathin/tvhome/GateService.java:11/:565-575`

```java
/** 强制休息/休息页的通知 id（RemoteAgent 复用同一通道）。 */
static final int NOTI_REST = 4202;
...
private void postFullScreen(String title, String text, Intent target, int id) {
    postFullScreen(this, title, text, target, id);
}

static void postFullScreen(Context ctx, String title, String text, Intent target, int id) {
    NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
    ...
}
```
**收益**：让 `RemoteAgent` 复用 fullScreenIntent 合法通道。

### 3.3 `RemoteAgent.forceRestNow` 强制休息失效 — `[bug修复]`
**文件**：`KioskLauncher/app/src/main/java/com/gathin/tvhome/RemoteAgent.java:637-640`

```java
// 2.9.x：改走 GateService.postFullScreen（fullScreenIntent 合法通道）。
// 旧实现直接 app.startActivity(i)，孩子在第三方 App 时后台启动被静默丢弃，
// 家长按「强制休息」无反应。
GateService.postFullScreen(app, "该休息眼睛了", "家长发起了强制休息", i, GateService.NOTI_REST);
```
**原问题**：主线程 `startActivity` 拉 RestActivity，孩子在第三方 App 时被静默丢弃 → 家长强制休息无效。

### 3.4 `Questions.importJson` 来源污染 — `[bug修复]`
**文件**：`KioskLauncher/app/src/main/java/com/gathin/tvhome/Questions.java:181-226`

```java
// 只把「家长导入」的题写回 questions_user.json。
// 旧实现从 all(ctx)（系统+远程+导入的合并全集）里取，会把系统题和远程题
// 连同 q.raw 一起落进用户文件，重载后被 readInto(..., true) 打成 user=true，
// 污染「我导入的题」来源标记（g46 依赖它做题库来源切换）。
List<Q> current = new ArrayList<>(all(ctx));
java.util.Set<String> stems = new java.util.HashSet<>();
java.util.Set<String> ids = new java.util.HashSet<>();
JSONArray merged = new JSONArray();
for (Q q : current) {
    if (!q.user) {
        continue; // 系统/远程题不进用户文件
    }
    ids.add(q.id);
    stems.add(q.stem);
    merged.put(q.raw);
}
// ... 导入新题时：同 id 覆盖（merged.put(j,o) 包 try/catch JSONException）
```
**原问题**：把 `all(ctx)` 全集连同 `q.raw` 写回用户文件，污染 `user=true` 来源标记。

### 3.5 `LanServer` 机型 meta + 私网段 + 可信时钟 — `[设计优化]`×3
**文件**：`KioskLauncher/app/src/main/java/com/gathin/tvhome/LanServer.java`

① 缺口令根页注入机型（:167-169）：
```java
String model = esc(android.os.Build.MODEL);
...
+ "<meta name=\"tv-model\" content=\"" + model + "\">"
```
② `localIp()` 覆盖 RFC1918（:320-331）：
```java
if (!n.isUp() || n.isLoopback()) {
    continue;
}
...
// 3.9.x：旧实现只认 "192.168." 前缀，10.x / 172.16-31 等私有网段
// 一律回退 127.0.0.1，导致这些网段下局域网管理失效。
if (a.isSiteLocalAddress() && a instanceof java.net.Inet4Address) {
    return a.getHostAddress();
}
```
③ `today()` 可信时钟（:383-385）+ `esc()` HTML 转义（:388-394）：
```java
static String today() {
    return TrustedClock.day();
}

private static String esc(String s) {
    if (s == null) {
        return "";
    }
    return s.replace("&", "&amp;").replace("\"", "&quot;")
            .replace("<", "&lt;").replace(">", "&gt;");
}
```
**原问题**：① 局域网管理只认 192.168 前缀；② `today()` 用墙钟，改系统日期污染今日统计；③ 机型不透明。

### 3.6 `GateState.configuredTerm()` 死代码删除 — `[设计优化]`
**文件**：`KioskLauncher/app/src/main/java/com/gathin/tvhome/GateState.java`（删 5 行）

```java
-    /** 兼容旧调用点（配置里的 term 已不再使用）。 */
-    private String configuredTerm() {
-        return term;
-    }
```
**原问题**：纯死代码，`term` 字段无写入/使用，0 调用。

---

## 4. PhoneConsole（运维助手，8 处）

### 4.1 `AdbClient.connect` 授权等待 — `[bug修复]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/AdbClient.java:88-144`

```java
long deadline = System.currentTimeMillis() + 60_000L;
while (System.currentTimeMillis() < deadline) {
    Msg m;
    try {
        m = read();
    } catch (java.net.SocketTimeoutException timeout) {
        continue; // 20s 内没数据：继续等到 60s deadline
    }
    if (m.cmd == A_CNXN) {
        socket.setSoTimeout(20000);
        return;
    }
    if (m.cmd == A_AUTH && m.arg0 == AUTH_TOKEN) {
        // ... 签名流程，内层处理「拒绝/重复挑战」重发公钥
        while (System.currentTimeMillis() < deadline) {
            Msg m3;
            try {
                m3 = read();
            } catch (java.net.SocketTimeoutException timeout) {
                continue;
            }
            if (m3.cmd == A_CNXN) {
                socket.setSoTimeout(20000);
                return;
            }
            if (m3.cmd == A_AUTH && m3.arg0 == AUTH_TOKEN) {
                if (onNeedAuth != null) {
                    onNeedAuth.run();
                }
                send(A_AUTH, AUTH_RSAPUBLICKEY, 0,
                        adbPublicKey((RSAPublicKey) kp.getPublic()));
            }
        }
        break;
    }
}
socket.setSoTimeout(20000);
throw new Exception("电视未授权：请在电视上点「允许调试」，若点了「拒绝」请重新连接");
```
**原问题**：`while(true)` 只认 A_CNXN，用户点拒绝/重复挑战时死读到 60s 超时，报原始异常看不懂。

### 4.2 `AdbClient.pushViaShell` 流式分块 — `[bug修复]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/AdbClient.java:319-347`

```java
final long total = local.length();
final String tmp = "/data/local/tmp/.tvlock.b64";
shell("rm -f " + tmp);
final int chunkRaw = 45 * 1024;
final byte[] raw = new byte[chunkRaw];
try (InputStream is = new FileInputStream(local)) {
    int n;
    while ((n = is.read(raw)) > 0) {
        String b64 = Base64.encodeToString(raw, 0, n, Base64.NO_WRAP);
        for (int i = 0; i < b64.length(); i += 60000) {
            String part = b64.substring(i, Math.min(b64.length(), i + 60000));
            String r = shell("echo -n '" + part + "' >> " + tmp);
            if (r != null && r.toLowerCase().contains("no space")) {
                throw new Exception("电视存储空间不足");
            }
        }
    }
}
shell("base64 -d " + tmp + " > " + remote);
shell("rm -f " + tmp);
String size = shell("stat -c %s " + remote).trim();
try {
    if (Long.parseLong(size) != total) {
        throw new Exception("写入校验失败，期望 " + total + " 字节，实际 " + size);
    }
} catch (NumberFormatException nfe) {
    throw new Exception("写入校验失败，无法读取目标大小：" + size);
}
```
**原问题**：整文件读内存 `byte[]` + Base64 双份驻留（大 APK OOM）、`(int)` 截断、`ls -l` 弱校验依赖英文 locale。
**修复**：45KB 流式分块 + `stat -c %s` 精确字节比对 + `toLowerCase` 判 no space。

### 4.3 `Updater.fetch` 循环读 — `[bug修复]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/Updater.java:88-96`

```java
try (InputStream in = c.getInputStream()) {
    // 2.9.x：循环读到 EOF。旧实现只 read 一次 4096 字节，latest 响应若超过
    // 4KB（多字段/长 URL）会被截断，JSONObject 解析失败误报「检查失败」。
    ByteArrayOutputStream bos = new ByteArrayOutputStream();
    byte[] b = new byte[4096];
    int n;
    while ((n = in.read(b)) > 0) {
        bos.write(b, 0, n);
    }
    return new JSONObject(new String(bos.toByteArray(), "UTF-8"));
}
```
**原问题**：只 `read` 一次 4096 字节，>4KB 响应截断误报失败。

### 4.4 `MainActivity` 老师看板 sumAcc 死变量 — `[bug修复]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/MainActivity.java:617-622`

```java
sb.append("\n平均闯关 ")
        .append(String.format(Locale.US, "%.1f", sumLv / (double) students.length()))
        .append(" 关 · 平均正确率 ")
        .append(String.format(Locale.US, "%.1f%%",
                sumAcc / (double) students.length() / 100.0));
```
**原问题**：`sumAcc` 累加后从不使用（死变量）；且 accuracy 单位已确认是百分之一制，`/100.0` 口径正确（agent 审计的「0.85%」是误报）。
**修复**：`sumAcc` 用于计算并展示「平均正确率」。

### 4.5 `MainActivity.log` 并发竞态 — `[bug修复]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/MainActivity.java:140-175`

```java
synchronized (log) {
    log.append("[").append(stamp).append("] ").append(line).append("\n");
}
final boolean failed = line.startsWith("\u2717");
runOnUiThread(() -> {
    if (logView == null) {
        return;
    }
    final String snapshot;
    synchronized (log) {
        snapshot = log.toString();
    }
    logView.setText(ConsoleUi.colorize(snapshot));
    logPreview.setText(lastLine(snapshot));
    ...
});

private String lastLine(String all) {
    int end = all.lastIndexOf('\n');
    ...
}
```
**原问题**：`StringBuilder log` 被 UI 线程 + 多后台线程并发 append/toString 竞态（丢行/StringIndexOutOfBounds）。

### 4.6 `TvDeployActivity.log` 并发竞态 — `[bug修复]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/TvDeployActivity.java:527-543`
同上：`synchronized(log)` 包 append + runOnUiThread 内同步快照。

### 4.7 `TvDeployActivity.autoScan` busy 守卫 — `[bug修复]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/TvDeployActivity.java:269-284`

```java
// 2.9.x：置位 busy 守卫。旧实现只「检查」不「置位」，扫描路径不纳入
// setActionsEnabled，用户连点会并发跑出多份 scan 线程互相覆盖列表。
busy = true;
setActionsEnabled(false);
setStatus("正在扫描局域网…", "通常 3~5 秒出结果", State.BUSY);
listBox.removeAllViews();
log("扫描局域网…");
new Thread(() -> {
    try {
        List<LanScanner.Hit> hits = LanScanner.scan(null);
        runOnUiThread(() -> renderList(hits));
    } finally {
        busy = false;
        runOnUiThread(() -> setActionsEnabled(true));
    }
}, "lan-scan").start();
```
**原问题**：busy 守卫有检查无置位，连点并发跑多份 scan 互相覆盖列表。

### 4.8 `DeployFlow` 死变量 + 文档对齐 — `[设计优化]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/DeployFlow.java:15/:98`

```java
*   <li>阈值复位不在手机端做：调应用内广播（{@code GATE_CONFIG}）需要电视上的管理口令，
*       手机端没有；全新安装默认就是 10 分钟 / 5 道，可稍后在电视「家长设置」里改</li>
...
// ── 6. 阈值复位（10 分钟 / 5 道）──
log.log("[6/8] 阈值复位");
log.log("  提示：阈值复位需要电视上的管理口令，可稍后在「家长设置」里改，或带口令重跑");
log.log("  （当前未提供口令，沿用设备原值；全新安装默认就是 10 分钟 / 5 道）");
```
**原问题**：类文档写「调 GATE_CONFIG 广播」与实现不符（实现占位）；`tok` 死变量。按铁律不新增广播口令输入功能，只删死代码 + 对齐文档如实说明。

---

## 5. `LanScanner.Hit.model` 机型闭环 — `[补需求]`
**文件**：`PhoneConsole/app/src/main/java/com/gathin/tvlock/console/LanScanner.java:133/:136/:167-206`

```java
return new Hit(ip, true, modelOf(ip));
...
return adb ? new Hit(ip, ours, modelOf(ip)) : null;
...
private static String modelOf(String ip) {
    try {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                new java.net.URL("http://" + ip + ":8099/").openConnection();
        c.setConnectTimeout(1200);
        c.setReadTimeout(1200);
        try (java.io.InputStream in = c.getInputStream()) {
            byte[] buf = new byte[8192];
            int n = in.read(buf);
            if (n <= 0) {
                return "";
            }
            String s = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
            int i = s.indexOf("tv-model");
            if (i < 0) {
                return "";
            }
            int q1 = s.indexOf('"', i);
            if (q1 < 0) {
                return "";
            }
            int q2 = s.indexOf('"', q1 + 1);
            if (q2 < 0) {
                return "";
            }
            String v = s.substring(q1 + 1, q2);
            // 转义还原（电视端 esc() 只转义 5 个字符）
            return v.replace("&amp;", "&").replace("&quot;", "\"")
                    .replace("&lt;", "<").replace("&gt;", ">");
        }
    } catch (Exception e) {
        return "";
    }
}
```
**原问题**：`Hit.model` 字段 + UI「已装知守电视端 · model」分支早已铺好，但 `scan()` 恒传空串，机型永不解析。
**修复**：电视端注入 meta（见 3.5①），手机端解析并显示机型。旧版电视端无 meta 时返回空串优雅降级。

---

## 附：改动文件完整清单

| 文件 | 改动处数 | 类型 |
|---|---|---|
| `server/remote_server.py` | 8 | bug×6 / 设计×2 |
| `PhoneGuard/.../ConfigSync.java` | 1 | bug |
| `PhoneGuard/.../PinGate.java` | 1（含横屏+高度） | bug |
| `PhoneGuard/.../QuizActivity.java` | 1 | bug |
| `PhoneGuard/.../MembershipActivity.java` | 1 | bug |
| `KioskLauncher/.../GateService.java` | 3 | bug×1 / 设计×2 |
| `KioskLauncher/.../GateState.java` | 1 | 设计 |
| `KioskLauncher/.../LanServer.java` | 3 | 设计 |
| `KioskLauncher/.../Questions.java` | 1 | bug |
| `KioskLauncher/.../RemoteAgent.java` | 1 | bug |
| `PhoneConsole/.../AdbClient.java` | 2 | bug |
| `PhoneConsole/.../DeployFlow.java` | 1 | 设计 |
| `PhoneConsole/.../LanScanner.java` | 1 | 补需求 |
| `PhoneConsole/.../MainActivity.java` | 2 | bug |
| `PhoneConsole/.../TvDeployActivity.java` | 2 | bug |
| `PhoneConsole/.../Updater.java` | 1 | bug |

**合计**：16 文件，+395/-99，bug 修复 21 处、补需求 1 处、设计优化 8 处。
