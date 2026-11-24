package com.gathin.tvlock.guard;

import android.content.Context;
import android.media.AudioManager;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/**
 * 6篇文章借鉴阶段A：分步讲解朗读（TTS）。
 *
 * <p>给一二年级识字少的孩子把每一条讲解「念出来」。这是**纯增量**：
 * 只在答错后的教学面板点「🔊 朗读」才响，不碰判分/重练/书写/音乐/返回原应用。
 *
 * <p>降级范式照搬电视端 AnswerFeedback：小米/部分国产固件不一定装中文语音数据，
 * {@code setLanguage(Locale.CHINESE)} 可能返回 LANG_MISSING_DATA/NOT_SUPPORTED；
 * 手机同样可能没有 TTS 引擎。所有引用走字段并判空 + try/catch，
 * 最坏情况「点了没声音」，绝不影响答题。
 *
 * <p>另尊重系统静音（与 ChallengeAudio.audible 同口径）与家长开关
 * （{@link GuardState#explainTts(Context)}，默认开），关了就一个字都不念。
 */
public final class ExplainTts {
    private final Context ctx;
    private final boolean enabled;
    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private volatile boolean released;

    public ExplainTts(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.enabled = GuardState.explainTts(ctx);
        try {
            tts = new TextToSpeech(this.ctx, status -> {
                if (status != TextToSpeech.SUCCESS || tts == null) {
                    return;
                }
                try {
                    int r = tts.setLanguage(Locale.CHINESE);
                    ttsReady = r != TextToSpeech.LANG_MISSING_DATA
                            && r != TextToSpeech.LANG_NOT_SUPPORTED;
                    android.util.Log.i("GateDiag", "EXPLAIN tts chinese=" + ttsReady);
                } catch (Throwable ignored) {
                    // 某些固件连 setLanguage 都会抛；降级成不朗读
                }
            });
        } catch (Throwable ignored) {
            // 完全没有 TTS 服务也不能影响答题
        }
    }

    /**
     * 朗读一条讲解。TTS 不可用 / 静音 / 家长关了都安全返回。
     *
     * @param text 要念的当前步文本，如「①《登鹳雀楼》里有白日依山尽」
     * @return true = 已提交朗读请求；false = 本次没念（降级）
     */
    public boolean speak(String text) {
        if (!enabled || released || text == null || text.isEmpty() || !ttsReady || tts == null) {
            return false;
        }
        if (!audible()) {
            return false;
        }
        try {
            // 4.1.3：剥掉行首圈号/序号（①②③④、1.、（1）等）再念，
            // 否则部分中文 TTS 会把「①」念成「圈一」或「一」，孩子听着莫名其妙。
            String spoken = stripStepMark(text);
            if (spoken.isEmpty()) return false;
            Bundle b = new Bundle();
            b.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
            tts.speak(spoken, TextToSpeech.QUEUE_FLUSH, b, "explain-step");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 4.1.3：剥掉讲解行首的圈号/序号，只念正文。 */
    private static String stripStepMark(String s) {
        if (s == null) return "";
        String t = s.trim();
        // ① ② ③ … ⓿-❿ 以及 1. / 1、/ （1） 前缀
        t = t.replaceFirst("^[①②③④⑤⑥⑦⑧⑨⑩❶❷❸❹❺❻❼❽❾❿]+\\s*", "");
        t = t.replaceFirst("^[（(]?\\d+[)）、.]\\s*", "");
        return t.trim();
    }

    /** 切下一步/离开面板时立即停掉上一条朗读。 */
    public void stop() {
        if (tts != null) {
            try { tts.stop(); } catch (Throwable ignored) {}
        }
    }

    /** Activity.onDestroy 里调，释放 TTS。 */
    public void release() {
        released = true;
        if (tts != null) {
            try { tts.stop(); } catch (Throwable ignored) {}
            try { tts.shutdown(); } catch (Throwable ignored) {}
            tts = null;
        }
    }

    /** 家长开关是否开（用于面板按钮显示与否）。 */
    public boolean enabled() {
        return enabled;
    }

    /** 尊重系统静音：静音模式或媒体音量为 0 时不念。 */
    private boolean audible() {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return true;
            if (am.getRingerMode() == AudioManager.RINGER_MODE_SILENT) return false;
            return am.getStreamVolume(AudioManager.STREAM_MUSIC) > 0;
        } catch (Throwable t) {
            return true;
        }
    }
}
