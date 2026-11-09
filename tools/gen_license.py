#!/usr/bin/env python3
"""gen_license.py —— 生成「电视答题锁」离线激活码。纯 Python3 标准库，无第三方依赖。

与 app/src/main/java/com/gathin/tvhome/license/LicenseCrypto.java 逐字节一致：
  secret      = 32 字节常量（见下；等于 ASCII "TVLock-Lic-Secret-2026-kG8!@#$%^"）
  machineCode = 电视上显示的机器码，形如 "A1B2-C3D4-E5F6"（本脚本不重新派生，直接用传入值）
  msg         = machineCode + "|" + expiryEpochDay
  mac         = HMAC_SHA256(secret, msg)
  code        = Base32(RFC4648, 无填充, mac[:10])  → 16 字符 → 每 4 位一组：XXXX-XXXX-XXXX-XXXX
  expiryEpochDay = 0 表示永久。

用法：
  python3 tools/gen_license.py A1B2-C3D4-E5F6              # 永久激活（99 元产品）
  python3 tools/gen_license.py A1B2-C3D4-E5F6 --days 30    # 从今天起 30 天有效
  python3 tools/gen_license.py A1B2-C3D4-E5F6 --expiry 20791   # 到期日=epochDay 20791（绝对日期）
  python3 tools/gen_license.py A1B2-C3D4-E5F6 --expiry 0       # 0 = 永久，等价于不给参数

  --days 与 --expiry 互斥（同时给会报错退出 2，不会静默只认其中一个）：
    --days N     相对天数，方便「再给 30 天」；缺点是每次算出的到期日不同，不适合固定夹具核对。
    --expiry D   绝对到期日 epochDay（1970-01-01 起的天数），用于「发到 2027-12-31」这类确定日期，
                 以及 tools 里做固定夹具对拍。换算：date +%s 减 1970-01-01 再除 86400，或
                 python3 -c "import datetime;print((datetime.date(2027,12,31)-datetime.date(1970,1,1)).days)"

⚠ 有期限码：设备验签要在 today±3650 天窗口内搜到该 expiry 才能识别，
  所以请在发码当天（或有效期内、且不超过 10 年）使用。永久码不受此限。
"""
import argparse
import datetime
import hashlib
import hmac
import time

# 必须与 LicenseCrypto.SECRET 完全一致。改这里会让所有已发出的激活码失效。
SECRET = b"TVLock-Lic-Secret-2026-kG8!@#$%^"
assert len(SECRET) == 32, "secret 必须是 32 字节"

B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
DAY_MS = 86_400_000


def base32_encode(data: bytes) -> str:
    """RFC4648 Base32（大写 A-Z2-7，无填充），与 LicenseCrypto.base32Encode 一致。"""
    out = []
    buffer = 0
    bits = 0
    for b in data:
        buffer = (buffer << 8) | b
        bits += 8
        while bits >= 5:
            bits -= 5
            out.append(B32[(buffer >> bits) & 0x1F])
    if bits > 0:
        out.append(B32[(buffer << (5 - bits)) & 0x1F])
    return "".join(out)


def compact_code(machine: str, expiry_epoch_day: int) -> str:
    """machine + | + expiry → 16 位紧凑激活码（无横线）。"""
    msg = (machine + "|" + str(expiry_epoch_day)).encode("utf-8")
    mac = hmac.new(SECRET, msg, hashlib.sha256).digest()
    return base32_encode(mac[:10])


def format_code(compact: str) -> str:
    return "-".join(compact[i:i + 4] for i in range(0, len(compact), 4))


def normalize_machine(machine: str) -> str:
    """机器码只规整大小写与空白，保留中间的 '-'（Java 用带 '-' 的展示形式参与 HMAC）。"""
    return machine.strip().upper().replace(" ", "")


def date_of(epoch_day: int) -> str:
    try:
        return (datetime.date(1970, 1, 1) + datetime.timedelta(days=epoch_day)).isoformat()
    except Exception:
        return str(epoch_day)


def main() -> None:
    ap = argparse.ArgumentParser(description="生成电视答题锁离线激活码")
    ap.add_argument("machine", help="电视上显示的机器码，如 A1B2-C3D4-E5F6")
    # --days 与 --expiry 互斥：同时给时 argparse 会打印用法并以 exit code 2 退出，
    # 不会静默只认其中一个（静默取其一最容易发出错的码，而且事后查不出来）。
    kind_group = ap.add_mutually_exclusive_group()
    kind_group.add_argument("--days", type=int, default=None,
                            help="有期限激活：从今天起 N 天有效；缺省=永久(expiryEpochDay=0)")
    kind_group.add_argument("--expiry", type=int, default=None, metavar="EPOCH_DAY",
                            help="有期限激活：指定绝对到期日 epochDay（1970-01-01 起的天数）；"
                                 "0 = 永久（与不给参数等价）。与 --days 互斥")
    args = ap.parse_args()

    machine = normalize_machine(args.machine)
    if args.expiry is not None:
        # 负数没有意义，且会让有期限码落进「机器码不匹配」分支，直接拒绝。
        if args.expiry < 0:
            ap.error(f"--expiry 不能为负数（收到 {args.expiry}）")
        expiry = args.expiry
        kind = ("永久（expiryEpochDay=0）" if expiry == 0
                else f"指定到期 {date_of(expiry)}（epochDay={expiry}）")
    elif args.days is None:
        expiry = 0
        kind = "永久（expiryEpochDay=0）"
    else:
        today = int(time.time() * 1000) // DAY_MS
        expiry = today + args.days
        kind = f"有期限 {args.days} 天，到期 {date_of(expiry)}（epochDay={expiry}）"

    compact = compact_code(machine, expiry)
    print(f"机器码         : {machine}")
    print(f"类型           : {kind}")
    print(f"expiryEpochDay : {expiry}")
    print(f"激活码         : {format_code(compact)}")


if __name__ == "__main__":
    main()
