#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成《电视答题锁 · 客户讲解》PPT（16:9，可编辑，含讲稿备注）。

用法：
    python3 scripts/make_pitch_deck.py [输出路径]

设计口径与产品一致：主色 #54A0FF、深蓝字 #3B86E0、墨蓝 #3A4A66、次文字 #8C9AB5、
浅蓝底 #E8F1FF、橙 #FFB15C、成功 #2E9E78、警示 #E26A78。
宣传口径遵守 docs/05 合规红线：不说「护眼/防近视/防住孩子/提高成绩/绝对绕不过」，
口令不称「加密」。
"""
import sys

from pptx import Presentation
from pptx.dml.color import RGBColor
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import MSO_ANCHOR, PP_ALIGN
from pptx.oxml.ns import qn
from pptx.util import Emu, Inches, Pt

FONT = "PingFang SC"
PRIMARY = RGBColor.from_string("54A0FF")
PRIMARY_DK = RGBColor.from_string("3B86E0")
INK = RGBColor.from_string("3A4A66")
SUB = RGBColor.from_string("8C9AB5")
SOFT = RGBColor.from_string("E8F1FF")
SOFT_LINE = RGBColor.from_string("D9E6FB")
ORANGE = RGBColor.from_string("FFB15C")
GOOD = RGBColor.from_string("2E9E78")
BAD = RGBColor.from_string("E26A78")
WHITE = RGBColor.from_string("FFFFFF")

W, H = Inches(13.333), Inches(7.5)
MARGIN = Inches(0.9)
CONTENT_W = W - MARGIN * 2


def _set_font(run, size, color, bold=False):
    f = run.font
    f.name = FONT
    f.size = Pt(size)
    f.bold = bold
    f.color.rgb = color
    rPr = run._r.get_or_add_rPr()
    for tag in ("a:ea", "a:cs"):
        el = rPr.find(qn(tag))
        if el is None:
            el = rPr.makeelement(qn(tag), {})
            rPr.append(el)
        el.set("typeface", FONT)


def text(slide, x, y, w, h, lines, align=PP_ALIGN.LEFT, anchor=MSO_ANCHOR.TOP,
         line_spacing=1.25, space_after=4):
    """lines: [(文字, 字号, 颜色, 加粗), ...]，每个元素一段。"""
    box = slide.shapes.add_textbox(x, y, w, h)
    tf = box.text_frame
    tf.word_wrap = True
    tf.vertical_anchor = anchor
    tf.margin_left = tf.margin_right = 0
    tf.margin_top = tf.margin_bottom = 0
    for i, (s, size, color, bold) in enumerate(lines):
        p = tf.paragraphs[0] if i == 0 else tf.add_paragraph()
        p.alignment = align
        p.line_spacing = line_spacing
        p.space_after = Pt(space_after)
        _set_font(p.add_run(), size, color, bold)
        p.runs[0].text = s
    return box


def rect(slide, x, y, w, h, fill=None, line=None, radius=None, line_w=1.0):
    shape_type = MSO_SHAPE.ROUNDED_RECTANGLE if radius else MSO_SHAPE.RECTANGLE
    shp = slide.shapes.add_shape(shape_type, x, y, w, h)
    if radius:
        shp.adjustments[0] = radius
    if fill is None:
        shp.fill.background()
    else:
        shp.fill.solid()
        shp.fill.fore_color.rgb = fill
    if line is None:
        shp.line.fill.background()
    else:
        shp.line.color.rgb = line
        shp.line.width = Pt(line_w)
    shp.shadow.inherit = False
    style = shp._element.find(qn("p:style"))
    if style is not None:
        shp._element.remove(style)
    if shp.has_text_frame:
        shp.text_frame.word_wrap = True
    return shp


def new_slide(prs, footer_page=None):
    s = prs.slides.add_slide(prs.slide_layouts[6])
    rect(s, Emu(0), Emu(0), W, Inches(0.09), fill=PRIMARY)
    if footer_page:
        text(s, MARGIN, H - Inches(0.62), Inches(7), Inches(0.3),
             [("电视答题锁 · 小米电视上门装机", 9, SUB, False)])
        text(s, W - MARGIN - Inches(0.8), H - Inches(0.62), Inches(0.8), Inches(0.3),
             [(str(footer_page), 9, SUB, False)], align=PP_ALIGN.RIGHT)
    return s


def header(slide, kicker, title, sub=None):
    text(slide, MARGIN, Inches(0.52), CONTENT_W, Inches(0.28),
         [(kicker, 11, PRIMARY_DK, True)])
    text(slide, MARGIN, Inches(0.84), CONTENT_W, Inches(0.62),
         [(title, 30, INK, True)])
    if sub:
        text(slide, MARGIN, Inches(1.52), CONTENT_W, Inches(0.4),
             [(sub, 14, SUB, False)])


def native_table(slide, x, y, w, h, rows, col_widths):
    """PPT Master 口径：数据/对照关系用**原生表格**，不是一堆文本框拼出来的假表。
    原生表格在 PowerPoint 里能改列宽、改单元格、套表格样式，才是「可编辑」的深度。"""
    shape = slide.shapes.add_table(len(rows), len(rows[0]), x, y, w, h)
    tbl = shape.table
    for ci, cw in enumerate(col_widths):
        tbl.columns[ci].width = cw
    for ri, row in enumerate(rows):
        for ci, val in enumerate(row):
            cell = tbl.cell(ri, ci)
            cell.text = val
            cell.margin_left = Inches(0.14)
            cell.margin_right = Inches(0.14)
            cell.margin_top = Inches(0.06)
            cell.margin_bottom = Inches(0.06)
            cell.fill.solid()
            cell.fill.fore_color.rgb = (
                PRIMARY_DK if ri == 0 else
                (RGBColor.from_string("FAFCFF") if ri % 2 == 0 else WHITE))
            for para in cell.text_frame.paragraphs:
                para.line_spacing = 1.1
                for run in para.runs:
                    f = run.font
                    f.name = FONT
                    f.size = Pt(12 if ri == 0 else 12.5)
                    f.bold = (ri == 0)
                    f.color.rgb = WHITE if ri == 0 else INK
                    rPr = run._r.get_or_add_rPr()
                    for tag in ("a:ea", "a:cs"):
                        el = rPr.find(qn(tag))
                        if el is None:
                            el = rPr.makeelement(qn(tag), {})
                            rPr.append(el)
                        el.set("typeface", FONT)
    return shape


def notes(slide, s):
    slide.notes_slide.notes_text_frame.text = s


def build(out):
    prs = Presentation()
    prs.slide_width, prs.slide_height = W, H

    # ── 1 封面 ────────────────────────────────────────────────
    s = prs.slides.add_slide(prs.slide_layouts[6])
    rect(s, Emu(0), Emu(0), W, H, fill=WHITE)
    rect(s, Emu(0), Emu(0), Inches(0.14), H, fill=PRIMARY)
    text(s, MARGIN, Inches(1.72), Inches(6), Inches(0.3),
         [("服务型交付 · 上门装机 · 不是应用商店里的 App", 12, PRIMARY_DK, True)])
    text(s, MARGIN, Inches(2.14), Inches(9), Inches(1.1),
         [("电视答题锁", 54, INK, True)])
    text(s, MARGIN, Inches(3.38), Inches(8.6), Inches(0.6),
         [("把「看电视」变成一件有节奏、有边界的事", 22, PRIMARY_DK, False)])
    text(s, MARGIN, Inches(4.26), Inches(8.4), Inches(1.4), [
        ("• 看满家长设定的时长，屏幕自己出题", 15, INK, False),
        ("• 题目只考孩子学过的内容", 15, INK, False),
        ("• 答对才继续看，答不出来就停在那里", 15, INK, False),
    ], line_spacing=1.5)
    text(s, MARGIN, Inches(6.0), Inches(9), Inches(0.6),
         [("小米电视 · 家长手机远程看护 · 2026 年 11 月", 12, SUB, False)])
    notes(s, "开场先说清楚我们是什么、不是什么：不是商店里下载的 App，是上门把电视改成一个"
             "有规则的环境，按月/年收服务费。不要一上来讲功能，先讲家里晚上那场谈判。")

    # ── 2 场景 ────────────────────────────────────────────────
    s = new_slide(prs, 2)
    header(s, "先说痛点", "每个有电视的家庭，晚上都在重复同一场谈判",
           "「再看一集」「最后一集」——说好的 20 分钟，最后变成一晚上")
    card_w = (CONTENT_W - Inches(0.4)) / 2
    card_h = Inches(3.15)
    top = Inches(2.15)

    rect(s, MARGIN, top, card_w, card_h, fill=RGBColor.from_string("FFF7F8"), line=RGBColor.from_string("FFD9DE"), radius=0.06)
    text(s, MARGIN + Inches(0.45), top + Inches(0.35), card_w - Inches(0.9), Inches(0.4),
         [("现在", 13, BAD, True)])
    text(s, MARGIN + Inches(0.45), top + Inches(0.78), card_w - Inches(0.9), Inches(2.4), [
        ("• 一集接一集，永远是「最后一集」", 15, INK, False),
        ("• 关电视 = 一晚上情绪，家长成了坏人", 15, INK, False),
        ("• 家长在不在家，是两套标准", 15, INK, False),
        ("• 讲道理没用，孩子知道你更怕他哭", 15, INK, False),
    ], line_spacing=1.65)

    x2 = MARGIN + card_w + Inches(0.4)
    rect(s, x2, top, card_w, card_h, fill=RGBColor.from_string("F2FBF7"), line=RGBColor.from_string("CFEBDD"), radius=0.06)
    text(s, x2 + Inches(0.45), top + Inches(0.35), card_w - Inches(0.9), Inches(0.4),
         [("装完之后", 13, GOOD, True)])
    text(s, x2 + Inches(0.45), top + Inches(0.78), card_w - Inches(0.9), Inches(2.4), [
        ("• 时间一到，屏幕自己出题，不用家长开口", 15, INK, False),
        ("• 题只考学过的，孩子答得出来", 15, INK, False),
        ("• 答对继续，答不对就停着，规则说了算", 15, INK, False),
        ("• 家长在不在家，标准都一样", 15, INK, False),
    ], line_spacing=1.65)

    text(s, MARGIN, top + card_h + Inches(0.42), CONTENT_W, Inches(0.6),
         [("一句话：你不再是那个关电视的人，规则才是。", 20, PRIMARY_DK, True)])
    notes(s, "这一段让客户自己说：他家晚上是不是也这样。等他点头再往下，不要抢话。")

    # ── 3 原理 ────────────────────────────────────────────────
    s = new_slide(prs, 3)
    header(s, "它是怎么工作的", "它不把电视锁死，只加一道闸门", "四步，孩子看得懂下一步是什么")
    steps = [
        ("① 看电视", "只累计「视频 App 在前台」的时间\n亮屏、看设置页都不算"),
        ("② 到点", "看满家长设定的时长\n例如 20 分钟"),
        ("③ 出题", "按年级、科目、学习进度出 3 道\n全屏，答完之前屏幕不动"),
        ("④ 放行", "答对即继续，计时清零\n答错就停在那里"),
    ]
    box_w = (CONTENT_W - Inches(0.3) * 3) / 4
    for i, (t, d) in enumerate(steps):
        x = MARGIN + (box_w + Inches(0.3)) * i
        rect(s, x, Inches(2.3), box_w, Inches(2.25), fill=SOFT, line=SOFT_LINE, radius=0.08)
        text(s, x + Inches(0.32), Inches(2.55), box_w - Inches(0.6), Inches(0.4),
             [(t, 18, PRIMARY_DK, True)])
        text(s, x + Inches(0.32), Inches(3.05), box_w - Inches(0.6), Inches(1.3),
             [(line, 13, INK, False) for line in d.split("\n")], line_spacing=1.45)
        if i < 3:
            text(s, x + box_w + Inches(0.04), Inches(3.15), Inches(0.25), Inches(0.4),
                 [("→", 20, SUB, True)], align=PP_ALIGN.CENTER)

    rect(s, MARGIN, Inches(4.95), CONTENT_W, Inches(1.15), fill=RGBColor.from_string("F7FAFF"), line=SOFT_LINE, radius=0.05)
    text(s, MARGIN + Inches(0.4), Inches(5.18), CONTENT_W - Inches(0.8), Inches(0.75), [
        ("电视还是那台电视，动画片还是那些动画片——只是到点的时候，多了一道必须自己跨过去的门。",
         15, INK, False),
        ("答完题自动回到刚才那个 App，不用重新找进度。", 13, SUB, False),
    ], line_spacing=1.4)
    notes(s, "重点讲第①步：不是亮屏就计时，只算看视频的时间，所以孩子写作业、上网课不会被误伤。")

    # ── 4 数字墙 ──────────────────────────────────────────────
    s = new_slide(prs, 4)
    header(s, "几个关键数字", "不是拍脑袋的设计，每个数都有出处")
    nums = [
        ("5 秒", "计时心跳粒度", "只累计视频 App 在前台的时长，不按亮屏算"),
        ("2,428", "题库题量", "服务端下发，带签名校验，防止被替换"),
        ("1–6", "年级覆盖", "数学 / 语文 / 英语，可按科目多选"),
        ("60 秒", "家长设置冷却", "刚设完规则，孩子重开也进不去第二次"),
    ]
    box_w = (CONTENT_W - Inches(0.35) * 3) / 4
    for i, (n, label, d) in enumerate(nums):
        x = MARGIN + (box_w + Inches(0.35)) * i
        rect(s, x, Inches(2.15), box_w, Inches(2.62), fill=WHITE, line=SOFT_LINE, radius=0.07)
        rect(s, x, Inches(2.15), box_w, Inches(0.06), fill=PRIMARY)
        text(s, x + Inches(0.35), Inches(2.46), box_w - Inches(0.6), Inches(0.86),
             [(n, 40, PRIMARY_DK, True)])
        text(s, x + Inches(0.35), Inches(3.38), box_w - Inches(0.6), Inches(0.35),
             [(label, 15, INK, True)])
        text(s, x + Inches(0.35), Inches(3.84), box_w - Inches(0.6), Inches(1.1),
             [(d, 12.5, SUB, False)], line_spacing=1.5)
    text(s, MARGIN, Inches(5.28), CONTENT_W, Inches(0.9),
         [("这些数字全部写在合同和《家长交付卡》里，装机当天会逐条讲给家长。", 13, SUB, False)])
    notes(s, "题量说 2,428 就够，不要夸大成「海量题库」。60 秒冷却这条最能让家长安心，"
             "因为它防的是「家长刚走孩子就重开」这个真实场景。")

    # ── 5 家长三入口 ───────────────────────────────────────────
    s = new_slide(prs, 5)
    header(s, "家长怎么用", "三个入口，一套规则", "在哪里改都一样，改一次，账号下所有电视同步生效")
    entries = [
        ("电视端 · 家长设置", "输入家长口令进入\n看今天时长、答题数，改规则", "客厅里就能改"),
        ("手机 App · 答题锁", "每台电视一张卡\n查看状态、放行、强制休息", "躺床上也能改"),
        ("手机浏览器 /home", "和 App 能力对等\n电脑上也能操作", "不装 App 也能用"),
    ]
    box_w = (CONTENT_W - Inches(0.35) * 2) / 3
    for i, (t, d, tag) in enumerate(entries):
        x = MARGIN + (box_w + Inches(0.35)) * i
        rect(s, x, Inches(2.35), box_w, Inches(2.5), fill=WHITE, line=SOFT_LINE, radius=0.07)
        text(s, x + Inches(0.38), Inches(2.62), box_w - Inches(0.7), Inches(0.4),
             [(t, 17, INK, True)])
        text(s, x + Inches(0.38), Inches(3.12), box_w - Inches(0.7), Inches(1.1),
             [(line, 13, INK, False) for line in d.split("\n")], line_spacing=1.5)
        rect(s, x + Inches(0.38), Inches(4.26), Inches(1.62), Inches(0.38), fill=SOFT, line=None, radius=0.5)
        text(s, x + Inches(0.38), Inches(4.35), Inches(1.62), Inches(0.3),
             [(tag, 10, PRIMARY_DK, True)], align=PP_ALIGN.CENTER)

    rect(s, MARGIN, Inches(5.15), CONTENT_W, Inches(1.0), fill=SOFT, line=None, radius=0.05)
    text(s, MARGIN + Inches(0.4), Inches(5.34), CONTENT_W - Inches(0.8), Inches(0.6), [
        ("一份配置：观看时长 / 每轮题数 / 休息间隔 / 年级 / 科目 / 游戏管控 —— 改动时自动推给该账号下所有电视。",
         13.5, PRIMARY_DK, True)])
    notes(s, "家长最容易被打动的是「躺床上也能改」。现场可以掏出手机演示一下设备卡。")

    # ── 6 四道防线 ────────────────────────────────────────────
    s = new_slide(prs, 6)
    header(s, "孩子会不会绕过去", "我们假设孩子一定会想办法", "所以下面每一条，都是被孩子试过、然后补上的")
    rows = [
        ("家长口令 = 当前时间「时 + 分」之和倒过来（16:34→05），每分钟变一次", "屏上只显示时间，规则只印在《家长交付卡》上"),
        ("试错只有 1 次，输错立即锁定", "不是「连错 5 次才锁」，没有试探余地"),
        ("锁定时长 = 家长设定的观看阈值（默认 10 分钟）", "不是 30 秒，熬一下就过去的窗口期已经没有了"),
        ("进过一次家长设置，60 秒内不能再进", "防的是「家长刚离开，孩子马上重开」"),
        ("时间以网络校时为准（手机端已上线，电视端同步中）", "把手机时间改掉，也算不出正确口令"),
    ]
    # 2.3.3：换成原生表格（PPT Master 口径），顺手把每条压到一行，别写成文字墙。
    table_rows = [("机制", "为什么孩子破不了")] + [
        ("口令每分钟变一次（时+分之和倒序）", "屏上只有时间，规则印在交付卡"),
        ("试错 1 次，错了立即锁定", "没有「连错 5 次」的试探余地"),
        ("锁定 = 家长设的观看阈值", "不是 30 秒，熬不过去"),
        ("进过设置，60 秒内不能再进", "防家长刚走孩子就重开"),
        ("时间以网络校时为准", "改手机时间也算不出"),
    ]
    native_table(s, MARGIN, Inches(2.25), CONTENT_W, Inches(3.9),
                 table_rows, [Inches(6.9), Inches(4.6)])
    text(s, MARGIN, Inches(6.35), CONTENT_W, Inches(0.5),
         [("说清楚：这是防顺手蒙的轻量机制，不是密码学加密。家里有人懂命令行，本来就能卸载。",
           11.5, SUB, False)])
    notes(s, "这一页是全场最硬的。家长问「孩子会不会破解」时，直接翻到这里，一条一条念。"
             "最后一句要主动说，主动交代边界比被问出来可信。")

    # ── 7 不考没学的 ──────────────────────────────────────────
    s = new_slide(prs, 7)
    header(s, "题目从哪来", "最重要的是这条：不考没学的", "孩子答不出来，通常不是不会，是题超纲了")
    filters = [
        ("年级", "一到六年级，按孩子实际年级出题"),
        ("科目", "数学 / 语文 / 英语，可不限或指定多选"),
        ("学习进度", "只出「学过章节」以内的题，随周次推进"),
    ]
    y = Inches(2.3)
    for i, (t, d) in enumerate(filters):
        rect(s, MARGIN, y, Inches(1.9), Inches(0.72), fill=SOFT, line=None, radius=0.12)
        text(s, MARGIN, y + Inches(0.18), Inches(1.9), Inches(0.4),
             [(t, 15, PRIMARY_DK, True)], align=PP_ALIGN.CENTER)
        text(s, MARGIN + Inches(2.25), y + Inches(0.16), Inches(4.4), Inches(0.5),
             [(d, 13.5, INK, False)])
        y += Inches(0.95)

    rect(s, MARGIN + Inches(7.0), Inches(2.3), CONTENT_W - Inches(7.0), Inches(2.6),
         fill=RGBColor.from_string("F7FAFF"), line=SOFT_LINE, radius=0.06)
    text(s, MARGIN + Inches(7.35), Inches(2.55), CONTENT_W - Inches(7.7), Inches(2.2), [
        ("题不够怎么办？", 15, INK, True),
        ("自动退回上一级范围，绝不会卡在「没题可出」。", 12.5, SUB, False),
        ("", 6, SUB, False),
        ("进度怎么走？", 15, INK, True),
        ("电视端按日历周推进；手机端每答对 20 道升一级。", 12.5, SUB, False),
    ], line_spacing=1.35)
    text(s, MARGIN, Inches(5.45), CONTENT_W, Inches(0.9), [
        ("这句话可以写进合同：题目只考孩子学过的内容。答不出来，是时间到了，不是故意为难他。",
         15, PRIMARY_DK, True)])
    notes(s, "如果客户孩子在旁边，这一页最容易当场获得孩子的好感——他其实也怕答不出来。")

    # ── 8 用眼 ────────────────────────────────────────────────
    s = new_slide(prs, 8)
    header(s, "还有一个家长都在意的事", "用眼时长管理与休息提醒",
           "注意我们的说法：管时长、提醒休息，不做任何功效宣称")
    rect(s, MARGIN, Inches(2.3), Inches(6.1), Inches(2.5), fill=WHITE, line=SOFT_LINE, radius=0.06)
    text(s, MARGIN + Inches(0.42), Inches(2.55), Inches(5.3), Inches(2.2), [
        ("怎么触发", 15, INK, True),
        ("看满设定时长 → 全屏休息页", 12.5, INK, False),
        ("家长预设时长，电视自己倒计时", 12.5, INK, False),
        ("", 8, SUB, False),
        ("怎么调", 15, INK, True),
        ("「每看 X 分钟 / 休息 Y 分钟」都由家长定", 12.5, INK, False),
    ], line_spacing=1.35)
    rect(s, MARGIN + Inches(6.5), Inches(2.3), CONTENT_W - Inches(6.5), Inches(2.5),
         fill=RGBColor.from_string("FFF9F2"), line=RGBColor.from_string("FFE3C2"), radius=0.06)
    text(s, MARGIN + Inches(6.9), Inches(2.58), CONTENT_W - Inches(7.3), Inches(1.9), [
        ("为什么不说「护眼」", 14, RGBColor.from_string("C77A18"), True),
        ("未成年人功效宣称需医疗器械资质", 12.5, INK, False),
        ("我们承诺：到点就停、按设定节奏停", 12.5, INK, False),
        ("", 6, SUB, False),
        ("也不说「提高成绩」——口算题不是卖点", 12.5, SUB, False),
    ], line_spacing=1.4)
    text(s, MARGIN, Inches(5.08), CONTENT_W, Inches(0.8), [
        ("同样地：不承诺「防止孩子看电视」，只承诺「按家长设定的节奏暂停」。",
         14, SUB, False)])
    notes(s, "合规页，别省。客户如果是渠道/机构，这页反而加分——说明我们知道边界在哪。")

    # ── 9 远程看护 ────────────────────────────────────────────
    s = new_slide(prs, 9)
    header(s, "你不在家的时候", "远程看护：手机上看得到、管得住", "两条通道能力对等：手机 App 和手机浏览器")
    items = [
        ("看", "每台电视一张卡：在线状态、今天看了多久、答了几轮题"),
        ("管", "免打扰 / 放行一次 / 强制休息，点一下就生效"),
        ("改", "观看时长、每轮题数、年级科目，改完自动推送"),
        ("守", "远程操作要订阅有效才放行，判断在服务端，客户端改不了"),
    ]
    y = Inches(2.25)
    for t, d in items:
        rect(s, MARGIN, y, Inches(0.62), Inches(0.62), fill=SOFT, line=None, radius=0.3)
        text(s, MARGIN, y + Inches(0.13), Inches(0.62), Inches(0.4),
             [(t, 16, PRIMARY_DK, True)], align=PP_ALIGN.CENTER)
        text(s, MARGIN + Inches(0.95), y + Inches(0.1), Inches(9.6), Inches(0.5),
             [(d, 14.5, INK, False)])
        y += Inches(0.95)
    text(s, MARGIN, Inches(6.2), CONTENT_W, Inches(0.6), [
        ("订阅到期只停「远程看护」——本地管控照常工作，孩子不会因为没续费就放飞。", 13, SUB, False)])
    notes(s, "强调「到期不停本地管控」，这是信任点：家长最怕的是订阅停了规矩就没了。")

    # ── 10 交付 ───────────────────────────────────────────────
    s = new_slide(prs, 10)
    header(s, "怎么交付", "上门装机，一次大约半小时", "为什么必须上门：它要用系统级权限，商店里的 App 做不到")
    steps = [
        ("1 约时间", "确认电视型号与系统版本\n提前说清家里要有网"),
        ("2 装机", "替换电视桌面、装手机端\n配置账号与规则"),
        ("3 授权", "权限由家长本人开\n本人签字，我们不代授"),
        ("4 交付", "《家长交付卡》+ 验收单\n现场教一遍怎么改规则"),
    ]
    box_w = (CONTENT_W - Inches(0.3) * 3) / 4
    for i, (t, d) in enumerate(steps):
        x = MARGIN + (box_w + Inches(0.3)) * i
        rect(s, x, Inches(2.35), box_w, Inches(1.98), fill=WHITE, line=SOFT_LINE, radius=0.07)
        text(s, x + Inches(0.33), Inches(2.6), box_w - Inches(0.6), Inches(0.4),
             [(t, 15, PRIMARY_DK, True)])
        text(s, x + Inches(0.33), Inches(3.08), box_w - Inches(0.6), Inches(1.3),
             [(line, 12.5, INK, False) for line in d.split("\n")], line_spacing=1.45)
    rect(s, MARGIN, Inches(4.82), CONTENT_W, Inches(1.05), fill=SOFT, line=None, radius=0.05)
    text(s, MARGIN + Inches(0.4), Inches(5.01), CONTENT_W - Inches(0.8), Inches(0.7), [
        ("交付物：电视端 + 手机端 + 运维助手三个安装包、一张《家长交付卡》（正卡 + 备用卡）、一份验收单。",
         13.5, PRIMARY_DK, True),
        ("卡上印的是家长口令规则和我们的服务电话——屏幕上永远不出现算法。", 12, SUB, False),
    ], line_spacing=1.35)
    notes(s, "把「上门」讲成优势：系统级权限、现场授权、当面教学，这三点是 App 卖不了的。")

    # ── 11 隐私 ───────────────────────────────────────────────
    s = new_slide(prs, 11)
    header(s, "数据与隐私", "只收必要的，只留 12 个月", "孩子的东西，能少收就少收")
    left = [
        ("我们收什么", "观看时长、答题对错、设备在线状态、家长设的规则"),
        ("我们不留什么", "不录音、不录像、不读聊天记录、不采集通讯录与位置"),
    ]
    y = Inches(2.3)
    for t, d in left:
        text(s, MARGIN, y, Inches(5.6), Inches(0.35), [(t, 15, INK, True)])
        text(s, MARGIN, y + Inches(0.4), Inches(5.7), Inches(0.8), [(d, 12.5, INK, False)], line_spacing=1.4)
        y += Inches(1.25)
    rect(s, MARGIN + Inches(6.4), Inches(2.3), CONTENT_W - Inches(6.4), Inches(2.55),
         fill=RGBColor.from_string("F2FBF7"), line=RGBColor.from_string("CFEBDD"), radius=0.06)
    text(s, MARGIN + Inches(6.8), Inches(2.58), CONTENT_W - Inches(7.2), Inches(2.1), [
        ("12 个月", 30, GOOD, True),
        ("数据留存上限，到期由服务端自动清理。", 12.5, INK, False),
        ("", 6, SUB, False),
        ("家长可随时要求导出与删除。", 12.5, INK, False),
        ("权限由家长本人开启并签字确认。", 12.5, INK, False),
    ], line_spacing=1.35)
    text(s, MARGIN, Inches(5.2), CONTENT_W, Inches(0.8), [
        ("本产品仅侧载交付、不上架应用商店——因为它需要系统级权限，商店政策不适用。", 12.5, SUB, False)])
    notes(s, "被问「你们会不会看我孩子」时，这页直接给：不录音不录像、12 个月上限、家长可删。")

    # ── 12 适配与边界 ─────────────────────────────────────────
    s = new_slide(prs, 12)
    header(s, "哪些电视能用", "机型分级，不做「通用」承诺", "同型号不同固件都可能不一样，所以我们先测再卖")
    grades = [
        ("A", "完整可用", "可接管桌面、可授权、重启自恢复，可签服务", GOOD),
        ("B", "实测可用，条款要写清", "小米电视 S55（本机实测）", PRIMARY_DK),
        ("C", "只能部分工作", "不承诺交付", ORANGE),
        ("D", "明确不支持", "不接单", BAD),
    ]
    y = Inches(2.3)
    for g, t, d, c in grades:
        rect(s, MARGIN, y, Inches(0.55), Inches(0.55), fill=c, line=None, radius=0.15)
        text(s, MARGIN, y + Inches(0.1), Inches(0.55), Inches(0.4),
             [(g, 16, WHITE, True)], align=PP_ALIGN.CENTER)
        text(s, MARGIN + Inches(0.85), y + Inches(0.12), Inches(3.6), Inches(0.4), [(t, 14.5, INK, True)])
        text(s, MARGIN + Inches(4.7), y + Inches(0.14), Inches(6.4), Inches(0.4), [(d, 12.5, SUB, False)])
        y += Inches(0.85)
    rect(s, MARGIN, Inches(5.85), CONTENT_W, Inches(0.72), fill=RGBColor.from_string("FFF9F2"),
         line=RGBColor.from_string("FFE3C2"), radius=0.05)
    text(s, MARGIN + Inches(0.35), Inches(6.02), CONTENT_W - Inches(0.7), Inches(0.45), [
        ("已知边界（会写进合同）：断电重启后电视可能关闭调试通道，需要上门或家长配合开一次；固件大版本更新可能重置桌面归属。",
         11.5, RGBColor.from_string("A9762A"), False)])
    notes(s, "别把样机结论当通用结论。客户问「我家电视行不行」，答：先报型号，我们查或上门测。")

    # ── 13 不承诺 ─────────────────────────────────────────────
    s = new_slide(prs, 13)
    header(s, "我们把话说在前面", "这四件事，我们不承诺", "讲清楚边界，比讲得天花乱坠更容易成交")
    dis = [
        ("「防止孩子看电视」", "我们做的是按家长设定的节奏暂停，不是让他不看。"),
        ("「提高成绩」", "只保证题目不超纲、不考没学的，成绩取决于学习本身。"),
        ("「绝对绕不过」", "家里有人懂命令行、会刷机，本来就能卸载。这是事实，写进合同边界。"),
        ("「加密级安全」", "家长口令是防顺手蒙的轻量机制，每分钟变、屏上不显示算法，但它是规则，不是加密。"),
    ]
    y = Inches(2.25)
    for t, d in dis:
        rect(s, MARGIN, y, CONTENT_W, Inches(0.92), fill=WHITE, line=SOFT_LINE, radius=0.05)
        rect(s, MARGIN + Inches(0.02), y + Inches(0.12), Inches(0.07), Inches(0.68), fill=BAD, radius=0.03)
        text(s, MARGIN + Inches(0.42), y + Inches(0.14), Inches(4.3), Inches(0.5), [(t, 15, INK, True)])
        text(s, MARGIN + Inches(4.9), y + Inches(0.2), Inches(6.9), Inches(0.6), [(d, 12.5, SUB, False)],
             line_spacing=1.3)
        y += Inches(1.03)
    notes(s, "这一页是信任页。敢把不承诺摆出来的人，说的话才可信。")

    # ── 14 订阅 ───────────────────────────────────────────────
    s = new_slide(prs, 14)
    header(s, "怎么收费", "远程看护订阅制，首年含装机", "本地管控永久有效，订阅管的是「你不在家时的远程能力」")
    plans = [
        ("月付", "¥ 9.9", "按月续", False),
        ("季付", "¥ 27", "省 2.7 元", False),
        ("年付", "¥ 99", "省 19.8 元 · 首年含装机", True),
    ]
    box_w = (CONTENT_W - Inches(0.35) * 2) / 3
    for i, (t, p, d, hot) in enumerate(plans):
        x = MARGIN + (box_w + Inches(0.35)) * i
        fill = SOFT if hot else WHITE
        rect(s, x, Inches(2.3), box_w, Inches(2.35), fill=fill, line=PRIMARY if hot else SOFT_LINE, radius=0.07,
             line_w=2.0 if hot else 1.0)
        text(s, x + Inches(0.4), Inches(2.55), box_w - Inches(0.8), Inches(0.35), [(t, 14, PRIMARY_DK, True)])
        text(s, x + Inches(0.4), Inches(2.95), box_w - Inches(0.8), Inches(0.7), [(p, 32, INK, True)])
        text(s, x + Inches(0.4), Inches(3.75), box_w - Inches(0.8), Inches(0.6), [(d, 12, SUB, False)],
             line_spacing=1.3)
        if hot:
            text(s, x + Inches(0.4), Inches(4.25), box_w - Inches(0.8), Inches(0.3),
                 [("推荐", 10.5, PRIMARY_DK, True)])
    rect(s, MARGIN, Inches(4.95), CONTENT_W, Inches(1.25), fill=RGBColor.from_string("F7FAFF"), line=SOFT_LINE, radius=0.05)
    text(s, MARGIN + Inches(0.4), Inches(5.14), CONTENT_W - Inches(0.8), Inches(0.95), [
        ("到期只停远程看护，本地答题管控照常 —— 不续费不会让家里的规矩消失。", 14, PRIMARY_DK, True),
        ("年费含：系统更新、重启后的远程复检（需要你配合开一次调试通道，或我们上门）。", 12, SUB, False),
    ], line_spacing=1.35)
    notes(s, "先讲「到期不停本地」，再讲价格。价格最后说，且不要一上来就报年付。")

    # ── 15 下一步 ─────────────────────────────────────────────
    s = new_slide(prs, 15)
    header(s, "怎么开始", "三步，今晚就能定第一步")
    steps = [
        ("① 报一下你家电视型号", "或者直接约我们上门测，10 分钟能判断能不能用"),
        ("② 约时间装机", "大约半小时，装完当场演示、当场改规则"),
        ("③ 一周后回访", "看看时长设得合不合适，帮你调一次"),
    ]
    y = Inches(2.35)
    for i, (t, d) in enumerate(steps):
        rect(s, MARGIN, y, Inches(5.0), Inches(0.95), fill=SOFT, line=None, radius=0.07)
        text(s, MARGIN + Inches(0.35), y + Inches(0.13), Inches(4.4), Inches(0.4), [(t, 15, PRIMARY_DK, True)])
        text(s, MARGIN + Inches(0.35), y + Inches(0.52), Inches(4.4), Inches(0.35), [(d, 11.5, SUB, False)])
        y += Inches(1.15)
    rect(s, MARGIN + Inches(5.6), Inches(2.35), CONTENT_W - Inches(5.6), Inches(3.4),
         fill=WHITE, line=SOFT_LINE, radius=0.06)
    text(s, MARGIN + Inches(6.0), Inches(2.65), CONTENT_W - Inches(6.4), Inches(2.9), [
        ("留白：联系与承诺", 15, INK, True),
        ("微信 / 电话：（装机时填写）", 12.5, SUB, False),
        ("装机后 7 天内不满意，全额退款，电视恢复原桌面。", 12.5, SUB, False),
        ("这一条敢写，是因为恢复步骤我们每次都留了还原单。", 12, SUB, False),
    ], line_spacing=1.5)
    notes(s, "结尾不要问「你考虑一下」——直接问「你家电视什么型号」，把决策缩到一步。")

    prs.save(out)
    return prs


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "/Users/yxy/Projects/tvlock/deliverables/答题锁-客户讲解-20261110.pptx"
    p = build(out)
    print(f"saved: {out}  slides={len(p.slides)}")
