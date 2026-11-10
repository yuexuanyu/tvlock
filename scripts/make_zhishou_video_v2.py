#!/usr/bin/env python3
"""知守 · 产品演示视频 V2（三段式脚本 + edge-tts 配音 + 真实截图 + 轻推镜）"""

import asyncio, os, subprocess
import edge_tts

ROOT = "/Users/yxy/Projects/tvlock/deliverables"
TMP = "/tmp/zhishou_build_v2"
os.makedirs(TMP, exist_ok=True)

VOICE = "zh-CN-YunyangNeural"
RATE = "+8%"

SCENES = [
    ("/tmp/tv_main.png", "孩子刷手机一刷就是两小时，眼睛受不了，家长干着急。"),
    ("/tmp/tv_main.png", "知守，装在手机和电视上，看一会就要答题解锁才能继续。"),
    ("/tmp/tv_scan.png", "电视和手机都有强制休息。每二十分钟，引导孩子站起来、数到二十、往窗外看看。"),
    ("/tmp/tv_pin.png", "动态口令，孩子猜不到。答对题才能解锁，看视频变成随时复习。"),
    ("/tmp/tv_video.png", "游戏不打断，但累计时间和答题数，结束后要一口气答完。"),
    ("/tmp/tv_settings.png", "家长手机随时看、随时改规则，孩子完全察觉不到。"),
    ("/tmp/tv_main.png", "知守。用知识守护孩子。"),
]

async def make_audio(idx, text):
    path = f"{TMP}/a{idx:02d}.mp3"
    c = edge_tts.Communicate(text, VOICE, rate=RATE)
    await c.save(path)
    return path

def probe_dur(path):
    out = subprocess.check_output([
        "ffprobe", "-v", "error", "-show_entries", "format=duration",
        "-of", "default=nw=1:nk=1", path]).decode().strip()
    return float(out)

def ass_time(t):
    h = int(t // 3600); m = int((t % 3600) // 60); s = t % 60
    return f"{h}:{m:02d}:{s:05.2f}"

def build_ass(lines):
    body = ["[Script Info]", "ScriptType: v4.00+", "PlayResX: 1920", "PlayResY: 1080",
            "WrapStyle: 2", "", "[V4+ Styles]", "Format: Name,Fontname,Fontsize,PrimaryColour,SecondaryColour,OutlineColour,BackColour,Bold,Italic,Underline,StrikeOut,ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,Shadow,Alignment,MarginL,MarginR,MarginV,Encoding",
            "Style: Main,PingFang SC,36,&H00FFFFFF,&H00FFFFFF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,3,0,0,2,120,120,160,1",
            "", "[Events]", "Format: Layer,Start,End,Style,Name,MarginL,MarginR,MarginV,Effect,Text"]
    for st, en, tx in lines:
        tx = tx.replace("\n", " ").replace("{", "(").replace("}", ")")
        body.append(f"Dialogue: 0,{ass_time(st)},{ass_time(en)},Main,,0,0,0,,{tx}")
    return "\n".join(body) + "\n"

async def main():
    print("═══ 1. 生成配音 ═══")
    audio_paths = []
    for i, (img, txt) in enumerate(SCENES, 1):
        p = await make_audio(i, txt)
        d = probe_dur(p)
        audio_paths.append((p, d))
        print(f"  {i}. {d:5.2f}s  {txt[:40]}")

    print("\n═══ 2. 逐页视频（1920x1080 + 轻推镜，无淡入淡出）═══")
    segs = []
    for i, ((img, txt), (apath, adur)) in enumerate(zip(SCENES, audio_paths), 1):
        out = f"{TMP}/v{i:02d}.mp4"
        dur = adur + 0.8
        vf = (f"scale=1920:1080:flags=lanczos,setsar=1,"
              f"zoompan=z='min(zoom+0.0004,1.08)':d={int(dur*30)}:"
              f"x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':s=1920x1080:fps=30")
        subprocess.run([
            "ffmpeg", "-y", "-loop", "1", "-i", img, "-i", apath,
            "-vf", vf, "-c:v", "libx264", "-preset", "medium", "-crf", "14",
            "-c:a", "aac", "-b:a", "192k", "-ar", "44100",
            "-t", f"{dur:.3f}", "-pix_fmt", "yuv420p", out
        ], check=True, capture_output=True)
        segs.append(out)
        print(f"  v{i:02d}.mp4  {dur:.2f}s")

    print("\n═══ 3. 拼接（硬切）═══")
    lst = f"{TMP}/list.txt"
    with open(lst, "w") as f:
        for s in segs:
            f.write(f"file '{s}'\n")
    concat = f"{TMP}/concat.mp4"
    subprocess.run(["ffmpeg", "-y", "-f", "concat", "-safe", "0", "-i", lst,
                    "-c", "copy", concat], check=True, capture_output=True)

    print("\n═══ 4. 提取音轨 ═══")
    bgm = f"{TMP}/bgm.mp3"
    subprocess.run(["ffmpeg", "-y", "-i", concat, "-vn", "-acodec", "libmp3lame",
                    "-b:a", "192k", bgm], check=True, capture_output=True)

    print("\n═══ 5. 生成 ASS 字幕 ═══")
    subs = []
    t = 0.0
    for i, ((img, txt), (apath, adur)) in enumerate(zip(SCENES, audio_paths), 1):
        subs.append((t + 0.25, t + adur - 0.15, txt))
        t += adur + 0.8
    ass_path = f"{TMP}/subs.ass"
    with open(ass_path, "w") as f:
        f.write(build_ass(subs))
    print(f"  ✓ 生成 {len(subs)} 条字幕，总时长 {t:.1f}s")

    print("\n═══ 6. 烧字幕 + 最终编码 ═══")
    final = f"{ROOT}/知守-演示视频.mp4"
    subprocess.run(["ffmpeg", "-y", "-i", bgm, "-vf", f"ass={ass_path}",
                    "-c:v", "libx264", "-preset", "slow", "-crf", "21",
                    "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "192k",
                    "-ar", "44100", "-movflags", "+faststart", final
    ], check=True, capture_output=True)
    print(f"\n  ✓ {final}")
    print(f"  {probe_dur(final):.1f}s")

asyncio.run(main())
