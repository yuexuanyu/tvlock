package com.gathin.tvhome;

import android.graphics.Bitmap;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.HashMap;
import java.util.Map;

/**
 * g37：把手机管理地址编码成二维码（依赖已落位的 zxing core-3.5.3.jar，离线可编）。
 *
 * <p>编码失败（内容过长 / 库异常 / 运行期异常）一律返回 {@code null}，调用方退化为只显示文字地址，
 * 绝不抛异常打断 UI。
 */
public final class QrBitmap {

    private QrBitmap() {
    }

    /**
     * 编码一段文本为 {@code sizePx × sizePx} 的二维码位图。
     *
     * @param text   待编码文本（通常为手机管理地址 http://...?t=...）
     * @param sizePx 期望边长（像素），实际按二维码版本自动取整
     * @return 成功返回 Bitmap，失败返回 null
     */
    public static Bitmap encode(String text, int sizePx) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        try {
            QRCodeWriter writer = new QRCodeWriter();
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            BitMatrix matrix = writer.encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
            int width = matrix.getWidth();
            int height = matrix.getHeight();
            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    pixels[y * width + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                }
            }
            Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, width, 0, 0, width, height);
            android.util.Log.i("GateDiag", "QR encode ok len=" + text.length());
            return bmp;
        } catch (WriterException e) {
            android.util.Log.w("GateDiag", "QR encode fail reason=" + e);
            return null;
        } catch (RuntimeException e) {
            android.util.Log.w("GateDiag", "QR encode runtime fail reason=" + e);
            return null;
        }
    }
}
