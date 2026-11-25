#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""知守介绍视频 · 最终成品：口播真人小窗 + 产品画面主屏 + 浮点推镜消抖
复用 make_zhishou_v4.py 验证过的纪律：连续浮点缩放（不取整）+ 指数缓入 + 字幕独立层。
用法:
  python3 make_intro_final.py --preview   # 只出1帧预览
  python3 make_intro_final.py             # 全片渲染成品
"""
import argparse, os, subprocess, sys, math
import cv2, numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = "/Users/yxy/Projects/tvlock"
TMP = "/tmp/intro_work"
os.makedirs(TMP, exist_ok=True)
VOICE = f"{TMP}/voice_cut.m4a"           # 已去首尾+长停顿的口播音轨(148.5s)
VOICE_SRC = "/Users/yxy/Documents/DJI_20261125095418_0038_D.MP4"
OUT = f"{ROOT}/deliverables/知守介绍视频-最终版.mp4"
W, H, FPS = 1080, 1920, 20
FONT = "/System/Library/Fonts/Hiragino Sans GB.ttc"
FONT_B = "/System/Library/Fonts/STHeiti Medium.ttc"

# 产品画面镜头 (图片, 字幕, z起, z止) —— 按148s总长比例分配
SHOTS = [
    ("demo/tv_desktop.png",               "晚上九点，一集接一集",       1.00, 1.10),
    ("demo/tv_desktop.png",               "眼睛受不了，家长干着急",     1.10, 1.02),
    ("demo/phone_quiz.png",               "手机、电视，都装一个",       1.02, 1.12),
    ("video/public/img_phone/p_quiz.jpg", "看够时间，先答一道题",       1.06, 1.00),
    ("/tmp/web_svg_diagram.png",          "题，是课本里学过的",         1.00, 1.14),
    ("demo/phone_quiz.png",               "答错再来，答对十天不烦",     1.02, 1.10),
    ("/tmp/write_ui_after.png",           "「这题我不会」→ 一步一步讲", 1.08, 1.00),
    ("/tmp/gamemap_final.png",            "闯关地图，边玩边闯",         1.00, 1.10),
    ("/tmp/web_report1.png",              "哪科错得多，我心里有数",     1.06, 1.00),
    ("/tmp/map_413.png",                  "不会为一道题卡住",           1.00, 1.12),
    ("demo/phone_quiz.png",               "知守 · 用知识，管住时间",    1.10, 1.02),
]

# 真人小窗：圆角矩形，放画面中下部（字幕上方）
WIN_W, WIN_H = 396, 495
WIN_X, WIN_Y = (W - WIN_W)//2, 1120
CORNER = 36

def dur(p):
    return float(subprocess.check_output(["ffprobe","-v","error","-show_entries",
        "format=duration","-of","csv=p=0",p]).decode().strip())

def product_base(path):
    """产品截图 -> 1080x1920 模糊底 + contain 主体（静态底图，推镜在其上做）"""
    p = path if path.startswith("/") else os.path.join(ROOT, path)
    im = cv2.imread(p)
    if im is None: raise RuntimeError(f"读不到图 {p}")
    h, w = im.shape[:2]
    # 模糊 cover 背景
    s = max(W/w, H/h)
    bg = cv2.resize(im, (int(w*s), int(h*s)), interpolation=cv2.INTER_LANCZOS4)
    bx, by = (bg.shape[1]-W)//2, (bg.shape[0]-H)//2
    bg = bg[by:by+H, bx:bx+W]
    bg = cv2.GaussianBlur(bg, (0,0), 26)
    # 清晰主体 contain（避开字幕与小窗区域）
    top, bot = 120, 620
    box_h = H - top - bot
    s2 = min((W-80)/w, box_h/h)
    fg = cv2.resize(im, (int(w*s2), int(h*s2)), interpolation=cv2.INTER_LANCZOS4)
    fy = top + (box_h-fg.shape[0])//2
    fx = (W-fg.shape[1])//2
    bg[fy:fy+fg.shape[0], fx:fx+fg.shape[1]] = fg
    return bg

def zoom(base, z):
    """浮点中心缩放（关键消抖：z为浮点，矩阵无取整）"""
    M = np.float32([[z,0,(1-z)*W/2],[0,z,(1-z)*H/2]])
    return cv2.warpAffine(base, M, (W,H), flags=cv2.INTER_LANCZOS4, borderMode=cv2.BORDER_REFLECT)

def round_mask(w, h, r):
    m = Image.new("L", (w,h), 0)
    d = ImageDraw.Draw(m)
    d.rounded_rectangle([0,0,w-1,h-1], radius=r, fill=255)
    return np.array(m)

MASK = round_mask(WIN_W, WIN_H, CORNER)
MASK3 = cv2.cvtColor(MASK, cv2.COLOR_GRAY2BGR).astype(np.float32)/255.0

def person_crop(frame):
    """从口播帧裁出真人(半身)并适配小窗宽高比"""
    h, w = frame.shape[:2]
    # Vision 框: x~[0.26,0.84], y(从顶)~[0.18,0.52]，取稍宽含肩
    x0, x1 = int(0.24*w), int(0.86*w)
    y0, y1 = int(0.16*h), int(0.58*h)
    crop = frame[y0:y1, x0:x1]
    ch, cw = crop.shape[:2]
    # cover 到小窗比例
    target = WIN_W/WIN_H
    if cw/ch > target:
        nw = int(ch*target); crop = crop[:, (cw-nw)//2:(cw+nw)//2]
    else:
        nh = int(cw/target); crop = crop[(ch-nh)//2:(ch+nh)//2, :]
    return cv2.resize(crop, (WIN_W, WIN_H), interpolation=cv2.INTER_LANCZOS4)

def put_person(canvas, frame):
    # frame 是预抽的人像特写(396x495)，已裁好，直接套圆角蒙版贴上
    if frame is None or frame.shape[:2] != (WIN_H, WIN_W):
        crop = person_crop(frame).astype(np.float32)
    else:
        crop = frame.astype(np.float32)
    roi = canvas[WIN_Y:WIN_Y+WIN_H, WIN_X:WIN_X+WIN_W].astype(np.float32)
    blended = crop*MASK3 + roi*(1-MASK3)
    canvas[WIN_Y:WIN_Y+WIN_H, WIN_X:WIN_X+WIN_W] = blended.astype(np.uint8)

def subtitle(canvas, text):
    """底部字幕独立层（PIL 画完贴回，不受推镜影响）"""
    layer = Image.new("RGBA", (W,H), (0,0,0,0))
    d = ImageDraw.Draw(layer)
    f = ImageFont.truetype(FONT_B, 44)
    bb = d.textbbox((0,0), text, font=f)
    tw = bb[2]-bb[0]
    if tw > W-100:
        f = ImageFont.truetype(FONT_B, int(44*(W-100)/tw))
        bb = d.textbbox((0,0), text, font=f); tw = bb[2]-bb[0]
    x0=(W-tw)//2-30; x1=(W+tw)//2+30; y0, y1 = 1660, 1790
    d.rounded_rectangle([x0,y0,x1,y1], radius=24, fill=(6,12,24,210))
    d.text((W//2,(y0+y1)//2), text, font=f, fill=(255,255,255,255), anchor="mm")
    arr = np.array(layer)
    a = arr[:,:,3:4].astype(np.float32)/255.0
    canvas[:] = (arr[:,:,:3].astype(np.float32)*a + canvas.astype(np.float32)*(1-a)).astype(np.uint8)

# 预抽的人像帧序列（一次顺序解码，渲染时纯查表，避免逐帧HEVC随机seek卡死）
PERSON_DIR = f"{TMP}/person"
PERSON_N = sum(1 for f in os.listdir(PERSON_DIR) if f.startswith("p") and f.endswith(".jpg")) \
           if os.path.isdir(PERSON_DIR) else 0
_PERSON_LAST = {"pidx": -1, "img": None}

def person_frame_at(idx, total, out_fps=FPS):
    """按输出帧号映射到预抽帧（预抽10fps）——idx是帧号,须除以总帧数得比例。
    人像帧按序递增访问,只需记住上一帧,相同pidx直接复用(输出20fps/人像10fps约一半命中)。"""
    if PERSON_N == 0: return None
    total_frames = out_fps * total
    pidx = min(PERSON_N-1, max(0, int(idx / total_frames * PERSON_N)))
    if pidx != _PERSON_LAST["pidx"]:
        _PERSON_LAST["img"] = cv2.imread(f"{PERSON_DIR}/p{pidx:05d}.jpg")
        _PERSON_LAST["pidx"] = pidx
    return _PERSON_LAST["img"]

def preview():
    total = dur(VOICE)
    # 取第5镜中点预览
    base = product_base(SHOTS[4][0]); sub = SHOTS[4][1]
    fr = zoom(base, SHOTS[4][2])
    pf = person_frame_at(int(total*0.4), total)
    put_person(fr, pf); subtitle(fr, sub)
    cv2.imwrite("/tmp/intro_final_preview.png", fr)
    print("preview /tmp/intro_final_preview.png  total=%.1fs" % total)

def full():
    total = dur(VOICE)
    print("voice duration %.2fs" % total, flush=True)
    # 分配镜头时长（按字幕字数粗略加权）
    weights = [max(1,len(s[1])) for s in SHOTS]
    tw = sum(weights)
    segs = []
    t = 0.0
    for (img,cap,z0,z1), wt in zip(SHOTS, weights):
        d = total*wt/tw
        segs.append((img,cap,z0,z1,t,t+d)); t += d
    cmd = ["ffmpeg","-y","-f","rawvideo","-pix_fmt","rgb24","-s",f"{W}x{H}",
           "-r",str(FPS),"-i","-","-i",VOICE,
           "-map","0:v","-map","1:a","-c:v","libx264","-preset","veryfast","-crf","22",
           "-pix_fmt","yuv420p","-c:a","aac","-b:a","192k","-shortest",OUT]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.DEVNULL)
    nf_total = int(FPS*total)
    idx = 0
    for si,(img,cap,z0,z1,ta,tb) in enumerate(segs):
        base = product_base(img)
        n = int((tb-ta)*FPS)
        for k in range(n):
            # 指数缓入（V4纪律），浮点z
            prog = k/max(1,n-1)
            z = z0 + (z1-z0)*(1-math.exp(-2.0*prog))/(1-math.exp(-2.0))
            fr = zoom(base, z)
            pf = person_frame_at(idx, total)
            if pf is not None: put_person(fr, pf)
            subtitle(fr, cap)
            proc.stdin.write(cv2.cvtColor(fr, cv2.COLOR_BGR2RGB).tobytes())
            idx += 1
        print(f"shot {si+1}/{len(segs)} frames={n}", flush=True)
    proc.stdin.close(); rc = proc.wait()
    print("DONE rc=%d frames=%d out=%s" % (rc, idx, OUT))
    return rc

if __name__ == "__main__":
    ap=argparse.ArgumentParser(); ap.add_argument("--preview",action="store_true")
    a=ap.parse_args()
    if a.preview: preview()
    else: sys.exit(full())
