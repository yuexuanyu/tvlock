package com.gathin.tvhome.sync;

import java.nio.charset.Charset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * SignedJson —— 远程题库的规范化序列化 + HMAC-SHA256 验签。
 *
 * <p>刻意<b>不依赖 Android、不依赖 org.json</b>：只吃 {@code java.*} 的 native 结构
 * （{@code Map} / {@code List} / {@code String} / {@code Long} / {@code Boolean} / {@code null}）。
 * 这样同一份实现既能在 APK 里跑，也能在桌面 JVM 上被单元/端到端测试直接调用，
 * 保证「Java 算出的规范化字节」与 {@code tools/quiz_server.py} 逐字节一致 —— 而不是各写一份再声称相同。
 *
 * <h2>canonical 约定（必须与 tools/quiz_server.py 严格一致，改这里必须同步改那边）</h2>
 * 对 {@code questions} 数组先转成 native 结构，再按下列规则序列化成 UTF-8 字节：
 * <ul>
 *   <li>对象：{@code {"键":值,"键":值}}，<b>键按自然序升序</b>（Java {@link TreeMap} 的
 *       {@code String} 序 = UTF-16 code unit 序；题库键名为 ASCII，与 Python {@code sorted()} 的
 *       code point 序一致）；键与值之间一个冒号，元素间一个逗号，<b>无任何多余空白</b>。</li>
 *   <li>数组：{@code [值,值]}，保持原顺序。</li>
 *   <li>字符串：{@code "..."}，转义见 {@link #appendString}：{@code " \ } 与 \b \f \n \r \t，
 *       其余 {@code < 0x20} 的控制字符写成 {@code \\u00xx}（小写、定长 4 位），
 *       非 ASCII（中文等）<b>原样输出</b>，不转 {@code \\u}。</li>
 *   <li>数字：<b>只允许整数</b>，输出十进制、无小数点、无指数；出现非整数直接抛
 *       {@link IllegalArgumentException}（题库字段 answer/order 均为整数，非整数视为非法题库）。</li>
 *   <li>布尔：{@code true}/{@code false}；null：{@code null}。</li>
 * </ul>
 * {@code sig = hex_lower( HMAC_SHA256( secret, canonicalBytes ) )}。
 *
 * <p><b>换 {@link #SECRET} 会让所有已发布题库失效</b>：服务端与电视必须用同一个 secret，
 * 改它等于要求所有在线题库重新签名。
 */
public final class SignedJson {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /**
     * 32 字节共享密钥（十六进制，64 个 hex 字符）。
     *
     * <p><b>换 secret 会让所有已发布题库失效</b> —— 已下发的 {@code questions-remote.json}
     * 会因验签不通过被丢弃，电视退回内置题库，直到服务端用新 secret 重新签名。请勿随意改。
     */
    // 开源说明：密钥不再硬编码。构建时由 gradle 注入（-PotaSecret 或
    // 环境变量 TVLOCK_OTA_SECRET），仓库里是占位符。
    public static final String SECRET_HEX = com.gathin.tvhome.BuildConfig.OTA_SECRET_HEX;

    /** {@link #SECRET_HEX} 的二进制形式。 */
    public static final byte[] SECRET = hexToBytes(SECRET_HEX);

    private SignedJson() {
    }

    /** 把 native 结构序列化成 canonical UTF-8 字节。 */
    public static byte[] canonicalBytes(Object nativeTree) {
        StringBuilder sb = new StringBuilder(256);
        append(sb, nativeTree);
        return sb.toString().getBytes(UTF8);
    }

    /** canonical UTF-8 字节的十六进制 SHA-256（调试/对比中间值用）。 */
    public static String canonicalSha256Hex(Object nativeTree) {
        return sha256Hex(canonicalBytes(nativeTree));
    }

    /** HMAC-SHA256，返回小写 hex。 */
    public static String hmacHex(byte[] secret, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] out = mac.doFinal(data);
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 不可用", e);
        }
    }

    /** 用 secret 对 canonical 字节验签（常数时间比较，忽略大小写与首尾空白）。 */
    public static boolean verify(byte[] secret, byte[] canonical, String sigHex) {
        if (sigHex == null) {
            return false;
        }
        String expected = hmacHex(secret, canonical);
        String actual = sigHex.trim().toLowerCase(java.util.Locale.ROOT);
        if (expected.length() != actual.length()) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < expected.length(); i++) {
            diff |= expected.charAt(i) ^ actual.charAt(i);
        }
        return diff == 0;
    }

    // ------------------------------------------------------------------ 序列化

    private static void append(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
            return;
        }
        if (v instanceof String) {
            appendString(sb, (String) v);
            return;
        }
        if (v instanceof Boolean) {
            sb.append(((Boolean) v) ? "true" : "false");
            return;
        }
        if (v instanceof Character) {
            appendString(sb, v.toString());
            return;
        }
        if (v instanceof Number) {
            sb.append(integralLong((Number) v));
            return;
        }
        if (v instanceof Map) {
            // 用 TreeMap 再排一次，保证即使调用方传了 HashMap 也是确定顺序。
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                sorted.put(String.valueOf(e.getKey()), e.getValue());
            }
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : sorted.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendString(sb, e.getKey());
                sb.append(':');
                append(sb, e.getValue());
            }
            sb.append('}');
            return;
        }
        if (v instanceof List) {
            sb.append('[');
            boolean first = true;
            for (Object o : (List<?>) v) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                append(sb, o);
            }
            sb.append(']');
            return;
        }
        // 其它类型（不应出现）：退化为字符串，绝不因一个奇怪字段抛异常让整份题库作废。
        appendString(sb, String.valueOf(v));
    }

    /** canonical 只接受整数：非整数即视为非法题库（避免浮点表示差异导致两端字节不一致）。 */
    private static long integralLong(Number n) {
        if (n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte) {
            return n.longValue();
        }
        double d = n.doubleValue();
        if (!Double.isFinite(d) || d != Math.rint(d) || d < (double) Long.MIN_VALUE
                || d > (double) Long.MAX_VALUE) {
            throw new IllegalArgumentException("canonical 只支持整数，收到 " + n);
        }
        return (long) d;
    }

    private static void appendString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        String h = Integer.toHexString(c);
                        sb.append("\\u");
                        for (int p = h.length(); p < 4; p++) {
                            sb.append('0');
                        }
                        sb.append(h);
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------------------------ 工具

    public static byte[] hexToBytes(String hex) {
        if (hex == null) {
            throw new IllegalArgumentException("hex 为空");
        }
        String h = hex.trim();
        if ((h.length() & 1) != 0) {
            throw new IllegalArgumentException("hex 长度必须为偶数");
        }
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(h.charAt(i * 2), 16);
            int lo = Character.digit(h.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("非法 hex 字符，位置 " + (i * 2));
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static String sha256Hex(byte[] data) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest(data);
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
