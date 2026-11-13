#!/usr/bin/env python3
"""开发实录 v2 渲染器：竖屏 1080×1920，镜头驱动。

竖屏与横版的版式差异（不是把横版缩小）：
- 字幕放**中部偏下**并靠左，留出上方给画面（抖音的安全区在上 15% / 下 25%）
- 画面不做「整幅 contain」，而是**裁切放大**（竖版卡片本来就有大留白）
- 顶部加一行小字进度（第 N 幕 / 共 24），底部留抖音 UI 安全区
"""
from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
A = ROOT / "assets"
plan = json.load(open(ROOT / "build_plan.json"))
SHOTS = plan["shots"]
CAPS = plan["caps"]
TOTAL = plan["total"]
W, H = plan["w"], plan["h"]


def esc(x: str) -> str:
    return x.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


shots_html = []
for i, s in enumerate(SHOTS):
    shots_html.append(
        f'    <div id="k{i}" class="shot clip" data-start="{s["start"]}" '
        f'data-duration="{s["len"]}" data-track-index="1">\n'
        f'      <div class="frame" style="filter:hue-rotate({s["hue"]}deg) saturate({s["sat"]}%)">'
        f'<img src="assets/{s["img"]}.png"/></div>\n'
        f'    </div>')

# 字幕按「原句」聚合：同一句的 A/B 两镜共用一层字幕
cap_html = []
seen = set()
for s in SHOTS:
    v = s["v"]
    if v in seen:
        continue
    seen.add(v)
    same = [x for x in SHOTS if x["v"] == v]
    st = same[0]["start"]
    ln = round(sum(x["len"] for x in same), 3)
    cap_html.append(
        f'    <div id="c{v}" class="cap clip" data-start="{st}" data-duration="{ln}" '
        f'data-track-index="4"><span>{esc(CAPS[str(v)])}</span></div>')

# 旁白音轨
audio = "\n".join(
    f'    <audio id="v{r["i"]}" src="assets/voice/{r["file"]}" '
    f'data-start="{[x for x in SHOTS if x["v"] == r["i"]][0]["start"]}" '
    f'data-duration="{r["dur"]}" data-track-index="6" data-volume="1"></audio>'
    for r in plan["voice"])

T = []
for i, s in enumerate(SHOTS):
    t0, ln, cam = s["start"], s["len"], s["cam"]
    # 入场：0.12s 的滑入 + 闪入（真正的转场，制造可测的画面断裂）
    T.append(f'      tl.set("#k{i}", {{opacity:1}}, {t0});')
    T.append(
        f'      tl.fromTo("#k{i} .frame",'
        f' {{opacity:0.25, scale:{round(cam["f"]*1.04,3)}, xPercent:{cam["fx"] + 14}, yPercent:{cam["fy"]}}},'
        f' {{opacity:1, scale:{cam["f"]}, xPercent:{cam["fx"]}, yPercent:{cam["fy"]},'
        f' duration:.13, ease:"power2.out"}}, {t0});')
    # 之后才是本镜头的机位推进
    T.append(
        f'      tl.fromTo("#k{i} .frame",'
        f' {{scale:{cam["f"]}, xPercent:{cam["fx"]}, yPercent:{cam["fy"]}}},'
        f' {{scale:{cam["t"]}, xPercent:{cam["tx"]}, yPercent:{cam["ty"]},'
        f' duration:{round(ln-0.13,3)}, ease:"none"}}, {round(t0+0.13,3)});')
    if i < len(SHOTS) - 1:
        T.append(f'      tl.set("#k{i}", {{opacity:0}}, {round(t0 + ln - 0.02, 3)});')
    else:
        T.append(f'      tl.to("#k{i}", {{opacity:0, duration:.40}}, {round(t0 + ln - 0.40, 3)});')

for v in sorted(seen):
    same = [x for x in SHOTS if x["v"] == v]
    st = same[0]["start"]
    ln = round(sum(x["len"] for x in same), 3)
    T.append(f'      tl.set("#c{v}", {{opacity:1}}, {st});')
    T.append(f'      tl.fromTo("#c{v} span", {{opacity:0, y:18}},'
             f' {{opacity:1, y:0, duration:.26, ease:"power2.out"}}, {round(st + 0.05, 3)});')
    T.append(f'      tl.to("#c{v}", {{opacity:0, duration:.18}}, {round(st + ln - 0.26, 3)});')

T.append(f'      tl.fromTo("#bar", {{height:"0%"}}, {{height:"100%", duration:{TOTAL}, ease:"none"}}, 0);')
timeline = "\n".join(T)

HTML = f'''<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width={W}, height={H}" />
<script src="assets/gsap.min.js"></script>
<style>
  @font-face {{ font-family:"ZsSans"; src: local("PingFang SC"), local("Heiti SC"), local("STHeiti"); font-weight:400; }}
  @font-face {{ font-family:"ZsSans"; src: local("PingFang SC Semibold"), local("Heiti SC Medium"), local("STHeiti Medium"); font-weight:600; }}
  * {{ margin:0; padding:0; box-sizing:border-box; }}
  html,body {{ width:{W}px; height:{H}px; overflow:hidden; background:#06090F;
              font-family:"ZsSans", sans-serif; -webkit-font-smoothing:antialiased; }}
  #root {{ position:relative; width:100%; height:100%; background:#06090F; overflow:hidden; }}

  .shot {{ position:absolute; inset:0; opacity:0; overflow:hidden; }}
  /* 竖屏：裁切放大，填满画面，不做 contain 留黑边 */
  .frame {{ position:absolute; inset:0; transform-origin:center center; will-change:transform; }}
  .frame img {{ width:100%; height:100%; object-fit:cover; display:block; }}

  /* 上下渐变压暗：保证字幕可读，且给抖音 UI 留安全区 */
  #scrim {{ position:absolute; inset:0; pointer-events:none;
            background:linear-gradient(180deg,
              rgba(6,9,15,.86) 0%, rgba(6,9,15,.10) 18%,
              rgba(6,9,15,.06) 46%, rgba(6,9,15,.55) 74%,
              rgba(6,9,15,.94) 100%); }}

  /* 字幕：中下偏左，避开底部 25% 的抖音 UI 区 */
  .cap {{ position:absolute; left:64px; right:64px; bottom:520px; opacity:0;
          pointer-events:none; }}
  .cap span {{ display:inline-block; font-size:58px; line-height:1.36; font-weight:600;
               color:#FFFFFF; letter-spacing:.01em;
               text-shadow:0 4px 26px rgba(0,0,0,.85), 0 0 3px rgba(0,0,0,.7); }}

  /* 顶部进度：极细一根，不干扰画面 */
  #bar {{ position:absolute; left:0; top:0; width:5px; height:0%;
          background:linear-gradient(180deg,#54A0FF,#2F6BE0);
          box-shadow:0 0 14px rgba(84,160,255,.9); }}
  /* 左上角时间码肌理：给「开发实录」一点纪录片质感 */
  #tc {{ position:absolute; left:64px; top:96px; font-size:30px; letter-spacing:.26em;
         color:rgba(198,210,224,.92); font-weight:600; }}
</style>
</head>
<body>
  <div id="root" data-composition-id="main" data-start="0" data-duration="{TOTAL}" data-width="{W}" data-height="{H}">
{chr(10).join(shots_html)}
    <div id="scrim" class="clip" data-start="0" data-duration="{TOTAL}" data-track-index="3" data-hold></div>
{chr(10).join(cap_html)}
    <div id="tc" class="clip" data-start="0" data-duration="{TOTAL}" data-track-index="5" data-hold data-layout-ignore>DEVLOG · 2026</div>
    <div id="bar" class="clip" data-start="0" data-duration="{TOTAL}" data-track-index="5"></div>
{audio}
  </div>
  <script>
    const tl = gsap.timeline({{ paused:true }});
{timeline}
    window.__timelines = {{ main: tl }};
    tl.seek(0);
  </script>
</body>
</html>
'''

(ROOT / "index.html").write_text(HTML, encoding="utf-8")
(ROOT / "hyperframes.json").write_text(
    json.dumps({"name": "zhishou-devlog-v2", "width": W, "height": H, "fps": 30},
               ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps({"total": TOTAL, "shots": len(SHOTS), "size": f"{W}x{H}"}, ensure_ascii=False))
