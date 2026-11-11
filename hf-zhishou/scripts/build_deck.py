#!/usr/bin/env python3
"""知守演示片 · HyperFrames 版（HTML+GSAP 时间线 → MP4）

设计纪律（来自 memoir 项目踩过的坑 + 本项目既有规范）：
- GSAP 本地化，不依赖 CDN；中文字体显式 @font-face（PingFang）
- 首帧必须有内容（平台缩略图）：入场用位移 + 0.9 透明度，不从全黑淡入
- 图层：背景网格(0) → 卡片(1) → 文字(2/3) → 页眉页脚(4)
- 音频槽位严格等于素材实测时长，尾音不截
- 卡片永远 contain，绝不放大裁字
"""
import json, subprocess, pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
A = ROOT / "assets"

def dur(f):
    out = subprocess.run(["ffprobe","-v","error","-show_entries","format=duration","-of","csv=p=0",str(A/f)],
                         capture_output=True, text=True).stdout.strip()
    return float(out)

SCENES = [
    dict(kind="statement", title="孩子一看动画\n就停不下来。", kicker="这事儿，你管得住吗？",
         bullets=[], img="scene2", label="电视端", orient="land", audio="n01.mp3"),
    dict(kind="devices", title="它叫知守", kicker="电视上装一个，手机上装一个",
         bullets=["同一套规矩，两块屏一起管", "装完不用天天盯着，自己会跑"],
         frames=[("scene2","电视","land"),("p_quiz","手机","port")], audio="n02.mp3"),
    dict(kind="feature", title="到点，画面自己停下", kicker="不是锁屏，是出一道题",
         bullets=["看够时间，先答一道题","答不上来，就继续看不了"],
         img="scene1", label="电视端 · 答题页", orient="land", audio="n03.mp3"),
    dict(kind="feature", title="口令每分钟变一次", kicker="答案就在时间里",
         bullets=["屏幕上只显示当前时间 HH:mm","没有算法提示，孩子猜不到"],
         img="p_pin", label="手机端 · 口令页", orient="port", audio="n04.mp3"),
    dict(kind="feature", title="猜错一次，\n锁十分钟", kicker="只有一次机会",
         bullets=["改手机时间也没用，它认网络时间","锁定时长 = 家长设的观看时长"],
         img="scene4", label="电视端 · 锁定态", orient="land", audio="n05.mp3"),
    dict(kind="feature", title="看久了，强制休息", kicker="不是提醒，是强制",
         bullets=["抬头、看远处、数到二十","休息多久，家长自己调"],
         img="p_rest", label="手机端 · 休息页", orient="port", audio="n06.mp3"),
    dict(kind="feature", title="规则你定", kicker="孩子那边看不到这些",
         bullets=["多久弹一次题、答对几道才放行","今天看了多久、答了几轮，一目了然"],
         img="p_stats", label="手机端 · 家长模式", orient="port", audio="n07.mp3"),
    dict(kind="feature", title="游戏不打断", kicker="不破坏游戏体验",
         bullets=["时间和题数在后台攒着","退出游戏，一次答完"],
         img="scene7", label="电视端 · 家长设置", orient="land", audio="n08.mp3"),
    dict(kind="brand", title="知守", kicker="用知识守护孩子", bullets=[], img="scene8", audio="n09.mp3"),
]

GAP = 0.30
t = 0.0
for s in SCENES:
    s["vo"] = dur(s["audio"])
    s["start"] = round(t, 3)
    s["len"] = round(s["vo"] + GAP, 3)
    t += s["vo"] + GAP
TOTAL = round(t, 3)

def esc(x):
    return x.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")

def dots(idx, n):
    out = []
    for i in range(n):
        cls = "dot on" if i == idx else "dot"
        out.append(f'<i class="{cls}"></i>')
    return "".join(out)

cards = []
for i, s in enumerate(SCENES):
    sid = f"s{i+1}"
    if s["kind"] == "brand":
        card = f'<div class="brandbg"><div class="brandglow"></div><div class="brandveil"></div></div>'
    elif s["kind"] == "devices":
        inner = "".join(
            f'<div class="stack"><figure class="dev {o}"><img src="assets/{img}.jpg"/></figure>'
            f'<div class="cap">{lab}</div></div>'
            for img, lab, o in s["frames"])
        card = f'<div class="cards devices">{inner}</div>'
    else:
        o = s.get("orient","land")
        card = (f'<div class="cards"><figure class="shot {o}">'
                f'<img src="assets/{s["img"]}.jpg"/></figure>'
                f'<div class="cap">{esc(s.get("label",""))}</div></div>')
    bullets = "".join(f'<li>{esc(b)}</li>' for b in s["bullets"])
    bl = f'<ul class="bullets">{bullets}</ul>' if s["bullets"] else ""
    cls = "scene brand" if s["kind"] == "brand" else "scene"
    cards.append(f'''    <section id="{sid}" class="{cls}" data-start="{s["start"]}" data-duration="{s["len"]}" data-track-index="0">
      <div class="chrome"><span class="mark" data-layout-ignore>知守 <em data-layout-ignore>ZHISHOU</em></span><span class="dots">{dots(i,len(SCENES))}<b data-layout-ignore>{i+1}/{len(SCENES)}</b></span></div>
      {card}
      <div class="txt">
        <div class="kicker"><i class="bar"></i>{esc(s["kicker"])}</div>
        <h1>{esc(s["title"]).replace(chr(10),"<br/>")}</h1>
        {bl}
      </div>
    </section>''')

audio = "\n".join(
    f'    <audio id="vo{i+1}" src="assets/{s["audio"]}" data-start="{s["start"]}" data-duration="{round(s["vo"],3)}" data-track-index="6" data-volume="1"></audio>'
    for i, s in enumerate(SCENES))

T = []
for i, s in enumerate(SCENES):
    n, t0, L = i+1, s["start"], s["len"]
    T.append(f'      tl.set("#s{n}", {{opacity:1}}, {t0});')
    if s["kind"] == "brand":
        T.append(f'      tl.fromTo("#s{n} .txt", {{opacity:.92, y:18}}, {{opacity:1, y:0, duration:1.2, ease:"power2.out"}}, {t0+0.15});')
    else:
        T.append(f'      tl.fromTo("#s{n} .kicker", {{opacity:.85, x:-14}}, {{opacity:1, x:0, duration:.8, ease:"power2.out"}}, {t0+0.10});')
        T.append(f'      tl.fromTo("#s{n} h1", {{opacity:.90, y:26}}, {{opacity:1, y:0, duration:1.0, ease:"power3.out"}}, {t0+0.30});')
        if s["bullets"]:
            T.append(f'      tl.fromTo("#s{n} .bullets li", {{opacity:.85, y:16}}, {{opacity:1, y:0, duration:.7, stagger:.18, ease:"power2.out"}}, {t0+0.80});')
        T.append(f'      tl.fromTo("#s{n} .cards, #s{n} .brandbg", {{opacity:.94, scale:1.012}}, {{opacity:1, scale:1, duration:1.4, ease:"power2.out"}}, {t0+0.15});')
    # 收场：给下一镜留 0.12s 的干净切换（最后一镜不收）
    if i < len(SCENES)-1:
        T.append(f'      tl.to("#s{n}", {{opacity:0, duration:.16, ease:"power1.in"}}, {round(t0+L-0.16,3)});')
    else:
        T.append(f'      tl.to("#s{n}", {{opacity:0, duration:.30}}, {round(t0+L-0.30,3)});')
timeline = "\n".join(T)

html = f'''<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=1920, height=1080" />
<script src="assets/gsap.min.js"></script>
<style>
  @font-face {{ font-family:"ZsSans"; src: local("PingFang SC"), local("Heiti SC"), local("STHeiti"); font-weight:400; }}
  @font-face {{ font-family:"ZsSans"; src: local("PingFang SC Semibold"), local("Heiti SC Medium"), local("STHeiti Medium"); font-weight:600; }}
  * {{ margin:0; padding:0; box-sizing:border-box; }}
  html,body {{ width:1920px; height:1080px; overflow:hidden; background:#0B1220;
              font-family:"ZsSans", sans-serif; -webkit-font-smoothing:antialiased; }}
  #root {{ position:relative; width:100%; height:100%;
           background:
             radial-gradient(900px 620px at 76% 12%, rgba(47,107,224,.26), transparent 62%),
             radial-gradient(760px 520px at 14% 88%, rgba(47,107,224,.16), transparent 60%),
             linear-gradient(155deg,#0C1424 0%,#0A101C 52%,#080D17 100%); }}
  #grid {{ position:absolute; inset:0;
           background-image:linear-gradient(rgba(255,255,255,.045) 1px, transparent 1px),
                            linear-gradient(90deg, rgba(255,255,255,.045) 1px, transparent 1px);
           background-size:96px 96px;
           -webkit-mask-image:radial-gradient(ellipse at 50% 42%, #000 40%, transparent 78%); }}
  #vig {{ position:absolute; inset:0;
          background:radial-gradient(ellipse at 50% 45%, transparent 52%, rgba(0,0,0,.42) 100%); }}
  .scene {{ position:absolute; inset:0; opacity:0; }}
  .chrome {{ position:absolute; left:104px; right:104px; top:56px; display:flex; align-items:center;
             justify-content:space-between; font-size:22px; letter-spacing:.22em; color:rgba(226,236,255,.62); }}
  .chrome .mark em {{ font-style:normal; font-size:15px; letter-spacing:.34em; color:rgba(140,178,255,.72); margin-left:12px; }}
  .chrome .dots {{ display:flex; align-items:center; gap:10px; letter-spacing:0; }}
  .chrome .dot {{ width:8px; height:8px; border-radius:50%; background:rgba(226,236,255,.22); display:block; }}
  .chrome .dot.on {{ width:26px; border-radius:5px; background:#4B8CF5; }}
  .chrome b {{ font-weight:400; font-size:17px; color:rgba(226,236,255,.72); margin-left:14px; letter-spacing:.12em; }}
  .txt {{ position:absolute; left:104px; top:236px; width:780px; }}
  .kicker {{ display:flex; align-items:center; gap:14px; font-size:26px; color:#8FB6FF; letter-spacing:.06em; }}
  .kicker .bar {{ width:34px; height:3px; background:#4B8CF5; border-radius:2px; display:block; }}
  h1 {{ margin-top:26px; font-size:72px; line-height:1.28; font-weight:600; color:#F2F6FF; letter-spacing:.01em; }}
  .scene.brand h1 {{ font-size:150px; letter-spacing:.16em; }}
  .bullets {{ margin-top:34px; list-style:none; }}
  .bullets li {{ position:relative; padding-left:30px; font-size:32px; line-height:1.72; color:rgba(214,226,246,.90); }}
  .bullets li::before {{ content:""; position:absolute; left:2px; top:20px; width:9px; height:9px; border-radius:50%;
                         background:rgba(75,140,245,.9); }}
  .cards {{ position:absolute; right:96px; top:150px; width:900px; height:790px; display:flex;
            flex-direction:column; align-items:center; justify-content:center; gap:18px; }}
  .cards.devices {{ flex-direction:row; gap:34px; }}
  .stack {{ display:flex; flex-direction:column; align-items:center; gap:14px; }}
  .cap {{ font-size:26px; letter-spacing:.12em; color:rgba(196,212,238,.78); }}
  .shot {{ position:relative; border-radius:18px; overflow:hidden; background:#070A11;
           box-shadow:0 0 0 1px rgba(255,255,255,.10), 0 0 0 4px rgba(75,140,245,.14), 0 34px 70px rgba(0,0,0,.46); }}
  .shot.land {{ width:880px; height:495px; }}
  .shot.port {{ width:440px; height:730px; }}
  .shot img {{ width:100%; height:100%; object-fit:contain; display:block; }}
  .dev {{ position:relative; border-radius:16px; overflow:hidden; background:#070A11;
          box-shadow:0 0 0 1px rgba(255,255,255,.10), 0 0 0 3px rgba(75,140,245,.12), 0 26px 56px rgba(0,0,0,.42); }}
  .dev.land {{ width:470px; height:264px; }}
  .dev.port {{ width:214px; height:386px; }}
  .dev img {{ width:100%; height:100%; object-fit:contain; display:block; }}
  .dev figcaption {{ position:absolute; left:14px; top:-14px; transform:translateY(-100%); font-size:28px; letter-spacing:.14em;
                     color:#DCE8FF; background:rgba(8,12,20,.62); padding:5px 12px; border-radius:999px; }}
  .pill {{ position:absolute; left:18px; top:-16px; transform:translateY(-100%); font-size:28px; letter-spacing:.10em; color:#E6EEFF;
           background:rgba(8,12,20,.68); padding:6px 14px; border-radius:999px; }}
  .brandbg, .brandveil {{ position:absolute; inset:0; }}
  .brandbg img {{ display:none; }}
  .brandglow {{ position:absolute; inset:0; background:radial-gradient(760px 520px at 50% 42%, rgba(47,107,224,.30), rgba(8,13,22,0) 70%); }}
  .brandveil {{ background:linear-gradient(180deg, rgba(8,13,22,.86), rgba(8,13,22,.62) 46%, rgba(8,13,22,.92)); }}
  .scene.brand .txt {{ left:0; right:0; width:auto; top:344px; text-align:center; }}
  .scene.brand .kicker {{ font-size:30px !important; justify-content:center; }}
  .scene.brand .kicker .bar {{ width:56px; }}
</style>
</head>
<body>
  <div id="root" data-composition-id="main" data-start="0" data-duration="{TOTAL}" data-width="1920" data-height="1080">
    <div id="grid" class="clip" data-start="0" data-duration="{TOTAL}" data-track-index="0" data-hold></div>
{chr(10).join(cards)}
    <div id="vig" class="clip" data-start="0" data-duration="{TOTAL}" data-track-index="5" data-hold></div>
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
(ROOT / "index.html").write_text(html, encoding="utf-8")
(ROOT / "hyperframes.json").write_text(json.dumps({"name":"zhishou-deck","width":1920,"height":1080,"fps":30}, ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps({"total": TOTAL, "scenes":[{"i":i+1,"start":s["start"],"len":s["len"],"vo":s["vo"]} for i,s in enumerate(SCENES)]}, ensure_ascii=False, indent=1))
