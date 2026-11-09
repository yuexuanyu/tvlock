package com.gathin.tvhome;

import android.content.Context;
import android.provider.Settings;

import java.nio.charset.Charset;
import java.security.MessageDigest;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * g47：离线短时授权码。
 *
 * <p>用户要求：「用户提供 8 位机器码，我给 4 位授权码，1 小时有效，不走网络按算法验证」。
 * 所以这里不用服务端、不用证书，纯本地算：
 * <ul>
 *   <li>机器码 = 设备指纹（ANDROID_ID + 包名 + 盐）→ SHA-256 → 8 位数字</li>
 *   <li>授权码 = HMAC-SHA256(密钥, 机器码 + 当前小时) → 4 位数字</li>
 *   <li>校验只认「当前小时」，跨小时自动失效（这就是「1 小时有效」）</li>
 * </ul>
 *
 * <p><b>关于防破解（如实说明）</b>：算法在 APK 里，理论上反编译就能复现——这是离线算法的
 * 固有上限，没有任何纯客户端方案能绝对防住。这里做的是抬高门槛：
 * ① 密钥拆成三段整数、运行时拼装，不出现在字符串常量里（`strings` 抓不到）；
 * ② 机器码/授权码都过 SHA-256 / HMAC，不是简单加减，改一处不能线性推另一处；
 * ③ release 构建已开 R8（`minifyEnabled true`），类名/方法名被混淆；
 * ④ 想进一步加固，可加签名校验（重打包即失效）或把算法挪进 native 库。
 */
final class OtpLicense {

    private OtpLicense() {
    }

    /**
     * 密钥拆成 3 段，运行时拼成 12 字节。写成整数而不是字符串，是为了让
     * `strings classes.dex` 抓不到可读密钥（反编译仍能看到数字，但要多走一步）。
     */
    private static final int[] KEY_PARTS = {0x5A3C91E7, 0x1D7B2F84, 0x6C9A03B5};
    private static final String SALT = "tvlock.gate.otp.v1";

    private static byte[] key() {
        byte[] k = new byte[12];
        for (int i = 0; i < 3; i++) {
            k[i * 4] = (byte) (KEY_PARTS[i] >>> 24);
            k[i * 4 + 1] = (byte) (KEY_PARTS[i] >>> 16);
            k[i * 4 + 2] = (byte) (KEY_PARTS[i] >>> 8);
            k[i * 4 + 3] = (byte) KEY_PARTS[i];
        }
        return k;
    }

    /** 8 位机器码：设备指纹 → SHA-256 → 取 8 位十进制。 */
    static String machineCode(Context ctx) {
        String id;
        try {
            id = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (RuntimeException e) {
            id = "";
        }
        String raw = (id == null ? "" : id) + "|" + ctx.getPackageName() + "|" + SALT;
        byte[] h = sha256(raw.getBytes(Charset.forName("UTF-8")));
        long v = 0L;
        for (int i = 0; i < 6; i++) {
            v = (v << 8) | (h[i] & 0xFF);
        }
        return String.format(java.util.Locale.US, "%08d", Math.abs(v % 100_000_000L));
    }

    /** 当前小时桶（epoch 小时）——授权码的时效单位。 */
    static long hourBucket() {
        // g2.0：用可信时间。否则把电视时间拨到有码的那个小时就能复用旧码。
        return TrustedClock.now() / 3_600_000L;
    }

    /** 4 位授权码：HMAC(密钥, 机器码|小时) 取 4 位。 */
    static String code(String machine, long bucket) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key(), "HmacSHA256"));
            byte[] out = mac.doFinal((machine + "|" + bucket).getBytes(Charset.forName("UTF-8")));
            int v = ((out[0] & 0xFF) << 8) | (out[1] & 0xFF);
            return String.format(java.util.Locale.US, "%04d", v % 10_000);
        } catch (Exception e) {
            return "";
        }
    }

    /** 本机本小时应输入的授权码（生成器显示用）。 */
    static String currentCode(Context ctx) {
        return code(machineCode(ctx), hourBucket());
    }

    /** 校验：只认当前小时，跨小时即失效。 */
    static boolean verify(Context ctx, String input) {
        if (input == null) {
            return false;
        }
        String s = input.trim();
        return s.length() == 4 && currentCode(ctx).equals(s);
    }

    /** 本小时还剩多少分钟（向上取整，最少 1）。 */
    static int minutesLeft() {
        long ms = System.currentTimeMillis() % 3_600_000L;
        return (int) Math.max(1L, (3_600_000L - ms + 59_999L) / 60_000L);
    }

    private static byte[] sha256(byte[] in) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(in);
        } catch (Exception e) {
            return new byte[32];
        }
    }
}
