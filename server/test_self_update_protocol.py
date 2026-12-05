#!/usr/bin/env python3
"""P5a 协议分流单元测试：/admin/self-update 的 v1/v2 payload 解码。

纯函数测试，不起服务、不发网络请求、不落盘、不重启进程。
验证 docs/73「先协议后拆分」契约：
  - v1 裸源码字节路径字节完全不变（线上自更新链路零回归）；
  - v2 JSON manifest 正确解析出 entry 源码；
  - 多文件 / 路径穿越 / 缺字段全部拒绝。
"""
import hashlib
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import remote_server as srv

decode = srv.Handler._decode_self_update_payload

# 一段含三个 marker 的模拟服务端源码
SOURCE = "def main():\n    pass\nclass Handler:\n    pass\n# ThreadingHTTPServer\n"

results = []


def check(name, cond, detail=""):
    results.append((name, bool(cond)))
    mark = "  ✓ " if cond else "  ✗ "
    print(mark + name + (("  " + detail[:90]) if detail and not cond else ""))


def sha(b):
    return hashlib.sha256(b).hexdigest()


print("== v1 裸源码字节 ==")
v1 = SOURCE.encode("utf-8")
es, tx, sh, err = decode(v1)
check("v1 entry_src 字节不变", es == v1)
check("v1 text 正确", tx == SOURCE)
check("v1 sha 正确", sh == sha(v1))
check("v1 无错误", err is None)

print("== v1 非 UTF8 ==")
v1b = b"\xff\xfe" + v1
es, tx, sh, err = decode(v1b)
check("v1 非 UTF8 被拒", err == "not utf-8", str(err))

print("== v2 JSON manifest ==")
v2 = json.dumps(
    {"protocol": 2, "manifest": {"entry": "remote_server.py",
                                  "files": {"remote_server.py": SOURCE}}}
).encode("utf-8")
es, tx, sh, err = decode(v2)
check("v2 entry_src = 源码字节", es == SOURCE.encode("utf-8"), repr(es)[:60] if es else "")
check("v2 text = 源码", tx == SOURCE)
check("v2 sha = 源码 sha", sh == sha(SOURCE.encode("utf-8")))
check("v2 无错误", err is None, str(err))

print("== v2 拒绝路径 ==")
cases = [
    ("缺 manifest", {"protocol": 2}, "manifest"),
    ("entry 不允许", {"protocol": 2, "manifest": {"entry": "evil.py",
                                                 "files": {"evil.py": SOURCE}}}, "entry"),
    ("多文件", {"protocol": 2, "manifest": {"entry": "remote_server.py",
                                          "files": {"remote_server.py": SOURCE,
                                                    "x.py": "x"}}}, "不允许"),
    ("entry 源码缺失", {"protocol": 2, "manifest": {"entry": "remote_server.py",
                                                 "files": {}}}, "缺失"),
    ("manifest 非 dict", {"protocol": 2, "manifest": "bad"}, "manifest"),
    ("entry 非 str", {"protocol": 2, "manifest": {"entry": 123,
                                                "files": {}}}, "无效"),
]
for name, obj, kw in cases:
    es, tx, sh, err = decode(json.dumps(obj).encode("utf-8"))
    check("v2 " + name + " 被拒", err is not None and kw in err, str(err))

print("== 普通 JSON（非 v2）当 v1 ==")
plain = b'{"foo":1}'
es, tx, sh, err = decode(plain)
check("普通 JSON 走 v1 字节不变", es == plain and tx == '{"foo":1}' and err is None, str(err))

bad = [n for n, ok in results if not ok]
print()
if bad:
    print("失败 %d 项: %s" % (len(bad), bad))
    sys.exit(1)
print("SELFUPDATE-PROTOCOL-OK %d/%d ✅" % (len(results) - len(bad), len(results)))
