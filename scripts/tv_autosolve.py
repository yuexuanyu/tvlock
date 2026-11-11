#!/usr/bin/env python3
"""知守电视端自动答题助手（仅用于回归测试，不是产品代码）。

用途：把「每天最多看」阈值跑满，验证 day-over 页与「家长放行 +30 分钟」。
做法：轮询 UI dump → 若在 QuizActivity 且是题目页，用四则运算算答案 → DPAD 选中最接近的选项。
限制：只处理「a × b」「a + b」「a - b」「a ÷ b」「a × b × c」这类纯算式题；其它题型跳过（用「我不会」）。
"""
from __future__ import annotations

import re
import subprocess
import sys
import time

ADB = "/Users/yxy/ohos-tools/platform-tools/adb"
DEV = "192.168.3.116:5555"


def sh(*args: str, timeout: int = 20) -> str:
    return subprocess.run([ADB, "-s", DEV, *args], capture_output=True, text=True, timeout=timeout).stdout


def focus() -> str:
    out = sh("shell", "dumpsys window | grep mCurrentFocus")
    m = re.search(r"com\.ts\.launcher/com\.gathin\.tvhome\.(\w+)", out)
    return m.group(1) if m else ""


def dump() -> list[tuple[str, str]]:
    sh("shell", "uiautomator dump /sdcard/auto.xml")
    xml = sh("shell", "cat /sdcard/auto.xml")
    return re.findall(r'text="([^"]*)"[^>]*bounds="(\[\d+,\d+\]\[\d+,\d+\])"', xml)


def solve(stem: str, opts: list[str]) -> int | None:
    s = stem.replace("×", "*").replace("÷", "/").replace("−", "-").replace("x", "*")
    nums = [int(n) for n in re.findall(r"\d+", s)]
    if not nums:
        return None
    vals: set[int] = set()
    try:
        if "*" in s and len(nums) >= 2:
            v = 1
            for n in nums:
                v *= n
            vals.add(v)
        if "+" in s and len(nums) >= 2:
            vals.add(sum(nums))
        if "-" in s and len(nums) >= 2:
            vals.add(nums[0] - nums[1])
        if "/" in s and len(nums) >= 2 and nums[1]:
            vals.add(nums[0] // nums[1])
    except Exception:
        return None
    for i, o in enumerate(opts):
        digits = re.fullmatch(r"\s*(\d+)\s*", o)
        if digits and int(digits.group(1)) in vals:
            return i
    return None


def press(key: str) -> None:
    sh("shell", "input keyevent", f"KEYCODE_{key}")
    time.sleep(0.25)


def select(index: int) -> None:
    # 选项 2×2：0 左上 1 右上 2 左下 3 右下，焦点默认在 0
    press("DPAD_DOWN") if index >= 2 else None
    if index % 2 == 1:
        press("DPAD_RIGHT")
    press("DPAD_CENTER")


def main(deadline_min: int = 22) -> None:
    end = time.time() + deadline_min * 60
    rounds = 0
    while time.time() < end:
        where = focus()
        if where != "QuizActivity":
            if where == "RestActivity":
                print("[rest] 休息页出现，按确定继续", flush=True)
                press("DPAD_CENTER")
                time.sleep(2)
                continue
            time.sleep(3)
            continue
        nodes = dump()
        texts = [t for t, _ in nodes if t.strip()]
        if any("今天的时间用完了" in t for t in texts):
            print("[dayover] 命中每日上限页", flush=True)
            return
        if not any("我不会" in t for t in texts):
            # 反馈页/完成页：按确定继续
            press("DPAD_CENTER")
            time.sleep(1.2)
            continue
        opts = [t for t in texts if re.fullmatch(r"\s*-?\d+\s*", t)]
        stem = next((t for t in texts if ("=" in t or "？" in t) and len(t) > 4), "")
        idx = solve(stem, opts[:4])
        if idx is None:
            # 不会算：用「我不会」跳过（免答券只有 1 张，之后会失败但不会锁死）
            print(f"[skip] 无法求解：{stem!r} opts={opts[:4]}", flush=True)
            sh("shell", "input keyevent", "KEYCODE_DPAD_DOWN")
            sh("shell", "input keyevent", "KEYCODE_DPAD_DOWN")
            sh("shell", "input keyevent", "KEYCODE_DPAD_CENTER")
            time.sleep(1.5)
            continue
        print(f"[answer] {stem!r} -> {opts[idx]}", flush=True)
        select(idx)
        time.sleep(1.6)
        rounds += 1
    print(f"[done] {rounds} 道", flush=True)


if __name__ == "__main__":
    main(int(sys.argv[1]) if len(sys.argv) > 1 else 22)
