#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
电视答题锁 · 授权码 v2（非对称）签发器 —— 纯标准库，无第三方依赖。

────────────────────────────────────────────────────────────────────────────
为什么要有 v2
────────────────────────────────────────────────────────────────────────────
1.x 的 16 位激活码是 HMAC-SHA256 的截断（见 license/LicenseCrypto.java），
验证用的对称密钥必须编译进 APK —— 反编译拿到 SECRET 就能无限发码，这是
上线前安全审计判 NO-GO 的主因之一。

v2 改成 **ECDSA P-256 签名**：APK 里只有公钥（只能验、不能签），私钥只存在于
本机 keys-rotated/lic_v2_priv.json（已 .gitignore，可用环境变量 TVLOCK_LIC_KEY
指定），且 tools/ 被 scripts/package.sh 排除在交付包外。

────────────────────────────────────────────────────────────────────────────
码的格式
────────────────────────────────────────────────────────────────────────────
    TV2.<base64url(payload)>.<base64url(DER 签名)>

    payload = "<机器码>|<到期日>"       例：A1B2-C3D4-E5F6|0
              到期日 = 0 表示永久；否则是 Unix epoch day（自 1970-01-01 的天数）
    签名    = ECDSA-SHA256，DER 编码（Android 的 Signature("SHA256withECDSA") 直接吃 DER）
    base64url 不带 '=' 填充

长度：payload 约 22 字符、签名约 96 字符 → 整码约 125 字符。比 16 位长，
所以 v2 码**不走电视上的 32 键小键盘**，而是走
  adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \
      --es cmd activate --es code 'TV2.xxx' --es token <管理口令>
或手机管理页粘贴（2.1）。电视上的 16 位小键盘继续用 1.x 老码（兼容存量）。

────────────────────────────────────────────────────────────────────────────
用法
────────────────────────────────────────────────────────────────────────────
    python3 tools/gen_license_v2.py --init                 # 生成密钥对（只做一次！）
    python3 tools/gen_license_v2.py --machine A1B2-C3D4-E5F6            # 永久码
    python3 tools/gen_license_v2.py --machine A1B2-C3D4-E5F6 --days 365 # 一年
    python3 tools/gen_license_v2.py --self-test            # 本地自检（含 Java 对拍提示）
"""

import argparse
import base64
import hashlib
import hmac
import json
import os
import sys
import time

# ────────────────────────── P-256 曲线参数（NIST secp256r1） ──────────────────────────

P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
A = P - 3
B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
GX = 0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296
GY = 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5


def inv(x, m=P):
    return pow(x, m - 2, m)


def point_add(p1, p2):
    if p1 is None:
        return p2
    if p2 is None:
        return p1
    x1, y1 = p1
    x2, y2 = p2
    if x1 == x2 and (y1 + y2) % P == 0:
        return None
    if p1 == p2:
        lam = (3 * x1 * x1 + A) * inv(2 * y1) % P
    else:
        lam = (y2 - y1) * inv(x2 - x1) % P
    x3 = (lam * lam - x1 - x2) % P
    y3 = (lam * (x1 - x3) - y1) % P
    return (x3, y3)


def point_mul(k, pt):
    result = None
    addend = pt
    while k:
        if k & 1:
            result = point_add(result, addend)
        addend = point_add(addend, addend)
        k >>= 1
    return result


# ────────────────────────── 编码 ──────────────────────────

def int2bytes(v, n=32):
    return v.to_bytes(n, "big")


def b64u(data):
    return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")


def b64u_dec(s):
    pad = "=" * (-len(s) % 4)
    return base64.urlsafe_b64decode(s + pad)


def der_sig(r, s):
    """DER SEQUENCE{INTEGER r, INTEGER s} —— 和 Java/OpenSSL 的 ECDSA 签名格式一致。"""
    def der_int(v):
        b = int2bytes(v, 32).lstrip(b"\x00") or b"\x00"
        if b[0] & 0x80:
            b = b"\x00" + b
        return b"\x02" + bytes([len(b)]) + b

    body = der_int(r) + der_int(s)
    return b"\x30" + bytes([len(body)]) + body


def spki(pub_xy):
    """X.509 SubjectPublicKeyInfo（P-256 固定前缀 + 04||X||Y）。Java 用 X509EncodedKeySpec 直接读。"""
    x, y = pub_xy
    prefix = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")
    return prefix + b"\x04" + int2bytes(x) + int2bytes(y)


# ────────────────────────── 密钥 ──────────────────────────

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

# 私钥只存本机、绝不入库：优先环境变量，其次仓库根的 keys-rotated/（已 .gitignore）。
# 旧路径 tools/keys/ 仅作向后兼容回退，新装一律用 keys-rotated/。
_legacy = os.path.join(HERE, "keys", "lic_v2_priv.json")
_default = os.path.join(ROOT, "keys-rotated", "lic_v2_priv.json")
KEY_PATH = os.environ.get("TVLOCK_LIC_KEY") or (
    _default if os.path.isfile(_default) else _legacy
)


def load_key():
    if not os.path.isfile(KEY_PATH):
        sys.exit("找不到私钥 %s\n先跑一次：python3 tools/gen_license_v2.py --init" % KEY_PATH)
    with open(KEY_PATH, "r", encoding="utf-8") as f:
        return json.load(f)


def init_key(force=False):
    if os.path.isfile(KEY_PATH) and not force:
        sys.exit("私钥已存在：%s\n重新生成会让所有已发出的 v2 码全部失效。\n"
                 "确实要换密钥请加 --force，并同步替换 LicenseV2.java 里的 PUB_KEY_B64。"
                 % KEY_PATH)
    d = int.from_bytes(os.urandom(32), "big") % (N - 1) + 1
    pub = point_mul(d, (GX, GY))
    os.makedirs(os.path.dirname(KEY_PATH), exist_ok=True)
    with open(KEY_PATH, "w", encoding="utf-8") as f:
        json.dump({
            "alg": "ECDSA-P256-SHA256",
            "d": "%064x" % d,
            "pub_b64": base64.b64encode(spki(pub)).decode("ascii"),
            "created": time.strftime("%Y-%m-%d %H:%M:%S"),
        }, f, ensure_ascii=False, indent=2)
    os.chmod(KEY_PATH, 0o600)
    print("已生成私钥：%s" % KEY_PATH)
    print()
    print("把下面这一行原样填进 LicenseV2.java 的 PUB_KEY_B64（公钥，可以公开）：")
    print(base64.b64encode(spki(pub)).decode("ascii"))


# ────────────────────────── 签发 ──────────────────────────

def rfc6979_k(d, digest):
    """RFC 6979 确定性 k（HMAC-SHA256）。确定性 = 同一输入永远同一个签名，便于复现和排查。"""
    x = int2bytes(d)
    h1 = int2bytes(int.from_bytes(digest, "big") % N)
    v = b"\x01" * 32
    k = b"\x00" * 32
    k = hmac.new(k, v + b"\x00" + x + h1, hashlib.sha256).digest()
    v = hmac.new(k, v, hashlib.sha256).digest()
    k = hmac.new(k, v + b"\x01" + x + h1, hashlib.sha256).digest()
    v = hmac.new(k, v, hashlib.sha256).digest()
    while True:
        v = hmac.new(k, v, hashlib.sha256).digest()
        cand = int.from_bytes(v, "big")
        if 1 <= cand < N:
            return cand
        k = hmac.new(k, v + b"\x00", hashlib.sha256).digest()
        v = hmac.new(k, v, hashlib.sha256).digest()


def sign(payload, d):
    digest = hashlib.sha256(payload).digest()
    z = int.from_bytes(digest, "big")
    k = rfc6979_k(d, digest)
    rp = point_mul(k, (GX, GY))
    r = rp[0] % N
    s = inv(k, N) * (z + r * d) % N
    if s > N // 2:          # low-S 规范化，和主流实现保持一致
        s = N - s
    return der_sig(r, s)


def make_code(machine, epoch_day):
    key = load_key()
    d = int(key["d"], 16)
    payload = ("%s|%d" % (machine.strip().upper(), epoch_day)).encode("ascii")
    return "TV2.%s.%s" % (b64u(payload), b64u(sign(payload, d)))


def epoch_day_from_now(days):
    if days <= 0:
        return 0
    return int(time.time() // 86400) + days


def self_test():
    key = load_key()
    d = int(key["d"], 16)
    pub_der = base64.b64decode(key["pub_b64"])
    # 从 SPKI 里抠出 04||X||Y，重新算一遍公钥点，确认 d 与公钥配对
    raw = pub_der[-65:]
    assert raw[0] == 4, "SPKI 末尾不是未压缩点"
    x = int.from_bytes(raw[1:33], "big")
    y = int.from_bytes(raw[33:], "big")
    assert point_mul(d, (GX, GY)) == (x, y), "私钥与公钥不匹配"
    code = make_code("A1B2-C3D4-E5F6", 0)
    print("机器码 A1B2-C3D4-E5F6 永久码：")
    print(code)
    print("长度 %d 字符" % len(code))
    # 自验（用公钥验签，等价于电视端做的事）
    parts = code.split(".")
    payload = b64u_dec(parts[1])
    sig = b64u_dec(parts[2])
    # 解 DER
    assert sig[0] == 0x30
    idx = 2
    assert sig[idx] == 0x02
    ln = sig[idx + 1]
    r = int.from_bytes(sig[idx + 2:idx + 2 + ln], "big")
    idx = idx + 2 + ln
    assert sig[idx] == 0x02
    ln2 = sig[idx + 1]
    s = int.from_bytes(sig[idx + 2:idx + 2 + ln2], "big")
    z = int.from_bytes(hashlib.sha256(payload).digest(), "big")
    w = inv(s, N)
    u1 = z * w % N
    u2 = r * w % N
    pt = point_add(point_mul(u1, (GX, GY)), point_mul(u2, (x, y)))
    ok = pt is not None and pt[0] % N == r
    print("自验签：%s" % ("通过" if ok else "失败"))
    return 0 if ok else 1


def main():
    ap = argparse.ArgumentParser(add_help=True, description="电视答题锁 授权码 v2 签发器")
    ap.add_argument("--init", action="store_true", help="生成密钥对（只做一次）")
    ap.add_argument("--force", action="store_true", help="配合 --init：覆盖已有私钥")
    ap.add_argument("--machine", help="8/12 位机器码，电视「授权 / 激活」页显示的那串")
    ap.add_argument("--days", type=int, default=0, help="有效天数；不填 = 永久")
    ap.add_argument("--self-test", action="store_true", help="自检密钥与签名")
    args = ap.parse_args()

    if args.init:
        init_key(args.force)
        return 0
    if args.self_test:
        return self_test()
    if not args.machine:
        ap.print_help()
        return 1
    day = epoch_day_from_now(args.days)
    code = make_code(args.machine, day)
    print("机器码：%s" % args.machine.strip().upper())
    print("有效期：%s" % ("永久" if day == 0 else "%d 天（到 epoch day %d）" % (args.days, day)))
    print("激活码：")
    print(code)
    print()
    print("在电视上激活（把 <管理口令> 换成家长设置页「手机管理地址」里的 ?t= 后面那串）：")
    print("  adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \\")
    print("      --es cmd activate --es token '<管理口令>' \\")
    print("      --es code '%s'" % code)
    return 0


if __name__ == "__main__":
    sys.exit(main())
