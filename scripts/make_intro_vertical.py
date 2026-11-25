#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""知守介绍视频 · 竖屏9:16 无声画面版（真实截图+推镜+字幕+BGM，留真人头像位）
用法:
  python3 make_intro_vertical.py --preview     # 只生成3张关键帧PNG供检查
  python3 make_intro_vertical.py               # 全量渲染到 deliverables/知守介绍视频-竖屏.mp4
"""
import argparse, math, os, subprocess, sys
from PIL import Image, ImageDraw, ImageFont, ImageFilter

ROOT = "/Users/yxy/Projects/tvlock"
OUT = os.path.join(ROOT, "deliverables")
W, H, FPS = 1080, 1920, 20
FONT = "/System/Library/Fonts/Hiragino Sans GB.ttc"
FONT_B = "/System/Library/Fonts/STHeiti Medium.ttc"

# (秒起, 秒止, 图片路径, 字幕, 推镜起点, 推镜终点, 暗化系数)
SHOTS = [
    (0,   8,  "demo/tv_desktop.png",                    "晚上九点，一集接一集",        1.00, 1.10, 0.92),
    (8,   16, "demo/tv_desktop.png",                    "眼睛受不了，家长干着急",      1.10, 1.02, 0.78),
    (16,  24, "demo/phone_quiz.png",                    "手机、电视，都装一个",        1.02, 1.12, 1.00),
    (24,  34, "video/public/img_phone/p_quiz.jpg",      "看够时间，先答一道题",        1.06, 1.00, 1.00),
    (34,  43, "/tmp/web_svg_diagram.png",               "题，是课本里学过的",          1.00, 1.14, 1.00),
    (43,  50, "demo/phone_quiz.png",                    "答错再来，答对十天不烦",      1.02, 1.10, 1.00),
    (50,  60, "/tmp/write_ui_after.png",                "「这题我不会」→ 一步一步讲",  1.08, 1.00, 1.00),
    (60,  67, "/tmp/gamemap_final.png",                 "闯关地图，边玩边闯",          1.00, 1.10, 1.00),
    (67,  72, "/tmp/web_report1.png",                   "哪科错得多，我心里有数",      1.06, 1.00, 1.00),
    (72,  82, "/tmp/map_413.png",                       "不会为一道题卡住",            1.00, 1.12, 1.00),
    (82,  84, "demo/phone_quiz.png",                    "知守 · 用知识，管住时间",     1.10, 1.02, 1.00),
]

def fnt(size, bold=False):
    return ImageFont.truetype(FONT_B if bold else FONT, size)

def src_path(p):
    return p if p.startswith("/") else os.path.join(ROOT, p)

def make_base(p, darken):
    """预合成一张 1080x1920 截图层：模糊背景铺满 + 清晰主体 contain 居中 + 暗化"""
    im = Image.open(src_path(p)).convert("RGB")
    # 模糊背景
    bg = im.copy(); bg.thumbnail((W, H))
    bgfull = Image.new("RGB", (W, H), (10, 16, 28))
    # cover 铺满
    scale = max(W / bg.width, H / bg.height)
    bg = bg.resize((int(bg.width*scale), int(bg.height*scale)))
    bgfull.paste(bg, ((W-bg.width)//2, (H-bg.height)//2))
    bgfull = bgfull.filter(ImageFilter.GaussianBlur(28))
    # 清晰主体 contain，留顶部头像区与底部字幕区
    avail_top, avail_bot = 430, 330
    box_h = H - avail_top - avail_bot
    fg = im.copy()
    s = min(W*0.92/fg.width, box_h/fg.height)
    fg = fg.resize((int(fg.width*s), int(fg.height*s)), Image.LANCZOS)
    bgfull.paste(fg, ((W-fg.width)//2, avail_top+(box_h-fg.height)//2))
    if darken < 1.0:
        ov = Image.new("RGB", (W, H), (0, 0, 0))
        bgfull = Image.blend(bgfull, ov, 1.0-darken)
    return bgfull

# 预生成暗角/头像提示/字幕条（带 alpha，全镜头共用或按字幕生成）
def vignette():
    v = Image.new("L", (W, H), 0)
    d = ImageDraw.Draw(v)
    for i in range(90):
        a = int(150 * (i/90)**2)
        inset = i*6
        d.ellipse([-inset, -inset, W+inset, H+inset], outline=255-a, width=6)
    v = v.filter(ImageFilter.GaussianBlur(40))
    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    layer.putalpha(v.point(lambda x: int(x*0.55)))
    return layer

def avatar_hint():
    lay = Image.new("RGBA", (W, H), (0,0,0,0))
    d = ImageDraw.Draw(lay)
    cx, cy, r = W//2, 300, 130
    for a in range(0, 360, 18):
        import math as _m
        x0 = cx + r*_m.cos(_m.radians(a)); y0 = cy + r*_m.sin(_m.radians(a))
        x1 = cx + r*_m.cos(_m.radians(a+9)); y1 = cy + r*_m.sin(_m.radians(a+9))
        d.line([x0,y0,x1,y1], fill=(255,255,255,90), width=3)
    f = fnt(24)
    d.text((cx, cy+r+26), "（此处叠加真人头像）", font=f, fill=(255,255,255,110), anchor="ma")
    return lay

def sub_bar(text):
    lay = Image.new("RGBA", (W, H), (0,0,0,0))
    d = ImageDraw.Draw(lay)
    f = fnt(46, bold=True)
    # 测宽，自动缩放
    bb = d.textbbox((0,0), text, font=f)
    tw = bb[2]-bb[0]
    if tw > W-120:
        f = fnt(int(46*(W-120)/tw), bold=True)
        bb = d.textbbox((0,0), text, font=f); tw = bb[2]-bb[0]
    pad = 34
    x0 = (W-tw)//2 - pad; x1 = (W+tw)//2 + pad
    y0, y1 = 1630, 1752
    d.rounded_rectangle([x0,y0,x1,y1], radius=26, fill=(6,12,24,205))
    d.text((W//2, (y0+y1)//2), text, font=f, fill=(255,255,255,255), anchor="mm")
    return lay

def render_frame(base, vig, ava, sub, z):
    # 中心 zoom crop
    cw, ch = int(W/z), int(H/z)
    x0 = (W-cw)//2; y0 = (H-ch)//2
    fr = base.crop((x0,y0,x0+cw,y0+ch)).resize((W,H), Image.LANCZOS).convert("RGBA")
    fr.alpha_composite(vig); fr.alpha_composite(ava); fr.alpha_composite(sub)
    return fr.convert("RGB")

def preview():
    for idx in (3, 4, 8):
        s = SHOTS[idx]
        base = make_base(s[2], s[6])
        fr = render_frame(base, vignette(), avatar_hint(), sub_bar(s[3]), s[4])
        p = f"/tmp/intro_preview_{idx}.png"
        fr.save(p)
        print("preview", p)

def full():
    total = SHOTS[-1][1]
    outs = os.path.join(OUT, "知守介绍视频-竖屏.mp4")
    bgm = os.path.join(ROOT, "PhoneGuard/app/src/main/res/raw/challenge_bgm.mp3")
    cmd = ["ffmpeg","-y","-f","rawvideo","-pix_fmt","rgb24","-s",f"{W}x{H}",
           "-r",str(FPS),"-i","-","-i",bgm,
           "-filter_complex",f"[1:a]aloop=loop=-1:size=2e9,atrim=0:{total},volume=0.22[a]",
           "-map","0:v","-map","[a]","-c:v","libx264","-preset","veryfast","-crf","22",
           "-pix_fmt","yuv420p","-c:a","aac","-b:a","128k","-shortest",outs]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=subprocess.DEVNULL)
    vig = vignette(); ava = avatar_hint()
    bases = {}
    nframes = 0
    fade = int(0.35*FPS)
    prev_last = None
    for si, s in enumerate(SHOTS):
        a, b, img, cap, z0, z1, dk = s
        base = make_base(img, dk); sub = sub_bar(cap)
        cnt = int((b-a)*FPS)
        frames = []
        for k in range(cnt):
            t = k/max(1,cnt-1)
            z = z0 + (z1-z0)*t
            fr = render_frame(base, vig, ava, sub, z)
            # 镜头开头淡入（首镜头不淡）
            if si > 0 and k < fade:
                if prev_last is None:
                    prev_last = frames[-1] if frames else fr
                alpha = k/fade
                fr = Image.blend(prev_last, fr, alpha)
            frames.append(fr)
        prev_last = frames[-1]
        for fr in frames:
            proc.stdin.write(fr.tobytes()); nframes += 1
        print(f"shot {si+1}/{len(SHOTS)} {a}-{b}s frames={cnt}", flush=True)
    proc.stdin.close()
    rc = proc.wait()
    print("DONE rc=", rc, "frames=", nframes, "out=", outs)
    return rc

if __name__ == "__main__":
    ap = argparse.ArgumentParser(); ap.add_argument("--preview", action="store_true")
    a = ap.parse_args()
    if a.preview: preview()
    else: sys.exit(full())
