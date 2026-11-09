// 电视答题锁 · v2 授权码对拍工具（本机运行，不进 APK）
//
// 目的：证明 tools/gen_license_v2.py 签出来的码，能被 APK 里那份 LicenseV2 验过去。
// 这是「Python 签发 ↔ Java 验签」的互操作性测试，不需要电视。
//
// 用法（在工程根目录）：
//   TC="$HOME/Documents/QwenWorkCN/2026-11-03/mw0o23fdj0sl840d/toolchain/jdk/Contents/Home"
//   "$TC/bin/javac" -d /tmp/licv2 \
//       KioskLauncher/app/src/main/java/com/gathin/tvhome/license/LicenseV2.java \
//       tools/VerifyLicenseV2.java
//   "$TC/bin/java" -cp /tmp/licv2 VerifyLicenseV2 <机器码> <今天epochDay> <码1> [码2 ...]
//
// 退出码 0 = 全部符合预期。

import com.gathin.tvhome.license.LicenseV2;

public final class VerifyLicenseV2 {

    public static void main(String[] args) {
        if (args.length < 3) {
            System.out.println("用法: VerifyLicenseV2 <机器码> <今天epochDay> <码1> [码2 ...]");
            System.exit(2);
        }
        String machine = args[0];
        long today = Long.parseLong(args[1]);
        int bad = 0;
        for (int i = 2; i < args.length; i++) {
            String code = args[i];
            LicenseV2.Result r = LicenseV2.verify(code, machine, today);
            String shortCode = code.length() > 28 ? code.substring(0, 28) + "…" : code;
            System.out.println((r.ok ? "PASS  " : "FAIL  ") + shortCode
                    + "  →  " + r.reason + (r.ok ? "  expiry=" + r.expiryDay : ""));
            if (!r.ok) {
                bad++;
            }
        }
        System.out.println(bad == 0 ? "全部通过" : ("有 " + bad + " 条不通过"));
        System.exit(bad == 0 ? 0 : 1);
    }
}
