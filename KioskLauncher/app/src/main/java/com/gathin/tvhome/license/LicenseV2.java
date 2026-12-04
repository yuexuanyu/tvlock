package com.gathin.tvhome.license;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * LicenseV2 —— 2.0.0 起的非对称授权码验证器（ECDSA P-256 / SHA-256）。
 *
 * <p><b>为什么加这一层</b>：1.x 的 16 位激活码是 HMAC-SHA256 截断，验证用的对称密钥
 * 必须编译进 APK（{@code LicenseCrypto.SECRET}）——反编译拿到它就能无限发码，这是
 * 上线前安全审计判 NO-GO 的主要原因之一。
 *
 * <p>本类里<b>只有公钥</b>：只能验签，不能签发。私钥只存在于发码方本机的
 * {@code tools/keys/lic_v2_priv.json}，而 {@code tools/} 已被 {@code scripts/package.sh}
 * 排除在交付包之外。反编译 APK 最多拿到一个公钥，伪造一个能过验签的码在计算上不可行。
 *
 * <h3>码格式</h3>
 * <pre>
 *   TV2.&lt;base64url(payload)&gt;.&lt;base64url(DER 签名)&gt;
 *   payload = "&lt;机器码&gt;|&lt;到期日&gt;"     例：A1B2-C3D4-E5F6|0
 *   到期日  = 0 表示永久；否则是 Unix epoch day（自 1970-01-01 的天数）
 * </pre>
 * base64url 不带 {@code =} 填充。签名是 ECDSA-SHA256 的 DER 编码
 * （{@code Signature("SHA256withECDSA")} 直接接受）。
 *
 * <p><b>为什么不是 Ed25519</b>：产品规划里写的是 Ed25519，但本机 minSdk 是 26，
 * Android 直到 API 33 才在平台里提供 Ed25519（Conscrypt），26~32 的电视上没有。
 * ECDSA P-256 从 API 11 起就有，签名 64~72 字节（比 RSA-2048 的 256 字节短得多），
 * 安全强度相当，是这个 minSdk 下唯一合适的选择。
 *
 * <p><b>本类不引用任何 Android 类</b>（只用 java.*），因此可以脱离设备单独编译，
 * 并和 {@code tools/gen_license_v2.py} 逐字节对拍——这正是 {@code tools/VerifyLicenseV2.java}
 * 做的事。
 */
public final class LicenseV2 {

    private LicenseV2() {
    }

    /** 码前缀。带它才走本类；不带则回落到 1.x 的 16 位老码（兼容存量）。 */
    public static final String PREFIX = "TV2.";

    /**
     * 签发公钥（X.509 SubjectPublicKeyInfo，base64）。
     * 对应私钥：tools/keys/lic_v2_priv.json —— 绝不能进 APK。
     * 换密钥必须同时跑 {@code python3 tools/gen_license_v2.py --init --force} 并替换本常量。
     */
    private static final String PUB_KEY_B64 =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEWOFDZ7omW4SHbSZFOl0ywM0S5+ZrbrrUkDBFa16EQY90O1vR2YZBSnNp/l809Sb2ixMszV8eomCgLLvLjPIfnQ==";

    /** 失败原因分类，与 {@link LicenseCrypto.Verify.Kind} 一一对应，方便上层统一处理。 */
    public enum Kind {OK, BAD_FORMAT, BAD_MACHINE, EXPIRED}

    /** 验证结果。{@code ok=false} 时 {@code reason} 是可以直接显示给用户的中文原因。 */
    public static final class Result {
        public final boolean ok;
        public final Kind kind;
        public final String reason;
        /** 到期 epoch day；0 = 永久。仅 OK / EXPIRED 时有意义。 */
        public final long expiryDay;

        Result(boolean ok, Kind kind, String reason, long expiryDay) {
            this.ok = ok;
            this.kind = kind;
            this.reason = reason;
            this.expiryDay = expiryDay;
        }

        static Result fail(Kind kind, String reason) {
            return new Result(false, kind, reason, 0);
        }
    }

    /** 这串是不是 v2 码（只做格式判断，不验签）。 */
    public static boolean looksV2(String code) {
        return code != null && code.trim().startsWith(PREFIX);
    }

    /**
     * 验签 + 校验机器码 + 校验有效期。
     *
     * @param code        用户输入的整串码（允许前后空白、允许中间夹空格/换行，都会被去掉）
     * @param machineCode 本机机器码，必须与签发时一致
     * @param todayEpochDay 今天（可信时间）是 epoch day 几
     */
    public static Result verify(String code, String machineCode, long todayEpochDay) {
        if (code == null) {
            return Result.fail(Kind.BAD_FORMAT, "激活码为空");
        }
        // 从手机上复制粘贴过来常带空格/换行，直接吃掉，不要因此判失败
        String s = code.replaceAll("[\\s\\u00A0]", "");
        if (!s.startsWith(PREFIX)) {
            return Result.fail(Kind.BAD_FORMAT, "不是 v2 激活码（应以 TV2. 开头）");
        }
        String[] parts = s.split("\\.");
        if (parts.length != 3) {
            return Result.fail(Kind.BAD_FORMAT, "激活码格式不对（应为 TV2.内容.签名）");
        }
        byte[] payload;
        byte[] sig;
        try {
            payload = Base64.getUrlDecoder().decode(parts[1]);
            sig = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException bad) {
            return Result.fail(Kind.BAD_FORMAT, "激活码里有非法字符");
        }
        if (payload.length == 0 || sig.length == 0) {
            return Result.fail(Kind.BAD_FORMAT, "激活码内容为空");
        }

        // ① 先验签：签不过就什么都别信，连 payload 里的机器码都不看
        try {
            PublicKey key = publicKey();
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(key);
            v.update(payload);
            if (!v.verify(sig)) {
                return Result.fail(Kind.BAD_FORMAT, "激活码无效（签名校验失败）");
            }
        } catch (Exception e) {
            return Result.fail(Kind.BAD_FORMAT, "激活码校验出错：" + e.getClass().getSimpleName());
        }

        // ② 再看 payload：机器码 + 到期日
        String text = new String(payload, StandardCharsets.US_ASCII);
        int bar = text.lastIndexOf('|');
        if (bar <= 0 || bar == text.length() - 1) {
            return Result.fail(Kind.BAD_FORMAT, "激活码内容不完整");
        }
        String machine = text.substring(0, bar).trim().toUpperCase();
        long expiry;
        try {
            expiry = Long.parseLong(text.substring(bar + 1).trim());
        } catch (NumberFormatException bad) {
            return Result.fail(Kind.BAD_FORMAT, "激活码内容不完整");
        }
        String mine = machineCode == null ? "" : machineCode.trim().toUpperCase();
        if (!machine.equals(mine)) {
            // 不把正确机器码回显出去：码是从别处抄来的也不该顺手泄露别人的机器码
            return Result.fail(Kind.BAD_MACHINE, "这串码不是这台电视的（机器码不匹配）");
        }
        if (expiry != 0 && todayEpochDay > expiry) {
            return Result.fail(Kind.EXPIRED, "激活码已过期");
        }
        return new Result(true, Kind.OK, "激活成功", expiry);
    }

    private static PublicKey publicKey() throws Exception {
        byte[] der = Base64.getDecoder().decode(PUB_KEY_B64);
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
    }

    /** 给 tools/VerifyLicenseV2.java 对拍用：不验机器码，只验签名本身。 */
    public static boolean verifySignatureOnly(String payloadText, byte[] sig) {
        try {
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(publicKey());
            v.update(payloadText.getBytes(StandardCharsets.US_ASCII));
            return v.verify(sig);
        } catch (Exception e) {
            return false;
        }
    }
}
