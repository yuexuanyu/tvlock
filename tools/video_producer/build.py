#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按分镜生成知守视频（宣传片 + 讲解片）。

流水线：分镜文案 → edge-tts 逐幕合成旁白 → 量出时长 → Pillow 逐帧绘制 → ffmpeg 编码/拼接。
画面与旁白严格按幕对齐；字幕按旁白进度逐字上屏；关键词标黄。

用法：
  python3 build.py promo        # 30s 宣传片
  python3 build.py explain      # 2~3min 讲解片
  python3 build.py both
"""
from __future__ import annotations

import json
import shutil
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw

import kit

HERE = Path(__file__).resolve().parent
OUT = HERE / "out"
TMP = OUT / "_work"
FPS = 30
VOICE = "zh-CN-XiaoxiaoNeural"

# ───────────────────────────── 分镜 ─────────────────────────────
# type: chapter(黑底金字章卡) / board(白板讲解) / cards(内容卡) / cta(收尾)
PROMO = [
    dict(type="chapter", chapter="知守", title="孩子沉迷手机？", sub="每个家长都头疼的问题",
         narr="孩子一拿起手机就放不下，越管越叛逆，怎么办？", kw=["沉迷手机", "叛逆"]),
    dict(type="board", title="管不住的三个瞬间", bullets=["说好只玩十分钟，到点不肯放", "一锁定就哭闹，亲子关系变紧张", "偷偷改设置，把管控关掉"],
         narr="到点不肯放，一锁就哭闹，甚至偷偷关掉管控。", kw=["十分钟", "关掉"],
         sub="说不听、管不住、还伤感情"),
    dict(type="chapter", chapter="知守", title="把管控变成闯关", sub="孩子愿意配合的玩法",
         narr="知守，把管控变成孩子愿意参与的闯关。", kw=["闯关"]),
    dict(type="cards", title="孩子端 · 闯关打卡", cards=[("🎮", "闯关答题", "答对才能继续玩"), ("❤️", "爱心勋章", "正向激励"), ("📈", "学习曲线", "看得见的进步")],
         narr="孩子闯关答题赚时长，爱心勋章让进步看得见。", kw=["闯关答题", "时长"],
         sub="答对闯关，赢取时长"),
    dict(type="cards", title="家长端 · 温柔管控", cards=[("⏱", "时段控制", "休息/上学自动锁"), ("🛡", "防沉迷七项", "挣时长·错题加练"), ("👨‍👩‍👧", "家长授权", "排行榜要家长同意")],
         narr="家长用时段控制和防沉迷规则，管得清楚也温柔。", kw=["时段控制", "家长授权"],
         sub="管得清楚，也管得温柔"),
    dict(type="board", title="多端同步 · 一个账号", bullets=["手机：知守儿童端 + 家长端", "电视：知守电视端，遥控器闯关", "运维：一键部署与远程管理"],
         narr="手机电视多端同步，一个账号打通。", kw=["多端同步", "一个账号"],
         sub="手机 · 电视 · 运维，一个账号打通"),
    dict(type="cta", title="知守", sub="让管控，变成一场孩子愿意赢的游戏",
         narr="知守，让管控变成一场孩子愿意赢的游戏。", kw=["愿意赢"]),
]

EXPLAIN = [
    dict(type="chapter", chapter="第一章", title="知守是什么", sub="一款把管控变成闯关的家长工具",
         narr="这一期，我们完整讲一遍知守。它不是一款简单的锁屏软件，而是一套把管控变成闯关的亲子工具。", kw=["闯关", "亲子工具"]),
    dict(type="board", title="三端一体", bullets=["孩子端：闯关打卡，答对赢时长", "家长端：四栏管理，温柔管控", "电视端 + 运维助手：多端同步"],
         narr="知守由孩子端、家长端、电视端和运维助手组成，多端同步，一个账号打通。", kw=["孩子端", "家长端", "多端同步"],
         sub="孩子端 / 家长端 / 电视端 / 运维助手"),
    dict(type="chapter", chapter="第二章", title="孩子怎么玩", sub="闯关、答题、赚时长",
         narr="先看孩子端。孩子进入知守，不是被锁住，而是开始闯关。", kw=["闯关"]),
    dict(type="cards", title="闯关答题", cards=[("🎯", "选关闯关", "按年级科目出题"), ("⭐", "星级奖励", "三星奖励更多时长"), ("🔁", "答错重练", "讲解后再练一道")],
         narr="闯关按年级和科目出题，答对得星，星级换时长；答错会先给讲解，再练一道同类题。", kw=["星级", "讲解"],
         sub="答对得星，星级换时长"),
    dict(type="board", title="写一道题也支持", bullets=["语文默写：手写板逐字写，自动上屏", "英语拼写：拼写题判分", "不会做：点「没学过」换一道"],
         narr="语文默写用逐字手写板，英语拼写也能判分；实在不会，点没学过就换一道，不会卡死。", kw=["手写板", "没学过"],
         sub="默写 / 拼写 / 不会就换"),
    dict(type="chapter", chapter="第三章", title="家长怎么管", sub="今日 · 设置 · 账号 · 设备",
         narr="家长端分成今日、设置、账号、设备四栏，常用的放前面，高级设置收进折叠区。", kw=["四栏", "今日"]),
    dict(type="cards", title="防沉迷七项", cards=[("⏱", "挣时长", "答题换使用时间"), ("📅", "节假日", "调休按国务院安排"), ("🌙", "时段控制", "336格半小时网格"), ("🔒", "锁时禁改设置", "防关权限/卸载")],
         narr="防沉迷做了七件事：挣时长、错题加练、星级差异化、时段控制、节假日识别、答错重练、锁定时禁止改系统设置。", kw=["挣时长", "节假日", "时段控制"],
         sub="七项防沉迷，借鉴同类产品优点"),
    dict(type="board", title="学习看得见", bullets=["学习趋势周报：云端+本地全量数据", "掌握清单：薄弱/不稳/已掌握三分", "错题本：答错的题自动收拢"],
         narr="家长能看到近三十天的学习趋势周报，云端加本地全量数据；掌握清单把知识点分成薄弱、不稳和已掌握；错题本自动收拢答错的题。", kw=["趋势周报", "掌握清单", "错题本"],
         sub="趋势周报 + 掌握清单 + 错题本"),
    dict(type="chapter", chapter="第四章", title="老师与安全", sub="老师出题 · 家长授权榜单",
         narr="老师可以出题布置班级作业；排行榜必须家长显式授权，孩子的信息不会默认公开。", kw=["家长授权", "排行榜"]),
    dict(type="cta", title="知守", sub="让管控，变成一场孩子愿意赢的游戏",
         narr="知守，让管控变成一场孩子愿意赢的游戏。现在就试试吧。", kw=["愿意赢"]),
]

# ───────────────────────────── 工具 ─────────────────────────────
def run(cmd: list[str], **kw) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, text=True, capture_output=True, **kw)


def need(*b: str) -> None:
    for x in b:
        if shutil.which(x) is None:
            sys.exit(f"缺少依赖：{x}")


EDGE_TTS = shutil.which("edge-tts") or "/Users/yxy/.local/bin/edge-tts"


def tts(text: str, out: Path) -> float:
    """edge-tts 合成旁白，返回实际秒数。"""
    p = run([EDGE_TTS, "--voice", VOICE, "--text", text, "--write-media", str(out)])
    if p.returncode != 0 or not out.exists():
        sys.exit(f"TTS 失败：{p.stderr[-400:]}")
    d = run(["ffprobe", "-v", "error", "-show_entries", "format=duration",
             "-of", "default=nw=1:nk=1", str(out)])
    return float(d.stdout.strip())


_PAPER = None


def paper() -> Image.Image:
    global _PAPER
    if _PAPER is None:
        _PAPER = kit.paper_bg()
    return _PAPER.copy()


def render(scene: dict, local: float, dur: float, global_p: float, subtitle_on: float) -> Image.Image:
    """渲染一帧。local=本幕已过秒数；subtitle_on=字幕显示字符比例(0~1)。"""
    typ = scene["type"]
    if typ == "chapter":
        im = Image.new("RGB", (kit.W, kit.H), kit.INK)
        kit.draw_chapter_card(ImageDraw.Draw(im), scene["chapter"], scene["title"],
                              scene["sub"], min(1.0, local / 0.8))
        return im

    im = paper()
    d = ImageDraw.Draw(im)
    kit.draw_progress_bar(d, global_p)
    kit.draw_vertical_title(d, "知守")
    k = kit.ease_out(min(1.0, local / 0.45))

    if typ == "cta":
        d.rectangle([0, 0, kit.W, kit.H], fill=kit.INK)
        d.text((kit.W/2, kit.H/2 - 90), scene["title"], font=kit.font(260, bold=True),
               fill=kit.YELLOW, anchor="mm")
        sw = kit.text_w(d, scene["sub"], kit.font(58))
        d.text((kit.W/2, kit.H/2 + 160), scene["sub"], font=kit.font(58), fill=kit.WHITE,
               anchor="mm")
        return im

    if typ == "board":
        kit.draw_title(d, scene["title"])
        y0 = 330
        for i, b in enumerate(scene["bullets"]):
            dy = kit.ease_out(max(0.0, min(1.0, (local - 0.25 - i*0.35) / 0.4)))
            if dy > 0:
                d.text((520 + int((1-dy)*40), y0 + i*130 + int((1-dy)*20)), "", font=kit.font(48))
                kit.draw_bullet(d, b, y0 + i*130, scene.get("kw"))
        kit.draw_cat(d, blink=(int(local*2) % 7 == 0), bounce=int(abs(local*4 % 2 - 1) * 5))
    elif typ == "cards":
        kit.draw_title(d, scene["title"])
        cards = scene["cards"]
        n = len(cards)
        cw, ch, gap = 340, 320, 32
        total = n*cw + (n-1)*gap
        x0 = (kit.W - total)//2 + 130  # 左下猫占位，卡片右移
        for i, (emo, label, sub) in enumerate(cards):
            dy = kit.ease_out(max(0.0, min(1.0, (local - 0.2 - i*0.28) / 0.45)))
            if dy > 0:
                kit.draw_card(d, x0 + i*(cw+gap), 380 + int((1-dy)*50), cw, ch,
                              emo, label, sub, scale=0.92+0.08*dy)
        kit.draw_cat(d, blink=(int(local*2) % 9 == 0), bounce=int(abs(local*4 % 2 - 1) * 4))

    # 底部字幕条：按进度逐字上屏
    full = scene.get("sub") or scene["narr"]
    count = max(1, int(len(full) * subtitle_on))
    kit.draw_subtitle(d, full[:count], scene.get("kw"))
    return im


def build(name: str, scenes: list[dict]) -> Path:
    need("ffmpeg", "ffprobe", "edge-tts")
    seg_dir = TMP / name
    if seg_dir.exists():
        shutil.rmtree(seg_dir)
    seg_dir.mkdir(parents=True, exist_ok=True)

    # 1) 逐幕 TTS + 时长
    durs: list[float] = []
    for i, s in enumerate(scenes):
        mp3 = seg_dir / f"narr_{i:02d}.mp3"
        durs.append(tts(s["narr"], mp3))
        print(f"  TTS {i+1}/{len(scenes)}: {durs[-1]:.2f}s  {s['narr'][:20]}…")

    total = sum(durs) + 0.5 * len(scenes)  # 幕间留白
    print(f"  总时长 ≈ {total:.1f}s")

    # 2) 逐帧渲染
    frames = 0
    concat_lines = []
    for i, (s, dur) in enumerate(zip(scenes, durs)):
        d = dur + 0.5
        nframes = max(1, int(d * FPS))
        sd = seg_dir / f"seg_{i:02d}"
        sd.mkdir(exist_ok=True)
        for f in range(nframes):
            local = f / FPS
            global_p = (sum(durs[:i]) + local) / sum(durs)
            # 字幕在旁白前 80% 时间内铺满
            sub_on = min(1.0, local / (dur * 0.8 + 0.01))
            im = render(s, local, dur, global_p, sub_on)
            im.save(sd / f"f{f:05d}.jpg", quality=82)
        frames += nframes
        concat_lines.append(f"file '{sd}/f%05d.jpg'")  # 占位，实际用 ffmpeg pattern
        print(f"  渲染 {i+1}/{len(scenes)}: {nframes} 帧")

    # 3) 每幕编码成 mp4（帧序列 → 视频）
    seg_mp4 = []
    for i, s in enumerate(scenes):
        d = durs[i] + 0.5
        out_mp3 = seg_dir / f"seg_{i:02d}.mp4"
        r = run(["ffmpeg", "-y", "-loglevel", "error", "-framerate", str(FPS),
                 "-i", str(seg_dir / f"seg_{i:02d}" / "f%05d.jpg"),
                 "-frames:v", str(int(d*FPS)), "-c:v", "libx264", "-preset", "veryfast",
                 "-crf", "20", "-pix_fmt", "yuv420p", str(out_mp3)])
        if r.returncode != 0:
            sys.exit(f"编码失败 seg{i}: {r.stderr[-300:]}")
        seg_mp4.append(out_mp3)

    # 4) 拼接视频 + 旁白轨（幕间 0.5s 静音）
    vf_list = seg_dir / "vlist.txt"
    vf_list.write_text("".join(f"file '{p}'\n" for p in seg_mp4), encoding="utf-8")
    video_only = seg_dir / "video.mp4"
    r = run(["ffmpeg", "-y", "-loglevel", "error", "-f", "concat", "-safe", "0",
             "-i", str(vf_list), "-c", "copy", str(video_only)])
    if r.returncode != 0:
        sys.exit(f"视频拼接失败: {r.stderr[-300:]}")

    # 旁白：每幕前移对齐，幕间补 0.5s 静音（统一转 m4a，避免 wav/mp3 混拼失败）
    alist = seg_dir / "alist.txt"
    silence = seg_dir / "silence.m4a"
    run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi",
         "-i", "anullsrc=r=44100:cl=stereo", "-t", "0.5",
         "-c:a", "aac", "-b:a", "128k", str(silence)])
    lines = []
    for i in range(len(scenes)):
        src = seg_dir / f"narr_{i:02d}.mp3"
        dst = seg_dir / f"narr_{i:02d}.m4a"
        run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(src),
             "-c:a", "aac", "-b:a", "128k", str(dst)])
        lines.append(f"file '{dst}'\n")
        lines.append(f"file '{silence}'\n")
    alist.write_text("".join(lines), encoding="utf-8")
    narr_all = seg_dir / "narr_all.m4a"
    r = run(["ffmpeg", "-y", "-loglevel", "error", "-f", "concat", "-safe", "0",
             "-i", str(alist), "-c:a", "aac", "-b:a", "128k", str(narr_all)])
    if r.returncode != 0:
        sys.exit(f"旁白拼接失败: {r.stderr[-300:]}")

    # 5) 极轻 BGM（柔和和弦垫，-26dB）/ 最终合成
    final = OUT / f"zhishou_{name}.mp4"
    bgm = seg_dir / "bgm.m4a"
    run(["ffmpeg", "-y", "-loglevel", "error",
         "-f", "lavfi", "-i",
         f"aevalsrc='0.4*sin(2*PI*220*t)+0.3*sin(2*PI*277.2*t)+0.2*sin(2*PI*329.6*t)':s=44100:d={total:.2f}",
         "-af", "lowpass=f=900,volume=0.022", str(bgm)])
    r = run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(video_only),
             "-i", str(narr_all), "-i", str(bgm),
             "-filter_complex", "[1:a][2:a]amix=inputs=2:duration=first:dropout_transition=0[a]",
             "-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "128k",
             "-shortest", str(final)])
    if r.returncode != 0:
        sys.exit(f"最终合成失败: {r.stderr[-400:]}")
    print(f"\n完成 → {final}  ({final.stat().st_size/1024/1024:.1f} MB)")
    return final


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    TMP.mkdir(parents=True, exist_ok=True)
    arg = sys.argv[1] if len(sys.argv) > 1 else "both"
    if arg in ("promo", "both"):
        print("=== 宣传片 30s ===")
        build("promo", PROMO)
    if arg in ("explain", "both"):
        print("=== 讲解片 2~3min ===")
        build("explain", EXPLAIN)
    return 0


if __name__ == "__main__":
    sys.exit(main())
