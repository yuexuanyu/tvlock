package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 学习模块自己的本地进度（SharedPreferences: learn_stats）。
 *
 * <p>「答的对错」与「掌握」仍记账在 {@link GateState}（w_/c_/m_ 与错题本），这里只记
 * 「这个知识点看过讲解」「练习一共做了几道、对了几道」——是学习路径的进度，不是掌握度。
 * 掌握度/薄弱点/错题本全部复用 gate 的既有账本，避免两套数据打架。
 */
public final class LearnStore {
    private static final String PREFS = "learn_stats";
    private final SharedPreferences prefs;

    private LearnStore(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static LearnStore get(Context ctx) {
        return new LearnStore(ctx);
    }

    public void markLearned(String kpId) {
        if (kpId == null || kpId.isEmpty()) return;
        prefs.edit().putBoolean("learned_" + kpId, true).apply();
    }

    public boolean isLearned(String kpId) {
        return kpId != null && prefs.getBoolean("learned_" + kpId, false);
    }

    /** 最近学到的知识点，首页放一张「继续学习」卡。 */
    public void setLastPoint(String kpId) {
        if (kpId == null || kpId.isEmpty()) return;
        prefs.edit().putString("last_point", kpId).apply();
    }

    public String lastPoint() {
        return prefs.getString("last_point", "");
    }

    public void notePractice(String kpId, boolean right) {
        if (kpId == null || kpId.isEmpty()) return;
        prefs.edit()
                .putInt("practiced_" + kpId, practiced(kpId) + 1)
                .putInt("correct_" + kpId, correct(kpId) + (right ? 1 : 0))
                .apply();
    }

    public int practiced(String kpId) {
        return prefs.getInt("practiced_" + kpId, 0);
    }

    public int correct(String kpId) {
        return prefs.getInt("correct_" + kpId, 0);
    }

    /** 已看过讲解的知识点数。 */
    public int learnedCount() {
        int n = 0;
        for (String k : prefs.getAll().keySet()) {
            if (k.startsWith("learned_") && Boolean.TRUE.equals(prefs.getAll().get(k))) n++;
        }
        return n;
    }

    /** 本模块里累计做题数。 */
    public int totalPracticed() {
        int n = 0;
        for (String k : prefs.getAll().keySet()) {
            if (k.startsWith("practiced_")) {
                Object v = prefs.getAll().get(k);
                if (v instanceof Integer) n += (Integer) v;
            }
        }
        return n;
    }

    public int totalCorrect() {
        int n = 0;
        for (String k : prefs.getAll().keySet()) {
            if (k.startsWith("correct_")) {
                Object v = prefs.getAll().get(k);
                if (v instanceof Integer) n += (Integer) v;
            }
        }
        return n;
    }
}
