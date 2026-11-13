#!/usr/bin/env python3
"""知守介绍片 v2：镜头驱动（shot-driven），不是幻灯片。

方法学来源（2026-11-13 用户指定的教程）：
  微信《AI当导演复刻98部奥斯卡最佳影片》→ github.com/lemomo-ai/lemo-opuscar
  读的是它的 DIRECTOR.md（导演方法）+ TECHNIQUE.md（工程方法）。核心纪律：

1. **画面是时间的函数**：`render(t)` 确定性重绘，任意帧可单独渲染。
   HyperFrames 的 GSAP timeline 等价于这个模型。
2. **先定音乐网格，再让画面对齐节拍**（Cue map first）。
3. **镜头要有语言**：每个镜头有景别/机位运动/时长与「为什么这么拍」，
   不再是「一张卡片淡入淡出」。这就是我们上一版被门禁判红的原因（44.4s 一个镜头）。
4. **声音占一半**：环境/拟音/音乐三层，每个可见动作都有声音，
   至少两处真正的静默，至少两次用声音做转场。
5. **3 秒内出钩子**，结尾回扣开头。
6. **响度 −14 LUFS**（lemo 标准，比我们原来的 −16 更符合短视频平台）。

许可合规（重要）：
  lemo-opuscar 的 docs（含 STYLE.md / 提示词）是 CC BY-NC 4.0，
  但作者额外授予「读、照做、复制、改编这些文档来制作你自己的影片，含商业片与客户片」的许可。
  我们**只学方法、不复制它的提示词与影片**，因此按该附加许可使用，并在交付物署名。
  （见 docs/46-知守介绍片v2-制作说明.md 的「许可与署名」一节）
"""
from __future__ import annotations

import json
import subprocess
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
A = ROOT / "assets"
OUT = ROOT / "renders"

# ── 音乐网格：96 BPM，每拍 0.625s，每小节 2.5s ──────────────────
BPM = 96.0
BEAT = 60.0 / BPM
BAR = BEAT * 4


def dur(p: Path) -> float:
    return float(subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration",
         "-of", "csv=p=0", str(p)], capture_output=True, text=True).stdout.strip())


# ── 镜头表 ───────────────────────────────────────────────────
# 每个镜头：段(旁白序号) / 素材 / 景别(构图) / 机位运动 / 时长(拍) / 字幕 / 拟音
# framing: full=整幅, push=推近某点, pan=横移, punch=猛推
# cam: 机位运动参数
SHOTS = [
    # ── 段1 n01（4.61s）钩子：3 秒内必须发生事情 ──────────────
    dict(seg=1, img="scene2", framing="push", cam=dict(from_scale=1.00, to_scale=1.16,
         from_x=0, to_x=-3, from_y=0, to_y=1), beats=3,
         cap="晚上 9 点，动画片一集接一集", sfx="whoosh"),
    dict(seg=1, img="scene1", framing="punch", cam=dict(from_scale=1.28, to_scale=1.02,
         from_x=2, to_x=0, from_y=-2, to_y=0), beats=2,
         cap="你一关，他就哭", sfx="thump"),
    dict(seg=1, img="scene2", framing="full", cam=dict(from_scale=1.04, to_scale=1.04,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=2,
         cap="这事儿，你管得住吗？", sfx="click"),

    # ── 段2 n02（5.66s）它叫知守：双机位同框 ────────────────
    dict(seg=2, img="scene2", framing="pan", cam=dict(from_scale=1.12, to_scale=1.12,
         from_x=5, to_x=-5, from_y=0, to_y=0), beats=3,
         cap="电视上装一个", sfx="whoosh"),
    dict(seg=2, img="p_quiz", framing="full", cam=dict(from_scale=1.10, to_scale=1.00,
         from_x=0, to_x=0, from_y=2, to_y=0), beats=3,
         cap="手机上装一个", sfx="paper"),
    dict(seg=2, img="scene2", framing="full", cam=dict(from_scale=1.00, to_scale=1.06,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="同一套规矩，自己会跑", sfx="ding"),

    # ── 段3 n03（6.12s）到点画面自己停下：核心卖点，给最长的一组 ──
    dict(seg=3, img="scene1", framing="push", cam=dict(from_scale=1.00, to_scale=1.22,
         from_x=0, to_x=-2, from_y=0, to_y=-3), beats=3,
         cap="看够时间", sfx="riser"),
    dict(seg=3, img="scene1", framing="punch", cam=dict(from_scale=1.35, to_scale=1.10,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=2,
         cap="画面自己停下", sfx="thump"),
    dict(seg=3, img="p_quiz", framing="full", cam=dict(from_scale=1.08, to_scale=1.02,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="先答一道题", sfx="click"),
    dict(seg=3, img="p_quiz", framing="push", cam=dict(from_scale=1.00, to_scale=1.18,
         from_x=0, to_x=0, from_y=2, to_y=-1), beats=2,
         cap="答不上来，就继续看不了", sfx="paper"),

    # ── 段4 n04（7.37s）口令每分钟变一次 ─────────────────────
    dict(seg=4, img="p_pin", framing="full", cam=dict(from_scale=1.12, to_scale=1.00,
         from_x=0, to_x=0, from_y=-2, to_y=0), beats=3,
         cap="屏幕上只有时间", sfx="whoosh"),
    dict(seg=4, img="p_pin", framing="punch", cam=dict(from_scale=1.30, to_scale=1.12,
         from_x=0, to_x=0, from_y=-4, to_y=-2), beats=3,
         cap="规则印在交付卡上", sfx="paper"),
    dict(seg=4, img="p_pin", framing="full", cam=dict(from_scale=1.06, to_scale=1.00,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="孩子猜不到", sfx="click"),
    dict(seg=4, img="scene4", framing="full", cam=dict(from_scale=1.00, to_scale=1.10,
         from_x=0, to_x=0, from_y=0, to_y=1), beats=3,
         cap="猜错一次，锁十分钟", sfx="thump"),

    # ── 段5 n05（6.50s）改时间也没用 ────────────────────────
    # 与段4 视觉断开：段4 停在浅色口令页，这里切深色桌面再回浅色锁定页，三次明暗跳变。
    # 否则拉片会把 4/5 段并成一个 8.7s 长镜头（门禁抓到的正是这个问题）。
    dict(seg=5, img="scene5", framing="punch", cam=dict(from_scale=1.30, to_scale=1.06,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="改手机时间也没用", sfx="thump"),
    dict(seg=5, img="scene4z", framing="full", cam=dict(from_scale=1.16, to_scale=1.00,
         from_x=2, to_x=0, from_y=0, to_y=0), beats=3,
         cap="它认网络时间", sfx="ding"),
    dict(seg=5, img="scene6", framing="pan", cam=dict(from_scale=1.10, to_scale=1.10,
         from_x=-4, to_x=4, from_y=0, to_y=0), beats=3,
         cap="锁定时长 = 家长设的观看时长", sfx="click"),

    # ── 段6 n06（6.74s）强制休息 ─────────────────────────────
    dict(seg=6, img="p_rest", framing="full", cam=dict(from_scale=1.12, to_scale=1.00,
         from_x=0, to_x=0, from_y=2, to_y=0), beats=3,
         cap="看久了，强制休息", sfx="thump"),
    dict(seg=6, img="p_rest", framing="push", cam=dict(from_scale=1.00, to_scale=1.16,
         from_x=0, to_x=0, from_y=0, to_y=-2), beats=3,
         cap="抬头、看远处、数到二十", sfx="paper"),
    dict(seg=6, img="p_rest", framing="full", cam=dict(from_scale=1.06, to_scale=1.00,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=4,
         cap="休息多久，家长自己调", sfx="ding"),

    # ── 段7 n07（6.36s）规则你定 ─────────────────────────────
    dict(seg=7, img="p_stats", framing="full", cam=dict(from_scale=1.10, to_scale=1.00,
         from_x=0, to_x=0, from_y=-2, to_y=0), beats=3,
         cap="规则你定", sfx="whoosh"),
    dict(seg=7, img="p_stats", framing="pan", cam=dict(from_scale=1.14, to_scale=1.14,
         from_x=-4, to_x=4, from_y=0, to_y=0), beats=3,
         cap="今天看了多久、答了几轮", sfx="paper"),
    dict(seg=7, img="scene7", framing="full", cam=dict(from_scale=1.00, to_scale=1.06,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="孩子那边看不到这些", sfx="click"),

    # ── 段8 n08（6.50s）游戏不打断 ───────────────────────────
    dict(seg=8, img="scene7z", framing="full", cam=dict(from_scale=1.12, to_scale=1.00,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="游戏不打断", sfx="whoosh"),
    dict(seg=8, img="scene3", framing="push", cam=dict(from_scale=1.00, to_scale=1.14,
         from_x=0, to_x=0, from_y=0, to_y=-2), beats=3,
         cap="时间和题数在后台攒着", sfx="paper"),
    dict(seg=8, img="scene3", framing="full", cam=dict(from_scale=1.08, to_scale=1.00,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="退出游戏，一次答完", sfx="ding"),

    # ── 段9 n09（2.69s）品牌收尾：回扣开头（同一个「管得住」）──
    dict(seg=9, img="scene8", framing="punch", cam=dict(from_scale=1.40, to_scale=1.06,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=2,
         cap="", sfx="riser"),
    dict(seg=9, img="scene8", framing="full", cam=dict(from_scale=1.04, to_scale=1.04,
         from_x=0, to_x=0, from_y=0, to_y=0), beats=3,
         cap="知守 · 用知识守护孩子", sfx="ding"),
]

# ── 排版：按镜头表算时间轴 ───────────────────────────────────
# 每段旁白时长决定了该段可用总时长；段内镜头按拍数比例分配。
SEG_AUDIO = {i: A / f"n{i:02d}.mp3" for i in range(1, 10)}
seg_total = {i: dur(p) + 0.30 for i, p in SEG_AUDIO.items()}   # 段尾留 0.3s 呼吸

# 按段分组
by_seg: dict[int, list[dict]] = {}
for s in SHOTS:
    by_seg.setdefault(s["seg"], []).append(s)

# 每段的主字幕（与旁白一一对应，段内不变）—— 避免 1.1s 就换一句来不及读
SEG_CAP = {
    1: "这事儿，你管得住吗？",
    2: "电视上装一个，手机上装一个",
    3: "看够时间，先答一道题",
    4: "口令每分钟变一次",
    5: "猜错一次，锁十分钟",
    6: "看久了，强制休息",
    7: "规则你定，孩子看不到",
    8: "游戏不打断，退出后一次答完",
    9: "知守 · 用知识守护孩子",
}

t = 0.0
seg_start: dict[int, float] = {}
for i in range(1, 10):
    seg_start[i] = round(t, 3)
    t += seg_total[i]
TOTAL = round(t, 3)

# 段内按 beat 权重分配时间
for seg, shots in by_seg.items():
    total_beats = sum(x["beats"] for x in shots)
    avail = seg_total[seg]
    cur = seg_start[seg]
    for s in shots:
        s["start"] = round(cur, 3)
        s["len"] = round(avail * s["beats"] / total_beats, 3)
        cur += s["len"]

# ── 拟音事件表（按 lemo「每个可见动作都有声音」）──────────────
FX: list[tuple[float, str, float]] = []
for s in SHOTS:
    if s.get("sfx"):
        FX.append((s["start"], s["sfx"], 0.30))
    if s.get("cap"):
        FX.append((s["start"] + 0.06, "click", 0.16))
# 两处真正的静默：段 5 中段与段 9 起始（文档要求「至少两处静默」）
SILENCE = [(seg_start[5] + seg_total[5] * 0.55, 0.85), (seg_start[9], 0.75)]

json.dump({"total": TOTAL, "seg_start": seg_start, "seg_cap": SEG_CAP, "shots": SHOTS,
           "fx": FX, "silence": SILENCE},
          open(ROOT / "build_plan.json", "w"), ensure_ascii=False, indent=1)

print(json.dumps({"total": TOTAL,
                  "shots": len(SHOTS),
                  "avg_shot": round(TOTAL / len(SHOTS), 2),
                  "seg_start": seg_start}, ensure_ascii=False, indent=1))
