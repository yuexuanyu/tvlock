package com.gathin.tvhome.license;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

/**
 * MachineCode —— 取本机稳定标识并派生成机器码 "A1B2-C3D4-E5F6"。
 *
 * 取值优先级（越靠前越稳）：
 *   1) Build.SERIAL —— 小米这台老固件能拿到；但 Android 8+ 多数机型对普通 App 返回 "unknown"。
 *   2) Settings.Secure.ANDROID_ID —— 同签名同用户下稳定的 64 位值，是最实用的兜底。
 *   3) Build.FINGERPRINT —— 最后兜底（同型号可能相同，但聊胜于无）。
 * 派生本身在 LicenseCrypto.machineCode(raw)，这样纯算法可脱离 Android 编译、和 Python 对拍。
 *
 * 隐私：绝不把原始标识或机器码打到 logcat。
 */
public final class MachineCode {

    private MachineCode() {
    }

    public static String of(Context ctx) {
        return LicenseCrypto.machineCode(rawId(ctx));
    }

    private static String rawId(Context ctx) {
        String raw = null;
        try {
            raw = Build.SERIAL; // 已废弃；新系统对普通 App 返回 "unknown"，靠下面的兜底
        } catch (RuntimeException ignored) {
            // 某些 ROM 读这个字段会抛，忽略
        }
        if (blank(raw)) {
            try {
                raw = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (RuntimeException ignored) {
                // 忽略
            }
        }
        if (blank(raw)) {
            raw = Build.FINGERPRINT;
        }
        return raw;
    }

    private static boolean blank(String s) {
        return s == null || s.isEmpty() || "unknown".equalsIgnoreCase(s);
    }
}
