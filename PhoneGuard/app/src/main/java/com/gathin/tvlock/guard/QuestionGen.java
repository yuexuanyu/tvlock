package com.gathin.tvlock.guard;

/**
 * 【单一真相源】参数化出题器的唯一权威副本（P1 架构重构）。
 *
 * <p>手机端（com.gathin.tvlock.guard）与电视端（com.gathin.tvhome）的
 * QuestionGen.java 由 tools/sync_questiongen.py 从本文件确定性生成，
 * 只替换第一行 package。禁止手工直接修改两端的生成物——改这里，然后跑：
 * <pre>
 *   python3 tools/sync_questiongen.py            # 生成两端
 *   python3 tools/sync_questiongen.py --check    # CI/门禁校验是否同步
 * </pre>
 * <p>这样既满足 qa_g48.sh L791「两端除包名外逐字节相同」与 L794 等
 * 「实现标记留在 app 层」的约束，又消除两份 864 行手工同步的补丁根源。
 *
 * <p>说明：本类读 Android assets，暂依赖 android.content.Context，
 * 纯 Java 领域抽取（Context→InputStream 抽象）留待后续阶段评估。
 */
import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 参数化出题器（4.4.0）。
 *
 * <p>背景：固定题库无论多大，孩子做得多了必然会重复。数学题的「变量」其实是有限的
 * ——排队题就是「一共几人 / 前面几人」，比多比少就是「谁比谁多几」。把这些变量抽出来
 * 随机取值，就能用几十个模板覆盖上百万种不同的题面，做到**实际上永不重复**。
 * 语文/英语的词条题同理：词库里的每一条都能拿来出题，答案与干扰项都从同一词库里随机取。
 *
 * <p>模板放在 assets/quiz_templates.json，手机端（com.gathin.tvlock.guard）与电视端
 * （com.gathin.tvhome）**用的是同一份文件、同一套求值逻辑**，只是各自转成自己的题目结构，
 * 保证孩子在哪台设备上做的题都是一样的规则。
 *
 * <p>模板结构：
 * <pre>
 * { "id":"m-queue-back", "subject":"数学", "grades":[1,2,3], "kp":"排队问题",
 *   "vars": {"T":[12,99], "A":[1,96]},              // [lo,hi] 区间 或 {"pick":[...]}
 *   "where": ["A &lt;= T - 3"],                        // 约束，非 0 为真
 *   "stem": "……一共有{T}个人，前面有{A}个人，后面有几个人？",
 *   "answer": "T - A - 1",                          // 算式
 *   "distractors": ["T - A", "A + 1"],              // 干扰项算式（不足时自动补位）
 *   "explain": "……后面有{T-A-1}人。" }               // {……} 里可以是算式
 * </pre>
 *
 * <p>词条型（语文/英语）额外用顶层 pools：
 * <pre>
 * "pools": { "colour": [ {"en":"red","zh":"红色"}, {"en":"green","zh":"绿色"} ] }
 * "vars": { "W":{"from":"colour"}, "D1":{"from":"colour"} }   // 同 pool 自动取不同行
 * "stem": "「{W.en}」是什么意思？", "answer": "W.zh", "distractors": ["D1.zh"]
 * </pre>
 */
public final class QuestionGen {

    private QuestionGen() {
    }

    /** 生成出来的一道题（两端各自转成自己的 Q）。 */
    public static final class GQ {
        public final String stem;
        public final String[] options;
        public final int answer;
        public final String explain;
        public final String subject;
        /** 中文年级，如「二年级」；空表示不限。 */
        public final String grade;
        public final String kp;
        /** 去重签名（模板 + 变量取值），同一签名不会再出第二次。 */
        public final String signature;

        GQ(String stem, String[] options, int answer, String explain,
           String subject, String grade, String kp, String signature) {
            this.stem = stem;
            this.options = options;
            this.answer = answer;
            this.explain = explain;
            this.subject = subject == null ? "" : subject;
            this.grade = grade == null ? "" : grade;
            this.kp = kp == null ? "" : kp;
            this.signature = signature;
        }
    }

    /** 词库里的一行（例如 {"en":"red","zh":"红色"}）。 */
    static final class Row {
        final String pool;
        final int idx;
        final Map<String, Object> f;

        Row(String pool, int idx, Map<String, Object> f) {
            this.pool = pool;
            this.idx = idx;
            this.f = f;
        }

        @Override
        public String toString() {
            return pool + "#" + idx;
        }
    }

    // ==================== 模板 ====================

    private static final class Tpl {
        String id;
        String subject;
        int[] grades;                 // 1~6；空数组表示不限年级
        String kp;
        /** 变量名 -> 整数区间。 */
        final Map<String, int[]> ranges = new LinkedHashMap<>();
        /** 变量名 -> 候选值（整数或字符串）。 */
        final Map<String, List<Object>> picks = new LinkedHashMap<>();
        /** 变量名 -> 词库名（取一行；同词库的多个变量自动不同行）。 */
        final Map<String, String> froms = new LinkedHashMap<>();
        final List<String> where = new ArrayList<>();
        String stem;
        String answer;
        final List<String> distractors = new ArrayList<>();
        String explain;

        /** 稳定去重键 = 模板 id + 变量取值按 key 排序拼接。 */
        String signature(Map<String, Object> env) {
            List<String> keys = new ArrayList<>(env.keySet());
            Collections.sort(keys);
            StringBuilder sb = new StringBuilder(id);
            for (String k : keys) {
                sb.append('|').append(k).append('=').append(env.get(k));
            }
            return sb.toString();
        }
    }

    /** 词库：名字 -> 行列表。 */
    private static volatile Map<String, List<Map<String, Object>>> POOLS = new LinkedHashMap<>();
    private static volatile List<Tpl> TEMPLATES = null;
    private static final Object LOCK = new Object();
    private static final Random RND = new Random();

    /** 重摇上限：命中率最低的模板约 29%，60 次全失败的概率可以忽略。 */
    private static final int MAX_TRIES = 60;

    /** 一次读取并解析模板（失败返回空表，调用方自己兜底到固定题库）。 */
    private static List<Tpl> templates(Context ctx) {
        List<Tpl> t = TEMPLATES;
        if (t != null) {
            return t;
        }
        synchronized (LOCK) {
            if (TEMPLATES != null) {
                return TEMPLATES;
            }
            List<Tpl> list = new ArrayList<>();
            Map<String, List<Map<String, Object>>> pools = new LinkedHashMap<>();
            try {
                InputStream in = ctx.getApplicationContext().getAssets()
                        .open("quiz_templates.json");
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                in.close();
                JSONObject root = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
                pools = parsePools(root.optJSONObject("pools"));
                JSONArray arr = root.optJSONArray("templates");
                for (int i = 0; arr != null && i < arr.length(); i++) {
                    Tpl p = parseTpl(arr.optJSONObject(i));
                    if (p != null) {
                        list.add(p);
                    }
                }
            } catch (Throwable e) {
                android.util.Log.w("QuestionGen", "模板读取失败，退回固定题库：" + e);
                list.clear();
                pools.clear();
            }
            POOLS = pools;
            TEMPLATES = list;
            return TEMPLATES;
        }
    }

    private static Map<String, List<Map<String, Object>>> parsePools(JSONObject o) {
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        if (o == null) {
            return out;
        }
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String name = it.next();
            JSONArray rows = o.optJSONArray(name);
            List<Map<String, Object>> list = new ArrayList<>();
            for (int i = 0; rows != null && i < rows.length(); i++) {
                JSONObject r = rows.optJSONObject(i);
                if (r == null) {
                    continue;
                }
                Map<String, Object> f = new LinkedHashMap<>();
                java.util.Iterator<String> fit = r.keys();
                while (fit.hasNext()) {
                    String k = fit.next();
                    f.put(k, r.opt(k));
                }
                list.add(f);
            }
            if (!list.isEmpty()) {
                out.put(name, list);
            }
        }
        return out;
    }

    private static Tpl parseTpl(JSONObject o) {
        if (o == null) {
            return null;
        }
        String id = o.optString("id", "");
        String stem = o.optString("stem", "");
        String answer = o.optString("answer", "");
        if (id.isEmpty() || stem.isEmpty() || answer.isEmpty()) {
            return null;
        }
        Tpl t = new Tpl();
        t.id = id;
        t.subject = o.optString("subject", "");
        t.kp = o.optString("knowledge_point", o.optString("kp", ""));
        t.stem = stem;
        t.answer = answer;
        t.explain = o.optString("explain", "");
        JSONArray gs = o.optJSONArray("grades");
        if (gs != null && gs.length() > 0) {
            t.grades = new int[gs.length()];
            for (int i = 0; i < gs.length(); i++) {
                t.grades[i] = gs.optInt(i, 0);
            }
        }
        JSONObject vars = o.optJSONObject("vars");
        if (vars != null) {
            java.util.Iterator<String> it = vars.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONArray rg = vars.optJSONArray(k);
                JSONObject pk = vars.optJSONObject(k);
                if (rg != null && rg.length() == 2) {
                    int lo = rg.optInt(0, 0);
                    int hi = rg.optInt(1, 0);
                    if (hi >= lo && (hi - lo) < 2_000_000) {
                        t.ranges.put(k, new int[]{lo, hi});
                    }
                } else if (pk != null) {
                    JSONArray cand = pk.optJSONArray("pick");
                    if (cand != null && cand.length() > 0) {
                        List<Object> v = new ArrayList<>();
                        for (int i = 0; i < cand.length(); i++) {
                            v.add(cand.opt(i));
                        }
                        t.picks.put(k, v);
                    } else {
                        String pool = pk.optString("from", "");
                        if (!pool.isEmpty()) {
                            t.froms.put(k, pool);
                        }
                    }
                }
            }
        }
        if (t.ranges.isEmpty() && t.picks.isEmpty() && t.froms.isEmpty()) {
            return null;
        }
        JSONArray wh = o.optJSONArray("where");
        for (int i = 0; wh != null && i < wh.length(); i++) {
            String w = wh.optString(i, "");
            if (!w.isEmpty()) {
                t.where.add(w);
            }
        }
        JSONArray ds = o.optJSONArray("distractors");
        for (int i = 0; ds != null && i < ds.length(); i++) {
            String d = ds.optString(i, "");
            if (!d.isEmpty()) {
                t.distractors.add(d);
            }
        }
        return t;
    }

    // ==================== 生成 ====================

    /**
     * 生成 {@code count} 道题。指定科目/年级时只出对应的模板；某科目没有可用模板
     * （比如阅读理解）返回空表，调用方自己回退到固定题库。
     *
     * @param exclude 已出过的签名集合（不再重复）；不能为 null
     */
    public static List<GQ> generate(Context ctx, String subject, String grade,
                                    int count, Set<String> exclude) {
        List<GQ> out = new ArrayList<>();
        if (count <= 0) {
            return out;
        }
        List<Tpl> all = templates(ctx);
        if (all.isEmpty()) {
            return out;
        }
        String wantSubject = subject == null ? "" : subject.trim();
        int wantGrade = gradeNum(grade);
        List<Tpl> usable = new ArrayList<>();
        for (Tpl t : all) {
            if (!wantSubject.isEmpty() && !wantSubject.equals(t.subject)) {
                continue;
            }
            if (wantGrade > 0 && t.grades != null && t.grades.length > 0) {
                boolean hit = false;
                for (int g : t.grades) {
                    if (g == wantGrade) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) {
                    continue;
                }
            }
            usable.add(t);
        }
        if (usable.isEmpty()) {
            return out;
        }
        Set<String> used = exclude;
        for (int i = 0; i < count; i++) {
            GQ q = one(ctx, usable, used);
            if (q == null) {
                break;
            }
            used.add(q.signature);
            out.add(q);
        }
        return out;
    }

    /** 出一个题；多次摇不中（组合耗尽）返回 null。 */
    private static GQ one(Context ctx, List<Tpl> usable, Set<String> used) {
        for (int tryIdx = 0; tryIdx < MAX_TRIES; tryIdx++) {
            Tpl t = usable.get(RND.nextInt(usable.size()));
            Map<String, Object> env = rollVars(t);
            if (env == null) {
                continue;
            }
            boolean okWhere = true;
            for (String w : t.where) {
                if (!cond(w, env)) {
                    okWhere = false;
                    break;
                }
            }
            if (!okWhere) {
                continue;
            }
            Object ansObj = resolve(t.answer, env);
            if (ansObj == null || ansObj instanceof Row) {
                continue;
            }
            String ansStr = String.valueOf(ansObj);
            Integer ansInt = ansObj instanceof Integer ? (Integer) ansObj : null;
            if (ansInt != null && ansInt <= 0) {
                continue;
            }
            String stem = fill(t.stem, env);
            if (stem == null) {
                continue;
            }
            List<String> distract = new ArrayList<>();
            for (String d : t.distractors) {
                Object dv = resolve(d, env);
                if (dv == null || dv instanceof Row) {
                    continue;
                }
                if (ansInt != null && !(dv instanceof Integer)) {
                    continue;
                }
                if (dv instanceof Integer && ((Integer) dv) <= 0) {
                    continue;
                }
                String ds = String.valueOf(dv);
                if (!ds.equals(ansStr) && !distract.contains(ds)) {
                    distract.add(ds);
                }
            }
            // 纯数字题干扰项不够（答案很小时 ±1 会撞 0）就用 ±k 补齐，保证 4 个选项。
            if (ansInt != null) {
                for (int k = 1; distract.size() < 3 && k < 400; k++) {
                    int up = ansInt + k;
                    int dn = ansInt - k;
                    if (up > 0 && !String.valueOf(up).equals(ansStr)
                            && !distract.contains(String.valueOf(up))) {
                        distract.add(String.valueOf(up));
                    }
                    if (distract.size() < 3 && dn > 0
                            && !String.valueOf(dn).equals(ansStr)
                            && !distract.contains(String.valueOf(dn))) {
                        distract.add(String.valueOf(dn));
                    }
                }
            }
            if (distract.size() < 2) {
                continue;
            }
            // 去重键 = 模板 id + 变量取值（实例方法，稳定签名）
            String sig = t.signature(env);
            if (used.contains(sig)) {
                continue;
            }
            // 4 个选项（答案 + 前 2~3 个干扰项）打乱顺序，答案位置随机
            List<String> opts = new ArrayList<>();
            opts.add(ansStr);
            for (int di = 0; di < 3 && di < distract.size(); di++) {
                opts.add(distract.get(di));
            }
            Collections.shuffle(opts, RND);
            String[] options = new String[opts.size()];
            int answerIdx = 0;
            for (int i = 0; i < opts.size(); i++) {
                options[i] = opts.get(i);
                if (opts.get(i).equals(ansStr)) {
                    answerIdx = i;
                }
            }
            String explain = t.explain == null ? "" : t.explain;
            explain = fill(explain, env);
            // 知识点也可以参数化（词条型模板写 "{W.kp}"，即「Colours 颜色」这类每行自带的知识点）
            String kp = t.kp == null ? "" : t.kp;
            if (kp.indexOf('{') >= 0) {
                String k2 = fill(kp, env);
                if (k2 != null) {
                    kp = k2;
                }
            }
            return new GQ(stem, options, answerIdx, explain == null ? "" : explain,
                    t.subject, gradeName(firstGrade(t)), kp, sig);
        }
        return null;
    }

    private static int firstGrade(Tpl t) {
        return (t.grades != null && t.grades.length > 0) ? t.grades[0] : 0;
    }

    private static Map<String, Object> rollVars(Tpl t) {
        Map<String, Object> env = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> e : t.ranges.entrySet()) {
            int lo = e.getValue()[0];
            int hi = e.getValue()[1];
            env.put(e.getKey(), lo + RND.nextInt(hi - lo + 1));
        }
        for (Map.Entry<String, List<Object>> e : t.picks.entrySet()) {
            List<Object> cand = e.getValue();
            env.put(e.getKey(), cand.get(RND.nextInt(cand.size())));
        }
        // 词库变量：同词库内自动取不同行（W / D1 / D2 / D3 各占一行）
        Map<String, List<Integer>> taken = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : t.froms.entrySet()) {
            String pool = e.getValue();
            List<Map<String, Object>> rows = POOLS.get(pool);
            if (rows == null || rows.size() < 2) {
                return null;
            }
            List<Integer> used = taken.get(pool);
            if (used == null) {
                used = new ArrayList<>();
                taken.put(pool, used);
            }
            List<Integer> cand = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                if (!used.contains(i)) {
                    cand.add(i);
                }
            }
            if (cand.isEmpty()) {
                return null;
            }
            int idx = cand.get(RND.nextInt(cand.size()));
            used.add(idx);
            env.put(e.getKey(), new Row(pool, idx, rows.get(idx)));
        }
        return env;
    }

    // ==================== 取值 ====================

    /** 纯变量路径：{@code W} 或 {@code W.zh}。 */
    private static boolean isPath(String s) {
        int i = 0;
        int dot = -1;
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '.') {
                if (dot >= 0 || k == 0) {
                    return false;
                }
                dot = k;
            } else if (!(Character.isLetterOrDigit(c) || c == '_')) {
                return false;
            }
            i++;
        }
        if (i == 0 || Character.isDigit(s.charAt(0))) {
            return false;
        }
        return true;
    }

    /**
     * 求值一个「值表达式」：整数算式、变量名、或 变量名.字段（词条）。
     * 失败返回 null。
     */
    static Object resolve(String expr, Map<String, Object> env) {
        if (expr == null) {
            return null;
        }
        String s = expr.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (isPath(s)) {
            int dot = s.indexOf('.');
            if (dot < 0) {
                return env.get(s);
            }
            Object base = env.get(s.substring(0, dot));
            if (!(base instanceof Row)) {
                return null;
            }
            return ((Row) base).f.get(s.substring(dot + 1));
        }
        return eval(s, env);
    }

    // ==================== 填充 ====================

    /** 把 {@code {表达式}} 全部换成求值结果；有算不出来的返回 null。 */
    static String fill(String s, Map<String, Object> env) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '{') {
                int j = s.indexOf('}', i + 1);
                if (j < 0) {
                    return null;
                }
                Object v = resolve(s.substring(i + 1, j), env);
                if (v == null || v instanceof Row) {
                    return null;
                }
                sb.append(v);
                i = j + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    // ==================== 表达式求值 ====================
    // 支持：整数、变量名、+ - * / % 、括号、比较（== != > < >= <=，'=' 等同 '=='）。
    // 比较运算返回 1/0，供 where 约束使用；除数为 0 返回 null。

    /** 整数求值；失败（语法错/除零/非整数变量）返回 null。 */
    static Integer eval(String expr, Map<String, Object> env) {
        if (expr == null) {
            return null;
        }
        try {
            Parser p = new Parser(expr, env);
            int v = p.parseCompare();
            p.skipWs();
            if (p.pos != expr.length()) {
                return null;
            }
            return v;
        } catch (Throwable e) {
            return null;
        }
    }

    /** 约束求值：先按整数比较，失败再按「值相等」（词条/字符串）比较。 */
    private static boolean cond(String expr, Map<String, Object> env) {
        Integer v = eval(expr, env);
        if (v != null) {
            return v != 0;
        }
        // 找顶层比较运算符（跳过括号内）
        int depth = 0;
        int opPos = -1;
        String op = null;
        for (int i = 0; i < expr.length(); i++) {
            char c = expr.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0) {
                for (String cand : new String[]{"==", "!=", ">=", "<=", ">", "<", "="}) {
                    if (expr.startsWith(cand, i)) {
                        opPos = i;
                        op = cand;
                        break;
                    }
                }
                if (op != null) {
                    break;
                }
            }
        }
        if (op == null) {
            return false;
        }
        Object l = resolve(expr.substring(0, opPos), env);
        Object r = resolve(expr.substring(opPos + op.length()), env);
        if (l == null || r == null) {
            return false;
        }
        if (l instanceof Integer && r instanceof Integer) {
            int a = (Integer) l;
            int b = (Integer) r;
            switch (op) {
                case "==":
                case "=":
                    return a == b;
                case "!=":
                    return a != b;
                case ">":
                    return a > b;
                case "<":
                    return a < b;
                case ">=":
                    return a >= b;
                case "<=":
                    return a <= b;
                default:
                    return false;
            }
        }
        boolean eq = String.valueOf(l).equals(String.valueOf(r));
        if ("!=".equals(op)) {
            return !eq;
        }
        return eq;
    }

    private static final class Parser {
        final String s;
        final Map<String, Object> env;
        int pos;

        Parser(String s, Map<String, Object> env) {
            this.s = s;
            this.env = env;
        }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        boolean eat(String tok) {
            skipWs();
            if (s.startsWith(tok, pos)) {
                pos += tok.length();
                return true;
            }
            return false;
        }

        /** where 里可能写单个 '='，当 '==' 处理。 */
        int parseCompare() {
            int left = parseAdd();
            skipWs();
            if (pos >= s.length()) {
                return left;
            }
            String op = null;
            for (String cand : new String[]{"==", "!=", ">=", "<=", ">", "<", "="}) {
                if (s.startsWith(cand, pos)) {
                    op = cand;
                    break;
                }
            }
            if (op == null) {
                return left;
            }
            pos += op.length();
            int right = parseAdd();
            switch (op) {
                case "==":
                case "=":
                    return left == right ? 1 : 0;
                case "!=":
                    return left != right ? 1 : 0;
                case ">":
                    return left > right ? 1 : 0;
                case "<":
                    return left < right ? 1 : 0;
                case ">=":
                    return left >= right ? 1 : 0;
                case "<=":
                    return left <= right ? 1 : 0;
                default:
                    return left;
            }
        }

        int parseAdd() {
            int v = parseMul();
            while (true) {
                skipWs();
                if (eat("+")) {
                    v += parseMul();
                } else if (eat("-")) {
                    v -= parseMul();
                } else {
                    return v;
                }
            }
        }

        int parseMul() {
            int v = parseUnary();
            while (true) {
                skipWs();
                if (eat("*")) {
                    v *= parseUnary();
                } else if (eat("/")) {
                    int d = parseUnary();
                    if (d == 0) {
                        throw new ArithmeticException("div0");
                    }
                    v /= d;
                } else if (eat("%")) {
                    int d = parseUnary();
                    if (d == 0) {
                        throw new ArithmeticException("mod0");
                    }
                    v %= d;
                } else {
                    return v;
                }
            }
        }

        int parseUnary() {
            skipWs();
            if (eat("-")) {
                return -parseUnary();
            }
            if (eat("+")) {
                return parseUnary();
            }
            return parsePrimary();
        }

        int parsePrimary() {
            skipWs();
            if (pos >= s.length()) {
                throw new IllegalArgumentException("eof");
            }
            char c = s.charAt(pos);
            if (c == '(') {
                pos++;
                int v = parseCompare();
                skipWs();
                if (!eat(")")) {
                    throw new IllegalArgumentException("paren");
                }
                return v;
            }
            if (Character.isDigit(c)) {
                int start = pos;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
                return Integer.parseInt(s.substring(start, pos));
            }
            if (Character.isLetter(c) || c == '_') {
                int start = pos;
                while (pos < s.length()
                        && (Character.isLetterOrDigit(s.charAt(pos)) || s.charAt(pos) == '_')) {
                    pos++;
                }
                String name = s.substring(start, pos);
                Object v = env.get(name);
                if (!(v instanceof Integer)) {
                    throw new IllegalArgumentException("not int " + name);
                }
                return (Integer) v;
            }
            throw new IllegalArgumentException("bad char " + c);
        }
    }

    // ==================== 年级换算 ====================

    /** 「一年级」→ 1；「2」→ 2；认不出返回 0（= 不限）。 */
    public static int gradeNum(String g) {
        if (g == null) {
            return 0;
        }
        String s = g.trim();
        if (s.isEmpty()) {
            return 0;
        }
        String[] cn = {"一", "二", "三", "四", "五", "六"};
        for (int i = 0; i < cn.length; i++) {
            if (s.startsWith(cn[i])) {
                return i + 1;
            }
        }
        if (Character.isDigit(s.charAt(0))) {
            try {
                return Integer.parseInt(s.substring(0, 1));
            } catch (NumberFormatException ignore) {
                return 0;
            }
        }
        return 0;
    }

    public static String gradeName(int n) {
        String[] cn = {"", "一年级", "二年级", "三年级", "四年级", "五年级", "六年级"};
        return (n >= 1 && n <= 6) ? cn[n] : "";
    }

    /** 当前模板能覆盖哪些年级（给家长端「出题能力」展示用）。 */
    public static String coverageText(Context ctx) {
        List<Tpl> all = templates(ctx);
        if (all.isEmpty()) {
            return "";
        }
        int[] per = new int[7];
        for (Tpl t : all) {
            if (t.grades == null || t.grades.length == 0) {
                for (int i = 1; i <= 6; i++) {
                    per[i]++;
                }
            } else {
                for (int g : t.grades) {
                    if (g >= 1 && g <= 6) {
                        per[g]++;
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 6; i++) {
            if (per[i] > 0) {
                if (sb.length() > 0) {
                    sb.append(" / ");
                }
                sb.append(gradeName(i)).append(' ').append(per[i]).append(" 类");
            }
        }
        return sb.toString();
    }
}