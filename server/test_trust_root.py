#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
P5 信任根 golden 护栏：锁定 apk_meta_sig / _canon 的逐字节行为。

背景
----
apk_meta_sig 是 OTA 元数据签名的**信任根**：手机/电视端用 Java SignedJson.canonicalBytes
算同样字节，服务端用这里的 _canon 算，两端必须逐字节一致，否则签名校验全失败
（历史上「重启丢 ota_secret.key → 题库签名全零」就是这条链路炸过）。

因此它是 P5 拆分里**唯一故意留在主文件、不抽进 modules/**的纯函数：
  - e2e_test.py:509 直接调 srv_mod.apk_meta_sig；
  - admin_self_update / publish 都依赖它；
  - 任何字节级漂移都是线上事故。

本测试不拆它，只把它当前真实行为钉成 golden：
  - _canon_str 的转义表（引号/反斜杠/换行/制表/回车/控制字符/unicode 原样）；
  - _canon 的类型分派（null/bool/int/str/list/dict，dict key 排序）；
  - apk_meta_sig = HMAC-SHA256(OTA_SECRET_HEX bytes, canon utf-8)，固定 key 下 6 组金值；
  - key 顺序无关恒等式（dict 插入顺序不同 → canon/sig 相同）。

固定 key = '00'*32，与线上密钥无关，纯确定性。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import remote_server as s

KEY = "00" * 32

# 锁定当前行为：这不是"期望应该是什么"，而是"现在是什么，任何改动都必须显式更新这里"。
GOLDEN = [
    ({}, "{}",
     "22f8eea909400af98adf3681a9f31923ef6b7fcba4abb553d92823a3e9d5c25e"),
    ({"version_code": 235, "version_name": "4.4.11"},
     '{"version_code":235,"version_name":"4.4.11"}',
     "3c6245369f4c372d21bfc611306a316781aaf18787c6190ba044fce0de588e2c"),
    ({"url": "https://x.ts.net/dl/a.apk", "sha256": "abc123", "size": 12345},
     '{"sha256":"abc123","size":12345,"url":"https://x.ts.net/dl/a.apk"}',
     "de1dc1f89352dbd06a740e08f370e94f8c72423e4f2e5a9fc1a9bd19ef1bcaad"),
    ({"name": '引号" 反斜杠\\ 换行\n 制表\t 回车\r 控制\x01'},
     '{"name":"引号\\" 反斜杠\\\\ 换行\\n 制表\\t 回车\\r 控制\\u0001"}',
     "6e09a59d642f018e9a1a221cf8e2e54cb3d2b89c33ca651bddd14f1098ac2726"),
    ({"a": [1, 2, {"b": True, "c": None}]},
     '{"a":[1,2,{"b":true,"c":null}]}',
     "80a5330bcc87df96f4244f69f0b05e0875f44cc6d9badefab685a53e86fdddd2"),
    ({"z": 1, "a": 2, "m": {"y": "ñ", "x": "中文"}},
     '{"a":2,"m":{"x":"中文","y":"ñ"},"z":1}',
     "d747b67635dfe39b9791d53ba1328842699a35263f07331800b1e1e9fc7261ce"),
]

fails = []


def check(cond, msg):
    if not cond:
        fails.append(msg)
        print("  FAIL", msg)
    else:
        print("  ok  ", msg)


def main():
    old = s.OTA_SECRET_HEX
    s.OTA_SECRET_HEX = KEY
    try:
        print("== 信任根 golden：_canon 逐字节 ==")
        for meta, canon_want, sig_want in GOLDEN:
            label = "canon " + repr(meta)[:52]
            got = s._canon(meta)
            check(got == canon_want, label + " -> " + repr(got[:70]))
            got_sig = s.apk_meta_sig(meta)
            check(got_sig == sig_want, "sig " + repr(meta)[:40] + " -> " + got_sig[:16])

        print("== 转义表逐字符 ==")
        esc = {
            '"': '\\"', "\\": "\\\\", "\n": "\\n", "\r": "\\r", "\t": "\\t",
            "\x00": "\\u0000", "\x01": "\\u0001", "\x1f": "\\u001f",
        }
        for ch, want in esc.items():
            got = s._canon_str(ch)
            check(got == '"' + want + '"', "_canon_str(%r) = %s" % (ch, got))
        # 可见/unicode 原样，不做 \uXXXX 转义
        check(s._canon_str("中文ñ😀") == '"中文ñ😀"', "unicode 原样")

        print("== 恒等式：dict key 顺序无关 ==")
        a = s._canon({"b": 1, "a": 2, "c": {"z": 3, "y": 4}})
        b = s._canon({"c": {"y": 4, "z": 3}, "a": 2, "b": 1})
        check(a == b, "canon 顺序无关")
        check(s.apk_meta_sig({"b": 1, "a": 2}) ==
              s.apk_meta_sig({"a": 2, "b": 1}), "sig 顺序无关")

        print("== 恒等式：类型分派 ==")
        check(s._canon(None) == "null", "None -> null")
        check(s._canon(True) == "true" and s._canon(False) == "false", "bool -> true/false")
        check(s._canon(0) == "0" and s._canon(-7) == "-7", "int -> 十进制")
        check(s._canon([]) == "[]" and s._canon({}) == "{}", "空容器")
    finally:
        s.OTA_SECRET_HEX = old

    if fails:
        print("TRUST-ROOT-FAIL %d/%d" % (len(fails), len(GOLDEN) * 2 + len(esc) + 7))
        sys.exit(1)
    print("TRUST-ROOT-OK %d golden + 转义/恒等式全通过" % (len(GOLDEN) * 2))


if __name__ == "__main__":
    main()
