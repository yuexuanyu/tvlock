# 2.1.5 · OTA 远程升级（路径 A：配置/资源下发）

> 用户原话：「服务器可以做远程升级吗 有了新版就不用去客户那」→「先做 ota」。

---

## 一、先说结论：能做到什么、做不到什么

| 能不能 | 说明 |
|---|---|
| ❌ 完全无人值守装 APK | **做不到**。本应用是普通第三方 app（非系统签名 / 非 device owner / 非 root，实测 `adb root` 返回 `adbd cannot run as root in production builds`）。`INSTALL_PACKAGES` 是 signature\|privileged 权限；`PackageInstaller.commit()` 必弹系统确认 |
| ✅ **改配置/阈值/年级/题库源不用上门** | 本轮已实现（路径 A）。电视每 30 秒轮询时顺带拉取，验签后立刻生效 |
| 🟡 改原生代码要「家长点一次」 | 路径 B，未实现。需要基线包带 `REQUEST_INSTALL_PACKAGES`，且装的时候会杀进程、短暂解绑无障碍，孩子可能趁机看电视 |
| ⚠️ 第一次部署仍要上门 | 装 HOME、授权、无障碍、停原厂桌面，这些 ADB 才能做 |

**所以「先做 OTA」的正确姿势是：把大多数迭代变成配置下发，让上门只发生在「第一次」和「真正改代码」时。**

---

## 二、本轮实现（路径 A）的完整链路

```
运维改一份 JSON
   ↓  tools/publish_resource.py  ← 用共享密钥做 HMAC-SHA256 签名
服务端 resource 表（单行：version / payload / sig）
   ↓  /api/v1/poll 响应里带 resource 字段（每 30 秒一次，几十字节）
电视 RemoteAgent.pollOnce
   ↓  ManagedConfig.apply()
验签 → 版本必须更大 → 白名单键 → 写 gate_cfg
   ↓  GateState.refresh() + Questions.reload()
立即生效，不用重启、不用上门
```

### 用起来

```bash
# 1) 写配置（只允许白名单里的键，写错会直接报错，不会静默忽略）
cat > cfg.json <<'EOF'
{"watch_minutes": 15, "questions_per_round": 5, "grade": "二年级", "term": "上册"}
EOF

# 2) 发布到服务端数据库（版本号必须递增）
python3 tools/publish_resource.py --payload cfg.json --version 2 --db server/data/tvlock.db

# 3) 验证：电视下次轮询（≤30 秒）就会应用
adb -s <电视IP>:5555 logcat -d -s GateDiag | grep RESOURCE
# 期望看到：RESOURCE applied v=2 keys=4
```

### 白名单（只有这些键会被下发）

| 键 | 范围 | 说明 |
|---|---|---|
| `watch_minutes` | 1–600 | 看多少分钟出题 |
| `questions_per_round` | 1–20 | 要答对几道 |
| `rest_every_minutes` | 0–600 | 看多久休息（0=关） |
| `rest_minutes` | 0–240 | 休息多久 |
| `learned_order` | 1–40 | 学到第几单元 |
| `grade` / `term` | 字符串 | 年级 / 学期 |
| `bank_source` | 字符串 | 题库来源 |
| `quiz_url` | 字符串 | 在线题库地址（空=关闭） |

> 不在表里的键会被 `publish_resource.py` 直接拒绝——避免「拼错一个键、以为生效了」。

---

## 三、安全模型

| 措施 | 防什么 |
|---|---|
| **HMAC-SHA256 验签**（与题库同一套 `SignedJson`，canonical 序列化与 Java 端逐字节一致） | 隧道/公网侧被劫持后塞进伪造规则；隧道服务商或中间人改包 |
| **版本只升不降**（`version` 必须大于本地已应用值） | 重放旧包把规则回滚到有问题的版本；回滚也需用更大版本号 |
| **白名单 + 范围校验** | 发错键或发成 `watch_minutes: 0` 把闸门弄成「看 0 分钟就弹题」 |
| **验签失败只记错误、不应用** | 宁可保持旧配置，也不执行来路不明的配置 |
| 老客户端忽略未知字段 | 向后兼容：2.1.4 及更早的电视收到 `resource` 直接忽略，不会报错 |

---

## 四、代码改动

| 文件 | 改动 |
|---|---|
| `server/remote_server.py` | `SCHEMA` 加 `resource` 表；`Store.get_resource()` / `set_resource()`；`api_poll` 响应加 `resource` |
| `tools/publish_resource.py`（新） | 运维发布工具：校验白名单/范围 → canonical → HMAC → 写库（或只输出信封） |
| `tools/ota_selftest.py`（新） | 纯逻辑自检：发布 → 存储 → 重新 canonical 验签 → 防篡改 |
| `KioskLauncher/.../ManagedConfig.java`（新） | 客户端：验签、只升不降、白名单写入 `gate_cfg`、记错误 |
| `KioskLauncher/.../RemoteAgent.java` | `pollOnce` 解析 `resource`，应用成功后 `refresh()` + `Questions.reload()` |
| `server/e2e_test.py` | 加 4 项：未发布不带字段、发布后带字段、payload 是对象、签名随包下发 |

### 验证结果

- `python3 tools/ota_selftest.py` → **11 项全过**（含「改一个键就验签失败」）
- `python3 server/e2e_test.py` → **34 项全过**（原 30 + OTA 4 项）
- `./scripts/build.sh` → BUILD SUCCESSFUL，`apk/KioskLauncher-2.1.5.apk`（959 KB，versionCode 39）
- ⚠️ **未真机验证**：编译完时电视已离线。客户端改动是纯增量（`optJSONObject` 拿不到就跳过），
  逻辑上不会影响老路径，但「电视真的会应用托管配置」这一条需要装机后按上面第 3 步确认。

---

## 五、路径 B：真·升级 APK（2.1.6 已实现）

「家长在电视上点一次就能装新版」，不需要运维上门。

### 链路

```
运维发布：tools/publish_apk.py --apk xxx.apk --url https://.../xxx.apk --db ...
   ↓ 算 sha256 + 用 aapt 读 versionCode/versionName + HMAC 签名元数据
服务端 apk_release 表
   ↓ /api/v1/poll 响应带 apk{version_code,version_name,url,sha256,size,sig}
电视 RemoteAgent → ApkUpdater.onMeta()：验签 + 只认更高版本 → 记下待更新
   ↓
家长进「家长设置」（先过口令）→ 看板出现「发现新版本 v2.1.6」→ 点「立即更新」
   ↓ 后台下载到私有目录 → 校验 sha256
PackageInstaller 提交 → 系统弹安装确认 → 家长点「安装」
   ↓ 结果回执进 UpdateResultReceiver（成功/取消/签名冲突/空间不足）
```

### 发布命令

```bash
# 1) APK 放到能被电视访问的 https 地址（建议与服务端同域名，例如 Funnel 下的 /dl/）
# 2) 发布元数据
python3 tools/publish_apk.py \
  --apk apk/KioskLauncher-2.1.6.apk \
  --url https://<你的域名>/dl/KioskLauncher-2.1.6.apk \
  --db server/data/tvlock.db \
  --aapt <SDK>/build-tools/34.0.0/aapt

# 3) 验证：电视下次轮询后看板出现「发现新版本」
adb -s <电视IP>:5555 logcat -d -s GateDiag | grep APK_UPDATE
```

### 安全防护（缺一不可）

| 防护 | 实现 |
|---|---|
| 元数据验签 | version_code/version_name/url/sha256/size 全部纳入 HMAC-SHA256，验不过不认 |
| 只升不降 | `versionCode` 必须大于当前安装版本，防重放旧包回滚 |
| 只接受 https | 非 https 的 url 在客户端直接拒绝 |
| 下载后校验 | sha256 与签名里的值逐字节比对，防下载过程被替换 |
| 入口在 PIN 后 | 更新卡只在「家长设置」里，孩子进不去，没法在安装空窗期看电视 |
| 失败可重试 | 下载失败/校验失败/安装取消都会把原因写进看板，旧版本继续管控 |
| 结果回执 | `UpdateResultReceiver` 区分取消、签名冲突、空间不足，并拉起系统确认界面 |

### 两个必须知道的现实约束

1. **`REQUEST_INSTALL_PACKAGES` 的 appop 必须在首次装机时授予**
   （`deploy.sh` 第 3 步已加 `appops set com.ts.launcher REQUEST_INSTALL_PACKAGES allow`）。
   没有它，家长点「立即更新」会表现为「点了没反应」——系统连确认框都不弹。
2. **要从 2.1.5 及更早升到 2.1.6，必须先用 ADB 装一次**：老版本里没有 OTA 代码，
   这就是「要先升级才能升级」。**2.1.6 是最后一个需要上门的版本**，之后都能远程。

### 安装瞬间的代价

- 进程被杀、无障碍服务短暂解绑，出现几秒管控空窗；装完由 `BootReceiver` / `ServiceRepair` 自恢复。
- 签名不一致会触发卸载重装（清数据），所以发布前必须确认用的是同一把 keystore（`dc77e470…`）。

> 关于「完全无人值守」：唯一合法路径是 device owner（`dpm set-device-owner`），
> 但这台电视已登录小米账号，`dpm` 通常会报「设备已有账号」而失败。可尝试，不要当作方案依赖。

### 验证结果（2026-11-07 真机演练通过）

真机完整跑通：电视 **2.1.6 (40) → 2.1.9 (43)**，全程没有用 ADB 装包。

| 步骤 | 实测结果 |
|---|---|
| 开发机直传 | `publish_apk.py --upload` → `{"ok": true, "sha256": …}`，服务端自动落盘 `data/dl/` |
| 公网下载 | `HTTP 200  985,514 字节  application/vnd.android.package-archive` |
| 电视收元数据 | `GateDiag: APK_UPDATE available v=43 (2.1.9)`（30 秒内） |
| 看板出现更新卡 | 「发现新版本 v2.1.9（当前 v2.1.6）」+「立即更新到 v2.1.9」 |
| 下载校验 | 「校验通过，正在打开系统安装…」 |
| 系统安装界面 | `InstallStart → InstallStaging → PackageInstallerActivity`，显示「主屏幕 \| 2.1.9」「您现有的数据不会丢失」 |
| 确认安装 | 「继续更新」→ 版本变为 **2.1.9 (43)**，进程自恢复、HOME 仍被接管、`REMOTE agent started` |

`e2e_test.py` 38 项全过（含 4 项 APK 元数据下发）。

---

## 六、实机踩到的四个坑（重要，别重犯）

### 坑 1：`PackageInstaller.commit()` 在这台电视上装不了

第一版用 `PackageInstaller.Session` + `commit()`。session 提交成功
（`APK_UPDATE commit session=33181289`），但系统拉起确认界面时报：

```
ActivityNotFoundException: No Activity found to handle Intent
{ act=android.content.pm.action.CONFIRM_INSTALL pkg=com.android.packageinstaller }
```

`com.android.packageinstaller` 的 Activity Resolver 表里只有 `UninstallerActivity` 和权限相关页，
**没有处理 `CONFIRM_INSTALL` 的 Activity**。小米把这个入口裁掉了。

**改法**：改用 `FileProvider + Intent.ACTION_VIEW`，落到 `com.android.packageinstaller/.InstallStart`。

### 坑 2：`InstallStart` 要求调用者声明 `REQUEST_INSTALL_PACKAGES`

用 `adb shell am start` 手动测 `InstallStart` 一直「启动即退出」，日志给出真正原因：

```
E InstallStart: Requesting uid 2000 needs to declare permission android.permission.REQUEST_INSTALL_PACKAGES
```

uid 2000 是 shell，没有该权限 —— **不是固件坏了**。本应用已声明且 appops 为 `allow`，
从应用内发起就能进。所以：**测这个功能必须从 app 内测，不能用 adb 模拟**。

### 坑 3：`file://` 不行，必须 `content://`

Android 7+ 禁止把 `file://` 暴露给别的应用（FileUriExposedException）。
必须走 `FileProvider.getUriForFile()` + `FLAG_GRANT_READ_URI_PERMISSION`。

### 坑 4：系统安装对话框不响应 `input tap`

电视上的系统对话框只吃遥控器按键，`adb shell input tap x y` 点了没反应。
自动化时必须用 `input keyevent KEYCODE_DPAD_CENTER`（焦点默认已落在「继续更新」上）。

### 附带发现：答题页会打断 OTA 操作

演练机上 `watch_minutes=1`（测试遗留），答题页每 5 秒补弹一次，会把安装界面挤掉。
正确姿势：**先开「免打扰」，再点更新**。这也说明「家长在家点更新」这个动作本身是安全的——
孩子进不到这一屏。
