package com.gathin.tvlock.guard;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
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

    // ==================== 模板 ====================

    private static final class Tpl {
        String id;
        String subject;
        int[] grades;                 // 1~6；空数组表示不限年级
        String kp;
        /** 变量名 -> 取值来源（区间或候选列表）。 */
        final Map<String, int[]> ranges = new LinkedHashMap<>();
        final Map<String, int[]> picks = new LinkedHashMap<>();
        final List<String> where = new ArrayList<>();
        String stem;
        String answer;
        final List<String> distractors = new ArrayList<>();
        String explain;
    }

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
            }
            TEMPLATES = list;
            return TEMPLATES;
        }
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
                        int[] v = new int[cand.length()];
                        for (int i = 0; i < cand.length(); i++) {
                            v[i] = cand.optInt(i, 0);
                        }
                        t.picks.put(k, v);
                    }
                }
            }
        }
        if (t.ranges.isEmpty() && t.picks.isEmpty()) {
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
     * （比如语文阅读理解）返回空表，调用方自己回退到固定题库。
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
            Map<String, Integer> env = rollVars(t);
            if (env == null) {
                continue;
            }
            boolean okWhere = true;
            for (String w : t.where) {
                Integer v = eval(w, env);
                if (v == null || v == 0) {
                    okWhere = false;
                    break;
                }
            }
            if (!okWhere) {
                continue;
            }
            Integer ans = eval(t.answer, env);
            if (ans == null || ans <= 0) {
                continue;
            }
            String stem = fill(t.stem, env);
            if (stem == null) {
                continue;
            }
            List<Integer> distract = new ArrayList<>();
            for (String d : t.distractors) {
                Integer v = eval(d, env);
                if (v != null && v > 0 && v != ans && !distract.contains(v)) {
                    distract.add(v);
                }
            }
            // 干扰项不够（答案很小的时候 ±1 会撞 0）就用 ±k 补齐，保证 4 个选项。
            for (int k = 1; distract.size() < 3 && k < 400; k++) {
                int up = ans + k;
                int dn = ans - k;
                if (up > 0 && up != ans && !distract.contains(up)) {
                    distract.add(up);
                }
                if (distract.size() < 3 && dn > 0 && dn != ans && !distract.contains(dn)) {
                    distract.add(dn);
                }
            }
            if (distract.size() < 2) {
                continue;
            }
            String sig = signature(t.id, env);
            if (used.contains(sig)) {
                continue;
            }
            // 4 个选项（答案 + 前 2~3 个干扰项）打乱顺序，答案位置随机
            List<Integer> opts = new ArrayList<>();
            opts.add(ans);
            for (int di = 0; di < 3 && di < distract.size(); di++) {
                opts.add(distract.get(di));
            }
            Collections.shuffle(opts, RND);
            String[] options = new String[opts.size()];
            int answerIdx = 0;
            for (int i = 0; i < opts.size(); i++) {
                options[i] = String.valueOf(opts.get(i));
                if (opts.get(i).intValue() == ans.intValue()) {
                    answerIdx = i;
                }
            }
            String explain = t.explain == null ? "" : t.explain;
            explain = fill(explain, env);
            return new GQ(stem, options, answerIdx, explain == null ? "" : explain,
                    t.subject, gradeName(firstGrade(t)), t.kp, sig);
        }
        return null;
    }

    private static int firstGrade(Tpl t) {
        return (t.grades != null && t.grades.length > 0) ? t.grades[0] : 0;
    }

    private static Map<String, Integer> rollVars(Tpl t) {
        Map<String, Integer> env = new HashMap<>();
        for (Map.Entry<String, int[]> e : t.ranges.entrySet()) {
            int lo = e.getValue()[0];
            int hi = e.getValue()[1];
            env.put(e.getKey(), lo + RND.nextInt(hi - lo + 1));
        }
        for (Map.Entry<String, int[]> e : t.picks.entrySet()) {
            int[] cand = e.getValue();
            env.put(e.getKey(), cand[RND.nextInt(cand.length)]);
        }
        return env;
    }

    private static String signature(String tplId, Map<String, Integer> env) {
        List<String> keys = new ArrayList<>(env.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder(tplId);
        for (String k : keys) {
            sb.append('|').append(k).append('=').append(env.get(k));
        }
        return sb.toString();
    }

    // ==================== 填充 ====================

    /** 把 {@code {表达式}} 全部换成求值结果；有算不出来的返回 null。 */
    static String fill(String s, Map<String, Integer> env) {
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
                Integer v = eval(s.substring(i + 1, j), env);
                if (v == null) {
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

    /** 求值；失败（语法错/除零/未知变量）返回 null。 */
    static Integer eval(String expr, Map<String, Integer> env) {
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

    private static final class Parser {
        final String s;
        final Map<String, Integer> env;
        int pos;

        Parser(String s, Map<String, Integer> env) {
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
                Integer v = env.get(name);
                if (v == null) {
                    throw new IllegalArgumentException("unknown " + name);
                }
                return v;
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