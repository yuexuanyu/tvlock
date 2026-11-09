#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""发布 APK 更新（OTA 路径 B）—— 登记版本元数据并签名，电视端由家长点一次完成安装。

## 为什么是「点一次」而不是全自动

普通第三方应用（非系统签名 / 非 device owner / 非 root）无法静默安装：
`INSTALL_PACKAGES` 是 signature|privileged 权限，`PackageInstaller.commit()` 必弹系统确认框。
所以路径 B 的终点是「家长在电视上点一次安装」——比运维上门好得多，但不是无人值守。

## 安全模型

元数据（版本号 / 下载地址 / 大小 / sha256）用与题库、托管配置同一套共享密钥做 HMAC-SHA256。
电视端流程：验签 → 版本必须更高 → 下载 → 校验 sha256 → 校验签名证书 → 弹系统确认。
任何一步不过都不装，并保留旧版本继续管控。

## 用法

```bash
# 1) 把 APK 放到能被电视访问的地址（同一个 Funnel 服务端最简单，见 --serve）
python3 tools/publish_apk.py \
  --apk apk/KioskLauncher-2.1.6.apk \
  --url https://erazer-msfv41qq.tail77240e.ts.net/dl/KioskLauncher-2.1.6.apk \
  --db server/data/tvlock.db

# 2) 验证：电视下次轮询后，家长设置里出现「发现新版本」
adb -s <电视IP>:5555 logcat -d -s GateDiag | grep APK_UPDATE
```

`versionCode` / `versionName` 默认用 aapt 从 APK 里读；没有 aapt 时用
`--version-code` / `--version-name` 手工指定。
"""

import argparse
import hashlib
import json
import os
import sqlite3
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from publish_resource import DEFAULT_SECRET_HEX, canonical_bytes  # noqa: E402
import hmac  # noqa: E402


def sha256_of(path):
    h = hashlib.sha256()
    size = 0
    with open(path, "rb") as f:
        while True:
            b = f.read(1024 * 1024)
            if not b:
                break
            h.update(b)
            size += len(b)
    return h.hexdigest(), size


def read_badging(aapt, apk):
    """用 aapt 读 versionCode / versionName；失败返回 (None, None)。"""
    if not aapt or not os.path.isfile(aapt):
        return None, None
    try:
        out = subprocess.run([aapt, "dump", "badging", apk],
                             capture_output=True, text=True, timeout=60).stdout
    except Exception:
        return None, None
    vc = vn = None
    for tok in out.split():
        if tok.startswith("versionCode="):
            vc = int(tok.split("=", 1)[1].strip("'"))
        elif tok.startswith("versionName="):
            vn = tok.split("=", 1)[1].strip("'")
    return vc, vn


def main():
    ap = argparse.ArgumentParser(description="发布电视答题锁 APK 更新（OTA 路径 B）")
    ap.add_argument("--apk", required=True)
    ap.add_argument("--url", required=True, help="电视能下载到的 https 地址")
    ap.add_argument("--db", help="服务端 sqlite（如 server/data/tvlock.db）")
    ap.add_argument("--out", help="只输出元数据 JSON，不写库")
    ap.add_argument("--upload", metavar="BASE_URL",
                    help="直接上传到服务端，如 https://xxx.ts.net（需 --admin-token）")
    ap.add_argument("--admin-token", default=os.environ.get("TVLOCK_ADMIN_TOKEN", ""),
                    help="服务端 --admin-token 设的口令")
    ap.add_argument("--aapt", default=os.environ.get("AAPT", ""))
    ap.add_argument("--version-code", type=int)
    ap.add_argument("--version-name")
    ap.add_argument("--secret", default=DEFAULT_SECRET_HEX)
    ap.add_argument("--force", action="store_true", help="允许版本号不递增（仅排错）")
    args = ap.parse_args()

    if not os.path.isfile(args.apk):
        raise SystemExit("找不到 APK：%s" % args.apk)
    if not args.url.lower().startswith("https://"):
        raise SystemExit("--url 必须是 https://（电视端只接受 https 下载）")

    vc, vn = args.version_code, args.version_name
    if vc is None or vn is None:
        a_vc, a_vn = read_badging(args.aapt, args.apk)
        vc = vc or a_vc
        vn = vn or a_vn
    if not vc or not vn:
        raise SystemExit("读不到版本号：用 --aapt 指定 aapt，或手工传 --version-code / --version-name")

    sha, size = sha256_of(args.apk)
    payload = {
        "version_code": int(vc),
        "version_name": str(vn),
        "url": args.url,
        "sha256": sha,
        "size": int(size),
    }
    canon = canonical_bytes(payload)
    sig = hmac.new(bytes.fromhex(args.secret), canon, hashlib.sha256).hexdigest()

    print("apk     : %s" % args.apk)
    print("version : %s (%d)" % (vn, vc))
    print("size    : %.1f KB" % (size / 1024.0))
    print("sha256  : %s" % sha)
    print("sig     : %s" % sig)

    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            json.dump(dict(payload, sig=sig), f, ensure_ascii=False, indent=2)
        print("已写出：%s" % args.out)
        return 0

    if args.upload:
        if not args.admin_token:
            raise SystemExit("上传需要 --admin-token（与服务端 --admin-token 一致）")
        import base64
        import urllib.parse
        import urllib.request
        name = os.path.basename(args.apk)
        meta_b64 = base64.urlsafe_b64encode(
            json.dumps(dict(payload, sig=sig), ensure_ascii=False).encode("utf-8")
        ).decode().rstrip("=")
        target = (args.upload.rstrip("/") + "/admin/upload-apk?name="
                  + urllib.parse.quote(name))
        with open(args.apk, "rb") as f:
            data = f.read()
        req = urllib.request.Request(target, data=data, method="POST", headers={
            "Content-Type": "application/octet-stream",
            "X-Admin-Token": args.admin_token,
            "X-Apk-Meta": meta_b64,
        })
        try:
            with urllib.request.urlopen(req, timeout=180) as r:
                print("已上传：%s" % r.read().decode("utf-8", "replace"))
        except Exception as e:
            raise SystemExit("上传失败：%s" % e)
        print("电视下次轮询（≤30 秒）后，家长设置里就会出现「发现新版本」。")
        return 0

    if not args.db:
        raise SystemExit("要么给 --db 写库，要么给 --out 只输出元数据")
    if not os.path.isfile(args.db):
        raise SystemExit("找不到数据库：%s" % args.db)

    con = sqlite3.connect(args.db)
    try:
        row = con.execute("SELECT version_code FROM apk_release WHERE id=1").fetchone()
        cur = row[0] if row else 0
        if vc <= cur and not args.force:
            raise SystemExit("版本号必须递增：库里是 %d，你给的是 %d（客户端只升不降）。"
                             "确认要覆盖请加 --force。" % (cur, vc))
        con.execute(
            "INSERT OR REPLACE INTO apk_release"
            "(id,version_code,version_name,url,sha256,size,sig,updated) "
            "VALUES(1,?,?,?,?,?,?,strftime('%s','now'))",
            (int(vc), str(vn), args.url, sha, int(size), sig))
        con.commit()
        print("已发布：versionCode %d → %d" % (cur, vc))
    finally:
        con.close()

    print()
    print("提醒：")
    print("  1) APK 必须真的能从 %s 下载到（放到服务端同一域名的静态目录最简单）" % args.url)
    print("  2) 电视端要能弹系统安装框：装机时需 `appops set com.ts.launcher REQUEST_INSTALL_PACKAGES allow`")
    print("  3) 验证：adb logcat -d -s GateDiag | grep APK_UPDATE")
    return 0


if __name__ == "__main__":
    sys.exit(main())
