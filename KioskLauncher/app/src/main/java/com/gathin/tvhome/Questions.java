package com.gathin.tvhome;

import android.content.Context;
import com.gathin.tvhome.sync.QuestionSync;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Questions —— 题库读取与抽题。
 *
 * 三条硬规则：
 *   1. 优先只抽 order <= learned_order 的题：绝不考还没学的单元（家长明确要求）。
 *   2. 答错后优先按 knowledge_point 找同知识点的下一题，不是随机换题。
 *   3. g32：题库非空时 pick() 绝不返回 null。过滤后为空（learned_order 调太低、
 *      科目/年级配错、本轮题全用过）要逐级放宽，最后退回整个题库。
 *      旧版返回 null 后答题页直接 return、不 render()，BACK 又被吞掉 = 白屏死锁。
 */
public final class Questions {

    public static final class Q {
        public final String id;
        public final String subject;
        public final String grade;
        public final String term;
        public final String knowledge;
        public final String stem;
        public final List<String> options;
        public final int answer;
        public final String tip;
        public final int order;
        /** g46：true = 家长自己导入的题（题库来源切换用）。 */
        public boolean user;
        /** 原始 JSON，导入合并时原样保留，不丢字段。 */
        public final JSONObject raw;

        Q(JSONObject j) {
            raw = j;
            id = j.optString("id");
            subject = j.optString("subject");
            grade = j.optString("grade");
            term = j.optString("term");
            knowledge = j.optString("knowledge_point");
            stem = j.optString("stem");
            // 题库两代字段名并存：旧 tip / 新 explanation，读哪个都行
            tip = j.optString("tip", j.optString("explanation"));
            order = j.optInt("order", 0);
            List<String> o = new ArrayList<>();
            JSONArray a = j.optJSONArray("options");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    o.add(a.optString(i));
                }
            }
            options = o;
            answer = j.optInt("answer", -1);
        }

        boolean valid() {
            return options.size() >= 2 && answer >= 0 && answer < options.size() && !stem.isEmpty();
        }
    }

    private static final Random RANDOM = new Random();
    private static List<Q> bank;

    /** 诊断用：题库加载了多少题。 */
    public static int COUNT;

    private Questions() {
    }

    /**
     * 按优先级取题库：远程签名题库 → 家长导入（files/questions_user.json）→ 内置 assets。
     *
     * <p>g33：任一步失败都静默降级，绝不抛异常；只有题库真空才可能让上层看到空列表。
     * 抽题逻辑（pick / pool / sameKnowledge 等）不在本方法内，一行未动。
     */
    public static synchronized List<Q> all(Context ctx) {
        if (bank != null) {
            return bank;
        }
        List<Q> out = new ArrayList<>();
        // g46：改成「系统 + 导入合并」，不再用导入替换系统题库 —— 否则家长没法在
        // 「系统默认题库 / 我导入的题」之间切换（用户要求可针对性练习）。
        // ① 内置系统题库
        readInto(out, readAssets(ctx), false);
        // ② 远程签名题库（QuestionSync 只读本地缓存并验签，不发网络请求），也算系统来源
        JSONArray remote = QuestionSync.loadRemoteQuestions(ctx);
        if (remote != null) {
            readInto(out, remote.toString(), false);
        }
        // ③ 家长导入的题（合并追加，打上 user 标记）
        readInto(out, readUserFile(ctx), true);
        bank = out;
        COUNT = out.size();
        return bank;
    }

    /** 重新加载（导入新题后调用）。 */
    public static synchronized void reload() {
        bank = null;
        COUNT = 0;
    }

    /** 按 id 找回题目（答题页被系统回收后恢复进度用）。 */
    public static synchronized Q findById(Context ctx, String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (Q q : all(ctx)) {
            if (id.equals(q.id)) {
                return q;
            }
        }
        return null;
    }

    private static void readInto(List<Q> out, String json, boolean userBank) {
        if (json == null || json.isEmpty()) {
            return;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                Q q = new Q(arr.getJSONObject(i));
                q.user = userBank;
                if (q.valid() && !contains(out, q.id)) {
                    out.add(q);
                }
            }
        } catch (Exception broken) {
            android.util.Log.w("GateDiag", "题库解析失败", broken);
        }
    }

    private static String readAssets(Context ctx) {
        try {
            InputStream in = ctx.getAssets().open("questions.json");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line);
            }
            r.close();
            return sb.toString();
        } catch (Exception missing) {
            return "";
        }
    }

    private static String readUserFile(Context ctx) {
        java.io.File f = new java.io.File(ctx.getFilesDir(), "questions_user.json");
        if (!f.isFile()) {
            return "";
        }
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line);
            }
            r.close();
            return sb.toString();
        } catch (Exception unreadable) {
            return "";
        }
    }

    /** 家长导入：合并进 files/questions_user.json，重复 id 覆盖、重复题干跳过。 */
    public static synchronized int importJson(Context ctx, JSONArray items) {
        // 只把「家长导入」的题写回 questions_user.json。
        // 旧实现从 all(ctx)（系统+远程+导入的合并全集）里取，会把系统题和远程题
        // 连同 q.raw 一起落进用户文件，重载后被 readInto(..., true) 打成 user=true，
        // 污染「我导入的题」来源标记（g46 依赖它做题库来源切换）。
        List<Q> current = new ArrayList<>(all(ctx));
        java.util.Set<String> stems = new java.util.HashSet<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        JSONArray merged = new JSONArray();
        for (Q q : current) {
            if (!q.user) {
                continue; // 系统/远程题不进用户文件
            }
            ids.add(q.id);
            stems.add(q.stem);
            merged.put(q.raw);
        }
        int added = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) {
                continue;
            }
            Q q = new Q(o);
            if (!q.valid() || stems.contains(q.stem)) {
                continue;
            }
            if (ids.contains(q.id)) {
                // 同 id 覆盖：替换原题（保留题干去重集合不变）
                for (int j = 0; j < merged.length(); j++) {
                    if (q.id.equals(merged.optJSONObject(j).optString("id"))) {
                        try {
                            merged.put(j, o);
                        } catch (JSONException alreadyValidJson) {
                            // o 是合法 JSONObject，不会实际抛出；仅满足 checked 异常契约
                        }
                        break;
                    }
                }
                continue;
            }
            ids.add(q.id);
            stems.add(q.stem);
            merged.put(o);
            added++;
        }
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "questions_user.json");
            java.io.Writer w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(f), Charset.forName("UTF-8"));
            w.write(merged.toString());
            w.close();
        } catch (Exception unwritable) {
            android.util.Log.e("GateDiag", "写题库失败", unwritable);
            return 0;
        }
        reload();
        return added;
    }

    /** 按当前档案过滤出的可出题池（已学范围内、科目匹配、未在本轮用过）。 */
    public static List<Q> pool(Context ctx, GateState gate, List<Q> usedThisRound) {
        return pool(ctx, gate, usedThisRound, false);
    }

    /**
     * 3.9.21：{@code ignoreOrder=true} 时放宽「只出最近几个单元」的限制，但仍守
     * 科目 / 年级 / 学期 / 题库来源 —— 用来兜底「这个年级学期 order 窗口里真没题」
     * （语文某些年级一学期只有十几道题）。
     *
     * <p>旧兜底直接跳到「整个题库」，孩子会抽到别的年级的题，观感就是「乱出、老重复」。
     * 先放宽单元、再退全库，才是正确顺序。
     */
    public static List<Q> pool(Context ctx, GateState gate, List<Q> usedThisRound, boolean ignoreOrder) {
        List<Q> out = new ArrayList<>();
        JSONArray subjects = gate.subjects();
        for (Q q : all(ctx)) {
            if (usedThisRound != null && contains(usedThisRound, q.id)) continue;
            if (!subjectMatches(q.subject, subjects)) continue;
            if (!blankOrEqual(q.grade, gate.grade())) continue;
            if (!blankOrEqual(q.term, gate.term())) continue;
            if (!ignoreOrder) {
                if (q.order > gate.learnedOrder()) continue;
                // g42：太久远的单元不再出题（当前 + 前 2 个单元 ≈ 近 60 天学的内容）。
                // 3.9.21：原来是「前 1 个单元」（-1），窗口只有 2 个单元，二上全科才 50 道
                // 题，一轮 5 道、一天好几轮，孩子必然说「老重复」。放宽到前 2 个单元
                // （-2）让池子翻倍，同时仍守住「不考还没学的单元」这条硬规则。
                if (q.order < gate.learnedOrderFloor()) continue;
            }
            // g46：题库来源过滤——system 只出系统题，user 只出家长导入的题。
            String src = gate.bankSource();
            if ("system".equals(src) && q.user) continue;
            if ("user".equals(src) && !q.user) continue;
            out.add(q);
        }
        // 3.9.19：题目级记忆（与手机端 q_mastery 同语义）——已经答对过的题 10 天内
        // 不再出，答错的 3 天后再练。过滤后如果一道不剩（题库小 / 记忆条目多），
        // 立刻放开限制回落到全部候选：宁可重复一道，也不能让答题页空白死锁。
        List<Q> due = new ArrayList<>();
        for (Q q : out) {
            if (gate.questionDue(q.id)) {
                due.add(q);
            }
        }
        if (!due.isEmpty()) {
            return due;
        }
        return out;
    }

    /**
     * 抽一题。题库非空时保证返回非 null。
     *
     * 答错之后追问题优先同知识点，顺序：
     *   ① 同知识点 + 档案过滤 + 本轮没用过
     *   ② 同知识点 + 档案过滤（允许重复，把这道题真正弄懂）
     *   ③ 同知识点（放宽档案过滤）
     *   ④ 同知识点任意题（放宽过滤 + 允许重复）
     * 都没有时退回常规抽题，绝不因为知识点丢了就把孩子卡在空白页。
     *
     * 常规抽题的兜底顺序（g32 修「题库为空白屏」的关键）：
     *   ① 过滤池 · 去重 ② 过滤池 · 允许重复 ③ 整个题库 · 去重 ④ 整个题库 · 允许重复
     * 旧版 ② 只是把 used 换成 null 重跑同一套过滤，等于没兜底；配置一项写错
     * （learned_order=0 / 年级学期不匹配 / subjects 写错）就永远抽不到题。
     */
    public static Q pick(Context ctx, GateState gate, List<Q> usedThisRound, String knowledge) {
        List<Q> bank = all(ctx);
        if (bank.isEmpty()) {
            // 唯一的 null 出口：题库真的一个题都没有（资源事故），由答题页画明确的错误页。
            return null;
        }
        // 2.2.12（借鉴 StudyOnTV 的间隔重复）：错题优先复习。
        // 口径：本轮还没出过题时必定先复习一道错题（把上一轮的坑填上）；
        // 中途只按 1/4 概率插一道，避免连出三道错题把孩子劝退。
        // 追问题（knowledge != null）不抢——那是「刚答错，先弄懂同一个考点」的路径，
        // 让错题本插进来反而会把同知识点的连贯讲解打断。
        if (knowledge == null || knowledge.isEmpty()) {
            boolean roundStart = usedThisRound == null || usedThisRound.isEmpty();
            if (roundStart || RANDOM.nextInt(4) == 0) {
                Q review = wrongReview(ctx, gate, usedThisRound);
                if (review != null) {
                    android.util.Log.i("GateDiag", "REVIEW picked " + review.id
                            + " (wrong book " + gate.wrongIds().size() + ")");
                    return review;
                }
            }
        }
        // 4.4.0/4.4.1：三科都优先参数化生成——数学是「模板 × 变量随机」（组合空间上百万），
        // 语文/英语是「词库 × 句式」（字母/拼音/反义/近义/量词/中英互译）。
        // 追问题（knowledge 非空）不抢——那是「刚答错，先弄懂这个考点」的路径。
        if (knowledge == null || knowledge.isEmpty()) {
            Q gen = genAny(ctx, gate, usedThisRound);
            if (gen != null) {
                return gen;
            }
        }
        if (knowledge != null && !knowledge.isEmpty()) {
            Q fresh = randomFrom(sameKnowledge(ctx, gate, knowledge, usedThisRound, true));
            if (fresh != null) return fresh;
            Q repeat = randomFrom(sameKnowledge(ctx, gate, knowledge, null, true));
            if (repeat != null) return repeat;
            Q relaxed = randomFrom(sameKnowledge(ctx, gate, knowledge, usedThisRound, false));
            if (relaxed != null) return relaxed;
            Q any = randomFrom(sameKnowledge(ctx, gate, knowledge, null, false));
            if (any != null) return any;
            // 同知识点一道都取不到：落到下面的常规抽题，绝不停在空白帧。
        }
        Q q = randomFrom(pool(ctx, gate, usedThisRound));
        if (q == null) q = randomFrom(pool(ctx, gate, null));
        // 3.9.21：单元窗口里没题时，先把单元限制放宽（仍同年级/学期/科目），
        // 再退整个题库 —— 否则会抽到别的年级的题，孩子看到的就是「乱出 + 老重复」。
        if (q == null) q = randomFrom(pool(ctx, gate, usedThisRound, true));
        if (q == null) q = randomFrom(pool(ctx, gate, null, true));
        if (q == null) q = randomFrom(wholeBank(ctx, usedThisRound));
        if (q == null) q = randomFrom(bank);
        return q;
    }

    /** 错题本里抽一道（题库里找不到的 id 直接跳过，题库更新后不会卡住）。 */
    private static Q wrongReview(Context ctx, GateState gate, List<Q> usedThisRound) {
        List<String> ids = gate.wrongIds();
        if (ids.isEmpty()) {
            return null;
        }
        List<Q> cand = new ArrayList<>();
        for (String id : ids) {
            Q q = findById(ctx, id);
            if (q == null) {
                // 生成题不在题库里：从 GateState 的错题详情缓存还原（2026-12-23）。
                String j = gate.wrongQuestion(id);
                if (j != null && !j.isEmpty()) {
                    try {
                        Q g = new Q(new org.json.JSONObject(j));
                        q = g.valid() ? g : null;
                    } catch (org.json.JSONException ignored) {
                        q = null;
                    }
                }
            }
            if (q == null) continue;
            if (usedThisRound != null && contains(usedThisRound, q.id)) continue;
            // 错题也要守题库来源：家长选了「只练我导入的」时不该冒出系统题。
            String src = gate.bankSource();
            if ("system".equals(src) && q.user) continue;
            if ("user".equals(src) && !q.user) continue;
            cand.add(q);
        }
        return randomFrom(cand);
    }

    /** 绕过全部档案过滤的题库（只保留 used 去重），配置写错时的最后一道保险。 */

    // ==================== 4.4.0 参数化出题 ====================

    /** 生成题的 id 前缀：q_mastery 靠这个 id 记住「10 天内别再出」。 */
    private static final String GEN_ID_PREFIX = "gen-";
    // 科目轮换游标：每次 genAny 从不同科目起试，避免数学模板空间大导致语文/英语永远轮不到。
    private static final java.util.concurrent.atomic.AtomicInteger GEN_SUBJECT_CURSOR =
            new java.util.concurrent.atomic.AtomicInteger(0);

    /**
     * 参数化生成一道数学题。题目 id 由模板签名派生，所以：
     * <ul>
     *   <li>答过的题会进 q_mastery，10 天内不会再出现（跨会话、跨开机都有效）；</li>
     *   <li>同一轮里也不会重复（usedThisRound 比 id）。</li>
     * </ul>
     * 不满足科目/来源/年级条件时返回 null，交回下面的固定题库流程。
     */
    private static Q genAny(Context ctx, GateState gate, List<Q> usedThisRound) {
        if ("user".equals(gate.bankSource())) {
            return null;                       // 只出家长自己导入的题时，不掺系统生成题
        }
        // 家长勾了哪几科就轮流试（数学变量最丰富，语文/英语走词库 × 句式）
        java.util.List<String> subs = new java.util.ArrayList<>();
        for (String s : new String[]{"数学", "语文", "英语"}) {
            if (subjectMatches(s, gate.subjects())) {
                subs.add(s);
            }
        }
        if (subs.isEmpty()) {
            return null;
        }
        String grade = gate.grade();
        java.util.Set<String> ban = new java.util.HashSet<>();
        // 每次调用从游标指定的科目起试并递增，让三科轮流坐头把交椅；
        // 之前写死 subs.get(0)=数学，数学首个即生成成功，语文/英语永远出不来。
        int start = Math.abs(GEN_SUBJECT_CURSOR.getAndIncrement()) % subs.size();
        for (int attempt = 0; attempt < 24; attempt++) {
            String subject = subs.get((start + attempt) % subs.size());
            List<QuestionGen.GQ> one = QuestionGen.generate(ctx, subject, grade, 1, ban);
            if (one.isEmpty()) {
                return null;
            }
            QuestionGen.GQ g = one.get(0);
            // 用稳定签名（模板 id + 变量取值）作为题 id，跨重启、跨设备一致。
            String id = GEN_ID_PREFIX + g.signature;
            if (!gate.questionDue(id)) {
                ban.add(g.signature);
                continue;                      // 10 天内做过同样的题，换一个
            }
            if (usedThisRound != null && contains(usedThisRound, id)) {
                ban.add(g.signature);
                continue;
            }
            try {
                org.json.JSONObject j = new org.json.JSONObject();
                j.put("id", id);
                j.put("subject", subject);
                j.put("grade", grade == null ? "" : grade);
                j.put("term", gate.term() == null ? "" : gate.term());
                j.put("knowledge_point", g.kp);
                j.put("stem", g.stem);
                org.json.JSONArray opts = new org.json.JSONArray();
                for (String o : g.options) {
                    opts.put(o);
                }
                j.put("options", opts);
                j.put("answer", g.answer);
                j.put("tip", g.explain);
                j.put("explanation", g.explain);
                j.put("order", 0);
                Q q = new Q(j);
                if (q.valid()) {
                    android.util.Log.i("GateDiag", "GEN picked " + id + " " + g.kp);
                    return q;
                }
            } catch (org.json.JSONException e) {
                return null;
            }
        }
        return null;
    }

    private static List<Q> wholeBank(Context ctx, List<Q> usedThisRound) {
        List<Q> out = new ArrayList<>();
        for (Q q : all(ctx)) {
            if (usedThisRound != null && contains(usedThisRound, q.id)) continue;
            out.add(q);
        }
        return out;
    }

    private static List<Q> sameKnowledge(Context ctx, GateState gate, String knowledge,
                                         List<Q> exclude, boolean applyFilters) {
        List<Q> out = new ArrayList<>();
        for (Q q : all(ctx)) {
            if (!knowledge.equals(q.knowledge)) {
                continue;
            }
            if (applyFilters) {
                if (!subjectMatches(q.subject, gate.subjects())) continue;
                if (!blankOrEqual(q.grade, gate.grade())) continue;
                if (!blankOrEqual(q.term, gate.term())) continue;
                if (q.order > gate.learnedOrder()) continue;
                if (q.order < gate.learnedOrderFloor()) continue;
            }
            if (exclude != null && contains(exclude, q.id)) continue;
            out.add(q);
        }
        return out;
    }

    private static Q randomFrom(List<Q> list) {
        return list.isEmpty() ? null : list.get(RANDOM.nextInt(list.size()));
    }

    /** 某个知识点的可出题数，给"进度"调试用。 */
    public static int countOfKnowledge(Context ctx, GateState gate, String knowledge) {
        int n = 0;
        for (Q q : pool(ctx, gate, null)) {
            if (knowledge.equals(q.knowledge)) n++;
        }
        return n;
    }

    private static boolean subjectMatches(String subject, JSONArray wanted) {
        if (wanted == null || wanted.length() == 0) {
            return true;
        }
        for (int i = 0; i < wanted.length(); i++) {
            if (subject.equals(wanted.optString(i))) {
                return true;
            }
        }
        return false;
    }

    /** 题库里留空表示"通用"，任何档案都能出。 */
    private static boolean blankOrEqual(String value, String wanted) {
        return value == null || value.isEmpty() || wanted == null || wanted.isEmpty() || value.equals(wanted);
    }

    /** 家长端读取整个题库（含内置与导入）。 */
    public static JSONArray exportJson(Context ctx) {
        JSONArray out = new JSONArray();
        for (Q q : all(ctx)) {
            if (q.raw != null) {
                out.put(q.raw);
            }
        }
        return out;
    }

    private static boolean contains(List<Q> list, String id) {
        for (Q q : list) {
            if (q.id != null && q.id.equals(id)) {
                return true;
            }
        }
        return false;
    }
}
