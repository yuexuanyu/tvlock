package com.gathin.tvhome.license;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * LicenseCrypto —— 离线激活码的全部密码学原语。纯 Java（只用 java.* / javax.crypto），
 * 不引用任何 Android 类，因此可以脱离设备单独编译、并和 tools/gen_license.py 逐字节对拍。
 *
 * ── 算法（务必与 tools/gen_license.py 保持一致）──
 *   机器码 machineCode：
 *       对原始标识 raw 取 SHA-256，取前 12 个十六进制字符（大写），每 4 位一组加 "-"：
 *       "A1B2-C3D4-E5F6"。raw 由 MachineCode.of(Context) 选（Build.SERIAL → ANDROID_ID → FINGERPRINT）。
 *   激活码 activationCode：
 *       msg = machineCode + "|" + expiryEpochDay   （machineCode 是带 "-" 的展示形式）
 *       mac = HMAC_SHA256(secret, msg)              （32 字节）
 *       取 mac 前 10 字节 → Base32(RFC4648, 无填充) → 正好 16 个字符 → 每 4 位一组：
 *       "XXXX-XXXX-XXXX-XXXX"。
 *       expiryEpochDay == 0 表示「永久」。
 *
 * ── 为什么验签要「在窗口内搜索到期日」──
 *   激活码是纯 MAC（16 位全是 HMAC 摘要），里面没有明文携带 expiryEpochDay。要在设备上区分
 *   「机器码不匹配」和「有效期已过」，必须能还原出 expiryEpochDay。做法：先试永久(0)，
 *   再在 today±SEARCH_WINDOW_DAYS 的窗口里逐个试 expiry，哪个能对上是哪一个。
 *   - 永久码：1 次 HMAC 命中（99% 的真实场景，99 元永久）。
 *   - 有期限码：命中且 expiry>=today → OK；命中但 expiry<today → EXPIRED（有效期已过）。
 *   - 全不命中 → 机器码不匹配。
 *   窗口默认 ±3650 天（±10 年），足以覆盖正常发码/使用周期；超出窗口的极老码会落到「机器码不匹配」。
 */
public final class LicenseCrypto {

    private LicenseCrypto() {
    }

    /**
     * 32 字节密钥常量。等于 ASCII "TVLock-Lic-Secret-2026-kG8!@#$%^"（共 32 字符）。
     * ⚠ 换 secret 会让所有已发出的激活码失效，勿改。改了必须同步改 tools/gen_license.py。
     */
    private static final byte[] SECRET = new byte[]{
            (byte) 0x54, (byte) 0x56, (byte) 0x4C, (byte) 0x6F, (byte) 0x63, (byte) 0x6B, (byte) 0x2D, (byte) 0x4C,
            (byte) 0x69, (byte) 0x63, (byte) 0x2D, (byte) 0x53, (byte) 0x65, (byte) 0x63, (byte) 0x72, (byte) 0x65,
            (byte) 0x74, (byte) 0x2D, (byte) 0x32, (byte) 0x30, (byte) 0x32, (byte) 0x36, (byte) 0x2D, (byte) 0x6B,
            (byte) 0x47, (byte) 0x38, (byte) 0x21, (byte) 0x40, (byte) 0x23, (byte) 0x24, (byte) 0x25, (byte) 0x5E
    };

    /** 验签时在今天是第几天的前后各搜索多少天。3650 ≈ 10 年。 */
    public static final int SEARCH_WINDOW_DAYS = 3650;

    /** 激活码有效载荷长度（字节）。10 字节 = 80 bit = 16 个 Base32 字符。 */
    private static final int CODE_MAC_BYTES = 10;
    /** 激活码字符数（不含分组横线）。 */
    private static final int CODE_CHARS = 16;
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    // ────────────────────────── 机器码 ──────────────────────────

    /** raw 标识 → 展示用机器码 "A1B2-C3D4-E5F6"（SHA-256 前 12 hex，每 4 位一组加 -）。 */
    public static String machineCode(String raw) {
        String src = (raw == null || raw.isEmpty()) ? "unknown" : raw;
        String hex = toHex(sha256(src.getBytes(StandardCharsets.UTF_8)));
        String head = hex.substring(0, 12).toUpperCase();
        return head.substring(0, 4) + "-" + head.substring(4, 8) + "-" + head.substring(8, 12);
    }

    // ────────────────────────── 激活码编解码 ──────────────────────────

    /** machineCode + expiryEpochDay → 16 位紧凑激活码（无横线）。 */
    public static String encode(String machineCode, long expiryEpochDay) {
        byte[] mac = hmacSha256(SECRET, message(machineCode, expiryEpochDay));
        byte[] head = Arrays.copyOf(mac, CODE_MAC_BYTES);
        return base32Encode(head); // 恰好 16 个字符
    }

    /** 16 位紧凑码 → "XXXX-XXXX-XXXX-XXXX"。 */
    public static String format(String compact) {
        if (compact == null || compact.length() != CODE_CHARS) {
            return compact;
        }
        StringBuilder sb = new StringBuilder(19);
        for (int i = 0; i < CODE_CHARS; i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(compact.charAt(i));
        }
        return sb.toString();
    }

    /**
     * 把用户输入规整成 16 位紧凑大写码：去掉横线/空白，转大写，校验字符集与长度。
     * 非法输入返回 null（由调用方归为「格式不对」）。
     */
    public static String normalize(String input) {
        if (input == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(CODE_CHARS);
        for (int i = 0; i < input.length(); i++) {
            char c = Character.toUpperCase(input.charAt(i));
            if (c == '-' || Character.isWhitespace(c)) {
                continue;
            }
            sb.append(c);
        }
        if (sb.length() != CODE_CHARS) {
            return null;
        }
        for (int i = 0; i < CODE_CHARS; i++) {
            if (BASE32.indexOf(sb.charAt(i)) < 0) {
                return null;
            }
        }
        return sb.toString();
    }

    // ────────────────────────── 验签 ──────────────────────────

    /** 验签结果。kind 见 {@link Kind}；untilEpochDay 在 OK/EXPIRED 时有效，其余为 -1。 */
    public static final class Verify {
        public enum Kind {OK, BAD_FORMAT, BAD_MACHINE, EXPIRED}

        public final Kind kind;
        public final long untilEpochDay;

        Verify(Kind kind, long untilEpochDay) {
            this.kind = kind;
            this.untilEpochDay = untilEpochDay;
        }

        public boolean ok() {
            return kind == Kind.OK;
        }
    }

    /**
     * 校验激活码是否是「这台机器、在 todayEpochDay 这天」可用的。
     *
     * @param machineCode    本机机器码（带 "-" 的展示形式）
     * @param rawCode        用户输入的激活码（可带横线/空格/小写）
     * @param todayEpochDay  今天是第几天（ms / 86_400_000L）
     */
    public static Verify verify(String machineCode, String rawCode, long todayEpochDay) {
        String compact = normalize(rawCode);
        if (compact == null) {
            return new Verify(Verify.Kind.BAD_FORMAT, -1);
        }
        byte[] got = base32Decode(compact);
        if (got == null || got.length != CODE_MAC_BYTES) {
            return new Verify(Verify.Kind.BAD_FORMAT, -1);
        }
        // 1) 永久码：一次 HMAC 命中，覆盖 99 元永久这个真实场景。
        if (matches(machineCode, 0L, got)) {
            return new Verify(Verify.Kind.OK, 0L);
        }
        // 2) 有期限码：在窗口内搜索到期日。先找到「属于本机」的那个 expiry，再判是否过期。
        long foundExpiry = Long.MIN_VALUE;
        for (long e = todayEpochDay - SEARCH_WINDOW_DAYS; e <= todayEpochDay + SEARCH_WINDOW_DAYS; e++) {
            if (e == 0L) {
                continue; // 永久分支已处理
            }
            if (matches(machineCode, e, got)) {
                foundExpiry = e;
                break;
            }
        }
        if (foundExpiry != Long.MIN_VALUE) {
            return foundExpiry >= todayEpochDay
                    ? new Verify(Verify.Kind.OK, foundExpiry)
                    : new Verify(Verify.Kind.EXPIRED, foundExpiry);
        }
        return new Verify(Verify.Kind.BAD_MACHINE, -1);
    }

    /** 计算 HMAC 前 10 字节是否与给到的摘要一致（定长比较，避免提前返回）。 */
    private static boolean matches(String machineCode, long expiryEpochDay, byte[] got) {
        if (got.length != CODE_MAC_BYTES) {
            return false;
        }
        byte[] mac = hmacSha256(SECRET, message(machineCode, expiryEpochDay));
        int diff = 0;
        for (int i = 0; i < CODE_MAC_BYTES; i++) {
            diff |= (mac[i] ^ got[i]);
        }
        return diff == 0;
    }

    private static byte[] message(String machineCode, long expiryEpochDay) {
        return (machineCode + "|" + expiryEpochDay).getBytes(StandardCharsets.UTF_8);
    }

    // ────────────────────────── Base32 (RFC4648, 无填充) ──────────────────────────

    public static String base32Encode(byte[] data) {
        if (data == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                sb.append(BASE32.charAt((buffer >> bitsLeft) & 0x1F));
            }
        }
        if (bitsLeft > 0) {
            sb.append(BASE32.charAt((buffer << (5 - bitsLeft)) & 0x1F));
        }
        return sb.toString();
    }

    /** Base32 解码；遇到非法字符返回 null。 */
    public static byte[] base32Decode(String s) {
        if (s == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length() * 5 / 8);
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = BASE32.indexOf(Character.toUpperCase(s.charAt(i)));
            if (v < 0) {
                return null;
            }
            buffer = (buffer << 5) | v;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out.write((buffer >> bitsLeft) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    // ────────────────────────── 摘要原语 ──────────────────────────

    private static byte[] hmacSha256(byte[] key, byte[] msg) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(msg);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
