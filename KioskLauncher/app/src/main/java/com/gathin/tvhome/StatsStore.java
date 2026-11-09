package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * g2.0：按天留存的学习数据（家长看板趋势 + 周报用）。
 *
 * <p>1.0 只存「今天」，跨天就 `clear()`，所以家长永远只看得到当天那一行流水账——
 * 看不到「这周比上周少看 1 小时」「正确率从 60% 升到 78%」。这里补上历史。
 *
 * <p>存法：SharedPreferences("gate_history") 里一个 JSON 数组，每天一条
 * `{day:"yyyy-MM-dd", watch:分钟, answered:题数, correct:对, wrong:错}`，只留最近 30 天。
 * 体积极小（30 条 × 约 80 字节）。
 */
public final class StatsStore {

    private StatsStore() {
    }

    private static final String PREFS = "gate_history";
    private static final String KEY = "days";
    private static final int KEEP_DAYS = 30;

    /** 归档一天（同一天覆盖）。跨天时由 GateState 调用。 */
    public static synchronized void archive(Context ctx, String day, int watchMin,
                                            int answered, int correct, int wrong) {
        if (day == null || day.isEmpty()) {
            return;
        }
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray old = read(p);
        JSONArray out = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < old.length(); i++) {
            try {
                JSONObject o = old.getJSONObject(i);
                if (day.equals(o.optString("day"))) {
                    out.put(build(day, watchMin, answered, correct, wrong));
                    replaced = true;
                } else {
                    out.put(o);
                }
            } catch (Exception ignored) {
            }
        }
        if (!replaced) {
            out.put(build(day, watchMin, answered, correct, wrong));
        }
        JSONArray trimmed = new JSONArray();
        int start = Math.max(0, out.length() - KEEP_DAYS);
        for (int i = start; i < out.length(); i++) {
            try {
                trimmed.put(out.getJSONObject(i));
            } catch (Exception ignored) {
            }
        }
        p.edit().putString(KEY, trimmed.toString()).commit();
    }

    private static JSONObject build(String day, int watchMin, int answered, int correct, int wrong) {
        JSONObject o = new JSONObject();
        try {
            o.put("day", day);
            o.put("watch", Math.max(0, watchMin));
            o.put("answered", Math.max(0, answered));
            o.put("correct", Math.max(0, correct));
            o.put("wrong", Math.max(0, wrong));
        } catch (Exception ignored) {
        }
        return o;
    }

    private static JSONArray read(SharedPreferences p) {
        try {
            return new JSONArray(p.getString(KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** 最近 n 天（日期升序）。 */
    public static JSONArray lastDays(Context ctx, int n) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray arr = read(p);
        JSONArray out = new JSONArray();
        int start = Math.max(0, arr.length() - Math.max(1, n));
        for (int i = start; i < arr.length(); i++) {
            try {
                out.put(arr.getJSONObject(i));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    // ────────────────────────── 2.2.0：周报 ──────────────────────────

    /**
     * 上周（周一~周日）的汇总：{watch 分钟, answered, correct, 有数据的天数}。
     *
     * <p>为什么是「上周」而不是「最近 7 天」：周报要有确定的起止，家长才能和上周比。
     * 用「最近 7 天」的话，周一早上和周日晚上看到的是两个不同的窗口，没法比。
     */
    private static int[] sumRange(JSONArray arr, java.time.LocalDate from, java.time.LocalDate to) {
        int watch = 0, answered = 0, correct = 0, days = 0;
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                java.time.LocalDate d = java.time.LocalDate.parse(o.optString("day"));
                if (d.isBefore(from) || d.isAfter(to)) {
                    continue;
                }
                watch += o.optInt("watch");
                answered += o.optInt("answered");
                correct += o.optInt("correct");
                days++;
            } catch (Exception ignored) {
            }
        }
        return new int[]{watch, answered, correct, days};
    }

    /** 上周的起止（上周一 / 上周日）。今天是周日时，「上周」= 刚刚过完的那一周。 */
    private static java.time.LocalDate[] lastWeek() {
        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.LocalDate thisMon = today.minusDays(today.getDayOfWeek().getValue() - 1L);
        return new java.time.LocalDate[]{thisMon.minusWeeks(1), thisMon.minusDays(1)};
    }

    private static String md(java.time.LocalDate d) {
        return String.format(java.util.Locale.US, "%02d/%02d", d.getMonthValue(), d.getDayOfMonth());
    }

    private static String delta(int now, int prev) {
        if (prev <= 0) {
            return now > 0 ? "（前一周没有数据）" : "";
        }
        int pct = Math.round((now - prev) * 100f / prev);
        if (pct == 0) {
            return "（与前一周持平）";
        }
        return "（前一周 " + prev + "，" + (pct > 0 ? "+" : "") + pct + "%）";
    }

    /**
     * 2.2.0：上周学习周报（多行）。
     *
     * <p>用户原话：「留 7/30 天明细做趋势、每周日自动出学习周报……这比再改十版 UI 值钱得多」。
     * 所以这里不追求好看，追求**有结论**：这周比上周多看还是少看、正确率涨没涨、
     * 哪几个知识点还在错、掌握了几个。
     *
     * <p>「自动出」的实现方式：不跑定时任务（电视可能关着），而是每次打开家长看板时按
     * 当前日期算一遍上周区间——只要到了周日之后打开，看到的就是上周的完整周报。
     */
    public static String weekReport(Context ctx) {
        JSONArray arr = lastDays(ctx, KEEP_DAYS);
        if (arr.length() == 0) {
            return "学习周报：还没有数据，攒够一周就能看到趋势。";
        }
        java.time.LocalDate[] lw = lastWeek();
        int[] cur = sumRange(arr, lw[0], lw[1]);
        int[] prev = sumRange(arr, lw[0].minusWeeks(1), lw[1].minusWeeks(1));
        if (cur[3] == 0) {
            return "学习周报（" + md(lw[0]) + "–" + md(lw[1]) + "）：这一周电视没开过。";
        }
        int rate = cur[1] == 0 ? 0 : Math.round(cur[2] * 100f / cur[1]);
        int prevRate = prev[1] == 0 ? -1 : Math.round(prev[2] * 100f / prev[1]);

        StringBuilder sb = new StringBuilder();
        sb.append("学习周报（").append(md(lw[0])).append("–").append(md(lw[1])).append("）\n");
        sb.append("观看 ").append(cur[0]).append(" 分钟").append(delta(cur[0], prev[0])).append("\n");
        sb.append("做题 ").append(cur[1]).append(" 道　正确率 ").append(rate).append("%");
        if (prevRate >= 0) {
            sb.append("（前一周 ").append(prevRate).append("%）");
        }
        sb.append("\n");
        sb.append("这周有 ").append(cur[3]).append(" 天开过电视");

        GateState g = GateState.get(ctx);
        int mastered = g.masteredCount();
        if (mastered > 0) {
            sb.append("　已掌握 ").append(mastered).append(" 个知识点");
        }
        String[] weak = g.topWeakPoints(3);
        if (weak.length > 0) {
            sb.append("\n最需要补：").append(String.join("、", weak));
        } else if (cur[1] > 0) {
            sb.append("\n没有反复错的知识点，保持住。");
        }
        // 2.1.3：「我不会 / 没学过」在周报里单独列一行。它们不是答错，
        // 混进正确率会冤枉孩子；但「没学过」连续偏多说明题目超前进度，家长要能看见。
        int[] sk = skipBetween(ctx, lw[0], lw[1]);
        if (sk[0] > 0 || sk[1] > 0) {
            sb.append("\n主动求助：我不会 ").append(sk[0]).append(" 次　没学过 ").append(sk[1]).append(" 次");
            if (sk[1] >= 3) {
                sb.append("（没学过偏多，题目可能超前进度，建议在规则配置里调年级/单元）");
            }
        }
        return sb.toString();
    }

    /** 最近 n 天里有几天开过电视（连续使用天数的粗略口径，用于周报「坚持」感）。 */
    public static int activeDays(Context ctx, int n) {
        JSONArray arr = lastDays(ctx, n);
        int days = 0;
        for (int i = 0; i < arr.length(); i++) {
            try {
                if (arr.getJSONObject(i).optInt("watch") > 0) {
                    days++;
                }
            } catch (Exception ignored) {
            }
        }
        return days;
    }

    /** 最近 7 天（滚动窗口）一句话总结。
     *  2.1.9：文案从「本周」改成「最近 7 天」—— 它其实是滚动窗口，
     *  叫「本周」会和下面按周一到周日统计的「学习周报」打架。 */
    public static String weeklyText(Context ctx) {
        JSONArray arr = lastDays(ctx, 7);
        if (arr.length() == 0) {
            return "最近 7 天：还没有数据（攒够几天就能看到）";
        }
        int watch = 0;
        int answered = 0;
        int correct = 0;
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                watch += o.optInt("watch");
                answered += o.optInt("answered");
                correct += o.optInt("correct");
            } catch (Exception ignored) {
            }
        }
        int rate = answered == 0 ? 0 : Math.round(correct * 100f / answered);
        return "最近 7 天：看了 " + watch + " 分钟　做题 " + answered
                + " 道　正确率 " + rate + "%";
    }

    // ───────────────── 2.1.3：「我不会 / 没学过」独立统计 ─────────────────
    //
    // 为什么不塞进 answered/correct/wrong：这两个按钮是「主动求助」，不是答错。
    // 混进 wrong 会拉低正确率、还会被 noteAnswer 写成薄弱知识点，孩子明明是没学过，
    // 家长看到的却是「反复错」——口径一错，周报和趋势图全跟着错。单独一本账最干净。

    private static final String SKIP_PREFS = "gate_skips";
    private static final String SKIP_KEY = "days";
    public static final String SKIP_UNKNOWN = "unknown";
    public static final String SKIP_NOT_LEARNED = "notlearned";

    private static JSONObject readSkips(SharedPreferences p) {
        try {
            return new JSONObject(p.getString(SKIP_KEY, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** 记一次「我不会」或「没学过」。按 yyyy-MM-dd 分桶，只留最近 30 天。 */
    public static synchronized void noteSkip(Context ctx, String kind) {
        if (kind == null) {
            return;
        }
        SharedPreferences p = ctx.getSharedPreferences(SKIP_PREFS, Context.MODE_PRIVATE);
        JSONObject all = readSkips(p);
        try {
            String day = LanServer.today();
            JSONObject d = all.optJSONObject(day);
            if (d == null) {
                d = new JSONObject();
            }
            d.put(kind, Math.max(0, d.optInt(kind, 0)) + 1);
            all.put(day, d);
            java.time.LocalDate cutoff = java.time.LocalDate.now().minusDays(KEEP_DAYS);
            java.util.Iterator<String> it = all.keys();
            java.util.List<String> drop = new java.util.ArrayList<>();
            while (it.hasNext()) {
                String k = it.next();
                try {
                    if (java.time.LocalDate.parse(k).isBefore(cutoff)) {
                        drop.add(k);
                    }
                } catch (Exception malformed) {
                    drop.add(k);   // 坏 key 直接丢，别让一条脏数据拖垮整本账
                }
            }
            for (String k : drop) {
                all.remove(k);
            }
        } catch (Exception ignored) {
        }
        p.edit().putString(SKIP_KEY, all.toString()).commit();
    }

    /** 指定日期区间内的 [我不会, 没学过] 合计（含首尾）。 */
    public static int[] skipBetween(Context ctx, java.time.LocalDate from, java.time.LocalDate to) {
        SharedPreferences p = ctx.getSharedPreferences(SKIP_PREFS, Context.MODE_PRIVATE);
        JSONObject all = readSkips(p);
        int[] out = new int[2];
        java.util.Iterator<String> it = all.keys();
        while (it.hasNext()) {
            String k = it.next();
            try {
                java.time.LocalDate d = java.time.LocalDate.parse(k);
                if (d.isBefore(from) || d.isAfter(to)) {
                    continue;
                }
                JSONObject v = all.optJSONObject(k);
                if (v == null) {
                    continue;
                }
                out[0] += Math.max(0, v.optInt(SKIP_UNKNOWN, 0));
                out[1] += Math.max(0, v.optInt(SKIP_NOT_LEARNED, 0));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** 最近 n 天合计（含今天）。 */
    public static int[] skipRange(Context ctx, int n) {
        java.time.LocalDate today = java.time.LocalDate.now();
        return skipBetween(ctx, today.minusDays(Math.max(0, n - 1L)), today);
    }

    /** 今天的 [我不会, 没学过]。 */
    public static int[] skipToday(Context ctx) {
        return skipRange(ctx, 1);
    }
}
