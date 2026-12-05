#!/usr/bin/env python3
"""把 server/modules/*.py 的 @inline-payload 逐字节内联回单文件 server/remote_server.py。

背景（P5b 架构重构）：
  线上服务端是**单文件自更新**（/admin/self-update 推 remote_server.py 源码字节），
  server/Dockerfile 只 COPY remote_server.py + supervisor.py，supervisor 的 .bak 回滚
  也只针对 remote_server.py 一个文件。所以不能把服务端拆成运行时多文件目录 —— 那会
  让容器 ImportError 起不来、且 self-update/回滚链路全部失效。

  因此采用与 tools/sync_questiongen.py 相同的「单一真相源 + 确定性内联 + --check 护栏」：
    - 开发态：抽出纯逻辑块到 server/modules/<name>.py，放在
      `# @inline-payload:begin` / `# @inline-payload:end` 之间。
    - 部署态：本脚本把 payload 原样写回 remote_server.py 里对应的哨兵区域，生成
      的仍是单文件，Dockerfile / supervisor / self-update 链路一个字节都不用改。
    - 漂移护栏：`--check` 校验主文件内联区与模块 payload 逐字节一致，纳入 CI。

哨兵约定（主文件里）：
    # @inline:<module-name>:begin        （紧接着是模块 payload 的字节）
    ...
    # @inline:<module-name>:end
例如 server/modules/diagram_svg.py → 主文件里的
    # @inline:diagram_svg:begin
    ...
    # @inline:diagram_svg:end

用法：
    python3 tools/build_server.py            # 用模块 payload 重建主文件内联区
    python3 tools/build_server.py --check    # 只校验不写文件（CI 护栏）
"""
import argparse
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
MODULES_DIR = os.path.join(ROOT, "server", "modules")
SERVER = os.path.join(ROOT, "server", "remote_server.py")

PAYLOAD_BEGIN = "# @inline-payload:begin"
PAYLOAD_END = "# @inline-payload:end"


def module_payload(path):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    assert PAYLOAD_BEGIN in text and PAYLOAD_END in text, "模块缺 payload 哨兵: %s" % path
    body = text.split(PAYLOAD_BEGIN, 1)[1].split(PAYLOAD_END, 1)[0]
    # payload 前后各有一个换行；内联时保持 payload 原字节（含其自身首尾换行）
    return body.lstrip("\n"), body.lstrip("\n").rstrip("\n")


def inline_region(server_text, name, payload):
    """把 server_text 里 @inline:<name> 区块替换为 payload。返回新文本。"""
    bmark = "# @inline:%s:begin" % name
    emark = "# @inline:%s:end" % name
    if server_text.count(bmark) != 1 or server_text.count(emark) != 1:
        sys.exit("主文件哨兵不唯一/缺失：%s / %s" % (bmark, emark))
    b = server_text.index(bmark) + len(bmark)
    e = server_text.index(emark)
    region = server_text[b:e]  # 当前内联区（含首尾换行）
    # payload 前后各固定一个换行；rstrip 掉模块 payload 尾部的额外换行，避免漂移
    want = "\n" + payload.rstrip("\n") + "\n"
    return server_text[:b] + want + server_text[e:], region


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只校验不写文件")
    args = ap.parse_args()

    with open(SERVER, encoding="utf-8") as f:
        srv = f.read()
    orig = srv
    bad = False
    for fn in sorted(os.listdir(MODULES_DIR)):
        if not fn.endswith(".py") or fn.startswith("__"):
            continue
        name = fn[:-3]
        payload, _ = module_payload(os.path.join(MODULES_DIR, fn))
        new, current = inline_region(srv, name, payload)
        want_region = "\n" + payload.rstrip("\n") + "\n"
        ok = current == want_region
        print("%s %-16s (%d bytes)" % ("OK  " if ok else "DRIFT", name, len(payload.encode("utf-8"))))
        bad = bad or not ok
        srv = new  # 累积写回（--check 时不真正落盘）

    if args.check:
        return 1 if bad else 0
    if srv != orig:
        with open(SERVER, "w", encoding="utf-8") as f:
            f.write(srv)
        print("已重建 server/remote_server.py 内联区")
    else:
        print("无变化")
    return 0


if __name__ == "__main__":
    sys.exit(main())
