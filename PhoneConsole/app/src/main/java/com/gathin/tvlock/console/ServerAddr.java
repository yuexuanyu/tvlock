package com.gathin.tvlock.console;

import android.util.Base64;
import java.nio.charset.StandardCharsets;

/**
 * 服务端地址（加密固定）。
 *
 * <p>为什么不写成明文常量：这个 APK 会装到客户家里，明文地址用 strings 一眼可见，
 * 想绕开订阅、或者把设备指到自己搭的服务器的人可以直接改。改成密文分段拼装后，
 * 必须真正反编译并跟出还原逻辑才能拿到地址，成本高得多。
 *
 * <p>诚实说明：这是「防随手篡改」，不是密码学意义上的保密——密钥必须随包下发，
 * 会逆向的人最终一定能还原。真正的防线在服务端（订阅校验、设备鉴权、OTA 签名）。
 * 这里能保证的是：拿不到明文；界面里改不了（{@code ALLOW_OVERRIDE} 为 false 时
 * 所有自定义服务器入口都被忽略或拒绝）。
 */
public final class ServerAddr {

    /** 是否允许在设置里改成别的服务器。交付版固定 false：地址不可改。 */
    public static final boolean ALLOW_OVERRIDE = false;

    /** 还原用密钥（int 形式，避免负数符号扩展带来的歧义）。 */
    private static final int[] K = {94, 155, 216, 21, 82, 143, 204, 9, 70, 131, 192, 253, 58, 119, 180, 241};

    /** 密文按段切开存放：整串 Base64 会整段出现在 strings 输出里，切开后不会。 */
    private static final String[] C = {"NtaSWh2", "I2RUbsGcw66", "A7N710IK7vUxeEmlMf1sl1tP4O5+h+Pby4fyo="};

    private static String cached;

    private ServerAddr() {
    }

    /** 返回服务端根地址，末尾不带斜杠。 */
    public static String get() {
        String s = cached;
        if (s != null) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        for (String p : C) {
            sb.append(p);
        }
        byte[] b = Base64.decode(sb.toString(), Base64.NO_WRAP);
        for (int i = 0; i < b.length; i++) {
            b[i] ^= (byte) (K[i % K.length] + i * 7);
        }
        s = new String(b, StandardCharsets.UTF_8);
        cached = s;
        return s;
    }
}
