"""判分纯函数（P5b 模块化抽出，构建时内联回 remote_server.py）。

本模块是开发态真相源；部署态仍是单文件 remote_server.py（Dockerfile 只 COPY 两文件、
supervisor 只回滚单文件、self-update 推单文件字节）。tools/build_server.py 负责把
@payload 之间的原样字节内联回主文件，--check 保证两边不漂移。
零外部依赖，只用标准库 unicodedata / difflib； WRITE_TYPES 常量随函数一起搬迁。
"""
import difflib  # 仅开发态 import；内联 payload 自带主文件已 import 的 difflib
import unicodedata  # 仅开发态 import；内联 payload 自带主文件已 import 的 unicodedata

# @inline-payload:begin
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
# @inline-payload:end
