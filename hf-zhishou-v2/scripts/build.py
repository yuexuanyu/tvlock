#!/usr/bin/env python3
"""把 build_plan.json 渲染成 HyperFrames 的 index.html（镜头驱动版）。

与 v1 的本质区别：
- v1 每段一张卡片，靠整卡淡入淡出 → 门禁判「静态幻灯片」
- v2 每个镜头是**独立的画面窗口**，有自己的景别/机位运动（推近/横移/猛推），
  镜头之间硬切/快溶，节奏跟着 96 BPM 的音乐网格走（lemo DIRECTOR §7）

技术实现（HyperFrames 约束）：
- 每个镜头 = 一个 .shot 绝对定位层，内含 .frame（图片）+ .cap（字幕）
- 图片放大到 1.0–1.4 倍再位移，产生「推/移」的机位感（不是淡入淡出）
- 显式 gsap.set 初值再 fromTo，避免 immediateRender 污染首帧
- 全部 timeline 挂到 window.__timelines.main
"""
from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
A = ROOT / "assets"
plan = json.load(open(ROOT / "build_plan.json"))
SHOTS = plan["shots"]
TOTAL = plan["total"]

# 图片原始尺寸（用于 object-fit 与推镜基准）
from PIL import Image

SIZES = {}
for s in SHOTS:
    p = A / f"{s['img']}.jpg"
    if s["img"] not in SIZES and p.exists():
        SIZES[s["img"]] = Image.open(p).size

LAND = {"scene1", "scene2", "scene3", "scene4", "scene5", "scene6",
        "scene7", "scene7z", "scene8", "scene4z"}


def esc(x: str) -> str:
    return x.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


shots_html = []
for i, s in enumerate(SHOTS):
    vertical = s["img"] not in LAND
    # 竖版素材放宽显示比例，横版铺满
    box_cls = "port" if vertical else "land"
    cap = ""   # 镜头不再各自带字幕，改由段级字幕层负责
    cap_html = (f'<div class="cap"><span>{esc(cap)}</span></div>' if cap else "")
    shots_html.append(
        f'    <div id="k{i}" class="shot clip" data-start="{s["start"]}" '
        f'data-duration="{s["len"]}" data-track-index="1">\n'
        f'      <div class="frame {box_cls}"><img src="assets/{s["img"]}.jpg"/></div>\n'
        f'      {cap_html}\n'
        f'    </div>')

# ── 段级字幕层：跨镜头保留，保证读得完 ─────────────────────
SEG_CAP = plan["seg_cap"]
seg_caps_html = []
for k in range(1, 10):
    st = plan["seg_start"][str(k)]
    nxt = plan["seg_start"].get(str(k + 1), TOTAL)
    seg_caps_html.append(
        f'    <div id="c{k}" class="segcap clip" data-start="{st}" data-duration="{round(nxt-st,3)}" '
        f'data-track-index="4"><span>{esc(SEG_CAP[str(k)])}</span></div>')

# ── 动画：每个镜头独立 set + fromTo，硬切（无淡出，靠 layer 显隐）──
T = []
for i, s in enumerate(SHOTS):
    t0, ln = s["start"], s["len"]
    cam = s["cam"]
    # 入场：图层显隐（不淡入，保持硬切的力量感；只有结尾镜头淡出）
    T.append(f'      tl.set("#k{i}", {{opacity:1}}, {t0});')
    # 机位：scale 从 from → to，位移同步推进（这是「镜头运动」）
    T.append(
        f'      tl.fromTo("#k{i} .frame",'
        f' {{scale:{cam["from_scale"]}, xPercent:{cam["from_x"]}, yPercent:{cam["from_y"]}}},'
        f' {{scale:{cam["to_scale"]}, xPercent:{cam["to_x"]}, yPercent:{cam["to_y"]},'
        f' duration:{round(ln,3)}, ease:"none"}}, {t0});')
    pass
    # 除结尾外，镜头结束立刻隐藏（硬切，下一镜头从 0 帧接上）
    if i < len(SHOTS) - 1:
        T.append(f'      tl.set("#k{i}", {{opacity:0}}, {round(t0+ln-0.02,3)});')
    else:
        T.append(f'      tl.to("#k{i}", {{opacity:0, duration:.45}}, {round(t0+ln-0.45,3)});')

# 段级字幕：每段开头淡入，段尾淡出（留在屏幕上的时间 = 整段时长）
for k in range(1, 10):
    st = plan["seg_start"][str(k)]
    nxt = plan["seg_start"].get(str(k + 1), TOTAL)
    T.append(f'      tl.set("#c{k}", {{opacity:1}}, {st});')
    T.append(f'      tl.fromTo("#c{k} span", {{opacity:0, y:14}},'
             f' {{opacity:1, y:0, duration:.28, ease:"power2.out"}}, {round(st+0.05,3)});')
    T.append(f'      tl.to("#c{k}", {{opacity:0, duration:.20}}, {round(nxt-0.34,3)});')

timeline = "\n".join(T)

# 段旁白时长（= 段长 - 0.30 呼吸）
SEG_LEN = {}
for k in range(1, 10):
    st = plan["seg_start"][str(k)]
    nxt = plan["seg_start"].get(str(k + 1), TOTAL)
    SEG_LEN[k] = round(nxt - st - 0.30, 3)
audio = "\n".join(
    f'    <audio id="vo{k}" src="assets/n{k:02d}.mp3" data-start="{plan["seg_start"][str(k)]}" '
    f'data-duration="{SEG_LEN[k]}" data-track-index="6" data-volume="1"></audio>'
    for k in range(1, 10))

HTML = f'''<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=1920, height=1080" />
<script src="assets/gsap.min.js"></script>
<style>
  @font-face {{ font-family:"ZsSans"; src: local("PingFang SC"), local("Heiti SC"), local("STHeiti"); font-weight:400; }}
  @font-face {{ font-family:"ZsSans"; src: local("PingFang SC Semibold"), local("Heiti SC Medium"), local("STHeiti Medium"); font-weight:600; }}
  * {{ margin:0; padding:0; box-sizing:border-box; }}
  html,body {{ width:1920px; height:1080px; overflow:hidden; background:#080C14;
              font-family:"ZsSans", sans-serif; -webkit-font-smoothing:antialiased; }}
  #root {{ position:relative; width:100%; height:100%; background:#080C14; overflow:hidden; }}

  /* 每个镜头是一层，绝对定位，叠在一起靠 opacity 显隐（硬切） */
  .shot {{ position:absolute; inset:0; opacity:0; overflow:hidden; }}

  /* .frame 承载机位运动：缩放 + 位移，图片永远 contain 不裁字 */
  .frame {{ position:absolute; inset:0; display:flex; align-items:center; justify-content:center;
            transform-origin:center center; will-change:transform; }}
  .frame img {{ display:block; object-fit:contain; }}
  .frame.land img {{ width:100%; height:100%; }}
  /* 竖版手机截图不铺满，留边并轻微压暗背景，避免两侧空洞 */
  .frame.port {{ padding:34px 0; background:radial-gradient(680px 520px at 50% 46%, #14233F 0%, #080C14 72%); }}
  .frame.port img {{ height:100%; width:auto; border-radius:16px;
                     box-shadow:0 0 0 1px rgba(255,255,255,.10), 0 30px 70px rgba(0,0,0,.55); }}

  /* 字幕：底部居中，带底色提升可读性（lemo：字幕设计是风格的一部分） */
  /* 段级字幕：整段都在，读得完；位置贴底留呼吸 */
  .segcap {{ position:absolute; left:0; right:0; bottom:64px; display:flex;
             justify-content:center; pointer-events:none; opacity:0; }}
  .segcap span {{ font-size:42px; font-weight:600; color:#F4F8FF; letter-spacing:.02em;
                  background:rgba(8,12,20,.74); padding:15px 32px; border-radius:14px;
                  box-shadow:0 10px 34px rgba(0,0,0,.50); text-align:center; }}

  /* 统一的暗角 + 顶部进度条：让 28 个镜头有「同一部片子的皮肤」 */
  #vig {{ position:absolute; inset:0; pointer-events:none;
          background:radial-gradient(1200px 760px at 50% 48%, rgba(0,0,0,0) 52%, rgba(0,0,0,.55) 100%); }}
  #bar {{ position:absolute; left:0; bottom:0; height:4px; background:#2F6BE0;
          box-shadow:0 0 12px rgba(47,107,224,.8); }}
</style>
</head>
<body>
  <div id="root" data-composition-id="main" data-start="0" data-duration="{TOTAL}" data-width="1920" data-height="1080">
{chr(10).join(shots_html)}
{chr(10).join(seg_caps_html)}
    <div id="vig" class="clip" data-start="0" data-duration="{TOTAL}" data-track-index="5" data-hold></div>
    <div id="bar" class="clip" data-start="0" data-duration="{TOTAL}" data-track-index="5"></div>
{audio}
  </div>
  <script>
    const tl = gsap.timeline({{ paused:true }});
    tl.fromTo("#bar", {{width:"0%"}}, {{width:"100%", duration:{TOTAL}, ease:"none"}}, 0);
{timeline}
    window.__timelines = {{ main: tl }};
    tl.seek(0);
  </script>
</body>
</html>
'''

(ROOT / "index.html").write_text(HTML, encoding="utf-8")
(ROOT / "hyperframes.json").write_text(
    json.dumps({"name": "zhishou-v2", "width": 1920, "height": 1080, "fps": 30},
               ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps({"total": TOTAL, "shots": len(SHOTS), "html_kb":
                  round(len(HTML) / 1024, 1)}, ensure_ascii=False))
