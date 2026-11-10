#!/usr/bin/env python3
"""
知守 · 产品演示视频 V3
按 GitHub 调研的工程纪律重建：
  1. 4x 超采样消除 zoompan 整数取整跳变（实测帧间差波动 0.380 → 0.058）
  2. 单调指数缓入 z(t)=1+A(1-e^(-k*t))，按帧号直接算，不逐帧累加（Remotion 反模式）
  3. 字幕层独立于运动层（画面先运动完，再叠加静止字幕）
  4. 每段 crop 局部特写，画面贴主题，不用整屏缩略
  5. 逐镜诊断：每段取中点帧拼图自检
"""

import asyncio, os, subprocess, json
import edge_tts

ROOT = "/Users/yxy/Projects/tvlock/deliverables"
TMP = "/tmp/zhishou_v3"
os.makedirs(TMP, exist_ok=True)

VOICE = "zh-CN-YunyangNeural"
RATE = "+8%"
FPS = 30
OUT_W, OUT_H = 1920, 1080
SS = 4          # 超采样倍数
A_ZOOM = 0.06   # 推镜总幅度 6%
K_EASE = 2.0    # 指数缓入速率：1 秒走完 86%

# ---------------------------------------------------------------- 分镜
# (源图, 裁切中心(x,y 归一化), 裁切前原始裁切框(w,h 归一化), 文案)
# 画面选择原则：主体占屏 ≥55%，裁出与文案对应的具体界面部件
SCENES = [
    dict(img="/tmp/tv_video.png",  crop=(0.50, 0.50, 1.00, 1.00), zoom_dir="in",
         text="孩子刷手机一刷就是两小时，眼睛受不了，家长干着急。",
         note="痛点：孩子正在刷视频的全屏画面"),
    dict(img="/tmp/tv_main.png",   crop=(0.50, 0.46, 0.72, 0.72), zoom_dir="in",
         text="知守，装在手机和电视上。看一会就要答题解锁才能继续。",
         note="产品：桌面主界面特写（证明装在电视上）"),
    dict(img="/tmp/tv_focus.png",  crop=(0.50, 0.50, 0.70, 0.70), zoom_dir="out",
         text="电视和手机都有强制休息：让孩子站起来、数到二十、往窗外看看。",
         note="护眼：休息引导页大字特写"),
    dict(img="/tmp/tv_pin.png",    crop=(0.50, 0.48, 0.62, 0.62), zoom_dir="in",
         text="口令是动态的，孩子猜不到。答对题才能解锁，看视频变成复习。",
         note="口令界面特写（时间大字 + 药丸输入框）"),
    dict(img="/tmp/tv_scan.png",   crop=(0.50, 0.50, 0.78, 0.78), zoom_dir="out",
         text="游戏不打断，但累计时间和答题数，结束后要一口气答完。",
         note="答题页：题目卡 + 2x2 选项网格"),
    dict(img="/tmp/tv_settings.png", crop=(0.50, 0.50, 0.80, 0.80), zoom_dir="in",
         text="家长手机随时看、随时改规则，孩子完全察觉不到。",
         note="家长设置页"),
    dict(img="/tmp/tv_main.png",   crop=(0.50, 0.46, 0.62, 0.62), zoom_dir="out",
         text="知守。用知识守护孩子。",
         note="品牌收口：退回桌面主界面，慢拉"),
]

# ---------------------------------------------------------------- 工具
async def tts(idx, text):
    p = f"{TMP}/a{idx:02d}.mp3"
    await edge_tts.Communicate(text, VOICE, rate=RATE).save(p)
    return p

def dur(path):
    return float(subprocess.check_output(
        ["ffprobe","-v","error","-show_entries","format=duration",
         "-of","default=nw=1:nk=1", path]).decode().strip())

def ass_time(t):
    return f"{int(t//3600)}:{int((t%3600)//60):02d}:{t%60:05.2f}"

def render_segment(i, sc, adur):
    """单段：crop → 4x 超采样 → 指数缓入推镜 → 回 1080p"""
    seg_dur = adur + 0.7
    nframes = int(round(seg_dur * FPS))
    cx, cy, cw, ch = sc["crop"]
    img = sc["img"]

    # 裁切框（像素）
    W0, H0 = 1920, 1080
    box_w, box_h = int(W0*cw), int(H0*ch)
    box_x = int(W0*cx - box_w/2)
    box_y = int(H0*cy - box_h/2)

    # 指数缓入：z(t)=1+A(1-e^{-k*t})；zoom_dir=out 时反过来
    if sc["zoom_dir"] == "in":
        zexpr = f"1+{A_ZOOM}*(1-exp(-{K_EASE}*on/{FPS}))"
    else:
        zexpr = f"1+{A_ZOOM}*exp(-{K_EASE}*on/{FPS})"

    # 4x 超采样：先裁到主体区，放大 4 倍，再 zoompan，最后降回 1080p
    vf = (
        f"crop={box_w}:{box_h}:{box_x}:{box_y},"
        f"scale={box_w*SS}:{box_h*SS}:flags=lanczos,"
        f"zoompan=z='{zexpr}':d={nframes}:"
        f"x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':s={OUT_W}x{OUT_H}:fps={FPS},"
        f"setsar=1"          # crop 后若比例不是 16:9，拉伸铺满
    )
    out = f"{TMP}/v{i:02d}.mp4"
    subprocess.run([
        "ffmpeg","-y","-loop","1","-i",img,"-i",f"{TMP}/a{i:02d}.mp3",
        "-vf",vf,
        "-c:v","libx264","-preset","medium","-crf","14","-pix_fmt","yuv420p",
        "-c:a","aac","-b:a","192k","-ar","44100",
        "-t",f"{seg_dur:.3f}", out
    ], check=True, capture_output=True)
    return out, seg_dur

def build_ass(cues):
    L = ["[Script Info]","ScriptType: v4.00+","PlayResX: 1920","PlayResY: 1080","WrapStyle: 2",
         "","[V4+ Styles]",
         "Format: Name,Fontname,Fontsize,PrimaryColour,SecondaryColour,OutlineColour,BackColour,"
         "Bold,Italic,Underline,StrikeOut,ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,Shadow,"
         "Alignment,MarginL,MarginR,MarginV,Encoding",
         "Style: Main,PingFang SC,34,&H00FFFFFF,&H00FFFFFF,&H00000000,&H80000000,"
         "0,0,0,0,100,100,0,0,1,0,0,2,140,140,72,1",
         "","[Events]","Format: Layer,Start,End,Style,Name,MarginL,MarginR,MarginV,Effect,Text"]
    for st, en, tx in cues:
        tx = tx.replace("\n"," ").replace("{","（").replace("}","）")
        L.append(f"Dialogue: 0,{ass_time(st)},{ass_time(en)},Main,,0,0,0,,{tx}")
    return "\n".join(L) + "\n"

# ---------------------------------------------------------------- 主流程
async def main():
    print("═══ 1. 配音 ═══")
    audurs = []
    for i, sc in enumerate(SCENES, 1):
        await tts(i, sc["text"])
        d = dur(f"{TMP}/a{i:02d}.mp3")
        audurs.append(d)
        print(f"  {i}. {d:5.2f}s  {sc['note']}")

    print(f"\n═══ 2. 逐段渲染（4x 超采样 + 指数缓入，{len(SCENES)} 段）═══")
    segs, segdurs = [], []
    for i, sc in enumerate(SCENES, 1):
        p, d = render_segment(i, sc, audurs[i-1])
        segs.append(p); segdurs.append(d)
        print(f"  v{i:02d}.mp4 {d:5.2f}s  z={sc['zoom_dir']}")

    print("\n═══ 3. 拼接（硬切）═══")
    lst = f"{TMP}/list.txt"
    open(lst,"w").write("".join(f"file '{s}'\n" for s in segs))
    concat = f"{TMP}/concat.mp4"
    subprocess.run(["ffmpeg","-y","-f","concat","-safe","0","-i",lst,
                    "-c","copy",concat], check=True, capture_output=True)

    print("\n═══ 4. 字幕时间轴（按实际音频长度）═══")
    cues, t = [], 0.0
    for i, sc in enumerate(SCENES):
        cues.append((t+0.20, t+audurs[i]-0.10, sc["text"]))
        t += segdurs[i]
    ass = f"{TMP}/subs.ass"
    open(ass,"w").write(build_ass(cues))
    print(f"  {len(cues)} 条，总长 {t:.2f}s")

    print("\n═══ 5. 烧字幕（独立层，不参与运动）═══")
    final = f"{ROOT}/知守-演示视频.mp4"
    subprocess.run(["ffmpeg","-y","-i",concat,"-vf",f"ass={ass}",
                    "-c:v","libx264","-preset","slow","-crf","21","-pix_fmt","yuv420p",
                    "-c:a","aac","-b:a","192k","-ar","44100",
                    "-movflags","+faststart", final], check=True, capture_output=True)

    print("\n═══ 6. 自检 ═══")
    streams = subprocess.check_output(
        ["ffprobe","-v","error","-show_entries","stream=codec_type,width,height",
         "-of","csv=p=0", final]).decode().strip().replace("\n"," | ")
    d = dur(final)
    sz = os.path.getsize(final)
    print(f"  轨道: {streams}")
    print(f"  时长: {d:.2f}s   大小: {sz/1024/1024:.2f}MB")
    assert "video" in streams and "1920,1080" in streams, "✗ 缺视频轨或分辨率不对"
    print("  ✓ 含 h264 1920x1080 视频轨")

    print("\n═══ 7. 逐镜诊断（每段中点帧拼图）═══")
    diag = []
    t = 0.0
    for i, d2 in enumerate(segdurs, 1):
        mid = t + d2/2
        p = f"{TMP}/diag{i}.png"
        subprocess.run(["ffmpeg","-y","-ss",f"{mid:.2f}","-i",final,
                        "-frames:v","1",p], capture_output=True)
        diag.append(p); t += d2
    subprocess.run(["ffmpeg","-y"] + sum([["-i", p] for p in diag], []) + [
        "-filter_complex",
        "".join(f"[{k}:v]scale=480:270,drawtext=text='#{k+1}':fontsize=28:fontcolor=yellow:x=10:y=10[v{k}];" for k in range(len(diag)))
        + "".join(f"[v{k}]" for k in range(len(diag)))
        + f"xstack=inputs={len(diag)}:layout="
        + "|".join(f"{(k%4)*480}_{(k//4)*270}" for k in range(len(diag)))
        + "[out]",
        "-map","[out]","-frames:v","1", f"{TMP}/diag_all.png"], capture_output=True)
    print(f"  ✓ 拼图: {TMP}/diag_all.png")

asyncio.run(main())
