#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""视觉工具箱：按参考片配方画米黄纸底、吉祥物猫、章节卡、字幕条、内容卡。

色板（来自参考片 kmeans 实测）：
  纸底 #EDEBE5 / 深场 #0D0F16 / 主蓝 #2F61BB / 浅蓝 #7CA3CE / 强调黄 #EEC463
所有函数返回 PIL.Image，供 build.py 逐帧合成。
"""
from __future__ import annotations

import math
from PIL import Image, ImageDraw, ImageFont, ImageFilter

W, H = 1920, 1080

PAPER = (237, 235, 229)
INK = (13, 15, 22)
BLUE = (47, 97, 187)
LBLUE = (124, 163, 206)
YELLOW = (238, 196, 99)
WHITE = (255, 255, 255)
GREY = (94, 86, 86)

FONT_REG = "/System/Library/Fonts/Hiragino Sans GB.ttc"
FONT_HEI = "/System/Library/Fonts/STHeiti Medium.ttc"
FONT_SONG = "/System/Library/Fonts/Supplemental/Songti.ttc"


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    path = FONT_HEI if bold else FONT_REG
    try:
        return ImageFont.truetype(path, size)
    except Exception:
        return ImageFont.load_default()


def ease_out(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return 1 - (1 - t) ** 3


def ease_back(t: float) -> float:
    t = max(0.0, min(1.0, t))
    c = 1.70158
    return 1 + (c + 1) * (t - 1) ** 3 + c * (t - 1) ** 2


def text_w(draw: ImageDraw.ImageDraw, text: str, fnt) -> int:
    b = draw.textbbox((0, 0), text, font=fnt)
    return b[2] - b[0]


def paper_bg() -> Image.Image:
    """米黄纸底 + 点阵纹理（预渲染一次复用）。"""
    im = Image.new("RGB", (W, H), PAPER)
    d = ImageDraw.Draw(im)
    # 点阵
    for x in range(24, W, 26):
        for y in range(24, H, 26):
            d.ellipse([x, y, x + 2, y + 2], fill=(214, 211, 203))
    # 四角轻微压暗，模拟纸面质感
    vig = Image.new("L", (W, H), 0)
    vd = ImageDraw.Draw(vig)
    vd.ellipse([-200, -200, W + 200, H + 200], fill=255)
    vig = vig.filter(ImageFilter.GaussianBlur(160))
    shade = Image.new("RGB", (W, H), (225, 222, 214))
    im = Image.composite(im, shade, vig)
    return im


def draw_progress_bar(d: ImageDraw.ImageDraw, progress: float) -> None:
    """顶部进度条 + 猫头游标（参考片标志性元素）。"""
    x0, x1, y = 96, W - 180, 74
    d.rounded_rectangle([x0, y - 7, x1, y + 7], radius=7, fill=(205, 214, 232))
    px = x0 + (x1 - x0) * max(0.0, min(1.0, progress))
    d.rounded_rectangle([x0, y - 7, px, y + 7], radius=7, fill=BLUE)
    # 猫头游标
    r = 25
    d.ellipse([px - r, y - r, px + r, y + r], fill=WHITE, outline=BLUE, width=3)
    d.polygon([(px - 18, y - 14), (px - 20, y - 30), (px - 6, y - 18)], fill=BLUE)
    d.polygon([(px + 18, y - 14), (px + 20, y - 30), (px + 6, y - 18)], fill=BLUE)
    d.ellipse([px - 10, y - 6, px - 5, y + 1], fill=INK)
    d.ellipse([px + 5, y - 6, px + 10, y + 1], fill=INK)


def draw_vertical_title(d: ImageDraw.ImageDraw, title: str) -> None:
    """右侧竖排书法标题（参考片"鲸囊妙计"位置）。"""
    f = font(52, bold=True)
    x = W - 96
    y = 130
    for ch in title:
        d.text((x, y), ch, font=f, fill=LBLUE, anchor="ra")
        y += 66
    # 装饰角
    d.arc([W - 150, 40, W - 40, 150], start=180, end=300, fill=BLUE, width=8)


def draw_cat(d: ImageDraw.ImageDraw, blink: bool = False, bounce: int = 0) -> None:
    """左下角蓝发猫讲解员（扁平矢量，参考片角色位）。"""
    cx, cy = 300, H - 250 + bounce
    # 身体/头发外框
    d.ellipse([cx - 235, cy - 250, cx + 235, cy + 320], fill=BLUE)
    # 双马尾
    d.ellipse([cx - 300, cy - 120, cx - 150, cy + 120], fill=BLUE)
    d.ellipse([cx + 150, cy - 120, cx + 300, cy + 120], fill=BLUE)
    # 脸
    d.ellipse([cx - 180, cy - 150, cx + 180, cy + 190], fill=(255, 248, 240))
    # 呆毛
    d.polygon([(cx - 40, cy - 245), (cx + 10, cy - 330), (cx + 30, cy - 230)], fill=BLUE)
    # 眼睛
    if blink:
        d.arc([cx - 100, cy - 30, cx - 25, cy + 20], 200, 340, fill=INK, width=8)
        d.arc([cx + 25, cy - 30, cx + 100, cy + 20], 200, 340, fill=INK, width=8)
    else:
        d.ellipse([cx - 78, cy - 55, cx - 30, cy + 45], fill=INK)
        d.ellipse([cx + 30, cy - 55, cx + 78, cy + 45], fill=INK)
        d.ellipse([cx - 68, cy - 45, cx - 48, cy - 15], fill=WHITE)
        d.ellipse([cx + 40, cy - 45, cx + 60, cy - 15], fill=WHITE)
    # 腮红
    d.ellipse([cx - 145, cy + 50, cx - 95, cy + 85], fill=(255, 190, 190))
    d.ellipse([cx + 95, cy + 50, cx + 145, cy + 85], fill=(255, 190, 190))
    # 嘴
    d.arc([cx - 22, cy + 55, cx + 22, cy + 92], 20, 160, fill=INK, width=5)


def draw_subtitle(d: ImageDraw.ImageDraw, text: str, keywords: list[str] | None = None) -> None:
    """底部黑底圆角字幕条 + 关键词标黄（参考片标志性样式）。"""
    keywords = keywords or []
    f = font(50, bold=False)
    fk = font(50, bold=True)
    # 计算宽度（按字符，中文算全宽）
    total = 0
    segs: list[tuple[str, bool]] = []
    for ch in text:
        kw = any(ch in k for k in keywords)
        segs.append((ch, kw))
        total += text_w(d, ch, fk if kw else f)
    bw = min(W - 200, total + 100)
    bx = (W - bw) / 2
    by = H - 175
    d.rounded_rectangle([bx, by, bx + bw, by + 100], radius=22, fill=(18, 20, 28))
    x = bx + 50
    for ch, kw in segs:
        fnt = fk if kw else f
        col = YELLOW if kw else WHITE
        d.text((x, by + 22), ch, font=fnt, fill=col)
        x += text_w(d, ch, fnt)


def draw_chapter_card(d: ImageDraw.ImageDraw, chapter: str, title: str, subtitle: str, t: float) -> None:
    """黑底金字章节卡（参考片转场卡）：章号 + 大标题 + 黄色副题条。"""
    # 深场背景
    d.rectangle([0, 0, W, H], fill=INK)
    # 放射光
    cx, cy = 520, H / 2
    for i in range(16):
        a = i * math.pi / 8
        r0, r1 = 180, 460
        d.line([cx + math.cos(a)*r0, cy + math.sin(a)*r0,
                cx + math.cos(a)*r1, cy + math.sin(a)*r1],
               fill=(90, 75, 30), width=7)
    # 左右箭头标
    d.polygon([(cx-120, cy-70), (cx-260, cy), (cx-120, cy+70)], fill=(210, 150, 60))
    d.polygon([(cx+120, cy-70), (cx+260, cy), (cx+120, cy+70)], fill=(210, 150, 60))
    # 章号
    d.text((880, 250), chapter, font=font(64, bold=True), fill=(120, 160, 230))
    # 大标题（自动缩放防溢出 + 逐个放大弹出）
    tsize = 190
    while tsize > 80 and text_w(d, title, font(tsize, bold=True)) > W - 1000:
        tsize -= 10
    ft = font(tsize, bold=True)
    shown = title[: max(1, int(len(title) * min(1.0, t * 1.8)))]
    d.text((870, 360), shown, font=ft, fill=WHITE)
    # 黄色副题条
    if t > 0.35:
        fsub = font(64, bold=True)
        sw = text_w(d, subtitle, fsub)
        d.rounded_rectangle([880, 640, 880 + sw + 80, 760], radius=24, fill=YELLOW)
        d.text((920, 665), subtitle, font=fsub, fill=INK)


def draw_icon(d: ImageDraw.ImageDraw, cx: float, cy: float, kind: str, r: int = 62) -> None:
    """代码绘制的扁平图标（替代 PIL 无法渲染的 emoji）。"""
    if kind in ("🎮", "game", "闯关"):
        d.rounded_rectangle([cx-r, cy-r*0.7, cx+r, cy+r*0.7], radius=18, fill=BLUE)
        d.ellipse([cx-r*0.6, cy-r*0.4, cx-r*0.2, cy], fill=WHITE)
        d.ellipse([cx+r*0.2, cy-r*0.4, cx+r*0.6, cy], fill=WHITE)
        d.line([cx-r*0.5, cy+r*0.4, cx+r*0.5, cy+r*0.4], fill=WHITE, width=7)
    elif kind in ("❤️", "heart", "爱心"):
        d.polygon([(cx, cy+r), (cx-r, cy), (cx-r*0.5, cy-r*0.8),
                   (cx, cy-r*0.4), (cx+r*0.5, cy-r*0.8), (cx+r, cy)],
                  fill=(244, 111, 111))
    elif kind in ("📈", "chart", "曲线"):
        d.line([cx-r, cy+r, cx-r, cy-r, cx+r, cy-r], fill=BLUE, width=7)
        pts = [(cx-r*0.8, cy+r*0.5), (cx-r*0.3, cy), (cx+r*0.2, cy+r*0.2), (cx+r*0.75, cy-r*0.6)]
        d.line(pts, fill=YELLOW, width=10, joint="curve")
    elif kind in ("⏱", "clock", "时段"):
        d.ellipse([cx-r*0.8, cy-r*0.8, cx+r*0.8, cy+r*0.8], outline=BLUE, width=8)
        d.line([cx, cy, cx, cy-r*0.5], fill=BLUE, width=8)
        d.line([cx, cy, cx+r*0.45, cy+r*0.2], fill=BLUE, width=8)
    elif kind in ("🛡", "shield", "防护"):
        d.polygon([(cx, cy-r), (cx+r*0.85, cy-r*0.6), (cx+r*0.7, cy+r*0.5),
                   (cx, cy+r), (cx-r*0.7, cy+r*0.5), (cx-r*0.85, cy-r*0.6)], fill=BLUE)
        d.line([(cx-r*0.35, cy), (cx-r*0.05, cy+r*0.35), (cx+r*0.4, cy-r*0.35)],
               fill=WHITE, width=9)
    elif kind in ("👨‍👩‍👧", "family", "家长"):
        for dx, dy, rr in [(-r*0.45, -r*0.2, r*0.35), (r*0.45, -r*0.2, r*0.35), (0, r*0.45, r*0.3)]:
            d.ellipse([cx+dx-rr, cy+dy-rr, cx+dx+rr, cy+dy+rr], fill=BLUE)
    elif kind in ("🎯", "target", "瞄准"):
        for rr, col in [(r, BLUE), (r*0.65, WHITE), (r*0.35, YELLOW)]:
            d.ellipse([cx-rr, cy-rr, cx+rr, cy+rr], fill=col)
    elif kind in ("⭐", "star", "星"):
        pts = []
        for i in range(10):
            a = -math.pi/2 + i*math.pi/5
            rr = r if i % 2 == 0 else r*0.45
            pts.append((cx+math.cos(a)*rr, cy+math.sin(a)*rr))
        d.polygon(pts, fill=YELLOW)
    elif kind in ("🔁", "retry", "重练"):
        d.arc([cx-r, cy-r, cx+r, cy+r], start=40, end=320, fill=BLUE, width=9)
        d.polygon([(cx-r, cy-r*0.3), (cx-r*1.1, cy+r*0.35), (cx-r*0.35, cy+r*0.05)], fill=BLUE)
    elif kind in ("📅", "calendar", "日历"):
        d.rounded_rectangle([cx-r*0.8, cy-r*0.75, cx+r*0.8, cy+r*0.8], radius=12,
                            outline=BLUE, width=7)
        d.line([cx-r*0.8, cy-r*0.3, cx+r*0.8, cy-r*0.3], fill=BLUE, width=7)
        d.ellipse([cx-r*0.35, cy, cx-r*0.15, cy+r*0.2], fill=YELLOW)
        d.ellipse([cx+r*0.15, cy, cx+r*0.35, cy+r*0.2], fill=YELLOW)
    elif kind in ("🌙", "moon", "夜晚"):
        d.ellipse([cx-r*0.8, cy-r*0.8, cx+r*0.8, cy+r*0.8], fill=YELLOW)
        d.ellipse([cx-r*0.2, cy-r*0.9, cx+r*1.0, cy+r*0.5], fill=PAPER)
    else:
        d.ellipse([cx-r*0.6, cy-r*0.6, cx+r*0.6, cy+r*0.6], fill=BLUE)


def draw_card(d: ImageDraw.ImageDraw, x: int, y: int, w: int, h: int,
              emoji: str, label: str, sub: str = "", scale: float = 1.0,
              fill=(255, 255, 255)) -> None:
    """白板内容卡：图标 + 标题 + 可选副题（参考片便签卡样式）。"""
    w2, h2 = int(w * scale), int(h * scale)
    d.rounded_rectangle([x, y, x + w2, y + h2], radius=24,
                        fill=fill, outline=(215, 210, 200), width=3)
    draw_icon(d, x + w2/2, y + h2*0.30, emoji, r=int(52*scale))
    d.text((x + w2/2, y + h2*0.66), label, font=font(int(40*scale), bold=True),
           fill=INK, anchor="mm")
    if sub:
        d.text((x + w2/2, y + h2*0.86), sub, font=font(int(26*scale)),
               fill=GREY, anchor="mm")


def draw_title(d: ImageDraw.ImageDraw, text: str, y: int = 190) -> None:
    """白板页大标题（居中，主蓝）。"""
    f = font(88, bold=True)
    d.text((W / 2, y), text, font=f, fill=BLUE, anchor="mm")


def draw_bullet(d: ImageDraw.ImageDraw, text: str, y: int, keywords: list[str] | None = None) -> None:
    """白板要点行：蓝点 + 文字 + 标黄关键词。"""
    keywords = keywords or []
    d.ellipse([470, y + 14, 490, y + 34], fill=BLUE)
    x = 520
    for ch in text:
        kw = any(ch in k for k in keywords)
        f = font(48, bold=kw)
        d.text((x, y), ch, font=f, fill=YELLOW if kw else INK)
        x += text_w(d, ch, f)
