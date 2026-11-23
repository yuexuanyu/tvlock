#!/usr/bin/env python3
"""把校验过的判断题/朗读题导入线上题库。

用法：python3 server/import_new_types.py /tmp/judge_clean.json
"""
import json
import sys
import urllib.request

ADMIN = "j_ykNbvhicFOjCALSXSQhyEIUyS5ieSHvS0UJlTcZdc"
SERVER = "https://erazer-msfv41qq.tail77240e.ts.net"

def post(path, body, admin=True):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(SERVER + path, data=data, method="POST")
    req.add_header("Content-Type", "application/json")
    if admin:
        req.add_header("X-Admin-Token", ADMIN)
    with urllib.request.urlopen(req, timeout=90) as r:
        return json.loads(r.read().decode("utf-8"))

if __name__ == "__main__":
    path = sys.argv[1]
    items = json.load(open(path, encoding="utf-8"))
    print("导入", len(items), "条 ->", post("/admin/questions/import", items))
