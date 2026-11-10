#!/usr/bin/env python3
"""
知守 · 产品演示视频 V4（画面贴主题版）
在 V3 基础上修掉三件事：
  1. 画面选材：7 段里曾有 4 段是同一张电视桌面 → 现在每段绑定专属界面（含手机端），
     裁切框按 10% 网格精确定位，主体占屏。
  2. 字幕位置：V3 字幕压住界面底部文字 → 现在底部加半透明字幕带，字幕只落在带内。
  3. 口令页不入镜规则文字：只取「时间大字 + 输入口令」区域。
保留 V3 已验证的工程纪律：4x 超采样消抖、单调指数缓入、字幕层独立于运动层。
"""

import asyncio, os, subprocess
import edge_tts

ROOT = "/Users/yxy/Projects/tvlock/deliverables"
TMP = "/tmp/zhishou_v4"
os.makedirs(TMP, exist_ok=True)

VOICE = "zh-CN-YunyangNeural"
RATE = "+6%"
FPS = 30
OUT_W, OUT_H = 1920, 1080
SS = 4            # 超采样倍数（实测把帧间差波动 0.380 → 0.058）
K_EASE = 2.0      # 指数缓入速率
S = "/Users/yxy/Projects/tvlock/docs/screenshots/"

# 分镜：(源图, 裁切框 fx,fy,fw,fh（相对源图，已按 16:9 反算）, 推镜方向, 幅度, 文案, 备注)
SCENES = [
    dict(img="/tmp/tv_video.png", box=(0.05, 0.05, 0.90, 0.90), dir="in", amp=0.05,
         text="看着看着，画面突然停下来，先答一道题。",
         note="钩子：电视答题页（白）题干+选项"),
    dict(img="/tmp/tv_main.png", box=(0.00, 0.00, 1.00, 1.00), dir="out", amp=0.04,
         text="它叫知守，装在电视上，也装在手机上。",
         note="产品：电视桌面 + 底部已看时长状态条"),
    dict(img="/tmp/phone_main.png", box=(0.00, 0.243, 1.00, 0.2531), dir="in", amp=0.07,
         text="口令是动态的，只显示时间，孩子猜不到。",
         note="手机口令页特写：答题锁 / 11:00 / 输入口令"),
    dict(img="/tmp/tv_locked.png", box=(0.00, 0.00, 1.00, 1.00), dir="in", amp=0.05,
         text="猜错一次，直接锁十分钟。改手机时间也没用。",
         note="锁定态：口令不对，已锁定10分钟"),
    dict(img=S+"phone-14-rest.png", box=(0.00, 0.358, 1.00, 0.2531), dir="in", amp=0.06,
         text="连续看久了，强制休息：抬头，看远处，数到二十。",
         note="手机休息页：休息一下 / 眼睛和手机都歇一会儿 / 倒计时"),
    dict(img=S+"phone-13-parent-stats.png", box=(0.00, 0.140, 1.00, 0.2531), dir="in", amp=0.06,
         text="几分钟弹一次题、答对几道才放行，家长手机随时改。",
         note="家长模式：今日已用 / 本轮还剩 / 规则行"),
    dict(img="/tmp/tv_after.png", box=(0.00, 0.00, 1.00, 1.00), dir="out", amp=0.04,
         text="游戏不打断，但时长和题数都在攒，结束一口气答完。",
         note="家长设置：免打扰 / 规则配置 / 近3天观看时长"),
    dict(img="/tmp/tv_main.png", box=(0.06, 0.06, 0.88, 0.88), dir="out", amp=0.05,
         text="知守。用知识守护孩子。",
         note="品牌收口：电视桌面"),
]


async def tts(i, text):
    p = f"{TMP}/a{i:02d}.mp3"
    await edge_tts.Communicate(text, VOICE, rate=RATE).save(p)
    return p


def dur(path):
    return float(subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration",
         "-of", "default=nw=1:nk=1", path]).decode().strip())


def probe_size(path):
    out = subprocess.check_output(
        ["ffprobe", "-v", "error", "-select_streams", "v:0",
         "-show_entries", "stream=width,height", "-of", "csv=p=0", path]).decode().strip()
    w, h = out.split(",")[:2]
    return int(w), int(h)


def ass_time(t):
    return f"{int(t // 3600)}:{int((t % 3600) // 60):02d}:{t % 60:05.2f}"


def render_segment(i, sc, adur):
    seg = adur + 0.7
    n = int(round(seg * FPS))
    W0, H0 = probe_size(sc["img"])
    fx, fy, fw, fh = sc["box"]
    bw, bh = int(W0 * fw) // 2 * 2, int(H0 * fh) // 2 * 2
    bx, by = int(W0 * fx), int(H0 * fy)
    assert bx + bw <= W0 and by + bh <= H0, f"crop 越界 {sc['note']}"

    a = sc["amp"]
    if sc["dir"] == "in":
        z = f"1+{a}*(1-exp(-{K_EASE}*on/{FPS}))"
    else:
        z = f"1+{a}*exp(-{K_EASE}*on/{FPS})"

    # 统一到 16:9：先裁 → 4x 超采样到固定 16:9 画布 → 指数缓入推镜 → 输出 1080p
    TH = bh * SS
    TW = int(round(TH * 16 / 9 / 2)) * 2
    vf = (f"crop={bw}:{bh}:{bx}:{by},"
          f"scale={TW}:{TH}:flags=lanczos:force_original_aspect_ratio=increase,"
          f"crop={TW}:{TH},"
          f"zoompan=z='{z}':d={n}:x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)'"
          f":s={OUT_W}x{OUT_H}:fps={FPS},setsar=1")

    out = f"{TMP}/v{i:02d}.mp4"
    subprocess.run(["ffmpeg", "-y", "-loop", "1", "-i", sc["img"], "-i", f"{TMP}/a{i:02d}.mp3",
                    "-vf", vf,
                    "-c:v", "libx264", "-preset", "medium", "-crf", "14", "-pix_fmt", "yuv420p",
                    "-c:a", "aac", "-b:a", "192k", "-ar", "44100",
                    "-t", f"{seg:.3f}", out], check=True, capture_output=True)
    return out, seg


def build_ass(cues):
    L = ["[Script Info]", "ScriptType: v4.00+", "PlayResX: 1920", "PlayResY: 1080", "WrapStyle: 2", "",
         "[V4+ Styles]",
         "Format: Name,Fontname,Fontsize,PrimaryColour,SecondaryColour,OutlineColour,BackColour,"
         "Bold,Italic,Underline,StrikeOut,ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,Shadow,"
         "Alignment,MarginL,MarginR,MarginV,Encoding",
         # 无描边、无阴影；MarginV=48 落在底部字幕带内
         "Style: Main,PingFang SC,36,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,"
         "0,0,0,0,100,100,0.5,0,1,0,0,2,180,180,44,1",
         "", "[Events]",
         "Format: Layer,Start,End,Style,Name,MarginL,MarginR,MarginV,Effect,Text"]
    for st, en, tx in cues:
        tx = tx.replace("\n", " ").replace("{", "（").replace("}", "）")
        L.append(f"Dialogue: 0,{ass_time(st)},{ass_time(en)},Main,,0,0,0,,{tx}")
    return "\n".join(L) + "\n"


async def main():
    print("═══ 1. 配音 ═══")
    adurs = []
    for i, sc in enumerate(SCENES, 1):
        await tts(i, sc["text"])
        d = dur(f"{TMP}/a{i:02d}.mp3")
        adurs.append(d)
        print(f"  {i}. {d:5.2f}s  {sc['note']}")

    print(f"\n═══ 2. 逐段渲染（{len(SCENES)} 段，4x 超采样 + 指数缓入）═══")
    segs, sdurs = [], []
    for i, sc in enumerate(SCENES, 1):
        p, d = render_segment(i, sc, adurs[i - 1])
        segs.append(p); sdurs.append(d)
        print(f"  v{i:02d} {d:5.2f}s {sc['dir']}")
    total = sum(sdurs)
    print(f"  合计 {total:.2f}s")

    print("\n═══ 3. 硬切拼接 ═══")
    lst = f"{TMP}/list.txt"
    open(lst, "w").write("".join(f"file '{s}'\n" for s in segs))
    concat = f"{TMP}/concat.mp4"
    subprocess.run(["ffmpeg", "-y", "-f", "concat", "-safe", "0", "-i", lst,
                    "-c", "copy", concat], check=True, capture_output=True)

    print("═══ 4. 字幕时间轴 ═══")
    cues, t = [], 0.0
    for i, sc in enumerate(SCENES):
        cues.append((t + 0.25, t + adurs[i] - 0.05, sc["text"]))
        t += sdurs[i]
    assf = f"{TMP}/subs.ass"
    open(assf, "w").write(build_ass(cues))

    print("═══ 5. 底部字幕带 + 独立字幕层 ═══")
    final = f"{ROOT}/知守-演示视频.mp4"
    vf = (f"drawbox=x=0:y=ih-140:w=iw:h=140:color=black@0.55:t=fill,"
          f"drawbox=x=0:y=ih-140:w=iw:h=3:color=0x2F6BE0@0.95:t=fill,ass={assf}")
    subprocess.run(["ffmpeg", "-y", "-i", concat, "-vf", vf,
                    "-c:v", "libx264", "-preset", "slow", "-crf", "21", "-pix_fmt", "yuv420p",
                    "-c:a", "aac", "-b:a", "192k", "-ar", "44100",
                    "-movflags", "+faststart", final], check=True, capture_output=True)

    print("\n═══ 6. 自检 ═══")
    st = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "stream=codec_type,width,height",
         "-of", "csv=p=0", final]).decode().strip().replace("\n", " | ")
    print(f"  轨道 {st}")
    print(f"  时长 {dur(final):.2f}s   {(os.path.getsize(final)/1024/1024):.2f}MB")
    assert "1920,1080" in st, "✗ 分辨率不对"

    print("\n═══ 7. 逐镜诊断 ═══")
    t, diag = 0.0, []
    for i, d2 in enumerate(sdurs, 1):
        p = f"{TMP}/diag{i}.png"
        subprocess.run(["ffmpeg", "-y", "-ss", f"{t + d2/2:.2f}", "-i", final,
                        "-frames:v", "1", p], capture_output=True)
        diag.append(p); t += d2
    subprocess.run(["ffmpeg", "-y"] + sum([["-i", p] for p in diag], []) + [
        "-filter_complex",
        "".join(f"[{k}:v]scale=480:270,drawtext=text='#{k+1}':fontsize=30:fontcolor=yellow:x=12:y=12[v{k}];"
                for k in range(len(diag)))
        + "".join(f"[v{k}]" for k in range(len(diag)))
        + f"xstack=inputs={len(diag)}:layout=" + "|".join(f"{(k%4)*480}_{(k//4)*270}" for k in range(len(diag)))
        + "[out]",
        "-map", "[out]", "-frames:v", "1", f"{TMP}/diag_all.png"], capture_output=True)
    print(f"  {TMP}/diag_all.png")


asyncio.run(main())
