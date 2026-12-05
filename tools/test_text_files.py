#!/usr/bin/env python3
"""TextFiles 纯文本读取契约测试（P4 UI 分层第一步）。

TextFiles 是纯 JDK 工具类（零 Android SDK），被 MainActivity 的 showPrivacy /
showCamDiagLog 委托。本脚本用 javac 编译真相源 + 内联 Java harness，真实调用
readAll / readTail，验证边界行为不漂移：
  - readAll：正常读 UTF-8 / 空流 / 读异常兜底 / null 流
  - readTail：整文件 / 尾部截断 / 文件不存在提示 / 空文件
  - 静态契约：TextFiles 存在、MainActivity 两处已委托、两端 build.gradle 吃 core-data
"""
import pathlib
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "shared/core-data/src/main/java/com/gathin/tvlock/core/TextFiles.java"
ACT = ROOT / "PhoneGuard/app/src/main/java/com/gathin/tvlock/guard/MainActivity.java"
GB = ROOT / "PhoneGuard/app/build.gradle"
TB = ROOT / "KioskLauncher/app/build.gradle"

fails = []


def check(cond, msg):
    if cond:
        print("  OK   " + msg)
    else:
        fails.append(msg)
        print("  FAIL " + msg)


HARNESS = r'''
import com.gathin.tvlock.core.TextFiles;
import java.io.*;
import java.nio.charset.StandardCharsets;

public class TFHarness {
    static int fails = 0;
    static void eq(String name, String got, String want) {
        if (want.equals(got)) System.out.println("  OK   " + name);
        else { fails++; System.out.println("  FAIL " + name + " got=[" + got + "] want=[" + want + "]"); }
    }
    public static void main(String[] a) throws Exception {
        // readAll: 正常 UTF-8（含中文）
        ByteArrayInputStream in = new ByteArrayInputStream("你好世界".getBytes("UTF-8"));
        eq("readAll UTF-8", TextFiles.readAll(in, "FB"), "你好世界");
        // readAll: 空流
        eq("readAll 空流", TextFiles.readAll(new ByteArrayInputStream(new byte[0]), "FB"), "");
        // readAll: null
        eq("readAll null", TextFiles.readAll(null, "FB"), "FB");
        // readAll: 读异常兜底
        InputStream bad = new InputStream() {
            public int read() throws IOException { throw new IOException("boom"); }
        };
        eq("readAll 异常兜底", TextFiles.readAll(bad, "FB"), "FB");

        File dir = new File(System.getProperty("java.io.tmpdir"), "tf_" + System.nanoTime());
        dir.mkdirs();
        // readTail: 整文件（maxBytes=0）
        File f1 = new File(dir, "full.txt");
        try (FileOutputStream fo = new FileOutputStream(f1)) {
            fo.write("abcdefghij".getBytes("UTF-8"));
        }
        eq("readTail 整文件", TextFiles.readTail(f1, 0, "MISS"), "abcdefghij");
        // readTail: 尾部 4 字节
        eq("readTail 尾部4字节", TextFiles.readTail(f1, 4, "MISS"), "ghij");
        // readTail: maxBytes 超长
        eq("readTail 超长", TextFiles.readTail(f1, 999, "MISS"), "abcdefghij");
        // readTail: 文件不存在
        eq("readTail 不存在", TextFiles.readTail(new File(dir, "none"), 4, "MISS"), "MISS");
        // readTail: 空文件
        File f2 = new File(dir, "empty.txt");
        f2.createNewFile();
        eq("readTail 空文件", TextFiles.readTail(f2, 4, "MISS"), "");

        f1.delete(); f2.delete(); dir.delete();
        System.out.println("JAVA RESULT fails=" + fails);
        if (fails > 0) System.exit(1);
    }
}
'''

print("== 静态契约 ==")
check(SRC.exists(), "TextFiles.java 真相源存在")
act = ACT.read_text(encoding="utf-8") if ACT.exists() else ""
check("TextFiles.readAll(" in act, "showPrivacy 委托 TextFiles.readAll")
check("TextFiles.readTail(" in act, "showCamDiagLog 委托 TextFiles.readTail")
gb = GB.read_text(encoding="utf-8") if GB.exists() else ""
tb = TB.read_text(encoding="utf-8") if TB.exists() else ""
check("core-data" in gb, "PhoneGuard build.gradle 吃 core-data")
check("core-data" in tb, "KioskLauncher build.gradle 吃 core-data")

print("== 端到端（javac + java harness）==")
javac = pathlib.Path(
    "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home/bin/javac")
java = javac.with_name("java")
if not javac.exists():
    print("  SKIP 端到端：未找到 JDK17 javac")
else:
  with tempfile.TemporaryDirectory() as td:
    d = pathlib.Path(td)
    (d / "com/gathin/tvlock/core").mkdir(parents=True)
    (d / "com/gathin/tvlock/core/TextFiles.java").write_bytes(SRC.read_bytes())
    (d / "TFHarness.java").write_text(HARNESS, encoding="utf-8")
    cp = subprocess.run([str(javac), "-d", str(d),
                         str(d / "com/gathin/tvlock/core/TextFiles.java"),
                         str(d / "TFHarness.java")],
                        capture_output=True, text=True)
    if cp.returncode != 0:
        check(False, "javac 编译: " + cp.stderr[:200])
    else:
        r = subprocess.run([str(java), "-cp", str(d), "TFHarness"],
                           capture_output=True, text=True)
        for line in r.stdout.splitlines():
            if line.startswith("  OK") :
                print(line)
            elif line.startswith("  FAIL"):
                fails.append(line)
                print(line)
        if r.returncode != 0:
            check(False, "Java harness 退出码 " + str(r.returncode) + " " + r.stderr[:200])

print()
if fails:
    print("失败 %d 项" % len(fails))
    sys.exit(1)
print("TEXTFILES-OK 全绿 ✅")
