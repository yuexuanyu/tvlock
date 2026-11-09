#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""售后扫码授权：把客户发来的电视二维码照片，直接变成开通天数。

## 为什么不再用兑换码

兑换码要运维先生成、再发给家长、家长再输一遍，三步都容易出错（发错码、输错位、过期）。
现在电视「家长设置」页顶部就有一张二维码，客户拍照发过来，运维跑这一条命令就开通完事。

同一个二维码家长扫是「进管理端」，售后扫是「开通」，按身份分流，客户不用学任何操作。

## 用法

```bash
# 客户把二维码照片发过来，你用手机扫出链接（或者让客户直接把链接文字发你）
python3 tools/grant.py --qr "https://xxx.ts.net/q/eyJkZXYiOi..." --days 30

# 直接报设备识别码也行（电视「家长设置」顶部写着 XXXX-XXXX，8 位就够）
python3 tools/grant.py --device 3F9A-1C2B --days 30

# 年付 / 季付
python3 tools/grant.py --qr "..." --days 365
```

口令走 `--admin-token` 或环境变量 `TVLOCK_ADMIN_TOKEN`。

## 已绑定 / 未绑定都支持

- 设备**已绑定**家长账号 → 加到该账号的到期日（全户生效）
- 设备**还没建号** → 记在这台设备上（`grant_until`），客户之后扫码建号会自动继承

所以可以先收钱开通、再让客户慢慢建号，不用卡在"必须先注册"。
"""

import argparse
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

DEFAULT_URL = "https://erazer-msfv41qq.tail77240e.ts.net"


def main():
    ap = argparse.ArgumentParser(description="售后扫码授权（给一台电视开通远程看护）")
    ap.add_argument("--qr", default="", help="二维码扫出来的链接或令牌")
    ap.add_argument("--device", default="", help="设备 ID（与 --qr 二选一）")
    ap.add_argument("--days", type=int, default=30, help="开通天数，默认 30（月卡）")
    ap.add_argument("--upload", default=os.environ.get("TVLOCK_SERVER_URL", DEFAULT_URL))
    ap.add_argument("--admin-token", default=os.environ.get("TVLOCK_ADMIN_TOKEN", ""))
    args = ap.parse_args()

    if not args.qr and not args.device:
        raise SystemExit("要给 --qr（二维码链接）或 --device（设备 ID）")
    if not args.admin_token:
        raise SystemExit("需要 --admin-token（服务端 .env 里的 TVLOCK_ADMIN_TOKEN）")
    if args.days <= 0:
        raise SystemExit("--days 必须大于 0")

    base = args.upload.strip().rstrip("/")
    body = urllib.parse.urlencode({
        "qr": args.qr, "device": args.device, "days": args.days,
    }).encode()
    req = urllib.request.Request(
        base + "/admin/grant", data=body, method="POST",
        headers={"Content-Type": "application/x-www-form-urlencoded",
                 "X-Admin-Token": args.admin_token})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            out = json.loads(r.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        raise SystemExit("服务端拒绝（HTTP %s）：%s"
                         % (e.code, e.read().decode("utf-8", "replace")))
    except Exception as e:
        raise SystemExit("连不上服务端：%s" % e)

    sub = out.get("subscription") or {}
    print("已开通：设备 %s" % out.get("device", "?"))
    print("  本次增加：%d 天" % out.get("days", args.days))
    print("  当前状态：%s（剩余 %s 天）" % (sub.get("state", "?"), sub.get("days_left", "?")))
    if sub.get("plan") == "device":
        print("  说明：这台电视还没建家长账号，授权已记在设备上；"
              "客户之后扫码建号会自动继承。")
    print("电视下一次轮询（≤30 秒）即生效，不用上门、不用重装。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
