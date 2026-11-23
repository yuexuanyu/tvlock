package com.gathin.tvlock.guard;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.SoundPool;

/**
 * 闯关音乐（3.9.18）：轻快 BGM 循环 + 答对/答错即时音效，像消消乐那样给孩子正反馈。
 *
 * <p>设计要点：
 * <ul>
 *   <li>素材打包在 res/raw（Mixkit Free License，免署名可商用），完全离线，无网络请求。</li>
 *   <li>家长可在设置里关（{@link GuardState#challengeMusic(Context)}），关了就一个音都不发。</li>
 *   <li>尊重系统静音：静音模式或媒体音量为 0 时不播，不强行吵醒静音设备。</li>
 *   <li>生命周期跟 Activity 走：onCreate 起 BGM，onPause 暂停，onResume 恢复，onDestroy 释放，
 *       绝不留后台常驻播放。</li>
 * </ul>
 */
public class ChallengeAudio {
    private final Context ctx;
    private final boolean enabled;
    private MediaPlayer bgm;
    private SoundPool sfx;
    private int correctId = -1;
    private int wrongId = -1;
    private boolean released;
    private boolean bgmStarted;

    public ChallengeAudio(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        // 开关在创建时读一次即可——一局闯关中途家长改设置不影响本局，下次进来生效。
        this.enabled = GuardState.challengeMusic(ctx);
    }

    /** 进入闯关：起 BGM 并把短音效预加载进 SoundPool。 */
    public void start() {
        if (!enabled || released) return;
        if (!audible()) return;
        try {
            bgm = MediaPlayer.create(ctx, R.raw.challenge_bgm);
            if (bgm != null) {
                bgm.setLooping(true);
                // BGM 压低一点，不盖过音效/系统提示
                bgm.setVolume(0.35f, 0.35f);
                bgm.start();
                bgmStarted = true;
            }
        } catch (Throwable ignored) {
            bgmStarted = false;
        }
        initSfx();
    }

    private void initSfx() {
        if (sfx != null || !enabled || released || !audible()) return;
        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            sfx = new SoundPool.Builder().setMaxStreams(4).setAudioAttributes(attrs).build();
            correctId = sfx.load(ctx, R.raw.challenge_correct, 1);
            wrongId = sfx.load(ctx, R.raw.challenge_wrong, 1);
        } catch (Throwable ignored) {
            sfx = null;
        }
    }

    /** 答对：轻快上扬音。 */
    public void playCorrect() {
        play(correctId);
    }

    /** 答错：温和提示音（刻意不用刺耳音，避免挫败感）。 */
    public void playWrong() {
        play(wrongId);
    }

    private void play(int soundId) {
        if (!enabled || released || sfx == null || soundId < 0 || !audible()) return;
        try {
            sfx.play(soundId, 0.8f, 0.8f, 1, 0, 1f);
        } catch (Throwable ignored) {
        }
    }

    /** 离开闯关页：暂停 BGM，回来再接着放。 */
    public void pause() {
        if (bgm != null && bgmStarted) {
            try { bgm.pause(); } catch (Throwable ignored) {}
        }
    }

    /**
     * 5问题④：离开闯关页彻底停掉 BGM（不只是 pause）。
     * 部分 ROM 切 App 时 onPause 不一定回调，onStop 里再调一次 stop 兜底；
     * stop 后 bgmStarted=false，resume() 也不会误恢复，真正做到"离开即停"。
     */
    public void stop() {
        if (bgm != null && bgmStarted) {
            try { bgm.stop(); } catch (Throwable ignored) {}
        }
        bgmStarted = false;
    }

    public void resume() {
        if (!enabled || released || !audible()) return;
        // 5问题④：只恢复"本次闯关已经起过、且被 pause 挂起"的 BGM。
        // 不再在 resume() 里 start()——以前任意一次 onResume（含切回本页、
        // 从对话框/锁屏返回）都会莫名首次起播，就是"有时候还会触发音乐"的根因。
        if (bgm != null && bgmStarted) {
            try { bgm.start(); } catch (Throwable ignored) {}
        }
    }

    /** 闯关页销毁：彻底释放，不留后台播放。 */
    public void release() {
        released = true;
        if (bgm != null) {
            try { bgm.stop(); } catch (Throwable ignored) {}
            try { bgm.release(); } catch (Throwable ignored) {}
            bgm = null;
        }
        if (sfx != null) {
            try { sfx.release(); } catch (Throwable ignored) {}
            sfx = null;
        }
        bgmStarted = false;
    }

    /** 尊重系统静音：静音模式或媒体音量为 0 时不发任何声音。 */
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
