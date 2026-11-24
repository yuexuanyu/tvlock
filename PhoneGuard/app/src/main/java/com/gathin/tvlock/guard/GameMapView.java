package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

/**
 * 森林魔法闯关地图（3.9.34）。
 *
 * <p>只负责「把章节/关卡画成游戏地图」和「点关卡回传关号」两件事：
 * 数据由 {@link ChallengeMapActivity} 从 /api/v1/challenge/map 解析后传进来，
 * 点击后的跳转/Toast 也仍在 Activity 里，判分与数据逻辑一行不动。
 *
 * <p>配色全部走 {@link ChapterTheme} 的 gameMain/gameAccent/gameBg/gameInk/effectiveIndex，
 * 本类不自带任何皮肤色常量；宽屏宽度由外层 KidsUi.adaptiveFrame 限制，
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
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linkPath = new Path();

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

            float lastY = y;
            for (int i = 0; i < c.levels.size(); i++) {
                Level lv = c.levels.get(i);
                lv.r = levelR;
                lv.x = w / 2f + amp * WAVE[i % WAVE.length];
                lv.y = y + levelR;
                y += KidsUi.dp(ctx, 92);
                lastY = lv.y;
            }
            c.bottom = lastY + levelR;
            y = c.bottom + KidsUi.dp(ctx, 34);
        }
        return y + pad;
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
        if (w <= 0) {
            return;
        }
        if (measuredW != (int) w) {
            measuredW = (int) w;
            layoutNodes(w);
        }
        float pad = KidsUi.dp(ctx, 22);

        // 1) 每章一块淡色区域，像解锁的新地图区
        for (Chapter c : chapters) {
            RectF band = new RectF(pad * 0.4f, c.top - KidsUi.dp(ctx, 6),
                    w - pad * 0.4f, c.bottom + KidsUi.dp(ctx, 6));
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(c.bg);
            cv.drawRoundRect(band, KidsUi.dp(ctx, 20), KidsUi.dp(ctx, 20), fillPaint);
            ringPaint.setColor(alpha(c.accent, 0x66));
            ringPaint.setStrokeWidth(KidsUi.dpf(ctx, 1.5f));
            cv.drawRoundRect(band, KidsUi.dp(ctx, 20), KidsUi.dp(ctx, 20), ringPaint);
        }

        // 2) 蜿蜒连线（在节点下面画）
        linePaint.setStrokeWidth(KidsUi.dp(ctx, 6));
        for (int ci = 0; ci < chapters.size(); ci++) {
            Chapter c = chapters.get(ci);
            linePaint.setColor(alpha(c.main, 0x99));
            float px = c.x;
            float py = c.y + c.r + KidsUi.dp(ctx, 8);
            for (Level lv : c.levels) {
                link(cv, px, py, lv.x, lv.y - lv.r - KidsUi.dp(ctx, 8));
                px = lv.x;
                py = lv.y + lv.r + KidsUi.dp(ctx, 8);
            }
            if (ci + 1 < chapters.size()) {
                Chapter next = chapters.get(ci + 1);
                link(cv, px, py, next.x, next.y - next.r - KidsUi.dp(ctx, 8));
            }
        }

        // 3) 章节节点 + 章节名
        for (Chapter c : chapters) {
            fillPaint.setColor(c.accent);
            cv.drawCircle(c.x, c.y, c.r, fillPaint);
            ringPaint.setColor(c.main);
            ringPaint.setStrokeWidth(KidsUi.dp(ctx, 4));
            cv.drawCircle(c.x, c.y, c.r - KidsUi.dp(ctx, 2), ringPaint);
            text(cv, emojiAt(c), c.x, c.y, c.r * 0.95f, c.ink);
            text(cv, c.name + (c.progress ? "  ✨" : ""), c.x,
                    c.y + c.r + KidsUi.dp(ctx, 18), KidsUi.dp(ctx, 15), c.main);
        }

        // 4) 关卡节点：灰锁 / Boss👑 / 当前呼吸高亮 / 已过点亮+星星
        boolean reduce = KidsUi.reduceMotion(ctx);
        long now = System.currentTimeMillis();
        for (Chapter c : chapters) {
            for (Level lv : c.levels) {
                int bg;
                int stroke;
                int fg;
                if (lv.locked) {
                    bg = c.bg;
                    stroke = KidsUi.MUTED;
                    fg = KidsUi.MUTED;
                } else if (lv.boss) {
                    bg = KidsUi.CTA_TOP;   // 沿用原地图 Boss 橙底，白字达标
                    stroke = KidsUi.CTA_TOP;
                    fg = Color.WHITE;
                } else if (lv.current) {
                    bg = c.main;
                    stroke = c.main;
                    fg = Color.WHITE;
                } else {
                    bg = c.accent;
                    stroke = c.main;
                    fg = c.ink;
                }

                float r = lv.r;
                if (lv.current && !reduce) {
                    float s = 0.5f + 0.5f * (float) Math.sin(now / 380.0);
                    r = lv.r * (1f + 0.09f * s);
                    ringPaint.setColor(alpha(c.main, 0x55));
                    ringPaint.setStrokeWidth(KidsUi.dp(ctx, 5));
                    cv.drawCircle(lv.x, lv.y, r + KidsUi.dp(ctx, 7), ringPaint);
                }
                fillPaint.setColor(bg);
                cv.drawCircle(lv.x, lv.y, r, fillPaint);
                ringPaint.setColor(stroke);
                ringPaint.setStrokeWidth(KidsUi.dp(ctx, 3));
                cv.drawCircle(lv.x, lv.y, r - KidsUi.dpf(ctx, 1.5f), ringPaint);

                String icon = lv.locked ? "🔒"
                        : (lv.boss ? "👾" : (lv.current ? "▶" : String.valueOf(lv.no)));
                text(cv, icon, lv.x, lv.y, KidsUi.dp(ctx, 22), fg);
                if (lv.boss) {
                    text(cv, "👑", lv.x + r * 0.72f, lv.y - r * 0.72f,
                            KidsUi.dp(ctx, 16), KidsUi.CTA_TOP);
                }
                if (lv.stars > 0) {
                    text(cv, "⭐" + lv.stars, lv.x, lv.y + r + KidsUi.dp(ctx, 14),
                            KidsUi.dp(ctx, 12), KidsUi.OK_TXT);
                } else if (!lv.locked) {
                    text(cv, "未通关", lv.x, lv.y + r + KidsUi.dp(ctx, 14),
                            KidsUi.dp(ctx, 11), KidsUi.MUTED);
                }
            }
        }
    }

    /** 两点之间的竖向 S 形贝塞尔：x 不同也顺滑，连成蜿蜒山路。 */
    private void link(Canvas cv, float x1, float y1, float x2, float y2) {
        float my = (y1 + y2) / 2f;
        linkPath.reset();
        linkPath.moveTo(x1, y1);
        linkPath.cubicTo(x1, my, x2, my, x2, y2);
        cv.drawPath(linkPath, linePaint);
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
                float reach = lv.r + KidsUi.dp(ctx, 10);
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
