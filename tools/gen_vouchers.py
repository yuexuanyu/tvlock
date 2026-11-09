#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成订阅兑换码（线下收款 → 运维发码 → 家长在网页自助兑换）。

## 为什么是这个形态

个人/小团队没有微信支付商户号，也没有代扣签约，所以**真实自动扣款做不了**。
可落地的闭环是：线下收款（微信/支付宝转账或个人收款码），运维用本工具生成一次性兑换码发给家长，
家长在家看护网页 /home 输入码 → `expires_at` 延长 → 电视下一次轮询即恢复远程看护，不用上门、不用重装。

## 用法

```bash
# 生成 5 张月卡（30 天 / ¥9.9）
python3 tools/gen_vouchers.py --plan month --count 5 --batch 2026-11

# 季卡 / 年卡
python3 tools/gen_vouchers.py --plan quarter --count 3
python3 tools/gen_vouchers.py --plan year --count 1 --note "老客户补首年"

# 自定义天数（补时、纠错用）
python3 tools/gen_vouchers.py --days 10 --count 1 --note "补偿"

# 只打印价目表，不联网
python3 tools/gen_vouchers.py --list-plans
```

口令走 `--admin-token` 或环境变量 `TVLOCK_ADMIN_TOKEN`（与服务端 .env 一致）。
服务端地址走 `--upload` 或环境变量 `TVLOCK_SERVER_URL`。

## 安全

兑换码是 12 位随机 hex（48bit），状态存服务端 DB、一次性核销，不靠客户端可信。
**不要把兑换码批次表贴到公开地方**；发给家长时一户一码，核销在服务端，重复兑换会被拒。
"""

import argparse
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

PLANS = {
    "month":   {"days": 30,  "price": 9.9, "label": "月付 ¥9.9"},
    "quarter": {"days": 90,  "price": 27,  "label": "季付 ¥27"},
    "year":    {"days": 365, "price": 99,  "label": "年付 ¥99（约 ¥8.25/月）"},
}

DEFAULT_URL = "https://erazer-msfv41qq.tail77240e.ts.net"


def main():
    ap = argparse.ArgumentParser(description="生成电视答题锁订阅兑换码")
    ap.add_argument("--plan", choices=sorted(PLANS), help="套餐档位")
    ap.add_argument("--days", type=int, help="自定义天数（优先于 --plan）")
    ap.add_argument("--count", type=int, default=1, help="生成张数，默认 1，最多 100")
    ap.add_argument("--batch", default="", help="批次标记，如 2026-11")
    ap.add_argument("--note", default="", help="备注（仅运维可见）")
    ap.add_argument("--upload", default=os.environ.get("TVLOCK_SERVER_URL", DEFAULT_URL))
    ap.add_argument("--admin-token", default=os.environ.get("TVLOCK_ADMIN_TOKEN", ""))
    ap.add_argument("--list-plans", action="store_true", help="只打印价目表")
    args = ap.parse_args()

    if args.list_plans:
        print("档位：")
        for k, v in PLANS.items():
            print("  %-8s %s（%d 天）" % (k, v["label"], v["days"]))
        print("\n首年含在装机价里；基础档 1 台电视，第二台起 +¥5/月/台（年付 +¥50/台）。")
        return 0

    if not args.plan and not args.days:
        raise SystemExit("要给 --plan 或 --days。价目表：--list-plans")
    days = args.days or PLANS[args.plan]["days"]
    count = max(1, min(100, args.count))
    if not args.admin_token:
        raise SystemExit("需要 --admin-token（服务端 .env 里的 TVLOCK_ADMIN_TOKEN）")

    base = args.upload.strip().rstrip("/")
    body = urllib.parse.urlencode({
        "days": days, "count": count, "batch": args.batch, "note": args.note,
    }).encode()
    req = urllib.request.Request(
        base + "/admin/voucher", data=body, method="POST",
        headers={"Content-Type": "application/x-www-form-urlencoded",
                 "X-Admin-Token": args.admin_token})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            out = json.loads(r.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        raise SystemExit("服务端拒绝（HTTP %s）：%s" % (e.code, e.read().decode("utf-8", "replace")))
    except Exception as e:
        raise SystemExit("连不上服务端：%s" % e)

    codes = out.get("codes", [])
    print("已生成 %d 张 %d 天兑换码（批次 %s）：" % (len(codes), days, args.batch or "无"))
    print("-" * 46)
    for c in codes:
        print("  " + c)
    print("-" * 46)
    print("发给家长后，家长在 %s/home 登录并输入兑换码即可生效。" % base)
    print("提醒：一户一码，核销在服务端；重复兑换会被拒绝。")
    print("到期只停远程看护，电视本地管控照常免费。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
