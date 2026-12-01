package com.gathin.tvlock.guard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 内置题库（手机端 MVP 用）。
 *
 * <p>电视端的题库走在线同步 + HMAC 验签（Questions/QuestionSync）；手机端先内置一批
 * 与年级无关的算术/常识题，保证离线可用、装上就能测。后续要接在线题库时，
 * 直接复用电视端那套 `/questions` 通道即可（协议已经在服务端跑着）。
 */
public final class QuestionBank {

    private QuestionBank() {
    }

    // ==================== 4.4.0 参数化出题接入 ====================

    /** 生成题的已出记录（跨会话不重复）。存 premfs("guard")。 */
    private static final String K_SEEN = "gen_seen_v1";
    private static final int SEEN_CAP = 1200;
    private static volatile android.content.Context appCtx = null;

    /** 由 MainActivity / ConfigSync 初始化时调用一次，供出题器读模板与已出记录。 */
    public static void setAppContext(android.content.Context c) {
        if (c != null) {
            appCtx = c.getApplicationContext();
        }
    }

    private static java.util.LinkedHashSet<String> readSeen() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        android.content.Context c = appCtx;
        if (c == null) {
            return out;
        }
        try {
            String s = c.getSharedPreferences("guard", android.content.Context.MODE_PRIVATE)
                    .getString(K_SEEN, "");
            if (s != null && !s.isEmpty()) {
                org.json.JSONArray a = new org.json.JSONArray(s);
                for (int i = 0; i < a.length(); i++) {
                    String v = a.optString(i, "");
                    if (!v.isEmpty()) {
                        out.add(v);
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    private static void writeSeen(java.util.LinkedHashSet<String> seen) {
        android.content.Context c = appCtx;
        if (c == null) {
            return;
        }
        try {
            while (seen.size() > SEEN_CAP) {
                java.util.Iterator<String> it = seen.iterator();
                if (!it.hasNext()) {
                    break;
                }
                it.next();
                it.remove();
            }
            org.json.JSONArray a = new org.json.JSONArray();
            for (String v : seen) {
                a.put(v);
            }
            c.getSharedPreferences("guard", android.content.Context.MODE_PRIVATE)
                    .edit().putString(K_SEEN, a.toString()).apply();
        } catch (Throwable ignore) {
        }
    }

    /**
     * 参数化生成题（4.4.0）：数学、语文、英语三科都能出。
     *
     * <p>数学的变量最丰富（几十个模板 × 合理区间随机 = 上百万种题面），语文/英语走
     * 词库 × 句式（每个词条配不同干扰项也算同一道题，按题干去重）。某一科池子先耗尽时
     * 剩下的额度交给别的科目，最后由固定题库补位。
     *
     * <p>生成题的题干本身就包含变量取值，所以把题干存进 seen 就等于「这个组合不再出」。
     */
    private static List<Q> genQuestions(int need, java.util.Set<String> exclude,
                                        java.util.LinkedHashSet<String> seen) {
        List<Q> out = new ArrayList<>();
        android.content.Context c = appCtx;
        if (c == null || need <= 0) {
            return out;
        }
        java.util.Set<String> subs = subjects;
        List<String> want = new ArrayList<>();
        for (String s : new String[]{"数学", "语文", "英语"}) {
            if (subs.isEmpty() || subs.contains(s)) {
                want.add(s);
            }
        }
        if (want.isEmpty()) {
            return out;
        }
        java.util.Set<String> ban = new java.util.HashSet<>();
        if (exclude != null) {
            ban.addAll(exclude);
        }
        ban.addAll(seen);
        String g = grade;
        int remaining = need;
        for (int i = 0; i < want.size() && remaining > 0; i++) {
            String sub = want.get(i);
            int quota = remaining / (want.size() - i);
            if (quota <= 0) {
                quota = 1;
            }
            List<QuestionGen.GQ> gs = QuestionGen.generate(c, sub, g, quota, ban);
            for (QuestionGen.GQ q : gs) {
                seen.add(q.signature);
                ban.add(q.signature);
                out.add(new Q(q.stem, q.options, q.answer,
                        g.isEmpty() ? q.grade : g, sub, 0, q.explain, q.signature));
                remaining--;
            }
        }
        return out;
    }


    public static final class Q {
        public final String text;
        public final String[] options;
        public final int answer;
        /** 年级；空字符串表示不限年级（内置兜底题都是空）。 */
        public final String grade;
        public final String subject;
        /** 单元序号（题库里的 order），0 表示未知。 */
        public final int order;
        /**
         * 2.9.45：答错时的讲解（与电视端一致）。
         * 题库两代字段名并存：旧 tip / 新 explanation，读哪个都行。
         */
        public final String tip;
        /** 去重签名（模板 + 变量取值），固定题库题为空串。 */
        public final String signature;

        Q(String text, String[] options, int answer) {
            this(text, options, answer, "", "", 0, "", "");
        }

        Q(String text, String[] options, int answer, String grade) {
            this(text, options, answer, grade, "", 0, "", "");
        }

        Q(String text, String[] options, int answer, String grade, String subject) {
            this(text, options, answer, grade, subject, 0, "", "");
        }

        Q(String text, String[] options, int answer, String grade, String subject, int order) {
            this(text, options, answer, grade, subject, order, "", "");
        }

        Q(String text, String[] options, int answer, String grade, String subject,
          int order, String tip) {
            this(text, options, answer, grade, subject, order, tip, "");
        }

        Q(String text, String[] options, int answer, String grade, String subject,
          int order, String tip, String signature) {
            this.text = text;
            this.options = options;
            this.answer = answer;
            this.grade = grade == null ? "" : grade;
            this.subject = subject == null ? "" : subject;
            this.order = order;
            this.tip = tip == null ? "" : tip;
            this.signature = signature == null ? "" : signature;
        }

        /** 3.9.19：题目级间隔记忆用的 qid。
         * 生成题走 {@link #signature}；固定题库题为空时回退到 text（题干本身足够唯一、跨会话稳定）。
         */
        public String qid() {
            return (signature != null && !signature.isEmpty()) ? signature : text;
        }
    }

    // 内置兜底题库（未同步在线题库时使用）。
    // 每题都标明科目：数学 / 语文；纯常识题不标科目（subject 留空），
    // 这样家长「选了数学」时只会出数学题，不会被语文或常识题混进来。
    private static final Q[] ALL = {
            // —— 数学 ——
            new Q("7 + 8 = ?", new String[]{"13", "14", "15", "16"}, 2, "", "数学", 0, "7 加 8，可以先凑 10：7 + 3 = 10，再加剩下的 5，得 15。"),
            new Q("9 × 6 = ?", new String[]{"45", "52", "54", "56"}, 2, "", "数学", 0, "9 乘 6 就是 6 个 9 相加，也可以背口诀「六九五十四」。"),
            new Q("36 ÷ 6 = ?", new String[]{"5", "6", "7", "8"}, 1, "", "数学", 0, "6 乘几等于 36？六六三十六，所以是 6。"),
            new Q("100 - 47 = ?", new String[]{"43", "53", "57", "63"}, 1, "", "数学", 0, "100 先减 40 剩 60，再减 7 得 53。"),
            new Q("12 × 12 = ?", new String[]{"124", "132", "144", "154"}, 2, "", "数学", 0, "12 × 12 = 12 × 10 + 12 × 2 = 120 + 24 = 144。"),
            new Q("一小时有多少分钟？", new String[]{"30", "45", "60", "100"}, 2, "", "数学", 0, "钟表上分针走一圈是 60 小格，所以 1 小时 = 60 分钟。"),
            new Q("25 + 37 = ?", new String[]{"52", "62", "72", "82"}, 1, "", "数学", 0, "先算 25 + 35 = 60，再加 2，得 62。"),
            new Q("8 × 7 = ?", new String[]{"48", "54", "56", "64"}, 2, "", "数学", 0, "背口诀「七八五十六」，所以是 56。"),
            new Q("72 ÷ 8 = ?", new String[]{"7", "8", "9", "10"}, 2, "", "数学", 0, "8 乘几等于 72？八九七十二，所以是 9。"),
            new Q("15 × 4 = ?", new String[]{"50", "55", "60", "65"}, 2, "", "数学", 0, "15 乘 4 就是 4 个 15 相加 = 15 + 15 + 15 + 15 = 60。"),
            new Q("100 ÷ 4 = ?", new String[]{"20", "24", "25", "30"}, 2, "", "数学", 0, "4 乘 25 等于 100，所以 100 ÷ 4 = 25。"),
            new Q("48 + 26 = ?", new String[]{"64", "72", "74", "76"}, 2, "", "数学", 0, "先算 48 + 20 = 68，再加 6，得 74。"),
            new Q("9 × 9 = ?", new String[]{"72", "79", "81", "91"}, 2, "", "数学", 0, "背口诀「九九八十一」，所以是 81。"),
            new Q("一周有几天？", new String[]{"5", "6", "7", "8"}, 2, "", "数学", 0, "从星期一到星期日，一共 7 天。"),
            new Q("一年有几个月？", new String[]{"10", "11", "12", "13"}, 2, "", "数学", 0, "一月到十二月，一共 12 个月。"),
            // —— 语文 ——
            new Q("“春眠不觉晓”的下一句是？", new String[]{"处处闻啼鸟", "夜来风雨声", "花落知多少", "床前明月光"}, 0, "", "语文"),
            new Q("“白日依山尽”的作者是？", new String[]{"李白", "杜甫", "王之涣", "白居易"}, 2, "", "语文"),
            new Q("“一寸光阴一寸金”下一句是？", new String[]{"寸金难买寸光阴", "光阴似箭", "日月如梭", "少壮不努力"}, 0, "", "语文"),
            new Q("“床前明月光”的下一句是？", new String[]{"疑是地上霜", "低头思故乡", "举头望明月", "李白乘舟将欲行"}, 0, "", "语文"),
            // —— 常识（不标科目：选了数学/语文时被排除）——
            new Q("太阳从哪个方向升起？", new String[]{"东", "南", "西", "北"}, 0),
            new Q("三角形有几个角？", new String[]{"2", "3", "4", "5"}, 1),
            new Q("水的沸点（标准大气压）是？", new String[]{"90℃", "95℃", "100℃", "110℃"}, 2),
    };

    /**
     * 远程题库（服务端下发，验签通过后由 {@link QuizSync#loadCached} 灌进来）。
     * 为 null 时用内置的 {@link #ALL} 兜底。
     */
    private static volatile List<Q> remote = null;

    /** 装入远程题库；传 null 或空表示回退到内置。 */
    public static void setRemote(List<Q> list) {
        remote = (list == null || list.isEmpty()) ? null : list;
    }

    public static boolean usingRemote() {
        return remote != null;
    }

    /** 当前可用题量（远程优先）。 */
    public static int poolSize() {
        return remote != null ? remote.size() : ALL.length;
    }

    /** 出题年级。由 {@link #setGrade} 设置，空 = 不限。 */
    private static volatile String grade = "";
    private static volatile java.util.Set<String> subjects = new java.util.HashSet<>();

    public static void setGrade(String g) {
        grade = g == null ? "" : g;
    }

    /** 学习进度上限：只出 order ≤ 这个值的题。0 = 不限制。 */
    private static volatile int maxOrder = 0;

    public static void setMaxOrder(int o) {
        maxOrder = Math.max(0, o);
    }

    public static void setSubjects(java.util.Collection<String> subs) {
        subjects = subs == null ? new java.util.HashSet<>() : new java.util.HashSet<>(subs);
    }

    /**
     * 2.9.51：抽题时**排除已出过的题**（按题干文本）。
     * 真机反馈「题老重复」：idx 用完后代码重新 pick() 一批新题，
     * 而 pick 是纯随机，新一批很可能和刚答过的重复。
     */
    public static List<Q> pick(int count, java.util.Set<String> excludeTexts) {
        int want = Math.max(1, count);
        List<Q> out = new ArrayList<>();
        java.util.LinkedHashSet<String> seen = readSeen();
        boolean genAttempted = appCtx != null;
        List<Q> gen = genQuestions(want, excludeTexts, seen);
        out.addAll(gen);
        if (out.size() < want) {
            out.addAll(pickFixed(want - out.size(), excludeTexts, appCtx));
        }
        if (genAttempted && !seen.isEmpty()) {
            writeSeen(seen);
        }
        return out;
    }

    /** 固定题库抽题（原 pick 逻辑，4.4.0 起作为参数化出题的补充）。
     *  3.9.19：传入非空 ctx 时按 questionDue 过滤掉间隔内不该出的题。 */
    private static List<Q> pickFixed(int count, java.util.Set<String> excludeTexts,
                                     android.content.Context ctx) {
        List<Q> all = new ArrayList<>();
        List<Q> src = remote;
        if (src != null) {
            all.addAll(src);
        } else {
            Collections.addAll(all, ALL);
        }
        // 3.9.19：题目级间隔记忆过滤
        if (ctx != null) {
            List<Q> filtered = new ArrayList<>();
            for (Q qq : all) {
                try {
                    if (GuardState.questionDue(ctx, qq.qid())) {
                        filtered.add(qq);
                    }
                } catch (Throwable ignore) {
                    filtered.add(qq);
                }
            }
            if (filtered.size() >= Math.max(count, 4)) {
                all = filtered;
            }
        }
        if (excludeTexts != null && !excludeTexts.isEmpty()) {
            List<Q> filtered = new ArrayList<>();
            for (Q q : all) {
                if (!excludeTexts.contains(q.text)) {
                    filtered.add(q);
                }
            }
            // 剩余题足够就只用它们，不够才退回全部（避免没题可出）
            if (filtered.size() >= Math.max(count, 4)) {
                all = filtered;
            }
        }
        List<Q> pool = new ArrayList<>();
        String g = grade;
        java.util.Set<String> subs = subjects;
        if (!g.isEmpty() || !subs.isEmpty()) {
            for (Q q : all) {
                if (!g.isEmpty() && !q.grade.isEmpty() && !q.grade.equals(g)) {
                    continue;
                }
                if (!subs.isEmpty() && !subs.contains(q.subject)) {
                    continue;
                }
                int mo = maxOrder;
                if (mo > 0 && q.order > 0 && q.order > mo) {
                    continue;
                }
                pool.add(q);
            }
        }
        if (pool.size() < Math.max(count, 4)) {
            pool = all;
        }
        Collections.shuffle(pool, new Random());
        int n = Math.max(1, Math.min(count, pool.size()));
        return pool.subList(0, n);
    }

    /** 抽 {@code count} 道不重复的题，优先取当前年级的。 */
    public static List<Q> pick(int count) {
        int want = Math.max(1, count);
        List<Q> out = new ArrayList<>();
        java.util.LinkedHashSet<String> seen = readSeen();
        boolean genAttempted = appCtx != null;
        List<Q> gen = genQuestions(want, null, seen);
        out.addAll(gen);
        if (out.size() < want) {
            out.addAll(pickFixed(want - out.size(), null, appCtx));
        }
        if (genAttempted && !seen.isEmpty()) {
            writeSeen(seen);
        }
        return out;
    }

    /** 原单参 pick 的固定题库逻辑。 */
    private static List<Q> pickFixed(int count) {
        List<Q> all = new ArrayList<>();
        List<Q> src = remote;
        if (src != null) {
            all.addAll(src);
        } else {
            Collections.addAll(all, ALL);
        }

        List<Q> pool = new ArrayList<>();
        String g = grade;
        java.util.Set<String> subs = subjects;
        if (!g.isEmpty() || !subs.isEmpty()) {
            for (Q q : all) {
                if (!g.isEmpty() && !q.grade.isEmpty() && !q.grade.equals(g)) {
                    continue;               // 年级不符
                }
                // 选了科目就严格按科目出：勾选集合里没有的（含没标科目的常识题）一律排除。
                // 不标科目的题只有在「不限科目」时才会出现，避免选了数学还冒出语文/常识。
                if (!subs.isEmpty() && !subs.contains(q.subject)) {
                    continue;               // 科目不在勾选范围内
                }
                int mo = maxOrder;
                if (mo > 0 && q.order > 0 && q.order > mo) {
                    continue;               // 超出当前学习进度
                }
                pool.add(q);
            }
        }
        // 该年级题不够（或没设年级）就退回全部，不能让答题页没题
        if (pool.size() < Math.max(count, 4)) {
            pool = all;
        }
        Collections.shuffle(pool, new Random());
        int n = Math.max(1, Math.min(count, pool.size()));
        return pool.subList(0, n);
    }
}
