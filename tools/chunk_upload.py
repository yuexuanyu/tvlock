#!/usr/bin/env python3
"""分片上传 APK 到线上，绕开公网中继对单次请求体大小的限制。

用法：
  TVLOCK_ADMIN_TOKEN=xxxx python3 tools/chunk_upload.py <channel> <apk> <versionCode> <versionName>

协议（对应 server/remote_server.py 的 /admin/chunk-upload）：
  init     POST body=JSON{name,size,sha256,vc,vn,channel} -> {upload_id,chunk_size}
  put      POST X-Upload-Id/X-Chunk-Index, body=分片字节 -> {ok,index}
  finalize POST X-Upload-Id -> 拼接+校验+登记发布 -> release

设计要点：
  - 分片 512KB：实测公网 DERP 中继单次 ≤1MB 可过，>1MB 卡死。
  - 每片单独请求、失败重试 3 次；断点续传（已上传分片服务端保留）。
  - 最终 sha256 由服务端校验，与本地计算比对，坏了直接拒绝发布。
"""
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request

SERVER = os.environ.get("TVLOCK_SERVER", "https://erazer-msfv41qq.tail77240e.ts.net")
TOKEN = os.environ.get("TVLOCK_ADMIN_TOKEN", "")
CHUNK = 512 * 1024
RETRY = 3


def post(path, body, headers):
    h = dict(headers)
    h["X-Admin-Token"] = TOKEN
    if isinstance(body, (dict, list)):
        body = json.dumps(body).encode("utf-8")
        h.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(SERVER + path, data=body, headers=h, method="POST")
    last = None
    for attempt in range(RETRY):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return json.loads(r.read().decode("utf-8")), r.status
        except urllib.error.HTTPError as e:
            raw = e.read().decode("utf-8", "replace")
            try:
                return json.loads(raw), e.code
            except Exception:
                return {"error": raw[:200]}, e.code
        except Exception as e:
            last = e
            time.sleep(1 + attempt)
    raise RuntimeError("请求失败 %s: %s" % (path, last))


def main():
    if len(sys.argv) != 5:
        sys.exit("用法: chunk_upload.py <channel> <apk> <versionCode> <versionName>")
    channel, apk, vc, vn = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
    if not TOKEN:
        sys.exit("缺 TVLOCK_ADMIN_TOKEN")
    if not os.path.isfile(apk):
        sys.exit("找不到 APK: " + apk)

    name = os.path.basename(apk)
    size = os.path.getsize(apk)
    h = hashlib.sha256()
    with open(apk, "rb") as f:
        for b in iter(lambda: f.read(65536), b""):
            h.update(b)
    sha = h.hexdigest()
    total = (size + CHUNK - 1) // CHUNK
    print("→ %s %s v%s(vc%d) %d bytes sha=%s chunks=%d" %
          (channel, name, vn, vc, size, sha[:16], total), flush=True)

    meta, code = post("/admin/chunk-upload",
                      {"name": name, "size": size, "sha256": sha,
                       "vc": vc, "vn": vn, "channel": channel},
                      {"X-Chunk-Mode": "init"})
    if code != 200 or not meta.get("ok"):
        sys.exit("init 失败: %s" % meta)
    uid = meta["upload_id"]
    chunk_size = meta.get("chunk_size", CHUNK)
    print("  upload_id=%s chunk_size=%d" % (uid, chunk_size), flush=True)

    with open(apk, "rb") as f:
        for i in range(total):
            data = f.read(chunk_size)
            resp, code = post("/admin/chunk-upload", data,
                              {"X-Chunk-Mode": "put", "X-Upload-Id": uid,
                               "X-Chunk-Index": str(i)})
            if code != 200 or not resp.get("ok"):
                sys.exit("第 %d/%d 片失败: %s" % (i + 1, total, resp))
            if (i + 1) % 20 == 0 or i + 1 == total:
                print("  已传 %d/%d 片 (%.1f%%)" %
                      (i + 1, total, 100.0 * (i + 1) / total), flush=True)

    resp, code = post("/admin/chunk-upload", b"",
                      {"X-Chunk-Mode": "finalize", "X-Upload-Id": uid})
    if code != 200 or not resp.get("ok"):
        sys.exit("finalize 失败: %s" % resp)
    print("✓ 发布成功", flush=True)
    print("  version_code=%s version_name=%s" %
          (resp.get("version_code"), resp.get("version_name")), flush=True)
    print("  sha256=%s" % resp.get("sha256"), flush=True)
    print("  url=%s" % resp.get("url"), flush=True)


if __name__ == "__main__":
    main()
