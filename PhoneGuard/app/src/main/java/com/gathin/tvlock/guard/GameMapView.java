package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

/**
 * 森林魔法闯关地图（3.9.35 视觉大升级）。
 *
 * <p>只负责「把章节/关卡画成游戏地图」和「点关卡回传关号」两件事：
 * 数据由 {@link ChallengeMapActivity} 从 /api/v1/challenge/map 解析后传进来，
 * 点击后的跳转/Toast 也仍在 Activity 里，判分与数据逻辑一行不动。
 *
 * <p>这一版把原来的简单连线升级成「林间爬藤闯关图」：蜿蜒向上的泥土/石板道路、
 * 两侧藤蔓草丛与装饰树、顶部云朵山丘、沿路前进箭头、更好的关卡路标（通关⭐ / 当前呼吸 /
 * 未解锁🔒 / Boss🏰👑）。所有涂色仍只来自 {@link ChapterTheme} 的
 * gameMain/gameAccent/gameBg/gameInk/effectiveIndex 与 KidsUi 既有常量（用 mix 派生中间色，
 * 不另造主题色常量）；宽屏宽度由外层 KidsUi.adaptiveFrame 限制，
 * 节点位置只按自身宽度计算，没有固定像素宽。
 */
public final class GameMapView extends View {

    /** 点击已解锁关卡：把关号回传给 Activity，沿用原来的跳转代码。 */
    public interface OnLevelClickListener {
        void onLevelClick(int levelNo);
    }

    /** 与 ChapterTheme.SKIN_NAMES 顺序一致：森林/星际/海洋/古城/霓虹。 */
    private static final String[] EMOJIS = {"🌲", "🪐", "🌊", "🏰", "🌃"};
    /** 蜿蜒路径的横向摆动比例，让节点左右蛇形排布。 */
    private static final float[] WAVE = {-0.85f, 0f, 0.85f, 0f, -0.85f};

    private static final class Level {
        int no;
        int stars;
        boolean locked;
        boolean boss;
        boolean current;
        float x, y, r;
    }

    private static final class Chapter {
        int index;
        String name;
        int skinIndex;
        int main, accent, bg, ink;
        boolean progress;
        float x, y, r;
        float top, bottom;
        final ArrayList<Level> levels = new ArrayList<>();
    }

    private final Context ctx;
    private final ArrayList<Chapter> chapters = new ArrayList<>();
    private final OnLevelClickListener listener;

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint roadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint skyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path roadPath = new Path();
    private final PathMeasure roadMeasure = new PathMeasure();
    private final RectF unitRect = new RectF();

    private boolean hasCurrent;
    private int measuredW;

    /** 当前关的呼吸感：只 invalidate + 时间正弦，不引任何新依赖；关动画时自动停。 */
    private final Runnable pulse = new Runnable() {
        @Override
        public void run() {
            if (hasCurrent && !KidsUi.reduceMotion(ctx)) {
                invalidate();
                postDelayed(this, 70);
            }
        }
    };

    public GameMapView(Context context, JSONArray data, OnLevelClickListener l) {
        super(context);
        this.ctx = context;
        this.listener = l;
        setClickable(true);
        parseChapters(data);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        roadPaint.setStyle(Paint.Style.STROKE);
        roadPaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        roadPaint.setStrokeJoin(Paint.Join.ROUND);
        ringPaint.setStyle(Paint.Style.STROKE);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    // ── 数据：只读 JSON，不改任何判分/数据逻辑 ────────────────
    private void parseChapters(JSONArray arr) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject ch = arr.optJSONObject(i);
            if (ch == null) {
                continue;
            }
            int index = i + 1;
            // 服务端章节对象没有 no 字段，这里造一个只供 ChapterTheme 取肤色的壳；
            // 用户选了皮肤就全局生效，没选(-1)则按章节号取模，行为与 ChapterTheme 一致。
            JSONObject skin = new JSONObject();
            try {
                skin.put("no", index);
            } catch (Throwable ignored) {
            }
            Chapter c = new Chapter();
            c.index = index;
            c.name = ch.optString("name", "第 " + index + " 章");
            c.skinIndex = ChapterTheme.effectiveIndex(ctx, skin);
            c.main = ChapterTheme.gameMain(ctx, skin);
            c.accent = ChapterTheme.gameAccent(ctx, skin);
            c.bg = ChapterTheme.gameBg(ctx, skin);
            c.ink = ChapterTheme.gameInk(ctx, skin);

            JSONArray lvs = ch.optJSONArray("levels");
            if (lvs != null) {
                for (int j = 0; j < lvs.length(); j++) {
                    JSONObject lv = lvs.optJSONObject(j);
                    if (lv == null) {
                        continue;
                    }
                    Level n = new Level();
                    n.no = lv.optInt("no", 1);
                    n.stars = lv.optInt("stars", 0);
                    n.locked = lv.optBoolean("locked", false);
                    n.boss = lv.optBoolean("is_boss", false);
                    n.current = lv.optBoolean("current", false);
                    if (n.stars > 0) {
                        c.progress = true;
                    }
                    if (n.current && !n.locked) {
                        hasCurrent = true;
                    }
                    c.levels.add(n);
                }
            }
            chapters.add(c);
        }
    }

    // ── 布局：节点坐标只按自身宽度算，宽屏由 adaptiveFrame 限宽 ──
    private float layoutNodes(float w) {
        float pad = KidsUi.dp(ctx, 22);
        float chapterR = KidsUi.dp(ctx, 38);
        float levelR = KidsUi.dp(ctx, 27);
        float amp = Math.min(w * 0.27f, KidsUi.dp(ctx, 104));
        float y = pad;
        for (Chapter c : chapters) {
            c.top = y;
            c.r = chapterR;
            c.x = w / 2f;
            c.y = y + chapterR;
            y = c.y + chapterR + KidsUi.dp(ctx, 8) + KidsUi.dp(ctx, 26); // 章节名一行

            for (int i = 0; i < c.levels.size(); i++) {
                Level lv = c.levels.get(i);
                lv.r = levelR;
                lv.x = w / 2f + amp * WAVE[i % WAVE.length];
                lv.y = y + levelR;
                y += KidsUi.dp(ctx, 92);
            }
            float lastY = c.levels.isEmpty() ? c.y : c.levels.get(c.levels.size() - 1).y;
            c.bottom = lastY + levelR;
            y = c.bottom + KidsUi.dp(ctx, 34);
        }
        buildRoadPath();
        return y + pad;
    }

    /** 一条贯穿全部章节/关卡节点的贝塞尔「爬藤路」，绘制与点击共用同一份节点坐标。 */
    private void buildRoadPath() {
        roadPath.reset();
        if (chapters.isEmpty()) {
            roadMeasure.setPath(roadPath, false);
            return;
        }
        Chapter first = chapters.get(0);
        float px = first.x;
        float py = first.y + first.r;
        roadPath.moveTo(px, py);
        for (Chapter c : chapters) {
            for (Level lv : c.levels) {
                float my = (py + lv.y) / 2f;
                roadPath.cubicTo(px, my, lv.x, my, lv.x, lv.y);
                px = lv.x;
                py = lv.y;
            }
            if (c.levels.isEmpty()) {
                continue;
            }
            int idx = chapters.indexOf(c);
            if (idx + 1 < chapters.size()) {
                Chapter next = chapters.get(idx + 1);
                float my = (py + next.y) / 2f;
                roadPath.cubicTo(px, my, next.x, my, next.x, next.y);
                px = next.x;
                py = next.y;
            }
        }
        roadMeasure.setPath(roadPath, false);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED || w <= 0) {
            w = KidsUi.adaptiveWidth(ctx);
        }
        measuredW = w;
        setMeasuredDimension(w, (int) Math.ceil(layoutNodes(w)));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (hasCurrent && !KidsUi.reduceMotion(ctx)) {
            removeCallbacks(pulse);
            post(pulse);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(pulse);
        super.onDetachedFromWindow();
    }

    // ── 绘制 ──────────────────────────────────────────────
    @Override
    protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0 || chapters.isEmpty()) {
            return;
        }
        if (measuredW != (int) w) {
            measuredW = (int) w;
            layoutNodes(w);
        }
        float pad = KidsUi.dp(ctx, 22);
        Chapter c0 = chapters.get(0);

        // 1) 天空渐变打底（复用章节背景色 + KidsUi 既有天空色，无新主题常量）
        skyPaint.setStyle(Paint.Style.FILL);
        skyPaint.setShader(new LinearGradient(0, 0, 0, h,
                mix(c0.bg, KidsUi.SKY_TOP, 0.38f),
                mix(c0.bg, KidsUi.SKY_BOTTOM, 0.55f), Shader.TileMode.CLAMP));
        unitRect.set(0, 0, w, h);
        cv.drawRoundRect(unitRect, KidsUi.dp(ctx, 26), KidsUi.dp(ctx, 26), skyPaint);
        skyPaint.setShader(null);

        // 2) 每章一块淡色「草地平台」，像解锁的新地图区
        for (Chapter c : chapters) {
            unitRect.set(pad * 0.4f, c.top - KidsUi.dp(ctx, 6),
                    w - pad * 0.4f, c.bottom + KidsUi.dp(ctx, 6));
            fillPaint.setShader(null);
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(alpha(mix(c.accent, Color.WHITE, 0.55f), 0x88));
            cv.drawRoundRect(unitRect, KidsUi.dp(ctx, 20), KidsUi.dp(ctx, 20), fillPaint);
            ringPaint.setColor(alpha(c.main, 0x55));
            ringPaint.setStrokeWidth(KidsUi.dpf(ctx, 1.5f));
            cv.drawRoundRect(unitRect, KidsUi.dp(ctx, 20), KidsUi.dp(ctx, 20), ringPaint);
        }

        // 3) 顶部山丘轮廓 + 云朵 + 小太阳
        drawHills(cv, c0, w);
        drawSun(cv, c0, w);
        drawClouds(cv, w);

        // 4) 蜿蜒向上的泥土/石板路 + 两侧藤蔓 + 前进箭头
        drawRoad(cv, c0, h);
        drawVines(cv, c0);
        drawArrows(cv, c0);

        // 5) 路两旁的装饰树与草丛（树用 gameAccent/gameBg 系派生色）
        for (Chapter c : chapters) {
            drawTrees(cv, c, w);
        }

        // 6) 章节节点 + 章节名
        for (Chapter c : chapters) {
            drawChapterNode(cv, c);
        }

        // 7) 关卡路标：灰锁 / Boss🏰👑 / 当前呼吸高亮 / 已过亮色⭐N
        boolean reduce = KidsUi.reduceMotion(ctx);
        long now = System.currentTimeMillis();
        for (Chapter c : chapters) {
            for (Level lv : c.levels) {
                drawLevelNode(cv, c, lv, now, reduce);
            }
        }
    }

    /** 顶部两层圆润山丘，半透明让天空透出来。 */
    private void drawHills(Canvas cv, Chapter c, float w) {
        float base = KidsUi.dp(ctx, 132);
        Path hill = new Path();
        hill.moveTo(0, base);
        hill.quadTo(w * 0.24f, base - KidsUi.dp(ctx, 52), w * 0.52f, base - KidsUi.dp(ctx, 8));
        hill.quadTo(w * 0.78f, base + KidsUi.dp(ctx, 22), w, base - KidsUi.dp(ctx, 26));
        hill.lineTo(w, 0);
        hill.lineTo(0, 0);
        hill.close();
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(alpha(mix(c.accent, c.main, 0.18f), 0x77));
        cv.drawPath(hill, fillPaint);

        Path hill2 = new Path();
        float b2 = base + KidsUi.dp(ctx, 30);
        hill2.moveTo(0, b2);
        hill2.quadTo(w * 0.30f, b2 - KidsUi.dp(ctx, 34), w * 0.58f, b2 + KidsUi.dp(ctx, 6));
        hill2.quadTo(w * 0.82f, b2 + KidsUi.dp(ctx, 30), w, b2 + KidsUi.dp(ctx, 2));
        hill2.lineTo(w, 0);
        hill2.lineTo(0, 0);
        hill2.close();
        fillPaint.setColor(alpha(mix(c.accent, Color.WHITE, 0.25f), 0x66));
        cv.drawPath(hill2, fillPaint);
    }

    /** 右上角小太阳：圆 + 八条光芒，颜色取 KidsUi.STAR（既有常量）。 */
    private void drawSun(Canvas cv, Chapter c, float w) {
        float sx = w * 0.88f;
        float sy = KidsUi.dp(ctx, 40);
        float sr = KidsUi.dp(ctx, 11);
        linePaint.setPathEffect(null);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(KidsUi.dpf(ctx, 2.5f));
        linePaint.setColor(alpha(KidsUi.STAR, 0xAA));
        for (int i = 0; i < 8; i++) {
            double a = Math.toRadians(i * 45);
            cv.drawLine((float) (sx + Math.cos(a) * sr * 1.5), (float) (sy + Math.sin(a) * sr * 1.5),
                    (float) (sx + Math.cos(a) * sr * 2.1), (float) (sy + Math.sin(a) * sr * 2.1), linePaint);
        }
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(alpha(KidsUi.STAR, 0xCC));
        cv.drawCircle(sx, sy, sr, fillPaint);
        fillPaint.setColor(alpha(Color.WHITE, 0x66));
        cv.drawCircle(sx, sy, sr * 0.55f, fillPaint);
    }

    private void drawClouds(Canvas cv, float w) {
        cloud(cv, w * 0.18f, KidsUi.dp(ctx, 34), KidsUi.dp(ctx, 18), alpha(Color.WHITE, 0xC8));
        cloud(cv, w * 0.76f, KidsUi.dp(ctx, 70), KidsUi.dp(ctx, 13), alpha(Color.WHITE, 0x9A));
        cloud(cv, w * 0.48f, KidsUi.dp(ctx, 18), KidsUi.dp(ctx, 10), alpha(Color.WHITE, 0x70));
    }

    /** 用几块圆 + 圆角矩形拼出云朵，比 emoji 在各机型上更稳。 */
    private void cloud(Canvas cv, float cx, float cy, float s, int color) {
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(color);
        cv.drawCircle(cx - s * 0.55f, cy + s * 0.10f, s * 0.42f, fillPaint);
        cv.drawCircle(cx + s * 0.55f, cy + s * 0.12f, s * 0.46f, fillPaint);
        cv.drawCircle(cx, cy - s * 0.28f, s * 0.52f, fillPaint);
        unitRect.set(cx - s, cy - s * 0.05f, cx + s, cy + s * 0.44f);
        cv.drawRoundRect(unitRect, s * 0.22f, s * 0.22f, fillPaint);
    }

    /** 粗圆角描边道路：外层藤蔓光晕 + 泥土/石板渐变主体 + 中间虚线踏板。 */
    private void drawRoad(Canvas cv, Chapter c, float h) {
        // 外层绿意（藤蔓底）
        linePaint.setPathEffect(null);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(KidsUi.dp(ctx, 30));
        linePaint.setColor(alpha(mix(c.accent, c.main, 0.30f), 0x5E));
        cv.drawPath(roadPath, linePaint);

        // 主体：上石板、下泥土，竖向渐变
        int stone = mix(KidsUi.GEM_TODO, c.bg, 0.32f);
        int dirt = mix(KidsUi.CTA_BOTTOM, KidsUi.PAGE, 0.60f);
        roadPaint.setShader(new LinearGradient(0, 0, 0, h, stone, dirt, Shader.TileMode.CLAMP));
        roadPaint.setStrokeWidth(KidsUi.dp(ctx, 20));
        cv.drawPath(roadPath, roadPaint);
        roadPaint.setShader(null);

        // 中间浅色虚线，像一块块踏板
        linePaint.setStrokeWidth(KidsUi.dpf(ctx, 2.5f));
        linePaint.setColor(alpha(Color.WHITE, 0x9A));
        linePaint.setPathEffect(new DashPathEffect(
                new float[]{KidsUi.dp(ctx, 9), KidsUi.dp(ctx, 9)}, 0));
        cv.drawPath(roadPath, linePaint);
        linePaint.setPathEffect(null);
    }

    /** 沿路两侧交替长出的小叶子（用 PathMeasure 的法线偏移，跟着路的弯走）。 */
    private void drawVines(Canvas cv, Chapter c) {
        float len = roadMeasure.getLength();
        if (len <= 0) {
            return;
        }
        float step = KidsUi.dp(ctx, 26);
        float[] pos = new float[2];
        float[] tan = new float[2];
        float lx = KidsUi.dp(ctx, 6);
        float ly = KidsUi.dp(ctx, 3);
        unitRect.set(-lx, -ly, lx, ly);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(alpha(mix(c.main, c.accent, 0.55f), 0xCC));
        for (float d = step * 0.5f; d < len; d += step) {
            roadMeasure.getPosTan(d, pos, tan);
            float n = (float) Math.sqrt(tan[0] * tan[0] + tan[1] * tan[1]);
            if (n < 0.001f) {
                continue;
            }
            float nx = -tan[1] / n;
            float ny = tan[0] / n;
            float ang = (float) Math.atan2(tan[1], tan[0]) * 180f / (float) Math.PI;
            float off = KidsUi.dp(ctx, 13);
            for (int side = -1; side <= 1; side += 2) {
                cv.save();
                cv.translate(pos[0] + nx * off * side, pos[1] + ny * off * side);
                cv.rotate(ang + side * 45f);
                cv.drawOval(unitRect, fillPaint);
                cv.restore();
            }
        }
    }

    /** 沿路的小箭头，指出「下一关」的前进方向。 */
    private void drawArrows(Canvas cv, Chapter c) {
        float len = roadMeasure.getLength();
        float step = KidsUi.dp(ctx, 82);
        if (len < step) {
            return;
        }
        float[] pos = new float[2];
        float[] tan = new float[2];
        linePaint.setPathEffect(null);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(KidsUi.dpf(ctx, 3));
        linePaint.setColor(alpha(c.main, 0x88));
        float s = KidsUi.dp(ctx, 7);
        for (float d = step * 0.6f; d < len - step * 0.3f; d += step) {
            roadMeasure.getPosTan(d, pos, tan);
            float ang = (float) Math.atan2(tan[1], tan[0]) * 180f / (float) Math.PI;
            cv.save();
            cv.translate(pos[0], pos[1]);
            cv.rotate(ang);
            cv.drawLine(-s, -s, 0, 0, linePaint);
            cv.drawLine(-s, s, 0, 0, linePaint);
            cv.restore();
        }
    }

    /** 每关左右交替种一棵树 + 对面一小丛灌木，做出「爬树闯关 / 林间小路」的感觉。 */
    private void drawTrees(Canvas cv, Chapter c, float w) {
        float pad = KidsUi.dp(ctx, 22);
        float treeR = KidsUi.dp(ctx, 16);
        float leftX = pad * 1.1f + treeR;
        float rightX = w - pad * 1.1f - treeR;
        tree(cv, rightX, c.y + KidsUi.dp(ctx, 8), treeR * 1.1f, c);
        for (int i = 0; i < c.levels.size(); i++) {
            Level lv = c.levels.get(i);
            float ty = lv.y + KidsUi.dp(ctx, 46);
            float r = treeR * (i % 3 == 0 ? 1.12f : 0.88f);
            if (i % 2 == 0) {
                tree(cv, leftX, ty, r, c);
                bush(cv, rightX, ty + KidsUi.dp(ctx, 18), treeR * 0.62f, c);
            } else {
                tree(cv, rightX, ty, r, c);
                bush(cv, leftX, ty + KidsUi.dp(ctx, 18), treeR * 0.62f, c);
            }
        }
    }

    private void tree(Canvas cv, float x, float y, float r, Chapter c) {
        // 树干：泥土色与章节主色的混合
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(mix(KidsUi.CTA_BOTTOM, c.main, 0.35f));
        unitRect.set(x - r * 0.16f, y, x + r * 0.16f, y + r * 0.85f);
        cv.drawRoundRect(unitRect, r * 0.10f, r * 0.10f, fillPaint);
        // 树冠：gameAccent / gameMain 派生的绿意圆团
        int leaf = mix(c.main, c.accent, 0.45f);
        fillPaint.setColor(alpha(leaf, 0xE6));
        cv.drawCircle(x, y - r * 0.15f, r * 0.72f, fillPaint);
        cv.drawCircle(x - r * 0.50f, y + r * 0.18f, r * 0.55f, fillPaint);
        cv.drawCircle(x + r * 0.50f, y + r * 0.18f, r * 0.55f, fillPaint);
        fillPaint.setColor(alpha(mix(leaf, Color.WHITE, 0.28f), 0x99));
        cv.drawCircle(x - r * 0.20f, y - r * 0.42f, r * 0.30f, fillPaint);
    }

    private void bush(Canvas cv, float x, float y, float r, Chapter c) {
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(alpha(mix(c.accent, c.main, 0.40f), 0xCC));
        cv.drawCircle(x - r * 0.5f, y, r * 0.7f, fillPaint);
        cv.drawCircle(x + r * 0.5f, y, r * 0.7f, fillPaint);
        cv.drawCircle(x, y - r * 0.35f, r * 0.8f, fillPaint);
        // 草丛尖
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(KidsUi.dpf(ctx, 2));
        linePaint.setColor(alpha(c.main, 0x99));
        cv.drawLine(x - r * 0.3f, y, x - r * 0.5f, y - r * 0.5f, linePaint);
        cv.drawLine(x + r * 0.3f, y, x + r * 0.5f, y - r * 0.6f, linePaint);
    }

    /** 章节起点做成带小旗子的圆形路牌。 */
    private void drawChapterNode(Canvas cv, Chapter c) {
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(c.accent);
        cv.drawCircle(c.x, c.y, c.r, fillPaint);
        ringPaint.setColor(c.main);
        ringPaint.setStrokeWidth(KidsUi.dp(ctx, 4));
        cv.drawCircle(c.x, c.y, c.r - KidsUi.dp(ctx, 2), ringPaint);
        // 小旗子
        float fx = c.x + c.r * 0.62f;
        float fy = c.y - c.r * 0.82f;
        linePaint.setPathEffect(null);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(KidsUi.dpf(ctx, 2.5f));
        linePaint.setColor(c.main);
        cv.drawLine(fx, fy, fx, fy - KidsUi.dp(ctx, 14), linePaint);
        Path flag = new Path();
        flag.moveTo(fx, fy - KidsUi.dp(ctx, 14));
        flag.lineTo(fx + KidsUi.dp(ctx, 14), fy - KidsUi.dp(ctx, 10));
        flag.lineTo(fx, fy - KidsUi.dp(ctx, 6));
        flag.close();
        fillPaint.setColor(KidsUi.CTA_POP);
        cv.drawPath(flag, fillPaint);
        text(cv, emojiAt(c), c.x, c.y, c.r * 0.95f, c.ink);
        text(cv, c.name + (c.progress ? "  ✨" : ""), c.x,
                c.y + c.r + KidsUi.dp(ctx, 18), KidsUi.dp(ctx, 15), c.main);
    }

    /** 单个关卡路标：灰锁 / Boss🏰👑 / 当前呼吸高亮 / 已过亮色⭐N。 */
    private void drawLevelNode(Canvas cv, Chapter c, Level lv, long now, boolean reduce) {
        int bg;
        int stroke;
        int fg;
        if (lv.locked) {
            bg = c.bg;
            stroke = KidsUi.MUTED;
            fg = KidsUi.MUTED;
        } else if (lv.boss) {
            bg = KidsUi.CTA_TOP;   // 沿用既有 Boss 橙底，白字达标
            stroke = KidsUi.CTA_POP;
            fg = Color.WHITE;
        } else if (lv.current) {
            bg = c.main;
            stroke = Color.WHITE;
            fg = Color.WHITE;
        } else {
            bg = mix(c.main, Color.WHITE, 0.12f);  // 已通关：亮色
            stroke = c.main;
            fg = Color.WHITE;
        }

        float r = lv.r;
        if (lv.current && !lv.locked) {
            // 关动画时 s 固定为终态，仍保留高亮光晕但不闪
            float s = reduce ? 1f : 0.5f + 0.5f * (float) Math.sin(now / 380.0);
            r = lv.r * (1f + 0.10f * s);
            ringPaint.setColor(alpha(c.main, 0x22 + (int) (0x30 * s)));
            ringPaint.setStrokeWidth(KidsUi.dp(ctx, 10));
            cv.drawCircle(lv.x, lv.y, r + KidsUi.dp(ctx, 10) + KidsUi.dp(ctx, 6) * s, ringPaint);
            ringPaint.setColor(alpha(c.main, 0x66));
            ringPaint.setStrokeWidth(KidsUi.dp(ctx, 4));
            cv.drawCircle(lv.x, lv.y, r + KidsUi.dp(ctx, 5), ringPaint);
        }
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(bg);
        cv.drawCircle(lv.x, lv.y, r, fillPaint);
        ringPaint.setColor(stroke);
        ringPaint.setStrokeWidth(KidsUi.dp(ctx, 3));
        cv.drawCircle(lv.x, lv.y, r - KidsUi.dpf(ctx, 1.5f), ringPaint);

        String icon = lv.locked ? "🔒"
                : (lv.boss ? "🏰" : (lv.current ? "▶" : String.valueOf(lv.no)));
        text(cv, icon, lv.x, lv.y, KidsUi.dp(ctx, 22), fg);
        if (lv.boss) {
            text(cv, "👑", lv.x + r * 0.72f, lv.y - r * 0.72f,
                    KidsUi.dp(ctx, 16), KidsUi.STAR);
            text(cv, "BOSS", lv.x, lv.y + r + KidsUi.dp(ctx, 14),
                    KidsUi.dp(ctx, 11), KidsUi.CTA_TOP);
        } else if (lv.current && !lv.locked) {
            text(cv, "当前", lv.x, lv.y + r + KidsUi.dp(ctx, 14),
                    KidsUi.dp(ctx, 12), c.main);
        } else if (lv.stars > 0) {
            text(cv, "⭐" + lv.stars, lv.x, lv.y + r + KidsUi.dp(ctx, 14),
                    KidsUi.dp(ctx, 12), KidsUi.OK_TXT);
        } else if (!lv.locked) {
            text(cv, "未通关", lv.x, lv.y + r + KidsUi.dp(ctx, 14),
                    KidsUi.dp(ctx, 11), KidsUi.MUTED);
        }
    }

    private String emojiAt(Chapter c) {
        return EMOJIS[c.skinIndex % EMOJIS.length];
    }

    private void text(Canvas cv, String s, float x, float centerY, float size, int color) {
        textPaint.setTextSize(size);
        textPaint.setColor(color);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        cv.drawText(s, x, centerY - (fm.ascent + fm.descent) / 2f, textPaint);
    }

    private static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /** 从既有主题色 / KidsUi 色板派生中间色，不新增任何主题色常量。 */
    private static int mix(int a, int b, float t) {
        if (t <= 0f) {
            return a;
        }
        if (t >= 1f) {
            return b;
        }
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    // ── 点击：只回传关号，跳转逻辑仍在 Activity ────────────────
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() != MotionEvent.ACTION_UP) {
            return true;
        }
        float x = ev.getX();
        float y = ev.getY();
        Level hit = null;
        float best = Float.MAX_VALUE;
        for (Chapter c : chapters) {
            for (Level lv : c.levels) {
                if (lv.locked) {
                    continue;
                }
                float dx = lv.x - x;
                float dy = lv.y - y;
                float d = dx * dx + dy * dy;
                // 4.4.10：热区与绘制圆心一致，但对齐 Android 无障碍最小触控目标 48dp。
                // 原先 lv.r(27dp)*1.14+8dp ≈ 39dp 半径，真机走查时手指多次点不中「当前关」
                // 的大播放按钮（按钮画得比 lv.r 大、且呼吸到 1.10x）。热区放大到至少 56dp
                // 半径，并对「当前可闯的下一关」再放宽，孩子点整块发光区域都能进。
                float reach = Math.max(KidsUi.dp(ctx, 56), lv.r * 1.5f + KidsUi.dp(ctx, 16));
                if (lv.current && !lv.locked) {
                    reach = Math.max(reach, KidsUi.dp(ctx, 72));
                }
                if (d <= reach * reach && d < best) {
                    best = d;
                    hit = lv;
                }
            }
        }
        if (hit != null && listener != null) {
            listener.onLevelClick(hit.no);
        }
        return true;
    }
}
