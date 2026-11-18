#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""发布「托管配置包」（OTA 路径 A）—— 不改 APK 就能统一下发规则 / 年级学期 / 题库源。

## 为什么需要它

完全无人值守的 APK 静默升级在普通第三方应用上做不到（非系统签名、非 device owner、
非 root，`adb root` 在量产固件上被拒）。所以远程升级分两层：

- **A. 下发配置/资源（本工具）**：规则阈值、年级学期、学习进度、题库源等。
  电视每 30 秒轮询时顺带拉取，验签通过后落盘并立刻生效。
  **改这些不用上门、不用装 APK** —— 覆盖绝大多数迭代。
- **B. 下发 APK 让家长点一次安装**：只有改原生代码/权限/签名时才需要，另走一个通道。

## 安全模型

payload 用与客户端 `SignedJson.SECRET_HEX` 一致的 32 字节共享密钥做 HMAC-SHA256
（canonical 序列化规则与 Java 端逐字节一致，复用 `tools/quiz_server.py` 的实现）。
电视验签不过就丢弃并记错误 —— 即使隧道/公网侧被劫持，也塞不进伪造规则。

客户端**只升不降**（`version` 必须大于本地已应用版本），所以回滚也要用一个更大的版本号。

## 用法

```bash
# 1) 写一份配置（只允许下面白名单里的键）
cat > cfg.json <<'EOF'
{"watch_minutes": 15, "questions_per_round": 5, "grade": "二年级", "term": "上册"}
EOF

# 2) 发布到服务端数据库（版本号必须比上一次大）
python3 tools/publish_resource.py --payload cfg.json --version 2 --db server/data/tvlock.db

# 3) 验证：电视下次轮询（≤30 秒）就会应用，logcat 出现 `RESOURCE applied v=2`
adb -s <电视IP>:5555 logcat -d -s GateDiag | grep RESOURCE

# 也可以只生成信封、不写库（手工塞到别处 / 排查用）
python3 tools/publish_resource.py --payload cfg.json --version 2 --out envelope.json
```

## 生效范围（白名单）

只有下面这些键会被下发，其余键直接报错，避免「发了个拼错的键、以为生效了」：

| 键 | 范围 | 说明 |
|---|---|---|
| `watch_minutes` | 1–600 | 看多少分钟出题 |
| `questions_per_round` | 1–20 | 要答对几道 |
| `rest_every_minutes` | 0–600 | 看多久休息（0=关） |
| `rest_minutes` | 0–240 | 休息多久 |
| `grade` | 字符串 | 年级 |
| `term` | 字符串 | 学期 |
| `learned_order` | 1–40 | 学到第几单元 |
| `bank_source` | 字符串 | 题库来源 |
| `quiz_url` | 字符串 | 在线题库地址（空=关闭） |

> 注意：托管配置是**覆盖式**的 —— 发布后会把家长在电视上设的同名项盖掉一次。
> 家长之后在电视上再改仍然有效（托管包只在版本变化时推一次）。
"""

import argparse
import hashlib
import hmac
import json
import os
import sqlite3
import sys

HERE = os.path.dirname(os.path.abspath(__file__))

# 与 KioskLauncher/app/src/main/java/com/gathin/tvhome/sync/SignedJson.java 的
# SECRET_HEX 必须完全一致（同一把 32 字节共享密钥）。
# 已轮换：真实密钥不再入库，从环境变量或 server/.env.ota 读取。
DEFAULT_SECRET_HEX = (os.environ.get("TVLOCK_OTA_SECRET") or "").strip().lower() \
    or "0000000000000000000000000000000000000000000000000000000000000000"

# 与客户端 ManagedConfig 的白名单保持一致
ALLOWED = {
    "watch_minutes": (1, 600),
    "questions_per_round": (1, 20),
    "rest_every_minutes": (0, 600),
    "rest_minutes": (0, 240),
    "learned_order": (1, 40),
}
ALLOWED_STR = {"grade", "term", "bank_source", "quiz_url"}


# ── canonical 序列化 ────────────────────────────────────────────────────
# 规则必须与 Java SignedJson.canonicalBytes / Python quiz_server 完全一致：
# 对象键按自然序、无空白、整数无小数点、字符串只转义必要字符、非 ASCII 原样输出。
# 这里**内置实现而不是 import quiz_server**：本文件要能单独拷到运维的服务器上跑
# （那台机器只有 server/ 目录，没有 tools/）。
def _append_str(sb, s):
    sb.append('"')
    for ch in s:
        o = ord(ch)
        if ch == '"':
            sb.append('\\"')
        elif ch == '\\':
            sb.append('\\\\')
        elif ch == '\n':
            sb.append('\\n')
        elif ch == '\r':
            sb.append('\\r')
        elif ch == '\t':
            sb.append('\\t')
        elif ch == '\b':
            sb.append('\\b')
        elif ch == '\f':
            sb.append('\\f')
        elif o < 0x20:
            sb.append('\\u%04x' % o)
        else:
            sb.append(ch)
    sb.append('"')


def _append(sb, v):
    if v is None:
        sb.append('null')
    elif isinstance(v, bool):
        sb.append('true' if v else 'false')
    elif isinstance(v, str):
        _append_str(sb, v)
    elif isinstance(v, int):
        sb.append(str(v))
    elif isinstance(v, (list, tuple)):
        sb.append('[')
        for i, x in enumerate(v):
            if i:
                sb.append(',')
            _append(sb, x)
        sb.append(']')
    elif isinstance(v, dict):
        sb.append('{')
        for i, k in enumerate(sorted(v.keys())):
            if i:
                sb.append(',')
            _append_str(sb, str(k))
            sb.append(':')
            _append(sb, v[k])
        sb.append('}')
    else:
        raise ValueError("canonical 只支持 null/bool/str/int/list/dict，收到 %r" % type(v))


def canonical_bytes(obj):
    sb = []
    _append(sb, obj)
    return "".join(sb).encode("utf-8")


def validate(payload):
    if not isinstance(payload, dict) or not payload:
        raise SystemExit("payload 必须是非空 JSON 对象")
    bad = [k for k in payload if k not in ALLOWED and k not in ALLOWED_STR]
    if bad:
        raise SystemExit("不支持的键：%s\n允许的键：%s"
                         % (", ".join(sorted(bad)),
                            ", ".join(sorted(list(ALLOWED) + list(ALLOWED_STR)))))
    for k, (lo, hi) in ALLOWED.items():
        if k in payload:
            v = payload[k]
            if not isinstance(v, int) or isinstance(v, bool):
                raise SystemExit("%s 必须是整数，收到 %r" % (k, v))
            if not (lo <= v <= hi):
                raise SystemExit("%s 超出范围 %d–%d，收到 %d" % (k, lo, hi, v))
    for k in ALLOWED_STR:
        if k in payload and not isinstance(payload[k], str):
            raise SystemExit("%s 必须是字符串，收到 %r" % (k, payload[k]))


def build(payload, secret_hex, version):
    canon = canonical_bytes(payload)
    sig = hmac.new(bytes.fromhex(secret_hex), canon, hashlib.sha256).hexdigest()
    envelope = {
        "version": int(version),
        "payload": payload,
        "sig": sig,
    }
    return envelope, sig, canon


def main():
    ap = argparse.ArgumentParser(description="发布电视答题锁托管配置包（OTA 路径 A）")
    ap.add_argument("--payload", required=True, help="配置 JSON 文件")
    ap.add_argument("--version", type=int, required=True,
                    help="版本号，必须大于上一次发布的值（客户端只升不降）")
    ap.add_argument("--db", help="服务端 sqlite 路径（如 server/data/tvlock.db）")
    ap.add_argument("--out", help="只输出信封 JSON 到文件，不写库")
    ap.add_argument("--upload", metavar="BASE_URL",
                    help="直接上传到服务端，如 https://xxx.ts.net（需 --admin-token）")
    ap.add_argument("--admin-token", default=os.environ.get("TVLOCK_ADMIN_TOKEN", ""),
                    help="服务端 --admin-token 设的口令")
    ap.add_argument("--secret", default=DEFAULT_SECRET_HEX,
                    help="与客户端 SignedJson.SECRET_HEX 一致的 64 位 hex")
    ap.add_argument("--force", action="store_true", help="允许版本号不递增（仅排错用）")
    args = ap.parse_args()

    if len(bytes.fromhex(args.secret)) != 32:
        raise SystemExit("--secret 必须是 32 字节（64 个 hex 字符）")
    if args.version <= 0:
        raise SystemExit("--version 必须大于 0")

    with open(args.payload, "r", encoding="utf-8") as f:
        payload = json.load(f)
    validate(payload)

    envelope, sig, canon = build(payload, args.secret, args.version)

    print("payload : %s" % json.dumps(payload, ensure_ascii=False, sort_keys=True))
    print("canonical: %d 字节  sha256=%s" % (len(canon), hashlib.sha256(canon).hexdigest()))
    print("sig     : %s" % sig)

    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            json.dump(envelope, f, ensure_ascii=False, indent=2)
        print("已写出：%s" % args.out)
        return 0

    if args.upload:
        if not args.admin_token:
            raise SystemExit("上传需要 --admin-token（与服务端 --admin-token 一致）")
        import urllib.request
        target = args.upload.rstrip("/") + "/admin/upload-resource"
        data = json.dumps(envelope, ensure_ascii=False).encode("utf-8")
        req = urllib.request.Request(target, data=data, method="POST", headers={
            "Content-Type": "application/json",
            "X-Admin-Token": args.admin_token,
        })
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                print("已上传：%s" % r.read().decode("utf-8", "replace"))
        except Exception as e:
            raise SystemExit("上传失败：%s" % e)
        print("电视下次轮询（≤30 秒）后自动应用。")
        return 0

    if not args.db:
        raise SystemExit("要么给 --db 写库，要么给 --out 只输出信封")

    if not os.path.isfile(args.db):
        raise SystemExit("找不到数据库：%s\n（先启动一次服务端让它建库，或检查路径）" % args.db)

    con = sqlite3.connect(args.db)
    try:
        row = con.execute("SELECT version FROM resource WHERE id=1").fetchone()
        cur = row[0] if row else 0
        if args.version <= cur and not args.force:
            raise SystemExit(
                "版本号必须递增：库里当前是 %d，你给的是 %d。\n"
                "客户端只升不降（防回滚/重放），要回滚也请用一个更大的版本号。\n"
                "确认要覆盖请加 --force。" % (cur, args.version))
        con.execute(
            "INSERT OR REPLACE INTO resource(id,version,payload,sig,updated) "
            "VALUES(1,?,?,?,strftime('%s','now'))",
            (args.version, json.dumps(payload, ensure_ascii=False), sig))
        con.commit()
        print("已发布：version %d → %d（%s）" % (cur, args.version, args.db))
    finally:
        con.close()

    print()
    print("下一步：电视下次轮询（≤30 秒）会自动拉取并应用。验证：")
    print("  adb -s <电视IP>:5555 logcat -d -s GateDiag | grep RESOURCE")
    return 0


if __name__ == "__main__":
    sys.exit(main())
