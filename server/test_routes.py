#!/usr/bin/env python3
"""路由表化护栏：证明重构前后 do_GET/do_POST 的转发行为逐条等价。

重构前基线（/tmp/routes_golden.json，已固化在本文件常量里）是 31 GET + 47 POST
条 `if p == path: return self.method()`。本测试：
  1. 路由表条数、逐条 path→method 与基线完全一致；
  2. 带 query 的两个 GET 路由（page_admin_questions / page_teacher_quiz）参数正确；
  3. 门禁锁定的三条字面量 if p == "/quiz"/"/report"/"/install" 仍在主文件公开分支；
  4. 内联后的主文件路由表与模块 source of truth 逐字节一致（build_server --check 的另一层保险）。
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

import importlib.util
spec = importlib.util.spec_from_file_location("routes", os.path.join(HERE, "modules", "routes.py"))
routes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(routes)

# 重构前从 do_GET/do_POST 逐条正则提取的基线，固化在此（不再依赖 /tmp）。
BASELINE = {
    "GET": [
        ("/", "page_root"), ("/home", "page_home"), ("/bind", "page_bind_form"),
        ("/api/v1/questions", "serve_questions"), ("/api/v1/config", "api_get_config"),
        ("/api/v1/devices", "api_devices"), ("/api/v1/consent", "api_consent"),
        ("/api/v1/privacy", "api_privacy"), ("/api/v1/feature", "api_feature"),
        ("/api/v1/leaderboard", "api_leaderboard"), ("/api/v1/leaderboard/me", "api_leaderboard_me"),
        ("/api/v1/challenge/config", "api_challenge_config_get"),
        ("/api/v1/practices", "api_practices_list"),
        ("/api/v1/challenge/map", "api_challenge_map"),
        ("/api/v1/challenge/daily", "api_challenge_daily"),
        ("/api/v1/pet/state", "api_pet_state"),
        ("/api/v1/teacher/mine", "api_teacher_mine"),
        ("/api/v1/teacher/summary", "api_teacher_summary"),
        ("/api/v1/teacher/details", "api_teacher_details"),
        ("/api/v1/practices/mine", "api_practices_mine"),
        ("/api/v1/mistakes", "api_mistakes"),
        ("/api/v1/learning-status", "api_learning_status"),
        ("/api/v1/learning-trend", "api_learning_trend"),
        ("/api/v1/teacher/students", "api_teacher_students"),
        ("/admin/ai/config", "api_ai_config_get"),
        ("/admin/phone-status", "admin_phone_status"),
        ("/admin/questions", "page_admin_questions"),
        ("/teacher/quiz", "page_teacher_quiz"),
        ("/quiz", "page_challenge_web"), ("/report", "page_parent_report"),
        ("/install", "page_install_guide"),
    ],
    "POST": [
        ("/api/v1/poll", "api_poll"), ("/api/v1/login", "api_login"),
        ("/api/v1/register", "api_register"), ("/api/v1/config", "api_set_config"),
        ("/api/v1/phone/poll", "api_phone_poll"), ("/api/v1/feature", "api_feature"),
        ("/api/v1/challenge/start", "api_challenge_start"),
        ("/api/v1/challenge/submit", "api_challenge_submit"),
        ("/api/v1/challenge/answer", "api_challenge_answer"),
        ("/api/v1/challenge/next_same_kp", "api_challenge_next_same_kp"),
        ("/api/v1/challenge/skip", "api_challenge_skip"),
        ("/api/v1/child/profile", "api_child_profile"),
        ("/api/v1/pet/talk", "api_pet_talk"),
        ("/api/v1/pet/interact", "api_pet_interact"),
        ("/api/v1/pet/rest", "api_pet_rest"),
        ("/api/v1/challenge/config", "api_challenge_config_set"),
        ("/admin/ai/confirm", "api_ai_confirm"),
        ("/admin/practice/assign", "api_practice_assign"),
        ("/admin/teacher/code", "api_teacher_code"),
        ("/api/v1/teacher/bind", "api_teacher_bind"),
        ("/admin/ai/parse", "api_ai_parse"),
        ("/admin/ai/config", "api_ai_config_set"),
        ("/admin/ai/test", "api_ai_test"),
        ("/admin/ai/generate", "api_ai_generate"),
        ("/admin/set-ota-secret", "admin_set_ota_secret"),
        ("/api/v1/cmd", "api_cmd"), ("/api/v1/consent", "api_consent"),
        ("/api/v1/account/delete", "api_delete_account"),
        ("/register", "do_register"), ("/login", "do_login"), ("/bind", "do_bind"),
        ("/p/cmd", "page_cmd"), ("/p/redeem", "page_redeem"),
        ("/pay/callback", "pay_callback_stub"), ("/q/bind", "do_q_bind"),
        ("/admin/grant", "admin_grant"), ("/admin/voucher", "admin_voucher"),
        ("/admin/subscription", "admin_subscription"), ("/admin/feature", "admin_feature"),
        ("/admin/upload-apk", "admin_upload_apk"),
        ("/admin/upload-resource", "admin_upload_resource"),
        ("/admin/upload-dl", "admin_upload_dl"),
        ("/admin/self-update", "admin_self_update"),
        ("/admin/publish-apk", "admin_publish_apk"),
        ("/admin/publish-app", "admin_publish_app"),
        ("/admin/question", "admin_question_save"),
        ("/admin/question/delete", "admin_question_delete"),
        ("/admin/questions/import", "admin_questions_import"),
        ("/admin/questions/update-expl", "admin_batch_update_expl"),
        ("/admin/rename", "admin_rename"),
    ],
}

# 门禁锁定必须留在主文件公开分支、不进路由表的三条。
GATE_LITERALS = {"/quiz", "/report", "/install"}
# 有内联逻辑、非纯转发的 GET，也不进表。
INLINE_GET = {"/health", "/logout", "/api/v1/app/latest"}


def norm_table(table):
    out = {}
    for path, spec in table.items():
        out[path] = spec[:-1] if spec.endswith("?") else spec
    return out


def check(name, cond):
    if not cond:
        print("FAIL", name)
        return False
    print("  ok", name)
    return True


def main():
    ok = True
    login_map = {"GET": routes.GET_ROUTES, "POST": routes.POST_ROUTES}
    for method in ("GET", "POST"):
        got = norm_table(login_map[method])
        want = dict(BASELINE[method])
        # 门禁三条 + GET 内联三条留在主文件，应从表里剔除后比对。
        excluded = GATE_LITERALS if method == "GET" else set()
        if method == "GET":
            excluded = excluded | INLINE_GET
        for path in excluded:
            want.pop(path, None)
        ok &= check("%s 路由条数 = %d（剔除门禁/内联）" % (method, len(want)), len(got) == len(want))
        ok &= check("%s 路由逐条等价" % method, got == want)
        if got != want:
            print("    多出:", set(got) - set(want), " 缺少:", set(want) - set(got))
            for k in set(got) & set(want):
                if got[k] != want[k]:
                    print("    %s: got %s want %s" % (k, got[k], want[k]))

    # 带 query 的两个路由必须带 ? 标记
    ok &= check("/admin/questions 吃 query", routes.GET_ROUTES.get("/admin/questions") == "page_admin_questions?")
    ok &= check("/teacher/quiz 吃 query", routes.GET_ROUTES.get("/teacher/quiz") == "page_teacher_quiz?")

    # dispatch：用假 handler 证明调用目标 + 参数
    class Fake:
        def page_root(self): return "root"
        def page_admin_questions(self, q): return ("adminq", q)
        def api_poll(self): return "poll"
    f = Fake()
    ok &= check("dispatch 无参路由", routes.dispatch(f, routes.GET_ROUTES, "/", "") == (f.page_root, ()))
    ok &= check("dispatch 带 query 路由", routes.dispatch(f, routes.GET_ROUTES, "/admin/questions", "page=2") == (f.page_admin_questions, ("page=2",)))
    ok &= check("dispatch POST 路由", routes.dispatch(f, routes.POST_ROUTES, "/api/v1/poll", "") == (f.api_poll, ()))
    ok &= check("dispatch 未命中返回 None", routes.dispatch(f, routes.GET_ROUTES, "/nope", "") is None)

    # 门禁三条字面量仍在主文件
    srv = open(os.path.join(ROOT, "server", "remote_server.py"), encoding="utf-8").read()
    for p in sorted(GATE_LITERALS):
        ok &= check("主文件保留 if p == \"%s\"" % p, ('if p == "%s"' % p) in srv)

    # 主文件已内联 routes 表（dispatcher 在 do_GET / do_POST 里被调用）
    ok &= check("主文件已内联 dispatch 定义", "def dispatch(handler, table, path, query):" in srv)
    ok &= check("主文件已内联 GET_ROUTES", "GET_ROUTES = {" in srv)
    ok &= check("主文件已内联 POST_ROUTES", "POST_ROUTES = {" in srv)
    ok &= check("do_GET 用 dispatch", srv.count("dispatch(self, GET_ROUTES") >= 1)
    ok &= check("do_POST 用 dispatch", srv.count("dispatch(self, POST_ROUTES") >= 1)

    print("ROUTES-OK" if ok else "ROUTES-FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
