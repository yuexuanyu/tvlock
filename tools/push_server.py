#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一条命令把新的 remote_server.py 推到线上服务端（2.1.10 起的自更新通道）。

## 为什么需要它

2.1.10 起容器入口换成了 supervisor.py，它守护 remote_server.py：
`POST /admin/self-update` 写入新代码后，业务进程以退出码 75 结束，
supervisor 立刻拉起新代码；新代码连续 2 次快速失败会自动回滚到 .bak。

所以改服务端**业务代码**不再需要「传文件 + docker compose up --build」，
一条命令即可（本脚本）。

## 它做了什么

1. 本地预校验：大小 / UTF-8 / 必备特征串 / `compile()` 语法编译
   （与服务端同一套判定，避免把废文件推上去白重启一次）
2. POST 源码到 `/admin/self-update`（带 `X-Admin-Token`）
3. 轮询 `/health`，观察「断开 -> 恢复」，确认真的重启完成
4. 报结果：版本变化 / 未观察到重启（附排查命令）

## 用法

```bash
# 最常用：默认推 ../remote_server.py 到线上
python3 tools/push_server.py \
  --upload https://erazer-msfv41qq.tail77240e.ts.net \
  --admin-token <TVLOCK_ADMIN_TOKEN>

# 口令交给环境变量，命令行不留痕
export TVLOCK_ADMIN_TOKEN=...
python3 tools/push_server.py --upload https://xxx.ts.net

# 只做本地校验，不联网
python3 tools/push_server.py --dry-run

# 推指定文件，并要求推完版本号必须变成某个值
python3 tools/push_server.py --upload https://xxx.ts.net \
  --file ./remote_server.py --expect-version tvlock-remote/2.1.11
```

## 什么时候**不能**用它

只有 `remote_server.py` 的改动能这样推。以下必须传文件 + 重建镜像：
`Dockerfile`、`docker-compose.yml`、`.env`（端口 / 环境变量 / 基础镜像 / 新依赖）。
`data/` 不受影响，账号与绑定关系不会动。

## 退出码

- 0  成功（已确认服务恢复，且版本符合预期）
- 1  失败（被拒绝 / 超时未恢复 / 版本不符）
- 2  不明确（上传成功但没观察到重启，通常只是重启太快；看日志确认）
"""

import argparse
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
_UP = os.path.normpath(os.path.join(HERE, os.pardir))
# 兼容两种布局：
#   开发仓库：  tools/ 与 server/remote_server.py  同级（多一层 server/）
#   服务端机器：tools/ 与 remote_server.py         同级
DEFAULT_SOURCE = os.path.join(_UP, "server", "remote_server.py")
if not os.path.isfile(DEFAULT_SOURCE):
    DEFAULT_SOURCE = os.path.join(_UP, "remote_server.py")

# 与服务端 admin_self_update() 的判定保持一致
MIN_BYTES = 1024
MAX_BYTES = 4 * 1024 * 1024
REQUIRED_MARKERS = ("def main(", "class Handler", "ThreadingHTTPServer")

# 探测节奏：实测（2026-11-07，本机 Docker）服务重启的实际中断窗口只有约 90ms
# ——35 秒里 1184 次采样只抓到 3 次 RemoteDisconnected。0.25s 的间隔命中率不到
# 四成，会频繁误报「没观察到重启」。所以上传后用 30ms 密集探测，窗口必定命中。
DENSE_INTERVAL = 0.03   # 密集探测间隔
DENSE_SECONDS = 6.0     # 密集探测持续时长（重启在 0.6 秒后发生，6 秒足够）
IDLE_INTERVAL = 0.4     # 没抓到迹象后转低频
QUIET_WINDOW = 12.0     # 这么久还没有任何重启迹象 = 不明确


def short_err(e):
    msg = str(e).strip()
    return type(e).__name__ + ((": " + msg) if msg else "")


def make_ctx(insecure):
    if not insecure:
        return None
    import ssl
    return ssl._create_unverified_context()


def open_url(req, timeout, ctx):
    """https 才传 context，http 传了会报错。"""
    url = getattr(req, "full_url", req)
    if str(url).lower().startswith("https://"):
        return urllib.request.urlopen(req, timeout=timeout, context=ctx)
    return urllib.request.urlopen(req, timeout=timeout)


# ── 1. 本地预校验 ──────────────────────────────────────────────────────
def local_check(path):
    if not os.path.isfile(path):
        raise SystemExit("找不到要推的文件：%s" % path)
    with open(path, "rb") as f:
        src = f.read()

    size = len(src)
    if size <= MIN_BYTES:
        raise SystemExit("文件只有 %d 字节，明显不对（服务端要求 > %d）" % (size, MIN_BYTES))
    if size > MAX_BYTES:
        raise SystemExit("文件 %d 字节，超过服务端上限 %d" % (size, MAX_BYTES))

    try:
        text = src.decode("utf-8")
    except UnicodeDecodeError as e:
        raise SystemExit("不是 UTF-8 文本：%s" % e)

    missing = [m for m in REQUIRED_MARKERS if m not in text]
    if missing:
        raise SystemExit(
            "看起来不是服务端源码：缺 %s\n"
            "（是不是把别的文件推上来了？服务端也会这样拒）" % "、".join(missing))

    try:
        compile(src, os.path.basename(path), "exec")
    except SyntaxError as e:
        raise SystemExit("语法错误 第 %s 行：%s\n（修好再推，别让服务端白重启一次）"
                         % (e.lineno, e.msg))
    return src


# ── 2. /health 探测 ────────────────────────────────────────────────────
def probe(base, timeout, ctx):
    """返回 (json_dict, None) 或 (None, 失败原因)。HTTP 非 2xx 也算不可用。"""
    try:
        req = urllib.request.Request(base + "/health", headers={"User-Agent": "tvlock-push/1.0"})
        with open_url(req, timeout, ctx) as r:
            return json.loads(r.read().decode("utf-8", "replace")), None
    except urllib.error.HTTPError as e:
        return None, "HTTP %d" % e.code
    except Exception as e:
        return None, short_err(e)


# ── 3. 上传 ────────────────────────────────────────────────────────────
def upload(base, token, src, ctx):
    req = urllib.request.Request(
        base + "/admin/self-update",
        data=src,
        method="POST",
        headers={
            "Content-Type": "application/octet-stream",
            "X-Admin-Token": token,
            "User-Agent": "tvlock-push/1.0",
        },
    )
    try:
        with open_url(req, timeout=60, ctx=ctx) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")
    except Exception as e:
        raise SystemExit("上传失败（连不上服务端）：%s\n"
                         "检查 --upload 地址、网络、以及 Funnel 是否还开着。" % short_err(e))


def main():
    ap = argparse.ArgumentParser(
        description="推 remote_server.py 到服务端并等待重启完成（2.1.10 自更新通道）")
    ap.add_argument("--file", default=DEFAULT_SOURCE,
                    help="要推的服务端源码，默认 %s" % DEFAULT_SOURCE)
    ap.add_argument("--upload", default=os.environ.get("TVLOCK_SERVER_URL", ""),
                    metavar="BASE_URL",
                    help="服务端根地址，如 https://xxx.ts.net（也可用环境变量 TVLOCK_SERVER_URL）")
    ap.add_argument("--admin-token", default=os.environ.get("TVLOCK_ADMIN_TOKEN", ""),
                    help="服务端 .env 里的 TVLOCK_ADMIN_TOKEN（也可用同名环境变量）")
    ap.add_argument("--timeout", type=float, default=60.0,
                    help="等待服务恢复的最长秒数，默认 60")
    ap.add_argument("--expect-version", default="",
                    help="可选：推完必须是这个版本号，如 tvlock-remote/2.1.11")
    ap.add_argument("--dry-run", action="store_true", help="只做本地校验，不联网")
    ap.add_argument("--insecure", action="store_true", help="跳过 HTTPS 证书校验（排错用）")
    args = ap.parse_args()

    path = os.path.abspath(args.file)
    print("[1/4] 本地校验 %s" % path)
    src = local_check(path)
    digest = hashlib.sha256(src).hexdigest()
    print("      通过：%d 字节  sha256=%s" % (len(src), digest[:16] + "..."))

    if args.dry_run:
        print("[2/4] --dry-run，跳过上传。")
        return 0

    base = (args.upload or "").strip().rstrip("/")
    if not base:
        raise SystemExit("缺少 --upload（服务端根地址），例如：\n"
                         "  python3 tools/push_server.py --upload https://xxx.ts.net --admin-token <口令>")
    if not base.lower().startswith(("http://", "https://")):
        raise SystemExit("--upload 要以 http:// 或 https:// 开头，收到：%s" % base)
    if not args.admin_token:
        raise SystemExit("缺少 --admin-token（服务端 .env 里的 TVLOCK_ADMIN_TOKEN）。\n"
                         "也可以先 export TVLOCK_ADMIN_TOKEN=... 再跑。")

    ctx = make_ctx(args.insecure)

    # 上传前的基线：版本号 + 可达性
    print("[2/4] 上传前探测 %s/health" % base)
    before, berr = probe(base, 8, ctx)
    if before is None:
        print("      [!!] 当前不可达（%s），仍继续尝试上传。" % berr)
        old_version = None
    else:
        old_version = str(before.get("version", "")) or None
        print("      在线，version=%s" % (old_version or "（未上报）"))

    # 上传
    print("[3/4] POST %s/admin/self-update" % base)
    code, body = upload(base, args.admin_token, src, ctx)
    body_show = body.strip().replace("\n", " ")[:220]
    if code == 403:
        print("      [!!] 服务端拒绝（403 forbidden）：口令不对，或 .env 里没设 TVLOCK_ADMIN_TOKEN。")
        return 1
    if code != 200:
        print("      [!!] 服务端拒绝：HTTP %s  %s" % (code, body_show))
        return 1
    print("      服务端已接收：%s" % body_show)

    try:
        got_bytes = int(json.loads(body).get("bytes", -1))
        if got_bytes != len(src):
            print("      [!!] 注意：服务端记录 %s 字节，本地 %d 字节，可能不是同一个文件。"
                  % (got_bytes, len(src)))
    except Exception:
        pass

    # 等重启：观察到「断开 -> 恢复」最可靠；版本变了也算成功
    print("[4/4] 等待服务重启（最长 %.0f 秒，前 %.0f 秒密集探测）"
          % (args.timeout, DENSE_SECONDS))
    t0 = time.time()
    saw_down = False
    down_at = None
    down_reason = None
    down_count = 0
    recovered_at = None
    version = old_version or ""

    while True:
        el = time.time() - t0
        if el > args.timeout:
            break
        h, err = probe(base, 2.5, ctx)
        if h is None:
            down_count += 1
            if not saw_down:
                down_at = el
                down_reason = err
                print("      %.2fs 服务中断（%s），重启中..." % (el, err))
            saw_down = True
            sleep_for = DENSE_INTERVAL
        else:
            version = str(h.get("version", version)) or version
            if saw_down:
                recovered_at = el
                print("      %.2fs /health 恢复，version=%s（中断 %d 次采样）"
                      % (el, version, down_count))
                break
            if old_version is None or version != old_version:
                recovered_at = el
                print("      %.2fs 版本号已变化，version=%s" % (el, version))
                break
            if el > QUIET_WINDOW:
                break
            sleep_for = DENSE_INTERVAL if el < DENSE_SECONDS else IDLE_INTERVAL
        time.sleep(sleep_for)

    # 结果
    if recovered_at is None:
        print()
        if saw_down:
            print("[!!] 服务已中断但 %.0f 秒内没恢复 —— 很可能新代码起不来。" % args.timeout)
        else:
            print("[??] 上传成功，但 %.0f 秒内没看到任何重启迹象（版本号也没变）。" % QUIET_WINDOW)
            print("     已按 30ms 间隔密集探测，正常重启的中断窗口必定能抓到，")
            print("     所以这更可能是：进程没真正退出，或代理把请求转给了旧实例。")
            print("     确认命令：")
            print("       docker compose logs --tail 30 | grep -E 'supervisor|self-update'")
        print("     若服务真挂了，supervisor 会在连续 2 次快速失败后自动回滚到 .bak；")
        print("     仍然不通就看日志：docker compose logs --tail 50")
        return 2 if not saw_down else 1

    if saw_down and old_version and version == old_version:
        print("      说明：版本号没变，但确实完成了一次重启（改动不含版本号变更也算正常）。")

    if args.expect_version:
        if version == args.expect_version:
            print()
            print("[OK] 已生效：version=%s（符合预期）" % version)
            return 0
        print()
        print("[!!] 版本不符：期望 %s，实际 %s" % (args.expect_version, version or "（空）"))
        print("     可能是 supervisor 回滚了，或推错了文件。看日志：")
        print("       docker compose logs --tail 30")
        return 1

    print()
    print("[OK] 已完成：version=%s" % (version or "（未上报）"))
    print("     公网地址：%s" % base)
    return 0


if __name__ == "__main__":
    sys.exit(main())
