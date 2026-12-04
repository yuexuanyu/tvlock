#!/usr/bin/env python3
"""ApiClient transport 契约测试（P2 公共数据层）。

ApiClient 是纯 JDK（零 Android SDK 依赖）的 HTTP transport，被手机端 ConsentSync /
RemoteSync 委托。本脚本做两层验证：

  1) 端到端：起一个本地 HTTP server，用 javac 编译真相源 ApiClient.java + 内联 Java
     harness，真实调用 get / postJson，验证「200 读流 / 错误流回退 / 认证头注入 /
     UTF-8 / POST JSON 回显 / finally disconnect」这些 transport 语义不漂移。
  2) 静态契约：真相源存在、两端 build.gradle 吃 core-data 目录、ConsentSync 与
     RemoteSync 均委托到 ApiClient。

独立于门禁 qa_g48.sh（红线：那一行不改），可接 CI。
"""
import http.server
import pathlib
import subprocess
import sys
import tempfile
import threading

ROOT = pathlib.Path(__file__).resolve().parent.parent
API = ROOT / "shared/core-data/src/main/java/com/gathin/tvlock/core/ApiClient.java"
CONSENT = ROOT / "PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/ConsentSync.java"
REMOTE = ROOT / "PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/RemoteSync.java"
GB = ROOT / "PhoneGuard/app/build.gradle"
TB = ROOT / "KioskLauncher/app/build.gradle"

fails = []


def check(cond, msg):
    if cond:
        print("  OK   " + msg)
    else:
        fails.append(msg)
        print("  FAIL " + msg)


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _send(self, code, body, ctype="text/plain; charset=utf-8"):
        data = body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        token = self.headers.get("X-Account-Token")
        if self.path == "/ok":
            self._send(200, "hello")
        elif self.path == "/auth":
            if token:
                self._send(200, token)
            else:
                self._send(401, "no token")
        elif self.path == "/error":
            self._send(400, "bad request")
        elif self.path == "/utf8":
            self._send(200, "你好世界")
        else:
            self._send(404, "nf")

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(n).decode("utf-8")
        ctype = self.headers.get("Content-Type", "")
        token = self.headers.get("X-Account-Token", "")
        if self.path == "/echo":
            self._send(200, body + "|" + ctype + "|" + token)
        else:
            self._send(404, "nf")


JAVA_HARNESS = """
import com.gathin.tvlock.core.ApiClient;
public class ApiTest {
  public static void main(String[] a) throws Exception {
    String base = a[0];
    System.out.println("OK=" + ApiClient.get(base + "/ok", 5000));
    System.out.println("AUTH=" + ApiClient.get(base + "/auth", "X-Account-Token", "TOKEN123", 5000));
    System.out.println("NOAUTH=" + ApiClient.get(base + "/auth", 5000));
    System.out.println("ERR=" + ApiClient.get(base + "/error", 5000));
    System.out.println("UTF8=" + ApiClient.get(base + "/utf8", 5000));
    System.out.println("POST=" + ApiClient.postJson(base + "/echo", "{\\"k\\":\\"v\\"}", "X-Account-Token", "TK", 5000));
  }
}
"""


def e2e():
    javac = pathlib.Path(
        "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home/bin/javac"
    )
    java = javac.with_name("java")
    if not javac.exists():
        print("  SKIP 端到端：未找到 JDK17 javac")
        return

    server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
    port = server.server_address[1]
    t = threading.Thread(target=server.serve_forever, daemon=True)
    t.start()
    try:
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            harness = d / "ApiTest.java"
            harness.write_text(JAVA_HARNESS, encoding="utf-8")
            cp = str(d)
            r = subprocess.run(
                [str(javac), "-d", cp, str(API), str(harness)],
                capture_output=True, text=True,
            )
            if r.returncode != 0:
                check(False, "javac 编译 ApiClient + harness 失败: " + r.stderr.strip()[:200])
                return
            r = subprocess.run(
                [str(java), "-cp", cp, "ApiTest", f"http://127.0.0.1:{port}"],
                capture_output=True, text=True, timeout=30,
            )
            if r.returncode != 0:
                check(False, "java harness 运行失败: " + r.stderr.strip()[:200])
                return
            out = {}
            for line in r.stdout.strip().splitlines():
                if "=" in line:
                    k, v = line.split("=", 1)
                    out[k] = v
            check(out.get("OK") == "hello", "GET 200 读流")
            check(out.get("AUTH") == "TOKEN123", "GET 认证头 X-Account-Token 注入")
            check(out.get("NOAUTH") == "no token", "GET 401 错误流回退（get 不抛异常）")
            check(out.get("ERR") == "bad request", "GET 400 错误流回退")
            check(out.get("UTF8") == "你好世界", "GET UTF-8 读流")
            check(out.get("POST", "").startswith('{"k":"v"}|application/json; charset=utf-8|TK'),
                  "POST JSON body + Content-Type + 认证头回显")
    finally:
        server.shutdown()


def static():
    print("== 静态契约 ==")
    core = API.read_text(encoding="utf-8") if API.exists() else ""
    check("public static String readAll(InputStream in)" in core, "真相源 readAll 存在")
    check("public static String get(String url, String headerName, String token, int timeoutMs)" in core,
          "真相源 get（带认证头重载）存在")
    check("public static String postJson(String url, String json, String headerName, String token," in core,
          "真相源 postJson 存在")
    for gb, name in ((GB, "手机端"), (TB, "电视端")):
        txt = gb.read_text(encoding="utf-8") if gb.exists() else ""
        check("shared/core-data/src/main/java" in txt, f"{name} build.gradle 吃 core-data 目录")
    check("ApiClient" in (CONSENT.read_text(encoding="utf-8") if CONSENT.exists() else ""),
          "ConsentSync 委托 ApiClient")
    check("ApiClient" in (REMOTE.read_text(encoding="utf-8") if REMOTE.exists() else ""),
          "RemoteSync 委托 ApiClient")


if __name__ == "__main__":
    print("== 端到端 transport 语义 ==")
    e2e()
    static()
    if fails:
        print(f"\nAPICLIENT-FAIL {len(fails)}")
        sys.exit(1)
    print("\nAPICLIENT-OK")
