#!/usr/bin/env python3
"""HTTP 路由表（do_GET / do_POST 纯转发统一登记，source of truth）。

背景（P5 真重构 · 路由表化）：
    remote_server.py 的 do_GET / do_POST 曾是 78 条 `if p == "/xxx": return self.method()`
    的复制粘贴 —— 加一个接口就要在几百行 if 链里插一段，正是「补丁加补丁」的来源。
    本模块把**纯转发**路由收敛成两张声明式字典 + 一个 dispatch。

不进表的路由（仍留在主文件 do_GET / do_POST 公开分支）：
    - 门禁 qa_g48.sh 锁定的三条字面量：`if p == "/quiz"` / `"/report"` / `"/install"`。
    - 有内联逻辑、非纯转发的：`/health` / `/logout` / `/api/v1/app/latest`。
    - 前缀路由：`/q/`（扫码）/ `/dl/`（下载）。

值以 `?` 结尾表示该方法要吃 `u.query`（如 /admin/questions?page=1）。

本文件由 tools/build_server.py 逐字节内联回 server/remote_server.py 的
`# @inline:routes:begin/end` 区；改这里后必须跑 `python3 tools/build_server.py`。
"""
# @inline-payload:begin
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
# @inline-payload:end
