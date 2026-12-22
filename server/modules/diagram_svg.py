"""题干→SVG 图解（P5b 模块化抽出，构建时内联回 remote_server.py）。

本模块是开发态真相源；部署态仍是单文件 remote_server.py（Dockerfile 只 COPY 两文件、
supervisor 只回滚单文件、self-update 推单文件字节）。tools/build_server.py 负责把
@payload 之间的原样字节内联回主文件，--check 保证两边不漂移。
零外部依赖，只用标准库 re；dict / sqlite3.Row 通吃。
"""
import re  # 仅开发态 import；内联 payload 自带主文件已 import 的 re

# @inline-payload:begin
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


# @inline-payload:end
