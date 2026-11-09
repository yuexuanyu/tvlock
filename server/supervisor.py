#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""容器入口：守护 remote_server.py，支持远程自更新，坏代码自动回滚。

## 为什么需要它

`POST /admin/self-update` 把新代码写进容器后需要重启才能生效。容器里没法
`docker restart` 自己，但可以让子进程退出、由本守护进程重新拉起 —— 顺带还能做
「新代码起不来就回滚」，这是直接 `os.execv` 做不到的。

## 退出码约定

- `75`：子进程主动请求重启（自更新）。守护进程立刻重新拉起，不计入失败。
- 其他非 0：崩溃。若存活时间 < 30 秒，视为「快速失败」；连续 2 次快速失败
  就把 `remote_server.py.bak` 拷回去再重启。

## 注意

本文件是**容器入口**，不是业务代码。它必须能独立跑起来（只用标准库），
否则一旦它自己坏了，容器就永远起不来。
"""

import os
import shutil
import subprocess
import sys
import time

APP = os.path.dirname(os.path.abspath(__file__))
TARGET = os.path.join(APP, "remote_server.py")
BACKUP = TARGET + ".bak"

RESTART_CODE = 75
FAST_FAIL_SECONDS = 30
MAX_FAST_FAILS = 2


def compiles(path):
    """语法层面能不能编译。比「能跑起来」弱，但足以挡住 90% 的手滑。"""
    try:
        with open(path, "rb") as f:
            compile(f.read(), path, "exec")
        return True
    except Exception as e:
        print("[supervisor] 编译失败 %s: %s" % (path, e), flush=True)
        return False


def restore_backup():
    if os.path.isfile(BACKUP) and compiles(BACKUP):
        print("[supervisor] 回滚到备份", flush=True)
        shutil.copy2(BACKUP, TARGET)
        return True
    print("[supervisor] 没有可用备份，无法回滚", flush=True)
    return False


def main():
    args = sys.argv[1:]

    if not os.path.isfile(TARGET):
        print("[supervisor] 缺少 %s" % TARGET, flush=True)
        return 1
    if not compiles(TARGET):
        if not restore_backup():
            return 1

    fast_fails = 0
    while True:
        started = time.time()
        try:
            proc = subprocess.Popen([sys.executable, TARGET] + args)
        except Exception as e:
            print("[supervisor] 拉起失败: %s" % e, flush=True)
            time.sleep(5)
            continue
        try:
            rc = proc.wait()
        except KeyboardInterrupt:
            proc.terminate()
            try:
                proc.wait(timeout=10)
            except Exception:
                proc.kill()
            print("[supervisor] 收到中断，退出", flush=True)
            return 0

        lived = time.time() - started
        print("[supervisor] 子进程退出 rc=%s 存活 %.1fs" % (rc, lived), flush=True)

        if rc == RESTART_CODE:
            print("[supervisor] 自更新重启", flush=True)
            fast_fails = 0
            continue

        if lived < FAST_FAIL_SECONDS:
            fast_fails += 1
        else:
            fast_fails = 0

        if fast_fails >= MAX_FAST_FAILS:
            print("[supervisor] 连续 %d 次快速失败" % fast_fails, flush=True)
            if restore_backup():
                fast_fails = 0
                continue
            print("[supervisor] 回滚失败，等 60 秒再试", flush=True)
            time.sleep(60)
            fast_fails = 0
            continue

        time.sleep(2)


if __name__ == "__main__":
    sys.exit(main())
