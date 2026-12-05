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
# @inline-payload:end
