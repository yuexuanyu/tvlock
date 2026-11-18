#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""quiz_server.py —— 在线题库的本地签名服务（纯 Python3 标准库，零依赖）。

用途：在本机起一个 HTTP 服务，让电视（或 curl）拉取按约定签名的题库，做端到端验证。

用法：
    python3 tools/quiz_server.py --port 18099 --secret <hex> \
        --bank KioskLauncher/app/src/main/assets/questions.json [--version 1]

接口：
    GET /            → 同 /questions
    GET /questions   → 200  {"version":N,"sig":"<hex>","questions":[...]}
    If-None-Match 命中当前 ETag → 304（无 body）

签名约定（必须与 app 的 sync/SignedJson.java 逐字节一致，改这里必须同步改那边）：
    canonicalBytes = 对 questions 数组做「确定性序列化」的 UTF-8 字节：
      - 对象 {"键":值,...}：键按 Unicode code point 升序（题库键名为 ASCII，与 Java TreeMap 的
        String 序一致）；键值间一个冒号、元素间一个逗号、无多余空白；
      - 数组 [值,...]：保持原顺序；
      - 字符串 "..."：转义 " \\ \\b \\f \\n \\r \\t，其余 <0x20 写成 \\u00xx（小写、4 位），
        非 ASCII（中文）原样输出；
      - 数字：只允许整数，输出十进制无小数点/无指数（非整数直接报错）；
      - 布尔 true/false；null null。
    sig = hex_lower(HMAC_SHA256(secret_bytes, canonicalBytes))
"""

import argparse
import hashlib
import hmac
import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# 与 app/src/main/java/com/gathin/tvhome/sync/SignedJson.java 的 SECRET_HEX 默认保持一致，
# 但正式使用时请显式传 --secret（两端必须一致）。
# 已轮换：真实密钥不再入库，从环境变量或 server/.env.ota 读取。
DEFAULT_SECRET_HEX = (os.environ.get("TVLOCK_OTA_SECRET") or "").strip().lower() \
    or "0000000000000000000000000000000000000000000000000000000000000000"


# --------------------------------------------------------------------- canonical
def _append_str(sb, s):
    sb.append('"')
    for ch in s:
        o = ord(ch)
        if ch == '"':
            sb.append('\\"')
        elif ch == '\\':
            sb.append('\\\\')
        elif ch == '\n':
            sb.append('\\n')
        elif ch == '\r':
            sb.append('\\r')
        elif ch == '\t':
            sb.append('\\t')
        elif ch == '\b':
            sb.append('\\b')
        elif ch == '\f':
            sb.append('\\f')
        elif o < 0x20:
            sb.append('\\u%04x' % o)
        else:
            sb.append(ch)
    sb.append('"')


def _append(sb, v):
    # bool 必须在 int 之前判断（Python 里 bool 是 int 的子类）
    if v is None:
        sb.append('null')
    elif isinstance(v, bool):
        sb.append('true' if v else 'false')
    elif isinstance(v, str):
        _append_str(sb, v)
    elif isinstance(v, int):
        sb.append(str(v))
    elif isinstance(v, float):
        if not (v == int(v)):
            raise ValueError('canonical 只支持整数，收到 %r' % (v,))
        sb.append(str(int(v)))
    elif isinstance(v, dict):
        sb.append('{')
        for i, k in enumerate(sorted(v.keys())):
            if i:
                sb.append(',')
            _append_str(sb, str(k))
            sb.append(':')
            _append(sb, v[k])
        sb.append('}')
    elif isinstance(v, (list, tuple)):
        sb.append('[')
        for i, x in enumerate(v):
            if i:
                sb.append(',')
            _append(sb, x)
        sb.append(']')
    else:
        raise ValueError('canonical 不支持的类型：%r' % (type(v),))


def canonical_bytes(questions):
    """把 questions 数组序列化成与 Java 端一致的 canonical UTF-8 字节。"""
    sb = []
    _append(sb, questions)
    return ''.join(sb).encode('utf-8')


# --------------------------------------------------------------------- payload
def build_payload(bank_path, secret_hex, version):
    with open(bank_path, 'r', encoding='utf-8') as f:
        questions = json.load(f)
    if not isinstance(questions, list):
        raise SystemExit('题库根节点必须是数组：' + bank_path)
    secret = bytes.fromhex(secret_hex)

    canon = canonical_bytes(questions)
    sig = hmac.new(secret, canon, hashlib.sha256).hexdigest()

    envelope = {'version': int(version), 'sig': sig, 'questions': questions}
    body = json.dumps(envelope, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    etag = '"' + hashlib.sha256(body).hexdigest() + '"'
    return {
        'body': body,
        'etag': etag,
        'sig': sig,
        'canon_len': len(canon),
        'canon_sha256': hashlib.sha256(canon).hexdigest(),
        'count': len(questions),
        'version': int(version),
    }


# --------------------------------------------------------------------- server
class Handler(BaseHTTPRequestHandler):
    server_version = 'QuizServer/1'
    protocol_version = 'HTTP/1.1'

    def _serve(self):
        if self.path.split('?')[0] not in ('/', '/questions'):
            self.send_response(404)
            self.send_header('Content-Length', '0')
            self.end_headers()
            return
        st = self.server.state
        inm = self.headers.get('If-None-Match')
        if inm and inm.strip() == st['etag']:
            self.send_response(304)
            self.send_header('ETag', st['etag'])
            self.send_header('Content-Length', '0')
            self.end_headers()
            print('[304] %s  If-None-Match 命中' % self.path)
            return
        body = st['body']
        self.send_response(200)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('ETag', st['etag'])
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        print('[200] %s  %d bytes  sig=%s…' % (self.path, len(body), st['sig'][:12]))

    def do_GET(self):
        self._serve()

    def do_HEAD(self):
        self._serve()

    def log_message(self, fmt, *args):
        pass  # 用自定义打印，避免默认 stderr 噪音


def main(argv):
    ap = argparse.ArgumentParser(description='在线题库签名服务（端到端验证用）')
    ap.add_argument('--port', type=int, default=18099)
    ap.add_argument('--secret', default=DEFAULT_SECRET_HEX,
                    help='与 Java SignedJson.SECRET_HEX 一致的 64 位 hex（32 字节）')
    ap.add_argument('--bank', default=None,
                    help='题库源文件（默认取工程内置 assets/questions.json）')
    ap.add_argument('--version', type=int, default=1)
    ap.add_argument('--dump-only', action='store_true', help='只打印中间值后退出，不起服务')
    args = ap.parse_args(argv)

    bank = args.bank
    if not bank:
        here = os.path.dirname(os.path.abspath(__file__))
        root = os.path.dirname(here)
        bank = os.path.join(root, 'KioskLauncher', 'app', 'src', 'main', 'assets', 'questions.json')
    if not os.path.isfile(bank):
        raise SystemExit('找不到题库：' + bank)
    if len(bytes.fromhex(args.secret)) != 32:
        raise SystemExit('--secret 必须是 32 字节（64 个 hex 字符）')

    payload = build_payload(bank, args.secret, args.version)

    print('=' * 70)
    print('题库源   : %s（%d 题）' % (bank, payload['count']))
    print('version  : %d' % payload['version'])
    print('canonical: %d bytes  sha256=%s' % (payload['canon_len'], payload['canon_sha256']))
    print('sig      : %s' % payload['sig'])
    print('ETag     : %s' % payload['etag'])
    print('=' * 70)

    if args.dump_only:
        return 0

    httpd = ThreadingHTTPServer(('0.0.0.0', args.port), Handler)
    httpd.state = payload
    print('监听 http://0.0.0.0:%d/questions  （Ctrl-C 停止）' % args.port)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print('\n已停止')
    finally:
        httpd.server_close()
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
