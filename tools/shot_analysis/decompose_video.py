#!/usr/bin/env python3
"""一键拆解视频为"可复用制作配方"。

把 SOP（docs/73-视频拆解与复刻方法论-SOP.md）里的六层分析全部自动化：
  ① 规格层 ffprobe
  ② 叙事层 场景切换检测
  ③ 镜头层 均匀抽帧 + contact sheet
  ④ 视觉层 kmeans 主色
  ⑤ 文字层 关键帧存档（章节卡候选）
  ⑥ 声音层 响度/停顿

用法：
  python3 decompose_video.py VIDEO.mp4 --out-dir out/
  python3 decompose_video.py VIDEO.mp4 --out-dir out/ --palette-colors 6 --sheet-cols 6

产出：
  out/report.md          完整拆解报告（含配方卡骨架）
  out/palette.json       主色+占比
  out/contact_sheet.jpg  全片通览拼图
  out/keyframes/*.jpg    章节卡候选帧
  out/shots.json         场景切点表

依赖：ffmpeg / ffprobe / python3 + opencv-python + numpy
"""
from __future__ import annotations

import argparse
import json
import math
import re
import shutil
import subprocess
import sys
from pathlib import Path

try:
    import cv2
    import numpy as np
except ImportError as exc:  # pragma: no cover
    sys.exit("需要 opencv-python 和 numpy：pip install opencv-python numpy\n" + str(exc))


def run(cmd: list[str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(cmd, text=True, capture_output=True, check=False)


def require(*bins: str) -> None:
    for b in bins:
        if shutil.which(b) is None:
            sys.exit(f"缺少依赖：{b}")


def probe(video: Path) -> dict:
    p = run(["ffprobe", "-v", "quiet", "-print_format", "json",
             "-show_format", "-show_streams", str(video)])
    try:
        d = json.loads(p.stdout)
    except Exception as exc:
        sys.exit(f"ffprobe 解析失败：{exc}\n{p.stderr[:500]}")
    fmt = d.get("format", {})
    out: dict = {
        "duration": float(fmt.get("duration", 0) or 0),
        "size": int(fmt.get("size", 0) or 0),
        "bitrate": fmt.get("bit_rate"),
    }
    for s in d.get("streams", []):
        if s.get("codec_type") == "video" and "video" not in out:
            out["video"] = {
                "width": s.get("width"), "height": s.get("height"),
                "fps": s.get("r_frame_rate"), "codec": s.get("codec_name"),
            }
        if s.get("codec_type") == "audio" and "audio" not in out:
            out["audio"] = {
                "codec": s.get("codec_name"), "sample_rate": s.get("sample_rate"),
                "channels": s.get("channels"), "bit_rate": s.get("bit_rate"),
            }
    return out


def scene_cuts(video: Path, threshold: float) -> list[float]:
    vf = f"select='gt(scene,{threshold})',showinfo"
    p = run(["ffmpeg", "-hide_banner", "-i", str(video), "-vf", vf, "-f", "null", "-"])
    times = [float(m.group(1)) for m in re.finditer(r"pts_time:([0-9]+(?:\.[0-9]+)?)", p.stderr or "")]
    # 合并 0.4s 内的重复切点（白板片转场常连报两帧）
    merged: list[float] = []
    for t in sorted(set(times)):
        if not merged or t - merged[-1] >= 0.4:
            merged.append(round(t, 2))
    return merged


def extract_frame(video: Path, t: float, out: Path, width: int | None = None) -> bool:
    cmd = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-ss", f"{t:.3f}",
           "-i", str(video), "-frames:v", "1"]
    if width:
        cmd += ["-vf", f"scale='min({width},iw)':-2"]
    cmd += ["-q:v", "2", str(out)]
    return run(cmd).returncode == 0


def contact_sheet(video: Path, out: Path, cols: int, count: int, thumb_w: int = 300) -> int:
    cap = cv2.VideoCapture(str(video))
    n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
    if n <= 0:
        cap.release()
        return 0
    thumb_h = int(thumb_w * 9 / 16)
    thumbs = []
    for i in range(count):
        idx = int(i * n / count)
        cap.set(cv2.CAP_PROP_POS_FRAMES, idx)
        ok, fr = cap.read()
        if not ok:
            continue
        fr = cv2.cvtColor(fr, cv2.COLOR_BGR2RGB)
        th = cv2.resize(fr, (thumb_w, thumb_h))
        cv2.putText(th, f"{idx/fps:.0f}s", (8, 26), cv2.FONT_HERSHEY_SIMPLEX,
                    0.75, (255, 70, 70), 2)
        thumbs.append(th)
    cap.release()
    if not thumbs:
        return 0
    rows = math.ceil(len(thumbs) / cols)
    canvas = np.zeros((rows * thumb_h, cols * thumb_w, 3), dtype=np.uint8)
    for i, th in enumerate(thumbs):
        r, c = divmod(i, cols)
        canvas[r*thumb_h:(r+1)*thumb_h, c*thumb_w:(c+1)*thumb_w] = th
    cv2.imwrite(str(out), cv2.cvtColor(canvas, cv2.COLOR_RGB2BGR))
    return len(thumbs)


def palette(video: Path, k: int) -> list[dict]:
    cap = cv2.VideoCapture(str(video))
    n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    samples = []
    if n <= 0:
        cap.release()
        return []
    for i in np.linspace(0, n - 1, min(240, max(20, n))).astype(int):
        cap.set(cv2.CAP_PROP_POS_FRAMES, int(i))
        ok, fr = cap.read()
        if ok:
            samples.append(cv2.resize(fr, (60, 40)).reshape(-1, 3))
    cap.release()
    if not samples:
        return []
    X = np.vstack(samples).astype(np.float32)
    crit = (cv2.TERM_CRITERIA_EPS + cv2.TERM_CRITERIA_MAX_ITER, 24, 1.0)
    _, lab, cent = cv2.kmeans(X, k, None, crit, 5, cv2.KMEANS_PP_CENTERS)
    counts = np.bincount(lab.ravel(), minlength=k)
    rows = []
    for (b, g, r), cnt in sorted(zip(cent.astype(int), counts), key=lambda x: -x[1]):
        rows.append({"hex": f"#{r:02X}{g:02X}{b:02X}", "rgb": [int(r), int(g), int(b)],
                     "pct": round(float(cnt) / len(X) * 100, 1)})
    return rows


def audio(video: Path) -> dict:
    out: dict = {}
    p = run(["ffmpeg", "-i", str(video), "-af", "loudnorm=print_format=summary", "-f", "null", "-"])
    for key, name in [("Input Integrated:", "integrated_lufs"),
                      ("Input LRA:", "lra"), ("Input Peak:", "peak")]:
        m = re.search(re.escape(key) + r"\s*([-\d.]+)", p.stderr or "")
        if m:
            out[name] = float(m.group(1))
    p = run(["ffmpeg", "-i", str(video), "-af", "volumedetect", "-f", "null", "-"])
    for key, name in [("mean_volume:", "mean_db"), ("max_volume:", "max_db")]:
        m = re.search(re.escape(key) + r"\s*([-\d.]+)", p.stderr or "")
        if m:
            out[name] = float(m.group(1))
    p = run(["ffmpeg", "-i", str(video), "-af", "silencedetect=noise=-40dB:d=0.4", "-f", "null", "-"])
    silences = [(float(m.group(1)), "start") for m in re.finditer(r"silence_start:\s*([\d.]+)", p.stderr or "")]
    return {**out, "silence_starts": [round(s, 2) for s, _ in silences][:20]}


def fmt_hms(sec: float) -> str:
    s = int(sec)
    return f"{s//3600:02d}:{(s%3600)//60:02d}:{s%60:02d}"


def build_report(video: Path, info: dict, cuts: list[float], pals: list[dict],
                 aud: dict, sheet_count: int, kf_count: int) -> str:
    v = info.get("video", {})
    a = info.get("audio", {})
    lines = [
        f"# 视频拆解报告：{video.name}", "",
        "## ① 规格层", "",
        f"- 时长：{info['duration']:.2f}s（{fmt_hms(info['duration'])}）",
        f"- 分辨率：{v.get('width')}×{v.get('height')}　fps：{v.get('fps')}　编码：{v.get('codec')}",
        f"- 音频：{a.get('codec')} / {a.get('sample_rate')}Hz / {a.get('channels')}声道 / {a.get('bit_rate')}bps",
        f"- 文件大小：{info['size']/1024/1024:.1f} MB", "",
        "## ② 叙事层（场景切点 → 章节骨架）", "",
        f"检测到 {len(cuts)} 个切点：" + " ".join(f"{t:.1f}s" for t in cuts), "",
        "→ 切点附近即章节卡位置；把章节卡标题抄下来 = 叙事骨架。", "",
        "## ③ 镜头层", "",
        f"- contact sheet：{sheet_count} 帧通览（contact_sheet.jpg）",
        f"- 章节卡候选帧：{kf_count} 张（keyframes/）",
        "- 需要逐镜细拉片时，再跑 `extract_shots.py` 补字段。", "",
        "## ④ 视觉层（kmeans 主色）", "",
        "| 色值 | 占比 |", "|---|---|",
    ]
    lines += [f"| {p['hex']} | {p['pct']}% |" for p in pals]
    lines += ["", "→ 前 3 色通常就是：底色 / 主色 / 强调色，仿片直接复用。", "",
              "## ⑤ 文字层", "",
              "看 contact_sheet.jpg 找字幕条位置/强调色，精读 keyframes/ 里的章节卡。", "",
              "## ⑥ 声音层", ""]
    for k, label in [("integrated_lufs", "Integrated 响度(LUFS)"), ("lra", "动态范围 LRA"),
                     ("mean_db", "均值(dB)"), ("max_db", "峰值(dB)")]:
        if k in aud:
            lines.append(f"- {label}：{aud[k]}")
    lines.append(f"- 静音起点：{aud.get('silence_starts') or '无明显长静音'}")
    lines += ["", "→ LRA<3 且几乎无静音 = 纯旁白讲解片；有明显音乐起伏 = 卡点/情绪片。", "",
              "## 配方卡（复制这段给制作环节）", "",
              "```markdown", f"# 配方卡：{video.stem}", "",
              f"- 技术规格：{v.get('width')}x{v.get('height')} / {v.get('fps')} / {info['duration']:.0f}s",
              "- 色板：" + " / ".join(f"{p['hex']}({p['pct']}%)" for p in pals[:5]),
              "- 固定元素：（看 contact sheet 手填：角色/标题/进度条/字幕条…）",
              "- 叙事骨架：（抄章节卡标题，串成一句话）",
              "- 字幕样式：（位置+底色+强调色，手填）",
              "- 声音配方：（旁白/BGM/响度，参考上文数据）",
              "```", ""]
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description="一键拆解视频为可复用制作配方")
    ap.add_argument("video", type=Path)
    ap.add_argument("--out-dir", type=Path, default=Path("video_breakdown"))
    ap.add_argument("--threshold", type=float, default=0.27, help="场景检测阈值")
    ap.add_argument("--palette-colors", type=int, default=6)
    ap.add_argument("--sheet-count", type=int, default=30, help="contact sheet 抽帧数")
    ap.add_argument("--sheet-cols", type=int, default=6)
    ap.add_argument("--keyframes", type=int, default=8, help="章节卡候选帧数量上限")
    args = ap.parse_args()

    require("ffmpeg", "ffprobe")
    video = args.video.expanduser().resolve()
    if not video.is_file():
        sys.exit(f"视频不存在：{video}")
    out = args.out_dir.expanduser().resolve()
    kf_dir = out / "keyframes"
    out.mkdir(parents=True, exist_ok=True)
    kf_dir.mkdir(parents=True, exist_ok=True)

    print("① 规格层：ffprobe ...")
    info = probe(video)
    print(f"   {info['duration']:.1f}s  {info.get('video', {}).get('width')}x{info.get('video', {}).get('height')}")

    print("② 叙事层：场景切点检测 ...")
    cuts = scene_cuts(video, args.threshold)
    print(f"   {len(cuts)} 个切点")

    print("③ 镜头层：抽 contact sheet ...")
    sheet = out / "contact_sheet.jpg"
    nframes = contact_sheet(video, sheet, args.sheet_cols, args.sheet_count)

    print("④ 视觉层：kmeans 主色 ...")
    pals = palette(video, args.palette_colors)
    (out / "palette.json").write_text(json.dumps(pals, ensure_ascii=False, indent=2), encoding="utf-8")

    print("⑤ 文字层：章节卡候选帧 ...")
    saved_kf = 0
    for i, t in enumerate(cuts[:args.keyframes]):
        t_seek = max(0.0, t + 0.35)  # 切点后一点，避开转场模糊帧
        if extract_frame(video, t_seek, kf_dir / f"cut_{i+1:02d}_{t:.1f}s.jpg"):
            saved_kf += 1

    print("⑥ 声音层：响度/停顿 ...")
    aud = audio(video)

    (out / "shots.json").write_text(
        json.dumps({"cuts": cuts, "contact_frames": nframes}, ensure_ascii=False, indent=2),
        encoding="utf-8")
    report = build_report(video, info, cuts, pals, aud, nframes, saved_kf)
    (out / "report.md").write_text(report, encoding="utf-8")

    print(f"\n完成 → {out}")
    print(f"  report.md / contact_sheet.jpg / palette.json / shots.json / keyframes/({saved_kf})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
