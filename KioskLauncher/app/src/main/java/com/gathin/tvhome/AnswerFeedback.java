package com.gathin.tvhome;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/**
 * 2.1.3：答题的听觉反馈 —— 「答对了」「答错了」要**说出来**，不只是屏幕上一行小字。
 *
 * <p>为什么 TTS 之外还要一层提示音：小米电视固件不一定装了中文语音引擎/语音数据，
 * {@code setLanguage(Locale.CHINESE)} 可能返回 LANG_MISSING_DATA。只用 TTS 的话，
 * 这类机器上「提示音」会彻底没有声音，用户反馈的「反馈不明显」原样复现。
 * 所以：
 * <ol>
 *   <li>系统 {@link ToneGenerator} 提示音**一定**会响（不依赖任何外部资源）；</li>
 *   <li>中文 TTS 可用时再把「答对了 / 答错了」念出来；</li>
 *   <li>屏幕上的大字反馈是第三层，静音/听力障碍时也不至于没反应。</li>
 * </ol>
 *
 * <p>TTS 初始化是异步的，回调可能早于构造函数返回——所有引用都走字段并判空，
 * 最坏情况降级成「只有提示音」，绝不抛异常打断答题。
 */
public final class AnswerFeedback {

    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private ToneGenerator toneGen;
    private volatile boolean released;

    public AnswerFeedback(Context ctx) {
        try {
            tts = new TextToSpeech(ctx.getApplicationContext(), status -> {
                if (status != TextToSpeech.SUCCESS || tts == null) {
                    return;
                }
                try {
                    int r = tts.setLanguage(Locale.CHINESE);
                    ttsReady = r != TextToSpeech.LANG_MISSING_DATA
                            && r != TextToSpeech.LANG_NOT_SUPPORTED;
                    android.util.Log.i("GateDiag", "QUIZ tts chinese=" + ttsReady);
                } catch (Throwable ignored) {
                    // 某些固件连 setLanguage 都会抛；降级成只有提示音
                }
            });
        } catch (Throwable ignored) {
            // 完全没有 TTS 服务时也不能影响答题
        }
    }

    /**
     * 答对 / 答错：先响提示音，再念一句话。
     *
     * @param right  true = 答对（上扬确认音），false = 答错（否定音）
     * @param speech 要念的文字，如「答对了」「答错了」；传 null 表示只响提示音
     */
    public void play(boolean right, String speech) {
        // SDK 里成对的是 TONE_PROP_ACK / TONE_PROP_NACK（不是 NAK，后者不存在，编译会报错）。
        tone(right ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_NACK,
                right ? 220 : 320);
        speak(speech);
    }

    /** 「我不会 / 没学过」：轻提示一声，不念对错（它不是答错）。 */
    public void skip() {
        tone(ToneGenerator.TONE_PROP_BEEP, 160);
    }

    private void tone(int type, int ms) {
        if (released) {
            return;
        }
        try {
            if (toneGen == null) {
                toneGen = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
            }
            toneGen.startTone(type, ms);
        } catch (Throwable ignored) {
            // 音量 0 / 音频服务异常时静默降级，绝不因为"响不了"卡住答题
        }
    }

    /**
     * 3.9.20：朗读一段讲解（分步讲解逐步念出来）。
     *
     * <p>与 {@link #play(boolean, String)} 的区别：不响提示音、不打断当前讲解节奏，
     * 只把文字念出来；TTS 不可用时静默降级（和提示音那套一样，绝不抛异常）。
     */
    public void say(String text) {
        speak(text);
    }

    private void speak(String text) {
        if (text == null || text.isEmpty() || !ttsReady || tts == null || released) {
            return;
        }
        try {
            Bundle b = new Bundle();
            b.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, b, "quiz-feedback");
        } catch (Throwable ignored) {
        }
    }

    /** Activity.onDestroy 里调，释放 TTS 与 ToneGenerator。 */
    public void release() {
        released = true;
        try {
            if (tts != null) {
                tts.stop();
                tts.shutdown();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (toneGen != null) {
                toneGen.release();
                toneGen = null;
            }
        } catch (Throwable ignored) {
        }
    }
}
