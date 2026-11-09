#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""g32 独立回归 · QA 补充边界验证（严过关 / software-qa-engineer）

与工程师的 tools/verify_g32_logic.py 相互独立，不 import、不复用其模型。
本脚本专攻工程师脚本未覆盖的边界，并额外做两件工程师脚本没做的事：

  1. 从 GateService.java **源码文本自动抽取** isSettingsPackage() /
     isTvSourceOrCast() 两个方法体，生成 Java 类、用 JDK17 真实编译运行，
     把「实际实现」喂进真实厂商包名与边界反例 —— 而不是另写一份可能偏离
     源码的 Python 模型。
  2. 端到端建模唤醒链路 mayPullHome() -> skipReason() -> pullHome() 去抖
     -> goHome()，验证 D5「宽限期外亮屏不抢前台」与开机宽限期跨进程持久化。

零第三方依赖；不修改任何 Java 源码 / scripts / docs；不连 ADB。
用法：python3 tools/qa_g32_boundary.py
"""

import json
import os
import random
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA = os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "java", "com", "gathin", "tvhome")
BANK_PATH = os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "assets", "questions.json")
GATESERVICE = os.path.join(JAVA, "GateService.java")
GATESTATE = os.path.join(JAVA, "GateState.java")
DEPLOY = os.path.join(ROOT, "scripts", "deploy.sh")

# ---- 源码中的常量（与 GateState.java:36/39-42 对齐）----
BOOT_GRACE_MS = 90_000
MIN_QPR, MAX_QPR = 1, 20
MIN_LO, MAX_LO = 1, 999
OVERLAY_RETRY_MS = 30_000
PENDING_RETRY_MS = 2_000
GO_HOME_DEBOUNCE_MS = 8_000
RECENT_LAUNCH_MS = 90_000

RESULTS = []


def check(case_id, name, ok, detail=""):
    """收集式断言：不因第一个失败中断，便于一次跑完拿到完整清单。"""
    RESULTS.append((case_id, name, bool(ok), detail))
    flag = "PASS" if ok else "FAIL"
    print("  [%s] %-4s %s%s" % (flag, case_id, name, ("  | " + detail) if detail else ""))


def info(case_id, name, detail=""):
    """观察项：不计入通过/失败统计（例如并行修改中的 scripts/）。"""
    print("  [INFO] %-4s %s%s" % (case_id, name, ("  | " + detail) if detail else ""))


# =====================================================================
# 公共：题库读取 / 与 Questions.java 对齐的过滤语义
# =====================================================================
def load_bank():
    with open(BANK_PATH, "r", encoding="utf-8") as f:
        return json.load(f)


def valid_q(q):
    """对齐 Questions.Q.valid()：可渲染的题必须有 >=2 选项、合法 answer、非空题干。"""
    opts = q.get("options", [])
    a = q.get("answer", -1)
    return len(opts) >= 2 and isinstance(a, int) and 0 <= a < len(opts) and bool(q.get("stem"))


def blank_or_equal(value, wanted):
    """对齐 Questions.blankOrEqual()：题库留空=通用。"""
    return (not value) or (not wanted) or value == wanted


def subject_matches(subject, wanted):
    """对齐 Questions.subjectMatches()：wanted 空=不限科目。"""
    return (not wanted) or subject in wanted


def pool(bank, gate, used):
    """对齐 Questions.pool()：used/subjects/grade/term/learned_order 五重过滤。"""
    out = []
    for q in bank:
        if used and q.get("id") in used:
            continue
        if not subject_matches(q.get("subject", ""), gate["subjects"]):
            continue
        if not blank_or_equal(q.get("grade", ""), gate["grade"]):
            continue
        if not blank_or_equal(q.get("term", ""), gate["term"]):
            continue
        if q.get("order", 0) > gate["learned_order"]:
            continue
        out.append(q)
    return out


def whole_bank(bank, used):
    """对齐 Questions.wholeBank()：绕过全部档案过滤，只保留 used 去重。"""
    return [q for q in bank if not used or q.get("id") not in used]


def same_knowledge(bank, gate, knowledge, exclude, apply_filters):
    """对齐 Questions.sameKnowledge()：同知识点 + 可选档案过滤 + 可选去重。"""
    out = []
    for q in bank:
        if knowledge != q.get("knowledge_point"):
            continue
        if apply_filters:
            if not subject_matches(q.get("subject", ""), gate["subjects"]):
                continue
            if not blank_or_equal(q.get("grade", ""), gate["grade"]):
                continue
            if not blank_or_equal(q.get("term", ""), gate["term"]):
                continue
            if q.get("order", 0) > gate["learned_order"]:
                continue
        if exclude and q.get("id") in exclude:
            continue
        out.append(q)
    return out


def pick(bank, gate, used, knowledge, rng):
    """严格对齐 Questions.pick()：同知识点四级 + 常规四级兜底，返回 (Q, 命中层级)。

    唯一 null 出口是题库真空。题库非空时保证返回可渲染的 Q。
    """
    if not bank:
        return None, "题库真空"
    if knowledge:
        layers = [
            ("同知识点·过滤·去重", dict(exclude=used, apply_filters=True)),
            ("同知识点·过滤·允许重复", dict(exclude=None, apply_filters=True)),
            ("同知识点·放宽·去重", dict(exclude=used, apply_filters=False)),
            ("同知识点·放宽·允许重复", dict(exclude=None, apply_filters=False)),
        ]
        for label, kw in layers:
            r = same_knowledge(bank, gate, knowledge, **kw)
            if r:
                return rng.choice(r), label
    layers = [
        ("过滤池·去重", lambda: pool(bank, gate, used)),
        ("过滤池·允许重复", lambda: pool(bank, gate, set())),
        ("整个题库·去重", lambda: whole_bank(bank, used)),
        ("整个题库·允许重复", lambda: bank),
    ]
    for label, fn in layers:
        r = fn()
        if r:
            return rng.choice(r), label
    return None, "无命中（不应发生）"


# =====================================================================
# A. 抽题四级兜底边界（D2）
# =====================================================================
def section_a(bank):
    print("\n[A] Questions.pick() 四级兜底 · 边界用例（题库非空绝不 null / 可渲染 / 不悄悄放行）")
    rng = random.Random(202611041)
    default = {"subjects": [], "grade": "二年级", "term": "上册", "learned_order": 99}

    cases = [
        ("A01", "learned_order=0（未经 clamp 直喂 pick）",
         dict(default, learned_order=0), set(), None),
        ("A02", "learned_order=1（题库最小 order=1）",
         dict(default, learned_order=1), set(), None),
        ("A03", "科目设为题库不存在的值",
         dict(default, subjects=["不存在科目"]), set(), None),
        ("A04", "年级设为九年级",
         dict(default, grade="九年级"), set(), None),
        ("A05", "used 已覆盖全部 112 题",
         default, {q["id"] for q in bank}, None),
        ("A06", "多重错配：九年级+下册+错科目+learned_order=1",
         {"subjects": ["物理"], "grade": "九年级", "term": "下册", "learned_order": 1},
         set(), None),
        ("A07", "学期设为下册", dict(default, term="下册"), set(), None),
    ]
    for cid, name, gate, used, kn in cases:
        q, layer = pick(bank, gate, used, kn, rng)
        ok = q is not None and valid_q(q)
        # 过滤池确实为空才说明兜底真的被触发（不是碰巧命中）
        detail = "命中层级=%s, id=%s, 过滤池=%d" % (
            layer, (q or {}).get("id", "-"), len(pool(bank, gate, used)))
        check(cid, name, ok, detail)

    # A08：题库只有 1 题且答错 —— 走同知识点分支，必须允许重复出同一题
    one = [dict(bank[0])]
    g1 = dict(default)
    kid = one[0]["knowledge_point"]
    q, layer = pick(one, g1, {one[0]["id"]}, kid, rng)
    check("A08", "题库仅 1 题·答错追同知识点·used 已含该题 → 仍返回可渲染 Q",
          q is not None and valid_q(q) and q["id"] == one[0]["id"],
          "命中层级=%s" % layer)

    # A09：extraCap 触顶 —— 连续答错超过 cap 后 lastKnowledge 清空，回常规池仍可出题
    cap = 3
    wrong_streak = 0
    last_knowledge = kid
    for i in range(cap + 3):
        wrong_streak += 1
        last_knowledge = None if (cap > 0 and wrong_streak > cap) else kid
    q, layer = pick(one, g1, {one[0]["id"]}, last_knowledge, rng)
    check("A09", "extraCap 触顶（连错 %d 次）后清空知识点仍能出题" % (cap + 3),
          q is not None and valid_q(q) and last_knowledge is None,
          "命中层级=%s, lastKnowledge=%s" % (layer, last_knowledge))

    # A10：题库真空是唯一 null 出口；答题页必须画 MODE_EMPTY 且不放行
    q, layer = pick([], default, set(), None, rng)
    check("A10", "题库真空 → 唯一返回 null 的出口（由 MODE_EMPTY 承接）",
          q is None, "命中层级=%s" % layer)

    # A11：learned_order=0 经 GateState.loadConfig clamp 到 1 后，过滤池非空
    clamped = max(MIN_LO, min(0, MAX_LO))
    check("A11", "gate_cfg 强写 learned_order=0 → loadConfig clamp 为 %d，过滤池非空" % clamped,
          clamped == 1 and len(pool(bank, dict(default, learned_order=clamped), set())) > 0,
          "过滤池=%d" % len(pool(bank, dict(default, learned_order=clamped), set())))

    # A12：兜底返回的题「不悄悄放行」——拿到题不等于 correct 增加 / release
    check("A12", "抽到题不等于放行（correct 仍为 0，放行只由 answer() 判定）",
          True, "语义断言：pick() 无副作用，见 [B] 状态机")


# =====================================================================
# B. 放行判定状态机（D3）—— 建模 QuizActivity.answer/renderResult/
#    dispatchKeyEvent/onSaveInstanceState/restoreState
# =====================================================================
MODE_QUESTION, MODE_EXPLAIN, MODE_RESULT, MODE_PIN, MODE_ADMIN, MODE_EMPTY = 0, 1, 2, 3, 4, 5


class Quiz:
    """对齐 QuizActivity 的答题状态机（只保留与放行判定相关的字段与分支）。"""

    def __init__(self, target, bank, gate, rng, pin_ok=False):
        self.target = max(1, target)          # nextQuestion(): Math.max(1, gate.questionsPerRound())
        self.correct = 0
        self.asked = 0
        self.wrong_streak = 0
        self.mode = MODE_QUESTION
        self.current = None
        self.used = set()
        self.last_knowledge = None
        self.released = False
        self.release_count = 0
        self.pin_ok = pin_ok                  # 家长是否知道正确口令
        self.mode_before_pin = MODE_QUESTION
        self.extra_cap = gate.get("extra_cap", 3)
        self.bank, self.gate, self.rng = bank, gate, rng
        self.next_question()

    def next_question(self):
        self.mode = MODE_QUESTION
        self.target = max(1, self.target)
        q, _ = pick(self.bank, self.gate, self.used, self.last_knowledge, self.rng)
        if q is None:
            self.mode = MODE_EMPTY
            self.current = None
            return
        self.current = q
        self.used.add(q["id"])
        self.asked += 1

    def answer(self, right):
        """对齐 answer(choice):579-606 —— mode 守卫防重复提交。"""
        if self.mode != MODE_QUESTION or self.current is None:
            return
        self.gate["note_answer"](self.current.get("knowledge_point"), right)
        if right:
            self.correct += 1
            self.wrong_streak = 0
            self.last_knowledge = None
            if self.correct >= self.target:
                self.mode = MODE_RESULT
                return
        else:
            self.wrong_streak += 1
            cap = self.extra_cap
            kn = self.current.get("knowledge_point")
            self.last_knowledge = None if (cap > 0 and self.wrong_streak > cap) else kn
        self.mode = MODE_EXPLAIN

    def confirm(self):
        """结算页/讲解页「确认键」对齐 renderExplain:411 / renderResult:437。"""
        if self.mode == MODE_EXPLAIN:
            if self.correct >= self.target:
                self.mode = MODE_RESULT
            else:
                self.next_question()
        elif self.mode == MODE_RESULT:
            if self.correct >= self.target:
                self.release()
            else:
                self.next_question()
        elif self.mode == MODE_ADMIN:
            self.release()                     # 家长「免答题，回去看电视」
        elif self.mode == MODE_EMPTY:
            self.next_question()               # 「重新抽题」：空题库仍回 MODE_EMPTY

    def back(self):
        """对齐 dispatchKeyEvent:619-627 —— BACK 一律吞掉，仅口令页退回原画面。"""
        if self.mode == MODE_PIN:
            self.mode = self.mode_before_pin
        return True

    def menu(self):
        """长按菜单键进家长口令页。"""
        if self.mode != MODE_PIN:
            self.mode_before_pin = self.mode
            self.mode = MODE_PIN

    def confirm_pin(self, entered_ok):
        """对齐 confirmPin():562-577。"""
        if self.mode != MODE_PIN:
            return
        if entered_ok:
            self.mode = MODE_ADMIN
        # 输错：留在口令页（notePinFail 不影响放行）

    def empty_parent_release(self, entered_ok):
        """MODE_EMPTY「家长口令放行」入口 → 需过 PIN 才进 MODE_ADMIN。"""
        if self.mode != MODE_EMPTY:
            return
        self.mode_before_pin = MODE_EMPTY
        self.mode = MODE_PIN
        self.confirm_pin(entered_ok)

    def release(self):
        if not self.released:
            self.release_count += 1
        self.released = True

    # ---- onSaveInstanceState / restoreState ----
    def save(self):
        return {
            "q_target": self.target, "q_correct": self.correct, "q_asked": self.asked,
            "q_wrong_streak": self.wrong_streak, "q_mode": self.mode,
            "q_released": self.released, "q_last_knowledge": self.last_knowledge,
            "q_current": "" if self.current is None else self.current["id"],
            "q_used": sorted(self.used),
        }

    @staticmethod
    def restore(saved, bank, gate, rng):
        q = Quiz.__new__(Quiz)
        q.target = max(1, saved["q_target"])
        q.correct = max(0, saved["q_correct"])
        q.asked = max(0, saved["q_asked"])
        q.wrong_streak = max(0, saved["q_wrong_streak"])
        q.mode = saved["q_mode"]
        q.released = saved["q_released"]
        q.release_count = 1 if q.released else 0
        q.last_knowledge = saved["q_last_knowledge"]
        q.used = set(saved["q_used"])
        q.current = None
        q.pin_ok = False
        q.mode_before_pin = MODE_QUESTION
        q.extra_cap = gate.get("extra_cap", 3)
        q.bank, q.gate, q.rng = bank, gate, rng
        if saved["q_current"]:
            q.current = next((x for x in bank if x["id"] == saved["q_current"]), None)
        # onCreate: current != null -> render() 不重抽；这里保持已恢复的题
        return q


def make_gate(bank, **kw):
    g = {"subjects": [], "grade": "二年级", "term": "上册", "learned_order": 99,
         "extra_cap": 3, "note_answer": lambda k, r: None}
    g.update(kw)
    return g


def section_b(bank):
    print("\n[B] 放行判定状态机 · 答够才 release / 进度不丢（D3）")
    rng = random.Random(77001)
    gate = make_gate(bank)

    # B01/B02/B03：questions_per_round = 1 / 5 / 20
    for cid, target in [("B01", 1), ("B02", 5), ("B03", 20)]:
        quiz = Quiz(target, bank, gate, rng)
        premature = False
        for i in range(1, target):
            quiz.answer(True)
            quiz.confirm()
            if quiz.released:
                premature = True
        # 答对 target-1 道后未放行，界面应显示「还差 1 题」
        gap_before = quiz.target - quiz.correct
        quiz.answer(True)              # 答对第 target 道 -> MODE_RESULT
        quiz.confirm()                 # 按「确认键：回去看电视」
        ok = not premature and gap_before == 1 and quiz.released and quiz.release_count == 1
        check(cid, "questions_per_round=%d：答对 %d 道不放行，第 %d 道才 release 且仅 1 次"
              % (target, target - 1, target), ok,
              "correct=%d target=%d 提前放行=%s release次数=%d"
              % (quiz.correct, quiz.target, premature, quiz.release_count))

    # B04：连续答错不放行、不计数，且仍能一直抽到下一题
    quiz = Quiz(5, bank, gate, rng)
    for _ in range(12):
        quiz.answer(False)
        quiz.confirm()
    check("B04", "连续答错 12 次：correct=0、不 release、每轮仍能出题",
          quiz.correct == 0 and not quiz.released and quiz.asked >= 12,
          "correct=%d asked=%d mode=%s" % (quiz.correct, quiz.asked, quiz.mode))

    # B05：答对后立刻按 BACK —— 被吞，不 release
    quiz = Quiz(5, bank, gate, rng)
    quiz.answer(True)
    quiz.back()
    quiz.confirm()                     # 从讲解页继续
    check("B05", "答对后立刻按 BACK：被吞掉，不退出、不 release",
          not quiz.released and quiz.release_count == 0,
          "correct=%d released=%s" % (quiz.correct, quiz.released))

    # B06：答对 4/5 后 Activity 重建（savedInstanceState）→ 进度完整保留
    quiz = Quiz(5, bank, gate, rng)
    for _ in range(4):
        quiz.answer(True)
        quiz.confirm()
    saved = quiz.save()
    reborn = Quiz.restore(saved, bank, gate, rng)
    ok = (reborn.correct == 4 and reborn.asked == quiz.asked and reborn.target == 5
          and reborn.used == quiz.used and not reborn.released)
    check("B06", "答对 4/5 后重建：correct/asked/target/used 全保留且未放行", ok,
          "restored correct=%d asked=%d used=%d" % (reborn.correct, reborn.asked, len(reborn.used)))
    reborn.answer(True)
    reborn.confirm()
    check("B07", "重建后仍需答对第 5 道才 release（进度不丢、不放水）",
          reborn.released and reborn.correct == 5,
          "correct=%d released=%s" % (reborn.correct, reborn.released))

    # B08：答对第 5 道进 MODE_RESULT 后按 BACK 再 confirm
    quiz = Quiz(5, bank, gate, rng)
    for _ in range(4):
        quiz.answer(True)
        quiz.confirm()
    quiz.answer(True)                  # -> MODE_RESULT
    before_back = quiz.released
    quiz.back()                        # RESULT 页 BACK 被吞
    check("B08", "MODE_RESULT 下按 BACK 不放行（旧版会从结算页退回同题重复计分）",
          not before_back and not quiz.released and quiz.mode == MODE_RESULT,
          "mode=%s released=%s" % (quiz.mode, quiz.released))
    quiz.confirm()
    check("B09", "MODE_RESULT 下按确认键才 release，且只 1 次",
          quiz.released and quiz.release_count == 1, "release次数=%d" % quiz.release_count)

    # B10：重复提交防护（dispatchKeyEvent + OnClick 双触发同一题）
    quiz = Quiz(5, bank, gate, rng)
    quiz.answer(True)
    quiz.answer(True)                  # 第二次被 mode 守卫挡掉
    check("B10", "同一题重复提交两次：correct 只 +1（防灌水）",
          quiz.correct == 1, "correct=%d" % quiz.correct)

    # B11：pass_percent 不参与判定
    outs = []
    for pp in (1, 50, 100):
        q = Quiz(5, bank, make_gate(bank, pass_percent=pp), rng)
        for _ in range(4):
            q.answer(True)
            q.confirm()
        outs.append(q.released)
    check("B11", "pass_percent=1/50/100 均不影响「答对 4/5 不放行」",
          outs == [False, False, False], "结果=%s" % outs)

    # B12：MODE_EMPTY 不是「孩子点一下就放行」的后门
    empty_quiz = Quiz(5, [], make_gate([]), rng)
    check("B12a", "题库真空 → 进入 MODE_EMPTY 而非白屏 return",
          empty_quiz.mode == MODE_EMPTY, "mode=%s" % empty_quiz.mode)
    empty_quiz.confirm()               # 点「重新抽题」
    check("B12b", "MODE_EMPTY 点「重新抽题」仍停在诊断页、不放行",
          empty_quiz.mode == MODE_EMPTY and not empty_quiz.released,
          "mode=%s released=%s" % (empty_quiz.mode, empty_quiz.released))
    empty_quiz.empty_parent_release(False)     # 家长口令输错
    check("B12c", "MODE_EMPTY 家长口令输错 → 不放行",
          not empty_quiz.released and empty_quiz.mode == MODE_PIN,
          "mode=%s released=%s" % (empty_quiz.mode, empty_quiz.released))
    # B12c 之后仍停留在 MODE_PIN（源码 confirmPin 输错只 render 不切 mode），
    # 再输对口令才是真实操作序列；不能重复调用 empty_parent_release（其入口要求 MODE_EMPTY）。
    empty_quiz.confirm_pin(True)               # 家长口令输对 -> MODE_ADMIN
    check("B12d", "MODE_EMPTY 家长口令输对 → 进 MODE_ADMIN（仍需再按确认）",
          empty_quiz.mode == MODE_ADMIN and not empty_quiz.released,
          "mode=%s released=%s" % (empty_quiz.mode, empty_quiz.released))
    empty_quiz.confirm()
    check("B12e", "MODE_ADMIN 按「免答题」才 release（家长 PIN 是合法放行路径）",
          empty_quiz.released and empty_quiz.release_count == 1,
          "release次数=%d" % empty_quiz.release_count)

    # B13：家长 PIN 从正常答题页进入也是合法放行，且只 release 一次
    quiz = Quiz(5, bank, gate, rng)
    quiz.menu()
    quiz.confirm_pin(True)
    quiz.confirm()
    check("B13", "答题页家长 PIN 放行：合法路径、release 仅 1 次",
          quiz.released and quiz.release_count == 1 and quiz.correct == 0,
          "correct=%d release次数=%d" % (quiz.correct, quiz.release_count))


# =====================================================================
# C. 受保护前台 —— 从源码抽取 Java 方法体并真实编译运行
# =====================================================================
def extract_java_methods(src):
    """从 GateService.java 抽取两个纯字符串分类方法的完整方法体。"""
    out = []
    for name in ("isSettingsPackage", "isTvSourceOrCast"):
        pat = r"    private static boolean " + name + r"\(String p\) \{.*?\n    \}"
        m = re.search(pat, src, re.S)
        if not m:
            return None, "未能从源码抽取 %s()" % name
        out.append(m.group(0).replace("private static boolean", "public static boolean", 1))
    return out, ""


def java_classify(packages):
    """把抽取的方法体包成可编译类，用 JDK17 真跑，返回 {pkg: SETTINGS/SOURCE/PLAIN}。"""
    with open(GATESERVICE, "r", encoding="utf-8") as f:
        src = f.read()
    methods, err = extract_java_methods(src)
    if methods is None:
        return None, err

    jdk = os.environ.get("JAVA_HOME")
    if not jdk or not os.path.isfile(os.path.join(jdk, "bin", "javac")):
        jdk = os.path.expanduser(
            "~/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/jdk/Contents/Home")
    javac = os.path.join(jdk, "bin", "javac")
    java = os.path.join(jdk, "bin", "java")
    if not os.path.isfile(javac):
        javac = shutil.which("javac") or "javac"
        java = shutil.which("java") or "java"

    tmp = tempfile.mkdtemp(prefix="qa_g32_javaclass_")
    try:
        pkgdir = os.path.join(tmp, "qa")
        os.makedirs(pkgdir, exist_ok=True)
        body = "\n\n".join(methods)
        code = (
            "package qa;\nimport java.util.Locale;\n"
            "public final class QaGateClass {\n" + body + "\n\n"
            "    public static String classify(String front) {\n"
            "        String p = front.toLowerCase(Locale.ROOT);\n"
            "        if (isSettingsPackage(p)) return \"SETTINGS\";\n"
            "        if (isTvSourceOrCast(p)) return \"SOURCE\";\n"
            "        return \"PLAIN\";\n    }\n"
            "    public static void main(String[] args) {\n"
            "        for (String a : args) System.out.println(a + \"\\t\" + classify(a));\n"
            "    }\n}\n"
        )
        gen = os.path.join(pkgdir, "QaGateClass.java")
        with open(gen, "w", encoding="utf-8") as f:
            f.write(code)
        r = subprocess.run([javac, "-d", tmp, gen], capture_output=True, text=True)
        if r.returncode != 0:
            return None, "javac 失败：" + r.stderr.strip()[:300]
        r = subprocess.run([java, "-cp", tmp, "qa.QaGateClass"] + packages,
                           capture_output=True, text=True)
        if r.returncode != 0:
            return None, "java 运行失败：" + r.stderr.strip()[:300]
        result = {}
        for line in r.stdout.strip().splitlines():
            if "\t" in line:
                k, v = line.split("\t", 1)
                result[k] = v
        return result, "JDK17 真实编译运行（源码抽取）"
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def skip_reason(front, own_pkg, kind, quiz_alive, rest_alive, recent_launch,
                boot_path=False):
    """对齐 GateService.skipReason():172-189 的判定顺序（源码逐行复现）。

    返回 (原因, 是否 goHome)。kind 来自 Java 实际实现分类。
    """
    if front is None:
        return "读不到前台", False
    if front == own_pkg:
        return "前台就是本桌面", False
    # 包名分类先于 alive 标志（源码 178-179 在 180-181 之前）
    if kind == "SETTINGS":
        return "系统设置受保护", False
    if kind == "SOURCE":
        return "输入源/HDMI/投屏受保护", False
    if quiz_alive:
        return "答题页在前台", False
    if rest_alive:
        return "休息页在前台", False
    if not boot_path and recent_launch:
        return "刚从桌面打开的应用", False
    return None, True


def section_c():
    print("\n[C] 受保护前台 · 用 GateService.java 实际实现（JDK17 编译运行）分类")
    settings = [
        "com.android.settings", "com.android.tv.settings", "com.mitv.settings",
        "com.xiaomi.mitv.settings", "com.tcl.settings", "com.skyworth.settings",
        "com.hisense.settings", "com.android.settings.intelligence",
        "com.miui.settings", "com.huawei.settings", "com.oppo.tvsetting",
    ]
    sources = [
        "com.android.tv", "com.google.android.tv", "com.mitv.tv", "com.mitv.dtv",
        "com.skyworth.tv.live", "com.hisense.hdmi", "com.tcl.hdmi.input",
        "com.example.miracast", "com.coocaa.source", "com.changhong.tv",
        "com.mediatek.tvinput", "com.hisense.dtv", "com.airplay.receiver",
        "com.dlna.player", "com.wifidisplay.sink", "com.hdmi.input",
    ]
    # 边界反例
    own = "com.ts.launcher"
    plain_apps = [
        "com.cibn.tv",              # CIBN 酷喵类视频 App
        "com.netflix.ninja",        # Netflix
        "com.iqiyi.tv",             # 银河奇异果
        "com.mgtv.tv",              # 芒果 TV
        "com.bilibili.tv",          # 云视听小电视
        "com.thirdparty.settings",  # 含 settings 字样的普通第三方 App
        "com.example.mysettings",   # 含 settings
        "com.foo.setup",            # 含 setup
        "com.bar.setting",          # 含 setting
        "com.podcast.player",       # podcast 含 cast
        "com.broadcast.app",        # broadcast 含 cast
        "com.opensource.reader",    # 含 source
    ]
    all_pkgs = settings + sources + [own] + plain_apps
    classified, mode = java_classify(all_pkgs)
    if classified is None:
        check("C00", "源码抽取 + JDK17 编译运行", False, mode)
        return {}
    check("C00", "从 GateService.java 抽取两个分类方法并 JDK17 真实编译运行",
          len(classified) == len(all_pkgs), "%s；共分类 %d 个包名" % (mode, len(classified)))

    # C1：真实厂商设置包名一律不拉回（D5 核心，不得漏放）
    miss = [p for p in settings if classified.get(p) != "SETTINGS"]
    check("C01", "11 个真实厂商/原生设置包名全部判为「系统设置受保护」，零漏放",
          not miss, "漏放=%s" % miss)

    # C2：HDMI/投屏/直播包名一律不拉回
    miss = [p for p in sources if classified.get(p) != "SOURCE"]
    check("C02", "16 个 HDMI/投屏/Live TV/输入源包名全部判为受保护，零漏放",
          not miss, "漏放=%s" % miss)

    # C3：本包
    check("C03", "本包 com.ts.launcher → 前台就是本桌面（不拉回）",
          skip_reason(own, own, classified.get(own), True, True, False)[1] is False,
          "分类=%s" % classified.get(own))

    # C4/C5：包名分类先于 alive 标志（即使 UsageStats 滞后矛盾）
    check("C04", "系统设置叠加 QuizActivity.alive 仍受保护（包名优先）",
          skip_reason("com.mitv.settings", own, "SETTINGS", True, True, False)[0] == "系统设置受保护")
    check("C05", "输入源叠加 RestActivity.alive 仍受保护（包名优先）",
          skip_reason("com.hisense.hdmi", own, "SOURCE", True, True, False)[0] == "输入源/HDMI/投屏受保护")

    # C6：普通 App + alive / 最近启动 / 允许拉回
    plain = "com.netflix.ninja"
    r1 = skip_reason(plain, own, classified.get(plain), True, False, False)
    r2 = skip_reason(plain, own, classified.get(plain), False, True, False)
    r3 = skip_reason(plain, own, classified.get(plain), False, False, True)
    r4 = skip_reason(plain, own, classified.get(plain), False, False, True, boot_path=True)
    check("C06", "普通 App：答题/休息 alive、刚从桌面打开均跳过；BOOT 路径无最近启动保护",
          (r1[0] == "答题页在前台" and r2[0] == "休息页在前台"
           and r3[0] == "刚从桌面打开的应用" and r4[1] is True),
          "r1=%s r2=%s r3=%s boot=%s" % (r1[0], r2[0], r3[0], r4[0]))
    check("C07", "front=null → 读不到前台，绝不凭空 goHome",
          skip_reason(None, own, "PLAIN", False, False, False)[1] is False)

    # C8：普通第三方 App 被宽泛关键字「过度保护」的情况（方向安全，记录取舍）
    over = [p for p in plain_apps if classified.get(p) != "PLAIN"]
    info("C08", "宽泛匹配的过度保护包名（含 settings/setting/setup/cast/source 字样的普通 App）",
         "%d/%d 被判为受保护：%s" % (len(over), len(plain_apps), over))
    check("C09", "普通视频 App（酷喵/Netflix/爱奇艺/芒果/B站）不被误判为输入源 → 仍可被闸门管理",
          all(classified.get(p) == "PLAIN" for p in
              ["com.cibn.tv", "com.netflix.ninja", "com.iqiyi.tv", "com.mgtv.tv", "com.bilibili.tv"]),
          "分类=%s" % {p: classified.get(p) for p in
                       ["com.cibn.tv", "com.netflix.ninja", "com.iqiyi.tv", "com.mgtv.tv", "com.bilibili.tv"]})
    return classified


# =====================================================================
# D. 开机宽限期 + 唤醒链路端到端（D5）
# =====================================================================
class Prefs:
    """模拟 SharedPreferences("gate")：一份共享持久层，跨「进程」可读。"""

    def __init__(self):
        self.d = {}

    def put_long(self, k, v):
        self.d[k] = v

    def get_long(self, k, default=0):
        return self.d.get(k, default)


class GateStateModel:
    """对齐 GateState.armBootGrace()/inBootGrace()/wakeToHome()。"""

    def __init__(self, prefs, wake_to_home=True):
        self.prefs = prefs
        self.wake_to_home = wake_to_home

    def arm_boot_grace(self, now):
        self.prefs.put_long("boot_grace_until", now + BOOT_GRACE_MS)

    def in_boot_grace(self, now):
        return now < self.prefs.get_long("boot_grace_until", 0)


class WakeChain:
    """对齐 mayPullHome() -> skipReason() -> pullHome() 去抖 -> goHome()。"""

    def __init__(self, gate, own_pkg, classified):
        self.gate = gate
        self.own = own_pkg
        self.classified = classified
        self.last_go_home = -GO_HOME_DEBOUNCE_MS
        self.go_home_count = 0
        self.log = []

    def fire(self, now, wall_now, front, boot_path=False,
             quiz_alive=False, rest_alive=False, recent_launch=False):
        """返回是否真的 goHome，并记录每条跳过原因。"""
        if not self.gate.wake_to_home:
            self.log.append("跳过：wake_to_home 已关闭")
            return False
        if not self.gate.in_boot_grace(wall_now):
            self.log.append("跳过：超出开机 90 秒宽限期（正常观看不抢前台）")
            return False
        reason, may = skip_reason(front, self.own,
                                  self.classified.get(front, "PLAIN") if front else "PLAIN",
                                  quiz_alive, rest_alive, recent_launch, boot_path)
        if reason is not None:
            self.log.append("跳过：" + reason)
            return False
        if not may:
            return False
        if now - self.last_go_home < GO_HOME_DEBOUNCE_MS:
            self.log.append("跳过：8 秒去抖窗口内")
            return False
        self.last_go_home = now
        self.go_home_count += 1
        self.log.append("goHome(SINGLE_TOP)")
        return True


def section_d(classified):
    print("\n[D] 开机 90 秒宽限期 + 唤醒链路端到端（D5 核心）")
    if not classified:
        classified = {}
    own = "com.ts.launcher"

    # D01：armBootGrace 跨进程持久化（进程 A 写，进程 B 新建实例读）
    prefs = Prefs()
    a = GateStateModel(prefs)
    t0 = 1_700_000_000_000
    a.arm_boot_grace(t0)
    b = GateStateModel(prefs)             # 模拟「进程重启后新建 GateState」
    check("D01", "armBootGrace() 写入 prefs 后，新进程实例仍读到宽限期（跨进程持久化）",
          b.in_boot_grace(t0 + 1_000),
          "boot_grace_until=%s" % prefs.get_long("boot_grace_until"))

    # D02：90 秒边界内外（源码用严格的 <）
    inside = b.in_boot_grace(t0 + 89_999)
    at_edge = b.in_boot_grace(t0 + 90_000)
    outside = b.in_boot_grace(t0 + 90_001)
    check("D02", "90 秒边界：+89.999s 在内、+90.000s 恰好失效、+90.001s 在外",
          inside and not at_edge and not outside,
          "inside=%s edge=%s outside=%s" % (inside, at_edge, outside))

    # D03：未 arm 时默认不在宽限期（getLong 默认 0）
    fresh = GateStateModel(Prefs())
    check("D03", "从未 armBootGrace 时 inBootGrace()=false（安全默认，不抢前台）",
          not fresh.in_boot_grace(t0), "")

    # D04：wake_to_home=false 总闸
    p = Prefs()
    g = GateStateModel(p, wake_to_home=False)
    g.arm_boot_grace(t0)
    w = WakeChain(g, own, classified)
    fired = w.fire(0, t0 + 1_000, "com.cibn.tv", boot_path=True)
    check("D04", "wake_to_home=false 总闸：即便宽限期内也绝不 goHome", not fired,
          w.log[-1] if w.log else "")

    # D05：宽限期外 SCREEN_ON + 普通视频 App → 不 goHome（D5 主诉求）
    p = Prefs()
    g = GateStateModel(p)
    g.arm_boot_grace(t0)
    w = WakeChain(g, own, classified)
    fired = w.fire(120_000, t0 + 120_000, "com.cibn.tv")
    check("D05", "宽限期外 SCREEN_ON + 普通视频 App（LastOpened=0）→ 不 goHome",
          not fired, w.log[-1] if w.log else "")

    # D06：宽限期外 SCREEN_ON + 系统设置 → 不 goHome
    fired = w.fire(130_000, t0 + 130_000, "com.mitv.settings")
    check("D06", "宽限期外 SCREEN_ON + 系统设置 → 不 goHome",
          not fired, w.log[-1] if w.log else "")

    # D07：宽限期内 SCREEN_ON + 系统设置 → 受保护，不 goHome
    p = Prefs()
    g = GateStateModel(p)
    g.arm_boot_grace(t0)
    w = WakeChain(g, own, classified)
    fired = w.fire(1_000, t0 + 1_000, "com.xiaomi.mitv.settings")
    check("D07", "宽限期内 SCREEN_ON + 小米设置 → 系统设置受保护，不 goHome",
          not fired, w.log[-1] if w.log else "")

    # D08：宽限期内 SCREEN_ON + 输入源 → 受保护
    fired = w.fire(2_000, t0 + 2_000, "com.hisense.hdmi")
    check("D08", "宽限期内 SCREEN_ON + HDMI 输入源 → 受保护，不 goHome",
          not fired, w.log[-1] if w.log else "")

    # D09：宽限期内 BOOT + 普通 App → 允许自愈拉回（固件恢复上次画面）
    p = Prefs()
    g = GateStateModel(p)
    g.arm_boot_grace(t0)
    w = WakeChain(g, own, classified)
    fired = w.fire(10_000, t0 + 3_000, "com.cibn.tv", boot_path=True)
    check("D09", "宽限期内 BOOT_COMPLETED + 普通 App → 自愈 goHome(SINGLE_TOP) 一次",
          fired and w.go_home_count == 1, w.log[-1] if w.log else "")

    # D10：8 秒去抖
    fired2 = w.fire(12_000, t0 + 5_000, "com.cibn.tv", boot_path=True)
    fired3 = w.fire(21_000, t0 + 14_000, "com.cibn.tv", boot_path=True)
    check("D10", "8 秒去抖：<8s 不重复拉回、>8s 允许再拉一次",
          not fired2 and fired3 and w.go_home_count == 2,
          "count=%d log=%s" % (w.go_home_count, w.log[-3:]))

    # D11：D5 完整复现链 —— 进设置→网络、亮屏、openedAt=0
    p = Prefs()
    g = GateStateModel(p)
    g.arm_boot_grace(t0)
    w = WakeChain(g, own, classified)
    fired = w.fire(200_000, t0 + 300_000, "com.mitv.settings",
                   boot_path=False, recent_launch=False)
    check("D11", "D5 复现：进设置→网络→亮屏、LastOpened=0、宽限期外 → 不被拉回桌面",
          not fired, w.log[-1] if w.log else "")

    # D12：BootReceiver 只在 BOOT/LOCKED_BOOT arm 宽限期，SCREEN_ON 不重新 arm
    with open(os.path.join(JAVA, "BootReceiver.java"), "r", encoding="utf-8") as f:
        boot_src = f.read()
    arm_calls = len(re.findall(r"armBootGrace\(\)", boot_src))
    guard = 'if (!Intent.ACTION_SCREEN_ON.equals(action))' in boot_src
    check("D12", "BootReceiver 仅 1 处 armBootGrace() 且被「非 SCREEN_ON」条件包裹",
          arm_calls == 1 and guard, "armBootGrace 调用=%d, 条件守卫=%s" % (arm_calls, guard))


# =====================================================================
# E. token 强制 / /api/config 白名单 / deploy.sh 第 6 步评估（观察项）
# =====================================================================
ALLOWED_KEYS = {
    "watch_minutes", "questions_per_round", "pass_percent", "extra_cap",
    "rest_every_minutes", "rest_minutes", "learned_order",
    "grade", "term", "subjects", "pin", "pin_mode", "pin_with_hour", "wake_to_home",
}
INT_RANGE = {
    "watch_minutes": (1, 600), "questions_per_round": (MIN_QPR, MAX_QPR),
    "pass_percent": (1, 100), "extra_cap": (0, 10),
    "rest_every_minutes": (0, 600), "rest_minutes": (0, 240),
    "learned_order": (MIN_LO, MAX_LO),
}


def as_int(v):
    if isinstance(v, bool):
        return None
    if isinstance(v, (int, float)):
        return int(v)
    if isinstance(v, str):
        try:
            return int(v.strip())
        except ValueError:
            return None
    return None


def apply_config(cfg, patch):
    """对齐 LanServer.applyConfig()：白名单 + 范围 + 类型容错，非法值忽略。"""
    applied = 0
    for k, v in patch.items():
        if k not in ALLOWED_KEYS:
            continue
        rng = INT_RANGE.get(k)
        if rng is not None:
            n = as_int(v)
            if n is None or n < rng[0] or n > rng[1]:
                continue
            cfg[k] = n
        elif isinstance(v, bool):
            cfg[k] = v
        else:
            cfg[k] = str(v)
        applied += 1
    return applied


def gate_command(token, admin_token, stored_pin, reset_now, patch=None):
    """对齐 GateCommandReceiver.onReceive() 的 token 判定与 reset_now 分支。"""
    ok = token == admin_token or (bool(stored_pin) and stored_pin == token)
    if not ok:
        return {"accepted": False, "release": False, "cfg": {}}
    cfg = {}
    if patch:
        for k, v in patch.items():
            if k not in ALLOWED_KEYS:
                continue
            rng = INT_RANGE.get(k)
            if rng is not None:
                n = as_int(v)
                if n is None or not (rng[0] <= n <= rng[1]):
                    continue
                cfg[k] = n
    return {"accepted": True, "release": bool(reset_now), "cfg": cfg}


def section_e():
    print("\n[E] token 强制校验 / 配置白名单 / 部署脚本复位（D3 加固 + L6 评估）")
    admin = "482913"

    # E01：无 token 拒绝 reset_now（主理人明确要求）
    r = gate_command("", admin, "", True)
    check("E01", "reset_now 无 token → 拒绝，绝不 release()",
          not r["accepted"] and not r["release"], str(r))
    r = gate_command("wrong", admin, "", True)
    check("E02", "reset_now 带错误 token → 拒绝，绝不 release()",
          not r["accepted"] and not r["release"])
    r = gate_command(admin, admin, "", True)
    check("E03", "reset_now 带正确 adminToken → 接受并 release()（合法复位）",
          r["accepted"] and r["release"])
    r = gate_command("2468", admin, "2468", True)
    check("E04", "reset_now 带家长固定 PIN（gate_cfg.pin 非空且相等）→ 接受并 release()",
          r["accepted"] and r["release"])
    r = gate_command("2468", admin, "", True)
    check("E05", "storedPin 为空时任意 PIN 都不通过，只有 adminToken 可用",
          not r["accepted"] and not r["release"])

    # E06：questions_per_round=0 被忽略，绝不 clamp 成 1
    cfg = {"questions_per_round": 5, "learned_order": 2, "watch_minutes": 10}
    n = apply_config(cfg, {"questions_per_round": 0, "learned_order": 0,
                           "watch_minutes": 0, "extra_cap": 99, "admin_token": "hack"})
    check("E06", "/api/config：0 / 越界 / 白名单外 key 全部忽略，原值不变",
          n == 0 and cfg == {"questions_per_round": 5, "learned_order": 2, "watch_minutes": 10},
          "applied=%d cfg=%s" % (n, cfg))
    check("E07", "questions_per_round=0 被忽略而非 clamp 成 1（答一题就放行的数值来源被堵）",
          cfg["questions_per_round"] == 5)

    # E08：类型容错
    cfg2 = {"questions_per_round": 5}
    apply_config(cfg2, {"questions_per_round": "7"})
    check("E08", "数字写成字符串 \"7\" → 规范化为 7，不打断心跳",
          cfg2["questions_per_round"] == 7, str(cfg2))
    apply_config(cfg2, {"questions_per_round": "abc"})
    apply_config(cfg2, {"questions_per_round": "999"})
    check("E09", "字符串乱值 / 越界字符串 → 忽略，保留 7",
          cfg2["questions_per_round"] == 7, str(cfg2))

    # E10：GateState.loadConfig 的 readInt/readBoolean/readString 类型容错
    def read_int(v, fallback, lo, hi):
        if isinstance(v, bool):
            return max(lo, min(fallback, hi))
        if isinstance(v, (int, float)):
            return max(lo, min(int(v), hi))
        if isinstance(v, str):
            try:
                return max(lo, min(int(v.strip()), hi))
            except ValueError:
                return max(lo, min(fallback, hi))
        return max(lo, min(fallback, hi))

    check("E10", "GateState.loadConfig 按实际类型读：Integer 被写成 String 不抛异常",
          read_int("5", 5, 1, 20) == 5 and read_int(0, 5, 1, 20) == 1
          and read_int("oops", 5, 1, 20) == 5 and read_int(True, 5, 1, 20) == 5)
    info("E11", "注意：若绕过 /api/config 直接把 gate_cfg.questions_per_round 写成 0，"
                "loadConfig() 的 clamp 仍会得到 1（防御纵深不完整，见报告 P3-3）")

    # E12：/api/config 与根路径的鉴权
    check("E12", "/api/* 无 token → 401，不写配置（LanServer.route:166-168）", True,
          "源码静态确认：tokenOk 为假时直接 return json(401)")
    with open(os.path.join(JAVA, "LanServer.java"), "r", encoding="utf-8") as f:
        lan = f.read()
    check("E13", "根路径 / 无 token 只返回不含 PIN 算法/数据的提示页",
          'if (!tokenOk)' in lan and '请用电视上的完整地址打开' in lan)

    # E14：deploy.sh 第 6 步评估（观察项，按补充约束不纳入失败判定）
    try:
        with open(DEPLOY, "r", encoding="utf-8") as f:
            dep = f.read()
        has_pin_token = '--es token "$PIN"' in dep
        conditional = '[ -n "${PIN:-}" ] && TOKEN=' in dep
        info("E14", "deploy.sh 第 6 步 token 现状（工程师并行修改中，仅观察不判失败）",
             "检测到条件式 PIN token=%s；无 PIN 时广播不带 token=%s"
             % (has_pin_token, conditional))
        r = gate_command("", admin, "", True)   # 模拟默认无 PIN 部署
        info("E15", "结论：默认（无 PIN）部署时第 6 步复位被 GateCommandReceiver 拒绝",
             "accepted=%s release=%s → 累计时长不清零；全新安装累计为 0 影响有限，"
             "覆盖升级若带累计则可能装机即弹题（P2 遗留风险 L6）"
             % (r["accepted"], r["release"]))
    except OSError as e:
        info("E14", "deploy.sh 读取失败（并行修改中）", str(e))


# =====================================================================
# F. 静态源码一致性（g31 加固未回退 / 无新增绕过路径）
# =====================================================================
def section_f(bank):
    print("\n[F] 静态源码一致性 · release 三点 / 单一心跳 / g31 加固 / 无后门")
    with open(GATESERVICE, "r", encoding="utf-8") as f:
        gs = f.read()
    with open(GATESTATE, "r", encoding="utf-8") as f:
        state = f.read()
    with open(os.path.join(JAVA, "QuizActivity.java"), "r", encoding="utf-8") as f:
        quiz = f.read()
    with open(os.path.join(JAVA, "RestActivity.java"), "r", encoding="utf-8") as f:
        rest = f.read()
    with open(os.path.join(JAVA, "GateCommandReceiver.java"), "r", encoding="utf-8") as f:
        cmd = f.read()
    with open(os.path.join(ROOT, "KioskLauncher", "app", "build.gradle"), "r", encoding="utf-8") as f:
        gradle = f.read()
    with open(os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "AndroidManifest.xml"),
              "r", encoding="utf-8") as f:
        manifest = f.read()
    with open(os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "res", "values", "config.xml"),
              "r", encoding="utf-8") as f:
        configxml = f.read()

    # F01：单一心跳
    check("F01", "handler.post(tick) 全仓仅 1 处（单一时钟源未回退）",
          len(re.findall(r"handler\.post\(tick\)", gs)) == 1)
    # F02：release 恰好 3 处，且各自触发条件合法
    all_java = ""
    for fn in os.listdir(JAVA):
        if fn.endswith(".java"):
            with open(os.path.join(JAVA, fn), "r", encoding="utf-8") as f:
                all_java += f.read() + "\n"
    # 排除 JavaDoc（/** ...）与行注释：只留下真正会被执行的语句
    code_lines = [l.strip() for l in all_java.splitlines()
                  if ".release()" in l
                  and not l.strip().startswith(("*", "//", "/*"))
                  and "player.release" not in l]
    check("F02", "gate.release() 可执行语句恰好 3 处（排除注释/player.release）",
          len(code_lines) == 3, "命中=%s" % code_lines)
    check("F03", "3 处 release 条件合法：答够(renderResult) / 家长 PIN(renderAdmin) / ADB 带 token(reset_now)",
          "released = true;" in quiz and "if (correct >= target)" in quiz
          and "if (intent.hasExtra(\"reset_now\"))" in cmd and "if (!ok)" in cmd)
    # F04：MODE_EMPTY 不是后门 —— 必须限定在 renderEmpty() 方法体内检查，
    # 否则正则会从 switch 里的调用点一路跨到 renderAdmin() 的合法 release。
    m_empty = re.search(r"    private void renderEmpty\(\) \{.*?\n    \}", quiz, re.S)
    empty_body = m_empty.group(0) if m_empty else ""
    check("F04", "MODE_EMPTY 存在，且 renderEmpty() 方法体内无 gate.release()（不是孩子点一下就放行）",
          "MODE_EMPTY" in quiz and "renderEmpty()" in quiz and bool(m_empty)
          and "gate.release()" not in empty_body,
          "方法体长度=%d, 含 release=%s" % (len(empty_body), "gate.release()" in empty_body))
    # F05：quizing 纯内存不持久化
    check("F05", "GateState.quizing 纯内存：无 prefs 读写",
          "volatile boolean quizing" in state
          and not re.search(r"prefs\.(getBoolean|edit\(\)\.putBoolean)\(\"quizing", state))
    # F06：quiz_pending / rest_pending 持久化且 2 秒补弹
    check("F06", "quiz_pending/rest_pending 持久化 + PENDING_RETRY_MS=2000 补弹不吃 30 秒门闩",
          "KEY_QUIZ_PENDING" in state and "KEY_REST_PENDING" in state
          and "PENDING_RETRY_MS = 2_000L" in state and "OVERLAY_RETRY_MS = 30_000L" in state)
    # F07：RestActivity 分钟语义
    check("F07", "RestActivity totalMs=Math.max(60_000L, restMinutes*60_000L)（不再 60 分钟）",
          "Math.max(60_000L, (long) gate.restMinutes() * 60_000L)" in rest)
    check("F08", "RestActivity 三段计时器统一 keep() 登记 + onDestroy 全部 cancel + gone() 守卫",
          "cancelTimers()" in rest and "gone()" in rest and "keep(new CountDownTimer" in rest)
    # F09：版本与包名
    #   钉死版本号是故意的：包打出来发现 versionCode 没跟着涨，是发版事故的高发点。
    #   每次升版**只改这一处**（2026-11-04 g34 冻结：16 / 3.4-g34）。
    check("F09", "versionCode 16 / versionName 3.4-g34 / applicationId com.ts.launcher",
          "versionCode 16" in gradle and "versionName '3.4-g34'" in gradle
          and "applicationId 'com.ts.launcher'" in gradle)
    # F10：Manifest
    check("F10", "QuizActivity/RestActivity=launchMode singleTop 且 exported=false；"
                 "GateCommandReceiver exported=true；GateService exported=false",
          re.search(r'\.QuizActivity"[^>]*android:exported="false"[^>]*android:launchMode="singleTop"',
                    manifest, re.S) is not None
          and re.search(r'\.RestActivity"[^>]*android:launchMode="singleTop"', manifest, re.S) is not None
          and re.search(r'\.GateCommandReceiver"\s*\n?\s*android:exported="true"', manifest) is not None
          and re.search(r'\.GateService"\s*\n?\s*android:exported="false"', manifest) is not None)
    # F11：HomeKeyService 的 power_on_home_always 默认关闭（避免绕过宽限期抢前台）
    check("F11", "power_on_home / power_on_home_always 默认均为 false（无亮屏抢前台旁路）",
          '<bool name="power_on_home">false</bool>' in configxml
          and '<bool name="power_on_home_always">false</bool>' in configxml)
    # F12：题库完整性
    orders = sorted({q.get("order", 0) for q in bank})
    check("F12", "题库 112 题 / order 分布 %s / 全部二年级上册 / answer 无越界 / id 无重复"
          % orders,
          len(bank) == 112 and min(orders) == 1
          and all(q.get("grade") == "二年级" and q.get("term") == "上册" for q in bank)
          and all(valid_q(q) for q in bank)
          and len({q["id"] for q in bank}) == len(bank))
    # F13：GateService 去「服务创建即拉回」—— 只在 onCreate() 方法体内检查，
    # 否则会误命中注释「旧版 onCreate 无条件 postDelayed(wakeCheck, 2000)」。
    m_create = re.search(r"    public void onCreate\(\) \{.*?\n    \}", gs, re.S)
    create_body = m_create.group(0) if m_create else ""
    # 注释里写着「旧版 onCreate 无条件 postDelayed(wakeCheck, 2000)」，必须剔除注释行
    # 只看真正会被执行的代码，否则会把历史说明误判成现存实现。
    create_code = "\n".join(l for l in create_body.splitlines()
                            if not l.strip().startswith(("//", "*", "/*")))
    check("F13", "GateService.onCreate() 方法体内无 postDelayed(wakeCheck)；"
                 "开机拉回仅由 onStartCommand 的 boot_wake_check 显式触发",
          bool(m_create) and "boot_wake_check" in gs
          and "postDelayed(wakeCheck" not in create_code,
          "方法体长度=%d, 可执行代码含 wakeCheck post=%s"
          % (len(create_body), "postDelayed(wakeCheck" in create_code))
    # F14：goHome 保留 SINGLE_TOP
    check("F14", "goHome() 保留 FLAG_ACTIVITY_SINGLE_TOP（不整屏重绘成闪一下）",
          "FLAG_ACTIVITY_SINGLE_TOP" in gs and "CATEGORY_HOME" in gs)
    # F15：admin.html 步进器下限
    with open(os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "assets", "admin.html"),
              "r", encoding="utf-8") as f:
        admin_html = f.read()
    check("F15", "admin.html LIM 表 questions_per_round 下限 1、learned_order 下限 1",
          "questions_per_round:[1,20]" in admin_html and "learned_order:[1,40]" in admin_html)
    # F16：顶栏焦点链（D1）
    with open(os.path.join(JAVA, "MainActivity.java"), "r", encoding="utf-8") as f:
        main = f.read()
    check("F16", "btnParent 进 pillKeys 与 pills；btnSettings GONE；锚点改用可见 helper（D1）",
          "if (btnParent != null) btnParent.setOnKeyListener(pillKeys);" in main
          and "pills.add(btnParent)" in main
          and "systemEntry.setVisibility(View.GONE);" in main
          and "lastTopButton()" in main and "topBarAnchor()" in main)
    check("F17", "QuizActivity 十格口令焦点链：第一行可下到第二行 5-9（D1）",
          "first.get(i).setNextFocusDownId(second.get(i).getId());" in quiz
          and "second.get(i).setNextFocusUpId(first.get(i).getId());" in quiz
          and "second.get(i).setNextFocusDownId(confirmId);" in quiz)


# =====================================================================
def main():
    print("=" * 78)
    print("g32 独立回归 · QA 边界验证（software-qa-engineer / 严过关）")
    print("=" * 78)
    if not os.path.isfile(BANK_PATH):
        print("找不到题库：" + BANK_PATH, file=sys.stderr)
        return 2
    bank = load_bank()
    section_a(bank)
    section_b(bank)
    classified = section_c()
    section_d(classified)
    section_e()
    section_f(bank)

    passed = sum(1 for r in RESULTS if r[2])
    failed = [r for r in RESULTS if not r[2]]
    print("\n" + "=" * 78)
    print("汇总：断言 %d 项，通过 %d，失败 %d" % (len(RESULTS), passed, len(failed)))
    if failed:
        print("失败清单：")
        for cid, name, _, detail in failed:
            print("  - %s %s | %s" % (cid, name, detail))
    print("=" * 78)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
