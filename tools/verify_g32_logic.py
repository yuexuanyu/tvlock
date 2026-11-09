#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""g32 纯逻辑本地验证（Python 3，零依赖，不需要 Android / ADB / 网络）。

用法：python3 tools/verify_g32_logic.py

按 Questions.java / GateState.java / QuizActivity.java / LanServer.java 的
实际语义建模，覆盖本次修复的四个核心不变量：
  1. 题库空池兜底：题库非空时 pick() 绝不返回 None（不白屏死锁）。
  2. 放行判定：必须答对 questions_per_round 道才 release()。
  3. 配置白名单：0 不能被写成 questions_per_round / learned_order（否则
     前者 clamp 成 1 = 答一题就放行，后者让题库被全过滤 = 白屏）。
  4. 触发门闩：新一轮 30 秒节流；题目没答完被挤掉时 2 秒补弹。
另外校验内置题库的完整性与 WatchClock 的单调计费。
"""

import json
import os
import random
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BANK_PATH = os.path.join(ROOT, "KioskLauncher", "app", "src", "main", "assets", "questions.json")

MIN_QUESTIONS_PER_ROUND = 1
MAX_QUESTIONS_PER_ROUND = 20
MIN_LEARNED_ORDER = 1
MAX_LEARNED_ORDER = 999
OVERLAY_RETRY_MS = 30_000
PENDING_RETRY_MS = 2_000

CHECKS = 0


def check(ok, what):
    global CHECKS
    CHECKS += 1
    if not ok:
        raise AssertionError(what)
    print("  [OK] " + what)


def load_bank():
    with open(BANK_PATH, "r", encoding="utf-8") as f:
        bank = json.load(f)
    return bank


def valid(q):
    opts = q.get("options", [])
    a = q.get("answer", -1)
    return len(opts) >= 2 and isinstance(a, int) and 0 <= a < len(opts) and bool(q.get("stem"))


def blank_or_equal(value, wanted):
    return (not value) or (not wanted) or value == wanted


def subject_matches(subject, wanted):
    return (not wanted) or subject in wanted


def pool(bank, gate, used):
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


def pick(bank, gate, used, rng):
    """严格对应 Questions.pick() 的无知识点分支（g32 四级兜底）。"""
    if not bank:
        return None
    p = pool(bank, gate, used)
    if p:
        return rng.choice(p)
    p = pool(bank, gate, set())
    if p:
        return rng.choice(p)
    whole = [q for q in bank if not used or q.get("id") not in used]
    if whole:
        return rng.choice(whole)
    return rng.choice(bank)


def int_range(key):
    return {
        "watch_minutes": (1, 600),
        "questions_per_round": (MIN_QUESTIONS_PER_ROUND, MAX_QUESTIONS_PER_ROUND),
        "pass_percent": (1, 100),
        "extra_cap": (0, 10),
        "rest_every_minutes": (0, 600),
        "rest_minutes": (0, 240),
        "learned_order": (MIN_LEARNED_ORDER, MAX_LEARNED_ORDER),
    }.get(key)


ALLOWED_KEYS = {
    "watch_minutes", "questions_per_round", "pass_percent", "extra_cap",
    "rest_every_minutes", "rest_minutes", "learned_order",
    "grade", "term", "subjects", "pin", "pin_mode", "pin_with_hour", "wake_to_home",
}


def apply_config(cfg, patch):
    """对应 LanServer.applyConfig()：白名单 + 范围校验，非法值忽略。"""
    applied = 0
    for k, v in patch.items():
        if k not in ALLOWED_KEYS:
            continue
        rng = int_range(k)
        if rng is not None:
            try:
                n = int(v)
            except (TypeError, ValueError):
                continue
            if n < rng[0] or n > rng[1]:
                continue
            cfg[k] = n
        elif isinstance(v, bool):
            cfg[k] = v
        else:
            cfg[k] = str(v)
        applied += 1
    return applied


class Latches:
    """对应 GateState 的 allowQuizTrigger / quizScreenClosed / release。"""

    def __init__(self):
        self.last_quiz = -OVERLAY_RETRY_MS
        self.pending = False

    def allow(self, now, away=True):
        if not away:
            return False
        if self.pending:
            if now - self.last_quiz < PENDING_RETRY_MS:
                return False
            self.last_quiz = now
            return True
        if now - self.last_quiz < OVERLAY_RETRY_MS:
            return False
        self.last_quiz = now
        self.pending = True
        return True

    def screen_closed(self):
        self.pending = True

    def release(self):
        self.pending = False
        self.last_quiz = -OVERLAY_RETRY_MS


def verify_bank(bank):
    print("[1] 内置题库完整性")
    check(len(bank) == 112, "题库应为 112 道，实际 %d" % len(bank))
    check(all(valid(q) for q in bank), "每题 options>=2 且 answer 是合法的 0-based 下标")
    orders = {}
    for q in bank:
        orders[q.get("order", 0)] = orders.get(q.get("order", 0), 0) + 1
    check(min(orders) >= 1, "题库最小 order=%d，learned_order 下限必须是 1" % min(orders))
    check(all(q.get("grade") == "二年级" and q.get("term") == "上册" for q in bank),
          "题库全部为二年级/上册，默认档案可命中")


def verify_pick(bank):
    print("[2] 空池兜底（题库为空白屏的根因）")
    rng = random.Random(20261104)
    cases = [
        ("默认档案", {"subjects": [], "grade": "二年级", "term": "上册", "learned_order": 99}),
        ("只学到第 1 单元", {"subjects": [], "grade": "二年级", "term": "上册", "learned_order": 1}),
        ("年级写错", {"subjects": [], "grade": "九年级", "term": "上册", "learned_order": 99}),
        ("学期写错", {"subjects": [], "grade": "二年级", "term": "下册", "learned_order": 99}),
        ("科目写错", {"subjects": ["不存在的科目"], "grade": "二年级", "term": "上册", "learned_order": 99}),
        ("learned_order=0（旧版可写入）", {"subjects": [], "grade": "二年级", "term": "上册", "learned_order": 0}),
    ]
    for name, gate in cases:
        filtered = pool(bank, gate, set())
        q = pick(bank, gate, set(), rng)
        check(q is not None, "%s：过滤池=%d 也必须抽到题" % (name, len(filtered)))
    all_used = {q["id"] for q in bank}
    q = pick(bank, cases[0][1], all_used, rng)
    check(q is not None, "本轮题全用过时也要能重复出题，不能返回 null")
    check(len(pool(bank, cases[5][1], set())) == 0,
          "learned_order=0 确实会把 112 道题全过滤掉 —— 所以必须拒绝写入该值")


def verify_release():
    print("[3] 放行判定（答对一个就出去的反证）")
    target = 5
    answers = [True, False, True, False, True, True, False, True]
    correct = 0
    released_at = None
    for i, right in enumerate(answers, 1):
        if right:
            correct += 1
        if correct >= target:
            released_at = i
            break
    check(released_at == 8, "5 道答对之前不得放行，实际第 %s 题才放行" % released_at)
    check(correct == 5, "放行时 correct 必须等于 target")

    cfg = {"questions_per_round": 5, "learned_order": 2}
    n = apply_config(cfg, {"questions_per_round": 0, "learned_order": 0,
                           "watch_minutes": 0, "subjects": "数学"})
    check(n == 1, "4 个 patch 里只有 subjects 合法，实际写入 %d 项" % n)
    check(cfg["questions_per_round"] == 5, "questions_per_round=0 必须被忽略（不能被 clamp 成 1）")
    check(cfg["learned_order"] == 2, "learned_order=0 必须被忽略（否则题库全空）")
    check(cfg["watch_minutes"] if "watch_minutes" in cfg else 10 >= 1, "watch_minutes=0 必须被忽略")

    cfg2 = {"questions_per_round": 5}
    apply_config(cfg2, {"questions_per_round": "5"})
    check(cfg2["questions_per_round"] == 5, "数字被写成字符串也要能规范化为整数，不能打断心跳")
    apply_config(cfg2, {"questions_per_round": 999, "admin_token": "hack"})
    check(cfg2["questions_per_round"] == 5, "越界值必须忽略")
    check("admin_token" not in cfg2, "白名单外的键不得写入")


def verify_latches():
    print("[4] 触发门闩（答一题后被挤掉，不能有 30 秒空窗）")
    l = Latches()
    check(l.allow(0), "t=0 首次到期弹题")
    check(not l.allow(1_000), "30 秒门闩内不得重复弹（防闪屏）")
    check(l.allow(30_000), "30 秒后可开启新一轮")
    l.release()

    l2 = Latches()
    check(l2.allow(0), "新一轮弹题")
    l2.screen_closed()  # 答了一题就被挤到后台，没答够
    check(l2.pending, "未答完必须挂 quiz_pending")
    check(not l2.allow(1_000), "2 秒短去抖内不重复弹")
    check(l2.allow(2_000), "2 秒后立刻补弹，不受 30 秒门闩限制")
    l2.release()
    check(not l2.pending and l2.last_quiz == -OVERLAY_RETRY_MS, "release() 必须清门闩与 pending")


def verify_clock():
    print("[5] 观看计时（单调、幂等、不重复计费）")
    accumulated = 0
    settle = 1_000
    def tick(now):
        nonlocal accumulated, settle
        delta = now - settle
        if 0 <= delta <= 12 * 3600_000:
            accumulated += delta
        elif delta < 0:
            pass  # 重启：绝不补断电空隙
        else:
            accumulated += min(max(0, delta), 5 * 60_000)
        settle = now
    tick(6_000)
    check(accumulated == 5_000, "首次结算 5000ms")
    tick(6_000)
    check(accumulated == 5_000, "重复 tick 不重复计费")
    tick(0)
    check(accumulated == 5_000, "重启后累计不丢也不倒扣")


SETTINGS_PREFIXES = ("com.android.settings", "com.android.tv.settings")
SOURCE_KEYS = (
    "livetv", "live_tv", "dvb", "dtv", "tvinput", "tv.input", "hdmi", "avinput",
    "cast", "miracast", "wifidisplay", "multiscreen", "airplay", "dlna",
    "screenmirror", "inputsource", "source", "com.android.tv",
    "com.google.android.tv", "com.mitv.tv", "com.skyworth.tv", "com.coocaa",
    "com.changhong", "com.hisense.tv",
)


def skip_reason(front, own_pkg="com.ts.launcher", quiz_alive=False, rest_alive=False,
                recent_launch=False, check_recent=True):
    """对应 GateService.skipReason()：返回跳过原因，None 表示允许 goHome()。"""
    if front is None:
        return "读不到前台"
    if front == own_pkg:
        return "前台就是本桌面"
    p = front.lower()
    if p in SETTINGS_PREFIXES or p.startswith("com.android.settings.") \
            or p.startswith("com.android.tv.settings.") \
            or "settings" in p or "setting" in p or "setupwizard" in p or "setup" in p:
        return "系统设置受保护"
    if any(k in p for k in SOURCE_KEYS):
        return "输入源/HDMI/投屏受保护"
    if quiz_alive:
        return "答题页在前台"
    if rest_alive:
        return "休息页在前台"
    if check_recent and recent_launch:
        return "刚从桌面打开的应用"
    return None


def verify_protected_front():
    print("[6] 唤醒链路受保护前台（进设置→网络总自己回桌面）")
    settings = [
        "com.android.settings",
        "com.mitv.settings",
        "com.xiaomi.mitv.settings",
        "com.tcl.settings",
        "com.skyworth.settings",
        "com.hisense.settings",
        "com.android.tv.settings",
    ]
    for pkg in settings:
        check(skip_reason(pkg) == "系统设置受保护", "%s 必须受保护，不得被拉回桌面" % pkg)
    sources = ["com.android.tv", "com.mitv.dtv", "com.skyworth.tv.live",
               "com.hisense.hdmi", "com.example.miracast", "com.coocaa.source"]
    for pkg in sources:
        check(skip_reason(pkg) == "输入源/HDMI/投屏受保护", "%s 必须受保护" % pkg)
    for pkg, flag in [("com.ts.launcher", "前台就是本桌面"),
                      ("com.cibn.tv", None)]:
        # 本包一定受保护；普通视频 App 靠"刚从桌面打开"保护。
        if pkg == "com.ts.launcher":
            check(skip_reason(pkg) == flag, "本包（含答题页/休息页/家长设置）不得被拉回")
        else:
            check(skip_reason(pkg, recent_launch=True) == "刚从桌面打开的应用",
                  "刚从桌面点开的视频 App 不得被拉回")
            check(skip_reason(pkg, recent_launch=False) is None,
                  "非受保护、非最近启动的前台才允许拉回（仅在开机宽限期内）")
    check(skip_reason("com.android.settings", quiz_alive=True) == "系统设置受保护",
          "系统设置即便叠加答题页标志也仍然受保护")
    check(skip_reason("com.cibn.tv", rest_alive=True) == "休息页在前台",
          "休息页在前台时不拉回")


def main():
    if not os.path.isfile(BANK_PATH):
        print("找不到题库：" + BANK_PATH, file=sys.stderr)
        return 2
    bank = load_bank()
    verify_bank(bank)
    verify_pick(bank)
    verify_release()
    verify_latches()
    verify_clock()
    verify_protected_front()
    print("\n全部通过，共 %d 项断言。" % CHECKS)
    return 0


if __name__ == "__main__":
    sys.exit(main())
