package com.gathin.tvhome;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * 学习模块的离线内容（教-练-记闭环）。
 *
 * <p>来源是 {@code tools/gen_learn_content.py} 离线生成的 {@code assets/learn_content.json}：
 * 题面与解析来自本机题库，例题动画来自 {@code diagram_svg.anim_for}，全程不联网、不接 LLM。
 * 每个知识点一条 {@link Point}：讲解（teach）、例题（example，可能带分步动画）、
 * 变式练习题 id（practice）。题面不在这里，练习时用 id 从 {@link Questions} 题库取，
 * 保证练习的就是孩子题库里真正会见到的题。
 */
public final class LearnContent {
    /** 一个知识点的学习条目。 */
    public static final class Point {
        public final String id;
        public final String subject;
        public final String knowledgePoint;
        public final String grade;
        public final String term;
        public final String teach;
        public final Example example;
        public final List<String> practice = new ArrayList<>();

        Point(String id, String subject, String knowledgePoint, String grade, String term,
                String teach, Example example) {
            this.id = id;
            this.subject = subject;
            this.knowledgePoint = knowledgePoint;
            this.grade = grade;
            this.term = term;
            this.teach = teach;
            this.example = example;
        }

        public String label() {
            return TextUtils.isEmpty(grade) ? knowledgePoint : grade + " · " + knowledgePoint;
        }

        public String subLabel() {
            return subject + (TextUtils.isEmpty(term) ? "" : " · " + term);
        }
    }

    /** 一道例题：完整题面 + 解析 + 可选分步动画。 */
    public static final class Example {
        public final String id;
        public final String stem;
        public final List<String> options;
        public final int answer;
        public final String explanation;
        public final JSONObject anim;

        Example(String id, String stem, List<String> options, int answer,
                String explanation, JSONObject anim) {
            this.id = id;
            this.stem = stem;
            this.options = options;
            this.answer = answer;
            this.explanation = explanation;
            this.anim = anim;
        }

        public boolean hasAnim() {
            if (anim == null) return false;
            JSONArray ops = anim.optJSONArray("ops");
            return ops != null && ops.length() > 0;
        }
    }

    public final List<Point> points = new ArrayList<>();

    private LearnContent(List<Point> points) {
        this.points.addAll(points);
    }

    /** 读取 assets/learn_content.json。文件缺失或解析失败时返回空列表（学习入口仍可进入并提示）。 */
    public static LearnContent load(Context ctx) {
        try {
            InputStream in = ctx.getAssets().open("learn_content.json");
            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            in.close();
            JSONObject root = new JSONObject(sb.toString());
            JSONArray arr = root.optJSONArray("points");
            if (arr == null) return new LearnContent(new ArrayList<>());
            List<Point> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Example ex = parseExample(o.optJSONObject("example"));
                Point p = new Point(o.optString("id"), o.optString("subject"),
                        o.optString("knowledge_point"), o.optString("grade"),
                        o.optString("term"), o.optString("teach"), ex);
                JSONArray pra = o.optJSONArray("practice");
                if (pra != null) {
                    for (int k = 0; k < pra.length(); k++) {
                        String pid = pra.optString(k, "");
                        if (!TextUtils.isEmpty(pid) && !p.practice.contains(pid)) p.practice.add(pid);
                    }
                }
                if (ex != null) list.add(p);
            }
            return new LearnContent(list);
        } catch (Exception e) {
            android.util.Log.w("LearnDiag", "learn_content.json 读取失败: " + e);
            return new LearnContent(new ArrayList<>());
        }
    }

    private static Example parseExample(JSONObject o) {
        if (o == null) return null;
        JSONArray options = o.optJSONArray("options");
        List<String> opts = new ArrayList<>();
        if (options != null) {
            for (int i = 0; i < options.length(); i++) opts.add(options.optString(i, ""));
        }
        return new Example(o.optString("id"), o.optString("stem"), opts,
                o.optInt("answer", -1), o.optString("explanation"), o.optJSONObject("anim"));
    }

    /** 按 id 找知识点。 */
    public Point find(String id) {
        for (Point p : points) if (p.id.equals(id)) return p;
        return null;
    }
}