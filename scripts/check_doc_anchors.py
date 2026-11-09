#!/usr/bin/env python3
# 文档行号锚点体检（只读，不改文件）
#
#   python3 scripts/check_doc_anchors.py           # 只列"疑似漂移"的引用
#   python3 scripts/check_doc_anchors.py --all     # 全列（含对得上的）
#
# 为什么需要它：docs/ 里有上百处 `Foo.java:123` 形式的行号引用。代码一改，
# 这些数字就悄悄失真 —— 而且失真是**静默**的：读者会以为"文档说了在 123 行"，
# 打开发现是别的东西，然后开始怀疑整份文档。g34 交付前就靠它抓出 6 处
# docs/11 与 docs/14 的漂移（GateService 心跳、settings 分类、readInt 上下限等）。
#
# 判定方式（两步，都是启发式，最终以人读为准）：
#   1. 文档那一句里点到的符号名（`readInt` / `handler.post(tick)` …）是否落在
#      引用行号 ±10 行内；
#   2. 或该句里照抄的**中文串**（日志文案、屏上标题）是否落在同一窗口 ——
#      这一条最可靠，因为文档里引用的中文几乎都是从源码复制过去的。
# 两个都不成立 → 标 DRIFT，并给出"该符号最近落点"作为建议值。
#
# 注意：docs/10 这类**缺陷复盘**文档里的行号是历史快照（带「g31」/「g32」前缀），
# 它们本来就该和今天的源码对不上，报 DRIFT 属正常，不要照着改。
import os, re, sys, glob

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "KioskLauncher/app/src/main/java")

FILES = {}
for dp, dn, fn in os.walk(SRC):
    for n in fn:
        if n.endswith(".java"):
            FILES.setdefault(n, os.path.join(dp, n))
CACHE = {}

REF = re.compile(r"([A-Za-z][A-Za-z0-9_]*\.java):(\d+)(?:\s*[-–]\s*(\d+))?")
TOK = re.compile(r"[A-Za-z_][A-Za-z0-9_]{3,}")
STOP = {"java", "this", "true", "false", "null", "docs", "private", "public",
        "static", "final", "return", "void", "int", "String", "View", "GateDiag",
        "GateState", "MainActivity", "GateService", "GateCommandReceiver",
        "ParentSettingsActivity", "LicenseManager", "LicenseCrypto", "QuizActivity",
        "RestActivity", "LanServer", "BootReceiver", "HomeKeyService"}


def body(name):
    if name not in CACHE:
        p = FILES.get(name)
        CACHE[name] = (open(p, encoding="utf-8", errors="replace").read().splitlines()
                       if p else None)
    return CACHE[name]


def toks(text):
    out = set()
    for m in re.finditer(r"`([^`]*)`", text):
        inner = re.sub(r"%[sd]|…", " ", m.group(1))
        for t in TOK.findall(inner):
            if t not in STOP and "=" not in t:
                out.add(t)
    for t in TOK.findall(text):
        if t not in STOP:
            out.add(t)
    return out


def nearest(lines, tok, at):
    hits = [i + 1 for i, s in enumerate(lines) if tok in s]
    return min(hits, key=lambda h: abs(h - at)) if hits else None


def main():
    show_all = "--all" in sys.argv
    rows, ok, bad = [], 0, 0
    for doc in sorted(glob.glob(os.path.join(ROOT, "docs/*.md"))):
        lines = open(doc, encoding="utf-8", errors="replace").read().splitlines()
        for idx, line in enumerate(lines):
            for m in REF.finditer(line):
                name, a, b = m.group(1), int(m.group(2)), m.group(3)
                src = body(name)
                if src is None or a > len(src):
                    rows.append(("NOFILE" if src is None else "OUTOFRANGE",
                                 doc, idx + 1, name, a, None, line.strip()))
                    continue
                ctx = (lines[idx - 1] + " " + line) if idx else line
                cand = {c for c in toks(ctx) if not c.isdigit()}
                end = int(b) if b else a
                win = "\n".join(src[max(0, a - 10):end + 10])
                cjk = re.findall(r"[\u4e00-\u9fff]{4,}", line)
                if (cand and any(c in win for c in cand)) or any(c in win for c in cjk):
                    ok += 1
                    if show_all:
                        rows.append(("OK", doc, idx + 1, name, a, None, line.strip()))
                    continue
                sug = None
                for c in cand:
                    h = nearest(src, c, a)
                    if h is not None and (sug is None or abs(h - a) < abs(sug - a)):
                        sug = h
                bad += 1
                rows.append(("DRIFT", doc, idx + 1, name, a, sug, line.strip()))

    for kind, doc, ln, name, a, sug, text in rows:
        extra = "" if sug is None else "  建议 → %s:%d" % (name, sug)
        print("[%s] %s:%d  %s:%d%s" % (kind, os.path.basename(doc), ln, name, a, extra))
        print("    %s" % text[:160])
        src = body(name)
        if src and a <= len(src):
            print("    实际: %s" % src[a - 1].strip()[:160])
        if sug and src:
            print("    建议落点: %s" % src[sug - 1].strip()[:160])
        print()
    print("锚点 %d 处对得上 / %d 处疑似漂移" % (ok, bad))
    return 0


if __name__ == "__main__":
    sys.exit(main())
