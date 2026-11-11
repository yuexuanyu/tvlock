#!/usr/bin/env python3
"""生成知守 HyperFrames 版封面（1920×1080 横版 + 1080×1440 竖版）。

纪律：文字一律水平居中（x=(w-text_w)/2 等价于 anchor="mm"）；竖版主标题不要超过画面
宽度 78%，避免抖音把 16:9 裁成竖条时被切；字体用 STHeiti Medium（PingFang.ttc 在 PIL 下打不开）。
"""
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path("/Users/yxy/Projects/tvlock/hf-zhishou")
FONT = "/System/Library/Fonts/STHeiti Medium.ttc"


def frame_at(src: Path, t: float, dst: Path) -> Path:
    subprocess.run(
        ["ffmpeg", "-y", "-v", "error", "-ss", str(t), "-i", str(src), "-frames:v", "1", str(dst)],
        check=True,
    )
    return dst


def font(size: int) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(FONT, size)


def centered(draw, text, y, f, fill, width):
    w = draw.textbbox((0, 0), text, font=f)[2]
    draw.text(((width - w) / 2, y), text, font=f, fill=fill)


def cover(w, h, title, sub, tag, out: Path):
    im = Image.new("RGB", (w, h), (8, 13, 22))
    d = ImageDraw.Draw(im)
    # 竖向渐变（深蓝 → 近黑），不依赖截图，保证任何裁切都干净
    for yy in range(h):
        k = yy / max(1, h - 1)
        r = int(9 + 16 * (1 - k))
        g = int(15 + 28 * (1 - k))
        b = int(26 + 52 * (1 - k))
        d.line([(0, yy), (w, yy)], fill=(r, g, b))
    # 冷光：先画再高斯模糊，避免出现硬边椭圆（硬边一眼就是「素材拼的」）
    glow = Image.new("RGB", (w, h), (8, 13, 22))
    gd = ImageDraw.Draw(glow)
    gd.ellipse([w * 0.5 - w * 0.40, h * 0.30 - h * 0.26, w * 0.5 + w * 0.40, h * 0.30 + h * 0.34],
               fill=(34, 74, 152))
    glow = glow.filter(ImageFilter.GaussianBlur(int(min(w, h) * 0.10)))
    im = Image.blend(im, glow, 0.42)
    d = ImageDraw.Draw(im)

    size = int(min(w, h) * 0.30) if h >= w else int(h * 0.30)
    f_title = font(size)
    f_sub = font(int(size * 0.20))
    f_tag = font(int(size * 0.14))

    tw = d.textbbox((0, 0), title, font=f_title)[2]
    total_h = size + int(size * 0.62) + int(size * 0.42)
    y0 = (h - total_h) / 2
    d.text(((w - tw) / 2, y0), title, font=f_title, fill=(242, 246, 255))
    line_y = y0 + size * 1.02
    d.line([(w / 2 - size * 0.34, line_y), (w / 2 + size * 0.34, line_y)],
           fill=(47, 107, 224), width=max(2, int(size * 0.022)))
    centered(d, sub, y0 + size * 1.18, f_sub, (150, 186, 246), w)
    centered(d, tag, y0 + size * 1.18 + size * 0.42, f_tag, (120, 140, 170), w)
    im.save(out, quality=94, optimize=True)
    print(out, im.size, out.stat().st_size // 1024, "KB")


if __name__ == "__main__":
    out_dir = ROOT / "renders" / "covers"
    out_dir.mkdir(parents=True, exist_ok=True)
    cover(1920, 1080, "知守", "用知识守护孩子", "电视答题锁 · 先答题，再看电视",
          out_dir / "zhishou_hf_cover.jpg")
    cover(1080, 1440, "知守", "用知识守护孩子", "电视答题锁",
          out_dir / "zhishou_hf_cover_3x4.jpg")
