package com.gathin.tvlock.guard;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 4.2.0：本地学习统计归档（家长趋势周报的「本地」一半）。
 *
 * <p><b>为什么单独建这个类</b>：{@link GuardState} 的 {@code K_HISTORY} 只留最近
 * 50 条答题轮次，跨天滚动统计（today_ms / today_qa）一过零点就清零 ——
 * 这是「管控计时」需要的口径，但做不了「按天看 30 天趋势」。
 * 两类数据放一起会互相干扰（清零计时会顺手抹掉趋势），所以按天归档独立存。
 *
 * <p><b>数据范围</b>：只记「答题锁」本地答题（走本地题库、不上传服务端的那些），
 * 闯关/每日练习的答案在服务端 {@code challenge_answer_details} 里。
 * 家长端把本类读出的本地序列与 {@code /api/v1/learning-trend} 的云端序列
 * <b>按天合并</b>，才是孩子当天的全量作答，这就是「云端+本地结合、全量数据」。
 *
 * <p><b>兼容</b>：纯新增，不改动任何既有 key 或判分口径；归档失败一律静默吞掉，
 * 绝不影响答题主流程。
 */
public final class StatsStore {

    private static final String PREFS = "guard";
    private static final String K_DAILY = "stats_daily_v1";   // {yyyy-MM-dd:{r,c}}
    private static final int KEEP_DAYS = 30;

    private StatsStore() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * 记一道答题锁作答（每答一题都调，答对答错都算作答）。
     * a=当天作答数，c=当天答对数——两者分开存，正确率才有意义。
     */
    public static void noteAnswer(Context ctx, boolean correct) {
        try {
            String day = TrustedClock.day();
            JSONObject all = load(prefs(ctx));
            JSONObject d = all.optJSONObject(day);
            if (d == null) {
                d = new JSONObject();
            }
            d.put("a", d.optInt("a", 0) + 1);
            if (correct) {
                d.put("c", d.optInt("c", 0) + 1);
            }
            all.put(day, d);
            prune(all);
            prefs(ctx).edit().putString(K_DAILY, all.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 记完成一轮答题锁（用于家长看「今天闯了几关」）。 */
    public static void noteRound(Context ctx) {
        try {
            String day = TrustedClock.day();
            JSONObject all = load(prefs(ctx));
            JSONObject d = all.optJSONObject(day);
            if (d == null) {
                d = new JSONObject();
            }
            d.put("r", d.optInt("r", 0) + 1);
            all.put(day, d);
            prune(all);
            prefs(ctx).edit().putString(K_DAILY, all.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject load(SharedPreferences p) {
        try {
            return new JSONObject(p.getString(K_DAILY, "{}"));
        } catch (Throwable e) {
            return new JSONObject();
        }
    }

    /** 只留最近 KEEP_DAYS 天，防止 SharedPreferences 无限增长。 */
    private static void prune(JSONObject all) {
        List<String> keys = new ArrayList<>();
        java.util.Iterator<String> it = all.keys();
        while (it.hasNext()) {
            keys.add(it.next());
        }
        if (keys.size() <= KEEP_DAYS) {
            return;
        }
        Collections.sort(keys);
        for (int i = 0; i < keys.size() - KEEP_DAYS; i++) {
            all.remove(keys.get(i));
        }
    }

    /**
     * 最近 {@code days} 天的本地序列（含没有作答的空天，补齐 0 方便画趋势）。
     * 返回 [{day:"yyyy-MM-dd",answered:N,correct:N,rounds:N,source:"local"}, ...] 按日期升序。
     */
    public static JSONArray series(Context ctx, int days) {
        JSONArray out = new JSONArray();
        try {
            int n = Math.max(1, Math.min(90, days));
            JSONObject all = load(prefs(ctx));
            Map<String, int[]> byDay = new HashMap<>();
            java.util.Iterator<String> it = all.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject d = all.optJSONObject(k);
                if (d != null) {
                    // [a=作答数, c=答对数, r=轮次数]；兼容老数据：只有 c/r 时 a 退回 c
                    byDay.put(k, new int[]{d.optInt("a", d.optInt("c", 0)),
                            d.optInt("c", 0), d.optInt("r", 0)});
                }
            }
            java.text.SimpleDateFormat fmt =
                    new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
            long todayMs = TrustedClock.now();
            for (int i = n - 1; i >= 0; i--) {
                String day = fmt.format(new java.util.Date(todayMs - i * 86400_000L));
                int[] v = byDay.get(day);
                JSONObject o = new JSONObject();
                o.put("day", day);
                o.put("answered", v == null ? 0 : v[0]);
                o.put("correct", v == null ? 0 : v[1]);
                o.put("rounds", v == null ? 0 : v[2]);
                o.put("source", "local");
                out.put(o);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 把云端序列与本地序列按天合并成「全量」视图。
     * 两条流数据不重叠（云=闯关/每日练习，本地=答题锁），所以同天直接相加。
     * 返回按日期升序的 [{day,answered,correct,challenges,passed,accuracy}, ...]。
     */
    public static JSONArray merge(JSONArray cloud, JSONArray local) {
        Map<String, JSONObject> acc = new HashMap<>();
        try {
            if (cloud != null) {
                for (int i = 0; i < cloud.length(); i++) {
                    JSONObject d = cloud.optJSONObject(i);
                    if (d == null) continue;
                    JSONObject o = slot(acc, d.optString("day"));
                    o.put("answered", o.optInt("answered") + d.optInt("answered"));
                    o.put("correct", o.optInt("correct") + d.optInt("correct"));
                    o.put("challenges", o.optInt("challenges") + d.optInt("challenges"));
                    o.put("passed", o.optInt("passed") + d.optInt("passed"));
                }
            }
            if (local != null) {
                for (int i = 0; i < local.length(); i++) {
                    JSONObject d = local.optJSONObject(i);
                    if (d == null) continue;
                    JSONObject o = slot(acc, d.optString("day"));
                    o.put("answered", o.optInt("answered") + d.optInt("answered"));
                    o.put("correct", o.optInt("correct") + d.optInt("correct"));
                    // 答题锁的一轮等价于一次「闯关轮次」，放进 passed 让家长看到活跃
                    int rounds = d.optInt("rounds");
                    o.put("challenges", o.optInt("challenges") + rounds);
                    o.put("passed", o.optInt("passed") + rounds);
                }
            }
        } catch (Throwable ignored) {
        }
        List<JSONObject> list = new ArrayList<>(acc.values());
        Collections.sort(list, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return a.optString("day").compareTo(b.optString("day"));
            }
        });
        JSONArray out = new JSONArray();
        for (JSONObject o : list) {
            try {
                int ans = o.optInt("answered");
                o.put("accuracy", ans > 0
                        ? Math.round(o.optInt("correct") * 1000f / ans) / 10f : 0f);
                out.put(o);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static JSONObject slot(Map<String, JSONObject> acc, String day) {
        JSONObject o = acc.get(day);
        if (o == null) {
            o = new JSONObject();
            try {
                o.put("day", day);
                o.put("answered", 0);
                o.put("correct", 0);
                o.put("challenges", 0);
                o.put("passed", 0);
            } catch (Throwable ignored) {
            }
            acc.put(day, o);
        }
        return o;
    }
}
