"""勋章 / 知识点复习分 / 订阅提示纯函数（P5b 第三批模块化抽出，构建时内联回 remote_server.py）。

本模块是开发态真相源；部署态仍是单文件 remote_server.py（Dockerfile 只 COPY 两文件、
supervisor 只回滚单文件、self-update 推单文件字节）。tools/build_server.py 负责把
@payload 之间的原样字节内联回主文件，--check 保证两边不漂移。

依赖：_fmt_date / sub_notice 用标准库 time，sub_notice 读模块级常量 NOTICE_DAYS。
NOTICE_DAYS 随 payload 一起搬迁（与主文件订阅常量区同源、原样字节），与 grading.py
的 WRITE_TYPES 同模式；主文件内联后 srv.NOTICE_DAYS 仍可读取，test_progress 不受影响。
badges_of / kp_due_score / remote_allowed 无外部依赖，纯入参。
"""
import time  # 仅开发态 import；内联 payload 所在主文件已 import time

# @inline-payload:begin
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
# @inline-payload:end
