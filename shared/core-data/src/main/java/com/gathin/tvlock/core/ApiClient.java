package com.gathin.tvlock.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/**
 * 轻量 HTTP transport（P2 公共数据层）。
 *
 * <p>只负责「发请求、读响应、关连接」这件事，不含任何业务语义：
 * <ul>
 *   <li>不解析 JSON（交给调用方的 JSONObject）；</li>
 *   <li>不做 401 / 验签 / 重试（认证与签名体系留在各自的 Sync 类，避免触碰门禁锁定的行为）；</li>
 *   <li>不碰 SharedPreferences（schema 由调用方决定）；</li>
 *   <li>零 Android SDK 依赖，纯 JDK，可在手机端 / 电视端 / 运维助手共用。</li>
 * </ul>
 *
 * <p>抽出这一层的收益：四套 HttpURLConnection 样板（ConfigSync / RemoteSync / QuizSync /
 * ConsentSync + 电视端 QuestionSync / RemoteAgent）的「超时设置 / 错误流回退 / UTF-8 读流 /
 * finally disconnect」以后只有一份真相源。本轮先让 ConsentSync 接入作为验证，
 * 其余 Sync 保持原样（它们有 401、验签、gzip 等专属逻辑，逐点迁移风险更高，留待后续）。
 */
public final class ApiClient {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private ApiClient() {
    }

    /** 读取流到 UTF-8 字符串，读完关闭。 */
    public static String readAll(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), UTF8);
    }

    /** GET（无认证头）。 */
    public static String get(String url, int timeoutMs) throws Exception {
        return get(url, null, null, timeoutMs);
    }

    /**
     * GET（可选认证头）。
     *
     * @param headerName 认证头名（如 X-Account-Token）；为 null/空则不设置
     * @param token      认证头值；为 null/空则不设置
     */
    public static String get(String url, String headerName, String token, int timeoutMs)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            if (headerName != null && !headerName.isEmpty() && token != null && !token.isEmpty()) {
                c.setRequestProperty(headerName, token);
            }
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            return readAll(in);
        } finally {
            c.disconnect();
        }
    }

    /**
     * POST JSON。
     *
     * @param headerName 认证头名（如 X-Account-Token）；为 null/空则不设置
     * @param token      认证头值；为 null/空则不设置
     */
    public static String postJson(String url, String json, String headerName, String token,
                                  int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (headerName != null && !headerName.isEmpty() && token != null && !token.isEmpty()) {
                c.setRequestProperty(headerName, token);
            }
            OutputStream os = c.getOutputStream();
            try {
                os.write(json.getBytes(UTF8));
            } finally {
                os.close();
            }
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            return readAll(in);
        } finally {
            c.disconnect();
        }
    }
}
