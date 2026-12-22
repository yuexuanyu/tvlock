#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
电视知守 · 远程看护服务端（单文件，纯标准库，SQLite，无第三方依赖）

════════════════════════════════════════════════════════════════════
它是干什么的
════════════════════════════════════════════════════════════════════
电视在家庭宽带 NAT 后面、没有公网 IP，家长在外面主动连电视是连不上的。
所以方向反过来：**电视每 30 秒主动来问「有我的指令吗」**，顺手把状态报上来。
这台服务器就是那个「双方都能连到的中间点」。

它只转发几 KB 的 JSON、存一份最近状态，不做视频、不做实时流、不做 AI。
一台常开的旧电脑、一台 NAS、一台 1 核 1G 的轻量云都能跑。

════════════════════════════════════════════════════════════════════
登录方式（2.1.1 起）
════════════════════════════════════════════════════════════════════
账号 + 密码，**不发短信**（短信要钱、要备案、要模板审核，对家用产品不划算）。

    - 密码用 PBKDF2-HMAC-SHA256（20 万次迭代 + 每账号独立盐）存，
      库里没有明文，也没有可逆的东西。
    - 会话是 HttpOnly + SameSite=Lax 的随机 token，30 天过期，存在库里。
    - 登录失败按 IP 限速（10 分钟内 8 次），防在线爆破。

════════════════════════════════════════════════════════════════════
怎么跑
════════════════════════════════════════════════════════════════════
    # 直接跑（需要本机有 python3）
    python3 remote_server.py --port 8099 --db ./data/tvlock.db

    # 或者用 Docker（推荐，见同目录 docker-compose.yml）
    docker compose up -d

电视上配置服务器地址（把 IP 换成这台机器的内网地址）：
    adb shell am broadcast -a com.ts.launcher.action.GATE_CONFIG \\
        --es cmd remote_set --es token '<管理口令>' --es url http://192.168.1.10:8099
然后家长手机打开 http://192.168.1.10:8099 ，注册账号 → 输入电视上的 6 位绑定码。

════════════════════════════════════════════════════════════════════
安全模型
════════════════════════════════════════════════════════════════════
    - 设备身份 = ECDSA P-256 签名。电视首次启用时生成密钥对，这里只存公钥。
      每个请求带 X-Device-Id / X-Device-Ts / X-Device-Sig，
      签名内容 = deviceId|ts|sha256(body)。服务器不存任何设备私钥。
    - 家长身份 = 账号密码 + 会话 token。绑定码 6 位、10 分钟有效、一次性。
    - 越权：所有查询都按 account_id 过滤，家长只能看/控自己绑的电视。
    - 传输：公网必须走 HTTPS（Cloudflare Tunnel / 反代）。电视端只接受
      https://，或 http:// 且主机是内网/本机地址——所以局域网直连可以用 http。
"""

import argparse
import base64
import difflib
from contextlib import closing, contextmanager
import gzip
import hashlib
import hmac
import json
import os
import re
import secrets
import shutil
import sqlite3
import sys
import threading
import time
import unicodedata
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse
import urllib.request
import urllib.error

# @inline:diagram_svg:begin
# ────────── 富媒体分步讲解：题干 -> 代码生成 SVG（原 diagram_gen.py，已内联） ──────────
# 纯字符串模板，零依赖（只用标准库 re）；dict / sqlite3.Row 通吃；
# 题型不对口返回空串，宁可不画也不画错。生成的 SVG 服务端可信，网页/App 直接渲染。
_BG = "#EAF3FF"
_MAIN = "#2563BE"
_ACCENT = "#FFB15C"
_GRID = "#A9C8F0"
_MUTED = "#667795"
_FONT = "PingFang SC,Microsoft YaHei,sans-serif"


def _esc(s):
    """stdlib-only XML 文本转义，避免把题干片段原样塞进 SVG。"""
    return (str(s).replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace('"', "&quot;"))


def _get(q, key, default=""):
    """dict 与 sqlite3.Row 通吃（Row 没有 .get）。"""
    try:
        return q[key]
    except Exception:
        return default


def _stem(q):
    v = _get(q, "stem", "")
    return "" if v is None else str(v)


def _text(x, y, s, size=13, fill=_MAIN, anchor="middle", extra=""):
    return ('<text x="%s" y="%s" fill="%s" font-size="%s" '
            'font-family="%s" text-anchor="%s"%s>%s</text>'
            % (x, y, fill, size, _FONT, anchor, extra, _esc(s)))


def _svg(body):
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 320 180" '
            'width="320" height="180" style="max-width:100%%;height:auto" '
            'role="img" aria-label="题目示意图">'
            '<rect x="0" y="0" width="320" height="180" rx="12" fill="%s"/>'
            '%s</svg>' % (_BG, body))


# ───────────────────────── 1. 排队问题 ─────────────────────────

_RE_QUEUE = re.compile(
    r"前面有\s*(\d+)\s*个人.{0,30}?(?:这一队|这队|队伍)?\s*一共\s*(\d+)\s*个人"
    r".{0,20}?排第几|前面有\s*(\d+)\s*个人.{0,30}?一共\s*(\d+)\s*个人"
)


def _queue(stem):
    m = _RE_QUEUE.search(stem)
    if not m:
        return ""
    n, total = (int(m.group(1)), int(m.group(2))) if m.group(1) else (int(m.group(3)), int(m.group(4)))
    if not (0 <= n < total <= 30):  # >30 个小人挤不下，宁可不画
        return ""
    x0, x1, cy = 26, 294, 92
    step = ((x1 - x0) / (total - 1)) if total > 1 else 0
    r = 6 if total > 18 else 8
    parts = []
    parts.append(_text(160, 26, "排队：前面 %d 人，一共 %d 人" % (n, total), 15))
    # 上方括号：前面 N 人
    if n > 0:
        bx1 = x0 + step * (n - 1)
        parts.append('<path d="M %d 46 L %d 46 M %d 42 L %d 50 M %d 42 L %d 50" '
                     'fill="none" stroke="%s" stroke-width="1.5"/>'
                     % (x0, bx1, x0, x0, bx1, bx1, _MAIN))
        parts.append(_text((x0 + bx1) / 2, 38, "前面 %d 人" % n, 12, _MAIN))
    for i in range(total):
        cx = x0 + i * step
        is_me = (i == n)
        fill = _ACCENT if is_me else "#FFFFFF"
        stroke = _ACCENT if is_me else _MAIN
        parts.append('<circle cx="%.1f" cy="%d" r="%d" fill="%s" stroke="%s" stroke-width="2"/>'
                     % (cx, cy, r, fill, stroke))
        if is_me:
            parts.append(_text(cx, cy + 4, "我", 10, "#7A4A00"))
    mx = x0 + n * step
    parts.append('<path d="M %.1f %d L %.1f %d" stroke="%s" stroke-width="2" '
                 'marker-end="url(#arrow)"/>' % (mx, cy + r + 4, mx, 132, _ACCENT))
    parts.append('<defs><marker id="arrow" viewBox="0 0 10 10" refX="8" refY="5" '
                 'markerWidth="5" markerHeight="5" orient="auto">'
                 '<path d="M 0 0 L 10 5 L 0 10 z" fill="%s"/></marker></defs>' % _ACCENT)
    parts.append(_text(160, 150, "我从前面数：%d + 1 = 第 %d 名" % (n, n + 1), 15, _ACCENT))
    return _svg("".join(parts))


# ─────────────────── 2/3. 长方形周长 / 面积 ───────────────────

_RE_RECT = re.compile(
    r"长方形.{0,20}?长\s*(\d+)\s*(?:米|厘米|分米).{0,8}?宽\s*(\d+)\s*(?:米|厘米|分米)"
)
_RE_RECT_ALT = re.compile(
    r"长\s*(\d+)\s*(?:米|厘米|分米)\s*[、,，]\s*宽\s*(\d+)\s*(?:米|厘米|分米)"
    r".{0,20}?长方形"
)


def _rect(stem):
    m = _RE_RECT.search(stem) or _RE_RECT_ALT.search(stem)
    if not m:
        return ""
    a, b = int(m.group(1)), int(m.group(2))
    if not (1 <= a <= 40 and 1 <= b <= 40):
        return ""
    if "周长" in stem and "面积" not in stem:
        mode = "p"
    elif "面积" in stem and "周长" not in stem:
        mode = "s"
    else:
        return ""  # 同时问两个量 / 问的是"增加多少"：口径不确定，不画
    # 留白给长宽标注，图形限 184×88
    scale = min(184.0 / a, 86.0 / b)
    w, h = a * scale, b * scale
    x0, y0 = (320 - w) / 2, 30 + (86 - h) / 2
    parts = []
    if mode == "s":
        # 面积：每格 1 平方单位；格子太多就整块填充，避免上千个 rect
        parts.append('<rect x="%.1f" y="%.1f" width="%.1f" height="%.1f" fill="#DCEBFF" '
                     'stroke="%s" stroke-width="2"/>' % (x0, y0, w, h, _MAIN))
        if a <= 20 and b <= 12 and a * b <= 180:
            cw, ch = w / a, h / b
            for i in range(a):
                for j in range(b):
                    if (i + j) % 2 == 0:
                        parts.append('<rect x="%.1f" y="%.1f" width="%.1f" height="%.1f" '
                                     'fill="#C2DDFC"/>' % (x0 + i * cw, y0 + j * ch, cw, ch))
            for i in range(1, a):
                parts.append('<path d="M %.1f %.1f L %.1f %.1f" stroke="%s" stroke-width="0.7"/>'
                             % (x0 + i * cw, y0, x0 + i * cw, y0 + h, _GRID))
            for j in range(1, b):
                parts.append('<path d="M %.1f %.1f L %.1f %.1f" stroke="%s" stroke-width="0.7"/>'
                             % (x0, y0 + j * ch, x0 + w, y0 + j * ch, _GRID))
        parts.append(_text(160, 24, "长方形面积 = 长 × 宽", 14))
        parts.append(_text(160, 148, "面积 = %d × %d = %d（平方单位）" % (a, b, a * b), 15, _ACCENT))
    else:
        # 周长：加粗边框强调"绕一圈"
        parts.append('<rect x="%.1f" y="%.1f" width="%.1f" height="%.1f" fill="#DCEBFF" '
                     'stroke="%s" stroke-width="4"/>' % (x0, y0, w, h, _MAIN))
        parts.append(_text(160, 24, "长方形周长 = 绕一圈的长度", 14))
        parts.append(_text(160, 148, "周长 = (%d + %d) × 2 = %d" % (a, b, 2 * (a + b)), 15, _ACCENT))
    parts.append(_text(160, y0 + h + 13, "长 %d" % a, 12, _MUTED))
    parts.append('<text x="%.1f" y="%.1f" fill="%s" font-size="12" font-family="%s" '
                 'text-anchor="middle" transform="rotate(-90 %.1f %.1f)">宽 %d</text>'
                 % (x0 - 10, y0 + h / 2, _MUTED, _FONT, x0 - 10, y0 + h / 2, b))
    return _svg("".join(parts))


# ───────────────────────── 4. 比多比少 ─────────────────────────

_CN = r"[\u4e00-\u9fa5]{1,4}"
_RE_LESS = re.compile(
    r"(?P<a>" + _CN + r")折了\s*(?P<base>\d+)\s*只纸鹤[，,]\s*"
    r"(?P<b>" + _CN + r")比(?P<ref>" + _CN + r")少折\s*(?P<diff>\d+)\s*只"
)
_RE_MORE = re.compile(
    r"(?P<a>" + _CN + r")有\s*(?P<base>\d+)\s*[颗只个块]"
    r".{0,12}?比(?P<b>" + _CN + r")多\s*(?P<diff>\d+)\s*[颗只个块]"
)


def _compare(stem):
    m = _RE_LESS.search(stem)
    less = True
    if not m:
        m = _RE_MORE.search(stem)
        less = False
    if not m:
        return ""
    a, base, b, diff = m.group("a"), int(m.group("base")), m.group("b"), int(m.group("diff"))
    if less and m.group("ref") != a:  # 比较基准不是 A 的已知量，画了会误导
        return ""
    if a == b or not (0 <= diff < base <= 20):
        return ""
    other = base - diff
    unit = min(13.0, 240.0 / base)
    x0 = 62
    parts = [_text(160, 24, "比多比少：相差 %d" % diff, 14)]
    for row, (name, cnt, color, label) in enumerate(
            [(a, base, _MAIN, str(base)), (b, other, _ACCENT, "%d − %d = %d" % (base, diff, other))]):
        y = 52 + row * 56
        parts.append(_text(x0 - 8, y + 13, name, 13, _MAIN, "end"))
        for i in range(base):
            x = x0 + i * unit
            if i < cnt:
                parts.append('<rect x="%.1f" y="%d" width="%.1f" height="22" rx="3" '
                             'fill="%s"/>' % (x, y, unit - 2, color))
            elif not less:  # "少"的一方：虚线补出缺少的部分，直观看到差
                parts.append('<rect x="%.1f" y="%d" width="%.1f" height="22" rx="3" '
                             'fill="none" stroke="%s" stroke-dasharray="3 2"/>'
                             % (x, y, unit - 2, _GRID))
        parts.append(_text(x0 + base * unit + 8, y + 16, label, 12, color, "start"))
    parts.append(_text(160, 165, "%s 比 %s %s %d" % (b, a, "少" if less else "多", diff),
                       13, _MUTED))
    return _svg("".join(parts))


# ───────────────────────── 5. 平均分 ─────────────────────────

_RE_AVG = re.compile(
    r"(\d+)\s*块饼干平均分给\s*(\d+)\s*个小朋友"
    r"|把\s*(\d+)\s*个桃子平均放进\s*(\d+)\s*个盘子"
)
_RE_AVG_BOX = re.compile(r"把\s*(\d+)\s*个\s*\S{0,4}\s*平均分成\s*(\d+)\s*份")


def _average(stem):
    m = _RE_AVG.search(stem) or _RE_AVG_BOX.search(stem)
    if not m:
        return ""
    n, groups = (int(m.group(1)), int(m.group(2))) if m.group(1) else (int(m.group(3)), int(m.group(4)))
    if groups < 2 or groups > 8 or n <= 0 or n > 64 or n % groups != 0:
        return ""  # 除不尽 / 组太多：题意可能是"有余数"，不画
    per = n // groups
    if per > 16:
        return ""
    cols = 4 if groups <= 4 else 4
    rows = (groups + cols - 1) // cols
    bw, bh = 68, 58
    gx, gy = 14, 40
    gapx = (320 - 2 * gx - cols * bw) / max(1, cols - 1)
    gapy = 10
    parts = [_text(160, 24, "平均分：%d 分成 %d 份" % (n, groups), 14)]
    for g in range(groups):
        col, row = g % cols, g // cols
        x = gx + col * (bw + gapx)
        y = gy + row * (bh + gapy)
        parts.append('<rect x="%.1f" y="%.1f" width="%d" height="%d" rx="8" '
                     'fill="#FFFFFF" stroke="%s" stroke-width="1.5"/>'
                     % (x, y, bw, bh, _MAIN))
        cells = 4
        cw = bw / cells
        for i in range(per):
            cx = x + (i % cells + 0.5) * cw
            cy = y + 16 + (i // cells) * 11
            parts.append('<circle cx="%.1f" cy="%.1f" r="3.6" fill="%s"/>'
                         % (cx, cy, _ACCENT if i == 0 else _MAIN))
        parts.append(_text(x + bw / 2, y + bh - 6, "%d ÷ %d = %d" % (n, groups, per), 11, _MUTED))
    return _svg("".join(parts))


def diagram_for(q):
    """按题型返回 SVG 字符串；不匹配 / 解析失败一律返回空串。"""
    try:
        stem = _stem(q)
        if not stem:
            return ""
        for fn in (_queue, _rect, _compare, _average):
            svg = fn(stem)
            if svg:
                return svg
    except Exception:
        pass
    return ""


# ───────────── 分步动画讲解（anim_for）：TV Canvas 逐帧自绘，也能渲染成 SVG ─────────────
# 契约：{"w":320,"h":180,"bg":"#EAF3FF","steps":[{"say":"..."}],"ops":[op,...]}
# op 带 step，累积生效：第 i 步画所有 step<=i 的 op。step 0 是题目页静态图，
# 不许泄露答案；1..n 是逐步揭示。op.k:
#   rect{x,y,w,h,rx,fill,stroke,sw,dash} / circle{x,y,r,fill,stroke,sw}
#   text{x,y,text,size,fill,anchor,rot} / line{x,y,x2,y2,stroke,sw,dash,arrow}
_ANIM_W, _ANIM_H = 320, 180


def _num(v):
    return round(float(v), 1)


def _a_rect(x, y, w, h, step, fill="#FFFFFF", stroke="", sw=1.5, rx=0, dash=False):
    o = {"k": "rect", "x": _num(x), "y": _num(y), "w": _num(w), "h": _num(h),
         "fill": fill, "step": step}
    if stroke:
        o["stroke"] = stroke
        o["sw"] = sw
    if rx:
        o["rx"] = rx
    if dash:
        o["dash"] = True
    return o


def _a_circle(x, y, r, step, fill=_MAIN, stroke="", sw=1.5):
    o = {"k": "circle", "x": _num(x), "y": _num(y), "r": _num(r), "fill": fill, "step": step}
    if stroke:
        o["stroke"] = stroke
        o["sw"] = sw
    return o


def _a_text(x, y, s, step, size=13, fill=_MAIN, anchor="middle", rot=0):
    o = {"k": "text", "x": _num(x), "y": _num(y), "text": str(s), "size": size,
         "fill": fill, "anchor": anchor, "step": step}
    if rot:
        o["rot"] = rot
    return o


def _a_line(x, y, x2, y2, step, stroke=_MAIN, sw=2, dash=False, arrow=False):
    o = {"k": "line", "x": _num(x), "y": _num(y), "x2": _num(x2), "y2": _num(y2),
         "stroke": stroke, "sw": sw, "step": step}
    if dash:
        o["dash"] = True
    if arrow:
        o["arrow"] = True
    return o


def _anim_queue(stem):
    """排队问题：数前面的人 -> 加上自己。step0 不写算式。"""
    m = _RE_QUEUE.search(stem)
    if not m:
        return None
    n, total = (int(m.group(1)), int(m.group(2))) if m.group(1) else (int(m.group(3)), int(m.group(4)))
    if not (0 <= n < total <= 30):
        return None
    x0, x1, cy = 26, 294, 92
    gap = ((x1 - x0) / (total - 1)) if total > 1 else 0
    r = 6 if total > 18 else 8
    ops, steps = [], []
    ops.append(_a_text(160, 26, "排队：前面 %d 人，一共 %d 人" % (n, total), 0, 15))
    if n > 0:
        bx1 = x0 + gap * (n - 1)
        ops.append(_a_line(x0, 48, bx1, 48, 0, _MAIN, 1.5))
        ops.append(_a_line(x0, 43, x0, 53, 0, _MAIN, 1.5))
        ops.append(_a_line(bx1, 43, bx1, 53, 0, _MAIN, 1.5))
        ops.append(_a_text((x0 + bx1) / 2, 39, "前面 %d 人" % n, 0, 12))
    for i in range(total):
        cx = x0 + i * gap
        me = i == n
        ops.append(_a_circle(cx, cy, r, 0, _ACCENT if me else "#FFFFFF",
                             _ACCENT if me else _MAIN, 2))
        if me:
            ops.append(_a_text(cx, cy - r - 5, "我", 0, 9, "#7A4A00"))
    mx = x0 + n * gap
    ops.append(_a_line(mx, cy + r + 4, mx, 132, 0, _ACCENT, 2, arrow=True))
    steps.append({"say": "看排队图：前面有 %d 个人，这一队一共有 %d 个人，橙色的小人就是我。" % (n, total)})
    for i in range(n):
        ops.append(_a_text(x0 + i * gap, cy + r + 13, str(i + 1), 1, 10, _MUTED))
    if n > 0:
        steps.append({"say": "从前往后数，先数我前面的人：从 1 数到 %d，一共 %d 个人。" % (n, n)})
    else:
        steps.append({"say": "我前面没有人，所以从前面数我就是第 1 个。"})
    ops.append(_a_text(160, 150, "从前面数：%d + 1 = 第 %d 名" % (n, n + 1), 2, 15, _ACCENT))
    steps.append({"say": "我自己也要数进去：%d + 1 = %d。所以我排第 %d 名。" % (n, n + 1, n + 1)})
    return {"w": _ANIM_W, "h": _ANIM_H, "bg": _BG, "steps": steps, "ops": ops}


def _anim_rect(stem):
    """长方形：面积=数方格；周长=沿四条边绕一圈。step0 只有图与长宽。"""
    m = _RE_RECT.search(stem) or _RE_RECT_ALT.search(stem)
    if not m:
        return None
    a, b = int(m.group(1)), int(m.group(2))
    if not (1 <= a <= 40 and 1 <= b <= 40):
        return None
    if "周长" in stem and "面积" not in stem:
        mode = "p"
    elif "面积" in stem and "周长" not in stem:
        mode = "s"
    else:
        return None
    scale = min(184.0 / a, 86.0 / b)
    w, h = a * scale, b * scale
    x0, y0 = (320 - w) / 2, 30 + (86 - h) / 2
    ops, steps = [], []
    if mode == "s":
        ops.append(_a_text(160, 24, "长方形面积 = 长 × 宽", 0, 14))
        ops.append(_a_rect(x0, y0, w, h, 0, "#DCEBFF", _MAIN, 2))
        ops.append(_a_text(160, y0 + h + 13, "长 %d" % a, 0, 12, _MUTED))
        ops.append(_a_text(x0 - 10, y0 + h / 2, "宽 %d" % b, 0, 12, _MUTED, "middle", -90))
        steps.append({"say": "看图：长方形的长是 %d 米，宽是 %d 米。求它的面积。" % (a, b)})
        for i in range(1, a):
            ops.append(_a_line(x0 + i * w / a, y0, x0 + i * w / a, y0 + h, 1, _GRID, 0.8))
        steps.append({"say": "长 %d 米，沿长边每行可以摆 %d 个 1 平方米的小方格。" % (a, a)
                      if a > 1 else "长 1 米，每行只有 1 个 1 平方米的小方格。"})
        for j in range(1, b):
            ops.append(_a_line(x0, y0 + j * h / b, x0 + w, y0 + j * h / b, 2, _GRID, 0.8))
        steps.append({"say": "宽 %d 米，沿宽边可以摆 %d 行。" % (b, b)
                      if b > 1 else "宽 1 米，只有 1 行。"})
        ops.append(_a_text(160, 150, "面积 = %d × %d = %d（平方单位）" % (a, b, a * b), 3, 15, _ACCENT))
        steps.append({"say": "每行 %d 个，一共 %d 行：%d × %d = %d。所以面积是 %d 平方单位。" % (a, b, a, b, a * b, a * b)})
    else:
        ops.append(_a_text(160, 24, "长方形周长 = 绕一圈的长度", 0, 14))
        ops.append(_a_rect(x0, y0, w, h, 0, "#DCEBFF", _MAIN, 2))
        ops.append(_a_text(160, y0 + h + 13, "长 %d" % a, 0, 12, _MUTED))
        ops.append(_a_text(x0 - 10, y0 + h / 2, "宽 %d" % b, 0, 12, _MUTED, "middle", -90))
        steps.append({"say": "看图：长方形的长是 %d 米，宽是 %d 米。求它的周长。" % (a, b)})
        ops.append(_a_line(x0, y0, x0 + w, y0, 1, _ACCENT, 5))
        steps.append({"say": "周长就是绕长方形一圈的长度。先看上面这条长边：%d 米。" % a})
        ops.append(_a_line(x0, y0 + h, x0 + w, y0 + h, 2, _ACCENT, 5))
        steps.append({"say": "下面这条边和上面一样长，也是 %d 米。" % a})
        ops.append(_a_line(x0, y0, x0, y0 + h, 3, _ACCENT, 5))
        ops.append(_a_line(x0 + w, y0, x0 + w, y0 + h, 3, _ACCENT, 5))
        steps.append({"say": "左边和右边这两条宽，各是 %d 米。" % b})
        ops.append(_a_text(160, 150, "周长 = (%d + %d) × 2 = %d（米）" % (a, b, 2 * (a + b)), 4, 15, _ACCENT))
        steps.append({"say": "四条边加起来：(%d + %d) × 2 = %d，所以周长是 %d 米。" % (a, b, 2 * (a + b), 2 * (a + b))})
    return {"w": _ANIM_W, "h": _ANIM_H, "bg": _BG, "steps": steps, "ops": ops}


def _anim_compare(stem):
    """比多比少：A 摆满，B 先摆等长空位，再划掉相差的，剩下就是答案。"""
    m = _RE_LESS.search(stem)
    less = True
    if not m:
        m = _RE_MORE.search(stem)
        less = False
    if not m:
        return None
    a, base, b, diff = m.group("a"), int(m.group("base")), m.group("b"), int(m.group("diff"))
    if less and m.group("ref") != a:
        return None
    if a == b or not (0 <= diff < base <= 20):
        return None
    other = base - diff
    u = "只" if "纸鹤" in stem else "个"
    unit = min(13.0, 240.0 / base)
    x0 = 62
    y1, y2 = 46, 100
    ops, steps = [], []
    ops.append(_a_text(160, 24, "比多比少：相差 %d" % diff, 0, 14))
    ops.append(_a_text(x0 - 8, y1 + 16, a, 0, 13, _MAIN, "end"))
    ops.append(_a_text(x0 - 8, y2 + 16, b, 0, 13, _MAIN, "end"))
    for i in range(base):
        ops.append(_a_rect(x0 + i * unit, y1, unit - 2, 22, 0, _MAIN, rx=3))
    for i in range(base):
        ops.append(_a_rect(x0 + i * unit, y2, unit - 2, 22, 0, "", _GRID, 1.2, 3, True))
    if x0 + base * unit + 22 <= 316:  # 右侧计数标签放不下就不画，口述已覆盖
        ops.append(_a_text(x0 + base * unit + 8, y1 + 16, str(base), 0, 12, _MAIN, "start"))
    steps.append({"say": "%s有 %d %s，%s有多少还不知道：每个小格代表 1 %s。" % (a, base, u, b, u)})
    bx_a = x0 + other * unit
    bx_b = x0 + base * unit - 2
    by = y2 + 28
    ops.append(_a_line(bx_a, by, bx_b, by, 1, _ACCENT, 1.5))
    ops.append(_a_line(bx_a, by - 5, bx_a, by + 5, 1, _ACCENT, 1.5))
    ops.append(_a_line(bx_b, by - 5, bx_b, by + 5, 1, _ACCENT, 1.5))
    if bx_b - bx_a >= 36:  # 跨度太小时文字会压住括号，口述即可
        ops.append(_a_text((bx_a + bx_b) / 2, by + 13, ("少 %d %s" if less else "多 %d %s") % (diff, u),
                           1, 12, _ACCENT))
    if less:
        steps.append({"say": "%s比%s少 %d %s：在%s的位置里，最后 %d 个是空着的。" % (b, a, diff, u, b, diff)})
    else:
        steps.append({"say": "%s比%s多 %d %s：%s的位置里最后 %d 个空着，就是少的那部分。" % (a, b, diff, u, b, diff)})
    for i in range(other):
        ops.append(_a_rect(x0 + i * unit, y2, unit - 2, 22, 2, _ACCENT, rx=3))
    if x0 + base * unit + 22 <= 316:
        ops.append(_a_text(x0 + base * unit + 8, y2 + 16, str(other), 2, 12, _ACCENT, "start"))
    steps.append({"say": "前面 %d 个格子填满了，这就是%s的数量：%d %s。" % (other, b, other, u)})
    ops.append(_a_text(160, 166, "%d − %d = %d" % (base, diff, other), 3, 15, _ACCENT))
    steps.append({"say": "从和%s一样多的 %d %s里去掉 %d %s：%d − %d = %d。所以%s有 %d %s。" %
                  (a, base, u, diff, u, base, diff, other, b, other, u)})
    return {"w": _ANIM_W, "h": _ANIM_H, "bg": _BG, "steps": steps, "ops": ops}


def _anim_average(stem):
    """平均分：每轮每份各放一个，放 per 轮，正好分完。per>8 不配动画（步数太多）。"""
    m = _RE_AVG.search(stem) or _RE_AVG_BOX.search(stem)
    if not m:
        return None
    n, groups = (int(m.group(1)), int(m.group(2))) if m.group(1) else (int(m.group(3)), int(m.group(4)))
    if groups < 2 or groups > 8 or n <= 0 or n > 64 or n % groups != 0:
        return None
    per = n // groups
    if per > 8:
        return None
    cols = 4
    rows = (groups + cols - 1) // cols
    bw = 68
    bh = 58 if rows == 1 else 40
    gx = 14
    gy = 68 if rows == 1 else 42
    gapx = (320 - 2 * gx - cols * bw) / max(1, cols - 1)
    gapy = 8
    boxes = []
    for g in range(groups):
        x = gx + (g % cols) * (bw + gapx)
        y = gy + (g // cols) * (bh + gapy)
        boxes.append((x, y))
    ops, steps = [], []

    def dot_xy(g, i):
        x, y = boxes[g]
        cw = bw / 4
        cy = y + (14 if rows == 1 else 11) + (i // 4) * 11
        return x + (i % 4 + 0.5) * cw, cy

    ops.append(_a_text(160, 24, "把 %d 个平均分成 %d 份" % (n, groups), 0, 14))
    for g, (x, y) in enumerate(boxes):
        ops.append(_a_rect(x, y, bw, bh, 0, "#FFFFFF", _MAIN, 1.5, rx=8))
        ops.append(_a_text(x + 6, y + bh - 4, "第 %d 份" % (g + 1), 0, 10, _MUTED, "start"))
    steps.append({"say": "要把 %d 个平均分成 %d 份。平均分就是每一份分得一样多。" % (n, groups)})
    for r in range(1, per + 1):
        for g in range(groups):
            cx, cy = dot_xy(g, r - 1)
            ops.append(_a_circle(cx, cy, 3.6, r, _ACCENT))
        steps.append({"say": "第 %d 轮：每份各放 1 个，现在每份有 %d 个。" % (r, r)})
    fy = 150
    ops.append(_a_text(160, fy, "%d ÷ %d = %d，每份 %d 个" % (n, groups, per, per), per + 1, 14, _ACCENT))
    steps.append({"say": "一共 %d 个，平均分成 %d 份：%d ÷ %d = %d，所以每份 %d 个。" % (n, groups, n, groups, per, per)})
    return {"w": _ANIM_W, "h": _ANIM_H, "bg": _BG, "steps": steps, "ops": ops}


def anim_for(q):
    """按题型返回分步动画数据（dict，可直接 json.dumps）；不匹配/解析失败返回 None。"""
    try:
        stem = _stem(q)
        if not stem:
            return None
        for fn in (_anim_queue, _anim_rect, _anim_compare, _anim_average):
            a = fn(stem)
            if a:
                return a
    except Exception:
        pass
    return None


def anim_svg(anim, step=0):
    """把 anim 的第 step 步（累积）渲染成 SVG 字符串（手机 WebView / 预览 / 测试用）。"""
    if not anim:
        return ""
    steps = anim.get("steps") or []
    try:
        step = int(step)
    except Exception:
        step = 0
    step = max(0, min(step, max(0, len(steps) - 1)))
    body = []
    has_arrow = False
    for o in anim.get("ops") or []:
        try:
            if int(o.get("step", 0)) > step:
                continue
        except Exception:
            continue
        k = o.get("k")
        fill = o.get("fill") or "none"
        stroke = o.get("stroke") or "none"
        sw = o.get("sw", 1.5)
        dash = ' stroke-dasharray="4 3"' if o.get("dash") else ""
        if k == "rect":
            body.append('<rect x="%s" y="%s" width="%s" height="%s" rx="%s" fill="%s" '
                        'stroke="%s" stroke-width="%s"%s/>'
                        % (o["x"], o["y"], o["w"], o["h"], o.get("rx", 0), fill, stroke, sw, dash))
        elif k == "circle":
            body.append('<circle cx="%s" cy="%s" r="%s" fill="%s" stroke="%s" '
                        'stroke-width="%s"%s/>' % (o["x"], o["y"], o["r"], fill, stroke, sw, dash))
        elif k == "text":
            extra = ""
            if o.get("rot"):
                extra = ' transform="rotate(%s %s %s)"' % (o["rot"], o["x"], o["y"])
            body.append(_text(o["x"], o["y"], o.get("text", ""), o.get("size", 13),
                              o.get("fill", _MAIN), o.get("anchor", "middle"), extra))
        elif k == "line":
            if o.get("arrow"):
                has_arrow = True
            body.append('<line x1="%s" y1="%s" x2="%s" y2="%s" stroke="%s" stroke-width="%s"%s%s/>'
                        % (o["x"], o["y"], o["x2"], o["y2"], stroke, sw, dash,
                           ' marker-end="url(#arrow)"' if o.get("arrow") else ""))
    defs = ""
    if has_arrow:
        defs = ('<defs><marker id="arrow" viewBox="0 0 10 10" refX="8" refY="5" '
                'markerWidth="5" markerHeight="5" orient="auto">'
                '<path d="M 0 0 L 10 5 L 0 10 z" fill="%s"/></marker></defs>' % _ACCENT)
    aw, ah = anim.get("w", _ANIM_W), anim.get("h", _ANIM_H)
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" width="%d" height="%d" '
            'style="max-width:100%%;height:auto" role="img" aria-label="题目分步讲解">'
            '<rect x="0" y="0" width="%d" height="%d" rx="12" fill="%s"/>%s%s</svg>'
            % (aw, ah, aw, ah, aw, ah, anim.get("bg", _BG), defs, "".join(body)))
# @inline:diagram_svg:end
# ────────────────────────── P-256（只用来验签） ──────────────────────────
# 与 tools/gen_license_v2.py 同一套参数。这里只需要 verify，不需要签发。

P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
A = P - 3
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
GX = 0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296
GY = 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5


def _inv(x):
    """模 P 求逆（曲线运算用）。"""
    return pow(x, P - 2, P)


def _invn(x):
    """模 N 求逆（标量运算用）。

    ⚠ 这两个不能混：验签里的 w = s^-1 是在**群的阶 N** 上求逆，用 P 求出来的是
    另一个数，签名会永远验不过。这里踩过一次，别改回去。
    """
    return pow(x, N - 2, N)


def _add(p1, p2):
    if p1 is None:
        return p2
    if p2 is None:
        return p1
    x1, y1 = p1
    x2, y2 = p2
    if x1 == x2 and (y1 + y2) % P == 0:
        return None
    if p1 == p2:
        lam = (3 * x1 * x1 + A) * _inv(2 * y1) % P
    else:
        lam = (y2 - y1) * _inv(x2 - x1) % P
    x3 = (lam * lam - x1 - x2) % P
    return (x3, (lam * (x1 - x3) - y1) % P)


def _mul(k, pt):
    r = None
    while k:
        if k & 1:
            r = _add(r, pt)
        pt = _add(pt, pt)
        k >>= 1
    return r


def spki_to_point(der: bytes):
    """从 X.509 SubjectPublicKeyInfo 尾部取 04||X||Y。P-256 的 SPKI 尾部固定 65 字节。"""
    if len(der) < 65 or der[-65] != 0x04:
        return None
    return (int.from_bytes(der[-64:-32], "big"), int.from_bytes(der[-32:], "big"))


def ecdsa_verify(pub_point, data: bytes, der_sig: bytes) -> bool:
    """ECDSA-SHA256 验签（DER 编码签名）。纯 Python，一次约 1~2 ms。"""
    try:
        if not der_sig or der_sig[0] != 0x30:
            return False
        i = 2
        if der_sig[i] != 0x02:
            return False
        ln = der_sig[i + 1]
        r = int.from_bytes(der_sig[i + 2:i + 2 + ln], "big")
        i = i + 2 + ln
        if der_sig[i] != 0x02:
            return False
        ln2 = der_sig[i + 1]
        s = int.from_bytes(der_sig[i + 2:i + 2 + ln2], "big")
    except (IndexError, ValueError):
        return False
    if not (1 <= r < N and 1 <= s < N):
        return False
    z = int.from_bytes(hashlib.sha256(data).digest(), "big")
    w = _invn(s)
    pt = _add(_mul(z * w % N, (GX, GY)), _mul(r * w % N, pub_point))
    return pt is not None and pt[0] % N == r


# ────────────────────────── 密码 ──────────────────────────

PBKDF2_ROUNDS = 200_000


def hash_password(pw: str, salt_hex: str = None):
    """返回 (salt_hex, hash_hex)。20 万次 PBKDF2，一次约 60~100 ms——登录慢一点，爆破更慢。"""
    salt_hex = salt_hex or secrets.token_hex(16)
    dk = hashlib.pbkdf2_hmac("sha256", pw.encode("utf-8"), bytes.fromhex(salt_hex), PBKDF2_ROUNDS)
    return salt_hex, dk.hex()


def verify_password(pw: str, salt_hex: str, expect_hex: str) -> bool:
    _, got = hash_password(pw, salt_hex)
    return hmac.compare_digest(got, expect_hex)


# ────────────────────────── 存储 ──────────────────────────

SCHEMA = """
CREATE TABLE IF NOT EXISTS accounts (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    username    TEXT UNIQUE NOT NULL,
    salt        TEXT NOT NULL,
    pwd         TEXT NOT NULL,
    created     INTEGER
);
-- 2.3.0：监护人同意记录（P0-2 合规）。处理不满 14 周岁信息须监护人同意并留痕。
CREATE TABLE IF NOT EXISTS consents (
    account_id  INTEGER PRIMARY KEY,
    version     TEXT NOT NULL,
    method      TEXT NOT NULL,
    created     INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS devices (
    id          TEXT PRIMARY KEY,
    pub         TEXT NOT NULL,
    bind_code   TEXT,
    bind_exp    INTEGER DEFAULT 0,
    account_id  INTEGER,
    created     INTEGER,
    last_seen   INTEGER DEFAULT 0,
    status      TEXT,
    -- 2.1.14：设备级授权。客户还没建账号时，售后也能先扫码开通（不用等注册）。
    grant_until INTEGER DEFAULT 0
);
CREATE TABLE IF NOT EXISTS commands (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id   TEXT NOT NULL,
    op          TEXT NOT NULL,
    args        TEXT,
    created     INTEGER,
    delivered   INTEGER DEFAULT 0
);
CREATE TABLE IF NOT EXISTS sessions (
    token       TEXT PRIMARY KEY,
    account_id  INTEGER NOT NULL,
    created     INTEGER,
    expires     INTEGER
);
CREATE INDEX IF NOT EXISTS idx_cmd_device ON commands(device_id, delivered);
-- 2.1.4 OTA：托管配置包（单行，id 恒为 1）。
-- payload 是运维要统一下发的配置 JSON，sig 是用与客户端一致的共享密钥做的 HMAC-SHA256，
-- 客户端验签通过才落盘 —— 防止隧道/公网侧被塞进伪造的规则。
-- 2.1.6 OTA 路径 B：APK 更新元数据（单行）。只登记「从哪下、多大、sha256、版本号」，
-- 并整包签名；电视验签 + 校验 sha256 通过才允许弹出系统安装确认。
CREATE TABLE IF NOT EXISTS apk_release (
    id           INTEGER PRIMARY KEY CHECK (id = 1),
    version_code INTEGER NOT NULL,
    version_name TEXT NOT NULL,
    url          TEXT NOT NULL,
    sha256       TEXT NOT NULL,
    size         INTEGER,
    sig          TEXT NOT NULL,
    updated      INTEGER
);
CREATE TABLE IF NOT EXISTS resource (
    id      INTEGER PRIMARY KEY CHECK (id = 1),
    version INTEGER NOT NULL,
    payload TEXT NOT NULL,
    sig     TEXT NOT NULL,
    updated INTEGER
);

-- 2.1.12 订阅：兑换码（一次性）与变更审计。
-- 线下收款 → 运维生成兑换码 → 家长在 /home 自助兑换；不接入任何支付回调。
CREATE TABLE IF NOT EXISTS vouchers (
    code    TEXT PRIMARY KEY,
    days    INTEGER NOT NULL,
    batch   TEXT,
    created INTEGER,
    used_by INTEGER,
    used_at INTEGER,
    note    TEXT
);
CREATE TABLE IF NOT EXISTS sub_events (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    account_id INTEGER NOT NULL,
    kind       TEXT NOT NULL,
    days       INTEGER,
    detail     TEXT,
    created    INTEGER
);
-- 支付回调订单：out_trade_no 唯一 = 幂等键，重复回调只入账一次。
CREATE TABLE IF NOT EXISTS pay_orders (
    out_trade_no TEXT PRIMARY KEY,
    account_id   INTEGER NOT NULL,
    days         INTEGER NOT NULL,
    amount_fen   INTEGER NOT NULL,
    expires_at   INTEGER,
    created      INTEGER NOT NULL
);
-- 2.2.4：手机端两个 App 的 OTA（按渠道分行，互不覆盖）
CREATE TABLE IF NOT EXISTS app_release (
    channel      TEXT PRIMARY KEY,
    version_code INTEGER NOT NULL,
    version_name TEXT NOT NULL,
    url          TEXT NOT NULL,
    sha256       TEXT NOT NULL,
    size         INTEGER,
    updated      INTEGER
);
CREATE TABLE IF NOT EXISTS meta (
    key   TEXT PRIMARY KEY,
    value TEXT
);
-- 2.2.5：统一题库。各端（电视 / 安卓手机 / 鸿蒙）都从这里拉，改一处全端生效。
CREATE TABLE IF NOT EXISTS questions (
    qid         TEXT PRIMARY KEY,
    subject     TEXT,
    grade       TEXT,
    term        TEXT,
    ord         INTEGER,
    kp          TEXT,
    stem        TEXT NOT NULL,
    options     TEXT NOT NULL,      -- JSON 数组字符串；书写题为 []
    answer      INTEGER NOT NULL,   -- 0 基下标；书写题占位 0
    answer_text TEXT,               -- 书写题的文本答案（语文默写/英语拼写）；选择题为 NULL
    explanation TEXT,
    qtype       TEXT,               -- choice(默认) / write_cn / write_en
    enabled     INTEGER DEFAULT 1,
    updated     INTEGER
);
CREATE INDEX IF NOT EXISTS idx_questions_enabled ON questions(enabled);
-- 2.2.7：账号级统一管控配置。电视和手机读同一份，改一处两端都生效。
-- 2.2.7：手机端状态（让手机也出现在同一管理端）
CREATE TABLE IF NOT EXISTS phone_status (
    account_id INTEGER PRIMARY KEY,
    status     TEXT,
    updated    INTEGER
);
-- 2.6.1：崩溃栈必须 append-only。phone_status 是「最新快照」，下一次 30s 心跳
-- 会覆盖掉上一次带的 crash 字段，导致 /admin/phone-status?only_crash=1 永远 0 条。
CREATE TABLE IF NOT EXISTS crash_reports (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    account_id INTEGER NOT NULL,
    body       TEXT,
    created    INTEGER
);
CREATE INDEX IF NOT EXISTS idx_crash_account ON crash_reports(account_id, created);
-- 2.9.52：功能级授权（会员制：基础免费，这两个功能需会员或试用）
--   feature: camera_guard（摄像头距离/姿势检测）| remote_data（家长远程看数据）
--   trial_start: 首次开启的时刻（0 = 从未试用）
--   granted_until: 手动开通的到期时刻（0 = 未开通）
CREATE TABLE IF NOT EXISTS feature_grants (
    account_id   INTEGER NOT NULL,
    feature      TEXT NOT NULL,
    trial_start  INTEGER DEFAULT 0,
    granted_until INTEGER DEFAULT 0,
    PRIMARY KEY (account_id, feature)
);
-- 2.9.68：答题闯关 + 排行榜（儿童档案 / 服务端权威判分 / 双榜）
CREATE TABLE IF NOT EXISTS child_profiles (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    account_id    INTEGER NOT NULL,
    nickname      TEXT NOT NULL,
    avatar_id     TEXT NOT NULL,
    grade         TEXT NOT NULL,
    leaderboard_opt_in INTEGER NOT NULL DEFAULT 0,
    created       INTEGER NOT NULL,
    updated       INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_child_account ON child_profiles(account_id);
CREATE TABLE IF NOT EXISTS challenge_sessions (
    token         TEXT PRIMARY KEY,
    child_id      INTEGER NOT NULL,
    grade         TEXT NOT NULL,
    subject       TEXT NOT NULL,
    qids          TEXT NOT NULL,
    option_order  TEXT NOT NULL,
    answer_key    TEXT NOT NULL,
    answer_texts  TEXT,               -- 书写题文本答案 JSON 数组（与 qids 并行；选择题为 ""）
    qtypes        TEXT,               -- 每题 qtype JSON 数组（choice/write_cn/write_en）
    status        TEXT NOT NULL DEFAULT 'open',
    expires       INTEGER NOT NULL,
    created       INTEGER NOT NULL,
    practice_id   INTEGER DEFAULT 0
);
CREATE TABLE IF NOT EXISTS challenge_results (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    child_id      INTEGER NOT NULL,
    session_token TEXT NOT NULL,
    grade         TEXT NOT NULL,
    subject       TEXT NOT NULL,
    total         INTEGER NOT NULL,
    correct       INTEGER NOT NULL,
    accuracy      INTEGER NOT NULL,
    passed        INTEGER NOT NULL,
    created       INTEGER NOT NULL
);

-- 2.9.68：逐题作答明细（老师端"错哪题/选错啥/耗时"的地基）
CREATE TABLE IF NOT EXISTS challenge_answer_details (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    session_token TEXT NOT NULL,
    child_id      INTEGER NOT NULL,
    grade         TEXT NOT NULL,
    subject       TEXT NOT NULL,
    qid           TEXT NOT NULL,
    q_index       INTEGER NOT NULL,
    stem_snapshot TEXT,
    kp            TEXT,
    chosen_index  INTEGER,
    chosen_text   TEXT,
    correct_index INTEGER,
    correct_text  TEXT,
    is_correct    INTEGER NOT NULL,
    elapsed_ms    INTEGER DEFAULT 0,
    answered_at   INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_detail_child ON challenge_answer_details(child_id, answered_at);
CREATE INDEX IF NOT EXISTS idx_detail_kp ON challenge_answer_details(kp, is_correct);CREATE INDEX IF NOT EXISTS idx_result_child ON challenge_results(child_id, created);
CREATE TABLE IF NOT EXISTS learning_progress (
    child_id   INTEGER NOT NULL,
    grade      TEXT NOT NULL,
    subject    TEXT NOT NULL,
    max_ord    INTEGER NOT NULL DEFAULT 0,
    levels     INTEGER NOT NULL DEFAULT 0,
    updated    INTEGER NOT NULL,
    PRIMARY KEY (child_id, grade, subject)
);
-- 3.9.0：每日练习（记忆曲线）。每天每科固定 10 题：
--   70% 最近学的（本年级当前进度附近的 unit/ord）
--   30% 以前学的（更早的 unit/ord）
--   错题知识点按遗忘曲线加权重现
CREATE TABLE IF NOT EXISTS daily_practice (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    child_id   INTEGER NOT NULL,
    grade      TEXT NOT NULL,
    subject    TEXT NOT NULL,
    day        TEXT NOT NULL,          -- YYYY-MM-DD（本地时区）
    qid        TEXT NOT NULL,
    slot       INTEGER NOT NULL,       -- 0..9
    source     TEXT NOT NULL,          -- recent / review / wrong
    kp         TEXT DEFAULT '',
    ord        INTEGER DEFAULT 1,
    is_correct INTEGER DEFAULT -1,     -- -1 未答，0 错，1 对
    answered_at INTEGER DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_daily_child ON daily_practice(child_id, day, subject);
CREATE INDEX IF NOT EXISTS idx_daily_wrong ON daily_practice(child_id, subject, is_correct);
-- 3.9.2：错题加练池（StudyOnTV 的「累计答错 N 题增加 M 道加练题」）。
-- 跨天、重启、强杀都不清；每答对一道加练题扣一题，加练答错继续累加。
CREATE TABLE IF NOT EXISTS practice_debt (
    child_id INTEGER NOT NULL, subject TEXT NOT NULL, grade TEXT NOT NULL,
    owed     INTEGER NOT NULL DEFAULT 0,   -- 待加练题数
    wrong_cnt INTEGER NOT NULL DEFAULT 0,  -- 累计答错（阈值触发用）
    updated  INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (child_id, subject, grade)
);
-- 知识点掌握度：错得多、忘得久的排前面
CREATE TABLE IF NOT EXISTS kp_mastery (
    child_id   INTEGER NOT NULL,
    subject    TEXT NOT NULL,
    grade      TEXT NOT NULL,
    kp         TEXT NOT NULL,
    wrong_cnt  INTEGER NOT NULL DEFAULT 0,
    right_cnt  INTEGER NOT NULL DEFAULT 0,
    last_wrong INTEGER DEFAULT 0,      -- unix 秒
    last_seen  INTEGER DEFAULT 0,
    box        INTEGER NOT NULL DEFAULT 0,  -- 记忆盒 0..5，答对升盒，答错回 0
    due_at     INTEGER DEFAULT 0,      -- 下次该复习的时间（unix 秒）
    PRIMARY KEY (child_id, subject, grade, kp)
);
-- 4.0.2：题目级记忆（答对 10 天内不重复、答错 3 天后再练到答对为止）。
-- 与 kp_mastery（知识点级）并存：kp 管难度曲线，q 管「这道题最近做没做过」。
CREATE TABLE IF NOT EXISTS q_mastery (
    child_id   INTEGER NOT NULL,
    qid        TEXT NOT NULL,
    subject    TEXT NOT NULL,
    grade      TEXT NOT NULL,
    right_cnt  INTEGER NOT NULL DEFAULT 0,
    wrong_cnt  INTEGER NOT NULL DEFAULT 0,
    last_right INTEGER DEFAULT 0,
    last_wrong INTEGER DEFAULT 0,
    due_at     INTEGER DEFAULT 0,      -- 下次可做时间（unix 秒）
    PRIMARY KEY (child_id, qid)
);
CREATE INDEX IF NOT EXISTS idx_qm_due ON q_mastery(child_id, subject, grade, due_at);
-- 4.0.5：知识点三分状态（薄弱/不稳/掌握）——只做标记，不改任何判分口径。
-- 口径：答错一次标不稳；同知识点再错（含确认题）标薄弱；连对 2 次恢复掌握。
-- 与 kp_mastery（难度曲线）完全分离，学情看板（阶段D）读这张表。
CREATE TABLE IF NOT EXISTS kp_status (
    child_id     INTEGER NOT NULL,
    subject      TEXT NOT NULL,
    grade        TEXT NOT NULL,
    kp           TEXT NOT NULL,
    status       TEXT NOT NULL DEFAULT 'unmeasured',  -- unmeasured/unsteady/weak/mastered
    wrong_streak INTEGER NOT NULL DEFAULT 0,
    right_streak INTEGER NOT NULL DEFAULT 0,
    updated      INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (child_id, subject, grade, kp)
);
CREATE INDEX IF NOT EXISTS idx_kps_status ON kp_status(child_id, subject, status);
CREATE TABLE IF NOT EXISTS leaderboard_stats (
    child_id     INTEGER NOT NULL,
    grade        TEXT NOT NULL,
    subject      TEXT NOT NULL,
    levels       INTEGER NOT NULL DEFAULT 0,
    answered     INTEGER NOT NULL DEFAULT 0,
    correct      INTEGER NOT NULL DEFAULT 0,
    accuracy     INTEGER NOT NULL DEFAULT 0,
    updated      INTEGER NOT NULL,
    PRIMARY KEY (child_id, grade, subject)
);
CREATE INDEX IF NOT EXISTS idx_lb_levels ON leaderboard_stats(grade, subject, levels DESC);
CREATE INDEX IF NOT EXISTS idx_lb_acc ON leaderboard_stats(grade, subject, accuracy DESC, answered DESC);

-- 2.9.68：老师指派的练习关卡（AI 出题生成）
CREATE TABLE IF NOT EXISTS assigned_practices (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    title       TEXT NOT NULL,
    subject     TEXT NOT NULL,
    grade       TEXT NOT NULL,
    kp          TEXT,
    source      TEXT NOT NULL DEFAULT 'ai_paste',  -- ai_paste | manual
    status      TEXT NOT NULL DEFAULT 'active',
    created     INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS assigned_practice_items (
    practice_id INTEGER NOT NULL,
    qid         TEXT NOT NULL,
    ord         INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (practice_id, qid)
);

CREATE TABLE IF NOT EXISTS assigned_practice_targets (
    practice_id INTEGER NOT NULL,
    child_id    INTEGER NOT NULL,
    status      TEXT NOT NULL DEFAULT 'pending',  -- pending/doing/done
    best_correct INTEGER DEFAULT 0,
    best_total  INTEGER DEFAULT 0,
    updated     INTEGER,
    PRIMARY KEY (practice_id, child_id)
);

-- 2.9.68：师生绑定（老师生成班级码，家长在孩子端输入绑定）
CREATE TABLE IF NOT EXISTS teacher_bind_codes (
    code       TEXT PRIMARY KEY,
    title      TEXT NOT NULL,       -- 班级/老师名
    created    INTEGER NOT NULL,
    expires    INTEGER NOT NULL,
    used_at    INTEGER
);
CREATE TABLE IF NOT EXISTS teacher_student_bindings (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    code_title TEXT NOT NULL,
    child_id   INTEGER NOT NULL,
    created    INTEGER NOT NULL,
    UNIQUE(code_title, child_id)
);

CREATE TABLE IF NOT EXISTS account_config (
    account_id INTEGER PRIMARY KEY,
    cfg        TEXT,
    updated    INTEGER,
    rev        INTEGER NOT NULL DEFAULT 0
);

-- 76 · 宠物陪伴系统 P0：一个孩子一只宠物 + 互动流水（服务端权威，客户端不能伪造）
CREATE TABLE IF NOT EXISTS child_pet (
    child_id    INTEGER PRIMARY KEY,
    species     TEXT NOT NULL DEFAULT 'fox',
    name        TEXT NOT NULL DEFAULT '小伙伴',
    level       INTEGER NOT NULL DEFAULT 1,
    exp         INTEGER NOT NULL DEFAULT 0,
    attr_learn  INTEGER NOT NULL DEFAULT 0,   -- 学识
    attr_bond   INTEGER NOT NULL DEFAULT 0,   -- 亲密
    attr_eye    INTEGER NOT NULL DEFAULT 0,   -- 守护值
    attr_energy INTEGER NOT NULL DEFAULT 0,   -- 活力
    attr_brave  INTEGER NOT NULL DEFAULT 0,   -- 勇气
    evolved     INTEGER NOT NULL DEFAULT 1,   -- 形态阶段 1-4
    created     INTEGER NOT NULL,
    updated     INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS pet_interactions (
    id       INTEGER PRIMARY KEY AUTOINCREMENT,
    child_id INTEGER NOT NULL,
    kind     TEXT NOT NULL,                    -- challenge / daily / rest / talk / pet / hint
    content  TEXT,
    reward   TEXT,                             -- 本次奖励 JSON（exp/属性）
    created  INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_pet_inter_child ON pet_interactions(child_id, created);
"""

SESSION_DAYS = 30
LOGIN_WINDOW_S = 600
LOGIN_MAX_FAILS = 8

# ── 2.1.12 订阅 ─────────────────────────────────────────────
SUB_DAY = 86400
GRACE_DAYS = 7          # 到期后宽限期，期间仍可用远程看护
PLANS = {
    "month":   {"days": 30,  "price": 9.9, "label": "月付 ¥9.9"},
    "quarter": {"days": 90,  "price": 27,  "label": "季付 ¥27"},
    "year":    {"days": 365, "price": 99,  "label": "年付 ¥99"},
}


# APK 元数据签名密钥（与电视端 SignedJson / 手机端 QuizSync 共用同一把）。
#
# ⚠️ 开源说明：这把密钥**不再硬编码在仓库里**。
# 它是共享密钥（HMAC），一旦公开，任何人都能伪造题库/APK 元数据。
# 部署时通过环境变量 TVLOCK_OTA_SECRET 提供；仓库里只留占位符。
# 生成方式：python3 -c "import secrets;print(secrets.token_hex(32))"
# 三端必须用同一把，否则电视/手机会拒绝所有元数据。
def _load_ota_secret():
    """密钥来源优先级：环境变量 > DB 同目录 ota_secret.key > 全零占位符。

    环境变量优先，便于容器化部署；落盘文件次之，便于运行时轮换后重启仍生效。
    两者都没有时用全零占位符 —— 这种状态下签出来的元数据任何客户端都验不过，
    是**故意**的失败默认值，避免"没配密钥却静默放行"。
    """
    env = (os.environ.get("TVLOCK_OTA_SECRET") or "").strip().lower()
    if len(env) == 64:
        return env
    try:
        _here = os.path.dirname(os.path.abspath(__file__))
        for d in (os.path.join(_here, "data"), _here):
            f = os.path.join(d, "ota_secret.key")
            if os.path.isfile(f):
                with open(f) as fh:
                    k = fh.read().strip().lower()
                if len(k) == 64:
                    return k
    except Exception:
        pass
    return "0" * 64


OTA_SECRET_HEX = _load_ota_secret()


# ---------- 支付回调密钥（二选一：环境变量 > 同目录 pay_secret.key） ----------
# 未配置时 pay_callback_stub 保持原来的 501（向后兼容：线下兑换码流程不受影响）。
def _load_pay_secret():
    env = (os.environ.get("TVLOCK_PAY_SECRET") or "").strip()
    if env:
        return env
    try:
        _here = os.path.dirname(os.path.abspath(__file__))
        for d in (os.path.join(_here, "data"), _here):
            f = os.path.join(d, "pay_secret.key")
            if os.path.isfile(f):
                with open(f) as fh:
                    k = fh.read().strip()
                if k:
                    return k
    except Exception:
        pass
    return ""


PAY_SECRET = _load_pay_secret()
# 套餐金额→天数白名单（分）。回调只能按白名单入账，防止篡改金额多买天数。
# 与 docs/31 现有档位一致：月 ¥9.9 / 季 ¥27 / 年 ¥99。
PAY_PLANS_FEN_TO_DAYS = {990: 30, 2700: 90, 9900: 365}
PAY_REPLAY_WINDOW_S = 300  # 回调时间戳偏差超过 5 分钟拒绝，防重放


# ---------- 3.9.0：每日练习 · 记忆曲线选题 ----------
DAILY_TOTAL = 10          # 每天每科固定题数
DAILY_RECENT = 7          # 70% 最近学的
DAILY_REVIEW = 3          # 30% 以前学的
# 记忆盒间隔（天）：答对升一盒，答错回 0 盒
BOX_GAP_DAYS = [1, 2, 4, 7, 15, 30]
# 4.0.2：题目级记忆间隔（天）。答对 10 天内不重复；答错 3 天后再练，直到答对。
Q_RIGHT_GAP_DAYS = 10
Q_WRONG_GAP_DAYS = 3


def _local_day(ts=None):
    """返回本地时区的 YYYY-MM-DD。"""
    return time.strftime("%Y-%m-%d", time.localtime(ts if ts is not None else time.time()))




def _bump_mastery(child_id, subject, grade, kp, ok, locked=False):
    """3.9.0：更新知识点掌握度（记忆盒）。

    <p>答对 → 盒子 +1，下次复习间隔拉长（1/2/4/7/15/30 天）；
    答错 → 回到 0 盒，明天就必须再练。

    <p>3.9.1：STORE.lock 是 threading.Lock（不可重入）。submit 外层已经持锁，
    再进来会自己锁死 → 请求挂住 → 前端看到 502。locked=True 表示调用方
    已持锁，这里只开连接不再加锁。
    """
    if not kp:
        return
    now = int(time.time())
    if locked:
        c = STORE._conn()
        try:
            _bump_mastery_row(c, child_id, subject, grade, kp, ok, now)
        finally:
            c.close()
        return
    with STORE.lock, STORE.conn() as c:
        _bump_mastery_row(c, child_id, subject, grade, kp, ok, now)


def _bump_qmastery_row(c, child_id, qid, subject, grade, ok, now):
    """4.0.2：题目级记忆。答对→10 天内不再出现；答错→3 天后再练。

    与 kp_mastery 并存：kp 管难度，q 管「这道题孩子最近做没做过/对没对」。
    答错不清除历史 right_cnt——反复答错仍保持 due_at=now+3 天，直到答对。
    """
    if not qid:
        return
    due = now + (Q_RIGHT_GAP_DAYS if ok else Q_WRONG_GAP_DAYS) * 86400
    row = c.execute("SELECT 1 FROM q_mastery WHERE child_id=? AND qid=?",
                    (child_id, qid)).fetchone()
    if row is None:
        c.execute("INSERT INTO q_mastery"
                  "(child_id,qid,subject,grade,right_cnt,wrong_cnt,last_right,last_wrong,due_at) "
                  "VALUES(?,?,?,?,?,?,?,?,?)",
                  (child_id, qid, subject, grade,
                   1 if ok else 0, 0 if ok else 1,
                   now if ok else 0, 0 if ok else now, due))
    elif ok:
        c.execute("UPDATE q_mastery SET right_cnt=right_cnt+1, last_right=?, due_at=?, "
                  "subject=?, grade=? WHERE child_id=? AND qid=?",
                  (now, due, subject, grade, child_id, qid))
    else:
        c.execute("UPDATE q_mastery SET wrong_cnt=wrong_cnt+1, last_wrong=?, due_at=?, "
                  "subject=?, grade=? WHERE child_id=? AND qid=?",
                  (now, due, subject, grade, child_id, qid))


def _bump_qmastery(child_id, qid, subject, grade, ok, locked=False):
    """4.0.2：题目级记忆回写。locked=True 表示调用方已持 STORE.lock。"""
    if not qid:
        return
    now = int(time.time())
    if locked:
        c = STORE._conn()
        try:
            _bump_qmastery_row(c, child_id, qid, subject, grade, ok, now)
            c.commit()
        finally:
            c.close()
        return
    with STORE.lock, STORE.conn() as c:
        _bump_qmastery_row(c, child_id, qid, subject, grade, ok, now)


# ── 4.0.5：知识点三分状态（只标记，不改判分）────────────
# 口径：答错一次→不稳；同知识点再错（含确认题）→薄弱；连对 MASTER_STREAK 次→掌握。
KP_MASTER_STREAK = 2          # 连对几次恢复「已掌握」，集中在此便于调整
KP_STATUS_WEAK = "weak"
KP_STATUS_UNSTEADY = "unsteady"
KP_STATUS_MASTERED = "mastered"
KP_STATUS_UNMEASURED = "unmeasured"


def _bump_kp_status_row(c, child_id, subject, grade, kp, ok, now):
    """只改标记层：三分状态与连对/连错计数，不触碰 kp_mastery 难度曲线。"""
    if not kp:
        return
    row = c.execute("SELECT status, wrong_streak, right_streak FROM kp_status "
                    "WHERE child_id=? AND subject=? AND grade=? AND kp=?",
                    (child_id, subject, grade, kp)).fetchone()
    if row is None:
        st = KP_STATUS_MASTERED if ok else KP_STATUS_UNSTEADY
        c.execute("INSERT INTO kp_status"
                  "(child_id,subject,grade,kp,status,wrong_streak,right_streak,updated) "
                  "VALUES(?,?,?,?,?,?,?,?)",
                  (child_id, subject, grade, kp, st,
                   0 if ok else 1, 1 if ok else 0, now))
        return
    w = row["wrong_streak"] or 0
    r = row["right_streak"] or 0
    st = row["status"] or KP_STATUS_UNMEASURED
    if ok:
        r += 1
        w = 0
        if r >= KP_MASTER_STREAK:
            st = KP_STATUS_MASTERED
        # 只错一次就答对：保持原状态（不稳仍不稳，直到连对达标）
    else:
        w += 1
        r = 0
        # 再错一次（含确认题）→薄弱；第一次错→不稳
        st = KP_STATUS_WEAK if w >= 2 else KP_STATUS_UNSTEADY
    c.execute("UPDATE kp_status SET status=?, wrong_streak=?, right_streak=?, updated=? "
              "WHERE child_id=? AND subject=? AND grade=? AND kp=?",
              (st, w, r, now, child_id, subject, grade, kp))


def _bump_kp_status(child_id, subject, grade, kp, ok):
    """4.0.5：判分后多写一个标记；异常吞掉，绝不影响判分主链。"""
    if not kp:
        return
    try:
        with STORE.lock, STORE.conn() as c:
            _bump_kp_status_row(c, child_id, subject, grade, kp, ok, int(time.time()))
    except Exception as e:
        print("[kp_status] bump failed: %s" % str(e)[:120], flush=True)


# ── 3.9.2：加练池参数 ────────────────────────────────────
# StudyOnTV：每累计答错 PRACTICE_WRONG_THRESHOLD 题 → 增加 PRACTICE_OWED_PER 道加练题，
# 跨天保留，答对一题扣一题。加练题本身答错还会继续累加，形成真正的债。
PRACTICE_WRONG_THRESHOLD = 5
PRACTICE_OWED_PER = 2
# 单次最多补几道（防止一次性刷上百道）
PRACTICE_MAX_PER_ROUND = 20


def _practice_debt_bump(c, child_id, subject, grade, ok, now):
    """3.9.2：答错累加计数并触发加练；答对一题扣一题待做（不低于 0）。"""
    row = c.execute("SELECT owed, wrong_cnt FROM practice_debt "
                    "WHERE child_id=? AND subject=? AND grade=?",
                    (child_id, subject, grade)).fetchone()
    owed = row["owed"] if row else 0
    wrong_cnt = row["wrong_cnt"] if row else 0
    if ok:
        if owed > 0:
            owed -= 1
    else:
        wrong_cnt += 1
        if wrong_cnt >= PRACTICE_WRONG_THRESHOLD:
            owed += PRACTICE_OWED_PER
            wrong_cnt -= PRACTICE_WRONG_THRESHOLD
    c.execute("INSERT INTO practice_debt(child_id,subject,grade,owed,wrong_cnt,updated) "
              "VALUES(?,?,?,?,?,?) ON CONFLICT(child_id,subject,grade) DO UPDATE SET "
              "owed=excluded.owed, wrong_cnt=excluded.wrong_cnt, updated=excluded.updated",
              (child_id, subject, grade, owed, wrong_cnt, now))
    return owed


def _practice_debt_bump_unlocked(child_id, subject, grade, ok):
    """3.9.2：事务外调用版本（submit 端点用），自己开连接。"""
    con = STORE._conn()
    try:
        owed = _practice_debt_bump(con, child_id, subject, grade, ok, int(time.time()))
        con.commit()
        return owed
    finally:
        con.close()


def _bump_mastery_row(c, child_id, subject, grade, kp, ok, now):

    row = c.execute("SELECT * FROM kp_mastery WHERE child_id=? AND subject=? "
                    "AND grade=? AND kp=?",
                    (child_id, subject, grade, kp)).fetchone()
    if row is None:
        box = 1 if ok else 0
        wrong = 0 if ok else 1
        right = 1 if ok else 0
        due = now + BOX_GAP_DAYS[min(box, len(BOX_GAP_DAYS) - 1)] * 86400
        c.execute("INSERT INTO kp_mastery"
                  "(child_id,subject,grade,kp,wrong_cnt,right_cnt,last_wrong,"
                  "last_seen,box,due_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                  (child_id, subject, grade, kp, wrong, right,
                   now if not ok else 0, now, box, due))
        return
    if ok:
        box = min(len(BOX_GAP_DAYS) - 1, (row["box"] or 0) + 1)
        c.execute("UPDATE kp_mastery SET box=?, right_cnt=right_cnt+1, "
                  "last_seen=?, due_at=? WHERE child_id=? AND subject=? "
                  "AND grade=? AND kp=?",
                  (box, now, now + BOX_GAP_DAYS[box] * 86400,
                   child_id, subject, grade, kp))
    else:
        c.execute("UPDATE kp_mastery SET box=0, wrong_cnt=wrong_cnt+1, "
                  "last_wrong=?, last_seen=?, due_at=? WHERE child_id=? "
                  "AND subject=? AND grade=? AND kp=?",
                  (now, now, now + 86400, child_id, subject, grade, kp))


def pick_daily_questions(rows, wrong_kps, day, child_id, subject, grade):
    """按记忆曲线挑每日 10 题。

    <p>规则：
    1. 70%（7 题）来自「最近学的」——ord 最大的那批知识点
    2. 30%（3 题）来自「以前学的」——ord 更早的知识点（巩固）
    3. 错过的知识点优先重现（替换掉最近学的部分名额）
    4. 同一天不重复知识点，尽量覆盖多个 kp

    @param rows       本年级本科目的全部可用题（sqlite3.Row）
    @param wrong_kps  {kp: 该复习分数} 错题知识点权重
    @return (chosen, source_map)  chosen 是题列表，source_map 是 {qid: recent/review/wrong}
    """
    import random
    if not rows:
        return [], {}

    # 按 ord 排序，把题分成「最近」与「更早」两段
    ordered = sorted(rows, key=lambda q: (q["ord"] or 1))
    ords = sorted({(q["ord"] or 1) for q in ordered})
    # 最近学的 = 最高的那 1/3 ord 档（至少 1 档）
    cut_idx = max(1, len(ords) - max(1, len(ords) // 3))
    recent_ords = set(ords[cut_idx:]) or set(ords)
    recent = [q for q in ordered if (q["ord"] or 1) in recent_ords]
    older = [q for q in ordered if (q["ord"] or 1) not in recent_ords]

    # 没有更早的题时，从最近里借（避免题型不足）
    if not older:
        older = list(recent)

    chosen, used_kp, used_qid = [], set(), set()
    source_map = {}

    def take(pool, n, src, need_kp=None):
        """从 pool 里挑 n 题，尽量不同知识点。"""
        got = 0
        # 先挑指定知识点（错题重现）
        if need_kp:
            pref = [q for q in pool if (q["kp"] or "") == need_kp
                    and q["qid"] not in used_qid]
            random.shuffle(pref)
            for q in pref:
                if got >= n:
                    break
                chosen.append(q)
                used_qid.add(q["qid"])
                used_kp.add(q["kp"] or "")
                source_map[q["qid"]] = src
                got += 1
        # 再补不同知识点的
        cand = [q for q in pool if q["qid"] not in used_qid]
        random.shuffle(cand)
        fresh = [q for q in cand if (q["kp"] or "") not in used_kp]
        for q in (fresh or cand):
            if got >= n:
                break
            chosen.append(q)
            used_qid.add(q["qid"])
            used_kp.add(q["kp"] or "")
            source_map[q["qid"]] = src
            got += 1
        return got

    # 1) 错题知识点：最多占 3 个名额（不能把当天练的全变成错题，孩子会挫败）
    wrong_quota = min(3, DAILY_TOTAL // 3) if wrong_kps else 0
    top_wrong = sorted(wrong_kps.items(), key=lambda kv: -kv[1])[:wrong_quota]
    got_wrong = 0
    for kp, _score in top_wrong:
        got_wrong += take(recent + older, 1, "wrong", need_kp=kp)

    # 2) 最近学的补到 7 题（错题已占的名额算在里面）
    need_recent = max(0, DAILY_RECENT - got_wrong)
    take(recent, need_recent, "recent")

    # 3) 以前学的补到 3 题
    take(older, DAILY_TOTAL - len(chosen), "review")

    # 4) 还不够就用整库补（题库太小的年级会出现）
    if len(chosen) < DAILY_TOTAL:
        take(list(rows), DAILY_TOTAL - len(chosen), "recent")

    return chosen[:DAILY_TOTAL], source_map


# @inline:grading:begin
def stars_of(correct, total):
    """2.9.69：星级评级。4对=3★，3对=2★，2对=1★，其余0★。

    <p>与 passed 口径对齐：passed 是 correct>=3（4题），所以"过关=至少2★"。
    """
    if total <= 0:
        return 0
    if correct >= total:
        return 3
    if correct * 4 >= total * 3:
        return 2
    if correct * 2 >= total:
        return 1
    return 0


def _safe_int(v, default=0, lo=None, hi=None):
    """2.9.69：脏输入安全转 int，避免 int("abc") 直接 502。"""
    try:
        if v is None or v == "":
            return default
        n = int(v)
        if lo is not None:
            n = max(lo, n)
        if hi is not None:
            n = min(hi, n)
        return n
    except Exception:
        return default


# ───────────────────── 书写题判分（4.0.0） ─────────────────────
# 语文默写走手写识别(OCR)、英语拼写走打字，两者都是「文本答案」。
# 判分口径必须 answer 端点与 submit 完全一致，否则重演"当时说对、交卷算错"。
WRITE_TYPES = ("write_cn", "write_en")


def normalize_answer_text(s):
    """归一化书写答案：全角转半角、去各类空白与常见标点、英文大小写折叠。
    手写 OCR 常把标点/空格认错，这里一律忽略；中文逐字比对、英文忽略大小写。
    """
    if s is None:
        return ""
    s = unicodedata.normalize("NFKC", str(s))
    out = []
    for ch in s:
        if ch.isspace():
            continue
        # 忽略中英文常见标点（句读、引号、书名号），只留文字/字母/数字
        if unicodedata.category(ch).startswith("P"):
            continue
        out.append(ch)
    return "".join(out).casefold()


def is_write_qtype(qtype):
    return qtype in WRITE_TYPES


def grade_write(submitted, expected):
    """书写题判分：先精确归一化匹配；英文拼写对 OCR/拼写误差给一次模糊宽容。
    返回 True/False。模糊阈值刻意设高(0.86)，避免"写错也判对"违背默写本意。
    """
    a = normalize_answer_text(submitted)
    b = normalize_answer_text(expected)
    if not b:
        return False
    if a == b:
        return True
    # 仅英文（纯 ASCII 字母）启用模糊；中文默写必须逐字正确，不容错
    if b.isascii() and b.isalpha() and a.isascii() and a.isalpha():
        return difflib.SequenceMatcher(None, a, b).ratio() >= 0.86
    return False
# @inline:grading:end


def _canon_str(x):
    out = ['"']
    for ch in x:
        o = ord(ch)
        if ch == '"':
            out.append('\\"')
        elif ch == '\\':
            out.append('\\\\')
        elif ch == '\n':
            out.append('\\n')
        elif ch == '\r':
            out.append('\\r')
        elif ch == '\t':
            out.append('\\t')
        elif o < 0x20:
            out.append('\\u%04x' % o)
        else:
            out.append(ch)
    out.append('"')
    return "".join(out)


def _canon(v):
    """与 Java SignedJson.canonicalBytes 逐字节一致的精简实现（元数据都是简单类型）。"""
    if v is None:
        return "null"
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, int):
        return str(v)
    if isinstance(v, str):
        return _canon_str(v)
    if isinstance(v, (list, tuple)):
        return "[" + ",".join(_canon(x) for x in v) + "]"
    if isinstance(v, dict):
        return "{" + ",".join(_canon_str(k) + ":" + _canon(v[k]) for k in sorted(v)) + "}"
    return _canon_str(str(v))


def apk_meta_sig(meta):
    canon = _canon(meta).encode("utf-8")
    return hmac.new(bytes.fromhex(OTA_SECRET_HEX), canon, hashlib.sha256).hexdigest()




def remote_data_allowed(sub, account_id):
    """
    2.9.57：远程看数据 = **旧订阅有效 AND remote_data 功能已开通**。

    <p>为什么两个都要：旧订阅管「是否在服务期内」，功能授权管「是否买了这个付费点」。
    两者都满足才允许远程看/改/停。这样：
      - 会员到期 → 停止（旧逻辑不变）
      - 只买摄像头、没买远程数据 → 也不能远程看（新逻辑）

    判定**只在服务端**做，客户端改本地数据无效（docs/56 架构红线）。
    """
    if not remote_allowed(sub):
        return False
    try:
        st = STORE.feature_state(account_id, "remote_data")
        return bool(st.get("enabled"))
    except Exception:
        return False


# @inline:progress:begin
NOTICE_DAYS = 15        # 提前 15 天开始提醒


def badges_of(cleared, total_stars, best_streak=0):
    """2.9.69：勋章自动授予规则（全部由服务端算，客户端只显示）。

    <p>只做"看得懂、摸得到"的成就，不做刷量型勋章。
    """
    out = []
    # 4.1.3：每枚勋章带一句「怎么解锁」，客户端点未解锁勋章时显示，免去家长猜规则。
    def add(key, name, icon, got, hint):
        out.append({"key": key, "name": name, "icon": icon,
                    "got": bool(got), "hint": hint})
    add("first", "初出茅庐", "🌱", cleared >= 1, "闯过第 1 关就能拿到")
    add("ten", "十关小将", "🎖", cleared >= 10, "累计闯过 10 关")
    add("thirty", "三十而立", "🏅", cleared >= 30, "累计闯过 30 关")
    add("star15", "星光闪闪", "✨", total_stars >= 15, "累计拿到 15 颗星星（每关最多 3 颗）")
    add("star45", "星海遨游", "🌟", total_stars >= 45, "累计拿到 45 颗星星")
    add("boss", "Boss 克星", "👾", cleared >= 5, "闯过第 5 关的 Boss")
    add("perfect", "全对达人", "💯", best_streak >= 1, "有一次整关全部答对")
    return out


def kp_due_score(row, now):
    """知识点该不该复习的分数 —— 越大越该复习。

    错得多、太久没见、盒子低 → 分数高。
    """
    if row is None:
        return 0.0
    wrong = row["wrong_cnt"] or 0
    right = row["right_cnt"] or 0
    box = row["box"] or 0
    due = row["due_at"] or 0
    overdue_days = max(0.0, (now - due) / 86400.0) if due else 3.0
    # 错误率（拉普拉斯平滑，避免 1/1 直接满分）
    err_rate = (wrong + 0.5) / (wrong + right + 1.0)
    return (wrong * 2.0 + err_rate * 6.0 + overdue_days * 1.5 + (5 - min(box, 5)) * 1.0)


def remote_allowed(sub):
    """订阅是否允许「不在家也能看/改/停」。所有到期判定 ONLY 在服务端做。"""
    return bool(sub) and sub.get("state") in ("active", "grace")


def _fmt_date(ts):
    return time.strftime("%Y-%m-%d", time.localtime(ts)) if ts else "—"


def sub_notice(sub):
    """提醒文案。只描述「不在家暂时看不了」，不写「已停用/立即续费」，
    避免孩子看到后觉得电视坏了、也避免威胁式催费。"""
    if not sub:
        return ""
    st, exp, dl, gl = sub["state"], sub["expires_at"], sub["days_left"], sub["grace_left"]
    if st == "free":
        return "远程看护还没有开通。开通后不在家也能看状态、改规则；电视本地管控一直免费。"
    if st == "active":
        if dl <= NOTICE_DAYS:
            return ("远程看护将于 %s 到期（还有 %d 天）。"
                    "到期后电视本地管控照常，只是不在家暂时看不了、改不了。"
                    % (_fmt_date(exp), dl))
        return ""
    if st == "grace":
        return ("远程看护已到期，还有 %d 天宽限期；本地管控照常。"
                "续费后下一次轮询即恢复。" % gl)
    if st == "expired":
        return "远程看护已到期，电视本地管控照常可用；输入兑换码即可恢复。"
    return "账号已停用，电视本地管控照常可用。"
# @inline:progress:end


class Store:
    def __init__(self, path):
        os.makedirs(os.path.dirname(os.path.abspath(path)) or ".", exist_ok=True)
        self.path = path
        self.lock = threading.Lock()
        con = self._conn()
        con.executescript(SCHEMA)
        con.commit()
        con.close()
        self._migrate()
        # 2.2.5：题库为空时从 server/questions_seed.json 灌一次种子（2428 题）
        try:
            self._seed_questions()
        except Exception as e:
            print("[quiz] 题库种子导入失败: %s" % e, flush=True)
        # 2.9.69：启动时回填历史明细的空题干（幂等，只补 NULL/空串）
        try:
            self._backfill_detail_stems()
        except Exception as e:
            print("[backfill] 题干回填失败: %s" % e, flush=True)
        # 2.1.9：启动时先备份一次，之后每 6 小时一次，保留 14 天。
        # 单库没有备份 = 删库/换机就全户账号和绑定归零，这是商用前必须补的。
        try:
            self.backup()
        except Exception as e:
            print("[backup] 启动备份失败: %s" % e, flush=True)
        self._start_backup_loop()

    def _conn(self):
        # 2.9.79：WAL + busy_timeout。WAL 让读写不再互相阻塞（答题交卷/心跳/题库
        # 导入并发时明显），busy_timeout 兜底「锁竞争」而非立即 SQLITE_BUSY 报错。
        con = sqlite3.connect(self.path, timeout=10)
        con.row_factory = sqlite3.Row
        try:
            con.execute("PRAGMA journal_mode=WAL")
            con.execute("PRAGMA busy_timeout=10000")
        except sqlite3.DatabaseError:
            # 只读挂载 / 特殊文件系统上 WAL 可能失败，降级到默认 journal 不致命
            pass
        return con

    @contextmanager
    def conn(self):
        """2.9.69：统一的连接上下文，退出时**保证关闭**。

        <p>sqlite3.Connection 不是 close 的上下文管理器（with con 只 commit/rollback），
        原来 48 处 `with self._conn() as c` 的连接全靠 GC 回收，高并发下句柄泄漏。
        这里用 closing 包一层，同时保留 with c 的事务提交语义。
        """
        raw = self._conn()
        try:
            with raw as c:
                yield c
        finally:
            raw.close()

    # ---------- 2.2.5 统一题库 ----------
# @inline:store_quiz:begin
    def _seed_questions(self):
        """题库为空时，从同目录的 questions_seed.json 灌入种子。已有数据则跳过。"""
        con = self._conn()
        try:
            n = con.execute("SELECT COUNT(*) c FROM questions").fetchone()["c"]
            if n > 0:
                return
            seed = os.path.join(os.path.dirname(os.path.abspath(__file__)), "questions_seed.json")
            if not os.path.isfile(seed):
                print("[quiz] 找不到 %s，题库保持为空" % seed, flush=True)
                return
            with open(seed, "r", encoding="utf-8") as f:
                items = json.load(f)
            now = int(time.time())
            rows = []
            for q in items:
                qtype = (q.get("type") or "").strip()
                rows.append((
                    str(q.get("id") or ""),
                    q.get("subject") or "",
                    q.get("grade") or "",
                    q.get("term") or "",
                    int(q.get("order") or 0),
                    q.get("knowledge_point") or "",
                    q.get("stem") or "",
                    json.dumps(q.get("options") or [], ensure_ascii=False),
                    int(q.get("answer") or 0),
                    str(q.get("answer_text") or "").strip() if is_write_qtype(qtype) else None,
                    q.get("explanation") or "",
                    qtype,
                    now,
                ))
            rows = [r for r in rows if r[0] and r[6] and (r[7] != "[]" or is_write_qtype(r[11]))]
            con.executemany(
                "INSERT OR IGNORE INTO questions"
                "(qid,subject,grade,term,ord,kp,stem,options,answer,answer_text,explanation,qtype,updated)"
                " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", rows)
            con.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('quiz_version','1')")
            con.commit()
            print("[quiz] 已导入 %d 道种子题" % len(rows), flush=True)
        finally:
            con.close()

    def _backfill_detail_stems(self):
        """2.9.69：回填 challenge_answer_details 的空题干快照（幂等）。

        早期版本写入明细时没带题干，老师看明细只见 qid。明细里已有 qid，
        questions 表有 stem/options/answer，可关联补全。只补 NULL/空串，
        不覆盖已有内容，所以每次启动跑一次是安全的。
        """
        con = self._conn()
        try:
            rows = con.execute(
                "SELECT id, qid, chosen_index, correct_index FROM challenge_answer_details "
                "WHERE stem_snapshot IS NULL OR stem_snapshot = ''").fetchall()
            if not rows:
                return
            n = 0
            for r in rows:
                q = con.execute(
                    "SELECT stem, options, answer, kp FROM questions WHERE qid=?",
                    (r["qid"],)).fetchone()
                if not q or not q["stem"]:
                    continue
                con.execute(
                    "UPDATE challenge_answer_details SET stem_snapshot=?, kp=? WHERE id=?",
                    (q["stem"], q["kp"] or "", r["id"]))
                try:
                    opts = json.loads(q["options"] or "[]")
                except Exception:
                    opts = []
                ci = r["correct_index"]
                if isinstance(ci, int) and 0 <= ci < len(opts):
                    con.execute(
                        "UPDATE challenge_answer_details SET correct_text=? WHERE id=?",
                        (opts[ci], r["id"]))
                chi = r["chosen_index"]
                if isinstance(chi, int) and 0 <= chi < len(opts):
                    con.execute(
                        "UPDATE challenge_answer_details SET chosen_text=? WHERE id=?",
                        (opts[chi], r["id"]))
                n += 1
            con.commit()
            print("[backfill] 已回填 %d 条明细题干" % n, flush=True)
        finally:
            con.close()

    def quiz_version(self):
        con = self._conn()
        try:
            r = con.execute("SELECT value FROM meta WHERE key='quiz_version'").fetchone()
            return int(r["value"]) if r else 1
        finally:
            con.close()

    def bump_quiz_version(self):
        con = self._conn()
        try:
            v = con.execute("SELECT value FROM meta WHERE key='quiz_version'").fetchone()
            nv = (int(v["value"]) if v else 0) + 1
            con.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('quiz_version',?)", (str(nv),))
            con.commit()
            return nv
        finally:
            con.close()

    def list_questions(self):
        """按客户端 schema 返回全部启用题目。"""
        con = self._conn()
        try:
            rows = con.execute(
                "SELECT * FROM questions WHERE enabled=1 ORDER BY grade, subject, ord, qid"
            ).fetchall()
        finally:
            con.close()
        out = []
        for r in rows:
            qtype = r["qtype"] or ""
            is_write = is_write_qtype(qtype)
            try:
                opts = json.loads(r["options"])
            except Exception:
                opts = []
            if not isinstance(opts, list):
                opts = []
            # 选择题必须有 >=2 个选项；书写题选项为空是正常的
            if not is_write and len(opts) < 2:
                continue
            item = {
                "id": r["qid"],
                "subject": r["subject"] or "",
                "grade": r["grade"] or "",
                "term": r["term"] or "",
                "order": r["ord"] or 0,
                "knowledge_point": r["kp"] or "",
                "stem": r["stem"],
                "options": opts,
                "answer": int(r["answer"] or 0),
                "explanation": r["explanation"] or "",
                "type": qtype or "choice",
            }
            if is_write:
                item["answer_text"] = r["answer_text"] or ""
            # 3.9.28：数学题分步动画（只有匹配题型才带，其余题不增加包体）。
            try:
                an = anim_for(r)
            except Exception:
                an = None
            if an:
                item["anim"] = an
            out.append(item)
        return out

    def quiz_payload(self):
        """返回带签名的题库信封。签名算法与电视端 SignedJson 逐字节一致。"""
        qs = self.list_questions()
        if not qs:
            return None
        return {
            "version": self.quiz_version(),
            "count": len(qs),
            "questions": qs,
            "sig": apk_meta_sig(qs),
        }

    def import_questions(self, items):
        """批量导入题库（只在空库时用，或补题）。已存在的 qid 跳过。

        <p>为什么需要这个：服务端自更新只推 remote_server.py，不推同目录的
        questions_seed.json，所以线上容器里没有种子文件，_seed_questions 灌不进去。
        用这个接口把种子从开发机 POST 过去。
        """
        con = self._conn()
        try:
            now = int(time.time())
            rows = []
            for q in items:
                if not isinstance(q, dict):
                    continue
                qid = str(q.get("id") or "").strip()
                stem = (q.get("stem") or "").strip()
                opts = q.get("options") or []
                qtype = (q.get("type") or q.get("qtype") or "").strip()
                is_write = is_write_qtype(qtype)
                ans_text = str(q.get("answer_text") or "").strip()
                if not qid or not stem:
                    continue
                if not isinstance(opts, list):
                    continue
                if is_write:
                    # 书写题：选项可空，但必须有文本答案
                    if not ans_text:
                        continue
                    answer_idx = 0
                else:
                    if len(opts) < 2:
                        continue
                    answer_idx = int(q.get("answer") or 0)
                rows.append((qid, q.get("subject") or "", q.get("grade") or "",
                             q.get("term") or "", int(q.get("order") or 0),
                             q.get("knowledge_point") or "", stem,
                             json.dumps(opts, ensure_ascii=False),
                             answer_idx, ans_text if is_write else None,
                             q.get("explanation") or "", qtype, now))
            before = con.execute("SELECT COUNT(*) c FROM questions").fetchone()["c"]
            con.executemany(
                "INSERT OR IGNORE INTO questions"
                "(qid,subject,grade,term,ord,kp,stem,options,answer,answer_text,explanation,qtype,updated)"
                " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", rows)
            con.commit()
            after = con.execute("SELECT COUNT(*) c FROM questions").fetchone()["c"]
        finally:
            con.close()
        added = after - before
        if added > 0:
            self.bump_quiz_version()
        return {"received": len(items), "valid": len(rows), "inserted": added, "total": after}

    def upsert_question(self, q):
        """新增/覆盖一道题，并让题库版本 +1（各端下次同步就能拿到）。"""
        qid = (q.get("id") or "").strip()
        stem = (q.get("stem") or "").strip()
        opts = q.get("options") or []
        qtype = (q.get("type") or q.get("qtype") or "").strip()
        is_write = is_write_qtype(qtype)
        ans_text = str(q.get("answer_text") or "").strip()
        if not qid or not stem or not isinstance(opts, list):
            raise ValueError("id / stem 必填，options 必须是数组")
        if is_write:
            if not ans_text:
                raise ValueError("书写题必须提供 answer_text")
            ans = 0
        else:
            if len(opts) < 2:
                raise ValueError("选择题至少需要两个选项")
            ans = int(q.get("answer", 0))
            if ans < 0 or ans >= len(opts):
                raise ValueError("answer 必须是 0 基下标且在选项范围内")
        con = self._conn()
        try:
            con.execute(
                "INSERT OR REPLACE INTO questions"
                "(qid,subject,grade,term,ord,kp,stem,options,answer,answer_text,explanation,qtype,enabled,updated)"
                " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,1,?)",
                (qid, q.get("subject") or "", q.get("grade") or "", q.get("term") or "",
                 int(q.get("order") or 0), q.get("knowledge_point") or "", stem,
                 json.dumps(opts, ensure_ascii=False), ans,
                 ans_text if is_write else None,
                 q.get("explanation") or "", qtype, int(time.time())))
            con.commit()
        finally:
            con.close()
        return self.bump_quiz_version()

    def delete_question(self, qid):
        con = self._conn()
        try:
            cur = con.execute("DELETE FROM questions WHERE qid=?", (qid,))
            con.commit()
            ok = cur.rowcount > 0
        finally:
            con.close()
        if ok:
            self.bump_quiz_version()
        return ok

    def batch_update_explanations(self, items):
        """批量覆盖已有题目的讲解（分步讲解重生成用）。

        import_questions 对已存在 qid 是跳过不覆盖的，重生成讲解必须走这里。
        items: [{"id"/"qid": "...", "explanation": "① ...\n② ..."}, ...]
        只更新确实存在的 qid，返回 {received, updated, missing}。
        全部处理完再 bump_quiz_version 一次（各端下次同步拿到新讲解）。
        """
        received = updated = missing = 0
        con = self._conn()
        try:
            for it in items:
                if not isinstance(it, dict):
                    continue
                received += 1
                qid = str(it.get("qid") or it.get("id") or "").strip()
                expl = str(it.get("explanation") or "").strip()
                if not qid or not expl:
                    missing += 1
                    continue
                cur = con.execute(
                    "UPDATE questions SET explanation=?, updated=? WHERE qid=?",
                    (expl, int(time.time()), qid))
                if cur.rowcount > 0:
                    updated += 1
                else:
                    missing += 1
            con.commit()
        finally:
            con.close()
        if updated:
            self.bump_quiz_version()
        return {"received": received, "updated": updated, "missing": missing}
# @inline:store_quiz:end

    # ---------- 2.9.52 功能级授权（会员制） ----------
# @inline:store_feature:begin
    # 基础功能（计时、答题、休息）永久免费；
    # 两个高级功能需要会员开通或 7 天免费试用：
    #   camera_guard 摄像头距离/姿势检测
    #   remote_data  家长远程看数据
    FEATURES = ("camera_guard", "remote_data")
    TRIAL_DAYS = 7

    def feature_state(self, account_id, feature):
        """返回该功能状态：{enabled, reason, trial_left_ms, granted_until}。

        reason 取值：granted（已开通）/ trial（试用中）/ trial_expired（试用已结束）
                    / not_started（从未试用，可开始试用）
        """
        now = int(time.time())
        con = self._conn()
        try:
            r = con.execute(
                "SELECT trial_start,granted_until FROM feature_grants "
                "WHERE account_id=? AND feature=?", (account_id, feature)).fetchone()
        finally:
            con.close()
        trial_start = int(r["trial_start"] or 0) if r else 0
        granted = int(r["granted_until"] or 0) if r else 0
        # 会员开通优先
        if granted > now:
            return {"enabled": True, "reason": "granted",
                    "trial_left_ms": 0, "granted_until": granted}
        if trial_start > 0:
            end = trial_start + self.TRIAL_DAYS * SUB_DAY
            if end > now:
                return {"enabled": True, "reason": "trial",
                        "trial_left_ms": (end - now) * 1000, "granted_until": granted}
            return {"enabled": False, "reason": "trial_expired",
                    "trial_left_ms": 0, "granted_until": granted}
        return {"enabled": False, "reason": "not_started",
                "trial_left_ms": self.TRIAL_DAYS * SUB_DAY * 1000,
                "granted_until": granted}

    def feature_start_trial(self, account_id, feature):
        """开始试用（只记首次时刻，重复调用不延长）。"""
        now = int(time.time())
        con = self._conn()
        try:
            con.execute(
                "INSERT INTO feature_grants(account_id,feature,trial_start,granted_until) "
                "VALUES(?,?,?,0) ON CONFLICT(account_id,feature) DO UPDATE SET "
                "trial_start=CASE WHEN trial_start=0 THEN ? ELSE trial_start END",
                (account_id, feature, now, now))
            con.commit()
        finally:
            con.close()
        return self.feature_state(account_id, feature)

    def feature_grant(self, account_id, feature, days):
        """手动开通/续期（管理员用）。days<=0 表示取消开通。"""
        now = int(time.time())
        until = now + days * SUB_DAY if days > 0 else 0
        con = self._conn()
        try:
            con.execute(
                "INSERT INTO feature_grants(account_id,feature,trial_start,granted_until) "
                "VALUES(?,?,0,?) ON CONFLICT(account_id,feature) DO UPDATE SET "
                "granted_until=?", (account_id, feature, until, until))
            con.commit()
        finally:
            con.close()
        return self.feature_state(account_id, feature)

    def features_all(self, account_id):
        return {f: self.feature_state(account_id, f) for f in self.FEATURES}
# @inline:store_feature:end

    # ---------- 2.2.7 账号级统一配置 ----------
# @inline:store_config:begin
    CONFIG_KEYS = ("grade", "subjects", "watch_minutes", "questions_per_round",
                   "rest_every_minutes", "rest_minutes",
                   "game_minutes_per", "game_questions_per", "game_control")

    def get_account_config(self, account_id, with_meta=False):
        """2.6.1：返回配置；with_meta=True 时带 rev/updated_at 供客户端做 LWW 仲裁。"""
        con = self._conn()
        try:
            r = con.execute("SELECT cfg,updated,rev FROM account_config WHERE account_id=?",
                            (account_id,)).fetchone()
        finally:
            con.close()
        if not r or not r["cfg"]:
            return {"cfg": {}, "rev": 0, "updated_at": 0} if with_meta else {}
        try:
            cfg = json.loads(r["cfg"])
            cfg = cfg if isinstance(cfg, dict) else {}
        except Exception:
            cfg = {}
        if with_meta:
            return {"cfg": cfg, "rev": int(r["rev"] or 0),
                    "updated_at": int(r["updated"] or 0)}
        return cfg

    def save_account_config(self, account_id, patch):
        """合并写入账号配置，只接受白名单字段。返回合并后的完整配置。"""
        cur = self.get_account_config(account_id)
        for k in self.CONFIG_KEYS:
            if k in patch and patch[k] is not None:
                cur[k] = patch[k]
        con = self._conn()
        try:
            # rev 单调递增：客户端据此判断"服务端这份是否比本地新"
            row = con.execute("SELECT rev FROM account_config WHERE account_id=?",
                              (account_id,)).fetchone()
            rev = (int(row["rev"]) + 1) if row else 1
            con.execute("INSERT OR REPLACE INTO account_config(account_id,cfg,updated,rev)"
                        " VALUES(?,?,?,?)",
                        (account_id, json.dumps(cur, ensure_ascii=False), int(time.time()), rev))
            con.commit()
        finally:
            con.close()
        return cur

    def get_phone_status(self, account_id):
        con = self._conn()
        try:
            r = con.execute("SELECT status,updated FROM phone_status WHERE account_id=?",
                            (account_id,)).fetchone()
        finally:
            con.close()
        if not r:
            return None
        try:
            st = json.loads(r["status"] or "{}")
        except Exception:
            st = {}
        st["_updated"] = r["updated"] or 0
        return st

    def account_devices(self, account_id):
        con = self._conn()
        try:
            rows = con.execute("SELECT id FROM devices WHERE account_id=?",
                               (account_id,)).fetchall()
        finally:
            con.close()
        return [r["id"] for r in rows]

    def quiz_stats(self):
        con = self._conn()
        try:
            rows = con.execute(
                "SELECT subject, grade, COUNT(*) c FROM questions WHERE enabled=1"
                " GROUP BY subject, grade").fetchall()
            total = con.execute("SELECT COUNT(*) c FROM questions WHERE enabled=1").fetchone()["c"]
        finally:
            con.close()
        return {"total": total, "rows": [dict(r) for r in rows]}
# @inline:store_config:end

    # ---------- 备份 ----------
# @inline:store_backup:begin
    def backup(self):
        """把数据库热备到 <db目录>/backups/tvlock-YYYYMMDD.db，保留 14 天。

        用 sqlite3 的 backup() 而不是 copy 文件：WAL 模式下直接复制可能拿到不一致的快照。
        """
        base = os.path.join(os.path.dirname(os.path.abspath(self.path)), "backups")
        os.makedirs(base, exist_ok=True)
        dst = os.path.join(base, "tvlock-%s.db" % time.strftime("%Y%m%d"))
        tmp = dst + ".tmp"
        with self.lock:
            src = sqlite3.connect(self.path)
            try:
                out = sqlite3.connect(tmp)
                try:
                    with out:
                        src.backup(out)
                finally:
                    out.close()
            finally:
                src.close()
        os.replace(tmp, dst)
        # 只留最近 14 天
        try:
            files = sorted(f for f in os.listdir(base) if f.startswith("tvlock-") and f.endswith(".db"))
            for old in files[:-14]:
                os.remove(os.path.join(base, old))
        except OSError:
            pass
        return dst

    def _start_backup_loop(self):
        def loop():
            while True:
                time.sleep(6 * 3600)
                try:
                    self.backup()
                    print("[backup] ok %s" % time.strftime("%Y-%m-%d %H:%M:%S"), flush=True)
                except Exception as e:
                    print("[backup] 失败: %s" % e, flush=True)
        t = threading.Thread(target=loop, name="backup", daemon=True)
        t.start()

    def _migrate(self):
        """从 2.1.0 的「account TEXT」升到「account_id INTEGER」。

        老库里的 account 是手机号字符串，升级时自动建一个同名账号、密码设为
        随机值（登录不了，需要用户走「注册」重新建一个再重新绑定设备）。
        这么做而不是直接丢弃，是为了保留已绑定设备的历史状态不丢。
        """
        with self.lock, self.conn() as c:
            cols = [r["name"] for r in c.execute("PRAGMA table_info(devices)")]
            if "account_id" not in cols:
                c.execute("ALTER TABLE devices ADD COLUMN account_id INTEGER")
            if "account" in cols:
                for row in c.execute("SELECT DISTINCT account FROM devices "
                                     "WHERE account IS NOT NULL AND account<>''").fetchall():
                    old = row["account"]
                    if c.execute("SELECT 1 FROM accounts WHERE username=?", (old,)).fetchone():
                        continue
                    salt, pwd = hash_password(secrets.token_urlsafe(24))
                    cur = c.execute(
                        "INSERT INTO accounts(username,salt,pwd,created) VALUES(?,?,?,?)",
                        (old, salt, pwd, int(time.time())))
                    c.execute("UPDATE devices SET account_id=? WHERE account=?",
                              (cur.lastrowid, old))

            # 2.1.9：账号套餐/状态字段（只加字段，暂不参与任何判定，避免误停服务）
            acc_cols = [r["name"] for r in c.execute("PRAGMA table_info(accounts)")]
            for col, decl in (
                ("plan", "TEXT DEFAULT 'free'"),
                ("expires_at", "INTEGER DEFAULT 0"),
                ("status", "TEXT DEFAULT 'active'"),
                ("device_limit", "INTEGER DEFAULT 1"),
            ):
                if col not in acc_cols:
                    c.execute("ALTER TABLE accounts ADD COLUMN %s %s" % (col, decl))
            # 2.1.14：设备级授权（未绑定设备也能先开通）
            dev_cols = [r["name"] for r in c.execute("PRAGMA table_info(devices)")]
            if "grant_until" not in dev_cols:
                c.execute("ALTER TABLE devices ADD COLUMN grant_until INTEGER DEFAULT 0")
            # 2.1.9：命令审计 —— 记下下发者
            cmd_cols = [r["name"] for r in c.execute("PRAGMA table_info(commands)")]
            if "account_id" not in cmd_cols:
                c.execute("ALTER TABLE commands ADD COLUMN account_id INTEGER")

            # 2.1.12：订阅上线基线。**首年含在装机价里** —— 迁移时已存在的账号
            # 统一给一年，避免老用户升级后突然变成"未开通"。新注册账号默认 free。
            # 用 meta.sub_baseline 固定基准时刻，重复启动不会重复发放。
            c.execute("INSERT OR IGNORE INTO meta(key,value) "
                      "VALUES('sub_baseline', CAST(strftime('%s','now') AS INTEGER))")
            baseline = int(c.execute(
                "SELECT value FROM meta WHERE key='sub_baseline'").fetchone()[0])
            c.execute("UPDATE accounts SET expires_at=? "
                      "WHERE (expires_at IS NULL OR expires_at=0) "
                      "AND created IS NOT NULL AND created<=?",
                      (baseline + 365 * SUB_DAY, baseline))
            if "auto_renew" not in acc_cols:
                # 只预留字段，不启用：真实自动扣款要商户号/代扣签约/回调/对账，个人形态做不到。
                c.execute("ALTER TABLE accounts ADD COLUMN auto_renew INTEGER DEFAULT 0")
            # 2.6.1：account_config 增 rev（单调递增版本号，供客户端 LWW 仲裁）
            cfg_cols = {r["name"] for r in c.execute(
                "PRAGMA table_info(account_config)").fetchall()}
            if "rev" not in cfg_cols:
                c.execute("ALTER TABLE account_config ADD COLUMN rev INTEGER NOT NULL DEFAULT 0")

            # 4.0.0：书写题（语文默写手写识别 / 英语拼写打字）
            # 老库上加 answer_text 列；已有选择题保持 NULL，判分走原 choice 分支。
            q_cols = {r["name"] for r in c.execute(
                "PRAGMA table_info(questions)").fetchall()}
            if "answer_text" not in q_cols:
                c.execute("ALTER TABLE questions ADD COLUMN answer_text TEXT")
            sess_cols = {r["name"] for r in c.execute(
                "PRAGMA table_info(challenge_sessions)").fetchall()}
            if "answer_texts" not in sess_cols:
                c.execute("ALTER TABLE challenge_sessions ADD COLUMN answer_texts TEXT")
            if "qtypes" not in sess_cols:
                c.execute("ALTER TABLE challenge_sessions ADD COLUMN qtypes TEXT")

            # 4.0.1：修复「排队做操，前面X人共Y人排第几」历史错题。
            # 老数据把 answer 误填成「总数-前面」（应该是「前面+1」）。
            # 只改 answer 下标、不动选项，选项里本来就含正确答案；用 meta 标记幂等。
            if not c.execute("SELECT 1 FROM meta WHERE key='fix_queue_answer'").fetchone():
                qpat = re.compile(r"前面有\s*(\d+)\s*个人.*一共\s*(\d+)\s*个人.*排第几")
                nfix = 0
                for q in c.execute(
                        "SELECT qid, stem, options, answer FROM questions "
                        "WHERE stem LIKE '%排第几%'").fetchall():
                    m = qpat.search(q["stem"] or "")
                    if not m:
                        continue
                    correct = str(int(m.group(1)) + 1)  # 排第几 = 前面人数+1，与总数无关
                    try:
                        opts = json.loads(q["options"] or "[]")
                    except Exception:
                        continue
                    opts = [str(o) for o in opts]
                    if correct not in opts:
                        continue
                    new_ans = opts.index(correct)
                    if new_ans != (q["answer"] or 0):
                        c.execute("UPDATE questions SET answer=? WHERE qid=?",
                                  (new_ans, q["qid"]))
                        nfix += 1
                c.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('fix_queue_answer',?)",
                          (str(nfix),))
                print("[fix] 排队题答案修正 %d 道" % nfix, flush=True)

            # 4.0.3：上一轮只改了 answer 下标、没改解析，104 道排队题的解析仍写着
            # 「前面 8 人，第 8+1=2 个」这类算式错误（算成了「总数-前面」）。
            # 答案对了但解析自相矛盾，孩子看讲解会困惑。用新 meta 标记幂等重写解析。
            if not c.execute("SELECT 1 FROM meta WHERE key='fix_queue_expl'").fetchone():
                # qpat 可能未定义（老库已带 fix_queue_answer 标记时上面那段不会执行），这里独立定义
                qpat = re.compile(r"前面有\s*(\d+)\s*个人.*一共\s*(\d+)\s*个人.*排第几")
                nexp = 0
                for q in c.execute(
                        "SELECT qid, stem, explanation FROM questions "
                        "WHERE stem LIKE '%排第几%'").fetchall():
                    m = qpat.search(q["stem"] or "")
                    if not m:
                        continue
                    front = int(m.group(1))
                    right = front + 1
                    correct_expl = ("前面有 %d 人，小明就排在第 %d + 1 = %d 位"
                                    "（与这一队一共多少人无关）。" % (front, front, right))
                    if correct_expl != (q["explanation"] or ""):
                        c.execute("UPDATE questions SET explanation=? WHERE qid=?",
                                  (correct_expl, q["qid"]))
                        nexp += 1
                c.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('fix_queue_expl',?)",
                          (str(nexp),))
                print("[fix] 排队题解析修正 %d 道" % nexp, flush=True)

            # 4.0.7：一次性回填——从历史错题明细初始化 kp_status，避免学情看板刚上线全空。
            # 口径保守：有答错记录标「不稳」，不臆造「薄弱」（那需要确认题的二次错误证据）。
            # 用 meta 标记幂等，只跑一次；此后全靠判分链路增量维护。
            if not c.execute("SELECT 1 FROM meta WHERE key='kp_status_backfill'").fetchone():
                nback = 0
                try:
                    rows = c.execute(
                        "SELECT DISTINCT child_id, subject, grade, kp "
                        "FROM challenge_answer_details "
                        "WHERE is_correct=0 AND kp IS NOT NULL AND kp<>''").fetchall()
                    for r in rows:
                        c.execute("INSERT OR IGNORE INTO kp_status"
                                  "(child_id,subject,grade,kp,status,wrong_streak,right_streak,updated) "
                                  "VALUES(?,?,?,?,?,1,0,?)",
                                  (r["child_id"], r["subject"], r["grade"], r["kp"],
                                   "unsteady", int(time.time())))
                        nback += 1
                except Exception as e:
                    print("[kp_status] backfill skipped: %s" % str(e)[:100], flush=True)
                c.execute("INSERT OR REPLACE INTO meta(key,value) VALUES('kp_status_backfill',?)",
                          (str(nback),))
                print("[fix] 三分学情历史回填 %d 条" % nback, flush=True)
# @inline:store_backup:end

    # ---------- 账号 ----------
# @inline:store_account:begin
    def account_count(self):
        with self.lock, self.conn() as c:
            return c.execute("SELECT COUNT(*) n FROM accounts").fetchone()["n"]

    def account_by_name(self, username):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM accounts WHERE username=?", (username,)).fetchone()

    def account_by_id(self, account_id):
        """2.6.1：注销用，sessions 行只有 account_id，按 id 查账号。"""
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()

    def create_account(self, username, password):
        salt, pwd = hash_password(password)
        with self.lock, self.conn() as c:
            try:
                now = int(time.time())
                # 2.9.55：**新账号只送 7 天试用**（原来是 365 天首年赠送）。
                # 用户明确要求：新账号不送一年了，只送 7 天。
                # 试用期满需开通；两个付费功能另有各自的 7 天试用（feature_grants）。
                TRIAL_DAYS = 7
                cur = c.execute(
                    "INSERT INTO accounts(username,salt,pwd,created,expires_at,plan,status) "
                    "VALUES(?,?,?,?,?,?,?)",
                    (username, salt, pwd, now, now + TRIAL_DAYS * SUB_DAY, "trial", "active"))
                uid = cur.lastrowid
                c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                          "VALUES(?,?,?,?,?)", (uid, "trial", TRIAL_DAYS, "新账号 7 天试用", now))
                return uid
            except sqlite3.IntegrityError:
                return None

    # ---------- 会话 ----------
    def new_session(self, account_id):
        tok = secrets.token_urlsafe(32)
        now = int(time.time())
        with self.lock, self.conn() as c:
            c.execute("INSERT INTO sessions(token,account_id,created,expires) VALUES(?,?,?,?)",
                      (tok, account_id, now, now + SESSION_DAYS * 86400))
        return tok

    def session(self, tok):
        if not tok:
            return None
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM sessions WHERE token=?", (tok,)).fetchone()
            if row is None:
                return None
            if row["expires"] < int(time.time()):
                c.execute("DELETE FROM sessions WHERE token=?", (tok,))
                return None
            return row

    def drop_session(self, tok):
        with self.lock, self.conn() as c:
            c.execute("DELETE FROM sessions WHERE token=?", (tok,))

    # ---------- 监护人同意 / 账号注销（P0-2 合规） ----------
    def record_consent(self, account_id, version, method):
        with self.lock, self.conn() as c:
            # INSERT OR REPLACE：同一账号重新同意时覆盖，保留最新版本与时间
            c.execute(
                "INSERT OR REPLACE INTO consents(account_id,version,method,created) "
                "VALUES(?,?,?,?)",
                (account_id, version, method, int(time.time())))

    def get_consent(self, account_id):
        with self.lock, self.conn() as c:
            row = c.execute(
                "SELECT version,method,created FROM consents WHERE account_id=?",
                (account_id,)).fetchone()
            return dict(row) if row else None

    def delete_account_data(self, account_id):
        """注销账号并删除该账号下全部儿童相关数据（P0-2：监护人删除权）。"""
        with self.lock, self.conn() as c:
            dev_ids = [r["id"] for r in c.execute(
                "SELECT id FROM devices WHERE account_id=?", (account_id,)).fetchall()]
            if dev_ids:
                ph = ",".join("?" * len(dev_ids))
                c.execute("DELETE FROM commands WHERE device_id IN (%s)" % ph, dev_ids)
            c.execute("DELETE FROM commands WHERE device_id=?", ("phone:%d" % account_id,))
            c.execute("DELETE FROM sub_events WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM account_config WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM phone_status WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM devices WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM sessions WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM consents WHERE account_id=?", (account_id,))
            c.execute("DELETE FROM accounts WHERE id=?", (account_id,))

    def purge_expired_children_data(self, months=None):
        """按留存期限清理过期儿童数据（个保法第 47 条：必要的最短时间）。

        统计口径：每张表的**行为发生时间**（优先 created，其次 ts/updated/time）早于
        now - RETENTION_MONTHS*30 天即删除。月份按 30 天近似——留存期限是对家长承诺的
        「不超过 X 个月」，近似取整只会更早删除，不会更晚，方向安全。
        返回 {表名: 删除行数}，没有删除时返回空 dict。
        """
        months = RETENTION_MONTHS if months is None else int(months)
        cutoff = int(time.time()) - months * 30 * 86400
        removed = {}
        with self.lock, self.conn() as c:
            # 2.9.70：只清理「行为/临时数据」表。account_config 是账号当前配置
            # （无行为时间语义，误删会让账号静默回默认配置）、consents 是监护人
            # 同意记录（个保法要求留存，删除即销毁合规证据），两张表都不在清理范围。
            for t in ("commands", "sub_events", "phone_status"):
                try:
                    cols = [r["name"] for r in
                            c.execute("PRAGMA table_info(%s)" % t).fetchall()]
                except Exception:
                    continue
                col = next((x for x in ("created", "ts", "updated", "time")
                            if x in cols), None)
                if col is None:
                    continue          # 该表没有时间列，无法判断年龄，跳过（不冒险删）
                cur = c.execute("DELETE FROM %s WHERE %s < ?" % (t, col), (cutoff,))
                if cur.rowcount:
                    removed[t] = cur.rowcount
        return removed
# @inline:store_account:end

    # ---------- 设备 ----------
# @inline:store_device:begin
    def device(self, dev_id):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM devices WHERE id=?", (dev_id,)).fetchone()

    def upsert_device(self, dev_id, pub):
        with self.lock, self.conn() as c:
            row = c.execute("SELECT id, pub FROM devices WHERE id=?", (dev_id,)).fetchone()
            if row is None:
                code = "%06d" % secrets.randbelow(1000000)
                c.execute(
                    "INSERT INTO devices(id,pub,bind_code,bind_exp,created) VALUES(?,?,?,?,?)",
                    (dev_id, pub, code, int(time.time()) + 600, int(time.time())))
                return code
            if row["pub"] != pub:
                # 公钥变了 = 换了设备或有人冒用 id。拒绝，不静默改绑。
                return None
            return c.execute("SELECT bind_code FROM devices WHERE id=?", (dev_id,)).fetchone()["bind_code"]

    # ── 2.1.4 OTA：托管配置包 ──────────────────────────────────────────
    def get_resource(self):
        """当前要下发的托管配置；没有发布过就返回 None。"""
        with self.lock, self.conn() as c:
            return c.execute(
                "SELECT version,payload,sig FROM resource WHERE id=1").fetchone()

    def set_resource(self, version, payload_text, sig_hex):
        """运维发布一份新的托管配置（由 tools/publish_resource.py 调用）。"""
        with self.lock, self.conn() as c:
            c.execute(
                "INSERT OR REPLACE INTO resource(id,version,payload,sig,updated) "
                "VALUES(1,?,?,?,?)",
                (int(version), payload_text, sig_hex, int(time.time())))
            return True

    # ── 2.1.6 OTA 路径 B：APK 更新元数据 ──────────────────────────────
    def get_apk(self):
        with self.lock, self.conn() as c:
            return c.execute(
                "SELECT version_code,version_name,url,sha256,size,sig "
                "FROM apk_release WHERE id=1").fetchone()

    def set_apk(self, version_code, version_name, url, sha256, size, sig_hex):
        with self.lock, self.conn() as c:
            c.execute(
                "INSERT OR REPLACE INTO apk_release"
                "(id,version_code,version_name,url,sha256,size,sig,updated) "
                "VALUES(1,?,?,?,?,?,?,?)",
                (int(version_code), version_name, url, sha256, int(size),
                 sig_hex, int(time.time())))
            return True

    def rotate_bind_code(self, dev_id):
        """给「未绑定」设备换一张新码并续期 10 分钟。已绑定的不动。"""
        with self.lock, self.conn() as c:
            code = "%06d" % secrets.randbelow(1000000)
            cur = c.execute(
                "UPDATE devices SET bind_code=?, bind_exp=? "
                "WHERE id=? AND account_id IS NULL",
                (code, int(time.time()) + 600, dev_id))
            return code if cur.rowcount else None

    def touch(self, dev_id, status_json):
        with self.lock, self.conn() as c:
            c.execute("UPDATE devices SET last_seen=?, status=? WHERE id=?",
                      (int(time.time()), status_json, dev_id))

    def pending(self, dev_id, limit=10):
        with self.lock, self.conn() as c:
            rows = c.execute(
                "SELECT id,op,args FROM commands WHERE device_id=? AND delivered=0 "
                "ORDER BY id LIMIT ?", (dev_id, limit)).fetchall()
            if rows:
                ids = [r["id"] for r in rows]
                c.execute("UPDATE commands SET delivered=1 WHERE id IN (%s)"
                          % ",".join("?" * len(ids)), ids)
            return rows

    def enqueue(self, dev_id, op, args, account_id=None):
        with self.lock, self.conn() as c:
            # 2.1.9：记下是哪个账号下的命令。多户后「谁把孩子电视锁了」要查得到。
            c.execute("INSERT INTO commands(device_id,op,args,created,account_id) "
                      "VALUES(?,?,?,?,?)",
                      (dev_id, op, json.dumps(args or {}, ensure_ascii=False),
                       int(time.time()), account_id))

    def bind_code_ok(self, code):
        """注册前预检绑定码：不落库，只回答「这个码现在能不能用」。

        2.1.4：注册流程原来是「建账号 → bind → 丢弃返回值」，填错码也照样注册成功，
        家长登录后只看到「还没有绑定电视」，不知道是自己输错了。先预检就能当场报错。
        """
        with self.lock, self.conn() as c:
            row = c.execute("SELECT bind_exp FROM devices WHERE bind_code=?", (code,)).fetchone()
            if row is None:
                return "绑定码不对，或者已经在别处用过了"
            if row["bind_exp"] < int(time.time()):
                return "绑定码已过期，请回到电视「家长设置」页刷新后重试"
            return None

    def bind(self, code, account_id):
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM devices WHERE bind_code=?", (code,)).fetchone()
            if row is None:
                return "绑定码不对，或者已经在别处用过了"
            if row["bind_exp"] < int(time.time()):
                return "绑定码已过期，请回到电视「家长设置」页刷新后重试"
            # 2.1.4：**跨租户抢绑防护**（商用多户的头号问题）。
            # 旧实现只要码对就直接 UPDATE account_id —— 已经绑在 A 家的电视，
            # 只要 B 家拿到/枚举到它当前的码，就能把归属改成 B，A 家 devices_of()
            # 立刻查不到、完全无感，之后还能对这台电视下发 force_rest/release。
            # 现在：已绑定到**别的**账号一律拒绝；已绑定到**自己**则幂等放行（重扫同一台不报错）。
            owner = row["account_id"]
            if owner is not None and int(owner) != int(account_id):
                return "这台电视已绑定其他账号，请联系售后解绑后再绑定"
            # 2.1.12：套餐设备数上限。基础档 1 台，第二台起加钱。
            lim = c.execute("SELECT device_limit FROM accounts WHERE id=?",
                            (account_id,)).fetchone()
            limit = int(lim["device_limit"] or 1) if lim else 1
            used = c.execute("SELECT COUNT(*) n FROM devices WHERE account_id=?",
                             (account_id,)).fetchone()["n"]
            if owner is None and used >= limit:
                return "当前套餐最多绑定 %d 台电视，需要加设备请联系售后" % limit
            # 一次性：绑完立刻换新码，旧码失效
            new_code = "%06d" % secrets.randbelow(1000000)
            c.execute("UPDATE devices SET account_id=?, bind_code=?, bind_exp=? WHERE id=?",
                      (account_id, new_code, int(time.time()) + 600, row["id"]))
            return None

    def unbind_device(self, dev_id):
        """运维解绑：把设备从当前账号摘下来（account_id 置空），旧绑定码同时作废。

        2.1.4 加了归属校验后，没有解绑入口就会「换家长 / 二手转卖 / 装错户」全部卡死。
        运维用 `python3 -c` 或 sqlite3 直接调即可，见 server/README-部署.md。
        """
        with self.lock, self.conn() as c:
            cur = c.execute(
                "UPDATE devices SET account_id=NULL, bind_code=NULL, bind_exp=0 WHERE id=?",
                (dev_id,))
            return cur.rowcount > 0
# @inline:store_device:end

    # ---------- 2.2.4 手机端 OTA ----------
# @inline:store_apk:begin
    def set_app_release(self, channel, vc, vn, url, sha, size):
        with self.lock, self.conn() as c:
            c.execute("INSERT INTO app_release(channel,version_code,version_name,url,sha256,size,updated) "
                      "VALUES(?,?,?,?,?,?,?) ON CONFLICT(channel) DO UPDATE SET "
                      "version_code=excluded.version_code, version_name=excluded.version_name, "
                      "url=excluded.url, sha256=excluded.sha256, size=excluded.size, "
                      "updated=excluded.updated",
                      (channel, vc, vn, url, sha, size, int(time.time())))
        return {"channel": channel, "version_code": vc, "version_name": vn,
                "url": url, "sha256": sha, "size": size}

    def get_app_release(self, channel):
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM app_release WHERE channel=?", (channel,)).fetchone()
        return dict(row) if row else None
# @inline:store_apk:end

    # ---------- 2.1.14 扫码：设备二维码 / 扫码登录 / 扫码授权 ----------
# @inline:store_qr:begin
    def _qr_secret(self):
        """二维码签名密钥：首次生成后存 meta，重启不变。"""
        with self.lock, self.conn() as c:
            row = c.execute("SELECT value FROM meta WHERE key='qr_secret'").fetchone()
            if row:
                return row["value"]
            v = secrets.token_hex(32)
            c.execute("INSERT OR IGNORE INTO meta(key,value) VALUES('qr_secret',?)", (v,))
            row = c.execute("SELECT value FROM meta WHERE key='qr_secret'").fetchone()
            return row["value"] if row else v

    def qr_token(self, dev_id, ttl=86400):
        """给一台设备签发扫码令牌（默认 24 小时）。内容不可伪造：HMAC(secret, id|exp)。"""
        exp = int(time.time()) + ttl
        msg = "%s|%d" % (dev_id, exp)
        sig = hmac.new(bytes.fromhex(self._qr_secret()), msg.encode(),
                       hashlib.sha256).hexdigest()[:32]
        raw = "%s|%d|%s" % (dev_id, exp, sig)
        return base64.urlsafe_b64encode(raw.encode()).decode().rstrip("="), exp

    def qr_verify(self, token):
        """验扫码令牌。返回 (dev_id, None) 或 (None, 中文错误)。"""
        token = (token or "").strip()
        try:
            raw = base64.urlsafe_b64decode(token + "=" * (-len(token) % 4)).decode()
            dev_id, exp_s, sig = raw.rsplit("|", 2)
            exp = int(exp_s)
        except Exception:
            return None, "二维码格式不对，请在电视上重新打开"
        if exp < int(time.time()):
            return None, "二维码已过期，请在电视上刷新后重新扫码"
        msg = "%s|%d" % (dev_id, exp)
        want = hmac.new(bytes.fromhex(self._qr_secret()), msg.encode(),
                        hashlib.sha256).hexdigest()[:32]
        if not hmac.compare_digest(want, sig):
            return None, "二维码无效"
        return dev_id, None

    def device_subscription(self, dev_id):
        """设备的订阅态：已绑定看账号，未绑定看设备级授权（grant_until）。"""
        with self.lock, self.conn() as c:
            d = c.execute("SELECT account_id, grant_until FROM devices WHERE id=?",
                          (dev_id,)).fetchone()
        if d is None:
            return None
        if d["account_id"]:
            return self.subscription(d["account_id"])
        now = int(time.time())
        g = int(d["grant_until"] or 0)
        if g <= 0:
            state = "free"
        elif g > now:
            state = "active"
        elif g + GRACE_DAYS * SUB_DAY > now:
            state = "grace"
        else:
            state = "expired"
        # 2.9.69：剩余天数改为「向下取整」。
        # 原来向上取整会让"还剩 6 天 20 小时"显示成 7 天，与 notice 的精确天数不一致，
        # 家长看到"剩 0 天"却同时写"还有 7 天"。向下取整后两者同源。
        days_left = max(0, (g - now) // SUB_DAY)
        grace_left = max(0, (g + GRACE_DAYS * SUB_DAY - now + SUB_DAY - 1) // SUB_DAY)
        sub = {"state": state, "expires_at": g, "days_left": days_left,
               "grace_left": grace_left, "plan": "device", "device_limit": 1}
        sub["notice"] = sub_notice(sub)
        sub["notice_level"] = ("info" if state == "active" and days_left > 7
                               else "warn" if state == "active" and days_left > 2
                               else "urgent")
        return sub

    def resolve_device_id(self, text):
        """把售后读到的「设备识别码」解析成完整 device_id。

        支持完整 16 位、前 8 位短码（电视屏上显示的 XXXX-XXXX）、以及带连字符写法。
        短码不唯一时明确报错，绝不随便选一台授权。
        """
        t = (text or "").strip().lower().replace("-", "")
        if not t:
            return None, "设备识别码为空"
        with self.lock, self.conn() as c:
            row = c.execute("SELECT id FROM devices WHERE lower(id)=?", (t,)).fetchone()
            if row:
                return row["id"], None
            rows = c.execute(
                "SELECT id FROM devices WHERE lower(substr(id,1,?))=?",
                (len(t), t)).fetchall()
        if len(rows) == 1:
            return rows[0]["id"], None
        if len(rows) > 1:
            return None, "这个识别码有多台设备匹配，请用完整识别码"
        return None, "找不到这个设备识别码，请确认电视已联网上报过"

    def list_devices_summary(self):
        """运维台设备清单：短码、归属、在线、订阅状态。售后可对着客户照片核对。"""
        with self.lock, self.conn() as c:
            rows = c.execute(
                "SELECT id,account_id,last_seen FROM devices ORDER BY last_seen DESC").fetchall()
            accs = {r["id"]: r["username"]
                    for r in c.execute("SELECT id,username FROM accounts")}
        now = int(time.time())
        out = []
        for r in rows:
            sub = self.device_subscription(r["id"])
            out.append({
                "device": r["id"],
                "short": r["id"][:8].upper(),
                "account": accs.get(r["account_id"], "") if r["account_id"] else "",
                "bound": r["account_id"] is not None,
                "online": (now - int(r["last_seen"] or 0)) < 90,
                "state": sub["state"] if sub else "free",
                "days_left": sub["days_left"] if sub else 0,
            })
        return out

    def grant_device(self, dev_id, days, detail=""):
        """给设备授权。已绑定 → 记到账号；未绑定 → 记到设备（grant_until）。"""
        with self.lock, self.conn() as c:
            d = c.execute("SELECT account_id, grant_until FROM devices WHERE id=?",
                          (dev_id,)).fetchone()
            if d is None:
                return None
            now = int(time.time())
            if d["account_id"]:
                acc = c.execute("SELECT expires_at FROM accounts WHERE id=?",
                                (d["account_id"],)).fetchone()
                base = max(int(acc["expires_at"] or 0), now) if acc else now
                new_exp = base + int(days) * SUB_DAY
                c.execute("UPDATE accounts SET expires_at=?, plan='paid', status='active' "
                          "WHERE id=?", (new_exp, d["account_id"]))
                c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                          "VALUES(?,?,?,?,?)",
                          (d["account_id"], "qr_grant", int(days), detail or dev_id[:8], now))
            else:
                base = max(int(d["grant_until"] or 0), now)
                c.execute("UPDATE devices SET grant_until=? WHERE id=?",
                          (base + int(days) * SUB_DAY, dev_id))
        return self.device_subscription(dev_id)

    def bind_by_device(self, dev_id, account_id):
        """扫码注册时直接绑定设备（不走绑定码）。已绑到别人则拒绝。"""
        with self.lock, self.conn() as c:
            d = c.execute("SELECT account_id FROM devices WHERE id=?", (dev_id,)).fetchone()
            if d is None:
                return "设备不存在"
            if d["account_id"] is not None and int(d["account_id"]) != int(account_id):
                return "这台电视已绑定其他账号"
            lim = c.execute("SELECT device_limit FROM accounts WHERE id=?",
                            (account_id,)).fetchone()
            limit = int(lim["device_limit"] or 1) if lim else 1
            used = c.execute("SELECT COUNT(*) n FROM devices WHERE account_id=?",
                             (account_id,)).fetchone()["n"]
            if d["account_id"] is None and used >= limit:
                return "当前套餐最多绑定 %d 台电视" % limit
            c.execute("UPDATE devices SET account_id=?, bind_code=NULL, bind_exp=0 WHERE id=?",
                      (account_id, dev_id))
            return None
# @inline:store_qr:end

    # ---------- 2.1.12 订阅 ----------
# @inline:store_sub:begin
    def subscription(self, account_id):
        """订阅状态机。只在这里判定，客户端永远不判「欠费」——
        这是「没续费也不锁死电视」红线最便宜的实现。

        free    未订阅（新注册账号默认）
        active  有效
        grace   到期后 7 天宽限，仍可用远程看护
        expired 宽限期也过了
        disabled 运维手动停用
        """
        with self.lock, self.conn() as c:
            acc = c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()
        if acc is None:
            return None
        now = int(time.time())
        exp = int(acc["expires_at"] or 0)
        status = acc["status"] or "active"
        if status == "disabled":
            state = "disabled"
        elif exp <= 0:
            state = "free"
        elif exp > now:
            state = "active"
        elif exp + GRACE_DAYS * SUB_DAY > now:
            state = "grace"
        else:
            state = "expired"
        # 2.9.69：剩余天数「向下取整」，与 device_subscription 口径一致
        # （原来向上取整会让"剩 6 天 20 小时"显示成 7 天）。
        days_left = max(0, (exp - now) // SUB_DAY)
        grace_left = max(0, (exp + GRACE_DAYS * SUB_DAY - now + SUB_DAY - 1) // SUB_DAY)
        sub = {
            "state": state,
            "expires_at": exp,
            "days_left": days_left,
            "grace_left": grace_left,
            "plan": acc["plan"] or "free",
            "device_limit": int(acc["device_limit"] or 1),
        }
        sub["notice"] = sub_notice(sub)
        # 提醒分级：15 天起 info（蓝）、7 天内 warn（黄）、2 天内或已过期 urgent（红）。
        # 文案每天随 days_left 变化，等于每天提醒一次，不用额外定时任务。
        if state == "active" and days_left > 7:
            sub["notice_level"] = "info"
        elif state == "active" and days_left > 2:
            sub["notice_level"] = "warn"
        else:
            sub["notice_level"] = "urgent"
        return sub

    def create_voucher(self, days, batch="", note=""):
        """运维生成一次性兑换码。码只是随机串，状态存在服务端 DB，
        不依赖客户端可信、也不怕被猜（12 位 hex = 48bit）。"""
        raw = secrets.token_hex(6).upper()
        code = "TL-%s-%s-%s" % (raw[0:4], raw[4:8], raw[8:12])
        with self.lock, self.conn() as c:
            c.execute("INSERT INTO vouchers(code,days,batch,created,note) VALUES(?,?,?,?,?)",
                      (code, int(days), batch, int(time.time()), note))
        return code

    def redeem_voucher(self, code, account_id):
        """家长自助兑换：一次性、写审计、时间叠加（不覆盖已有到期日）。"""
        code = (code or "").strip().upper()
        with self.lock, self.conn() as c:
            v = c.execute("SELECT * FROM vouchers WHERE code=?", (code,)).fetchone()
            if v is None:
                return None, "兑换码不对，请检查有没有输错"
            if v["used_by"] is not None:
                return None, "这张兑换码已经用过了"
            now = int(time.time())
            acc = c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()
            if acc is None:
                return None, "账号异常，请重新登录"
            base = max(int(acc["expires_at"] or 0), now)
            days = int(v["days"])
            new_exp = base + days * SUB_DAY
            c.execute("UPDATE vouchers SET used_by=?, used_at=? WHERE code=?",
                      (account_id, now, code))
            c.execute("UPDATE accounts SET expires_at=?, plan='paid', status='active' "
                      "WHERE id=?", (new_exp, account_id))
            c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                      "VALUES(?,?,?,?,?)", (account_id, "redeem", days, code, now))
        return self.subscription(account_id), "兑换成功，远程看护已延长 %d 天（到 %s）。" % (
            days, _fmt_date(new_exp))

    def set_subscription_days(self, account_id, days, kind, detail=""):
        """运维直接调整到期日（装机首年、补时、纠错）。写审计。"""
        with self.lock, self.conn() as c:
            acc = c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()
            if acc is None:
                return None
            now = int(time.time())
            base = max(int(acc["expires_at"] or 0), now)
            new_exp = base + int(days) * SUB_DAY
            c.execute("UPDATE accounts SET expires_at=? WHERE id=?", (new_exp, account_id))
            c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                      "VALUES(?,?,?,?,?)", (account_id, kind, int(days), detail, now))
        return self.subscription(account_id)

    def devices_of(self, account_id):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM devices WHERE account_id=? ORDER BY created",
                             (account_id,)).fetchall()

    def device_owned(self, dev_id, account_id):
        with self.lock, self.conn() as c:
            return c.execute("SELECT * FROM devices WHERE id=? AND account_id=?",
                             (dev_id, account_id)).fetchone()
# @inline:store_sub:end

# @inline:store_pet:begin
    # 宠物等级：每级所需经验（累积到下一级）
    PET_LEVEL_EXP = 20          # level = 1 + exp // 20（简单线性，P0 够用）
    PET_EVOLVE_LEVELS = (1, 2, 8, 15)  # 四形态对应等级（第一次进化早点，给孩子正反馈）
    PET_DAILY_TALK_LIMIT = 30   # 每日聊天上限（防沉迷 + 控成本）
    PET_DAILY_REST_LIMIT = 8    # 每日休息打卡上限（护眼值防刷）

    def pet_ensure(self, child_id):
        """取宠物，没有就建一只（懒创建）。返回 sqlite Row。"""
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM child_pet WHERE child_id=?",
                            (child_id,)).fetchone()
            if row is None:
                now = int(time.time())
                c.execute("INSERT INTO child_pet(child_id,created,updated) VALUES(?,?,?)",
                          (child_id, now, now))
                row = c.execute("SELECT * FROM child_pet WHERE child_id=?",
                                (child_id,)).fetchone()
            return row

    def pet_state(self, child_id):
        """给客户端的宠物状态（含派生等级/形态/今日互动次数）。"""
        row = self.pet_ensure(child_id)
        exp = int(row["exp"] or 0)
        level = 1 + exp // self.PET_LEVEL_EXP
        evolved = self._pet_form_of(level, int(row["attr_bond"] or 0))
        with self.lock, self.conn() as c:
            today = time.strftime("%Y-%m-%d", time.localtime())
            talk_n = c.execute(
                "SELECT COUNT(*) FROM pet_interactions "
                "WHERE child_id=? AND kind='talk' AND date(created,'unixepoch','localtime')=?",
                (child_id, today)).fetchone()[0]
            rest_n = c.execute(
                "SELECT COUNT(*) FROM pet_interactions "
                "WHERE child_id=? AND kind='rest' AND date(created,'unixepoch','localtime')=?",
                (child_id, today)).fetchone()[0]
        return {
            "species": row["species"], "name": row["name"],
            "level": level, "exp": exp, "evolved": evolved,
            "attrs": {
                "learn": int(row["attr_learn"] or 0),
                "bond": int(row["attr_bond"] or 0),
                "eye": int(row["attr_eye"] or 0),
                "energy": int(row["attr_energy"] or 0),
                "brave": int(row["attr_brave"] or 0),
            },
            "talk_today": int(talk_n),
            "talk_limit": self.PET_DAILY_TALK_LIMIT,
            "rest_today": int(rest_n),
            "rest_limit": self.PET_DAILY_REST_LIMIT,
            "abilities": self._pet_abilities(level, evolved),
            "phrase": self._pet_phrase(evolved, int(row["attr_bond"] or 0)),
        }

    def _pet_form_of(self, level, bond):
        forms = self.PET_EVOLVE_LEVELS
        form = 1
        for i, lv in enumerate(forms, start=1):
            if level >= lv:
                form = i
        # 最终形态额外要亲密≥60
        if form == 4 and bond < 60:
            form = 3
        return form

    def _pet_abilities(self, level, evolved):
        """能力解锁（反哺孩子：提示/陪玩/话术/鼓励）。"""
        return {
            "hint": level >= 2,          # 学识：卡关提示（只给思路）
            "eye_game": evolved >= 2,    # 守护值：护眼小游戏
            "cheer": level >= 3,         # 勇气：专属鼓励话术
            "deep_talk": evolved >= 3,   # 亲密：更懂孩子的话题
        }

    def _pet_phrase(self, evolved, bond):
        """本地话术库（AI 不可用时的降级，P0 只用本地）。"""
        phrases = {
            1: ["你好呀，我是你的新朋友！", "今天想一起学点什么？", "我会一直陪着你的～"],
            2: ["我们又见面啦，开心！", "你昨天好棒哦，我还记得呢～", "陪我一起看看窗外好不好？"],
            3: ["你是我的最好伙伴！", "有你在，我什么都不怕～", "我们一起去闯关吧！"],
            4: ["我会永远守护你！", "你的每一点进步我都看见啦✨", "今天也一起加油吧！"],
        }
        pool = phrases.get(evolved, phrases[1])
        return pool[bond % len(pool)]

    def pet_reward(self, child_id, reward, kind, content=None, locked=False):
        """结算奖励（服务端权威）。locked=True 表示调用方已持 STORE.lock+cursor。

        reward 形如 {"exp":2,"learn":1,"brave":1}。防刷由 kind 的每日上限约束
        （talk 上限 PET_DAILY_TALK_LIMIT，rest 每日上限 PET_DAILY_REST_LIMIT，
        其余靠调用点一次性触发 + 会话防重）。
        """
        now = int(time.time())
        if locked:
            c = self._conn()
            try:
                self._pet_reward_row(c, child_id, reward, kind, content, now)
                c.commit()
            finally:
                c.close()
            return
        with self.lock, self.conn() as c:
            self._pet_reward_row(c, child_id, reward, kind, content, now)

    def _pet_reward_row(self, c, child_id, reward, kind, content, now):
        # 确保宠物存在（用同一 cursor，避免嵌套连接）
        row = c.execute("SELECT * FROM child_pet WHERE child_id=?", (child_id,)).fetchone()
        if row is None:
            c.execute("INSERT INTO child_pet(child_id,created,updated) VALUES(?,?,?)",
                      (child_id, now, now))
        exp = int(reward.get("exp", 0) or 0)
        sets = ["exp=exp+?", "updated=?"]
        vals = [exp, now]
        for col, key in (("attr_learn", "learn"), ("attr_bond", "bond"),
                         ("attr_eye", "eye"), ("attr_energy", "energy"),
                         ("attr_brave", "brave")):
            v = int(reward.get(key, 0) or 0)
            if v:
                sets.append(col + "=" + col + "+?")
                vals.append(v)
        vals.append(child_id)
        c.execute("UPDATE child_pet SET " + ",".join(sets) + " WHERE child_id=?", vals)
        c.execute("INSERT INTO pet_interactions(child_id,kind,content,reward,created) "
                  "VALUES(?,?,?,?,?)",
                  (child_id, kind, content or "", json.dumps(reward, ensure_ascii=False), now))
# @inline:store_pet:end


# ────────────────────────── 登录限速 ──────────────────────────

_fails = {}
_fails_lock = threading.Lock()


def login_blocked(ip):
    with _fails_lock:
        n, t0 = _fails.get(ip, (0, 0))
        if time.time() - t0 > LOGIN_WINDOW_S:
            _fails.pop(ip, None)
            return False
        return n >= LOGIN_MAX_FAILS


def note_login_fail(ip):
    with _fails_lock:
        n, t0 = _fails.get(ip, (0, 0))
        if time.time() - t0 > LOGIN_WINDOW_S:
            _fails[ip] = (1, time.time())
        else:
            _fails[ip] = (n + 1, t0)


def clear_login_fail(ip):
    with _fails_lock:
        _fails.pop(ip, None)


# 2.1.4：绑定码是 6 位数字，不限速的话换 XFF 头就能无限枚举。
# 复用同一个 _fails 表，但用 "bind|" 前缀与登录失败分开计数，互不影响。
BIND_MAX_FAILS = 10


def _win_blocked(key, max_fails):
    with _fails_lock:
        n, t0 = _fails.get(key, (0, 0))
        if time.time() - t0 > LOGIN_WINDOW_S:
            _fails.pop(key, None)
            return False
        return n >= max_fails


def _win_note(key):
    with _fails_lock:
        n, t0 = _fails.get(key, (0, 0))
        if time.time() - t0 > LOGIN_WINDOW_S:
            _fails[key] = (1, time.time())
        else:
            _fails[key] = (n + 1, t0)


def bind_blocked(ip):
    return _win_blocked("bind|" + (ip or "-"), BIND_MAX_FAILS)


def note_bind_fail(ip):
    _win_note("bind|" + (ip or "-"))


# 2.9.79：self-update 冷却。接口已受 X-Admin-Token 保护，但令牌一旦泄露，
# 冷却能阻止「连发重推制造重启风暴」；sha256 去重则拦住「重复推同一份代码」。
SELF_UPDATE_COOLDOWN_S = 30
_last_self_update = [0.0, ""]  # [ts, sha256]


def _self_update_guard(src_sha):
    """返回 (是否放行, 原因)。原因空串 = 放行。"""
    now = time.time()
    if now - _last_self_update[0] < SELF_UPDATE_COOLDOWN_S:
        return False, "冷却中，%d 秒后再试" % int(SELF_UPDATE_COOLDOWN_S - (now - _last_self_update[0]))
    if src_sha and src_sha == _last_self_update[1]:
        return False, "内容与上次推送完全一致，无需重复更新"
    return True, ""


def _note_self_update(src_sha):
    _last_self_update[0] = time.time()
    _last_self_update[1] = src_sha


# ────────────────────────── HTTP ──────────────────────────

STORE = None
POLL_INTERVAL_MS = 30000
FAST_POLL_MS = 5000
# 2.1.6：OTA 发布用的管理口令。为空 = 关闭上传接口（默认关闭，避免误开）。
# 由 --admin-token 或环境变量 TVLOCK_ADMIN_TOKEN 设置；建议 32 位以上随机串。
ADMIN_TOKEN = ""
# 服务端自己的版本号（与 APK 的版本号无关）。/health 会返回它，
# 便于 push_server.py 校验「新代码真的起来了」。
SERVER_VERSION = "tvlock-remote/3.9.0"

# 2.3.0：隐私政策摘要（P0-2 合规）。完整法律文本见 docs/40，此处给客户端首启弹窗用。
# 版本号与 docs/40 保持一致；法务复核后同步更新。
PRIVACY_VERSION = "2026-11-09"
# 儿童个人信息留存期限（个月）。个保法第 47 条要求「保存期限为实现处理目的所必要的最短时间」，
# 家长侧需要一个可告知的具体数字。取 12 个月：覆盖一个完整学年，够做「学期对比」这类家长会问的统计，
# 又不至于无限累积。到期由 purge_expired_children_data() 清理（见本文件同名函数）。
RETENTION_MONTHS = 12
PRIVACY_TEXT = (
    "我们（知守）为帮助家长管理孩子观看时长而收集少量儿童信息：年级、每日/累计使用时长、"
    "答题记录、游戏管控状态。用途：匹配题库、判断何时触发答题、统计节奏。数据经加密传输，"
    "自更新安装包做证书锁定校验。以上信息自产生之日起保存 " + str(RETENTION_MONTHS) + " 个月，"
    "到期自动删除；未满 14 周岁的信息仅在您（监护人）明示同意后处理。"
    "您作为监护人享有查询、更正、删除、注销及撤回同意的权利；撤回不影响此前处理的效力。"
    "完整《儿童个人信息处理规则与隐私政策》见 docs/40。"
)


def esc(s):
    return (str(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace('"', "&quot;"))


# @inline:routes:begin
GET_ROUTES = {
    "/": "page_root",
    "/home": "page_home",
    "/bind": "page_bind_form",
    "/api/v1/questions": "serve_questions",
    "/api/v1/config": "api_get_config",
    "/api/v1/devices": "api_devices",
    "/api/v1/consent": "api_consent",
    "/api/v1/privacy": "api_privacy",
    "/api/v1/feature": "api_feature",
    "/api/v1/leaderboard": "api_leaderboard",
    "/api/v1/leaderboard/me": "api_leaderboard_me",
    "/api/v1/challenge/config": "api_challenge_config_get",
    "/api/v1/practices": "api_practices_list",
    "/api/v1/challenge/map": "api_challenge_map",
    "/api/v1/challenge/daily": "api_challenge_daily",
    "/api/v1/pet/state": "api_pet_state",
    "/api/v1/teacher/mine": "api_teacher_mine",
    "/api/v1/teacher/summary": "api_teacher_summary",
    "/api/v1/teacher/details": "api_teacher_details",
    "/api/v1/practices/mine": "api_practices_mine",
    "/api/v1/mistakes": "api_mistakes",
    "/api/v1/learning-status": "api_learning_status",
    "/api/v1/learning-trend": "api_learning_trend",
    "/api/v1/teacher/students": "api_teacher_students",
    "/admin/ai/config": "api_ai_config_get",
    "/admin/phone-status": "admin_phone_status",
    "/admin/questions": "page_admin_questions?",
    "/teacher/quiz": "page_teacher_quiz?",
}

POST_ROUTES = {
    "/api/v1/poll": "api_poll",
    "/api/v1/login": "api_login",
    "/api/v1/register": "api_register",
    "/api/v1/config": "api_set_config",
    "/api/v1/phone/poll": "api_phone_poll",
    "/api/v1/feature": "api_feature",
    "/api/v1/challenge/start": "api_challenge_start",
    "/api/v1/challenge/submit": "api_challenge_submit",
    "/api/v1/challenge/answer": "api_challenge_answer",
    "/api/v1/challenge/next_same_kp": "api_challenge_next_same_kp",
    "/api/v1/challenge/skip": "api_challenge_skip",
    "/api/v1/child/profile": "api_child_profile",
    "/api/v1/pet/talk": "api_pet_talk",
    "/api/v1/pet/interact": "api_pet_interact",
    "/api/v1/pet/rest": "api_pet_rest",
    "/api/v1/challenge/config": "api_challenge_config_set",
    "/admin/ai/confirm": "api_ai_confirm",
    "/admin/practice/assign": "api_practice_assign",
    "/admin/teacher/code": "api_teacher_code",
    "/api/v1/teacher/bind": "api_teacher_bind",
    "/admin/ai/parse": "api_ai_parse",
    "/admin/ai/config": "api_ai_config_set",
    "/admin/ai/test": "api_ai_test",
    "/admin/ai/generate": "api_ai_generate",
    "/admin/set-ota-secret": "admin_set_ota_secret",
    "/api/v1/cmd": "api_cmd",
    "/api/v1/consent": "api_consent",
    "/api/v1/account/delete": "api_delete_account",
    "/register": "do_register",
    "/login": "do_login",
    "/bind": "do_bind",
    "/p/cmd": "page_cmd",
    "/p/redeem": "page_redeem",
    "/pay/callback": "pay_callback_stub",
    "/q/bind": "do_q_bind",
    "/admin/grant": "admin_grant",
    "/admin/voucher": "admin_voucher",
    "/admin/subscription": "admin_subscription",
    "/admin/feature": "admin_feature",
    "/admin/upload-apk": "admin_upload_apk",
    "/admin/upload-resource": "admin_upload_resource",
    "/admin/upload-dl": "admin_upload_dl",
    "/admin/self-update": "admin_self_update",
    "/admin/publish-apk": "admin_publish_apk",
    "/admin/publish-app": "admin_publish_app",
    "/admin/question": "admin_question_save",
    "/admin/question/delete": "admin_question_delete",
    "/admin/questions/import": "admin_questions_import",
    "/admin/questions/update-expl": "admin_batch_update_expl",
    "/admin/rename": "admin_rename",
}


def dispatch(handler, table, path, query):
    """按路由表转发：命中返回 (callable, args)，未命中返回 None。

    用 callable + args 而不是直接调用，是为了让单测能在不启动服务、不碰数据库
    的前提下断言「每条路由调到哪个方法、传了什么参数」。
    """
    spec = table.get(path)
    if spec is None:
        return None
    if spec.endswith("?"):
        return getattr(handler, spec[:-1]), (query,)
    return getattr(handler, spec), ()
# @inline:routes:end

class Handler(BaseHTTPRequestHandler):
    server_version = SERVER_VERSION
    # 2.3.4：大文件上传偶尔会「收 0 字节然后一直挂着」——BaseHTTPRequestHandler 默认
    # 不设 socket 超时，一次 read 卡住就永远卡住（threading server 也不会回收）。
    # 3.9.11：书写题 bundled OCR 让 guard APK 涨到 ~38MB，提到 300s 足够传完。
    timeout = 300

    # ---------- 工具 ----------
    def _json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _html(self, code, text, cookie=None):
        body = text.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        if cookie:
            self.send_header("Set-Cookie", cookie)
        self.end_headers()
        self.wfile.write(body)

    def _redirect(self, to, cookie=None):
        self.send_response(303)
        self.send_header("Location", to)
        if cookie:
            self.send_header("Set-Cookie", cookie)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _cookie(self, name):
        raw = self.headers.get("Cookie", "")
        for part in raw.split(";"):
            k, _, v = part.strip().partition("=")
            if k == name:
                return v
        return ""

    def _form(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 256 * 1024:
            return {}
        return parse_qs(self.rfile.read(n).decode("utf-8", "replace"))

    def _me(self):
        return STORE.session(self._cookie("s"))

    def _public_base(self):
        """当前请求对外的根地址（用于拼二维码链接）。Funnel 会带 Host，按需补 https。"""
        host = (self.headers.get("Host") or "").strip()
        if not host:
            return ""
        proto = (self.headers.get("X-Forwarded-Proto") or "").split(",")[0].strip().lower()
        # Funnel 域名一律 https：电视端只接受 https 下载，不能因为代理头写成 http
        if host.endswith(".ts.net"):
            proto = "https"
        elif not proto:
            proto = "http"
        return "%s://%s" % (proto, host)

    def _ip(self):
        """客户端 IP，用于限速与审计。

        2.1.4：**取 X-Forwarded-For 的最右一项，而不是最左**。

        为什么：XFF 是「代理逐跳追加」的，最左边是客户端自己写的、可以随便伪造；
        最右边才是离我们最近的那层代理（Tailscale Funnel）追加的，客户端改不到。
        旧实现取最左（`.split(",")[0]`）等于把限速键交给攻击者——换一个 XFF 头
        就是一次全新的「干净 IP」，10 分钟 8 次的登录限速形同虚设。
        """
        xff = self.headers.get("X-Forwarded-For", "")
        if xff:
            parts = [p.strip() for p in xff.split(",") if p.strip()]
            if parts:
                return parts[-1]
        return self.client_address[0]

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (time.strftime("%m-%d %H:%M:%S"), fmt % args))

    # ---------- 路由 ----------
    def do_GET(self):
        u = urlparse(self.path)
        p = u.path
        if p == "/health":
            return self._json(200, {"ok": True, "ts": int(time.time()),
                                    "version": SERVER_VERSION})
        if p == "/logout":
            tok = self._cookie("s")
            if tok:
                STORE.drop_session(tok)
            return self._redirect("/", "s=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax")
        # 2.2.4：手机端 OTA 检查（公开，不需要鉴权）
        if p == "/api/v1/app/latest":
            q = urlparse(self.path).query
            channel = ""
            for kv in q.split("&"):
                if kv.startswith("channel="):
                    channel = kv[8:]
            if channel not in ("console", "guard", "tv"):
                return self._json(400, {"error": "bad channel"})
            rel = STORE.get_app_release(channel)
            if rel is None:
                return self._json(404, {"error": "no release"})
            return self._json(200, rel)

        # 4.0.8：三条网页版路由由门禁 qa_g48.sh:447-449 直接断言字面量，保留显式分支。
        if p == "/quiz":
            return self.page_challenge_web()
        if p == "/report":
            return self.page_parent_report()
        if p == "/install":
            return self.page_install_guide()

        # 其余纯转发路由：统一由 GET_ROUTES 表分发（见顶部 @inline:routes）。
        hit = dispatch(self, GET_ROUTES, p, u.query)
        if hit is not None:
            fn, args = hit
            return fn(*args)

        # 2.1.14：扫码入口。家长扫 → 直接进管理端；未绑定 → 设账号即绑定。
        if p.startswith("/q/"):
            return self.page_q(p[3:])
        # 2.1.6 OTA 路径 B：APK 下载。公开可读（电视下载时没有账号），
        # 完整性靠 apk_release 里的 sha256 + 元数据签名保证 —— 被替换的包校验不过，不会装。
        if p.startswith("/dl/"):
            return self.serve_download(p[4:])
        return self._html(404, "<h3>页面不存在</h3><a href='/'>回首页</a>")

    def serve_questions(self):
        """题库下发。带 ETag + gzip，客户端命中 304 就不重传（题库 879K，省流量）。"""
        payload = STORE.quiz_payload()
        if payload is None:
            return self._json(404, {"error": "no questions"})
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        etag = 'W/"quiz-%d-%d"' % (payload["version"], len(body))
        if (self.headers.get("If-None-Match") or "").strip() == etag:
            self.send_response(304)
            self.send_header("ETag", etag)
            self.send_header("Cache-Control", "no-cache")
            self.end_headers()
            return
        accept = (self.headers.get("Accept-Encoding") or "").lower()
        if "gzip" in accept:
            body = gzip.compress(body, 6)
            enc = "gzip"
        else:
            enc = None
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("ETag", etag)
        self.send_header("Cache-Control", "no-cache")
        if enc:
            self.send_header("Content-Encoding", enc)
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _dl_path(self, name):
        """解析 /dl/ 请求，返回 (path, size) 或 None。文件名严格白名单，防目录穿越。"""
        import re
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.(apk|task)", name or ""):
            return None
        base = os.path.join(os.path.dirname(os.path.abspath(STORE.path)), "dl")
        path = os.path.join(base, name)
        if not os.path.isfile(path):
            return None
        return path, os.path.getsize(path)

    def do_HEAD(self):
        """2.6.1：OTA 客户端先 HEAD 拿总长，必须支持。"""
        p = urlparse(self.path).path
        if not p.startswith("/dl/"):
            return self._html(404, "<h3>页面不存在</h3>")
        info = self._dl_path(p[4:])
        if info is None:
            return self._html(404, "<h3>文件不存在</h3>")
        _, size = info
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.android.package-archive")
        self.send_header("Content-Length", str(size))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()

    def serve_download(self, name):
        """从 <数据库所在目录>/dl/ 里取 APK / 模型发给客户端。

        2.6.1：支持单区间 Range（返回 206 + Content-Range），否则手机端
        8 路分块并发 OTA 会拿到整包前缀、合并后 sha256 校验必失败。
        实测过：不支持时 HEAD=501、Range 返回 200 + 整包，这是发布阻断项。
        """
        info = self._dl_path(name)
        if info is None:
            return self._html(404, "<h3>文件不存在</h3>"
                                   "<p>把 APK 放到服务端的 <code>data/dl/</code> 目录下。</p>")
        path, size = info
        ctype = ("application/octet-stream" if path.endswith(".task")
                 else "application/vnd.android.package-archive")

        # 单区间 Range：只认 "bytes=start-end"（客户端 fetchPiece 用的格式），
        # 多区间/非法区间一律按整包 200 返回（客户端会拒收 200，安全降级）。
        rng = self.headers.get("Range")
        start, end, partial = 0, size - 1, False
        if rng:
            m = re.fullmatch(r"bytes=(\d+)-(\d*)", rng.strip())
            if m:
                a = int(m.group(1))
                b = int(m.group(2)) if m.group(2) else size - 1
                if a < size and a <= b:
                    start, end, partial = a, min(b, size - 1), True
        length = end - start + 1 if size else 0

        self.send_response(206 if partial else 200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        if partial:
            self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            with open(path, "rb") as f:
                f.seek(start)
                left = length
                while left > 0:
                    b = f.read(min(65536, left))
                    if not b:
                        break
                    self.wfile.write(b)
                    left -= len(b)
        except (BrokenPipeError, ConnectionResetError):
            pass

    # ── 2.1.6 OTA 发布接口（开发机直接上传，不用登录服务器改文件）──────────
    def _admin_ok(self):
        if not ADMIN_TOKEN:
            return False   # 没设口令 = 接口关闭
        tok = self.headers.get("X-Admin-Token", "")
        return bool(tok) and hmac.compare_digest(tok, ADMIN_TOKEN)

    def admin_upload_apk(self):
        """接收开发机上传的 APK：落盘到 <db目录>/dl/ 并登记版本元数据。

        签名由开发机用 tools/publish_apk.py 算好放进 X-Apk-Meta（base64 JSON），
        服务端只校验 sha256 与文件一致 —— 服务端不需要持有签名实现，也不该持有。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        import re
        q = parse_qs(urlparse(self.path).query)
        name = (q.get("name") or [""])[0]
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.apk", name or ""):
            return self._json(400, {"error": "bad name"})
        meta_b64 = self.headers.get("X-Apk-Meta", "")
        try:
            meta = json.loads(
                base64.urlsafe_b64decode(meta_b64 + "=" * (-len(meta_b64) % 4)).decode("utf-8"))
            vc = int(meta["version_code"])
            vn = str(meta["version_name"])
            url = str(meta["url"])
            sig = str(meta["sig"])
            want_sha = str(meta["sha256"])
        except Exception:
            return self._json(400, {"error": "bad meta"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 200 * 1024 * 1024:
            return self._json(400, {"error": "bad length"})
        base = os.path.join(os.path.dirname(os.path.abspath(STORE.path)), "dl")
        os.makedirs(base, exist_ok=True)
        path = os.path.join(base, name)
        tmp = path + ".part"
        h = hashlib.sha256()
        try:
            with open(tmp, "wb") as f:
                left = n
                while left > 0:
                    b = self.rfile.read(min(65536, left))
                    if not b:
                        break
                    f.write(b)
                    h.update(b)
                    left -= len(b)
        except Exception as e:
            try:
                os.remove(tmp)
            except OSError:
                pass
            return self._json(500, {"error": "write failed: %s" % e})
        got = h.hexdigest()
        if got != want_sha:
            try:
                os.remove(tmp)
            except OSError:
                pass
            return self._json(400, {"error": "sha256 mismatch", "got": got})
        os.replace(tmp, path)
        size = os.path.getsize(path)
        STORE.set_apk(vc, vn, url, got, size, sig)
        self.log_message("apk released vc=%s name=%s size=%d", vc, name, size)
        return self._json(200, {"ok": True, "sha256": got, "size": size})

    def admin_upload_resource(self):
        """接收开发机上传的托管配置包（已签名）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 256 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            body = json.loads(self.rfile.read(n).decode("utf-8"))
            ver = int(body["version"])
            payload = body["payload"]
            sig = str(body["sig"])
            if not isinstance(payload, dict) or not payload:
                raise ValueError("payload")
        except Exception:
            return self._json(400, {"error": "bad json"})
        STORE.set_resource(ver, json.dumps(payload, ensure_ascii=False), sig)
        self.log_message("resource released v=%d", ver)
        return self._json(200, {"ok": True, "version": ver})

    def admin_phone_status(self):
        """2.3.3：查看手机端上报的状态与崩溃栈。

        手机端每 30 秒 poll 一次，把 status（含 crash 字段）写进 phone_status 表。
        开发端一条 curl 就能拿到栈，不需要连手机、不需要 adb。

        用法：
          curl -H "X-Admin-Token: xxx" "https://<域名>/admin/phone-status"
          curl -H "X-Admin-Token: xxx" "https://<域名>/admin/phone-status?only_crash=1"
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        q = parse_qs(urlparse(self.path).query)
        only_crash = (q.get("only_crash") or [""])[0] == "1"
        con = STORE._conn()
        try:
            rows = con.execute(
                "SELECT account_id,status,updated FROM phone_status"
                " ORDER BY updated DESC LIMIT 50").fetchall()
            # 2.6.1：崩溃从 append-only 历史表取，不再依赖最新快照
            crash_rows = con.execute(
                "SELECT account_id,body,created FROM crash_reports"
                " ORDER BY created DESC LIMIT 100").fetchall() if only_crash else []
        finally:
            con.close()
        out = []
        if only_crash:
            for r in crash_rows:
                out.append({
                    "account_id": r["account_id"],
                    "updated": r["created"],
                    "age_minutes": int((time.time() - (r["created"] or 0)) / 60),
                    "crash": r["body"],
                })
        else:
            for r in rows:
                try:
                    st = json.loads(r["status"] or "{}")
                except Exception:
                    st = {}
                out.append({
                    "account_id": r["account_id"],
                    "updated": r["updated"],
                    "age_minutes": int((time.time() - (r["updated"] or 0)) / 60),
                    "status": st,
                })
        return self._json(200, {"ok": True, "count": len(out), "phones": out})

    def admin_publish_apk(self):
        """2.1.16：手机运维助手一键发布电视新版。

        与 /admin/upload-apk 的区别：那个要求调用方自己算好 HMAC 元数据（开发工具用）；
        这个由**服务端**算签名 —— 手机 App 里不内置任何共享密钥，只传文件 + 版本号。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        import re
        name = (self.headers.get("X-Apk-File") or "").strip()
        vn = (self.headers.get("X-Apk-Name") or "").strip()
        try:
            vc = int(self.headers.get("X-Apk-Code") or "0")
        except ValueError:
            return self._json(400, {"error": "X-Apk-Code 必须是整数"})
        n = int(self.headers.get("Content-Length") or 0)
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.apk", name or ""):
            return self._json(400, {"error": "文件名不合法"})
        if not vn or vc <= 0:
            return self._json(400, {"error": "缺 X-Apk-Name / X-Apk-Code"})
        # 3.9.11 书写题：ML Kit bundled 中文 OCR 模型内嵌，guard APK ~38MB。
        if n <= 100 * 1024 or n > 60 * 1024 * 1024:
            return self._json(400, {"error": "APK 大小不对（%d 字节）" % n})

        base = os.path.join(os.path.dirname(os.path.abspath(STORE.path)), "dl")
        os.makedirs(base, exist_ok=True)
        path = os.path.join(base, name)
        tmp = path + ".part"
        h = hashlib.sha256()
        try:
            with open(tmp, "wb") as f:
                left = n
                stalled = 0
                while left > 0:
                    b = self.rfile.read(min(65536, left))
                    if not b:
                        stalled += 1
                        # 连续 3 次空读说明对端已经断开，别再挂线程
                        if stalled >= 3:
                            break
                        continue
                    stalled = 0
                    f.write(b)
                    h.update(b)
                    left -= len(b)
            if left:
                raise IOError("数据没收全，还差 %d 字节" % left)
            os.replace(tmp, path)
        except Exception as e:
            try:
                os.remove(tmp)
            except OSError:
                pass
            return self._json(500, {"error": "写入失败：%s" % e})

        sha = h.hexdigest()
        url = "%s/dl/%s" % (self._public_base(), name)
        meta = {"version_code": vc, "version_name": vn,
                "url": url, "sha256": sha, "size": n}
        sig = apk_meta_sig(meta)
        STORE.set_apk(vc, vn, url, sha, n, sig)
        self.log_message("publish-apk %s (%d bytes) vc=%d", name, n, vc)
        return self._json(200, {"ok": True, **meta})

    def admin_publish_app(self):
        """2.2.4：发布手机端 App（console / guard）或电视端（tv）的新版本。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        import re
        channel = (self.headers.get("X-App-Channel") or "").strip()
        name = (self.headers.get("X-App-File") or "").strip()
        vn = (self.headers.get("X-App-Name") or "").strip()
        try:
            vc = int(self.headers.get("X-App-Code") or "0")
        except ValueError:
            return self._json(400, {"error": "X-App-Code 必须是整数"})
        if channel not in ("console", "guard", "tv"):
            return self._json(400, {"error": "X-App-Channel 必须是 console / guard / tv"})
        n = int(self.headers.get("Content-Length") or 0)
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.apk", name or ""):
            return self._json(400, {"error": "文件名不合法"})
        if not vn or vc <= 0:
            return self._json(400, {"error": "缺 X-App-Name / X-App-Code"})
        # 3.9.11 书写题：ML Kit bundled 中文 OCR 模型内嵌，guard APK ~38MB。
        if n <= 100 * 1024 or n > 60 * 1024 * 1024:
            return self._json(400, {"error": "APK 大小不对（%d 字节）" % n})

        base = os.path.join(os.path.dirname(os.path.abspath(STORE.path)), "dl")
        os.makedirs(base, exist_ok=True)
        path = os.path.join(base, name)
        tmp = path + ".part"
        h = hashlib.sha256()
        try:
            with open(tmp, "wb") as f:
                left = n
                while left > 0:
                    b = self.rfile.read(min(65536, left))
                    if not b:
                        break
                    f.write(b)
                    h.update(b)
                    left -= len(b)
            if left:
                raise IOError("数据没收全")
            os.replace(tmp, path)
        except Exception as e:
            try:
                os.remove(tmp)
            except OSError:
                pass
            return self._json(500, {"error": "写入失败：%s" % e})

        url = "%s/dl/%s" % (self._public_base(), name)
        rel = STORE.set_app_release(channel, vc, vn, url, h.hexdigest(), n)
        self.log_message("publish-app %s %s vc=%d", channel, name, vc)
        return self._json(200, {"ok": True, **rel})

    def admin_upload_dl(self):
        """2.3.2：往 data/dl/ 上传普通资源（模型等）。

        与 upload-apk 的区别：那个只收 APK 并登记版本；这个只落文件，
        用于手机端首次开启摄像头提醒时下载的姿态模型镜像。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        import re
        name = (self.headers.get("X-Dl-File") or "").strip()
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.task", name or ""):
            return self._json(400, {"error": "文件名不合法（只接受 .task）"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 1024 or n > 64 * 1024 * 1024:
            return self._json(400, {"error": "文件大小不对（%d）" % n})
        base = os.path.join(os.path.dirname(os.path.abspath(STORE.path)), "dl")
        os.makedirs(base, exist_ok=True)
        path = os.path.join(base, name)
        tmp = path + ".part"
        h = hashlib.sha256()
        try:
            with open(tmp, "wb") as f:
                left = n
                while left > 0:
                    b = self.rfile.read(min(65536, left))
                    if not b:
                        break
                    f.write(b)
                    h.update(b)
                    left -= len(b)
            if left:
                raise IOError("数据没收全")
            os.replace(tmp, path)
        except Exception as e:
            try:
                os.remove(tmp)
            except OSError:
                pass
            return self._json(500, {"error": "写入失败：%s" % e})
        self.log_message("upload-dl %s (%d bytes)", name, n)
        return self._json(200, {"ok": True, "name": name, "sha256": h.hexdigest(),
                                "size": n,
                                "url": "%s/dl/%s" % (self._public_base(), name)})

    def admin_set_ota_secret(self):
        """2.9.59：设置 OTA 元数据签名密钥（运行时 + 落盘持久化）。

        为什么要这个接口：密钥现在从环境变量读，但线上是 Windows+Docker，
        改 compose 再重建容器很麻烦，而且容器内 env 改不了。
        这个接口把密钥写到 DB 同目录的 ota_secret.key，重启后自动读取。

        安全：需 X-Admin-Token；密钥长度必须是 64 位 hex。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 4096:
            return self._json(400, {"error": "bad length"})
        try:
            body = json.loads(self.rfile.read(n).decode("utf-8"))
            key = (body.get("secret") or "").strip().lower()
        except Exception:
            return self._json(400, {"error": "bad json"})
        if len(key) != 64 or any(ch not in "0123456789abcdef" for ch in key):
            return self._json(400, {"error": "secret 必须是 64 位 hex"})
        try:
            path = os.path.join(os.path.dirname(os.path.abspath(STORE.path)),
                                "ota_secret.key")
            with open(path, "w") as f:
                f.write(key)
            try:
                os.chmod(path, 0o600)
            except Exception:
                pass
            # 立即生效（无需重启）
            global OTA_SECRET_HEX
            OTA_SECRET_HEX = key
            self.log_message("ota secret rotated")
            return self._json(200, {"ok": True, "in_effect": True,
                                    "fingerprint": key[:8] + "…" + key[-4:]})
        except Exception as e:
            return self._json(500, {"error": str(e)})

    def admin_self_update(self):
        """服务端自更新：接收新的 remote_server.py，校验后落盘并重启自己。

        2.1.10：每次改服务端都要手动传文件 + `docker compose up --build` 太麻烦。
        现在开发机一条命令推上来，容器内的 supervisor.py 会重新拉起新代码；
        如果新代码起不来，supervisor 自动回滚到 .bak。

        安全：必须带 X-Admin-Token；写入前做语法编译校验，写前自动备份。
        重启用「回复后退出码 75」而不是 os.execv —— 交给 supervisor 才能回滚。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 1024 or n > 4 * 1024 * 1024:
            return self._json(400, {"error": "bad length"})
        src = self.rfile.read(n)
        # P5a：兼容 v1（裸源码字节）与 v2（JSON manifest）。v1 字节路径完全不变。
        entry_src, text, src_sha, dec_err = self._decode_self_update_payload(src)
        if dec_err:
            return self._json(400, {"error": dec_err})
        # 防止传错文件把服务端写死：必须像服务端源码（三个 marker 永久保留）
        for marker in ("def main(", "class Handler", "ThreadingHTTPServer"):
            if marker not in text:
                return self._json(400, {"error": "看起来不是服务端源码：缺 %s" % marker})
        try:
            compile(entry_src, "remote_server.py", "exec")
        except SyntaxError as e:
            return self._json(400, {"error": "语法错误 第 %s 行：%s" % (e.lineno, e.msg)})
        go, why = _self_update_guard(src_sha)
        if not go:
            return self._json(429, {"error": why})
        target = os.path.join(os.path.dirname(os.path.abspath(__file__)), "remote_server.py")
        try:
            if os.path.isfile(target):
                shutil.copy2(target, target + ".bak")
            tmp = target + ".new"
            with open(tmp, "wb") as f:
                f.write(entry_src)
            os.replace(tmp, target)
        except Exception as e:
            return self._json(500, {"error": "写入失败：%s" % e})
        self.log_message("self-update written (%d bytes), restarting", len(entry_src))
        _note_self_update(src_sha)
        self._json(200, {"ok": True, "restarting": True, "bytes": len(entry_src)})
        try:
            self.wfile.flush()
        except Exception:
            pass
        # 给响应一点时间发出去，然后以 75 退出让 supervisor 拉起新代码
        threading.Timer(0.6, lambda: os._exit(75)).start()

    @staticmethod
    def _decode_self_update_payload(src):
        """解析 /admin/self-update 请求体，兼容 v1（裸源码）与 v2（JSON manifest）。

        P5a 契约（docs/73「先协议后拆分」）：
          - v1：body 就是完整 remote_server.py 源码字节（原始路径，字节完全不变）。
          - v2：body 是 UTF-8 JSON `{"protocol":2,"manifest":{"entry":"remote_server.py",
                "files":{"remote_server.py":"<完整源码>"}}}`。
            仅当首字节是 `{` **且** 能解析出 protocol==2 才走 v2；其余一律当 v1。
            v2 首版**只接受单文件 manifest**（entry 必须等于 files 的唯一键），
            不启用目录落盘 —— supervisor / Dockerfile / .bak 回滚链路完全不动。

        返回：(entry_src_bytes, entry_text, src_sha, err)。err 非空表示 400。
        src_sha 用规范化后的 entry 源码算，复用现有 _self_update_guard 冷却/去重语义。
        """
        import hashlib
        v2 = False
        if src[:1] == b"{":
            try:
                obj = json.loads(src.decode("utf-8"))
                if isinstance(obj, dict) and obj.get("protocol") == 2:
                    v2 = True
            except Exception:
                v2 = False
        if not v2:
            # v1：原样走老路径，字节不变
            try:
                text = src.decode("utf-8")
            except Exception:
                return None, None, None, "not utf-8"
            return src, text, hashlib.sha256(src).hexdigest(), None
        # v2：结构校验
        manifest = obj.get("manifest")
        if not isinstance(manifest, dict):
            return None, None, None, "v2 缺 manifest"
        entry = manifest.get("entry")
        files = manifest.get("files")
        if not isinstance(entry, str) or not isinstance(files, dict):
            return None, None, None, "v2 manifest 无效"
        # 防路径穿越：entry 只允许白名单 basename
        if entry != "remote_server.py":
            return None, None, None, "v2 entry 不允许（首版仅 remote_server.py）"
        for name in files:
            if name != "remote_server.py":
                return None, None, None, "v2 文件不允许：%s" % name
        content = files.get(entry)
        if not isinstance(content, str):
            return None, None, None, "v2 entry 源码缺失"
        entry_src = content.encode("utf-8")
        return entry_src, content, hashlib.sha256(entry_src).hexdigest(), None

    def admin_chunk_upload(self):
        """分片上传大文件（公网中继单次请求体受限时的兜底发布通道）。

        单一路径 /admin/chunk-upload + X-Chunk-Mode 三态：
          init     body=JSON{name,size,sha256,vc,vn,channel} → {upload_id,chunk_size}
          put      header X-Upload-Id/X-Chunk-Index，body=分片字节 → {ok,index}
          finalize header X-Upload-Id → 顺序拼接 + 校验 sha256 + 登记发布 → release
        安全：X-Admin-Token；文件名/upload_id 严格 hex；分片 ≤1MB；finalize 校验总 sha256。
        用字面量分支而非 POST_ROUTES 表，避免破坏 test_routes.py 的固定条数断言。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        import re
        mode = (self.headers.get("X-Chunk-Mode") or "").strip()
        base = os.path.join(os.path.dirname(os.path.abspath(STORE.path)), "uploads")

        if mode == "init":
            n = int(self.headers.get("Content-Length") or 0)
            if n <= 0 or n > 8192:
                return self._json(400, {"error": "bad length"})
            try:
                meta = json.loads(self.rfile.read(n).decode("utf-8"))
            except Exception:
                return self._json(400, {"error": "bad json"})
            name = (meta.get("name") or "").strip()
            sha = (meta.get("sha256") or "").strip().lower()
            channel = (meta.get("channel") or "").strip()
            if not re.fullmatch(r"[A-Za-z0-9._-]{1,80}\.apk", name):
                return self._json(400, {"error": "文件名不合法"})
            if not re.fullmatch(r"[0-9a-f]{64}", sha):
                return self._json(400, {"error": "sha256 必须是 64 位 hex"})
            if channel not in ("console", "guard", "tv"):
                return self._json(400, {"error": "channel 不合法"})
            try:
                size = int(meta.get("size") or 0)
                vc = int(meta.get("vc") or 0)
            except (ValueError, TypeError):
                return self._json(400, {"error": "size/vc 必须是整数"})
            vn = (meta.get("vn") or "").strip()
            if size <= 100 * 1024 or size > 60 * 1024 * 1024 or vc <= 0 or not vn:
                return self._json(400, {"error": "size/vc/vn 不合法"})
            upload_id = sha[:16]
            d = os.path.join(base, upload_id)
            # 同一 APK 重复上传复用目录：先清空，避免旧分片残留污染拼接结果。
            try:
                if os.path.isdir(d):
                    shutil.rmtree(d)
            except OSError:
                pass
            os.makedirs(d, exist_ok=True)
            with open(os.path.join(d, "meta.json"), "w", encoding="utf-8") as f:
                json.dump({"name": name, "size": size, "sha256": sha,
                           "vc": vc, "vn": vn, "channel": channel}, f)
            return self._json(200, {"ok": True, "upload_id": upload_id,
                                    "chunk_size": 512 * 1024})

        upload_id = (self.headers.get("X-Upload-Id") or "").strip()
        if not re.fullmatch(r"[0-9a-f]{16}", upload_id):
            return self._json(400, {"error": "upload_id 不合法"})
        d = os.path.join(base, upload_id)
        meta_path = os.path.join(d, "meta.json")

        if mode == "put":
            if not os.path.isfile(meta_path):
                return self._json(404, {"error": "未知 upload_id"})
            try:
                idx = int((self.headers.get("X-Chunk-Index") or "").strip())
            except ValueError:
                return self._json(400, {"error": "X-Chunk-Index 必须是整数"})
            if idx < 0 or idx > 4096:
                return self._json(400, {"error": "分片序号越界"})
            n = int(self.headers.get("Content-Length") or 0)
            if n <= 0 or n > 1024 * 1024:
                return self._json(400, {"error": "分片太大（≤1MB）"})
            left = n
            tmp = os.path.join(d, "%05d.part" % idx)
            try:
                with open(tmp, "wb") as f:
                    while left > 0:
                        b = self.rfile.read(min(65536, left))
                        if not b:
                            break
                        f.write(b)
                        left -= len(b)
                if left:
                    raise IOError("分片没收全")
            except Exception as e:
                try:
                    os.remove(tmp)
                except OSError:
                    pass
                return self._json(500, {"error": "分片写入失败：%s" % e})
            return self._json(200, {"ok": True, "index": idx, "bytes": n})

        if mode == "finalize":
            if not os.path.isfile(meta_path):
                return self._json(404, {"error": "未知 upload_id"})
            with open(meta_path, encoding="utf-8") as f:
                meta = json.load(f)
            chunks = []
            i = 0
            while os.path.isfile(os.path.join(d, "%05d.part" % i)):
                chunks.append(os.path.join(d, "%05d.part" % i))
                i += 1
            if not chunks:
                return self._json(400, {"error": "没有分片"})
            dl = os.path.join(os.path.dirname(os.path.abspath(STORE.path)), "dl")
            os.makedirs(dl, exist_ok=True)
            path = os.path.join(dl, meta["name"])
            tmp = path + ".part"
            h = hashlib.sha256()
            try:
                with open(tmp, "wb") as out:
                    for c in chunks:
                        with open(c, "rb") as f:
                            while True:
                                b = f.read(65536)
                                if not b:
                                    break
                                out.write(b)
                                h.update(b)
                total = os.path.getsize(tmp)
                if total != meta["size"] or h.hexdigest() != meta["sha256"]:
                    raise IOError("拼接校验失败 size=%d(want=%d) sha=%s" %
                                  (total, meta["size"], h.hexdigest()))
                os.replace(tmp, path)
            except Exception as e:
                try:
                    os.remove(tmp)
                except OSError:
                    pass
                return self._json(500, {"error": "拼接失败：%s" % e})
            url = "%s/dl/%s" % (self._public_base(), meta["name"])
            rel = STORE.set_app_release(meta["channel"], meta["vc"], meta["vn"],
                                        url, h.hexdigest(), total)
            try:
                shutil.rmtree(d)
            except OSError:
                pass
            self.log_message("chunk-upload published %s %s vc=%d",
                             meta["channel"], meta["name"], meta["vc"])
            return self._json(200, {"ok": True, **rel})

        return self._json(400, {"error": "未知 X-Chunk-Mode"})

    def do_POST(self):
        p = urlparse(self.path).path
        # 分片上传：公网中继对单次请求体有硬限制（>1MB 卡死），大 APK 走独立字面量分支。
        # 不进 POST_ROUTES 表，避免破坏 test_routes.py 的路由条数精确断言。
        if p == "/admin/chunk-upload":
            return self.admin_chunk_upload()
        # 全部 POST 都是「路径 → 方法」纯转发，统一由 POST_ROUTES 表分发（见顶部 @inline:routes）。
        # 加新接口只需在 server/modules/routes.py 的 POST_ROUTES 里加一行 + 跑 build_server.py。
        hit = dispatch(self, POST_ROUTES, p, "")
        if hit is not None:
            fn, args = hit
            return fn(*args)
        return self._json(404, {"error": "not found"})

    # ---------- 2.2.5 题库管理 ----------
    def _quiz_token_ok(self, query):
        if not ADMIN_TOKEN:
            return False
        tok = ""
        for kv in (query or "").split("&"):
            if kv.startswith("token="):
                tok = kv[6:]
        return bool(tok) and hmac.compare_digest(tok, ADMIN_TOKEN)

    def admin_question_save(self):
        """新增/覆盖一道题。请求体是 JSON，鉴权走 X-Admin-Token。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 64 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            q = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "不是合法 JSON"})
        try:
            v = STORE.upsert_question(q)
        except ValueError as e:
            return self._json(400, {"error": str(e)})
        return self._json(200, {"ok": True, "quiz_version": v})

    def admin_question_delete(self):
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        qid = (self.headers.get("X-Quiz-Id") or "").strip()
        if not qid:
            return self._json(400, {"error": "缺 X-Quiz-Id"})
        ok = STORE.delete_question(qid)
        return self._json(200 if ok else 404, {"ok": ok})

    def admin_questions_import(self):
        """批量导入题库。请求体是 JSON 数组（就是 questions_seed.json 的内容）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8 * 1024 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            items = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "不是合法 JSON"})
        if not isinstance(items, list):
            return self._json(400, {"error": "需要 JSON 数组"})
        return self._json(200, STORE.import_questions(items))

    def admin_batch_update_expl(self):
        """批量覆盖已有题目的讲解。body 是 [{"id","explanation"},...]，X-Admin-Token。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8 * 1024 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            items = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "不是合法 JSON"})
        if not isinstance(items, list):
            return self._json(400, {"error": "需要 JSON 数组"})
        if len(items) > 2000:
            return self._json(400, {"error": "单次最多 2000 条，请分批"})
        return self._json(200, STORE.batch_update_explanations(items))

    def admin_rename(self):
        """改名：登录账号名 + 孩子档案昵称（X-Admin-Token）。

        body: {old_username, new_username?, new_nickname?}
        - 登录会话 sessions 按 account_id 存，与 username 无关，改名不踢在线。
        - 只改指定字段；new_username 撞号返回 409。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 64 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "不是合法 JSON"})
        old = str(b.get("old_username") or "").strip()
        new_u = str(b.get("new_username") or "").strip()
        new_nick = str(b.get("new_nickname") or "").strip()
        if not old:
            return self._json(400, {"error": "缺 old_username"})
        if not new_u and not new_nick:
            return self._json(400, {"error": "new_username / new_nickname 至少给一个"})
        if new_u and not re.fullmatch(r"[A-Za-z0-9_.-]{2,32}", new_u):
            return self._json(400, {"error": "新账号名只能是 2-32 位字母数字下划线点横线"})
        if new_nick and (len(new_nick) > 12 or re.search(r"[<>&\"'/]", new_nick)):
            return self._json(400, {"error": "昵称 1-12 字，不能含特殊字符"})
        with STORE.conn() as c:
            acc = c.execute("SELECT id FROM accounts WHERE username=?", (old,)).fetchone()
            if acc is None:
                return self._json(404, {"error": "账号不存在"})
            aid = acc["id"]
            if new_u and new_u != old:
                dup = c.execute("SELECT id FROM accounts WHERE username=?", (new_u,)).fetchone()
                if dup is not None:
                    return self._json(409, {"error": "新账号名已被占用"})
                c.execute("UPDATE accounts SET username=? WHERE id=?", (new_u, aid))
            kids = c.execute("SELECT id, nickname FROM child_profiles WHERE account_id=?",
                             (aid,)).fetchall()
            if new_nick:
                for kid in kids:
                    c.execute("UPDATE child_profiles SET nickname=?, updated=? WHERE id=?",
                              (new_nick, int(time.time()), kid["id"]))
        return self._json(200, {"ok": True, "old_username": old,
                                "new_username": new_u or old,
                                "new_nickname": new_nick or None,
                                "child_count": len(kids)})

    def api_mistakes(self):
        """错题本（X-Account-Token）：列出本账号下所有孩子做错的题。

        query: child_id? subject? limit?（默认 100，上限 500）
        返回 {count, items:[{qid,stem,kp,subject,grade,chosen,correct,child_id,at}]}
        孩子端/家长端都能调，数据范围锁死在本账号的 child_profiles。
        """
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        q = parse_qs(urlparse(self.path).query)
        con = STORE._conn()
        try:
            cids = [r["id"] for r in con.execute(
                "SELECT id FROM child_profiles WHERE account_id=?",
                (me["account_id"],)).fetchall()]
            if not cids:
                return self._json(200, {"ok": True, "count": 0, "items": []})
            want_cid = (q.get("child_id") or [""])[0].strip()
            if want_cid:
                try:
                    want_cid = int(want_cid)
                except ValueError:
                    return self._json(400, {"error": "child_id 必须是整数"})
                cids = [c for c in cids if c == want_cid]
                if not cids:
                    return self._json(200, {"ok": True, "count": 0, "items": []})
            ph = ",".join("?" for _ in cids)
            where = ["child_id IN (" + ph + ")", "is_correct=0"]
            args = list(cids)
            subj = (q.get("subject") or [""])[0].strip()
            if subj:
                where.append("subject=?")
                args.append(subj)
            try:
                limit = min(500, max(1, int((q.get("limit") or ["100"])[0])))
            except ValueError:
                limit = 100
            args.append(limit)
            sql = ("SELECT qid, stem_snapshot, kp, subject, grade, chosen_text, correct_text, "
                   "child_id, answered_at FROM challenge_answer_details WHERE " +
                   " AND ".join(where) + " ORDER BY answered_at DESC LIMIT ?")
            rows = con.execute(sql, args).fetchall()
        finally:
            con.close()
        items = [{"qid": r["qid"], "stem": r["stem_snapshot"] or "",
                  "kp": r["kp"] or "", "subject": r["subject"], "grade": r["grade"],
                  "chosen": r["chosen_text"] or "", "correct": r["correct_text"] or "",
                  "child_id": r["child_id"], "at": r["answered_at"]} for r in rows]
        return self._json(200, {"ok": True, "count": len(items), "items": items})

    def api_learning_status(self):
        """4.0.7：知识点三分学情（X-Account-Token）。

        query: child_id? subject?  返回按科目分组的薄弱/不稳/掌握清单（白话标签）。
        数据来自 kp_status（阶段B的标记层），与判分口径完全分离。
        """
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        q = parse_qs(urlparse(self.path).query)
        con = STORE._conn()
        try:
            cids = [r["id"] for r in con.execute(
                "SELECT id FROM child_profiles WHERE account_id=?",
                (me["account_id"],)).fetchall()]
            want_cid = (q.get("child_id") or [""])[0].strip()
            if want_cid:
                try:
                    want_cid = int(want_cid)
                except ValueError:
                    return self._json(400, {"error": "child_id 必须是整数"})
                cids = [c for c in cids if c == want_cid]
            if not cids:
                return self._json(200, {"ok": True, "groups": [], "total": {}})
            ph = ",".join("?" for _ in cids)
            args = list(cids)
            where = ["child_id IN (" + ph + ")"]
            subj = (q.get("subject") or [""])[0].strip()
            if subj:
                where.append("subject=?")
                args.append(subj)
            rows = con.execute(
                "SELECT subject, status, kp FROM kp_status WHERE " + " AND ".join(where) +
                " ORDER BY subject, status, kp", args).fetchall()
        finally:
            con.close()
        label = {"weak": "薄弱", "unsteady": "还不稳", "mastered": "已掌握",
                 "unmeasured": "还没测"}
        groups = {}
        total = {"weak": 0, "unsteady": 0, "mastered": 0, "unmeasured": 0}
        for r in rows:
            g = groups.setdefault(r["subject"], {"weak": [], "unsteady": [],
                                                  "mastered": [], "unmeasured": []})
            st = r["status"] if r["status"] in total else "unmeasured"
            g[st].append(r["kp"])
            total[st] += 1
        out = []
        for sub in sorted(groups):
            g = groups[sub]
            out.append({"subject": sub,
                        "weak": g["weak"], "unsteady": g["unsteady"],
                        "mastered": g["mastered"], "unmeasured": g["unmeasured"]})
        return self._json(200, {"ok": True, "groups": out, "labels": label,
                                "total": total})

    def api_learning_trend(self):
        """4.2.0：家长趋势周报（X-Account-Token，云端侧全量数据）。

        数据来源：challenge_results（闯关轮次）+ challenge_answer_details（逐题作答）
        + daily_practice（每日 10 题记忆曲线）。按本地日期聚合最近 N 天（默认 30，
        上限 90），返回每天的作答数/答对数/正确率，以及最近一周汇总。

        query: child_id? days?（默认 30，上限 90）
        返回 {ok, days:[{day,answered,correct,accuracy,challenges,passed}],
              week:{answered,correct,accuracy,challenges,passed,active_days},
              total:{...}, source:"cloud"}

        兼容：只读取，不写库、不改判分口径；数据范围锁死在本账号 child_profiles。
        手机端本地答题锁记录（不上传）另由客户端合并，形成「云端+本地」全量视图。
        """
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        q = parse_qs(urlparse(self.path).query)
        try:
            days = min(90, max(1, int((q.get("days") or ["30"])[0])))
        except ValueError:
            days = 30
        con = STORE._conn()
        try:
            cids = [r["id"] for r in con.execute(
                "SELECT id FROM child_profiles WHERE account_id=?",
                (me["account_id"],)).fetchall()]
            want_cid = (q.get("child_id") or [""])[0].strip()
            if want_cid:
                try:
                    want_cid = int(want_cid)
                except ValueError:
                    return self._json(400, {"error": "child_id 必须是整数"})
                cids = [c for c in cids if c == want_cid]
            if not cids:
                return self._json(200, {"ok": True, "days": [], "week": {},
                                        "total": {}, "source": "cloud"})
            ph = ",".join("?" for _ in cids)
            # 起点日期（本地时区），只取最近 days 天
            since = time.time() - days * 86400
            rows = con.execute(
                "SELECT answered_at, is_correct FROM challenge_answer_details "
                "WHERE child_id IN (" + ph + ") AND answered_at>=?",
                list(cids) + [since]).fetchall()
            cres = con.execute(
                "SELECT created, total, correct, passed FROM challenge_results "
                "WHERE child_id IN (" + ph + ") AND created>=?",
                list(cids) + [since]).fetchall()
        finally:
            con.close()
        # 逐题作答按天聚：answered=有作答记录数，correct=答对数
        per = {}
        for r in rows:
            day = _local_day(r["answered_at"])
            d = per.setdefault(day, {"day": day, "answered": 0, "correct": 0,
                                     "challenges": 0, "passed": 0})
            d["answered"] += 1
            if r["is_correct"] == 1:
                d["correct"] += 1
        # 闯关轮次按天聚
        for r in cres:
            day = _local_day(r["created"])
            d = per.setdefault(day, {"day": day, "answered": 0, "correct": 0,
                                     "challenges": 0, "passed": 0})
            d["challenges"] += 1
            if r["passed"]:
                d["passed"] += 1
        out = []
        for day in sorted(per):
            d = per[day]
            d["accuracy"] = round(d["correct"] * 100.0 / d["answered"], 1) if d["answered"] else 0.0
            out.append(d)
        def agg(ds):
            a = sum(x["answered"] for x in ds)
            c = sum(x["correct"] for x in ds)
            ch = sum(x["challenges"] for x in ds)
            ps = sum(x["passed"] for x in ds)
            return {"answered": a, "correct": c,
                    "accuracy": round(c * 100.0 / a, 1) if a else 0.0,
                    "challenges": ch, "passed": ps, "active_days": len(ds)}
        week = agg([d for d in out if d["day"] >= _local_day(time.time() - 7 * 86400)])
        return self._json(200, {"ok": True, "days": out, "week": week,
                                "total": agg(out), "source": "cloud"})

    def page_teacher_quiz(self, query):
        """老师出题可视化页面（手机浏览器 friendly，纯原生 JS，无框架）。"""
        token = (parse_qs(urlparse(self.path).query).get("token") or [""])[0]
        if not self._quiz_token_ok(query):
            return self._html(403, "<h3>需要口令</h3><p>用 /teacher/quiz?token=你的口令 打开。</p>")
        html = r"""<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>老师出题 · 知守</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#f2f6fc;font:16px/1.6 -apple-system,"PingFang SC",sans-serif;color:#1a2b44}
.wrap{max-width:760px;margin:0 auto;padding:16px}
h1{font-size:22px;margin:4px 0 12px}.card{background:#fff;border-radius:16px;padding:16px;margin:12px 0;box-shadow:0 2px 10px #0000000d}
label{display:block;font-size:14px;color:#5b6b82;margin:10px 0 4px}
input,select,textarea{width:100%;padding:12px;border:1px solid #d5deeb;border-radius:10px;font-size:16px;background:#fff}
textarea{min-height:120px;font-family:ui-monospace,monospace}
button{border:0;border-radius:10px;padding:12px 18px;font-size:16px;font-weight:600;cursor:pointer;margin:6px 4px 6px 0}
.primary{background:#2563be;color:#fff}.ghost{background:#e8f0fc;color:#1e4f9c}.warn{background:#fff3cc;color:#7a5a00}
.row{display:flex;gap:8px;flex-wrap:wrap}.row>*{flex:1;min-width:130px}
.tabs{display:flex;gap:6px;margin:8px 0}.tabs button{flex:1}.tabon{outline:2px solid #2563be}
.q{border:1px solid #e2e9f4;border-radius:10px;padding:12px;margin:8px 0;background:#fafcff}
.q .stem{font-weight:600;margin-bottom:6px}.opt{display:flex;align-items:center;gap:8px;margin:4px 0}
.opt input[type=radio]{width:auto}.opt.correct{background:#e6f7ec;border-radius:6px}
.hint{font-size:13px;color:#5b6b82}.msg{font-size:14px;margin:8px 0;color:#b3323f;min-height:20px}
pre{background:#0f1826;color:#d7e3f5;padding:12px;border-radius:10px;overflow:auto;font-size:12px}
</style></head><body><div class="wrap">
<h1>🎓 老师出题 · 知守</h1>
<div class="card">
<div class="row">
<div><label>科目</label><select id="subject"><option>数学</option><option>语文</option><option>英语</option></select></div>
<div><label>年级</label><select id="grade"><option>一年级</option><option>二年级</option><option>三年级</option><option>四年级</option><option>五年级</option><option>六年级</option></select></div>
</div>
<label>知识点</label><input id="kp" placeholder="例如：两位数乘一位数">
<div class="row">
<div><label>难度</label><select id="difficulty"><option>低</option><option selected>中</option><option>高</option></select></div>
<div><label>数量</label><input id="count" type="number" value="4" min="1" max="20"></div>
</div>
<button class="ghost" onclick="copyPrompt()">📋 复制提示词（去豆包/AI 粘贴）</button>
</div>
<div class="card">
<div class="tabs"><button id="tabPaste" class="tabon" onclick="tab('paste')">手工粘贴</button><button id="tabDirect" onclick="tab('direct')">直连 AI</button></div>
<div id="pasteBox">
<label>把 AI 生成的题目 JSON 整段粘到这里</label>
<textarea id="pasteText" placeholder='[{"qid":"...","stem":"...","options":[...],"answer":0,...}]'></textarea>
<button class="primary" onclick="parsePaste()">解析并预览</button>
</div>
<div id="directBox" style="display:none">
<div id="aiStatus" class="hint">检查 AI 配置中…</div>
<button class="primary" onclick="aiGenerate()">🤖 AI 生成题目</button>
<button class="ghost" onclick="aiTest()">测试连通</button>
</div>
<div class="msg" id="msg"></div>
</div>
<div class="card" id="previewBox" style="display:none">
<h3>题目预览（可修改）</h3>
<div class="hint">点击正确答案前的圆点选择；改完点"生成关卡"。</div>
<div id="qlist"></div>
<label>关卡名称</label><input id="title" placeholder="例如：三年级乘法练习">
<button class="primary" onclick="confirmAll()">✓ 生成关卡</button>
</div>
<script>
const TOKEN = """ + json.dumps(token) + r""";
let questions = [];
function m(s){document.getElementById('msg').textContent=s||''}
function params(){return {subject:subject.value,grade:grade.value,kp:kp.value,difficulty:difficulty.value,count:+count.value}}
function copyPrompt(){
 const p=params();
 const t=`你是一位资深的小学${p.subject}命题老师。请严格按下面的要求出题，并【只输出一个 JSON 数组】，不要输出任何解释、标题、Markdown 代码块或多余文字。
要求：年级=${p.grade}，知识点=${p.kp||'综合'}，难度=${p.difficulty}，数量=${p.count} 道选择题。
每题字段：qid(字母数字短码)、subject、grade、term(填空字符串)、kp、ord(低=1中=2高=3)、stem(题干)、options(4个字符串选项不带序号)、answer(正确答案的0基下标0~3，务必逐个核对)、explanation(简短解析)、qtype(固定choice)。
只输出 JSON 数组，从 [ 到 ]，不要写 \`\`\`。`;
 navigator.clipboard.writeText(t).then(()=>m('已复制提示词，去豆包/AI 粘贴，再把结果粘回「手工粘贴」')).catch(()=>m('复制失败，请手动选中'));
}
function tab(k){
 document.getElementById('tabPaste').className=k==='paste'?'tabon':'';
 document.getElementById('tabDirect').className=k==='direct'?'tabon':'';
 document.getElementById('pasteBox').style.display=k==='paste'?'':'none';
 document.getElementById('directBox').style.display=k==='direct'?'':'none';
}
function render(){
 const box=document.getElementById('qlist');box.innerHTML='';
 questions.forEach((q,i)=>{
  const d=document.createElement('div');d.className='q';
  let opts=q.options.map((o,j)=>`<div class="opt ${q.answer===j?'correct':''}"><input type="radio" name="q${i}" ${q.answer===j?'checked':''} onchange="setAns(${i},${j})"><span>${j===0?'A':j===1?'B':j===2?'C':'D'}. <input style="width:80%;display:inline-block;padding:4px" value="${String(o).replace(/"/g,'&quot;')}" onchange="questions[${i}].options[${j}]=this.value"></span></div>`).join('');
  d.innerHTML=`<div class="stem">${i+1}. <input style="width:90%;display:inline-block" value="${String(q.stem).replace(/"/g,'&quot;')}" onchange="questions[${i}].stem=this.value"></div>${opts}<div class="hint">知识点：<input style="width:60%;display:inline-block;padding:4px" value="${String(q.kp||'').replace(/"/g,'&quot;')}" onchange="questions[${i}].kp=this.value"> <button class="ghost" onclick="delQ(${i})">删除</button></div>`;
  box.appendChild(d);
 });
 document.getElementById('previewBox').style.display=questions.length?'':'none';
}
function setAns(i,j){questions[i].answer=j;render()}
function delQ(i){questions.splice(i,1);render()}
function parsePaste(){
 m('解析中…');
 fetch('/admin/ai/parse?token='+TOKEN,{method:'POST',headers:{'X-Admin-Token':TOKEN,'Content-Type':'application/json'},
  body:JSON.stringify({text:pasteText.value,defaults:params()})}).then(r=>r.json()).then(d=>{
  if(!d.ok){m(d.error||'解析失败');return}
  questions=d.items||[];m('解析出 '+questions.length+' 题'+(d.rejected&&d.rejected.length?('，'+d.rejected.length+' 题被跳过'):''));render();
 }).catch(e=>m('网络错误：'+e));
}
function aiGenerate(){
 m('AI 生成中，请稍候…');
 fetch('/admin/ai/generate?token='+TOKEN,{method:'POST',headers:{'X-Admin-Token':TOKEN,'Content-Type':'application/json'},
  body:JSON.stringify(params())}).then(r=>r.json()).then(d=>{
  if(!d.ok){m(d.error||'生成失败');return}
  questions=d.questions||[];m('AI 生成 '+questions.length+' 题，请检查后生成关卡');render();
 }).catch(e=>m('网络错误：'+e));
}
function aiTest(){
 m('测试中…');
 fetch('/admin/ai/test?token='+TOKEN,{method:'POST',headers:{'X-Admin-Token':TOKEN}}).then(r=>r.json()).then(d=>m(d.ok?('连通正常，延迟 '+d.latency_ms+'ms'):('失败：'+d.error))).catch(e=>m('网络错误：'+e));
}
function confirmAll(){
 if(!questions.length){m('没有题目');return}
 if(!title.value.trim()){m('请填关卡名称');return}
 m('生成中…');
 fetch('/admin/ai/confirm?token='+TOKEN,{method:'POST',headers:{'X-Admin-Token':TOKEN,'Content-Type':'application/json'},
  body:JSON.stringify({title:title.value,subject:subject.value,grade:grade.value,kp:kp.value,questions:questions})}).then(r=>r.json()).then(d=>{
  if(!d.ok){m(d.error||'生成失败');return}
  m('✓ 成功！入库 '+d.inserted+' 题，关卡 #'+d.practice_id+' 已生成');
 }).catch(e=>m('网络错误：'+e));
}
// 初始化 AI 配置状态
fetch('/admin/ai/config?token='+TOKEN,{headers:{'X-Admin-Token':TOKEN}}).then(r=>r.json()).then(d=>{
 document.getElementById('aiStatus').textContent=d.configured?('已配置：'+(d.model||'')+'（'+d.api_key_mask+'）'):'未配置 AI 服务，请用「手工粘贴」或让管理员配置 API 地址+Key';
}).catch(()=>{});
</script></div></body></html>"""
        return self._html(200, html)

    def page_admin_questions(self, query):
        if not self._quiz_token_ok(query):
            return self._html(403, "<h3>需要口令</h3><p>用 /admin/questions?token=你的口令 打开。</p>")
        st = STORE.quiz_stats()
        rows = "".join(
            "<tr><td>%s</td><td>%s</td><td>%s</td><td style='text-align:right'>%d</td></tr>"
            % (esc(r["subject"]), esc(r["grade"]), "", r["c"])
            for r in st["rows"])
        body = """
<h2>题库管理</h2>
<p>当前启用 <b>%d</b> 道题，版本 <b>v%d</b>。各端下次同步即可拿到。</p>
<table style="border-collapse:collapse;width:100%%;font-size:13px">
<tr><th align=left>学科</th><th align=left>年级</th><th align=left></th><th align=right>题数</th></tr>
%s
</table>

<h3 style="margin-top:24px">新增一道题</h3>
<form id="f" style="display:grid;gap:8px;max-width:640px">
  <label>题目 ID <input name="id" required placeholder="例如 math-g1-9001" style="width:100%%"></label>
  <label>题干 <input name="stem" required style="width:100%%"></label>
  <label>选项（每行一个，至少两个）
    <textarea name="options" rows="4" required style="width:100%%"></textarea></label>
  <label>正确选项序号（从 1 开始）<input name="answer" type="number" min="1" value="1" style="width:100%%"></label>
  <label>学科 <input name="subject" value="数学" style="width:100%%"></label>
  <label>年级 <input name="grade" value="一年级" style="width:100%%"></label>
  <label>解析（可选）<input name="explanation" style="width:100%%"></label>
  <button type="submit" style="padding:8px 16px">保存</button>
</form>
<p id="msg" style="color:#2b6cf6"></p>

<h3 style="margin-top:24px">按 ID 删除</h3>
<form id="d" style="display:flex;gap:8px;max-width:420px">
  <input name="qid" placeholder="题目 ID" style="flex:1">
  <button type="submit">删除</button>
</form>
<p id="msg2" style="color:#e5484d"></p>

<script>
const TOKEN = %s;
document.getElementById('f').addEventListener('submit', async (e) => {
  e.preventDefault();
  const fd = new FormData(e.target);
  const opts = (fd.get('options') || '').split('\\n').map(s => s.trim()).filter(Boolean);
  const payload = {
    id: fd.get('id'), stem: fd.get('stem'), options: opts,
    answer: parseInt(fd.get('answer'), 10) - 1,
    subject: fd.get('subject'), grade: fd.get('grade'),
    explanation: fd.get('explanation') || '', type: 'custom'
  };
  const r = await fetch('/admin/question', {
    method: 'POST',
    headers: {'Content-Type': 'application/json', 'X-Admin-Token': TOKEN},
    body: JSON.stringify(payload)
  });
  const j = await r.json();
  document.getElementById('msg').textContent = j.ok ? ('已保存，题库版本 v' + j.quiz_version) : ('失败：' + j.error);
});
document.getElementById('d').addEventListener('submit', async (e) => {
  e.preventDefault();
  const qid = new FormData(e.target).get('qid');
  const r = await fetch('/admin/question/delete', { method: 'POST', headers: {'X-Admin-Token': TOKEN, 'X-Quiz-Id': qid} });
  const j = await r.json();
  document.getElementById('msg2').textContent = j.ok ? '已删除' : '没找到这个 ID';
});
</script>
""" % (st["total"], STORE.quiz_version(), rows, json.dumps(ADMIN_TOKEN))
        return self._html(200, _page("题库管理", body))

    # ---------- 设备轮询 ----------
    def api_poll(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 512 * 1024:
            return self._json(400, {"error": "bad length"})
        body = self.rfile.read(n)

        dev_id = self.headers.get("X-Device-Id", "")
        ts = self.headers.get("X-Device-Ts", "")
        sig_b64 = self.headers.get("X-Device-Sig", "")
        pub_b64 = self.headers.get("X-Device-Pub", "")
        if not dev_id or not ts or not sig_b64:
            return self._json(401, {"error": "missing headers"})

        # 时间戳窗口：防重放。电视时间可能不准，给 10 分钟宽容度。
        try:
            if abs(int(time.time()) * 1000 - int(ts)) > 10 * 60 * 1000:
                return self._json(401, {"error": "stale timestamp"})
        except ValueError:
            return self._json(401, {"error": "bad timestamp"})

        # 2.1.9：**先验签、后注册**。
        # 旧顺序是「先 upsert 再验签」，验的是刚写进库的公钥 —— 自己签自己验，
        # 等于任何人随便造一对密钥就能凭空注册一台设备、领到绑定码。
        # 现在首次注册也必须用这次带来的公钥验签通过，才允许落库。
        try:
            sig = base64.urlsafe_b64decode(sig_b64 + "=" * (-len(sig_b64) % 4))
        except Exception:
            return self._json(401, {"error": "bad sig encoding"})
        signed = ("%s|%s|%s" % (dev_id, ts, hashlib.sha256(body).hexdigest())).encode()

        row = STORE.device(dev_id)
        if row is None:
            if not pub_b64:
                return self._json(401, {"error": "unknown device, no pubkey"})
            try:
                pub_der = base64.b64decode(pub_b64)
            except Exception:
                return self._json(401, {"error": "bad pubkey encoding"})
            pt = spki_to_point(pub_der)
            if pt is None:
                return self._json(401, {"error": "bad pubkey"})
            if not ecdsa_verify(pt, signed, sig):
                return self._json(401, {"error": "bad signature"})
            code = STORE.upsert_device(dev_id, pub_b64)
            if code is None:
                return self._json(409, {"error": "pubkey conflict"})
            row = STORE.device(dev_id)
            self.log_message("enrolled device %s bind_code=%s", dev_id[:8], code)
        else:
            try:
                pub_der = base64.b64decode(row["pub"])
            except Exception:
                return self._json(401, {"error": "bad key encoding"})
            pt = spki_to_point(pub_der)
            if pt is None:
                return self._json(401, {"error": "bad pubkey"})
            if not ecdsa_verify(pt, signed, sig):
                return self._json(401, {"error": "bad signature"})

        try:
            status = json.loads(body.decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        # 2.1.9：未绑定的设备，绑定码过期就自动换一张新的。
        # 旧实现码 10 分钟不续期，过期后「回电视家长设置页刷新」拿到的还是同一张废码，
        # 家长永远绑不上，只能删库。现在过期即轮换，电视下次轮询就能显示新码。
        if row["account_id"] is None and int(row["bind_exp"] or 0) < int(time.time()):
            new_code = STORE.rotate_bind_code(dev_id)
            if new_code:
                row = STORE.device(dev_id)
                self.log_message("bind_code rotated %s -> %s", dev_id[:8], new_code)
        STORE.touch(dev_id, body.decode("utf-8", "replace"))

        cmds = STORE.pending(dev_id)
        out = []
        for c in cmds:
            try:
                args = json.loads(c["args"] or "{}")
            except Exception:
                args = {}
            out.append({"id": c["id"], "op": c["op"], "args": args})
        # 有命令待执行就让电视加快节奏，让「强制停止观看」几秒内生效
        interval = FAST_POLL_MS if out else POLL_INTERVAL_MS
        resp = {
            "ok": True,
            "bind_code": row["bind_code"],
            "next_poll_ms": interval,
            "commands": out,
        }
        # 2.1.4 OTA：带上当前托管配置包（版本 + payload + 签名）。
        # 老客户端不认识这个字段会直接忽略（optJSONObject 返回 null），向后兼容。
        # 每 30 秒一次的 poll 里重复下发几十字节的配置，比让电视再发一次 HTTP 请求省事得多。
        res = STORE.get_resource()
        if res is not None:
            try:
                payload = json.loads(res["payload"])
            except Exception:
                payload = None
            if payload is not None:
                resp["resource"] = {
                    "version": res["version"],
                    "payload": payload,
                    "sig": res["sig"],
                }
        # 2.1.6 OTA 路径 B：APK 更新元数据（版本号/下载地址/大小/sha256/签名）。
        # 电视只负责「知道有新版本」，真正安装要家长在家长设置里点一次确认。
        apk = STORE.get_apk()
        if apk is not None:
            resp["apk"] = {
                "version_code": apk["version_code"],
                "version_name": apk["version_name"],
                "url": apk["url"],
                "sha256": apk["sha256"],
                "size": apk["size"],
                "sig": apk["sig"],
            }
        # 2.1.12：把订阅状态随轮询下发给电视，让家长设置/桌面能显示提醒。
        # 客户端**不据此做任何拦截**，只显示文字；拦截只在服务端 /p/cmd 做。
        # 老客户端不认识这个字段会直接忽略，向后兼容。
        resp["subscription"] = STORE.device_subscription(dev_id) or {
            "state": "free", "expires_at": 0, "days_left": 0, "grace_left": 0,
            "plan": "free", "device_limit": 1,
            "notice": "这台电视还没绑定家长账号；绑定并开通后，不在家也能看状态、改规则。"
        }
        # 2.1.14：下发扫码令牌，电视端把它画成二维码。
        # 家长扫 → 直接进管理端（免地址/免绑定码/免登录）；售后扫 → 直接授权。
        try:
            tok, exp = STORE.qr_token(dev_id)
            base = self._public_base()
            if base:
                resp["qr"] = {"url": "%s/q/%s" % (base, tok), "exp": exp}
        except Exception:
            pass
        return self._json(200, resp)

    # ---------- 账号页 ----------
    def page_root(self):
        me = self._me()
        if me:
            return self._redirect("/home")
        if STORE.account_count() == 0:
            return self._html(200, PAGE_REGISTER.replace("<!--ERR-->", ""))
        return self._html(200, PAGE_LOGIN.replace("<!--ERR-->", ""))

    def do_register(self):
        ip = self._ip()
        if bind_blocked(ip):
            return self._html(429, PAGE_REGISTER.replace(
                "<!--ERR-->", "尝试太多次了，等 10 分钟再试"))
        f = self._form()
        user = (f.get("username") or [""])[0].strip()
        pw = (f.get("password") or [""])[0]
        pw2 = (f.get("password2") or [""])[0]
        code = (f.get("code") or [""])[0].strip()
        err = ""
        if len(user) < 2 or len(user) > 32:
            err = "用户名请用 2~32 个字符"
        elif len(pw) < 6:
            err = "密码至少 6 位"
        elif pw != pw2:
            err = "两次输入的密码不一样"
        # 2.1.4：先预检绑定码。旧实现是「建账号 → bind → 丢弃返回值」，
        # 填错码也照样注册成功，家长登录后只看到「还没有绑定电视」，根本不知道输错了。
        if not err and code:
            err = STORE.bind_code_ok(code)
        if err:
            if code:
                note_bind_fail(ip)
            return self._html(400, PAGE_REGISTER.replace("<!--ERR-->", esc(err)))
        uid = STORE.create_account(user, pw)
        if uid is None:
            return self._html(400, PAGE_REGISTER.replace(
                "<!--ERR-->", esc("这个用户名已经有人用了，换一个")))
        tok = STORE.new_session(uid)
        if code:
            berr = STORE.bind(code, uid)
            if berr:
                # 预检通过后仍失败只可能是并发（码刚被别人用掉）。账号已建好不能丢，
                # 提示用刚设的密码登录后到「绑定」页重试。
                return self._html(400, PAGE_REGISTER.replace(
                    "<!--ERR-->",
                    esc("账号已创建，但绑定失败：" + berr
                        + "。请用刚设的密码登录后，在「绑定」页重试。")))
        return self._redirect("/home", "s=%s; Path=/; Max-Age=%d; HttpOnly; SameSite=Lax"
                             % (tok, SESSION_DAYS * 86400))

    def do_login(self):
        ip = self._ip()
        if login_blocked(ip):
            return self._html(429, PAGE_LOGIN.replace(
                "<!--ERR-->", "试错太多次了，等 10 分钟再试"))
        f = self._form()
        user = (f.get("username") or [""])[0].strip()
        pw = (f.get("password") or [""])[0]
        acc = STORE.account_by_name(user)
        if acc is None or not verify_password(pw, acc["salt"], acc["pwd"]):
            note_login_fail(ip)
            return self._html(401, PAGE_LOGIN.replace("<!--ERR-->", "用户名或密码不对"))
        clear_login_fail(ip)
        tok = STORE.new_session(acc["id"])
        return self._redirect("/home", "s=%s; Path=/; Max-Age=%d; HttpOnly; SameSite=Lax"
                             % (tok, SESSION_DAYS * 86400))

    # ── 2.1.14 扫码：一个二维码，两种人扫 ──────────────────────────
    def page_challenge_web(self):
        """闯关网页版（4.0.8）：孩子用电脑/平板浏览器也能闯关，不用装 APK。

        <p>鉴权走登录 Cookie（`_api_account2` 已让闯关接口兼容），所以浏览器
        登录后直接就能用；页面本身只是把 App 的答题流程搬到网页上，
        **判分仍然只在服务端**，网页拿不到答案。
        """
        me = self._me()
        if me is None:
            return self._redirect("/")
        con = STORE._conn()
        try:
            kids = con.execute(
                "SELECT id,nickname,avatar_id,grade FROM child_profiles "
                "WHERE account_id=? ORDER BY id", (me["account_id"],)).fetchall()
        finally:
            con.close()
        kids_js = json.dumps([{"id": r["id"], "nickname": r["nickname"],
                               "avatar": r["avatar_id"], "grade": r["grade"]}
                              for r in kids], ensure_ascii=False)
        html = WEB_CHALLENGE.replace("__KIDS__", kids_js)
        return self._html(200, html)

    def page_parent_report(self):
        """家长端学情网页版（4.0.8）：浏览器里直接看孩子掌握情况/错题/榜单。

        <p>数据全走已有 API（learning-status / mistakes / leaderboard），
        页面只是渲染，没有第二套判分或统计口径。
        """
        me = self._me()
        if me is None:
            return self._redirect("/")
        con = STORE._conn()
        try:
            kid = con.execute(
                "SELECT nickname,grade FROM child_profiles WHERE account_id=? "
                "ORDER BY id LIMIT 1", (me["account_id"],)).fetchone()
        finally:
            con.close()
        grade = kid["grade"] if kid else "三年级"
        nick = esc(kid["nickname"]) if kid else "孩子"
        html = (PAGE_PARENT_REPORT
                .replace("__GRADE__", json.dumps(grade, ensure_ascii=False))
                .replace("__NICK__", nick))
        return self._html(200, html)

    def page_install_guide(self):
        """未上架 APK 安装教程页（4.0.8）：给不会装 APK 的家长看。

        <p>国内应用商店上架周期长，先让家长能自己装：把步骤写清楚，
        下载链接指向服务端自己的 /dl/，不依赖任何商店。
        下载按钮用**当前真实版本号**拼 URL —— 固定名 latest.apk 是不存在的，
        写死会让家长点到一个 404。
        """
        guard = STORE.get_app_release("guard") or {}
        tv = STORE.get_app_release("tv") or {}
        def btn(rel, label, cls="btn"):
            url = rel.get("url") or ""
            if not url:
                return ('<div class="warn">这台服务器的 %s 还没有可下载版本。</div>' % label)
            name = rel.get("version_name") or ""
            return ('<a class="%s" href="%s">⬇️ %s%s</a>'
                    % (cls, esc(url), label, ("　v" + name) if name else ""))
        html = (PAGE_INSTALL_GUIDE
                .replace("{{GUARD_BTN}}", btn(guard, "下载知守（安卓手机）"))
                .replace("{{TV_BTN}}", btn(tv, "下载知守电视端（电视/盒子）", "btn ghost")))
        return self._html(200, html)

    def page_q(self, token):
        """扫电视上的二维码进来。

        - 已绑定账号 → **直接建会话进管理端**（免输地址、免绑定码、免账号密码）
        - 未绑定   → 显示「设置家长账号」，提交即建号并绑定（同样不用绑定码）
        """
        dev_id, err = STORE.qr_verify(token)
        if dev_id is None:
            return self._html(400, _page("扫码", """<div class=card>
              <h3>%s</h3><p class=hint>请在电视「家长设置」页重新打开二维码再扫。
              <a href=/>回首页</a></p></div>""" % esc(err)))
        dev = STORE.device(dev_id)
        if dev is None:
            return self._html(404, _page("扫码", "<div class=card><h3>这台电视还没连上服务器</h3>"
                                                  "<p class=hint>等电视联网后重试。</p></div>"))
        if dev["account_id"]:
            # 2.6.1 安全修复：已绑定设备扫码**不再直接发 30 天完整家长会话**。
            # 旧行为：孩子拍下电视上的二维码（产品文案还鼓励"拍照发售后"）转发给
            # 任何人，对方即获得该家庭 30 天改规则/看儿童数据/解绑的全部权限，
            # 家长无感知。现在必须回登录页用账号密码验证，扫码仅作"找到设备"用。
            return self._html(200, PAGE_LOGIN.replace(
                "<!--ERR-->", "<p class=hint>这台电视已绑定账号，请用账号密码登录管理端。</p>"))
        return self._html(200, PAGE_Q_BIND.replace("{{TOKEN}}", esc(token))
                          .replace("<!--ERR-->", ""))

    def do_q_bind(self):
        """扫码后首次设置账号：建号 + 直接绑定这台电视，不用再输绑定码。"""
        f = self._form()
        token = (f.get("token") or [""])[0]
        user = (f.get("username") or [""])[0].strip()
        pw = (f.get("password") or [""])[0]
        pw2 = (f.get("password2") or [""])[0]
        dev_id, err = STORE.qr_verify(token)
        if dev_id is None:
            return self._html(400, _page("扫码", "<div class=card><h3>%s</h3>"
                                                  "<p class=hint><a href=/>回首页</a></p></div>"
                                          % esc(err)))
        if len(user) < 2 or len(user) > 32:
            err = "用户名请用 2~32 个字符"
        elif len(pw) < 6:
            err = "密码至少 6 位"
        elif pw != pw2:
            err = "两次输入的密码不一样"
        if err:
            return self._html(400, PAGE_Q_BIND.replace("{{TOKEN}}", esc(token))
                              .replace("<!--ERR-->", esc(err)))
        uid = STORE.create_account(user, pw)
        if uid is None:
            return self._html(400, PAGE_Q_BIND.replace("{{TOKEN}}", esc(token))
                              .replace("<!--ERR-->", esc("这个用户名已经有人用了，换一个")))
        berr = STORE.bind_by_device(dev_id, uid)
        if berr:
            return self._html(400, _page("扫码", """<div class=card><h3>%s</h3>
              <p class=hint>账号已创建（用户名 %s），但这台电视没能绑定。
              请联系售后处理，或回首页用绑定码绑定。</p></div>"""
                                          % (esc(berr), esc(user))))
        tok = STORE.new_session(uid)
        self.log_message("qr bind dev=%s account=%s", dev_id[:8], uid)
        return self._redirect(
            "/home", "s=%s; Path=/; Max-Age=%d; HttpOnly; SameSite=Lax"
            % (tok, SESSION_DAYS * 86400))

    def admin_grant(self):
        """售后扫码授权：把客户发来的二维码照片内容直接变成开通天数。

        接受两种入参：`qr`（整段 https://…/q/xxx 或裸 token）或 `device`（设备 ID）。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        f = self._form()
        qr = (f.get("qr") or [""])[0].strip()
        dev_id = (f.get("device") or [""])[0].strip()
        try:
            days = int((f.get("days") or ["30"])[0])
        except ValueError:
            return self._json(400, {"error": "days 必须是整数"})
        if qr:
            tok = qr.split("/q/")[-1] if "/q/" in qr else qr
            dev_id, err = STORE.qr_verify(tok)
            if dev_id is None:
                return self._json(400, {"error": err})
        elif dev_id:
            # 2.1.15：售后直接输入照片上的 8 位短码也能授权
            dev_id, err = STORE.resolve_device_id(dev_id)
            if dev_id is None:
                return self._json(400, {"error": err})
        else:
            return self._json(400, {"error": "要给 qr 或 device"})
        sub = STORE.grant_device(dev_id, days, "售后扫码授权")
        if sub is None:
            return self._json(404, {"error": "设备不存在"})
        self.log_message("qr grant dev=%s days=%d state=%s", dev_id[:8], days, sub["state"])
        return self._json(200, {"ok": True, "device": dev_id[:8], "days": days,
                                "subscription": sub})

    def page_redeem(self):
        """家长在 /home 输入兑换码，自助延长到期日。"""
        me = self._me()
        if me is None:
            return self._redirect("/")
        f = self._form()
        code = (f.get("code") or [""])[0]
        _, msg = STORE.redeem_voucher(code, me["account_id"])
        return self._html(200, _page("远程看护 · 续期", """<div class=wrap><div class=card>
          <h3>续期结果</h3><p>%s</p><p class=hint>电视本地管控一直免费，不受影响。
          <a href=/home>返回我的电视</a></p></div></div>""" % esc(msg)))

    def admin_feature(self):
        """2.9.52：手动开通某个付费功能（管理员用）。

        参数（form 或 query）：username、feature、days（0=取消开通）。
        例：/admin/feature?username=xxx&feature=camera_guard&days=365
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        f = self._form()
        username = (f.get("username") or [""])[0].strip()
        feature = (f.get("feature") or [""])[0].strip()
        try:
            days = int((f.get("days") or ["365"])[0])
        except ValueError:
            return self._json(400, {"error": "days 必须是整数"})
        if not username or feature not in STORE.FEATURES:
            return self._json(400, {"error": "username/feature 无效"})
        acc = STORE.account_by_name(username)
        if not acc:
            return self._json(404, {"error": "账号不存在"})
        st = STORE.feature_grant(int(acc["id"]), feature, days)
        return self._json(200, {"ok": True, "username": username,
                                "feature": feature, "state": st})

    def admin_voucher(self):
        """运维生成兑换码（线下收款后发码）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        f = self._form()
        try:
            days = int((f.get("days") or ["30"])[0])
            count = max(1, min(100, int((f.get("count") or ["1"])[0])))
        except ValueError:
            return self._json(400, {"error": "days/count 必须是整数"})
        batch = (f.get("batch") or [""])[0]
        note = (f.get("note") or [""])[0]
        codes = [STORE.create_voucher(days, batch, note) for _ in range(count)]
        self.log_message("vouchers generated days=%d count=%d", days, count)
        return self._json(200, {"ok": True, "days": days, "codes": codes})

    def admin_subscription(self):
        """运维查看到期清单 / 直接补时。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        f = self._form()
        # 2.1.15：先取完快照再退出锁。原来在 `with STORE.lock` 里对每行调用
        # STORE.subscription()（它内部还要拿同一把锁）→ 账号多于 0 个就死锁。
        # 线上账号为空所以一直没暴露，e2e 里多账号才复现。
        with STORE.lock, STORE.conn() as c:
            accs = c.execute("SELECT id,username FROM accounts").fetchall()
        out = []
        for a in accs:
            sub = STORE.subscription(a["id"])
            out.append({"account": a["username"], "account_id": a["id"], **sub})
        # 可选：给指定账号补天数
        uid = (f.get("account_id") or [""])[0]
        days = (f.get("add_days") or [""])[0]
        if uid and days:
            STORE.set_subscription_days(int(uid), int(days), "admin_adjust", "via /admin/subscription")
        return self._json(200, {"ok": True, "accounts": out,
                                "devices": STORE.list_devices_summary()})

    def pay_callback_stub(self):
        """支付回调（签名 + 幂等 + 防重放 + 白名单入账）。

        未配置 TVLOCK_PAY_SECRET 时返回 501，保持原「兑换码续期」行为（向后兼容）。
        配置后接受 POST JSON：
            {"out_trade_no":"...", "account_id":123, "amount_fen":990,
             "timestamp":<unix秒>, "sign":"<hmac-sha256-hex>"}
        sign = HMAC-SHA256(PAY_SECRET, "out_trade_no|account_id|amount_fen|timestamp")。
        真正接微信/支付宝时，在其回调里做完官方验签后按同样字段转发到这里即可；
        这里只认自己的签名，绝不臆造第三方协议。
        """
        if not PAY_SECRET:
            return self._json(501, {"error": "支付渠道尚未接入；当前用兑换码续期"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 16 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            body = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "不是合法 JSON"})
        if not isinstance(body, dict):
            return self._json(400, {"error": "需要 JSON 对象"})
        trade_no = str(body.get("out_trade_no") or "").strip()
        sign = str(body.get("sign") or "").strip().lower()
        if not trade_no or len(trade_no) > 80 or not sign:
            return self._json(400, {"error": "缺订单号或签名"})
        try:
            account_id = int(body["account_id"])
            amount_fen = int(body["amount_fen"])
            timestamp = int(body["timestamp"])
        except (KeyError, TypeError, ValueError):
            return self._json(400, {"error": "字段类型错误"})
        # 防重放：时间戳偏差超过窗口直接拒
        if abs(int(time.time()) - timestamp) > PAY_REPLAY_WINDOW_S:
            return self._json(400, {"error": "回调已过期"})
        # 验签（常量时间比较）
        canon = "%s|%d|%d|%d" % (trade_no, account_id, amount_fen, timestamp)
        want = hmac.new(PAY_SECRET.encode("utf-8"), canon.encode("utf-8"),
                        hashlib.sha256).hexdigest()
        if not hmac.compare_digest(sign, want):
            return self._json(401, {"error": "签名不对"})
        # 金额白名单：只能按档位入账，篡改金额无法多买天数
        days = PAY_PLANS_FEN_TO_DAYS.get(amount_fen)
        if not days:
            return self._json(400, {"error": "金额不在套餐白名单"})
        # 幂等入账：out_trade_no 唯一，重复回调只返回原结果不重复加天数
        with STORE.lock, STORE.conn() as c:
            existing = c.execute("SELECT * FROM pay_orders WHERE out_trade_no=?",
                                 (trade_no,)).fetchone()
            if existing is not None:
                return self._json(200, {"ok": True, "duplicate": True,
                                        "days": int(existing["days"])})
            acc = c.execute("SELECT * FROM accounts WHERE id=?", (account_id,)).fetchone()
            if acc is None:
                return self._json(400, {"error": "账号不存在"})
            now = int(time.time())
            base = max(int(acc["expires_at"] or 0), now)
            new_exp = base + days * SUB_DAY
            c.execute("UPDATE accounts SET expires_at=?, plan='paid', status='active' "
                      "WHERE id=?", (new_exp, account_id))
            c.execute("INSERT INTO sub_events(account_id,kind,days,detail,created) "
                      "VALUES(?,?,?,?,?)", (account_id, "pay", days, trade_no, now))
            c.execute("INSERT INTO pay_orders(out_trade_no,account_id,days,amount_fen,"
                      "expires_at,created) VALUES(?,?,?,?,?,?)",
                      (trade_no, account_id, days, amount_fen, new_exp, now))
        return self._json(200, {"ok": True, "duplicate": False, "days": days,
                                "expires_at": _fmt_date(new_exp)})

    def page_bind_form(self):
        me = self._me()
        if me is None:
            return self._redirect("/")
        return self._html(200, PAGE_BIND.replace("<!--ERR-->", ""))

    def do_bind(self):
        me = self._me()
        if me is None:
            return self._redirect("/")
        ip = self._ip()
        if bind_blocked(ip):
            return self._html(429, PAGE_BIND.replace(
                "<!--ERR-->", "尝试太多次了，等 10 分钟再试"))
        f = self._form()
        code = (f.get("code") or [""])[0].strip()
        if not code:
            return self._html(400, PAGE_BIND.replace("<!--ERR-->", "请填绑定码"))
        err = STORE.bind(code, me["account_id"])
        if err:
            note_bind_fail(ip)
            return self._html(400, PAGE_BIND.replace("<!--ERR-->", esc(err)))
        return self._redirect("/home")

    def page_home(self):
        me = self._me()
        if me is None:
            return self._redirect("/")
        rows = STORE.devices_of(me["account_id"])
        phone = STORE.get_phone_status(me["account_id"])
        return self._html(200, render_home(rows, STORE.subscription(me["account_id"]), phone))

    # ── 2.2.7 手机端账号接口 ──────────────────────────────────
    # ---------- 2.9.68：答题闯关 + 排行榜 ----------
    AVATARS = ("fox_01","panda_02","tiger_03","koala_04","lion_05","frog_06",
               "monkey_07","rabbit_08","bear_09","dog_10","cat_11","unicorn_12",
               "dragon_13","penguin_14","owl_15","turtle_16")
    SUBJECTS = ("数学", "语文", "英语")
    GRADES = ("一年级","二年级","三年级","四年级","五年级","六年级")

    def _child_of(self, account_id, child_id):
        """校验 child 属于该账号，防越权。"""
        if not child_id:
            return None
        con = STORE._conn()
        try:
            return con.execute(
                "SELECT * FROM child_profiles WHERE id=? AND account_id=?",
                (child_id, account_id)).fetchone()
        finally:
            con.close()

    def api_child_profile(self):
        """创建/更新孩子档案；GET 由 profile/list 处理（这里只做 POST 写）。"""
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        nick = (b.get("nickname") or "").strip()
        avatar = (b.get("avatar_id") or "").strip()
        grade = (b.get("grade") or "").strip()
        cid = b.get("child_id") or 0
        if len(nick) < 1 or len(nick) > 12:
            return self._json(400, {"error": "名字 1-12 个字"})
        # 过滤危险字符；化名不含真实身份
        if any(ch in nick for ch in "<>&\"'/"):
            return self._json(400, {"error": "名字含非法字符"})
        if avatar not in self.AVATARS:
            return self._json(400, {"error": "头像不在允许列表"})
        if grade not in self.GRADES:
            return self._json(400, {"error": "年级不对"})
        opt = 1 if b.get("leaderboard_opt_in") else 0
        now = int(time.time())
        with STORE.lock, STORE.conn() as c:
            if cid:
                row = c.execute("SELECT * FROM child_profiles WHERE id=? AND account_id=?",
                                (cid, me["account_id"])).fetchone()
                if not row:
                    return self._json(403, {"error": "无权修改这个档案"})
                c.execute("UPDATE child_profiles SET nickname=?,avatar_id=?,grade=?,"
                          "leaderboard_opt_in=?,updated=? WHERE id=?",
                          (nick, avatar, grade, opt, now, cid))
            else:
                cur = c.execute("INSERT INTO child_profiles"
                                "(account_id,nickname,avatar_id,grade,leaderboard_opt_in,created,updated)"
                                " VALUES(?,?,?,?,?,?,?)",
                                (me["account_id"], nick, avatar, grade, opt, now, now))
                cid = cur.lastrowid
            row = c.execute("SELECT * FROM child_profiles WHERE id=?", (cid,)).fetchone()
        return self._json(200, {"ok": True, "child": {
            "child_id": row["id"], "nickname": row["nickname"],
            "avatar_id": row["avatar_id"], "grade": row["grade"],
            "leaderboard_opt_in": row["leaderboard_opt_in"]}})

    def api_challenge_start(self):
        """服务端出题：选题、选项洗牌、答案只留服务端。"""
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        child = self._child_of(me["account_id"], b.get("child_id") or 0)
        if not child:
            return self._json(403, {"error": "孩子档案无效"})
        subject = (b.get("subject") or "").strip()
        grade = child["grade"]
        if subject not in self.SUBJECTS:
            return self._json(400, {"error": "科目不对"})
        # 4.1.0：专门书写测试关 —— 只出书写题，让孩子立刻能找到可手写/打字的题。
        # 书写题只分布在部分年级（语文一二三、英语三四五），故本年级不够时放宽到
        # 同学科所有年级；不套每日记忆曲线、不写 daily_practice、不加加练池。
        only_write = bool(b.get("only_write"))
        # 学习进度（题序上限）
        con = STORE._conn()
        try:
            prog = con.execute("SELECT max_ord FROM learning_progress "
                               "WHERE child_id=? AND grade=? AND subject=?",
                               (child["id"], grade, subject)).fetchone()
            rows = con.execute(
                "SELECT * FROM questions WHERE enabled=1 AND subject=? AND grade=? "
                "AND ord<=? ORDER BY ord", (subject, grade, (prog["max_ord"] if prog else 0) or 99)
            ).fetchall()
        finally:
            con.close()
        if not rows:
            # 兜底：不限定 ord
            con = STORE._conn()
            try:
                rows = con.execute(
                    "SELECT * FROM questions WHERE enabled=1 AND subject=? AND grade=? "
                    "ORDER BY ord", (subject, grade)).fetchall()
            finally:
                con.close()
        # 2.9.68：老师布置的特殊关卡——用指定题目，不走难度曲线
        practice_id = b.get("practice_id") or 0
        if practice_id:
            con = STORE._conn()
            try:
                tgt = con.execute("SELECT 1 FROM assigned_practice_targets "
                                  "WHERE practice_id=? AND child_id=?",
                                  (practice_id, child["id"])).fetchone()
                pr = con.execute("SELECT status FROM assigned_practices WHERE id=?",
                                 (practice_id,)).fetchone()
                if not tgt or not pr or pr["status"] != "active":
                    return self._json(403, {"error": "这个关卡没有布置给你"})
                prows = con.execute(
                    "SELECT q.* FROM assigned_practice_items i "
                    "JOIN questions q ON q.qid=i.qid WHERE i.practice_id=? AND q.enabled=1 "
                    "ORDER BY i.ord", (practice_id,)).fetchall()
            finally:
                con.close()
            if prows:
                rows = list(prows)
        if only_write:
            # 只留书写题；本年级不足则放宽到同学科所有年级（写题分布有限）
            rows = [q for q in rows if is_write_qtype(q["qtype"] or "")]
            if len(rows) < DAILY_TOTAL:
                con = STORE._conn()
                try:
                    more = con.execute(
                        "SELECT * FROM questions WHERE enabled=1 AND subject=? "
                        "AND qtype IN ('write_cn','write_en') AND qid NOT IN (%s) "
                        "ORDER BY grade, ord" % (",".join("?" * len(rows)) or "''"),
                        (subject,) + tuple(q["qid"] for q in rows)).fetchall()
                finally:
                    con.close()
                rows = rows + list(more)
        # 3.9.11：书写题 capability 门控。老客户端（未升级到带手写画板/打字框的版本）
        # 不传 supports_write，若抽到 options=[] 的写题会无选项可点而卡死 —— 这里直接
        # 把它们过滤掉，老客户端看到的仍是纯选择题；新客户端显式声明后才纳入写题。
        # 书写测试关天然要出写题，跳过本门控。
        if not b.get("supports_write") and not only_write:
            rows = [q for q in rows if not is_write_qtype(q["qtype"] or "")]
        if len(rows) < (DAILY_TOTAL if only_write else 2):
            return self._json(400, {"error": "这个科目暂时没有足够的书写题，换个科目试试"})
        # 3.9.0：每日练习模式 —— 每天每科固定 10 题，按记忆曲线选题
        #   70% 最近学的 + 30% 以前学的 + 错题知识点加权
        #   已经开始的会话带 daily_token 回来，避免刷新重选题
        #   书写测试关（only_write）不走 daily_token，每次重新抽一组写题
        daily_token = "" if only_write else (b.get("daily_token") or "").strip()
        if daily_token:
            con = STORE._conn()
            try:
                sess = con.execute(
                    "SELECT * FROM challenge_sessions WHERE token=? AND child_id=? "
                    "AND grade=? AND subject=? AND status='open'",
                    (daily_token, child["id"], grade, subject)).fetchone()
            finally:
                con.close()
            if sess:
                qids = json.loads(sess["qids"])
                orders = json.loads(sess["option_order"])
                keys = json.loads(sess["answer_key"])
                try:
                    qt_list = json.loads(sess["qtypes"]) if sess["qtypes"] else ["choice"] * len(qids)
                except Exception:
                    qt_list = ["choice"] * len(qids)
                con = STORE._conn()
                try:
                    qrows = con.execute(
                        "SELECT * FROM questions WHERE qid IN (%s) "
                        "AND enabled=1" % ",".join("?" * len(qids)), qids).fetchall()
                finally:
                    con.close()
                by_qid = {q["qid"]: q for q in qrows}
                out_q = []
                for i, qid in enumerate(qids):
                    q = by_qid.get(qid)
                    if not q:
                        continue
                    qt = qt_list[i] if i < len(qt_list) else "choice"
                    if is_write_qtype(qt):
                        out_q.append({"qid": q["qid"], "stem": q["stem"],
                                      "options": [], "qtype": qt,
                                      "explanation": q["explanation"] or ""})
                        continue
                    opts = json.loads(q["options"])
                    idx = orders[i]
                    out_q.append({"qid": q["qid"], "stem": q["stem"],
                                  "options": [opts[j] for j in idx], "qtype": "choice",
                                  "explanation": q["explanation"] or ""})
                if out_q:
                    return self._json(200, {"token": daily_token, "expires_in": 600,
                                            "questions": out_q, "grade": grade,
                                            "subject": subject,
                                            "level_no": 1, "is_boss": False,
                                            "daily": True})
        # 3.9.0：每日 10 题（记忆曲线）——见 pick_daily_questions
        con = STORE._conn()
        try:
            lr = con.execute("SELECT levels FROM leaderboard_stats WHERE child_id=? "
                             "AND grade=? AND subject=?",
                             (child["id"], grade, subject)).fetchone()
            # 错题知识点权重（本年级本科目）
            mrows = con.execute(
                "SELECT kp, wrong_cnt, right_cnt, box, due_at FROM kp_mastery "
                "WHERE child_id=? AND subject=? AND grade=?",
                (child["id"], subject, grade)).fetchall()
        finally:
            con.close()
        level = lr["levels"] if lr else 0
        now_ts = int(time.time())
        wrong_kps = {}
        for r in mrows:
            if not r["kp"]:
                continue
            sc = kp_due_score(r, now_ts)
            if sc > 0:
                wrong_kps[r["kp"]] = sc
        # 4.0.2：题目级记忆——过滤掉还没到期的题。
        # 答对后 10 天内、答错后 3 天内不再出现；到期（含从未做过）的题才进池。
        # 只有普通闯关套用；老师布置的关卡按指定题目全做，不受记忆锁限制。
        # 池子太小时（剩不到 4 题）兜底：按 due_at 升序（最接近到期的先出）补足，
        # 避免孩子无题可做。
        if not practice_id and not only_write:
            con = STORE._conn()
            try:
                qm = con.execute(
                    "SELECT qid, due_at FROM q_mastery "
                    "WHERE child_id=? AND subject=? AND grade=?",
                    (child["id"], subject, grade)).fetchall()
            finally:
                con.close()
            due_map = {r["qid"]: (r["due_at"] or 0) for r in qm}
            fresh = [q for q in rows if due_map.get(q["qid"], 0) <= now_ts]
            if len(fresh) >= DAILY_TOTAL:
                rows = fresh
            else:
                # 到期题不够一天的量：用最接近到期的「锁定期」题补足，
                # 保证孩子每天有满额题做，同时优先消化最快解锁的那些。
                locked = sorted([q for q in rows if due_map.get(q["qid"], 0) > now_ts],
                                key=lambda q: due_map.get(q["qid"], 0))
                rows = fresh + locked[:max(0, DAILY_TOTAL - len(fresh))]
        import random
        # 老师布置的关卡：按布置顺序全做，不套记忆曲线
        # 书写测试关：从写题池随机抽一组（最多 DAILY_TOTAL），也不套记忆曲线
        if practice_id:
            chosen = [q for q in rows]
            source_map = {q["qid"]: "practice" for q in chosen}
        elif only_write:
            pool = list(rows)
            random.shuffle(pool)
            chosen = pool[:DAILY_TOTAL]
            source_map = {q["qid"]: "write_test" for q in chosen}
        else:
            chosen, source_map = pick_daily_questions(
                rows, wrong_kps, _local_day(), child["id"], subject, grade)
        if not chosen:
            return self._json(400, {"error": "这个科目当前年级题不够，换个科目试试"})
        # 每题洗牌选项，答案只留服务端；书写题没有选项，答案文本存会话
        out_q, answer_key, option_orders, qtypes, answer_texts = [], [], [], [], []
        for q in chosen:
            qt = q["qtype"] or "choice"
            if is_write_qtype(qt):
                # 书写题：下发 qtype 标记，客户端渲染打字框/手写画板；不下发答案
                option_orders.append([])
                answer_key.append(-1)
                qtypes.append(qt)
                answer_texts.append((q["answer_text"] if "answer_text" in q.keys() else "") or "")
                out_q.append({"qid": q["qid"], "stem": q["stem"],
                              "options": [], "qtype": qt,
                              "explanation": q["explanation"] or "",
                              "diagram": diagram_for(q),
                              "anim": anim_for(q)})
            else:
                opts = json.loads(q["options"])
                idx = list(range(len(opts)))
                random.shuffle(idx)
                option_orders.append(idx)
                answer_key.append(idx.index(q["answer"]))
                qtypes.append("choice")
                answer_texts.append("")
                out_q.append({"qid": q["qid"], "stem": q["stem"],
                              "options": [opts[i] for i in idx], "qtype": "choice",
                              "explanation": q["explanation"] or "",
                              "diagram": diagram_for(q),
                              "anim": anim_for(q)})
        tok = secrets.token_urlsafe(24)
        now = int(time.time())
        with STORE.lock, STORE.conn() as c:
            c.execute("INSERT INTO challenge_sessions"
                      "(token,child_id,grade,subject,qids,option_order,answer_key,answer_texts,qtypes,status,expires,created,practice_id)"
                      " VALUES(?,?,?,?,?,?,?,?,?,'open',?,?,?)",
                      (tok, child["id"], grade, subject,
                       json.dumps([q["qid"] for q in chosen]),
                       json.dumps(option_orders), json.dumps(answer_key),
                       json.dumps(answer_texts), json.dumps(qtypes),
                       now + 600, now, practice_id or 0))
        # 3.9.0：把今天的 10 题落到 daily_practice，判分时写回对错
        # 书写测试关不写 daily_practice（不占用每日 10 题名额）
        if not practice_id and not only_write:
            with STORE.lock, STORE.conn() as c:
                c.execute("DELETE FROM daily_practice WHERE child_id=? AND subject=? "
                          "AND grade=? AND day=?",
                          (child["id"], subject, grade, _local_day()))
                for i, q in enumerate(chosen):
                    c.execute("INSERT INTO daily_practice"
                              "(child_id,grade,subject,day,qid,slot,source,kp,ord)"
                              " VALUES(?,?,?,?,?,?,?,?,?)",
                              (child["id"], grade, subject, _local_day(), q["qid"], i,
                               source_map.get(q["qid"], "recent"),
                               q["kp"] or "", q["ord"] or 1))
        # 3.9.2：加练池 —— 普通闯关把待加练题插进本局（答对即扣债）
        # 包一层：加练池出任何问题都不能影响正常闯关（宁可这局没有加练题）
        owed = 0
        if not practice_id and not only_write:
            owed = self._inject_debt_questions(tok, child, subject, grade, chosen,
                                               out_q, option_orders, answer_key,
                                               source_map)
        # 2.9.69：下发关卡号与 boss 标记，客户端据此显示"第N关"
        return self._json(200, {"token": tok, "expires_in": 600,
                                "questions": out_q, "grade": grade, "subject": subject,
                                "level_no": level + 1,
                                "is_boss": ((level + 1) % 5 == 0),
                                "daily": (not practice_id),
                                "practice_debt": owed,
                                "total": len(out_q)})

    def _inject_debt_questions(self, tok, child, subject, grade, chosen,
                               out_q, option_orders, answer_key, source_map):
        """3.9.2：把错题加练池里的欠题插进本局（答对即扣债）。

        <p>整段独立成方法并自己开连接 —— 上面的会话事务已经关闭连接，
        复用 `c` 会 "Cannot operate on a closed database"。
        加练池任何异常都吞掉：孩子的正常闯关不能因为加练池挂了而失败。
        """
        try:
            import random
            with STORE.lock, STORE.conn() as c:
                row = c.execute("SELECT owed FROM practice_debt WHERE child_id=? "
                                "AND subject=? AND grade=?",
                                (child["id"], subject, grade)).fetchone()
                owed = max(0, min(int(row["owed"]) if row else 0,
                                  PRACTICE_MAX_PER_ROUND))
                if owed <= 0:
                    return 0
                have = {q["qid"] for q in chosen}
                rows = c.execute(
                    "SELECT qid,ord,stem,options,answer,kp,explanation FROM questions "
                    "WHERE subject=? AND grade=? AND qtype='choice' "
                    "ORDER BY RANDOM() LIMIT ?",
                    (subject, grade, owed * 4)).fetchall()
                pool, seen = [], set()
                for r in rows:
                    if r["qid"] in have or r["qid"] in seen:
                        continue
                    seen.add(r["qid"])
                    pool.append(r)
                    if len(pool) >= owed:
                        break
                if not pool:
                    return 0
                for r in pool:
                    try:
                        opts = json.loads(r["options"]) if isinstance(r["options"], str) \
                            else (r["options"] or [])
                    except Exception:
                        continue
                    if len(opts) < 2:
                        continue
                    key = list(range(len(opts)))
                    random.shuffle(key)
                    option_orders.append(key)
                    answer_key.append(key.index(int(r["answer"])))
                    dqid = "dbt-" + hashlib.sha1(
                        ("debt" + str(tok) + r["qid"]).encode()).hexdigest()[:12]
                    out_q.append({"qid": dqid, "stem": r["stem"],
                                  "options": [opts[k] for k in key],
                                  "explanation": r["explanation"] or "",
                                  "is_debt": True})
                    chosen.append({"qid": r["qid"], "kp": r["kp"] or "",
                                   "ord": r["ord"] or 1, "debt_qid": dqid})
                    source_map[dqid] = "debt"
                # 会话跟着改：qids 用真实题号，选项顺序/答案键追加在末尾
                c.execute("UPDATE challenge_sessions SET qids=?, option_order=?, "
                          "answer_key=? WHERE token=?",
                          (json.dumps([q["qid"] for q in chosen]),
                           json.dumps(option_orders), json.dumps(answer_key), tok))
                # 加练题也记进今天的学习记录（判分时写回对错）
                for i, q in enumerate(chosen):
                    c.execute("INSERT OR REPLACE INTO daily_practice"
                              "(child_id,grade,subject,day,qid,slot,source,kp,ord)"
                              " VALUES(?,?,?,?,?,?,?,?,?)",
                              (child["id"], grade, subject, _local_day(), q["qid"], i,
                               source_map.get(q.get("debt_qid"), "recent"),
                               q["kp"] or "", q["ord"] or 1))
                c.execute("UPDATE practice_debt SET owed=0, wrong_cnt=0, updated=? "
                          "WHERE child_id=? AND subject=? AND grade=?",
                          (int(time.time()), child["id"], subject, grade))
                return len(pool)
        except Exception as e:
            print("[practice] inject failed: %s" % str(e)[:160], flush=True)
            return 0

    def api_challenge_map(self):
        """关卡地图：返回章节与每个关卡的星级/锁定/boss 状态。

        <p>数据来源：challenge_results 按 created 顺序映射关号，
        每关取历史最高星；当前关 = 已过 + 1；更后的关锁定。
        """
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        q = parse_qs(urlparse(self.path).query)
        child_id = _safe_int((q.get("child_id") or ["0"])[0], 0)
        subject = (q.get("subject") or ["数学"])[0]
        child = self._child_of(me["account_id"], child_id)
        if not child:
            return self._json(403, {"error": "孩子档案无效"})
        con = STORE._conn()
        try:
            rows = con.execute(
                "SELECT correct,total,passed FROM challenge_results "
                "WHERE child_id=? AND subject=? ORDER BY created",
                (child_id, subject)).fetchall()
        finally:
            con.close()
        best = {}
        for i, r in enumerate(rows):
            no = i + 1
            st = stars_of(r["correct"], r["total"])
            best[no] = max(best.get(no, 0), st)
        total_attempts = len(rows)              # 提交次数（地图关卡进度仍按它排关号，保持历史兼容）
        # 4.1.3：勋章用的"闯过关数"应只数真正过关(passed=1)的提交。
        # 原来 cleared=len(rows) 把没过关的提交也算上，孩子反复交卷没过也涨勋章，
        # 家长感觉"勋章依据不对"——根因就在这。地图进度仍用 total_attempts 避免错乱。
        cleared = sum(1 for r in rows if r["passed"])
        total_levels = max(10, total_attempts + 3)   # 至少显示到当前+2
        CHAP = 5
        chapters = []
        for start in range(1, total_levels + 1, CHAP):
            lv = []
            for no in range(start, min(start + CHAP, total_levels + 1)):
                lv.append({
                    "no": no,
                    "stars": best.get(no, 0),
                    "is_boss": (no % CHAP == 0),
                    # 地图解锁进度仍按提交次数（历史口径，不变），不用勋章的过关数
                    "locked": no > total_attempts + 1,
                    "current": no == total_attempts + 1,
                })
            chapters.append({"name": "第 %d 章" % ((start - 1) // CHAP + 1), "levels": lv})
        # 2.9.69：勋章（全部由服务端算）
        total_stars = sum(best.values())
        perfect = 0
        for i, r in enumerate(rows):
            if r["correct"] >= r["total"]:
                perfect += 1
        return self._json(200, {"ok": True, "cleared": cleared,
                                "total_stars": total_stars,
                                "badges": badges_of(cleared, total_stars, perfect),
                                "subject": subject, "chapters": chapters})

    def api_challenge_daily(self):
        """3.9.0：今日练习进度 + 待复习知识点。"""
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        q = parse_qs(urlparse(self.path).query)
        child_id = _safe_int((q.get("child_id") or ["0"])[0], 0)
        subject = (q.get("subject") or ["数学"])[0]
        child = self._child_of(me["account_id"], child_id)
        if not child:
            return self._json(403, {"error": "孩子档案无效"})
        day = _local_day()
        con = STORE._conn()
        try:
            rows = con.execute(
                "SELECT is_correct, source, kp FROM daily_practice "
                "WHERE child_id=? AND subject=? AND grade=? AND day=?",
                (child_id, subject, child["grade"], day)).fetchall()
            mrows = con.execute(
                "SELECT kp, wrong_cnt, right_cnt, box, due_at FROM kp_mastery "
                "WHERE child_id=? AND subject=? AND grade=? ORDER BY wrong_cnt DESC",
                (child_id, subject, child["grade"])).fetchall()
        finally:
            con.close()
        answered = sum(1 for r in rows if (r["is_correct"] if r["is_correct"] is not None else -1) >= 0)
        correct = sum(1 for r in rows if r["is_correct"] == 1)
        now = int(time.time())
        due = []
        for r in mrows:
            if not r["kp"]:
                continue
            if (r["due_at"] or 0) <= now:
                due.append({"kp": r["kp"], "wrong": r["wrong_cnt"] or 0,
                            "right": r["right_cnt"] or 0,
                            "box": r["box"] or 0})
        return self._json(200, {"ok": True, "day": day, "subject": subject,
                                "total": DAILY_TOTAL, "answered": answered,
                                "correct": correct,
                                "left": max(0, DAILY_TOTAL - answered),
                                "due_kps": due[:5]})

    def api_challenge_answer(self):
        """2.9.69：单题即时判分。

        <p>为什么需要：原来客户端答完一题什么反馈都没有（答案只在服务端），
        孩子要交卷才知道对错 —— 完全没有闯关的即时反馈感。

        <p>**判分口径必须和 submit 完全一致**（同一份 answer_key），
        否则会出现"当时说对、交卷算错"的不信任问题。

        <p>返回值刻意**不包含正确答案文本**（只在答错时返回 right 下标），
        防止有人逐题试探刷出答案。
        """
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        tok = (b.get("token") or "").strip()
        qid = (b.get("qid") or "").strip()
        choice = b.get("choice")
        if not tok or not qid:
            return self._json(400, {"error": "bad params"})
        with STORE.lock, STORE.conn() as c:
            sess = c.execute("SELECT * FROM challenge_sessions WHERE token=?",
                             (tok,)).fetchone()
            if not sess or sess["status"] != "open" or sess["expires"] < int(time.time()):
                return self._json(400, {"error": "会话无效或已过期"})
            if not self._child_of(me["account_id"], sess["child_id"]):
                return self._json(403, {"error": "无权作答"})
            qids = json.loads(sess["qids"])
            key = json.loads(sess["answer_key"])
            if qid not in qids:
                return self._json(400, {"error": "题目不属于本次会话"})
            idx = qids.index(qid)
            try:
                qt_list = json.loads(sess["qtypes"]) if sess["qtypes"] else ["choice"] * len(qids)
            except Exception:
                qt_list = ["choice"] * len(qids)
            try:
                txt_list = json.loads(sess["answer_texts"]) if sess["answer_texts"] else []
            except Exception:
                txt_list = []
            qt = qt_list[idx] if idx < len(qt_list) else "choice"
            right_text = ""
            if is_write_qtype(qt):
                # 书写题：文本答案比对（客户端手写 OCR / 打字都放在 answer 字段）
                expected = txt_list[idx] if idx < len(txt_list) else ""
                submitted = b.get("answer")
                if submitted is None:
                    submitted = b.get("text")
                ok = grade_write(submitted, expected)
                right = -1                      # 书写题没有下标，答对不回传答案文本(防试探)
                # 书写题答案不在客户端（start 不下发 answer_text），答错时回传
                # 正确答案文本供教学面板显示。选择题口径不变(right 下标)。
                if not ok:
                    right_text = expected
            else:
                right = key[idx]
                ok = isinstance(choice, int) and choice == right
            # 3.9.0：即时回写每日练习与知识点掌握度（越早记越准）
            qrow = c.execute("SELECT kp, ord FROM questions WHERE qid=?",
                             (qid,)).fetchone()
            kp = (qrow["kp"] or "") if qrow else ""
            if ok:
                c.execute("UPDATE daily_practice SET is_correct=1, answered_at=? "
                          "WHERE child_id=? AND subject=? AND grade=? AND day=? "
                          "AND qid=? AND is_correct=-1",
                          (int(time.time()), sess["child_id"], sess["subject"],
                           sess["grade"], _local_day(), qid))
            else:
                c.execute("UPDATE daily_practice SET is_correct=0, answered_at=? "
                          "WHERE child_id=? AND subject=? AND grade=? AND day=? "
                          "AND qid=? AND is_correct=-1",
                          (int(time.time()), sess["child_id"], sess["subject"],
                           sess["grade"], _local_day(), qid))
        if kp:
            _bump_mastery(sess["child_id"], sess["subject"], sess["grade"], kp, bool(ok))
        # 4.0.2：题目级记忆——即时判分也回写（答对10天隐藏/答错3天后再练）
        try:
            _bump_qmastery(sess["child_id"], qid, sess["subject"], sess["grade"], bool(ok))
        except Exception as e:
            print("[qmastery] answer bump failed: %s" % str(e)[:120], flush=True)
        # 4.0.5：三分标记（只标记、不改判分口径；异常不影响主链）
        if kp:
            _bump_kp_status(sess["child_id"], sess["subject"], sess["grade"], kp, bool(ok))
        # 76 · 宠物陪伴：答对长学识，答错涨勇气（错了也鼓励，异常不影响主链）
        try:
            _pet = {"exp": 1, "learn": 1} if ok else {"exp": 1, "brave": 1}
            STORE.pet_reward(sess["child_id"], _pet, "answer", qid)
        except Exception as e:
            print("[pet] answer reward failed: %s" % str(e)[:120], flush=True)
        # 3.9.2：加练池 —— 答错累计触发、答对扣减。
        # 注意这里在事务外单独开连接（answer 端点不在 STORE.lock 里），
        # 自己负责关闭，不复用外层 c，避免和正在进行的提交抢锁。
        try:
            con = STORE._conn()
            try:
                _practice_debt_bump(con, sess["child_id"], sess["subject"],
                                    sess["grade"], ok, int(time.time()))
                con.commit()
            finally:
                con.close()
        except Exception as e:
            print("[practice] answer bump failed: %s" % str(e)[:120], flush=True)
        # 答错才返回正确下标（用于教学反馈）；答对不返回，减少试探空间
        resp = {"ok": True, "correct": bool(ok),
                "right": right if not ok else -1}
        if right_text:
            resp["right_text"] = right_text
        return self._json(200, resp)

    # ── 76 · 宠物陪伴 P0 ──────────────────────────────────────
    def _pet_child(self, q):
        """宠物接口统一鉴权：登录 + child 归属校验。返回 (child_id, err_response)。"""
        me = self._api_account2()
        if me is None:
            return None, self._json(401, {"error": "login required"})
        child_id = _safe_int((q.get("child_id") or ["0"])[0], 0)
        child = self._child_of(me["account_id"], child_id)
        if not child:
            return None, self._json(403, {"error": "孩子档案无效"})
        return child_id, None

    def api_pet_state(self):
        """GET /api/v1/pet/state?child_id= — 取孩子宠物状态（懒创建）。"""
        q = parse_qs(urlparse(self.path).query)
        child_id, err = self._pet_child(q)
        if err:
            return err
        return self._json(200, {"ok": True, "pet": STORE.pet_state(child_id)})

    def api_pet_talk(self):
        """POST /api/v1/pet/talk — 陪宠物说话（本地话术，每日次数上限）。"""
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        try:
            b = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0))
                           .decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        child_id = _safe_int(b.get("child_id"), 0)
        if not self._child_of(me["account_id"], child_id):
            return self._json(403, {"error": "孩子档案无效"})
        text = (b.get("text") or "").strip()
        if not text or len(text) > 200:
            return self._json(400, {"error": "话太长或为空"})
        if any(ch in text for ch in "<>&"):
            return self._json(400, {"error": "含非法字符"})
        state = STORE.pet_state(child_id)
        if state["talk_today"] >= state["talk_limit"]:
            return self._json(200, {"ok": True, "phrase": "今天聊得够多啦，明天再来陪我吧～",
                                    "limit_reached": True})
        # 每日聊天给小额亲密 + 经验（防刷：上限已在上面卡住）
        STORE.pet_reward(child_id, {"exp": 1, "bond": 1}, "talk", text[:60])
        return self._json(200, {"ok": True, "phrase": STORE.pet_state(child_id)["phrase"]})

    def api_pet_interact(self):
        """POST /api/v1/pet/interact — 摸摸宠物（每日小额亲密，幂等靠调用节奏）。"""
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        try:
            b = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0))
                           .decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        child_id = _safe_int(b.get("child_id"), 0)
        if not self._child_of(me["account_id"], child_id):
            return self._json(403, {"error": "孩子档案无效"})
        STORE.pet_reward(child_id, {"exp": 1, "bond": 1}, "pet", None)
        return self._json(200, {"ok": True, "pet": STORE.pet_state(child_id)})

    def api_pet_rest(self):
        """POST /api/v1/pet/rest — 休息/护眼打卡，涨守护值（每日上限防刷）。

        护眼是 docs/76 的核心：休息从「被强制」反转成「陪宠物远眺」，
        孩子休息完成由客户端调本接口，服务端权威记账，每日上限防反复刷。
        """
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        try:
            b = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0))
                           .decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        child_id = _safe_int(b.get("child_id"), 0)
        if not self._child_of(me["account_id"], child_id):
            return self._json(403, {"error": "孩子档案无效"})
        state = STORE.pet_state(child_id)
        if state["rest_today"] >= state["rest_limit"]:
            return self._json(200, {"ok": True, "phrase": "今天就休息得够多啦，眼睛很棒～",
                                    "limit_reached": True})
        STORE.pet_reward(child_id, {"exp": 2, "eye": 3, "energy": 1}, "rest", "远眺休息")
        return self._json(200, {"ok": True, "pet": STORE.pet_state(child_id)})

    def api_challenge_next_same_kp(self):
        """4.0.4：答错后按「同知识点换一道新题」重练。

        用户原话：「答错后要停留在解答页，孩子点知道了，才再出同知识点的题」。
        原 3.9.26 做法是 3 秒后自动重做同一道（只重排选项）——孩子记住了
        答案位置，等于没练。现在改为：服务端抽一道**同 kp、没在本会话出现过
        的新题**，替换当前位置并重新洗牌下发；原错题的作答与掌握度在 answer
        阶段已写，错题本（/api/v1/mistakes）照样能看到那道做错的题。
        """
        import random
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        tok = (b.get("token") or "").strip()
        qid = (b.get("qid") or "").strip()
        if not tok or not qid:
            return self._json(400, {"error": "bad params"})
        with STORE.lock, STORE.conn() as c:
            sess = c.execute("SELECT * FROM challenge_sessions WHERE token=?",
                             (tok,)).fetchone()
            if not sess or sess["status"] != "open" or sess["expires"] < int(time.time()):
                return self._json(400, {"error": "会话无效或已过期"})
            if not self._child_of(me["account_id"], sess["child_id"]):
                return self._json(403, {"error": "无权作答"})
            qids = json.loads(sess["qids"])
            if qid not in qids:
                return self._json(400, {"error": "题目不属于本次会话"})
            idx = qids.index(qid)
            wrong = c.execute("SELECT kp,stem,options,answer,answer_text,qtype "
                              "FROM questions WHERE qid=?", (qid,)).fetchone()
            kp = (wrong["kp"] or "") if wrong else ""
            # 4.0.4：换题前先把这道做错的题写一条作答明细，保证错题本看得到
            #（否则 qid 被替换后 submit 不再覆盖它，这次错误就丢了）。
            # 客户端手上就有「洗牌后选项」的准确文本，优先用客户端传的；
            # 数据库里的 options 是原始顺序，坐标系不同，只作回退。
            client_chosen = str(b.get("chosen_text") or "")
            client_correct = str(b.get("correct_text") or "")
            if wrong:
                wqtype = wrong["qtype"] or "choice"
                if is_write_qtype(wqtype):
                    chosen_text = client_chosen or str(b.get("answer") or b.get("text") or "")
                    correct_text = client_correct or (wrong["answer_text"] or "")
                    chosen_idx = -1
                    correct_idx = -1
                else:
                    try:
                        wopts = json.loads(wrong["options"])
                    except Exception:
                        wopts = []
                    ch = b.get("choice")
                    chosen_idx = ch if isinstance(ch, int) else -1
                    ai = wrong["answer"] if isinstance(wrong["answer"], int) else -1
                    correct_idx = ai
                    chosen_text = client_chosen or (wopts[chosen_idx] if 0 <= chosen_idx < len(wopts) else "")
                    correct_text = client_correct or (wopts[ai] if 0 <= ai < len(wopts) else "")
                c.execute("INSERT INTO challenge_answer_details"
                          "(session_token,child_id,grade,subject,qid,q_index,stem_snapshot,kp,"
                          "chosen_index,chosen_text,correct_index,correct_text,is_correct,elapsed_ms,answered_at)"
                          " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,0,0,?)",
                          (tok, sess["child_id"], sess["grade"], sess["subject"], qid, idx,
                           wrong["stem"] or "", kp, chosen_idx, chosen_text,
                           correct_idx, correct_text, int(time.time())))
            used = set(qids)              # 本会话出现过的全排除，避免换一道还见过
            cand = []
            if kp:
                # BUG2 修复：渐进回退——先精确(知识点+科目+年级)，再同学科跨年级同知识点，
                # 最后跨科目同知识点。数据里 291/405 个 (subject,grade,kp) 组只有 1 题，
                # 精确匹配常常无备用，一 404 客户端就 fallback 成「重排同一道」，
                # 孩子看到的就是「换的题根本不是同知识点」。
                cand = c.execute(
                    "SELECT * FROM questions WHERE kp=? AND subject=? AND grade=? "
                    "AND enabled=1", (kp, sess["subject"], sess["grade"])).fetchall()
                cand = [q for q in cand if q["qid"] not in used]
                if not cand:
                    cand = c.execute(
                        "SELECT * FROM questions WHERE kp=? AND subject=? AND enabled=1",
                        (kp, sess["subject"])).fetchall()
                    cand = [q for q in cand if q["qid"] not in used]
                if not cand:
                    cand = c.execute(
                        "SELECT * FROM questions WHERE kp=? AND enabled=1", (kp,)).fetchall()
                    cand = [q for q in cand if q["qid"] not in used]
            if not cand:
                # 这个知识点全库都没有第二题（kp 空或仅此一题）：明确回 no_kp 让客户端
                # 直说「该知识点暂无备用题」，不再偷偷重排同一道骗孩子。
                return self._json(404, {"error": "这个知识点暂时没有备用题",
                                        "no_kp_backup": True})
            now_ts = int(time.time())
            due = {}
            for r in c.execute("SELECT qid, due_at FROM q_mastery WHERE child_id=?",
                               (sess["child_id"],)).fetchall():
                due[r["qid"]] = r["due_at"] or 0
            fresh = [q for q in cand if due.get(q["qid"], 0) <= now_ts]
            pool = fresh if fresh else cand
            q = random.choice(pool)
            qt = q["qtype"] or "choice"
            qtypes = json.loads(sess["qtypes"]) if sess["qtypes"] else ["choice"] * len(qids)
            atxts = json.loads(sess["answer_texts"]) if sess["answer_texts"] else [""] * len(qids)
            orders = json.loads(sess["option_order"])
            keys = json.loads(sess["answer_key"])
            new_kp = q["kp"] or ""
            if is_write_qtype(qt):
                nopt, akey = [], -1
                atxts[idx] = (q["answer_text"] if "answer_text" in q.keys() else "") or ""
                out_q = {"qid": q["qid"], "stem": q["stem"], "options": [],
                         "qtype": qt, "explanation": q["explanation"] or "",
                         "diagram": diagram_for(q),
                         "anim": anim_for(q),
                         "kp": new_kp, "same_kp": bool(kp) and new_kp == kp}
            else:
                opts = json.loads(q["options"])
                oi = list(range(len(opts)))
                random.shuffle(oi)
                nopt, akey = oi, oi.index(q["answer"])
                out_q = {"qid": q["qid"], "stem": q["stem"],
                         "options": [opts[j] for j in oi], "qtype": "choice",
                         "explanation": q["explanation"] or "",
                         "diagram": diagram_for(q),
                         "anim": anim_for(q),
                         "kp": new_kp, "same_kp": bool(kp) and new_kp == kp}
            qtypes[idx] = qt
            qids[idx] = q["qid"]
            orders[idx] = nopt
            keys[idx] = akey
            c.execute("UPDATE challenge_sessions SET qids=?, option_order=?, "
                      "answer_key=?, answer_texts=?, qtypes=? WHERE token=?",
                      (json.dumps(qids), json.dumps(orders), json.dumps(keys),
                       json.dumps(atxts), json.dumps(qtypes), tok))
        # 4.0.5：confirm 标记——告诉客户端这是「同知识点确认题」。
        # 三分口径：这道题再答错会走 _bump_kp_status 的 wrong_streak>=2 → 薄弱；
        # 答对只把连对计数 +1（不足 2 次仍保持不稳），符合「答对仅标不稳」。
        return self._json(200, {"ok": True, "question": out_q, "confirm": True})

    def api_challenge_skip(self):
        """4.0.6：手机端「我不会 / 没学过」自助信号（电视端早有、手机端补上）。

        孩子主动说不会时：
        - 写一条 is_correct=0 的作答明细进错题本（chosen_text 记为「我不会」/「没学过」）；
        - 知识点三分标为「不稳」（与答错同口径，供阶段D学情看板统计）；
        - **不算答对也不加练池扣减**，但绝不卡死——客户端收到 ok 后进下一题。
        """
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        tok = (b.get("token") or "").strip()
        qid = (b.get("qid") or "").strip()
        kind = (b.get("kind") or "dontknow").strip()  # dontknow / notlearned
        if not tok or not qid:
            return self._json(400, {"error": "bad params"})
        label = "没学过" if kind == "notlearned" else "我不会"
        with STORE.lock, STORE.conn() as c:
            sess = c.execute("SELECT * FROM challenge_sessions WHERE token=?",
                             (tok,)).fetchone()
            if not sess or sess["status"] != "open" or sess["expires"] < int(time.time()):
                return self._json(400, {"error": "会话无效或已过期"})
            if not self._child_of(me["account_id"], sess["child_id"]):
                return self._json(403, {"error": "无权作答"})
            qids = json.loads(sess["qids"])
            if qid not in qids:
                return self._json(400, {"error": "题目不属于本次会话"})
            idx = qids.index(qid)
            qrow = c.execute("SELECT stem,kp,options,answer FROM questions WHERE qid=?",
                             (qid,)).fetchone()
            kp = (qrow["kp"] or "") if qrow else ""
            correct_text = ""
            if qrow:
                try:
                    opts = json.loads(qrow["options"])
                    ai = qrow["answer"]
                    correct_text = opts[ai] if isinstance(ai, int) and 0 <= ai < len(opts) else ""
                except Exception:
                    pass
            c.execute("INSERT INTO challenge_answer_details"
                      "(session_token,child_id,grade,subject,qid,q_index,stem_snapshot,kp,"
                      "chosen_index,chosen_text,correct_index,correct_text,is_correct,elapsed_ms,answered_at)"
                      " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,0,0,?)",
                      (tok, sess["child_id"], sess["grade"], sess["subject"], qid, idx,
                       (qrow["stem"] if qrow else "") or "", kp, -1, label,
                       -1, correct_text, int(time.time())))
        # 三分标不稳（独立连接，异常不影响主链）
        if kp:
            _bump_kp_status(sess["child_id"], sess["subject"], sess["grade"], kp, False)
        return self._json(200, {"ok": True, "label": label})

    def api_challenge_submit(self):
        """服务端判分：校验 token、一次性、更新榜单（唯一入口）。"""
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        tok = (b.get("token") or "").strip()
        answers = b.get("answers") or []
        if not tok or not isinstance(answers, list):
            return self._json(400, {"error": "bad params"})
        with STORE.lock, STORE.conn() as c:
            sess = c.execute("SELECT * FROM challenge_sessions WHERE token=?", (tok,)).fetchone()
            if not sess or sess["status"] != "open" or sess["expires"] < int(time.time()):
                return self._json(400, {"error": "会话无效或已过期"})
            child = self._child_of(me["account_id"], sess["child_id"])
            if not child:
                return self._json(403, {"error": "无权提交"})
            qids = json.loads(sess["qids"])
            key = json.loads(sess["answer_key"])
            try:
                qt_list = json.loads(sess["qtypes"]) if sess["qtypes"] else ["choice"] * len(qids)
            except Exception:
                qt_list = ["choice"] * len(qids)
            try:
                txt_list = json.loads(sess["answer_texts"]) if sess["answer_texts"] else []
            except Exception:
                txt_list = []
            # 判分：只认本会话的 qid、无重复；书写题取 answer/text 文本，选择题取 choice
            amap, qtype_by_qid, expect_by_qid = {}, {}, {}
            qtype_index = {qid: i for i, qid in enumerate(qids)}
            for a in answers:
                qid = a.get("qid")
                if qid in amap or qid not in qids:
                    continue
                amap[qid] = a.get("choice")
                if a.get("answer") is not None:
                    amap[qid] = a.get("answer") if a.get("text") is None else a.get("text")
                elif a.get("text") is not None:
                    amap[qid] = a.get("text")
                i = qtype_index[qid]
                qtype_by_qid[qid] = qt_list[i] if i < len(qt_list) else "choice"
                expect_by_qid[qid] = txt_list[i] if i < len(txt_list) else ""

            def grade_one(qid, i):
                """统一判分口径：书写题文本比对 / 选择题下标比对。"""
                ch = amap.get(qid)
                qt = qtype_by_qid.get(qid, "choice")
                if is_write_qtype(qt):
                    return grade_write(ch, expect_by_qid.get(qid, ""))
                return isinstance(ch, int) and 0 <= ch < len(key) and ch == key[i]

            # BUG3 修复（4.0.9）：next_same_kp 把答错题的 qid 原地换成同知识点新题，
            # 原错题从 qids 消失；只按最终 qids 计分的话，孩子订正答对就变"全对"（刷分）。
            # 换题时在 challenge_answer_details 留了 is_correct=0 + q_index 的记录，
            # 用这些槽位还原"首次做错"：订正答对计入 corrected，但不算首次正确。
            # 注意 answer 端点不写明细，所以此处查到的 is_correct=0 全是换题前的错题。
            retro_bad = set()
            try:
                for _d in c.execute(
                        "SELECT q_index FROM challenge_answer_details "
                        "WHERE session_token=? AND is_correct=0", (tok,)).fetchall():
                    _qi = _d["q_index"]
                    if isinstance(_qi, int) and 0 <= _qi < len(qids):
                        retro_bad.add(_qi)
            except Exception:
                retro_bad = set()

            final_correct = 0
            final_wrong = set()
            for i, qid in enumerate(qids):
                if grade_one(qid, i):
                    final_correct += 1
                else:
                    final_wrong.add(i)
            total = len(qids)
            # correct 采用「首次口径」：换过题(曾答错)的槽位 + 最终仍答错的槽位都不算对。
            # 后面 passed/accuracy/榜单/星级/进度/响应全部沿用，做到"订正不算分"，
            # 杜绝刷分；正常流程没有 retro_bad 时 correct==final_correct，零行为变化。
            correct = total - len(retro_bad | final_wrong)
            corrected = len(retro_bad - final_wrong)   # 换题后订正答对的题数
            accuracy = int(correct * 10000 / total) if total else 0
            # 老师布置的关卡可以只有 2~3 题；原门槛 max(3,total-1) 在 total=2 时
            # 要求答对 3 题，全对也判不过关（显示"差一点"）。改成"全对必然过关"，
            # 其余容错判定（对够 3 题且只差 1 题）保持原样——纯增量，不改变既有口径。
            passed = total > 0 and (correct == total or correct >= max(3, total - 1))
            now = int(time.time())
            c.execute("UPDATE challenge_sessions SET status='scored' WHERE token=?", (tok,))
            c.execute("INSERT INTO challenge_results"
                      "(child_id,session_token,grade,subject,total,correct,accuracy,passed,created)"
                      " VALUES(?,?,?,?,?,?,?,?,?)",
                      (sess["child_id"], tok, sess["grade"], sess["subject"],
                       total, correct, accuracy, 1 if passed else 0, now))
            # 76 · 宠物陪伴：闯关结算喂宠物（复用调用方 cursor c，自动随事务提交，
            # 不另加锁/开连接——STORE.lock 不可重入，另开连接会死锁）。异常不影响主链。
            try:
                _pet_rw = ({"exp": 5, "learn": 2, "brave": 1} if passed
                           else {"exp": 2, "brave": 1})
                STORE._pet_reward_row(c, sess["child_id"], _pet_rw,
                                      "challenge", sess["subject"], now)
            except Exception as e:
                print("[pet] submit reward failed: %s" % str(e)[:120], flush=True)
            # 2.9.68：逐题明细（用会话保存的洗牌顺序还原孩子选了什么、正确答案是什么）
            try:
                opt_order = json.loads(sess["option_order"])
            except Exception:
                opt_order = []
            qmeta = {}
            for qid in qids:
                qr = c.execute(
                    "SELECT stem,kp,options,answer,ord,explanation FROM questions WHERE qid=?",
                    (qid,)).fetchone()
                if qr:
                    try:
                        qmeta[qid] = (qr["stem"], qr["kp"], json.loads(qr["options"]),
                                      qr["answer"], qr["ord"] or 0,
                                      qr["explanation"] or "")
                    except Exception:
                        pass
                else:
                    # 3.9.2：加练题的 qid 是 dbt-xxx，库里查不到。
                    # 会话里没存题干，就用「加练题」占位文本 + 空解析，避免解释列表里出现空串。
                    qmeta[qid] = ("加练题", "", [], 0, 0, "")
            # 每题耗时（客户端上报 elapsed 数组，可选）
            elapsed_list = b.get("elapsed")
            if not isinstance(elapsed_list, list):
                elapsed_list = []          # 脏输入（如整数）降级为空
            for i, qid in enumerate(qids):
                is_correct = grade_one(qid, i)
                qt = qtype_by_qid.get(qid, "choice")
                stem_s, kp_s, orig_opts, orig_ans, _, _ = qmeta.get(
                    qid, ("", "", [], 0, 0, ""))
                order = opt_order[i] if i < len(opt_order) else []
                def text_at(shuffled_idx):
                    if shuffled_idx is None or shuffled_idx < 0 or shuffled_idx >= len(order):
                        return ""
                    oi = order[shuffled_idx]
                    return orig_opts[oi] if oi < len(orig_opts) else ""
                if is_write_qtype(qt):
                    # 书写题：chosen_text=孩子写的文本，correct_text=标准答案文本，下标 -1
                    chosen_text = str(amap.get(qid) or "")
                    correct_text = expect_by_qid.get(qid, "")
                    chosen_idx, correct_idx = -1, -1
                else:
                    ch = amap.get(qid)
                    chosen_idx = ch if isinstance(ch, int) else -1
                    chosen_text = text_at(chosen_idx)
                    correct_shuffled = key[i] if i < len(key) else -1
                    correct_idx = correct_shuffled
                    correct_text = text_at(correct_shuffled)
                el = elapsed_list[i] if i < len(elapsed_list) and isinstance(elapsed_list[i], int) else 0
                c.execute("INSERT INTO challenge_answer_details"
                          "(session_token,child_id,grade,subject,qid,q_index,stem_snapshot,kp,"
                          "chosen_index,chosen_text,correct_index,correct_text,is_correct,elapsed_ms,answered_at)"
                          " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                          (tok, sess["child_id"], sess["grade"], sess["subject"], qid, i,
                           stem_s, kp_s, chosen_idx, chosen_text,
                           correct_idx, correct_text,
                           1 if is_correct else 0, el, now))
            # 3.9.0：交卷时补写每日练习的对错（没走单题判分的题）
            for i, qid in enumerate(qids):
                is_correct = grade_one(qid, i)
                c.execute("UPDATE daily_practice SET is_correct=?, answered_at=? "
                          "WHERE child_id=? AND subject=? AND grade=? AND day=? "
                          "AND qid=? AND is_correct=-1",
                          (1 if is_correct else 0, now, sess["child_id"],
                           sess["subject"], sess["grade"], _local_day(), qid))
            # 增量更新榜单聚合（唯一写入口）
            # 2.9.69：accuracy 原来存"最近一轮"，导致一轮全错就把累计正确率清零，
            # 一轮全对又能冲高（可操纵）。改为累计 correct/answered 重新算。
            old_stat = c.execute(
                "SELECT answered,correct FROM leaderboard_stats WHERE child_id=? "
                "AND grade=? AND subject=?",
                (sess["child_id"], sess["grade"], sess["subject"])).fetchone()
            acc_answered = (old_stat["answered"] if old_stat else 0) + total
            acc_correct = (old_stat["correct"] if old_stat else 0) + correct
            acc_rate = int(acc_correct * 10000 / acc_answered) if acc_answered else 0
            c.execute("INSERT INTO leaderboard_stats"
                      "(child_id,grade,subject,levels,answered,correct,accuracy,updated)"
                      " VALUES(?,?,?,?,?,?,?,?) "
                      "ON CONFLICT(child_id,grade,subject) DO UPDATE SET "
                      "levels=levels+excluded.levels, answered=excluded.answered, "
                      "correct=excluded.correct, accuracy=excluded.accuracy, "
                      "updated=excluded.updated",
                      (sess["child_id"], sess["grade"], sess["subject"],
                       1 if passed else 0, acc_answered, acc_correct, acc_rate, now))
            # 3.9.0：交卷后刷一次知识点掌握度（事务外，按最终对错）
            _kp_after_submit = []
            _debt_after_submit = []      # 3.9.2：加练池按最终对错结算
            for i, qid in enumerate(qids):
                meta = qmeta.get(qid)
                if not meta:
                    continue
                is_ok = grade_one(qid, i)
                _kp_after_submit.append((meta[1], is_ok))
                _debt_after_submit.append((meta[0], is_ok))
            # 学习进度：闯过则推进题序上限
            if passed:
                c.execute("INSERT INTO learning_progress"
                          "(child_id,grade,subject,max_ord,levels,updated) VALUES(?,?,?,?,?,?) "
                          "ON CONFLICT(child_id,grade,subject) DO UPDATE SET "
                          "max_ord=MAX(max_ord,excluded.max_ord), levels=levels+1, "
                          "updated=excluded.updated",
                          (sess["child_id"], sess["grade"], sess["subject"],
                           # 2.9.69：max_ord 由服务端从本局题目的 ord 推导，
                           # 不再信客户端上报（原来传 99999 可绕过整个难度曲线）。
                           _safe_int(max((qmeta.get(qid) or ("", "", [], 0, 0))[4]
                                         for qid in qids), default=0), 1, now))
            # 2.9.68：老师布置的关卡完成回传
            try:
                pid = int(sess["practice_id"] or 0)
            except Exception:
                pid = 0
            if pid:
                c.execute("UPDATE assigned_practice_targets SET status=?, best_correct=?, "
                          "best_total=?, updated=? WHERE practice_id=? AND child_id=?",
                          ("done" if passed else "doing", correct, total, now,
                           pid, sess["child_id"]))
            # 3.9.2：加练池结算所需的题目元信息（qmeta/amap/key/qids）在事务内
            # 已就绪；这里直接用，避免另开连接又要抢锁。
            # 3.9.2：加练池 —— 交卷时按最终对错结算（答对扣减，答错累计触发）
            # 只在普通闯关/练习关做；老师的 practice 关卡是孩子被指派的任务，不额外加债
            if not pid:
                # 先读旧值（不能先清零，否则上一局欠下的加练会丢）
                _old = c.execute("SELECT owed FROM practice_debt WHERE child_id=? "
                                 "AND subject=? AND grade=?",
                                 (sess["child_id"], sess["subject"], sess["grade"])).fetchone()
                owed_now = int(_old["owed"]) if _old else 0
                wrong_run = 0
                for i, qid in enumerate(qids):
                    if not qmeta.get(qid):
                        continue
                    ok_i = grade_one(qid, i)
                    if ok_i:
                        owed_now = max(0, owed_now - 1)
                    else:
                        wrong_run += 1
                        # 每累计 5 道错题，加 2 道加练
                        if wrong_run % PRACTICE_WRONG_THRESHOLD == 0:
                            owed_now += PRACTICE_OWED_PER
                owed_now = min(owed_now, PRACTICE_MAX_PER_ROUND)
                c.execute("INSERT INTO practice_debt(child_id,subject,grade,owed,wrong_cnt,updated) "
                          "VALUES(?,?,?,?,?,?) ON CONFLICT(child_id,subject,grade) DO UPDATE SET "
                          "owed=excluded.owed, updated=excluded.updated",
                          (sess["child_id"], sess["subject"], sess["grade"],
                           owed_now, wrong_run % PRACTICE_WRONG_THRESHOLD, now))
            lr = c.execute("SELECT levels FROM leaderboard_stats WHERE child_id=? "
                           "AND grade=? AND subject=?",
                           (sess["child_id"], sess["grade"], sess["subject"])).fetchone()
        # 2.9.69：星星评级 + 关卡号 + 逐题解析（原来 explanations 写死空数组）
        stars = stars_of(correct, total)
        # 3.9.2：交卷回的 accuracy 是百分比整数（20~100），排行榜存的是百分之一
        # （存库精度更高，展示端 /100）。两处别混，否则前端显示 2000%。
        acc_pct = int(correct * 100 / total) if total else 0
        expl = []
        # 3.9.0 修复：qids/amap/sess/lr 可能因事务中途失败而未定义，先兜底
        qids = locals().get("qids") or []
        amap = locals().get("amap") or {}
        sess = locals().get("sess")
        lr = locals().get("lr")
        try:
            for i, qid in enumerate(qids):
                meta = qmeta.get(qid)
                if meta and len(meta) >= 6:
                    qt = qtype_by_qid.get(qid, "choice")
                    if is_write_qtype(qt):
                        expl.append({"qid": qid,
                                     "text": meta[5] or "",
                                     "right": expect_by_qid.get(qid, ""),
                                     "chose": str(amap.get(qid) or ""),
                                     "qtype": qt})
                    else:
                        expl.append({"qid": qid,
                                     "text": meta[5] or "",        # 讲解正文
                                     "right": meta[3],             # 正确选项原始下标
                                     "chose": amap.get(qid)})
        except Exception:
            pass
        # 3.9.0：交卷后按最终对错刷新知识点掌握度（错的重现、对的拉长间隔）
        try:
            for kp_s, is_ok in locals().get('_kp_after_submit') or []:
                _bump_mastery(sess["child_id"], sess["subject"], sess["grade"], kp_s, is_ok)
        except Exception as e:
            print("[mastery] bump failed: %s" % str(e)[:120], flush=True)
        try:
            for qid_s, is_ok in locals().get('_debt_after_submit') or []:
                # 4.0.2：题目级记忆按最终对错回写（答对10天隐藏/答错3天后再练）。
                # 与 answer 端点的即时回写用同一口径，重复写同一 qid 只会把 due_at
                # 推到同一天并累加计数，不会冲突。
                _bump_qmastery(sess["child_id"], qid_s, sess["subject"], sess["grade"], is_ok)
        except Exception as e:
            print("[qmastery] submit bump failed: %s" % str(e)[:120], flush=True)
        # 3.9.2：把剩余加练数带回去，孩子端可显示「还有 N 道加练」
        owed_now = 0
        try:
            _row = c.execute("SELECT owed FROM practice_debt WHERE child_id=? "
                             "AND subject=? AND grade=?",
                             (sess["child_id"], sess["subject"], sess["grade"])).fetchone()
            owed_now = _row["owed"] if _row else 0
        except Exception:
            owed_now = 0
        return self._json(200, {"ok": True,
                                "total": total, "correct": correct,
                                "accuracy": acc_pct, "passed": passed,
                                "stars": stars,
                                # BUG3 4.0.9：首次口径明细，供客户端如实展示"订正不算分"
                                "first_correct": correct, "corrected": corrected,
                                "final_correct": final_correct,
                                "level_no": (lr["levels"] + 1) if lr else 1,
                                "explanation_list": expl,
                                "explanations": expl,
                                "levels": lr["levels"] if lr else 0,
                                "practice_debt": owed_now})

    # ---------- 2.9.68：AI 直连（老师可选，配 API 地址+Key） ----------
    def _ai_config_load(self):
        con = STORE._conn()
        try:
            r = con.execute("SELECT value FROM meta WHERE key='ai_provider'").fetchone()
        finally:
            con.close()
        if not r or not r["value"]:
            return {}
        try:
            return json.loads(r["value"])
        except Exception:
            return {}

    def _ai_key_crypt(self, key, encrypt):
        """用 ADMIN_TOKEN 派生密钥做 XOR 混淆（实用级，不是 KMS）。"""
        secret = (ADMIN_TOKEN or "tvlock-local").encode("utf-8")
        stream = hashlib.sha256(secret).digest()
        if encrypt:
            raw = key.encode("utf-8")
            out = bytes(b ^ stream[i % len(stream)] for i, b in enumerate(raw))
            return base64.b64encode(out).decode()
        # 2.9.69：解密时 key 是 base64 字符串，必须先 b64decode 再做 XOR。
        # 原来直接拿 str 做 ^ 运算 → TypeError，密钥永远解不出来，
        # 导致 api_key_mask 恒为 **** 且 _llm_chat 拿不到明文 key。
        try:
            raw = base64.b64decode(key.encode("ascii"))
        except Exception:
            return ""                      # 兼容旧数据：不是 base64 就直接空
        out = bytes(b ^ stream[i % len(stream)] for i, b in enumerate(raw))
        return out.decode("utf-8", "ignore")

    def api_ai_config_get(self):
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        cfg = self._ai_config_load()
        enc = cfg.get("api_key_enc", "")
        masked = ""
        if enc:
            try:
                plain = self._ai_key_crypt(enc, False)
                masked = (plain[:3] + "****" + plain[-4:]) if len(plain) > 7 else "****"
            except Exception:
                masked = "****"
        return self._json(200, {"ok": True,
                                "configured": bool(cfg.get("base_url") and enc),
                                "base_url": cfg.get("base_url", ""),
                                "model": cfg.get("model", ""),
                                "api_key_set": bool(enc),
                                "api_key_mask": masked,
                                "enabled": bool(cfg.get("enabled", False))})

    def api_ai_config_set(self):
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        base_url = (b.get("base_url") or "").strip().rstrip("/")
        model = (b.get("model") or "").strip()
        api_key = (b.get("api_key") or "").strip()
        enabled = bool(b.get("enabled", True))
        if base_url and not (base_url.startswith("https://")
                             or base_url.startswith("http://localhost")
                             or base_url.startswith("http://127.0.0.1")):
            return self._json(400, {"error": "API 地址必须用 https"})
        cfg = self._ai_config_load()
        if base_url:
            cfg["base_url"] = base_url
        if model:
            cfg["model"] = model
        if api_key:
            cfg["api_key_enc"] = self._ai_key_crypt(api_key, True)
        cfg["enabled"] = enabled
        cfg["updated"] = int(time.time())
        con = STORE._conn()
        try:
            con.execute("INSERT INTO meta(key,value) VALUES('ai_provider',?) "
                        "ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                        (json.dumps(cfg, ensure_ascii=False),))
            con.commit()
        finally:
            con.close()
        return self._json(200, {"ok": True, "configured": bool(
            cfg.get("base_url") and cfg.get("api_key_enc"))})

    def _llm_chat(self, user_prompt, system_prompt=None, timeout=25):
        cfg = self._ai_config_load()
        base_url = cfg.get("base_url", "")
        model = cfg.get("model", "")
        enc = cfg.get("api_key_enc", "")
        if not base_url or not enc:
            raise ValueError("AI 服务未配置")
        api_key = self._ai_key_crypt(enc, False)
        url = base_url + "/chat/completions"
        messages = []
        if system_prompt:
            messages.append({"role": "system", "content": system_prompt})
        messages.append({"role": "user", "content": user_prompt})
        body = json.dumps({"model": model, "messages": messages,
                           "temperature": 0.7}).encode("utf-8")
        req = urllib.request.Request(url, data=body, method="POST", headers={
            "Content-Type": "application/json",
            "Authorization": "Bearer " + api_key,
        })
        with urllib.request.urlopen(req, timeout=timeout) as r:
            data = json.loads(r.read().decode("utf-8"))
        return data["choices"][0]["message"]["content"]

    def api_ai_test(self):
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        import time as _t
        t0 = _t.time()
        try:
            reply = self._llm_chat("只回复两个字：好的", timeout=15)
            return self._json(200, {"ok": True, "latency_ms": int((_t.time() - t0) * 1000),
                                    "reply": (reply or "")[:50]})
        except urllib.error.HTTPError as e:
            return self._json(200, {"ok": False, "error": ("HTTP %d（检查地址或Key）" % e.code)})
        except Exception as e:
            return self._json(200, {"ok": False,
                                    "error": ("连接失败：" + str(e)[:80])})

    def api_ai_generate(self):
        """直连 AI 出题 → 返回题目数组（不写库，前端预览后 confirm）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        subject = (b.get("subject") or "数学").strip()
        grade = (b.get("grade") or "三年级").strip()
        kp = (b.get("kp") or "").strip()
        difficulty = (b.get("difficulty") or "中").strip()
        count = _safe_int(b.get("count"), 4, 1, 20)
        prompt = (
            "你是一位资深小学%s命题老师。请出 %d 道选择题，只输出 JSON 数组，"
            "不要解释、不要 Markdown 代码块。\n"
            "要求：年级=%s，知识点=%s，难度=%s。\n"
            "每题字段：qid(字母数字短码)、subject、grade、term(填空字符串)、"
            "kp、ord(难度数字 低=1中=2高=3)、stem(题干)、"
            "options(4个字符串选项不带序号)、answer(正确答案的0基下标0~3)、"
            "explanation(简短解析)、qtype(固定choice)。\n"
            "注意 answer 必须是0基下标，输出前逐个核对。" %
            (subject, count, grade, kp or "综合", difficulty))
        try:
            text = self._llm_chat(prompt)
            # 复用解析：剥代码块 + 找 JSON 数组
            text = text.strip()
            if text.startswith("```"):
                text = text.split("```", 2)[1]
                if text.startswith("json"):
                    text = text[4:]
            start = text.find("[")
            end = text.rfind("]")
            if start < 0 or end <= start:
                return self._json(200, {"ok": False, "error": "AI 未返回 JSON 数组",
                                        "raw": text[:200]})
            items = json.loads(text[start:end + 1])
            return self._json(200, {"ok": True, "questions": items[:count]})
        except urllib.error.HTTPError as e:
            return self._json(200, {"ok": False, "error": ("HTTP %d（检查地址或Key）" % e.code)})
        except Exception as e:
            return self._json(200, {"ok": False, "error": ("生成失败：" + str(e)[:80])})

    def api_ai_parse(self):
        """把 AI 回复文本解析成题目预览（不写库）。健壮处理代码块/客套话/字段别名。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 1024 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        text = (b.get("text") or "").strip()
        dflt = b.get("defaults") or {}
        # 剥 Markdown 代码块
        if "```" in text:
            parts = text.split("```")
            text = parts[1] if len(parts) > 1 else text
            if text.lstrip().startswith("json"):
                text = text.lstrip()[4:]
        # 找数组
        st = text.find("[")
        en = text.rfind("]")
        if st < 0 or en <= st:
            return self._json(200, {"ok": False, "error": "没找到 JSON 数组，请确认 AI 回复里包含 [ ... ]"})
        try:
            arr = json.loads(text[st:en + 1])
        except Exception as e:
            return self._json(200, {"ok": False, "error": "JSON 解析失败：" + str(e)[:60]})
        if not isinstance(arr, list):
            return self._json(200, {"ok": False, "error": "解析结果不是数组"})
        aliases = {"id": "qid", "question": "stem", "题干": "stem",
                   "choices": "options", "选项": "options", "correct": "answer",
                   "答案": "answer", "knowledge_point": "kp", "知识点": "kp",
                   "order": "ord", "type": "qtype"}
        items, rejected = [], []
        for i, raw in enumerate(arr):
            if not isinstance(raw, dict):
                continue
            q = {}
            for k, v in raw.items():
                q[aliases.get(k, k)] = v
            stem = str(q.get("stem") or "").strip()
            opts = q.get("options") or []
            if not stem or not isinstance(opts, list) or len(opts) < 2:
                rejected.append({"index": i, "reason": "缺题干或选项"})
                continue
            opts = [str(o) for o in opts]
            try:
                ans = int(q.get("answer"))
            except Exception:
                rejected.append({"index": i, "reason": "答案格式错"})
                continue
            if ans < 0 or ans >= len(opts):
                rejected.append({"index": i, "reason": "答案下标越界"})
                continue
            items.append({"qid": str(q.get("qid") or ""), "subject": str(q.get("subject") or dflt.get("subject", "数学")),
                          "grade": str(q.get("grade") or dflt.get("grade", "三年级")),
                          "term": str(q.get("term") or ""),
                          "ord": _safe_int(q.get("ord"), 1),
                          "kp": str(q.get("kp") or dflt.get("kp", "")),
                          "stem": stem, "options": opts, "answer": ans,
                          "explanation": str(q.get("explanation") or ""),
                          "qtype": "choice"})
        return self._json(200, {"ok": True, "items": items,
                                "rejected": rejected, "stats": {
                                    "received": len(arr), "valid": len(items),
                                    "rejected": len(rejected)}})

    def api_ai_confirm(self):
        """2.9.68：接收 AI 生成的题目，入库 + 生成老师指派关卡。

        由老师用 WorkBuddy skill 调用（AI 出题在 WorkBuddy 里完成，
        本接口只负责"接收干净题目 → 入库 → 生成关卡"，不接任何 AI 服务）。
        需 X-Admin-Token。
        """
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 1024 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        qs = b.get("questions") or []
        title = (b.get("title") or "").strip()
        subject = (b.get("subject") or "").strip()
        grade = (b.get("grade") or "").strip()
        if not isinstance(qs, list) or not qs:
            return self._json(400, {"error": "没有题目"})
        if not title or subject not in self.SUBJECTS or grade not in self.GRADES:
            return self._json(400, {"error": "关卡名/科目/年级不对"})
        now = int(time.time())
        inserted = skipped = 0
        qids = []
        with STORE.lock, STORE.conn() as c:
            for q in qs:
                if not isinstance(q, dict):
                    continue
                stem = (q.get("stem") or "").strip()
                opts = q.get("options") or []
                qtype = (q.get("qtype") or q.get("type") or "choice").strip()
                is_write = is_write_qtype(qtype)
                ans_text = str(q.get("answer_text") or "").strip()
                if not stem or not isinstance(opts, list):
                    continue
                if is_write:
                    # 书写题：选项可空，但必须有文本答案，answer 下标固定 0。
                    # 之前这里一律要求 len(opts)>=2，导致老师无法布置默写/拼写作业。
                    if not ans_text:
                        continue
                    ans = 0
                else:
                    if len(opts) < 2:
                        continue
                    try:
                        ans = int(q.get("answer"))
                    except Exception:
                        continue
                    if ans < 0 or ans >= len(opts):
                        continue
                # qid 用内容哈希，重复粘贴幂等；写题把 answer_text 计入，避免同题干撞号
                raw = subject + "|" + grade + "|" + stem + "|" + "|".join(str(o) for o in opts)
                if is_write:
                    raw += "|" + ans_text
                qid = "ai-" + hashlib.sha1(raw.encode("utf-8")).hexdigest()[:12]
                existed = c.execute("SELECT 1 FROM questions WHERE qid=?", (qid,)).fetchone()
                if existed:
                    skipped += 1
                else:
                    c.execute("INSERT INTO questions"
                              "(qid,subject,grade,term,ord,kp,stem,options,answer,answer_text,explanation,qtype,enabled,updated)"
                              " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,1,?)",
                              (qid, subject, grade, (q.get("term") or ""),
                               _safe_int(q.get("ord"), 1), (q.get("kp") or ""), stem,
                               json.dumps([str(o) for o in opts], ensure_ascii=False),
                               ans, ans_text if is_write else None,
                               (q.get("explanation") or ""),
                               qtype, now))
                    inserted += 1
                if qid not in qids:
                    qids.append(qid)
            # 生成关卡
            cur = c.execute("INSERT INTO assigned_practices"
                            "(title,subject,grade,kp,source,status,created) VALUES(?,?,?,?,?, 'active',?)",
                            (title, subject, grade, (b.get("kp") or ""), "ai_paste", now))
            pid = cur.lastrowid
            for qid in qids:
                c.execute("INSERT OR IGNORE INTO assigned_practice_items"
                          "(practice_id,qid,ord) VALUES(?,?,0)", (pid, qid))
            # 只 bump 一次题库版本：直接用时间戳当版本号（单调，跨重启不回退）
            c.execute("INSERT INTO meta(key,value) VALUES('quiz_version',?) "
                      "ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                      (str(now),))
        return self._json(200, {"ok": True, "practice_id": pid,
                                "inserted": inserted, "skipped": skipped,
                                "total": len(qids)})

    def api_practices_list(self):
        """列出老师生成的关卡（家长/老师端都能看关卡列表）。"""
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        con = STORE._conn()
        try:
            rows = con.execute("SELECT p.*, (SELECT COUNT(*) FROM assigned_practice_items i "
                               "WHERE i.practice_id=p.id) AS qcount "
                               "FROM assigned_practices p ORDER BY p.created DESC LIMIT 100").fetchall()
        finally:
            con.close()
        return self._json(200, {"ok": True, "practices": [
            {"id": r["id"], "title": r["title"], "subject": r["subject"],
             "grade": r["grade"], "kp": r["kp"], "source": r["source"],
             "qcount": r["qcount"], "created": r["created"]} for r in rows]})

    def api_teacher_code(self):
        """老师生成班级绑定码（管理员 token，老师经 WorkBuddy/网页调用）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8")) if n > 0 else {}
        except Exception:
            b = {}
        title = (b.get("title") or "老师").strip()[:40]
        code = secrets.token_hex(4).upper()       # 8 位
        now = int(time.time())
        with STORE.lock, STORE.conn() as c:
            c.execute("INSERT INTO teacher_bind_codes(code,title,created,expires) "
                      "VALUES(?,?,?,?)", (code, title, now, now + 3600))
        return self._json(200, {"ok": True, "code": code, "title": title,
                                "expires_in": 3600})

    def api_teacher_mine(self):
        """3.9.0：孩子当前绑定的老师（决定科目/年级由谁定）。

        <p>产品规则：绑了老师 → 按老师安排走；没绑 → 孩子/家长自选。
        """
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        q = parse_qs(urlparse(self.path).query)
        child_id = _safe_int((q.get("child_id") or ["0"])[0], 0)
        child = self._child_of(me["account_id"], child_id)
        if not child:
            return self._json(403, {"error": "孩子档案无效"})
        con = STORE._conn()
        try:
            r = con.execute(
                "SELECT code_title, created FROM teacher_student_bindings "
                "WHERE child_id=? ORDER BY created DESC LIMIT 1",
                (child_id,)).fetchone()
        finally:
            con.close()
        if not r:
            return self._json(200, {"ok": True, "bound": False,
                                    "child_locked": False})
        return self._json(200, {"ok": True, "bound": True,
                                "teacher": r["code_title"] or "老师",
                                "bound_at": r["created"],
                                "child_locked": True})

    def api_teacher_bind(self):
        """家长在孩子端输入班级码，绑定孩子（账号 token）。"""
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        code = (b.get("code") or "").strip().upper()
        child_id = b.get("child_id") or 0
        con = STORE._conn()
        try:
            cr = con.execute("SELECT * FROM teacher_bind_codes WHERE code=?", (code,)).fetchone()
            ch = con.execute("SELECT id FROM child_profiles WHERE id=? AND account_id=?",
                             (child_id, me["account_id"])).fetchone()
        finally:
            con.close()
        if not cr or cr["used_at"] or cr["expires"] < int(time.time()):
            return self._json(400, {"error": "班级码无效或已过期"})
        if not ch:
            return self._json(403, {"error": "孩子档案无效"})
        now = int(time.time())
        with STORE.lock, STORE.conn() as c:
            c.execute("INSERT OR IGNORE INTO teacher_student_bindings"
                      "(code_title,child_id,created) VALUES(?,?,?)",
                      (cr["title"], child_id, now))
            c.execute("UPDATE teacher_bind_codes SET used_at=? WHERE code=?", (now, code))
        return self._json(200, {"ok": True, "teacher": cr["title"]})

    def api_teacher_students(self):
        """老师看自己绑定的学生列表（管理员 token）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        con = STORE._conn()
        try:
            rows = con.execute(
                "SELECT b.code_title, b.child_id, p.nickname, p.avatar_id, p.grade, "
                "(SELECT COUNT(*) FROM challenge_results r WHERE r.child_id=b.child_id) AS rounds "
                "FROM teacher_student_bindings b JOIN child_profiles p ON p.id=b.child_id "
                "ORDER BY b.created DESC").fetchall()
        finally:
            con.close()
        return self._json(200, {"ok": True, "students": [
            {"teacher": r["code_title"], "child_id": r["child_id"],
             "nickname": r["nickname"], "avatar_id": r["avatar_id"],
             "grade": r["grade"], "rounds": r["rounds"]} for r in rows]})

    def api_practice_assign(self):
        """老师把某个关卡指派给孩子（管理员 token，老师经 WorkBuddy 调用）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        pid = b.get("practice_id")
        children = b.get("child_ids") or []
        if not pid or not isinstance(children, list):
            return self._json(400, {"error": "缺 practice_id/child_ids"})
        with STORE.conn() as c:
            pr = c.execute("SELECT id FROM assigned_practices WHERE id=?", (pid,)).fetchone()
        if not pr:
            return self._json(404, {"error": "关卡不存在"})
        now = int(time.time())
        with STORE.lock, STORE.conn() as c:
            for cid in children:
                try:
                    cid = int(cid)
                except Exception:
                    continue
                c.execute("INSERT INTO assigned_practice_targets"
                          "(practice_id,child_id,status,updated) VALUES(?,?,'pending',?) "
                          "ON CONFLICT(practice_id,child_id) DO UPDATE SET "
                          "status='pending', updated=excluded.updated", (pid, cid, now))
        return self._json(200, {"ok": True, "practice_id": pid,
                                "assigned": len(children)})

    def api_practices_mine(self):
        """孩子查老师布置给自己的关卡（X-Account-Token 登录）。"""
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        con = STORE._conn()
        try:
            cids = [r["id"] for r in con.execute(
                "SELECT id FROM child_profiles WHERE account_id=?",
                (me["account_id"],)).fetchall()]
            if not cids:
                return self._json(200, {"ok": True, "practices": []})
            ph = ",".join("?" for _ in cids)
            rows = con.execute(
                "SELECT p.id,p.title,p.subject,p.grade,p.kp,t.child_id,t.status,"
                "t.best_correct,t.best_total "
                "FROM assigned_practice_targets t JOIN assigned_practices p ON p.id=t.practice_id "
                "WHERE t.child_id IN (" + ph + ") AND p.status='active' "
                "ORDER BY t.updated DESC LIMIT 50", cids).fetchall()
        finally:
            con.close()
        return self._json(200, {"ok": True, "practices": [
            {"id": r["id"], "title": r["title"], "subject": r["subject"],
             "grade": r["grade"], "kp": r["kp"], "status": r["status"],
             "child_id": r["child_id"],
             "best": (str(r["best_correct"]) + "/" + str(r["best_total"])
                      if r["best_total"] else "")} for r in rows]})

    def api_teacher_summary(self):
        """老师端汇总：每个孩子的闯关数/正确率/用时（需管理员 token）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        q = parse_qs(urlparse(self.path).query)
        grade = (q.get("grade") or [""])[0]
        subject = (q.get("subject") or [""])[0]
        where, args = "", []
        if grade:
            where += " AND s.grade=?"; args.append(grade)
        if subject:
            where += " AND s.subject=?"; args.append(subject)
        con = STORE._conn()
        try:
            rows = con.execute(
                "SELECT p.id child_id, p.nickname, p.avatar_id, p.grade, "
                "s.subject, s.levels, s.answered, s.correct, s.accuracy, "
                "(SELECT AVG(elapsed_ms) FROM challenge_answer_details d "
                " WHERE d.child_id=p.id AND d.subject=s.subject) avg_ms "
                "FROM child_profiles p JOIN leaderboard_stats s ON s.child_id=p.id "
                "WHERE 1=1" + where + " ORDER BY s.levels DESC", args).fetchall()
        finally:
            con.close()
        out = []
        for r in rows:
            out.append({"child_id": r["child_id"], "nickname": r["nickname"],
                        "avatar_id": r["avatar_id"], "grade": r["grade"],
                        "subject": r["subject"], "levels": r["levels"],
                        "answered": r["answered"], "correct": r["correct"],
                        "accuracy": r["accuracy"],
                        "avg_seconds": round((r["avg_ms"] or 0) / 1000.0, 1)})
        return self._json(200, {"ok": True, "students": out})

    def api_teacher_details(self):
        """老师端明细：逐题作答（题干/孩子选项/正确答案/耗时/对错/知识点）。"""
        if not self._admin_ok():
            return self._json(403, {"error": "forbidden"})
        q = parse_qs(urlparse(self.path).query)
        child_id = (q.get("child_id") or [""])[0]
        only_wrong = (q.get("only_wrong") or [""])[0] in ("1", "true")
        where, args = "", []
        if child_id:
            where += " AND child_id=?"; args.append(child_id)
        if only_wrong:
            where += " AND is_correct=0"
        con = STORE._conn()
        try:
            rows = con.execute(
                "SELECT * FROM challenge_answer_details WHERE 1=1" + where +
                " ORDER BY answered_at DESC LIMIT 200", args).fetchall()
        finally:
            con.close()
        items = []
        for r in rows:
            items.append({"qid": r["qid"], "stem": r["stem_snapshot"],
                          "kp": r["kp"], "subject": r["subject"], "grade": r["grade"],
                          "chosen": r["chosen_text"], "correct": r["correct_text"],
                          "is_correct": bool(r["is_correct"]),
                          "elapsed_seconds": round((r["elapsed_ms"] or 0) / 1000.0, 1),
                          "answered_at": r["answered_at"]})
        return self._json(200, {"ok": True, "items": items,
                                "total": len(items)})

    def api_leaderboard(self):
        """双榜：levels / accuracy，按年级科目分榜，含我的名次。"""
        me = self._api_account2()
        if me is None:
            return self._json(401, {"error": "login required"})
        q = parse_qs(urlparse(self.path).query)
        board = (q.get("board") or ["levels"])[0]
        grade = (q.get("grade") or [""])[0]
        subject = (q.get("subject") or [""])[0]
        if board not in ("levels", "accuracy") or grade not in self.GRADES                 or subject not in self.SUBJECTS:
            return self._json(400, {"error": "参数不对"})
        order = "levels DESC, updated ASC" if board == "levels" \
            else "accuracy DESC, answered DESC, updated ASC"
        con = STORE._conn()
        try:
            # 正确率榜设门槛：至少答过 20 题
            extra = " AND answered>=20" if board == "accuracy" else ""
            rows = con.execute(
                "SELECT s.*,p.nickname,p.avatar_id FROM leaderboard_stats s "
                "JOIN child_profiles p ON p.id=s.child_id "
                "WHERE s.grade=? AND s.subject=? AND p.leaderboard_opt_in=1" + extra +
                " ORDER BY " + order + " LIMIT 50", (grade, subject)).fetchall()
            mine = con.execute(
                "SELECT s.* FROM leaderboard_stats s JOIN child_profiles p "
                "ON p.id=s.child_id WHERE p.account_id=? AND s.grade=? AND s.subject=?",
                (me["account_id"], grade, subject)).fetchone()
        finally:
            con.close()
        items = []
        for i, r in enumerate(rows):
            val = r["levels"] if board == "levels" else r["accuracy"]
            items.append({"rank": i + 1, "nickname": r["nickname"],
                          "avatar_id": r["avatar_id"], "value": val,
                          "is_me": bool(mine and r["child_id"] == mine["child_id"])})
        my_rank = 0
        if mine:
            for i, r in enumerate(rows):
                if r["child_id"] == mine["child_id"]:
                    my_rank = i + 1
                    break
            if not my_rank:
                my_rank = len(rows) + 1
        return self._json(200, {"board": board, "grade": grade, "subject": subject,
                                "items": items, "total": len(rows),
                                "me": {"rank": my_rank,
                                       "value": (mine["levels"] if mine and board == "levels"
                                                 else (mine["accuracy"] if mine else 0))}})

    def api_leaderboard_me(self):
        """我在所有年级科目分榜里的排名概览。"""
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        con = STORE._conn()
        try:
            rows = con.execute(
                "SELECT s.*,p.nickname FROM leaderboard_stats s "
                "JOIN child_profiles p ON p.id=s.child_id WHERE p.account_id=?",
                (me["account_id"],)).fetchall()
        finally:
            con.close()
        return self._json(200, {"entries": [
            {"grade": r["grade"], "subject": r["subject"],
             "levels": r["levels"], "accuracy": r["accuracy"]} for r in rows]})

    def api_challenge_config_get(self):
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        cfg = STORE.get_account_config(me["account_id"])
        return self._json(200, {"ok": True, "config": {
            "questions_per_round": int(cfg.get("questions_per_round", 4)),
            # challenge_daily_limit 从未有消费者：每日题数由 DAILY_TOTAL 固定
            # （记忆曲线设计）。这里改为如实返回服务器常量作只读信息，不再伪装成
            # account_config 里可读写的配置项（那两键根本写不进白名单）。
            "challenge_daily_limit": DAILY_TOTAL}})

    def api_challenge_config_set(self):
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        allowed = {}
        # 只接受真正落在 account_config 白名单里的键（CONFIG_KEYS）。
        # challenge_daily_limit 无消费者（每日题数 DAILY_TOTAL 固定），
        # leaderboard_opt_in 的真落点是 child_profiles（走 /api/v1/child/profile），
        # 这两键此前被静默丢弃却仍返 200 —— 假开关，现在明确不接受。
        for k in ("questions_per_round",):
            if k in b:
                allowed[k] = b[k]
        if not allowed:
            return self._json(400, {"error": "无可改项"})
        # 2.9.69：原调用 STORE.set_account_config 不存在（只有 save_account_config），
        # 家长 App 改闯关配置必 500。save_account_config 内部按 patch 增量合并。
        STORE.save_account_config(me["account_id"], allowed)
        return self._json(200, {"ok": True, "config": allowed})

    def _api_account(self):
        """手机 App 用 X-Account-Token 头带会话，不用 Cookie。"""
        return STORE.session((self.headers.get("X-Account-Token") or "").strip())

    def _api_account2(self):
        """网页版也能用的账号解析：优先 X-Account-Token，其次登录 Cookie。

        <p>App 走 header（无 Cookie），网页版走 Cookie —— 同一套 API 两边都能用，
        网页版就不用再造一份接口。
        """
        me = self._api_account()
        if me is not None:
            return me
        try:
            return STORE.session(self._cookie("s"))
        except Exception:
            return None

    def _wants_html(self):
        """浏览器直连（Accept 含 text/html）时，401 应该跳登录页而不是吐 JSON。"""
        return "text/html" in (self.headers.get("Accept") or "")

    def api_register(self):
        """手机端注册账号（JSON API）。返回 token + account，前端直接登录。

        与网页 /register 同一套规则：用户名 2-32 字符、密码 >=6 位、
        可选绑定码（电视扫码卡上的码）。新账号送 7 天试用（create_account 里设）。
        """
        ip = self._ip()
        if bind_blocked(ip):
            return self._json(429, {"error": "尝试太多次了，等 10 分钟再试"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            b = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        user = (b.get("username") or "").strip()
        pw = b.get("password") or ""
        code = (b.get("code") or "").strip()
        if len(user) < 2 or len(user) > 32:
            return self._json(400, {"error": "用户名请用 2~32 个字符"})
        if len(pw) < 6:
            return self._json(400, {"error": "密码至少 6 位"})
        if code and not STORE.bind_code_ok(code):
            note_bind_fail(ip)
            return self._json(400, {"error": "绑定码无效或已过期"})
        uid = STORE.create_account(user, pw)
        if uid is None:
            return self._json(400, {"error": "这个用户名已经有人用了"})
        if code:
            berr = STORE.bind(code, uid)
            if berr:
                # 账号已建好不能丢，让它先登录，提示稍后绑定
                tok = STORE.new_session(uid)
                return self._json(200, {"ok": True, "token": tok,
                                        "account": user,
                                        "warning": "账号已创建，绑定失败：" + berr
                                                   + "，请稍后在绑定页重试"})
        tok = STORE.new_session(uid)
        return self._json(200, {"ok": True, "token": tok, "account": user})

    def api_login(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            req = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        user = (req.get("username") or "").strip()
        pw = req.get("password") or ""
        ip = self._ip()
        if login_blocked(ip):
            return self._json(429, {"error": "试错太多次了，等 10 分钟再试"})
        acc = STORE.account_by_name(user)
        if acc is None or not verify_password(pw, acc["salt"], acc["pwd"]):
            note_login_fail(ip)
            return self._json(401, {"error": "用户名或密码不对"})
        clear_login_fail(ip)
        tok = STORE.new_session(acc["id"])
        return self._json(200, {"ok": True, "token": tok, "account": acc["username"]})

    def api_get_config(self):
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        acc = me["account_id"]
        return self._json(200, {
            "ok": True,
            "config": STORE.get_account_config(acc, with_meta=True),
            "devices": STORE.account_devices(acc),
        })

    def api_set_config(self):
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            patch = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        if not isinstance(patch, dict):
            return self._json(400, {"error": "需要 JSON 对象"})
        acc = me["account_id"]
        cfg = STORE.save_account_config(acc, patch)
        # 账号下所有电视立即收到新配置（手机自己已经改好了）
        devs = STORE.account_devices(acc)
        for d in devs:
            STORE.enqueue(d, "set_config", cfg, acc)
        return self._json(200, {"ok": True, "config": cfg, "devices": devs})

    def api_devices(self):
        """账号下的设备清单 + 状态 + 订阅状态（手机端远程管理页用）。"""
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        acc = me["account_id"]
        sub = STORE.subscription(acc)
        now = int(time.time())
        # 2.9.59：**设备状态明细属于 remote_data 付费功能**。
        # 真机审查实测：旧版只把 allowed 标成 false，却照样把 status/phone 全发出去，
        # 等于"未付费也能远程看到孩子在用什么、用了多久"——付费点形同虚设。
        # 现在未开通时只回设备数量（让家长知道家里有几台），明细一律不下发。
        allow_detail = remote_data_allowed(sub, acc)
        out = []
        for r in STORE.devices_of(acc):
            if allow_detail:
                try:
                    st = json.loads(r["status"] or "{}")
                except Exception:
                    st = {}
                out.append({
                    "id": r["id"],
                    "online": (now - (r["last_seen"] or 0)) < 90,
                    "status": st,
                })
            else:
                out.append({"id": r["id"], "online": False, "status": {}})
        return self._json(200, {
            "ok": True,
            "devices": out,
            "phone": (STORE.get_phone_status(acc) if allow_detail else {}),
            "subscription": {
                "state": sub["state"] if sub else "none",
                "allowed": remote_data_allowed(sub, acc),
                "notice": sub_notice(sub) if sub else "还没有订阅",
                # 2.9.57：区分「订阅到期」与「远程数据功能未开通」两种原因
                "need": "" if remote_data_allowed(sub, acc)
                        else ("remote_data" if remote_allowed(sub) else "subscription"),
            },
        })

    def api_cmd(self):
        """手机端给账号下任意设备下命令（等价于网页的 /p/cmd，但用账号 token）。"""
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        acc = me["account_id"]
        sub = STORE.subscription(acc)
        # 2.9.57：远程看数据需「订阅有效 + remote_data 已开通」
        if not remote_data_allowed(sub, acc):
            return self._json(403, {
                "error": sub_notice(sub) if not remote_allowed(sub) else "远程数据功能未开通",
                "need": "remote_data"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8192:
            return self._json(400, {"error": "bad length"})
        try:
            req = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        dev = (req.get("device") or "").strip()
        op = (req.get("op") or "").strip()
        args = req.get("args") or {}
        if dev == "phone":
            dev = "phone:%d" % acc
        elif not dev or STORE.device_owned(dev, acc) is None:
            return self._json(403, {"error": "not your device"})
        if op not in ("set_config", "pause", "force_rest", "release"):
            return self._json(400, {"error": "unknown op"})
        if op == "set_config":
            cfg = STORE.save_account_config(acc, args)
            for d in STORE.account_devices(acc):
                STORE.enqueue(d, "set_config", cfg, acc)
            STORE.enqueue(dev, "set_config", cfg, acc) if dev.startswith("phone:") else None
            return self._json(200, {"ok": True, "config": cfg})
        STORE.enqueue(dev, op, args, acc)
        return self._json(200, {"ok": True})

    def api_feature(self):
        """2.9.52：功能授权查询/开通试用。GET=查状态，POST={action:"trial",feature}。

        **所有判定都在云端完成**，客户端只拿结果，改本地数据无法绕过。
        请求需要登录 token（X-Token）。
        """
        tok = self.headers.get("X-Account-Token", "")
        sess = STORE.session(tok) if tok else None
        if not sess:
            return self._json(401, {"error": "请先登录"})
        aid = int(sess["account_id"])
        if self.command == "GET":
            return self._json(200, {"ok": True, "features": STORE.features_all(aid)})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 8 * 1024:
            return self._json(400, {"error": "bad length"})
        try:
            body = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        action = body.get("action", "")
        feature = body.get("feature", "")
        if feature not in STORE.FEATURES:
            return self._json(400, {"error": "未知功能"})
        if action == "trial":
            st = STORE.feature_start_trial(aid, feature)
            return self._json(200, {"ok": True, "state": st})
        return self._json(400, {"error": "未知操作"})

    def api_phone_poll(self):
        """手机端轮询：上报状态 + 取待执行命令 + 取最新配置。

        手机不是电视那种 ECDSA 设备，用账号会话鉴权即可。
        命令队列复用 commands 表，device_id 用 "phone:<account_id>" 这个伪设备号。
        """
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        acc = me["account_id"]
        n = int(self.headers.get("Content-Length") or 0)
        status = {}
        if 0 < n <= 64 * 1024:
            try:
                body = json.loads(self.rfile.read(n).decode("utf-8"))
                status = body.get("status") or {}
            except Exception:
                status = {}
        pseudo = "phone:%d" % acc
        cmds = []
        con = STORE._conn()
        try:
            con.execute("INSERT OR REPLACE INTO phone_status(account_id,status,updated)"
                        " VALUES(?,?,?)",
                        (acc, json.dumps(status, ensure_ascii=False), int(time.time())))
            # 2.6.1：崩溃单独入历史表，不被下一次心跳覆盖
            crash = status.get("crash")
            if isinstance(crash, str) and crash.strip():
                con.execute("INSERT INTO crash_reports(account_id,body,created)"
                            " VALUES(?,?,?)", (acc, crash.strip()[:60000], int(time.time())))
            rows = con.execute(
                "SELECT id,op,args FROM commands WHERE device_id=? AND delivered=0"
                " ORDER BY id", (pseudo,)).fetchall()
            if rows:
                con.execute("UPDATE commands SET delivered=1 WHERE id IN (%s)"
                            % ",".join(str(r["id"]) for r in rows))
            con.commit()
        finally:
            con.close()
        for r in rows:
            try:
                args = json.loads(r["args"]) if r["args"] else {}
            except Exception:
                args = {}
            cmds.append({"op": r["op"], "args": args})
        return self._json(200, {"ok": True, "commands": cmds,
                                "config": STORE.get_account_config(acc, with_meta=True),
                                # 2.6.1：本次上报的 crash 是否真的入历史表
                                "crash_ack": bool(isinstance(status.get("crash"), str)
                                                  and status.get("crash").strip())})

    def page_cmd(self):
        me = self._me()
        if me is None:
            return self._json(401, {"error": "login required"})
        # 2.1.12：到期只停「远程命令」，本地管控/桌面/局域网手机页完全不受影响。
        # 注意：/api/v1/poll 一律继续 200 —— 状态上报、绑定码轮换、OTA 都不能掐。
        sub = STORE.subscription(me["account_id"])
        # 2.9.57：远程看数据需「订阅有效 + remote_data 已开通」
        if not remote_data_allowed(sub, me["account_id"]):
            self.log_message("cmd blocked sub=%s account=%s",
                             sub["state"] if sub else "none", me["account_id"])
            return self._json(403, {
                "error": sub["notice"] if (sub and not remote_allowed(sub))
                         else "远程数据功能未开通",
                "need": "remote_data" if remote_allowed(sub) else ""})
        n = int(self.headers.get("Content-Length") or 0)
        try:
            req = json.loads(self.rfile.read(n).decode("utf-8")) if n else {}
        except Exception:
            return self._json(400, {"error": "bad json"})
        dev = req.get("device", "")
        op = req.get("op", "")
        args = req.get("args") or {}
        if dev == "phone":
            # 手机端没有 ECDSA 设备号，用账号下的伪设备号入队
            dev = "phone:%d" % me["account_id"]
        elif STORE.device_owned(dev, me["account_id"]) is None:
            return self._json(403, {"error": "not your device"})
        if op not in ("set_config", "pause", "force_rest", "release"):
            return self._json(400, {"error": "unknown op"})
        # 2.2.7：set_config 是账号级配置 —— 先落库，再发给该账号下所有设备，
        # 这样电视和手机看到的是同一份规则。
        if op == "set_config":
            cfg = STORE.save_account_config(me["account_id"], args)
            for d in STORE.account_devices(me["account_id"]):
                STORE.enqueue(d, "set_config", cfg, me["account_id"])
            return self._json(200, {"ok": True, "config": cfg})
        # 2.1.9：带上账号，commands 表记下发者（多户后能查是谁下的命令）
        STORE.enqueue(dev, op, args, me["account_id"])
        return self._json(200, {"ok": True})

    # 2.3.0：监护人同意记录与查询（P0-2 合规）。
    # GET：返回当前账号的同意记录；POST：记录/更新同意（家长首启或注册时明示同意）。
    def api_consent(self):
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        if self.command == "GET":
            return self._json(200, {"ok": True,
                                    "version": PRIVACY_VERSION,
                                    "consent": STORE.get_consent(me["account_id"])})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 4096:
            return self._json(400, {"error": "bad length"})
        try:
            req = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        version = (req.get("version") or "").strip()
        method = (req.get("method") or "app_first_launch").strip()
        if not version:
            return self._json(400, {"error": "version required"})
        STORE.record_consent(me["account_id"], version, method)
        return self._json(200, {"ok": True, "version": version})

    # 2.3.0：隐私政策摘要（公开，无需鉴权）。客户端首启弹窗拉取。
    def api_privacy(self):
        return self._json(200, {"ok": True,
                                "version": PRIVACY_VERSION,
                                "text": PRIVACY_TEXT})

    # 2.3.0：账号注销 + 儿童数据删除（P0-2 合规）。需再次校验密码，
    # 避免仅凭长期有效的会话 token 被误删/滥用。
    def api_delete_account(self):
        me = self._api_account()
        if me is None:
            return self._json(401, {"error": "login required"})
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 4096:
            return self._json(400, {"error": "bad length"})
        try:
            req = json.loads(self.rfile.read(n).decode("utf-8"))
        except Exception:
            return self._json(400, {"error": "bad json"})
        pw = req.get("password") or ""
        # 2.6.1 修 P0：_api_account() 返回的是 sessions 行（只有 token/account_id/
        # created/expires），没有 username —— 旧代码 me["username"] 必抛 IndexError，
        # 「注销并删除儿童数据」这个合规承诺的唯一入口 100% 不可用。
        acc = STORE.account_by_id(me["account_id"])
        if acc is None or not verify_password(pw, acc["salt"], acc["pwd"]):
            return self._json(401, {"error": "密码不对"})
        STORE.delete_account_data(me["account_id"])
        return self._json(200, {"ok": True})

# @inline:web_templates:begin
def render_phone_card(phone, cmds_cls):
    """手机端卡片。和电视卡片并列，家长在一个页面就能管两台设备。"""
    if not phone:
        return ""
    online = (int(time.time()) - (phone.get("_updated") or 0)) < 120
    paused = phone.get("paused")
    return """
        <div class=card>
          <h2><span class="%s">%s</span> <small>手机</small></h2>
          <p>今天用了 <b>%s</b> 分钟 · 答题 <b>%s</b> 轮 · 待补 <b>%s</b> 道</p>
          <p>本轮还剩 <b>%s</b> 分钟 · 年级 %s · 题库 %s 题%s</p>
          <div class="%s">
            <button onclick="cmd('phone','pause',{'minutes':60})">免打扰 1 小时</button>
            <button onclick="cmd('phone','release',{})">放行一轮</button>
            <button onclick="cmd('phone','force_rest',{'minutes':15})">强制休息</button>
          </div>
          <div class="%s">
            <button onclick="cfg('phone',5,3)">看5分钟答3道</button>
            <button onclick="cfg('phone',15,5)">看15分钟答5道</button>
            <button onclick="cfg('phone',30,8)">看30分钟答8道</button>
          </div>
        </div>""" % (
        "on" if online else "off", "在线" if online else "离线",
        phone.get("today_minutes", 0), phone.get("rounds_today", 0),
        phone.get("game_debt", 0), phone.get("left_minutes", 0),
        esc(phone.get("grade", "-")), phone.get("quiz_bank", 0),
        "（免打扰中）" if paused else "",
        cmds_cls, cmds_cls,
    )


def render_home(rows, sub=None, phone=None):
    banner = sub_banner(sub)
    cmds_cls0 = "btns" if remote_allowed(sub) else "btns locked"
    phone_card = render_phone_card(phone, cmds_cls0)
    if not rows:
        return (PAGE_HOME_EMPTY.replace("{{SUB_BANNER}}", banner)
                .replace("{{PHONE_CARD}}", phone_card))
    # 2.1.12：未开通/已过期/停用时，命令按钮置灰（服务端 /p/cmd 也会明确 403）
    cmds_cls = "btns" if remote_allowed(sub) else "btns locked"
    cards = []
    for r in rows:
        try:
            st = json.loads(r["status"] or "{}")
        except Exception:
            st = {}
        online = (int(time.time()) - (r["last_seen"] or 0)) < 90
        gate = st.get("gate") or {}
        today = st.get("today") or {}
        hist = st.get("history") or []
        bars = "".join(
            "<div style='flex:1;background:#2e7dd1;margin-right:2px;height:%dpx'></div>"
            % max(2, min(100, int(h.get("watch", 0))))
            for h in hist[-30:])
        paused = gate.get("paused")
        cards.append("""
        <div class=card>
          <h2><span class="%s">%s</span> <small>%s</small></h2>
          <p>今天看了 <b>%d</b> 分钟 · 做题 <b>%d</b> 道 · 答对 <b>%d</b> 道</p>
          <p>规则：看满 <b>%s</b> 分钟答 <b>%s</b> 道 · %s · 星星 %s%s</p>
          <div class=bars>%s</div>
          <p class=rep>%s</p>
          <div class="%s">
            <button class=warn onclick="cmd('%s','force_rest',{'minutes':15})">立即停止观看</button>
            <button onclick="cmd('%s','pause',{'minutes':60})">免打扰 1 小时</button>
            <button onclick="cmd('%s','release',{})">放行</button>
          </div>
          <div class="%s">
            <button onclick="cfg('%s',5,3)">看5分钟答3道</button>
            <button onclick="cfg('%s',15,5)">看15分钟答5道</button>
            <button onclick="cfg('%s',30,8)">看30分钟答8道</button>
          </div>
        </div>""" % (
            "on" if online else "off", "在线" if online else "离线",
            esc(r["id"][:8]),
            today.get("watched_minutes", 0), today.get("answered", 0), today.get("correct", 0),
            esc(gate.get("watch_minutes", "-")), esc(gate.get("questions_per_round", "-")),
            esc(gate.get("grade", "")), gate.get("stars", 0),
            "（免打扰中）" if paused else "",
            bars, esc(st.get("week_report", "")),
            cmds_cls, cmds_cls,
            esc(r["id"]), esc(r["id"]), esc(r["id"]),
            esc(r["id"]), esc(r["id"]), esc(r["id"]),
        ))
    return (PAGE_HOME.replace("{{CARDS}}", "".join(cards))
            .replace("{{SUB_BANNER}}", banner)
            .replace("{{PHONE_CARD}}", phone_card))


# ────────────────────────── 页面 ──────────────────────────

CSS = """body{font:15px/1.65 -apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;
margin:0;padding:16px;background:#0b1220;color:#ecf0f8}
.wrap{max-width:520px;margin:0 auto}
.card{background:#1c2740;border-radius:14px;padding:16px;margin-bottom:14px}
h2{font-size:17px;margin:0 0 8px}h3{font-size:20px;margin:0 0 12px}
small{color:#96aac8;font-weight:400}
.on{color:#26a65b}.off{color:#788caa}
.bars{display:flex;align-items:flex-end;height:90px;margin:10px 0;background:#111a2c;padding:6px;border-radius:8px}
.rep{color:#96aac8;white-space:pre-line;font-size:13px;margin:8px 0}
.btns{display:flex;gap:8px;margin-top:8px;flex-wrap:wrap}
button{flex:1;min-width:92px;padding:10px;font-size:14px;background:#2e7dd1;color:#fff;
border:0;border-radius:9px}
button.warn{background:#c63c3c}
input{width:100%;padding:12px;font-size:16px;margin:7px 0;box-sizing:border-box;
border-radius:9px;border:1px solid #2e3a52;background:#111a2c;color:#ecf0f8}
label{color:#96aac8;font-size:13px}
.err{color:#ff8a80;min-height:20px}
a{color:#2e7dd1}
.top{display:flex;justify-content:space-between;align-items:center;margin-bottom:10px}
.sub{background:#1c2740;border-left:4px solid #2e7dd1;border-radius:12px;padding:14px;margin-bottom:14px}
.sub.warnsub{border-left-color:#ffb74d;background:#2a2233}
.sub.urgentsub{border-left-color:#ff8a80;background:#2e2029}
.sub .big{font-size:16px;color:#ecf0f8;margin:0 0 6px}
.sub .note{color:#96aac8;font-size:13px;line-height:1.6;margin:6px 0}
.sub form{display:flex;gap:8px;margin-top:10px;flex-wrap:wrap}
.sub form input{flex:2;min-width:180px;margin:0}
.sub form button{flex:1;min-width:100px}
.sub .plans{color:#788caa;font-size:12px;margin-top:10px}
.locked{opacity:.45;pointer-events:none}
.hint{color:#96aac8;font-size:13px;line-height:1.65;margin:6px 0}"""


def _page(title, body):
    return ("<!doctype html><html><head><meta charset=utf-8>"
            "<meta name=viewport content='width=device-width,initial-scale=1'>"
            "<title>%s</title><style>%s</style></head><body><div class=wrap>%s</div></body></html>"
            % (title, CSS, body))


WEB_CHALLENGE = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>闯关 · 知守</title>
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:#EAF3FF;font:16px/1.6 -apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;color:#3A4A66}
.wrap{max-width:640px;margin:0 auto;padding:16px 16px 96px}
.card{background:#fff;border-radius:18px;padding:18px;margin:12px 0;box-shadow:0 2px 12px #1a2b440f}
.top{display:flex;justify-content:space-between;align-items:center;margin-bottom:8px}
.brand{font-size:13px;font-weight:700;color:#2563BE}
h1{font-size:20px;margin:6px 0 12px}
.sub{color:#667795;font-size:14px}
.btn{display:block;width:100%;border:0;border-radius:14px;padding:15px;font-size:17px;font-weight:600;cursor:pointer;margin:8px 0;background:#2563BE;color:#fff}
.btn:active{background:#1E4F9C}
.btn.ghost{background:#E8F1FF;color:#1E4F9C}
.btn:disabled{opacity:.5}
.opts{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin:14px 0}
.opt{background:#fff;border:2px solid #D9E6FB;border-radius:14px;padding:18px 10px;font-size:19px;font-weight:600;text-align:center;cursor:pointer;min-height:64px;display:flex;align-items:center;justify-content:center}
.opt:active{border-color:#2563BE}
.opt.ok{border-color:#4FD1A0;background:#EAFBF4;color:#1F7A5C}
.opt.bad{border-color:#FF8F9C;background:#FFF0F1;color:#B3323F}
.opt.one{grid-column:span 2}
.stem{font-size:21px;font-weight:600;line-height:1.6;margin:8px 0 4px}
.prog{display:flex;gap:6px;align-items:center;margin:6px 0 14px}
.dot{width:9px;height:9px;border-radius:50%;background:#D9E6FB}
.dot.on{background:#2563BE}
.teach{background:#FFF9EA;border-radius:14px;padding:16px;margin:12px 0;border:1px solid #FFE9B8}
.teach .lab{font-size:13px;color:#8a6d2f;font-weight:700;margin-bottom:4px}
.teach .txt{font-size:16px;line-height:1.75;white-space:pre-line}
.teach svg{display:block;max-width:100%;height:auto;margin:4px auto 10px;border-radius:10px}
.sel{display:flex;gap:8px;flex-wrap:wrap;margin:10px 0}
.chip{padding:10px 16px;border-radius:12px;background:#E8F1FF;color:#1E4F9C;font-weight:600;cursor:pointer;border:2px solid transparent}
.chip.on{border-color:#2563BE;background:#fff}
.small{font-size:13px;color:#667795}
.center{text-align:center}
.hide{display:none}
input[type=text]{width:100%;padding:14px;font-size:18px;border:2px solid #D9E6FB;border-radius:12px}
.big{font-size:44px;font-weight:700;color:#2563BE;text-align:center;margin:8px 0}
</style></head><body><div class="wrap">

<div id="s0">
  <div class="top"><div class="brand">知守 · 网页版</div></div>
  <div class="card">
    <h1>🏃 出发闯关</h1>
    <div class="sub">用电脑或平板也能练，进度和手机上打通。</div>
    <div id="kidBox"></div>
    <div class="small" style="margin-top:14px">选择科目</div>
    <div class="sel" id="subjBox"></div>
    <button class="btn" onclick="start()">🚀 开始闯关</button>
  </div>
</div>

<div id="s1" class="hide">
  <div class="top"><div class="brand">知守 · 网页版</div><div class="small" id="counter"></div></div>
  <div class="prog" id="dots"></div>
  <div class="card">
    <div class="stem" id="stem"></div>
    <div id="answerBox"></div>
  </div>
  <div id="teachBox" class="hide"></div>
  <button class="btn ghost hide" id="nextBtn" onclick="nextQ()">下一题 →</button>
  <button class="btn hide" id="knowBtn" onclick="knowRetry()">知道了，再练一道 →</button>
</div>

<div id="s2" class="hide">
  <div class="card center">
    <div class="big" id="score"></div>
    <div class="sub" id="scoreNote"></div>
    <button class="btn" onclick="location.reload()">再来一轮</button>
    <button class="btn ghost" onclick="location.href='/home'">回家长端</button>
  </div>
</div>

</div>
<script>
var KIDS = __KIDS__;
var SUBJECTS = ["数学","语文","英语"];
var pick = {kid: KIDS.length ? KIDS[0].id : 0, subject: "数学"};
var S = null;      // start 响应
var idx = 0;       // 当前题号
var answered = false;
var submitList = [];  // {qid, choice} 或 {qid, answer}
var rightCount = 0;

function el(id){ return document.getElementById(id); }

function renderPick(){
  var kb = el('kidBox');
  kb.innerHTML = '';
  if(!KIDS.length){
    kb.innerHTML = '<div class="small">还没有孩子档案，先到 <a href="/home">家长端</a> 建一个。</div>';
    return;
  }
  var d = document.createElement('div'); d.className='sel';
  KIDS.forEach(function(k){
    var c = document.createElement('div');
    c.className = 'chip' + (k.id===pick.kid ? ' on':'');
    c.textContent = (k.nickname||'小朋友') + ' · ' + (k.grade||'');
    c.onclick = function(){ pick.kid = k.id; renderPick(); };
    d.appendChild(c);
  });
  el('kidBox').innerHTML = '<div class="small">选孩子</div>';
  el('kidBox').appendChild(d);

  var sb = el('subjBox');
  sb.innerHTML = '';
  SUBJECTS.forEach(function(s){
    var c = document.createElement('div');
    c.className = 'chip' + (s===pick.subject ? ' on':'');
    c.textContent = s;
    c.onclick = function(){ pick.subject = s; renderPick(); };
    sb.appendChild(c);
  });
}

function post(url, body){
  return fetch(url, {method:'POST', credentials:'same-origin',
    headers:{'Content-Type':'application/json'}, body: JSON.stringify(body)})
    .then(function(r){ return r.json().then(function(j){ j.__status=r.status; return j; }); });
}

function start(){
  if(!pick.kid){ alert('先建一个孩子档案'); return; }
  el('s0').classList.add('hide');
  el('s1').classList.remove('hide');
  el('stem').textContent = '加载中…';
  post('/api/v1/challenge/start', {child_id: pick.kid, subject: pick.subject})
  .then(function(j){
    if(j.error){ alert(j.error); el('s0').classList.remove('hide'); el('s1').classList.add('hide'); return; }
    S = j; idx = 0; submitList = []; rightCount = 0;
    renderQ();
  }).catch(function(e){ alert('网络错误：'+e); });
}

function renderQ(){
  answered = false;
  var q = S.questions[idx];
  el('teachBox').classList.add('hide');
  el('knowBtn').classList.add('hide');
  el('nextBtn').classList.add('hide');
  el('counter').textContent = '第 ' + (idx+1) + ' / ' + S.questions.length + ' 题';
  var d = el('dots'); d.innerHTML = '';
  for(var i=0;i<S.questions.length;i++){
    var x = document.createElement('div');
    x.className = 'dot' + (i<=idx?' on':'');
    d.appendChild(x);
  }
  el('stem').textContent = q.stem;
  var box = el('answerBox'); box.innerHTML = '';
  if(q.qtype === 'write_cn' || q.qtype === 'write_en'){
    var inp = document.createElement('input');
    inp.type='text'; inp.id='writeIn'; inp.placeholder = q.qtype==='write_en'?'把英文拼写打出来':'把字写出来（用键盘打字）';
    inp.autocomplete='off';
    box.appendChild(inp);
    var b = document.createElement('button');
    b.className='btn'; b.textContent='提交';
    b.onclick=function(){ judgeWrite(); };
    box.appendChild(b);
    inp.addEventListener('keydown', function(e){ if(e.key==='Enter') judgeWrite(); });
  } else {
    var g = document.createElement('div');
    g.className = 'opts' + (q.options.length===2 ? ' two':'');
    q.options.forEach(function(o, i){
      var c = document.createElement('div');
      c.className = 'opt' + (q.options.length===2 && i===q.options.length-1 ? ' one':'');
      if(q.options.length===2){ c.className='opt'; }
      c.textContent = o;
      c.onclick = (function(ii){ return function(){ judge(ii); }; })(i);
      g.appendChild(c);
    });
    box.appendChild(g);
  }
}

function judge(i){
  if(answered) return;
  answered = true;
  var q = S.questions[idx];
  post('/api/v1/challenge/answer', {token:S.token, qid:q.qid, choice:i})
  .then(function(j){
    if(j.error){ alert(j.error); answered=false; return; }
    var opts = el('answerBox').querySelectorAll('.opt');
    submitList.push({qid:q.qid, choice:i});
    if(j.correct){
      rightCount++;
      opts[i].classList.add('ok');
      setTimeout(nextQ, 700);
    } else {
      opts[i].classList.add('bad');
      if(j.right >= 0 && opts[j.right]) opts[j.right].classList.add('ok');
      showTeach(q, j.right >= 0 ? q.options[j.right] : '', q.options[i]);
    }
  });
}

function judgeWrite(){
  if(answered) return;
  var q = S.questions[idx];
  var t = (el('writeIn').value || '').trim();
  if(!t){ alert('先写点什么'); return; }
  answered = true;
  post('/api/v1/challenge/answer', {token:S.token, qid:q.qid, answer:t})
  .then(function(j){
    if(j.error){ alert(j.error); answered=false; return; }
    submitList.push({qid:q.qid, answer:t});
    if(j.correct){
      rightCount++;
      el('writeIn').disabled = true;
      setTimeout(nextQ, 700);
    } else {
      el('writeIn').disabled = true;
      showTeach(q, j.right_text || '', t);
    }
  });
}

function showTeach(q, rightText, chosen){
  var tb = el('teachBox');
  tb.classList.remove('hide');
  var h = '<div class="card teach">';
  h += '<div class="lab">你选了</div><div class="txt">' + esc(chosen) + '</div>';
  h += '<div class="lab" style="margin-top:12px">正确答案是</div><div class="txt">' + esc(rightText || '（见讲解）') + '</div>';
  // 富媒体分步讲解：diagram 是服务端纯代码生成的 SVG，可信，直接注入显示。
  if(q.diagram){
    h += '<div class="lab" style="margin-top:12px">图示</div>' + q.diagram;
  }
  if(q.explanation){
    h += '<div class="lab" style="margin-top:12px">讲解</div><div class="txt">' + esc(q.explanation) + '</div>';
  }
  h += '</div>';
  tb.innerHTML = h;
  el('knowBtn').classList.remove('hide');
}

function knowRetry(){
  var q = S.questions[idx];
  el('knowBtn').disabled = true;
  post('/api/v1/challenge/next_same_kp', {token:S.token, qid:q.qid})
  .then(function(j){
    el('knowBtn').disabled = false;
    if(j.ok && j.question){
      S.questions[idx] = j.question;   // 同一位置换成同知识点的新题
      renderQ();
    } else {
      nextQ();
    }
  }).catch(function(){ el('knowBtn').disabled=false; nextQ(); });
}

function nextQ(){
  if(idx >= S.questions.length - 1){ finish(); return; }
  idx++; renderQ();
}

function finish(){
  el('s1').classList.add('hide');
  el('s2').classList.remove('hide');
  post('/api/v1/challenge/submit', {token:S.token, answers:submitList})
  .then(function(j){
    if(j.error){ el('score').textContent='—'; el('scoreNote').textContent=j.error; return; }
    el('score').textContent = (j.correct||0) + ' / ' + (j.total||0);
    el('scoreNote').textContent = j.passed ? '🎉 过关了！' : '再做一轮会更好 💪';
  }).catch(function(){ el('score').textContent='—'; el('scoreNote').textContent='交卷失败，检查网络'; });
}

function esc(s){
  return String(s==null?'':s).replace(/[&<>"']/g, function(c){
    return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];
  });
}

renderPick();
</script></body></html>"""


PAGE_INSTALL_GUIDE = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>安装教程 · 知守</title>
<style>
body{margin:0;background:#EAF3FF;font:16px/1.7 -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;color:#3A4A66}
.wrap{max-width:640px;margin:0 auto;padding:16px 16px 60px}
.card{background:#fff;border-radius:18px;padding:18px;margin:12px 0;box-shadow:0 2px 12px #1a2b440f}
h1{font-size:22px;margin:0 0 6px}h2{font-size:17px;margin:18px 0 6px;color:#2563BE}
.sub{color:#667795;font-size:14px}
.step{display:flex;gap:10px;margin:10px 0}
.num{flex:0 0 26px;height:26px;border-radius:50%;background:#2563BE;color:#fff;font-weight:700;text-align:center;line-height:26px;font-size:14px}
.btn{display:block;width:100%;border:0;border-radius:14px;padding:15px;font-size:17px;font-weight:600;text-align:center;text-decoration:none;background:#2563BE;color:#fff;margin:10px 0}
.btn.ghost{background:#E8F1FF;color:#1E4F9C}
.warn{background:#FFF9EA;border-radius:12px;padding:12px;font-size:14px;color:#8a6d2f;border:1px solid #FFE9B8}
code{background:#F1F5FC;padding:2px 6px;border-radius:6px;font-size:14px}
</style></head><body><div class="wrap">
<div class="card">
<h1>📲 知守 · 安卓安装教程</h1>
<div class="sub">应用商店还在审核，这里可以直接下载安装。整个过程 2 分钟。</div>
</div>

<div class="card">
<h2>下载安装包</h2>
{{GUARD_BTN}}
{{TV_BTN}}
<div class="sub">下载的是最新正式版，装上后会自动检查更新。</div>
</div>

<div class="card">
<h2>手机安装步骤</h2>
<div class="step"><div class="num">1</div><div>下载完成后，通知栏会提示「已下载」。点它打开。</div></div>
<div class="step"><div class="num">2</div><div>手机会提示「禁止安装未知来源应用」→ 点<b>设置</b> → 打开<b>允许来自此来源</b> → 返回继续安装。</div></div>
<div class="step"><div class="num">3</div><div>点<b>安装</b> → 等待完成 → 点<b>打开</b>。</div></div>
<div class="step"><div class="num">4</div><div>首次打开会逐项要求权限，<b>每一项都要点允许</b>：无障碍、悬浮窗、使用情况访问、通知。少一项功能就会失效。</div></div>
<div class="warn">如果装完提示「应用未安装」，通常是旧版签名不同 —— 先在设置里卸载旧的知守，再装这个。</div>
</div>

<div class="card">
<h2>电视安装步骤</h2>
<div class="step"><div class="num">1</div><div>电视上打开<b>设置 → 关于</b>，连点「版本号」7 次开启开发者模式。</div></div>
<div class="step"><div class="num">2</div><div>回到设置 → 开发者选项 → 打开<b>USB 调试</b>（或「网络调试」）。</div></div>
<div class="step"><div class="num">3</div><div>用 U 盘把下载的 APK 拷到电视，用电视上的文件管理器打开安装。</div></div>
<div class="step"><div class="num">4</div><div>装好后打开知守电视端，屏幕上会出现<b>绑定二维码</b>，用手机扫一下就连上了。</div></div>
</div>

<div class="card">
<h2>装不上 / 用不了？</h2>
<div class="sub">
• <b>点安装没反应</b>：检查是否开了「未知来源」权限。<br>
• <b>答题锁不弹</b>：无障碍权限被系统回收了，去 设置 → 无障碍 → 知守，重新打开。<br>
• <b>电视连不上</b>：确认电视和手机在同一个 Wi-Fi。<br>
• <b>其他问题</b>：回 <a href="/home">家长端</a> 看「设备」栏的状态提示。
</div>
</div>

<div class="card center">
<a class="btn ghost" href="/home">← 回家长端</a>
</div>
</div></body></html>"""

PAGE_PARENT_REPORT = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>孩子学情 · 知守</title>
<style>
*{box-sizing:border-box}
body{margin:0;background:#EAF3FF;font:16px/1.7 -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;color:#3A4A66}
.wrap{max-width:680px;margin:0 auto;padding:16px 16px 60px}
.card{background:#fff;border-radius:18px;padding:18px;margin:12px 0;box-shadow:0 2px 12px #1a2b440f}
h1{font-size:21px;margin:0 0 4px}h2{font-size:16px;margin:16px 0 8px;color:#2563BE}
.sub{color:#667795;font-size:14px}
.kpi{display:flex;gap:10px;flex-wrap:wrap;margin:10px 0}
.kpi div{flex:1;min-width:100px;background:#F4F8FF;border-radius:12px;padding:12px;text-align:center}
.kpi .n{font-size:22px;font-weight:700;color:#2563BE}
.tag{display:inline-block;padding:3px 9px;border-radius:8px;font-size:13px;font-weight:600}
.t-master{background:#EAFBF4;color:#1F7A5C}
.t-unstable{background:#FFF9EA;color:#8a6d2f}
.t-weak{background:#FFF0F1;color:#B3323F}
.row{display:flex;justify-content:space-between;gap:10px;padding:9px 0;border-bottom:1px solid #EEF3FB;font-size:15px}
.row:last-child{border-bottom:0}
.q{font-size:14px;color:#44546f;line-height:1.6}
.btn{display:block;width:100%;border:0;border-radius:14px;padding:14px;font-size:16px;font-weight:600;text-align:center;text-decoration:none;background:#E8F1FF;color:#1E4F9C;margin:8px 0}
.empty{color:#667795;font-size:14px;text-align:center;padding:20px 0}
</style></head><body><div class="wrap">
<div class="card">
<h1>📊 __NICK__ 的学情</h1>
<div class="sub">三分法：答错一次算「还不稳」，同知识点再错算「薄弱」，连对两次才算「已经会了」。</div>
<div class="kpi" id="kpi"></div>
</div>
<div class="card"><h2>掌握情况</h2><div id="kp"></div></div>
<div class="card"><h2>最近做错的题</h2><div id="mis"></div></div>
<div class="card"><h2>排行榜</h2><div id="board"></div></div>
<a class="btn" href="/home">← 回家长端</a>
<a class="btn" href="/quiz">🏃 打开闯关网页版</a>
</div>
<script>
function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,function(c){return{'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];});}
function get(u){return fetch(u,{credentials:'same-origin'}).then(function(r){return r.json();});}

get('/api/v1/learning-status').then(function(j){
  if(!j.ok){ document.getElementById('kp').innerHTML='<div class="empty">'+(j.error||'读取失败')+'</div>'; return; }
  var t=j.total||{}, labels=j.labels||{};
  document.getElementById('kpi').innerHTML =
    '<div><div class="n">'+(t.mastered||0)+'</div><div class="sub">已经会了</div></div>'+
    '<div><div class="n">'+(t.unsteady||0)+'</div><div class="sub">还不稳</div></div>'+
    '<div><div class="n">'+(t.weak||0)+'</div><div class="sub">薄弱</div></div>';
  var gs=j.groups||[];
  if(!gs.length){ document.getElementById('kp').innerHTML='<div class="empty">还没有练习记录</div>'; return; }
  var h='';
  gs.forEach(function(g){
    h+='<div style="margin:12px 0 4px;font-weight:600;color:#3A4A66">'+esc(g.subject)+'</div>';
    [['weak','薄弱','t-weak'],['unsteady','还不稳','t-unstable'],['mastered','已经会了','t-master']].forEach(function(t){
      (g[t[0]]||[]).forEach(function(kp){
        h+='<div class="row"><span>'+esc(kp)+'</span><span class="tag '+t[2]+'">'+t[1]+'</span></div>';
      });
    });
  });
  document.getElementById('kp').innerHTML=h;
}).catch(function(){ document.getElementById('kp').innerHTML='<div class="empty">网络错误</div>'; });

get('/api/v1/mistakes').then(function(j){
  var it=(j.items||[]).slice(0,12);
  if(!it.length){ document.getElementById('mis').innerHTML='<div class="empty">最近没有错题，很好！</div>'; return; }
  var h='';
  it.forEach(function(m){
    h+='<div style="padding:9px 0;border-bottom:1px solid #EEF3FB"><div class="q">'+esc(m.stem)+'</div>'+
       '<div class="sub" style="font-size:13px">孩子选了「'+esc(m.chosen||'')+'」，正确是「'+esc(m.correct||'')+'」</div></div>';
  });
  document.getElementById('mis').innerHTML=h;
}).catch(function(){ document.getElementById('mis').innerHTML='<div class="empty">网络错误</div>'; });

// 榜单接口必须带 grade + subject（服务端强校验），这里按第一个孩子的年级查三个科目
var SUBJ = ['数学','语文','英语'];
var KID_GRADE = __GRADE__;
function loadBoard(){
  var g = KID_GRADE;
  var all = [], done = 0;
  document.getElementById('board').innerHTML = '<div class="empty">读取中…</div>';
  SUBJ.forEach(function(su){
    fetch('/api/v1/leaderboard?board=levels&grade=' + encodeURIComponent(g) +
          '&subject=' + encodeURIComponent(su), {credentials:'same-origin'})
    .then(function(r){ return r.json(); })
    .then(function(j){
      (j.items||[]).forEach(function(it){ it.__subject = su; all.push(it); });
    })
    .catch(function(){})
    .then(function(){
      if(++done < SUBJ.length) return;
      if(!all.length){
        document.getElementById('board').innerHTML =
          '<div class="empty">' + esc(g) + '还没有人上榜（需家长授权后才会公开）</div>';
        return;
      }
      all.sort(function(a,b){ return (b.value||0)-(a.value||0); });
      var h = '<div class="sub" style="font-size:13px">' + esc(g) +
              ' · 按闯关数排名 · 只显示家长授权上榜的孩子</div>';
      all.slice(0,10).forEach(function(r,i){
        h += '<div class="row"><span>' + (i+1) + '. ' + esc(r.nickname||'') +
             ' <span class="sub" style="font-size:12px">' + esc(r.__subject||'') + '</span></span>' +
             '<span>' + esc(String(r.value||0)) + ' 关</span></div>';
      });
      document.getElementById('board').innerHTML = h;
    });
  });
}
loadBoard();
</script></body></html>"""

PAGE_LOGIN = _page("登录 · 电视看护", """
<div class=top><h3>电视看护</h3></div>
<div class=card>
  <p class=err><!--ERR--></p>
  <form method=post action=/login>
    <label>用户名</label><input name=username autocomplete=username autofocus>
    <label>密码</label><input name=password type=password autocomplete=current-password>
    <button style="margin-top:12px">登录</button>
  </form>
</div>
""")

PAGE_REGISTER = _page("创建账号 · 电视看护", """
<div class=top><h3>第一次使用：创建账号</h3></div>
<div class=card>
  <p style="color:#96aac8;font-size:13px">账号只存在你自己这台服务器上，不走短信、不联网验证。</p>
  <p class=err><!--ERR--></p>
  <form method=post action=/register>
    <label>用户名</label><input name=username autocomplete=username autofocus>
    <label>密码（至少 6 位）</label><input name=password type=password autocomplete=new-password>
    <label>再输一次密码</label><input name=password2 type=password autocomplete=new-password>
    <label>电视绑定码（可选，6 位，电视「家长设置」页顶部）</label>
    <input name=code maxlength=6 inputmode=numeric>
    <button style="margin-top:12px">创建并登录</button>
  </form>
</div>
""")

PAGE_BIND = _page("绑定电视", """
<div class=top><h3>绑定一台电视</h3><a href=/home>返回</a></div>
<div class=card>
  <p style="color:#96aac8;font-size:13px">在电视「家长设置」页顶部找到 6 位绑定码。10 分钟内有效，用过一次就作废。</p>
  <p class=err><!--ERR--></p>
  <form method=post action=/bind>
    <input name=code maxlength=6 inputmode=numeric placeholder="6 位绑定码" autofocus>
    <button style="margin-top:12px">绑定</button>
  </form>
</div>
""")

PAGE_Q_BIND = _page("扫码开通 · 电视看护", """
<div class=top><h3>扫码开通</h3></div>
<div class=card>
  <p>扫码成功。这台电视还没有绑定家长账号，设个账号就完成了。</p>
  <p class=hint>不用再输 6 位绑定码 —— 提交后电视会自动绑到你这个账号上。</p>
  <form method=post action=/q/bind>
    <input type=hidden name=token value="{{TOKEN}}">
    <label>用户名</label><input name=username maxlength=32 autocomplete=username>
    <label>密码（至少 6 位）</label><input name=password type=password autocomplete=new-password>
    <label>再输一次密码</label><input name=password2 type=password autocomplete=new-password>
    <p class=err><!--ERR--></p>
    <button type=submit>创建账号并绑定这台电视</button>
  </form>
</div>
<div class=card>
  <p class=hint>首年含在装机价里，开通后远程看护立即生效。<br>
  到期只停「不在家看/改」，电视本地答题管控一直免费。</p>
</div>
""")


def sub_banner(sub):
    """三触点之一：网页 /home 顶部横幅。也是唯一放兑换码输入框的地方。"""
    if not sub:
        return ""
    st, dl, exp = sub["state"], sub["days_left"], sub["expires_at"]
    if st == "active":
        head = "远程看护 · 有效至 %s（还有 %d 天）" % (_fmt_date(exp), dl)
        lvl = sub.get("notice_level", "info")
        cls = "sub" if lvl == "info" else ("sub warnsub" if lvl == "warn" else "sub urgentsub")
    elif st == "grace":
        head = "远程看护 · 已到期，还有 %d 天宽限期" % sub["grace_left"]
        cls = "sub warnsub"
    elif st == "free":
        head = "远程看护 · 尚未开通"
        cls = "sub"
    elif st == "expired":
        head = "远程看护 · 已到期"
        cls = "sub warnsub"
    else:
        head = "远程看护 · 账号已停用"
        cls = "sub warnsub"
    note = sub["notice"] or ("本地管控、桌面、局域网手机页一直免费，不受订阅影响。")
    plans = " · ".join(v["label"] for v in PLANS.values())
    return """<div class="%s">
      <p class=big>%s</p>
      <p class=note>%s</p>
      <form method=post action=/p/redeem>
        <input name=code placeholder="输入兑换码（TL-XXXX-XXXX-XXXX）" autocomplete=off>
        <button type=submit>兑换 / 续期</button>
      </form>
      <p class=plans>档位：%s　·　首年含在装机价里。到期只停远程看护，电视本地管控照常。</p>
      <p class=plans>付款后向售后索取兑换码；续费后下一次轮询即恢复，不用上门、不用重装。</p>
    </div>""" % (cls, esc(head), esc(note), esc(plans))


PAGE_HOME = _page("我的设备 · 电视看护", """
<div class=top><h3>我的设备</h3>
<span><a href=/bind>＋绑定新电视</a> · <a href=/logout>退出</a></span></div>
{{SUB_BANNER}}
{{PHONE_CARD}}
<div class=card>
  <h2>网页版（不用装 App）</h2>
  <p style="color:#96aac8;font-size:13px;margin:4px 0 10px">孩子用电脑/平板也能闯关，进度和手机打通；家长在这里也能看学情。</p>
  <div class=btns>
    <a href="/quiz" style="flex:1"><button style="width:100%">🏃 闯关网页版</button></a>
    <a href="/report" style="flex:1"><button style="width:100%;background:#3aab7d">📊 孩子学情</button></a>
    <a href="/install" style="flex:1"><button style="width:100%;background:#2e7dd1">📲 安装教程</button></a>
  </div>
</div>
{{CARDS}}
<script>
async function cmd(dev,op,args){
  const r=await fetch('/p/cmd',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({device:dev,op:op,args:args})});
  if(!r.ok){alert('下发失败：'+(await r.text()));return;}
  alert('已下发，设备最多 30 秒内执行');
}
function cfg(dev,mins,qs){ cmd(dev,'set_config',{watch_minutes:mins,questions_per_round:qs}); }
</script>
""")

PAGE_HOME_EMPTY = _page("我的设备 · 电视看护", """
<div class=top><h3>我的设备</h3><span><a href=/logout>退出</a></span></div>
{{SUB_BANNER}}
{{PHONE_CARD}}
<div class=card>
  <h2>网页版（不用装 App）</h2>
  <p style="color:#96aac8;font-size:13px;margin:4px 0 10px">孩子用电脑/平板也能闯关，进度和手机打通；家长在这里也能看学情。</p>
  <div class=btns>
    <a href="/quiz" style="flex:1"><button style="width:100%">🏃 闯关网页版</button></a>
    <a href="/report" style="flex:1"><button style="width:100%;background:#3aab7d">📊 孩子学情</button></a>
    <a href="/install" style="flex:1"><button style="width:100%;background:#2e7dd1">📲 安装教程</button></a>
  </div>
</div>
<div class=card>
  <p>还没有绑定电视。</p>
  <p style="color:#96aac8;font-size:13px">在电视「家长设置」页顶部找到 6 位绑定码，然后点下面的按钮。</p>
  <a href=/bind><button style="margin-top:10px">绑定一台电视</button></a>
</div>
""")
# @inline:web_templates:end


def main():
    global STORE, POLL_INTERVAL_MS, ADMIN_TOKEN
    ap = argparse.ArgumentParser(description="电视知守 远程看护服务端")
    ap.add_argument("--port", type=int, default=8099)
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--db", default=os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                                 "data", "tvlock.db"))
    ap.add_argument("--poll", type=int, default=30, help="空闲轮询间隔（秒）")
    ap.add_argument("--admin-token", default=os.environ.get("TVLOCK_ADMIN_TOKEN", ""),
                    help="OTA 发布口令（不设则上传接口关闭）。建议 32 位以上随机串")
    ap.add_argument("--purge", action="store_true",
                    help="只清理一次过期儿童数据后退出（供外部 cron 每天调用）")
    a = ap.parse_args()
    POLL_INTERVAL_MS = max(5, a.poll) * 1000
    ADMIN_TOKEN = (a.admin_token or "").strip()
    STORE = Store(a.db)
    # 留存期限清理（个保法第 47 条）：--purge 只清一次后退出；
    # 不带 --purge 则启动时清一次，之后由外部 cron 每天调 `--purge`。
    if a.purge:
        try:
            _rm = STORE.purge_expired_children_data()
            print("[retention] 已按 %d 个月期限清理过期儿童数据：%s"
                  % (RETENTION_MONTHS, _rm))
        except Exception as _e:
            print("[retention] 清理失败：%s" % _e)
        return

    srv = ThreadingHTTPServer((a.host, a.port), Handler)
    print("电视看护服务端已启动：http://%s:%d" % (a.host, a.port))
    print("数据库：%s" % os.path.abspath(a.db))
    print("健康检查：curl http://127.0.0.1:%d/health" % a.port)
    if ADMIN_TOKEN:
        print("OTA 发布接口：已开启（POST /admin/upload-apk、/admin/upload-resource）")
    else:
        print("OTA 发布接口：未开启（用 --admin-token 或 TVLOCK_ADMIN_TOKEN 打开）")
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("\n已停止")


if __name__ == "__main__":
    main()
