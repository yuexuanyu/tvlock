package com.gathin.tvlock.guard;

import android.graphics.Bitmap;
import android.util.Log;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

/**
 * 手写 OCR（3.9.11 书写题）。用 ML Kit bundled 中文识别器，模型内嵌 APK、离线可用。
 *
 * <p>中文默写走 {@link ChineseTextRecognizerOptions}（同时认汉字和拉丁字母）；
 * 英文拼写不需要 OCR（孩子直接打字），走 EditText。bundled 版模型内嵌 APK，不依赖 GMS。
 *
 * <p>关键：识别是异步回调，且 ML Kit 需要在有 Looper 的线程调用 —— Activity 主线程调用即可。
 */
public final class HandwritingOcr {

    private static final String TAG = "HandwritingOcr";

    public interface Callback {
        void onResult(String text);
    }

    /**
     * 识别手写位图里的文字，取所有识别块拼接后交回调（主线程）。
     */
    public static void recognize(Bitmap bmp, Callback cb) {
        if (bmp == null) {
            cb.onResult("");
            return;
        }
        try {
            InputImage image = InputImage.fromBitmap(bmp, 0);
            TextRecognizer recognizer = TextRecognition.getClient(
                    new ChineseTextRecognizerOptions.Builder().build());
            recognizer.process(image)
                    .addOnSuccessListener(visionText -> {
                        StringBuilder sb = new StringBuilder();
                        for (Text.TextBlock block : visionText.getTextBlocks()) {
                            String t = block.getText();
                            if (t != null) {
                                sb.append(t);
                            }
                        }
                        cb.onResult(sb.toString());
                    })
                    .addOnFailureListener(e -> {
                        Log.w(TAG, "ocr failed: " + e.getMessage());
                        cb.onResult("");
                    })
                    .addOnCompleteListener(task -> {
                        try {
                            recognizer.close();
                        } catch (Throwable ignored) {
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "ocr init failed: " + t.getMessage());
            cb.onResult("");
        }
    }
}
