#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""电视答题锁 · 授权码生成器（开发者本地用）

⚠️ 这个文件是「售后侧」工具，**绝不随交付包发给客户**。
   package.sh 会把它排除在交付包外；如果你手动拷给客户，授权就白做了。

算法与 APK 内 `OtpLicense.java` 完全一致（已对拍）：
    机器码 = SHA-256(ANDROID_ID | 包名 | 盐) 取 8 位十进制   ← 电视上显示，本工具不需要算
    授权码 = HMAC-SHA256(KEY, 机器码 | epoch小时) 取 4 位十进制
    只认「当前小时」→ 跨小时自动失效，也就是「1 小时有效」

用法：
    python3 tools/gen_otp.py 63115221
    python3 tools/gen_otp.py 63115221 --hours 3     # 连当前小时一起算 3 个小时
    python3 tools/gen_otp.py 63115221 --at 21:00    # 指定今天某个整点（补发用）

注意：小时按 UTC epoch 计算，与电视时区无关；所以你在任何时区算，结果都对得上。
"""
import argparse
import hashlib
import hmac
import sys
import time

# 与 OtpLicense.KEY_PARTS 逐字对应（三段整数，大端拼成 12 字节）
KEY_PARTS = (0x5A3C91E7, 0x1D7B2F84, 0x6C9A03B5)


def key_bytes() -> bytes:
    k = bytearray()
    for v in KEY_PARTS:
        k += v.to_bytes(4, "big")
    return bytes(k)


def hour_bucket(offset: int = 0) -> int:
    return int(time.time()) // 3600 + offset


def code(machine: str, bucket: int) -> str:
    mac = hmac.new(key_bytes(), ("%s|%d" % (machine, bucket)).encode("utf-8"),
                   hashlib.sha256).digest()
    v = (mac[0] << 8) | mac[1]
    return "%04d" % (v % 10000)


def bucket_of_clock(clock: str) -> int:
    """--at HH:MM → 今天那个整点所在的小时桶。"""
    hh, _, mm = clock.partition(":")
    now = time.localtime()
    target = time.mktime((now.tm_year, now.tm_mon, now.tm_mday,
                          int(hh), int(mm or 0), 0, 0, 0, -1))
    return int(target) // 3600


def main() -> int:
    ap = argparse.ArgumentParser(description="电视答题锁授权码生成器（本地、离线）")
    ap.add_argument("machine", help="电视「授权码」页显示的 8 位机器码")
    ap.add_argument("--hours", type=int, default=1, help="从当前小时起连算几个（默认 1）")
    ap.add_argument("--at", help="指定今天某个整点，如 21:00（补发用）")
    a = ap.parse_args()

    m = a.machine.strip()
    if not (m.isdigit() and len(m) == 8):
        print("机器码必须是 8 位数字，例如 63115221", file=sys.stderr)
        return 1

    print("机器码：%s" % m)
    if a.at:
        b0 = bucket_of_clock(a.at)
        print("指定时刻：%s" % a.at)
        print("  授权码：%s" % code(m, b0))
        return 0

    now = int(time.time())
    left_min = (3600 - now % 3600 + 59) // 60
    print("当前时间：%s（本小时还剩 %d 分钟）"
          % (time.strftime("%Y-%m-%d %H:%M"), left_min))
    for i in range(max(1, a.hours)):
        b = hour_bucket(i)
        label = time.strftime("%H:%M", time.localtime(b * 3600))
        tail = "   ← 现在用这个" if i == 0 else ""
        print("  %s 起：%s%s" % (label, code(m, b), tail))
    print("\n提示：码只在该小时内有效；跨点后要重新算。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
