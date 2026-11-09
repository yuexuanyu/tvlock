# 远程看护服务端 · 部署手册（Windows 11 + Docker）

> 目标：在一台**常开的 Windows 11 电脑**上跑起远程看护服务端，让**异地**（另一个家庭网络）的电视和家长的手机都能连上。

---

## 0. 先回答最关键的问题：异地两个家庭网络，怎么通？

你家（服务器）和客户家（电视）都是家庭宽带，**两边都在 NAT 后面，互相连不上**。
所以必须给服务器一个「公网能访问到的 HTTPS 地址」。有四条路：

| 方案 | 要花钱吗 | 要域名吗 | 稳定性 | 适合谁 |
|---|---|---|---|---|
| **① Tailscale Funnel** | 免费 | 不要 | 稳定，地址固定 | **推荐，最省事** |
| **② Cloudflare Tunnel** | 免费 | 要一个域名（约 ¥30/年） | 稳定，地址固定 | 有域名、想要自己的品牌域名 |
| ③ 公网 IP + 端口映射 + Caddy | 免费 | 要域名 | 看运营商给不给公网 IP | 少数企业宽带/有公网 IP 的 |
| ④ Cloudflare 临时隧道 | 免费 | 不要 | **每次重启地址都变** | 只用来试通，别用于交付 |

**为什么一定要 HTTPS**：电视端的 `RemoteAgent` 只接受两种地址——
`https://` 开头的，或者 `http://` 且主机是内网/本机地址（如 `192.168.x.x`）。
异地访问走公网，只能是 HTTPS。这条限制是故意的：不加密的话，观看记录和家长的规则就是明文在互联网上跑。

下面第 4 节会把 ① 和 ② 的每一步都写清楚。

---

## 1. 这台电脑要满足什么

- Windows 11（专业版/家庭版都行，64 位）
- 4 GB 内存以上（服务端只占几十 MB，其余是 Docker Desktop 自己的开销）
- **必须常开、不睡眠**：控制面板 → 电源选项 → 把「睡眠」设为「从不」
- 建议在路由器里给这台电脑**绑定固定内网 IP**（DHCP 静态分配），否则重启后 IP 会漂

> 为什么强调「不睡眠」：电视每 30 秒来问一次「有指令吗」，电脑睡着就全部超时。
> 服务端会自己重试，不会丢数据，但家长在手机上按「立即停止观看」会没反应——这比不能用更糟。

---

## 2. 装 Docker Desktop

1. 下载 <https://www.docker.com/products/docker-desktop/> 的 Windows 版，双击安装。
2. 安装时保持勾选 **Use WSL 2 based engine**（默认就是）。
3. 如果提示需要启用 WSL2：以管理员身份打开 PowerShell，执行
   ```powershell
   wsl --install
   ```
   然后重启电脑。
4. 装完启动 Docker Desktop，等左下角鲸鱼图标变绿（Engine running）。

验证：

```powershell
docker --version
docker compose version
```

两条都能打印版本号就算好了。

---

## 3. 部署服务端

### 3.1 放文件

把 `tvlock-server-2.1.1.zip` 解压到 `C:\tvlock-server`，目录里应该是：

```
C:\tvlock-server\
├── remote_server.py
├── Dockerfile
├── docker-compose.yml
├── .dockerignore
├── README-部署.md
└── 部署提示词.txt
```

### 3.2 国内网络提示（重要）

直连 Docker Hub 在国内经常超时（实测 `registry-1.docker.io` 直接 `DeadlineExceeded`）。
包里带了一个 `.env` 文件，默认把基础镜像指向加速地址：

```
PY_IMAGE=docker.m.daocloud.io/library/python:3.12-slim
```

`docker compose` 会自动读这个文件，**不用你手动改**。备选地址写在 `.env` 的注释里
（`docker.1ms.run`、`hub.rat.dev` 实测都可用）。如果你能直连 Docker Hub，把这一行改成
`PY_IMAGE=python:3.12-slim` 即可。

### 3.2.1 不想装 Docker 也行

包里还有一个 `启动服务.bat`：装好 Python 3.10+（安装时勾「Add python.exe to PATH」），
双击就能跑，数据同样落在 `data\tvlock.db`。

区别：
- Docker 版开机自启更省心、环境隔离，推荐
- 裸跑版少了镜像下载这一步，国内网络差的时候更快

### 3.3 启动

打开 PowerShell，进目录，一条命令：

```powershell
cd C:\tvlock-server
docker compose up -d --build
```

第一次会下载 python 镜像（约 50 MB），大概 1~3 分钟。看到 `Started` 就成了。

### 3.3 验证

```powershell
docker compose ps
curl http://127.0.0.1:8099/health
```

`ps` 里 STATUS 应该是 `Up (healthy)`；`curl` 应该返回 `{"ok": true, "ts": ...}`。

浏览器打开 <http://127.0.0.1:8099>，应该看到「第一次使用：创建账号」。

### 3.4 一条命令自检

包里带了 `自检.ps1`，会检查健康接口、首页、绑定页权限、设备接口鉴权四项：

```powershell
cd C:\tvlock-server
powershell -ExecutionPolicy Bypass -File .\自检.ps1
```

全部通过会打印「自检通过：4 项」。配好公网地址之后再验一次：

```powershell
powershell -ExecutionPolicy Bypass -File .\自检.ps1 -Url https://你的公网地址
```

> 如果 PowerShell 拦脚本，先在当前窗口执行
> `Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass`。

### 3.5 让局域网能访问

在同一 WiFi 的电脑/手机上打开 `http://<这台电脑的内网IP>:8099`。
内网 IP 用 `ipconfig` 看，形如 `192.168.1.10`。

打不开的话按顺序查：

1. Windows 防火墙：控制面板 → Windows Defender 防火墙 → 允许应用通过防火墙 → 找到 Docker，**专用**和**公用**都勾上。
2. 手机是不是连了 5G 流量而不是 WiFi。
3. 电脑和手机是不是在同一个网段（都应该是 `192.168.1.x`）。

---

## 4. 让异地能访问（关键一步）

### 方案 ①：Tailscale Funnel（推荐，免费、不用域名）

Tailscale 是一个基于 WireGuard 的组网工具，它的 Funnel 功能可以把本机端口发布成一个
**公网 HTTPS 地址**，域名形如 `https://你的电脑名.你的tailnet.ts.net`，固定不变。

**步骤：**

1. 到 <https://tailscale.com/download/windows> 下载安装，注册账号（免费个人版，微软/谷歌账号都行）。
2. 装完右下角托盘出现 Tailscale 图标，登录。
3. 在 Tailscale 管理后台 <https://login.tailscale.com/admin/dns>：
   - 打开 **MagicDNS**
   - 打开 **HTTPS Certificates**
4. 打开 PowerShell（管理员），执行：

   ```powershell
   tailscale funnel --bg 8099
   ```

   它会打印一个 `https://xxx.xxx.ts.net` 地址。**这个地址就是电视和手机要用的地址。**

5. 验证：

   ```powershell
   curl https://你的电脑名.你的tailnet.ts.net/health
   ```

   能返回 `{"ok": true...}` 就通了。用手机 5G 流量打开同一个地址，能看到登录页就彻底没问题。

> Funnel 是「公网可访问」，不是「只在你的设备之间」。所以**务必设一个强密码**（见第 7 节）。

### 方案 ②：Cloudflare Tunnel（免费，需要一个域名）

适合你已经有域名、想要 `https://tv.你的域名.com` 这种地址。

1. 把域名的 DNS 托管到 Cloudflare（免费）。
2. 下载 `cloudflared`：<https://github.com/cloudflare/cloudflared/releases> → `cloudflared-windows-amd64.exe`，改名 `cloudflared.exe`，放到 `C:\tvlock-server\`。
3. 在 PowerShell 里：

   ```powershell
   cd C:\tvlock-server
   .\cloudflared.exe tunnel login
   .\cloudflared.exe tunnel create tvlock
   .\cloudflared.exe tunnel route dns tvlock tv.你的域名.com
   .\cloudflared.exe tunnel run --url http://127.0.0.1:8099 tvlock
   ```

4. 访问 `https://tv.你的域名.com/health` 验证。

**要开机自启**，把 `cloudflared` 注册成 Windows 服务：

```powershell
.\cloudflared.exe service install
```

### 方案 ③：先试通再说（临时隧道，地址会变）

只想验证链路是否通，不想装任何东西：

```powershell
cd C:\tvlock-server
docker run --rm cloudflare/cloudflared:latest tunnel --url http://host.docker.internal:8099
```

会打印一个 `https://随机词.trycloudflare.com` 地址。**重启就变**，只能用来试。

---

## 5. 配置电视

拿到公网地址后（假设是 `https://tvlock.xxxx.ts.net`），在电视所在局域网里用 ADB 配一次：

```bash
adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \
    --es cmd remote_set \
    --es token '<管理口令>' \
    --es url 'https://tvlock.xxxx.ts.net'
```

- `<管理口令>` = 电视「家长设置」页顶部「手机管理地址」里 `?t=` 后面那串。
- 配完回读确认：

  ```bash
  adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG --es cmd remote_status --es token '<管理口令>'
  adb logcat -d -s GateDiag | grep REMOTE_STATUS
  ```

  看到 `server=https://... bind_code=123456` 就成功了。

电视「家长设置」页的「远程看护」卡片也会显示绑定码和最近同步时间。

---

## 6. 家长第一次使用

1. 电视「家长设置」页 → 看到 6 位**绑定码**。
2. 手机（4G/5G 都行）打开 `https://你的地址`。
3. 第一次会看到「创建账号」：填用户名、密码（≥6 位）、绑定码 → 创建并登录。
4. 进到看板，能看到：在线状态、今天看了多久、做题数、7/30 天趋势、上周学习周报。
5. 三个按钮：**立即停止观看**、免打扰 1 小时、放行；下面三个按钮一键改规则。

以后换手机/换浏览器，只要用户名密码就能登回来。

---

## 7. 安全须知（别跳过）

这个服务端一旦有公网地址，**登录页就是全互联网可见的**。所以：

- **密码至少 12 位**，别用 `123456`、别用手机号、别和别的网站共用。
- 服务端已经做了两件事：密码用 PBKDF2（20 万次迭代 + 每账号独立盐）存，库里没有明文；
  同一 IP 10 分钟内错 8 次就锁 10 分钟。
- 更强的做法（可选）：
  - Cloudflare Tunnel 可以再加一层 **Cloudflare Access**，只允许你的邮箱登录。
  - Tailscale Funnel 可以改成 **Tailscale 私有访问**（不 funnel，只在你自己的设备间），
    但那样家长的手机也要装 Tailscale，体验差，不建议给家长用。
- 定期备份 `C:\tvlock-server\data\tvlock.db`（先 `docker compose stop` 再复制，复制完 `start`）。

---

## 8. 日常运维

| 事情 | 命令 / 做法 |
|---|---|
| 看日志 | `docker compose logs -f` |
| 重启 | `docker compose restart` |
| 停止 | `docker compose down`（数据在 `./data`，不会丢） |
| 升级 | 换掉 `remote_server.py`，然后 `docker compose up -d --build` |
| 备份 | 停容器 → 复制 `data\tvlock.db` → 启容器 |
| **查所有设备归属** | `docker compose exec tvlock python3 -c "import sqlite3;c=sqlite3.connect('/data/tvlock.db');print([(r[0][:8],r[1],r[2]) for r in c.execute('select id,account_id,bind_code from devices')])"` |
| **解绑一台电视**（换家长 / 二手转卖 / 装错户） | `docker compose exec tvlock python3 -c "import remote_server as s;print(s.Store('/data/tvlock.db').unbind_device('设备完整id'))"` — 解绑后 `account_id` 置空、旧绑定码作废，电视下次轮询会拿到新码，新家长重新绑定即可 |
| 开机自启 | Docker Desktop → Settings → General → 勾 **Start Docker Desktop when you sign in**；同时把 Windows 设成自动登录（否则重启后没人登录，Docker 不会起） |

> Windows 的「自动登录」在 `netplwiz` 里设。如果不方便自动登录，用「任务计划程序」在
> 「登录时」触发一个启动 Docker Desktop 的任务也可以。

### 8.1 2.1.4 安全修复（本次升级说明）

本次只改服务端，**协议没变，已装机的电视不用升级、不用重新绑定**。

| 修复 | 之前的问题 | 现在的行为 |
|---|---|---|
| 绑定归属校验 | `bind()` 只要码对就覆盖 `account_id`，B 家拿到 A 家的码就能把电视改挂自己名下 | 已绑定到别的账号一律拒绝，提示「已绑定其他账号，请联系售后解绑」；绑到自己则幂等放行 |
| 注册前预检绑定码 | 注册流程「建账号 → bind → 丢弃返回值」，填错码也注册成功，登录后只看到空首页 | 填错/过期当场报错，账号不会被白建 |
| 绑定接口限速 | `/bind`、`/register` 完全无限速，6 位码可无限枚举 | 同一 IP 10 分钟内失败 10 次即临时锁定（与登录失败分开计数） |
| XFF 取最右 | `_ip()` 取 `X-Forwarded-For` 最左，换个头就是新 IP，登录限速形同虚设 | 取最右（最近一跳代理追加，客户端伪造不了） |

升级命令（在 `server/` 目录下）：

```bash
docker compose up -d --build
```

> 升级后如果遇到「这台电视已绑定其他账号」，用上面「解绑一台电视」那条命令处理。

### 8.2 OTA：不下发 APK 也能改规则（2.1.5）

绝大多数「新版」其实只是改阈值/年级/题库源。这些不用重装 APK，一条命令就能推到所有电视。

```bash
# 在项目根目录
cat > cfg.json <<'EOF'
{"watch_minutes": 15, "questions_per_round": 5, "grade": "二年级"}
EOF

python3 tools/publish_resource.py --payload cfg.json --version 2 --db server/data/tvlock.db
```

- 电视下次轮询（≤30 秒）自动应用，`adb logcat -d -s GateDiag | grep RESOURCE` 能看到 `RESOURCE applied v=2`。
- **版本号必须递增**，客户端只升不降（防回滚/重放）；回滚也要用更大的版本号。
- 只支持白名单键：`watch_minutes` / `questions_per_round` / `rest_every_minutes` /
  `rest_minutes` / `learned_order` / `grade` / `term` / `bank_source` / `quiz_url`。
  写错键会被工具直接拒绝。
- 托管配置是**覆盖式**的：发布后会把家长在电视上设的同名项盖掉一次；家长之后仍可自行修改。

> 改原生代码（新增界面、修 Java bug）仍然要装 APK，见 `docs/30-OTA-远程升级.md`。

---

## 9. 排错

| 现象 | 原因 | 处理 |
|---|---|---|
| `docker compose up` 报端口占用 | 8099 被别的程序占了 | 改 `docker-compose.yml` 的 `"8099:8099"` 左边那个数字 |
| 浏览器打不开 `127.0.0.1:8099` | 容器没起来 | `docker compose logs` 看报错 |
| 局域网手机打不开 | 防火墙 | 放行 Docker 的「专用网络」 |
| 隧道地址能开 `/health`，但电视连不上 | 电视配的是内网地址 | `remote_status` 看 `server=` 是不是公网地址 |
| 电视显示「等服务器下发」 | 电视没连上服务器 | 看电脑是否睡眠、容器是否在跑、隧道是否在跑 |
| 忘了密码 | 没有找回功能（故意不做，避免变成邮箱/短信依赖） | 删掉 `data/tvlock.db` 里对应账号重新注册，再重新绑定电视 |

---

## 10. 这套东西能撑多少人

一台 4 GB 的常开电脑，按每台电视 30 秒一次轮询、每次几 KB 算：

- **几十台**：毫无压力，CPU 基本 0%
- **几百台**：也可以，瓶颈是上行带宽（每次约 3~5 KB，300 台约 50 KB/s）和 Python 线程
- **上千台**：该换 VPS + 反向代理 + 正式数据库了

也就是说：**先拿这台电脑跑通、跑前几十个客户完全够**。真到几百台的量，再花 ¥60/月
买台云服务器，把这套 docker 原样搬过去就行（数据就是那个 `tvlock.db` 文件）。
