#!/usr/bin/env python3
"""知守 · 产品演示视频生成脚本（edge-tts 配音 + 真实截图 + 轻推镜，无淡入淡出）

规格（依据 WorkBuddy 历史制作纪律）：
- 1920x1080 横版 / 30fps / libx264 preset slow crf 21（禁止 h264_videotoolbox）
- 降采样 flags=lanczos
- 配音 edge-tts 7.2.8  zh-CN-YunyangNeural（男声，标准播报口径），语速 +8%
- 每句独立生成，按句长计算该页时长，句间不重叠
- 转场：硬切 + 缓慢推镜（zoompan），全程无黑场、无 fade
- 字幕：ASS 烧录（不用 drawtext，避免 % 被吞），字号 34，无描边，半透明底条
- 品牌条 + 说明文字一律水平居中
"""
import asyncio, os, subprocess, json
import edge_tts

ROOT = "/Users/yxy/Projects/tvlock/deliverables"
TMP = "/tmp/zhishou_build"
os.makedirs(TMP, exist_ok=True)

VOICE = "zh-CN-YunyangNeural"
RATE = "+8%"

# (screenshot, narration)  —— 旁白即脚本，字幕直接用旁白文本
SCENES = [
    ("/tmp/tv_main.png",
     "孩子放学一坐下就刷视频，一个晚上不知不觉就过去了，这是每个家庭最头疼的事。"),
    ("/tmp/tv_main.png",
     "知守，装在大米电视上，用它替换掉电视自带桌面。开机就是学习视频，想换别的？得先过家长这一关。"),
    ("/tmp/tv_settings.png",
     "家长只需要一个动作：在遥控器上按菜单键，输入口令，打开家长设置，把观看时长定下来。"),
    ("/tmp/tv_video.png",
     "孩子一看视频，时间就开始累计。每五秒一次检测，只算正在看视频的时间，锁屏不算。"),
    ("/tmp/tv_pin.png",
     "时间一到，屏幕弹出数学题。答对，继续看；答错，马上锁屏。"),
    ("/tmp/tv_pin2.png",
     "口令就是屏幕上时间的小时加分钟，加起来取个位。孩子猜不出、也蒙不到。"),
    ("/tmp/tv_locked.png",
     "输错一次就锁屏，锁定的时长就是家长设的观看时长。想解开，只能等。"),
    ("/tmp/tv_scan.png",
     "手机上还有一套完整的管家。看实时画面、看每天用了多久、改规则，全都装在家长手机里。"),
    ("/tmp/tv_video.png",
     "手机上装的这套系统，孩子完全察觉不到。它只是静静地把规则守着。"),
    ("/tmp/tv_main.png",
     "没有应用商店下载、没有账号注册，不需要家长懂技术。装上就能用。"),
    ("/tmp/tv_settings.png",
     "价格：月付九块九，年付九十九，首年含上门装机。到期后，只停远程看护，本地管控照常。"),
    ("/tmp/tv_main.png",
     "知守。让看视频这件事，变成一件有边界的事。"),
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
    """lines: list of (start, end, text)"""
    body = ["[Script Info]", "ScriptType: v4.00+", "PlayResX: 1920", "PlayResY: 1080",
            "WrapStyle: 2", "", "[V4+ Styles]", "Format: Name,Fontname,Fontsize,PrimaryColour,SecondaryColour,OutlineColour,BackColour,Bold,Italic,Underline,StrikeOut,ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,Shadow,Alignment,MarginL,MarginR,MarginV,Encoding",
            "Style: Main,PingFang SC,34,&H00FFFFFF,&H00FFFFFF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,3,0,0,2,80,80,150,1",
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
        print(f"  {i:2d}. {d:5.2f}s  {txt[:34]}")

    total = sum(d for _, d in audio_paths) + 0.6 * len(SCENES)
    print(f"\n  总时长 {total:.1f}s")

    print("\n═══ 2. 逐页视频（1920x1080 + 轻推镜，无淡入淡出）═══")
    segs = []
    for i, ((img, txt), (apath, adur)) in enumerate(zip(SCENES, audio_paths), 1):
        out = f"{TMP}/v{i:02d}.mp4"
        dur = adur + 0.6
        # zoompan 轻推镜：缓慢放大 1.0 -> 1.06，全程无黑场
        vf = (f"scale=1920:1080:flags=lanczos,setsar=1,"
              f"zoompan=z='min(zoom+0.00035,1.06)':d={int(dur*30)}:"
              f"x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':s=1920x1080:fps=30")
        subprocess.run([
            "ffmpeg", "-y", "-loop", "1", "-i", img,
            "-i", apath,
            "-vf", vf,
            "-c:v", "libx264", "-preset", "medium", "-crf", "14",
            "-c:a", "aac", "-b:a", "192k", "-ar", "44100",
            "-t", f"{dur:.3f}",
            "-pix_fmt", "yuv420p",
            out], check=True, capture_output=True)
        segs.append(out)
        print(f"  v{i:02d}.mp4  {dur:.2f}s")

    print("\n═══ 3. 拼接（硬切，concat）═══")
    lst = f"{TMP}/list.txt"
    with open(lst, "w") as f:
        for s in segs:
            f.write(f"file '{s}'\n")
    concat = f"{TMP}/concat.mp4"
    subprocess.run(["ffmpeg", "-y", "-f", "concat", "-safe", "0", "-i", lst,
                    "-c", "copy", concat], check=True, capture_output=True)

    print("\n═══ 4. BGM（低音量铺底）═══")
    bgm = f"{TMP}/bgm.mp3"
    if os.path.exists("/Users/yxy/Projects/tvlock/assets/bgm.mp3"):
        subprocess.run(["ffmpeg", "-y", "-i", concat, "-i", "/Users/yxy/Projects/tvlock/assets/bgm.mp3",
                        "-filter_complex",
                        "[1:a]atrim=0:%(dur).2f,asetpts=PTS-STARTPTS,volume=0.12,afade=t=in:st=0:d=1.5[bg];"
                        "[0:a][bg]amix=inputs=2:duration=first:dropout_transition=0[a]" % {"dur": probe_dur(concat)},
                        "-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
                        bgm], check=True, capture_output=True)
    else:
        subprocess.run(["ffmpeg", "-y", "-i", concat, "-c", "copy", bgm], check=True, capture_output=True)

    print("\n═══ 5. ASS 字幕烧录 ═══")
    subs = []
    t = 0.0
    for i, ((img, txt), (apath, adur)) in enumerate(zip(SCENES, audio_paths), 1):
        subs.append((t + 0.2, t + adur - 0.1, txt))
        t += adur + 0.6
    ass_path = f"{TMP}/subs.ass"
    with open(ass_path, "w") as f:
        f.write(build_ass(subs))

    final = f"{ROOT}/知守-演示视频.mp4"
    subprocess.run(["ffmpeg", "-y", "-i", bgm,
                    "-vf", f"ass={ass_path}",
                    "-c:v", "libx264", "-preset", "slow", "-crf", "21",
                    "-pix_fmt", "yuv420p",
                    "-c:a", "aac", "-b:a", "192k", "-ar", "44100",
                    "-movflags", "+faststart",
                    final], check=True, capture_output=True)
    print(f"\n  ✓ {final}")
    print(f"  {probe_dur(final):.1f}s")


asyncio.run(main())
