#!/usr/bin/env python3
"""开发实录 v2：竖屏 1080×1920，镜头驱动 + 旁白 + 拟音。

与横版两片的两点不同：
1. **竖屏**：`--size 1080x1920`，版式按 innerWidth/innerHeight 计算（lemo TECHNIQUE §2
   「为你要渲染的尺寸作画」）。
2. **旁白单独一行一句**，不是分段配整段：开发日志是时间线叙事，一句一个画面更贴切。
"""
from __future__ import annotations

import json
import subprocess
from pathlib import Path

from PIL import Image, ImageStat

ROOT = Path(__file__).resolve().parent.parent
A = ROOT / "assets"
W, H = 1080, 1920

# 素材：从原片抽的 6 张代表帧（都是竖屏卡片）
FRAMES = {}
for p in sorted(A.glob("frame_*.png")):
    im = Image.open(p).convert("RGB")
    FRAMES[p.stem] = {"path": p, "size": im.size,
                      "mean": ImageStat.Stat(im.resize((32, 32))).mean[0]}

# 12 句旁白 → 镜头。每句一句字幕，画面按语义选片。
SHOTS = [
    dict(v=1, img="frame_1", cam=dict(f=1.00, t=1.14, fx=0, tx=-2, fy=0, ty=1), sfx="whoosh"),
    dict(v=2, img="frame_12", cam=dict(f=1.22, t=1.04, fx=0, tx=0, fy=-2, ty=0), sfx="thump"),
    dict(v=3, img="frame_4", cam=dict(f=1.10, t=1.00, fx=0, tx=0, fy=2, ty=0), sfx="paper"),
    dict(v=4, img="frame_8", cam=dict(f=1.00, t=1.16, fx=0, tx=-2, fy=0, ty=-2), sfx="click"),
    dict(v=5, img="frame_12", cam=dict(f=1.18, t=1.02, fx=2, tx=0, fy=0, ty=0), sfx="whoosh"),
    dict(v=6, img="frame_4", cam=dict(f=1.00, t=1.12, fx=0, tx=0, fy=-1, ty=1), sfx="click"),
    dict(v=7, img="frame_12", cam=dict(f=1.14, t=1.00, fx=-2, tx=0, fy=0, ty=0), sfx="ding"),
    dict(v=8, img="frame_8", cam=dict(f=1.24, t=1.06, fx=0, tx=0, fy=0, ty=0), sfx="thump"),
    dict(v=9, img="frame_12", cam=dict(f=1.00, t=1.15, fx=0, tx=0, fy=2, ty=-2), sfx="riser"),
    dict(v=10, img="frame_8", cam=dict(f=1.12, t=1.00, fx=0, tx=1, fy=-2, ty=0), sfx="paper"),
    dict(v=11, img="frame_16", cam=dict(f=1.16, t=1.00, fx=0, tx=0, fy=0, ty=0), sfx="whoosh"),
    dict(v=12, img="frame_19", cam=dict(f=1.30, t=1.04, fx=0, tx=0, fy=0, ty=0), sfx="riser"),
]

# 字幕（数字用阿拉伯数字，TTS 用汉字 —— lemo §4 的纪律）
CAPS = {
    1: "10 月 4 日 · 接了个活儿",
    2: "孩子看电视，得先答题",
    3: "坑全在厂商固件这一层",
    4: "桌面、输入源、投屏，都能绕",
    5: "11 号凌晨 · 双端联调",
    6: "扫码 → 推送 → 装上",
    7: "桌面被接管，答题页弹出",
    8: "改时间、杀进程、切后台",
    9: "看门狗：一分钟拉一次",
    10: "26 个界面，逐个点过",
    11: "一天走完全链路自检",
    12: "知守 · 用知识守护孩子",
}

VOICE = json.load(open(A / "voice" / "voice.json"))
VDUR = {r["i"]: r["dur"] for r in VOICE}

GAP = 0.22
# 每句拆成两个镜头：前半句用原机位，后半句换一个反向机位（A/B 同素材）。
# 这样单个镜头时长减半，节奏进入 2–3s，同时不增加素材。
# B 镜头换一张别的素材（不能只用同图的另一个机位：拉片会把它们并成一个长镜头）
ALT = {"frame_1": "frame_4", "frame_4": "frame_1", "frame_8": "frame_12",
       "frame_12": "frame_8", "frame_16": "frame_19", "frame_19": "frame_16"}
SPLIT = []
for s in SHOTS:
    full = round(VDUR[s["v"]] + GAP, 3)
    a, b = round(full * 0.55, 3), round(full * 0.45, 3)
    cam = s["cam"]
    SPLIT.append(dict(s, sub=0, hold=a))
    SPLIT.append(dict(s, sub=1, hold=b, img=ALT[s["img"]],
                      cam=dict(f=cam["t"], t=cam["f"],
                               fx=cam["tx"], tx=cam["fx"],
                               fy=cam["ty"], ty=cam["fy"]),
                      sfx="click"))
SHOTS = SPLIT

t = 0.0
for s in SHOTS:
    s["start"] = round(t, 3)
    s["len"] = s.pop("hold")
    t += s["len"]
TOTAL = round(t, 3)

# 每句一个色调：冷（起因）→ 青（挖坑）→ 暖（联调）→ 金（收尾）
TINT = {1: (0, 100), 2: (-12, 104), 3: (10, 96), 4: (-20, 108),
        5: (18, 100), 6: (32, 104), 7: (-28, 98), 8: (44, 106),
        9: (8, 100), 10: (-16, 102), 11: (24, 104), 12: (0, 108)}
for s in SHOTS:
    h, sat = TINT[s["v"]]
    s["hue"] = h
    s["sat"] = sat

FX = []
for s in SHOTS:
    FX.append((s["start"], s["sfx"], 0.28))
    FX.append((s["start"] + 0.04, "click", 0.14))
# 两处静默（lemo：进入高潮前至少两处）
SILENCE = [(SHOTS[7]["start"] + 0.6, 0.7), (SHOTS[11]["start"], 0.6)]

json.dump({"total": TOTAL, "shots": SHOTS, "caps": CAPS, "fx": FX,
           "silence": SILENCE, "w": W, "h": H,
           "voice": [{"i": r["i"], "file": r["file"], "dur": r["dur"]} for r in VOICE]},
          open(ROOT / "build_plan.json", "w"), ensure_ascii=False, indent=1)

print(json.dumps({"total": TOTAL, "shots": len(SHOTS),
                  "avg_shot": round(TOTAL / len(SHOTS), 2)}, ensure_ascii=False))
