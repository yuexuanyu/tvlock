package com.gathin.tvlock.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;

/**
 * 纯文本读取工具（P4 UI 分层的第一步：把 Activity 里易错的字节样板抽成可测纯函数）。
 *
 * <p>零 Android SDK 依赖、零业务语义：只读字节、按 UTF-8 解码、失败返回调用方给的
 * fallback 文案。Dialog 的展示、按钮、文案全部留在调用方（Activity），本类只负责
 * "把这段字节安全地变成字符串"这一件事。
 *
 * <p>抽出收益：showPrivacy（读 assets）与 showCamDiagLog（读日志尾部）此前各写一遍
 * "开流 → 循环 read → ByteArrayOutputStream → close → 异常兜底"，是典型的补丁复制。
 * 现在这份逻辑只有一处真相源，并可用纯 JDK 测试覆盖边界。
 */
public final class TextFiles {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private TextFiles() {
    }

    /**
     * 读整个输入流为 UTF-8 字符串，读完关闭。任何异常返回 {@code fallback}。
     *
     * @param in       输入流；null 直接返回 fallback
     * @param fallback 读取失败时的兜底文案
     */
    public static String readAll(InputStream in, String fallback) {
        if (in == null) {
            return fallback;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), UTF8);
        } catch (Throwable t) {
            return fallback;
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * 读文件尾部最多 {@code maxBytes} 字节为 UTF-8 字符串（日志排障常用）。
     * 文件不存在返回 {@code missingMsg}；其他异常返回 "读取失败：" + 异常。
     *
     * @param file      目标文件
     * @param maxBytes  最多读多少字节（0 表示整文件）
     * @param missingMsg 文件不存在时的提示
     */
    public static String readTail(File file, long maxBytes, String missingMsg) {
        if (file == null || !file.exists()) {
            return missingMsg;
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(file, "r");
            long len = raf.length();
            long from = maxBytes > 0 ? Math.max(0, len - maxBytes) : 0;
            raf.seek(from);
            byte[] buf = new byte[(int) (len - from)];
            raf.readFully(buf);
            return new String(buf, UTF8);
        } catch (Throwable t) {
            return "读取失败：" + t;
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        }
    }
}
