package com.gathin.tvlock.guard;

import android.graphics.Bitmap;
import android.util.Log;

import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer;
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions;
import com.google.mlkit.vision.digitalink.recognition.Ink;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

/**
 * 手写识别（3.9.15 书写题升级 Digital Ink）。
 *
 * <p>两级策略：
 * <ol>
 *   <li><b>主路径 —— Digital Ink 联机笔迹识别</b>：直接吃 {@link Ink}（手指落笔时序 + 点坐标），
 *       Gboard 同源，对触屏手写汉字远比"先截图再 OCR"准。模型 zh-Hani-CN 约 20MB，
 *       首次由 {@link RemoteModelManager} 联网下载（设备有 GMS 即可）；下载后完全离线。</li>
 *   <li><b>降级 —— bundled 印刷体 OCR</b>：模型内嵌 APK，零联网。模型下载失败（无 GMS /
 *       大陆网络不可达）或 Digital Ink 没认出时，退回识别画板 Bitmap。
 *       识别率低但保底可用。</li>
 * </ol>
 *
 * <p>中文默写走本类；英文拼写不需要识别（孩子直接打字走 EditText）。
 * 所有 ML Kit 调用都在主线程（有 Looper）；异步回调统一回主线程。
 */
public final class HandwritingOcr {

    private static final String TAG = "HandwritingOcr";
    private static final String LANG_TAG = "zh-Hani-CN";   // 中文简体官方 tag；备用 zh-Hani

    /** 识别回调。onStatus 用于把"下载模型"等进度回给 UI（默认空实现，老调用方不用改）。 */
    public interface Callback {
        void onResult(String text);
        default void onStatus(String status) { }
    }

    private static DigitalInkRecognitionModel model;
    private static DigitalInkRecognizer recognizer;

    /** 主入口：优先 Digital Ink 笔迹识别，任何环节失败都降级 bundled OCR。 */
    public static void recognizeInk(Ink ink, Bitmap bmp, Callback cb) {
        final DigitalInkRecognitionModel m = getModel();
        if (ink == null || m == null) {
            recognize(bmp, cb);
            return;
        }
        try {
            RemoteModelManager mm = RemoteModelManager.getInstance();
            mm.isModelDownloaded(m)
                    .addOnSuccessListener(downloaded -> {
                        if (Boolean.TRUE.equals(downloaded)) {
                            Log.i(TAG, "DI model already downloaded -> Digital Ink recognize");
                            doInkRecognize(ink, bmp, cb);
                        } else {
                            Log.i(TAG, "DI model not downloaded -> downloading zh-Hani-CN (~20MB)");
                            cb.onStatus("首次使用：正在下载手写识别模型（约20MB）…");
                            DownloadConditions cond = new DownloadConditions.Builder().build();
                            mm.download(m, cond)
                                    .addOnSuccessListener(v -> {
                                        Log.i(TAG, "DI model download OK -> Digital Ink recognize");
                                        doInkRecognize(ink, bmp, cb);
                                    })
                                    .addOnFailureListener(e -> {
                                        Log.w(TAG, "model download failed, fallback bundled OCR: " + e.getMessage());
                                        cb.onStatus("模型下载失败，改用离线识别…");
                                        recognize(bmp, cb);
                                    });
                        }
                    })
                    .addOnFailureListener(e -> {
                        Log.w(TAG, "isModelDownloaded failed: " + e.getMessage());
                        recognize(bmp, cb);
                    });
        } catch (Throwable t) {
            Log.w(TAG, "digital ink init failed, fallback: " + t.getMessage());
            recognize(bmp, cb);
        }
    }

    private static void doInkRecognize(Ink ink, Bitmap bmp, Callback cb) {
        try {
            if (recognizer == null) {
                recognizer = DigitalInkRecognition.getClient(
                        DigitalInkRecognizerOptions.builder(getModel()).build());
            }
            recognizer.recognize(ink)
                    .addOnSuccessListener(result -> {
                        String text = "";
                        if (result != null && result.getCandidates() != null
                                && !result.getCandidates().isEmpty()) {
                            text = result.getCandidates().get(0).getText();
                        }
                        Log.i(TAG, "DI recognize result chars=" + (text == null ? 0 : text.trim().length()));
                        if (text == null || text.trim().isEmpty()) {
                            // Digital Ink 没认出，再试 bundled OCR
                            recognize(bmp, cb);
                        } else {
                            cb.onResult(text);
                        }
                    })
                    .addOnFailureListener(e -> {
                        Log.w(TAG, "ink recognize failed, fallback bundled OCR: " + e.getMessage());
                        recognize(bmp, cb);
                    });
        } catch (Throwable t) {
            Log.w(TAG, "ink recognize init failed, fallback: " + t.getMessage());
            recognize(bmp, cb);
        }
    }

    private static DigitalInkRecognitionModel getModel() {
        if (model == null) {
            try {
                DigitalInkRecognitionModelIdentifier id =
                        DigitalInkRecognitionModelIdentifier.fromLanguageTag(LANG_TAG);
                if (id == null) {
                    id = DigitalInkRecognitionModelIdentifier.fromLanguageTag("zh-Hani");
                }
                if (id == null) return null;
                model = DigitalInkRecognitionModel.builder(id).build();
            } catch (Throwable t) {
                Log.w(TAG, "build digital ink model failed: " + t.getMessage());
                return null;
            }
        }
        return model;
    }

    /** 降级路径：bundled 中文印刷体 OCR，模型内嵌 APK，离线可用。 */
    public static void recognize(Bitmap bmp, Callback cb) {
        if (bmp == null) {
            cb.onResult("");
            return;
        }
        try {
            InputImage image = InputImage.fromBitmap(bmp, 0);
            TextRecognizer textRecognizer = TextRecognition.getClient(
                    new ChineseTextRecognizerOptions.Builder().build());
            textRecognizer.process(image)
                    .addOnSuccessListener(visionText -> {
                        StringBuilder sb = new StringBuilder();
                        for (Text.TextBlock block : visionText.getTextBlocks()) {
                            String t = block.getText();
                            if (t != null) sb.append(t);
                        }
                        cb.onResult(sb.toString());
                    })
                    .addOnFailureListener(e -> {
                        Log.w(TAG, "ocr failed: " + e.getMessage());
                        cb.onResult("");
                    })
                    .addOnCompleteListener(task -> {
                        try {
                            textRecognizer.close();
                        } catch (Throwable ignored) {
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "ocr init failed: " + t.getMessage());
            cb.onResult("");
        }
    }
}
