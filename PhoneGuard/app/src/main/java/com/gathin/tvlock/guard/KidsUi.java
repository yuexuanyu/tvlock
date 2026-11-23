package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 儿童端专属设计系统（2.9.68）。
 *
 * <p>为什么不直接改 {@link Ui}：家长端有 125 处引用，改 token 会把家长端一起染色，
 * 也失去"孩子端 vs 家长端"的区分。这里**只加不改**，家长端零影响。
 *
 * <p>配色已实测 WCAG 对比度（详见 docs/65）。核心规则：
 * 糖果色只做卡面/描边/光晕，**不承载小字**；白字只压在足够深的底色上。
 */
public final class KidsUi {

    private KidsUi() {
    }

    // ── 背景 ──────────────────────────────────────────────
    public static final int SKY_TOP = Color.parseColor("#8ED0FF");
    public static final int SKY_BOTTOM = Color.parseColor("#D6EEFF");
    public static final int PAGE = Color.parseColor("#FFF6E5");

    // ── 文字 ──────────────────────────────────────────────
    /** 10.87:1 on 白，AAA。 */
    public static final int INK = Color.parseColor("#1F3B73");
    /** 5.35:1 on 白，AA。 */
    public static final int MUTED = Color.parseColor("#5B6B8C");
    /** 4.75:1 on #EAF2FF。 */
    public static final int MUTED_ON_SOFT = Color.parseColor("#5B6B8C");

    // ── 糖果色（只做底/描边/装饰）──────────────────────────
    public static final int CANDY_BLUE = Color.parseColor("#7C4DFF");   // 白字 4.81
    public static final int CANDY_PINK = Color.parseColor("#C2185B");   // 白字 5.87
    public static final int CANDY_TEAL = Color.parseColor("#0B6B4F");   // 白字 6.50

    // ── CTA（白字必须 ≥4.5）────────────────────────────────
    public static final int CTA_TOP = Color.parseColor("#BE3A0F");      // 白字 5.52
    public static final int CTA_BOTTOM = Color.parseColor("#9A3412");   // 白字 7.31
    /** 仅描边/光晕，不含文字。 */
    public static final int CTA_POP = Color.parseColor("#F26B2E");

    // ── 状态 ──────────────────────────────────────────────
    public static final int OK_TXT = Color.parseColor("#0B6B4F");       // 6.50 on 白
    public static final int OK_BG = Color.parseColor("#E2FFEE");
    public static final int BAD_TXT = Color.parseColor("#B30838");      // 6.98 on 白
    public static final int BAD_BG = Color.parseColor("#FFE3E8");

    // 2.9.70：浅色面板（错题教学区底）。INK 字 10.4:1，远超 AA。
    public static final int PANEL_BG = Color.parseColor("#FFF6E5");

    // ── 科目卡面 ──────────────────────────────────────────
    public static final int[] SUB_FACE = {
            Color.parseColor("#FFE0C2"),   // 数学 暖橙
            Color.parseColor("#D6F0FF"),   // 语文 晴蓝
            Color.parseColor("#E2FFEE")    // 英语 薄荷
    };
    public static final int[] SUB_EDGE = {
            Color.parseColor("#FFB347"),
            Color.parseColor("#7FC8F8"),
            Color.parseColor("#6BE0A8")
    };

    // ── 装饰 ──────────────────────────────────────────────
    public static final int STAR = Color.parseColor("#FFD23F");
    public static final int GEM_TODO = Color.parseColor("#CBD6E6");
    public static final int BADGE_LINE = Color.parseColor("#7A8DA9");    // 3.15:1 非文字
    public static final int[] PODIUM = {
            Color.parseColor("#F5B301"),   // 金（深字 5.87）
            Color.parseColor("#D9E3F0"),   // 银（深字 8.39）
            Color.parseColor("#F0B98A")    // 铜（深字 6.22）
    };

    public static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** float 版：绘制时常用小数（如 1.5f）。 */
    public static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    /** 系统是否关闭了动画（无障碍设置）。关闭时所有动效直接跳终态。 */
    public static boolean reduceMotion(Context c) {
        try {
            return Settings.Global.getFloat(c.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Throwable t) {
            return false;
        }
    }

    // ── 自绘壳 ────────────────────────────────────────────

    /** 自绘回调。 */
    public interface Painter {
        void paint(Canvas c, int w, int h);
    }

    /**
     * 纯 Canvas 通用壳：省掉每个自绘类都写一遍 onMeasure/onDraw。
     *
     * <p>关键：{@code setWillNotDraw(false)} —— View 默认不调用 onDraw，
     * 忘了这行就是"画了但什么都没有"。
     */
    public static View canvasView(Context ctx, int heightDp, Painter painter) {
        return new View(ctx) {
            {
                setWillNotDraw(false);
            }

            @Override
            protected void onMeasure(int wSpec, int hSpec) {
                int w = MeasureSpec.getSize(wSpec);
                int h = heightDp <= 0 ? MeasureSpec.getSize(hSpec) : dp(ctx, heightDp);
                setMeasuredDimension(w, h);
            }

            @Override
            protected void onDraw(Canvas c) {
                painter.paint(c, getWidth(), getHeight());
            }
        };
    }

    // ── 常用绘制 ──────────────────────────────────────────

    /** 五角星。filled=false 只描边（未获得的星）。 */
    public static void drawStar(Canvas c, float cx, float cy, float rOuter,
                                int color, boolean filled, float strokeDp, Context ctx) {
        Path p = new Path();
        for (int i = 0; i < 10; i++) {
            double ang = Math.toRadians(-90 + i * 36);
            float r = (i % 2 == 0) ? rOuter : rOuter * 0.45f;
            float x = cx + (float) Math.cos(ang) * r;
            float y = cy + (float) Math.sin(ang) * r;
            if (i == 0) {
                p.moveTo(x, y);
            } else {
                p.lineTo(x, y);
            }
        }
        p.close();
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (filled) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            c.drawPath(p, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dpf(ctx, strokeDp <= 0 ? 1.5f : strokeDp));
            paint.setColor(color);
            c.drawPath(p, paint);
        }
    }

    /** 环形进度（从 12 点顺时针）。返回扫过角度，便于调试。 */
    public static float drawProgressRing(Canvas c, float cx, float cy, float r,
                                         float progress, int color, float strokeDp,
                                         Context ctx) {
        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(dpf(ctx, strokeDp));
        track.setColor(0x33FFFFFF);
        c.drawCircle(cx, cy, r, track);

        Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(dpf(ctx, strokeDp));
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setColor(color);
        float sweep = 360f * Math.max(0f, Math.min(1f, progress));
        c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -90f, sweep, false, arc);
        return sweep;
    }

    // ── 控件 ──────────────────────────────────────────────

    /**
     * 超大胶囊按钮。
     *
     * <p>必须清掉 {@code minHeight/minWidth/stateListAnimator} —— 系统 Button
     * 自带最小尺寸与按下位移动画，是"按钮高度对不齐/重叠"的真正原因。
     */
    public static Button pillButton(Context ctx, String text, int heightDp,
                                    View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(20);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setPadding(dp(ctx, 24), 0, dp(ctx, 24), 0);
        int h = dp(ctx, heightDp);
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{CTA_TOP, CTA_BOTTOM});
        g.setCornerRadius(h / 2f);
        g.setStroke(dp(ctx, 3), CTA_POP);
        b.setBackground(g);
        b.setMinHeight(0);
        b.setMinWidth(0);
        b.setStateListAnimator(null);
        b.setElevation(dp(ctx, 6));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        b.setOnClickListener(l);
        return b;
    }

    /**
     * 主题化主按钮：样式与 {@link Ui#primary} 完全一致（白字、加粗、圆角、高度、
     * padding、上边距），只把底色换成调用方传入的 color。用于闯关页跟随皮肤换色。
     * 只新增，不改动任何既有控件样式。
     */
    public static Button primaryThemed(Context ctx, String text, int color,
                                       View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setBackground(Ui.round(color, Ui.R, ctx));
        b.setMinHeight(dp(ctx, 52));
        b.setPadding(dp(ctx, 16), 0, dp(ctx, 16), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 10);
        b.setLayoutParams(lp);
        return b;
    }

    /** 次要胶囊（白底描边）。 */
    public static Button softPill(Context ctx, String text, int heightDp,
                                  View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(INK);
        int h = dp(ctx, heightDp);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setCornerRadius(h / 2f);
        g.setStroke(dp(ctx, 2), BADGE_LINE);
        b.setBackground(g);
        b.setMinHeight(0);
        b.setMinWidth(0);
        b.setStateListAnimator(null);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        b.setOnClickListener(l);
        return b;
    }

    /**
     * 英雄区卡片：天空渐变 + 光晕 + 星星 + 头像。
     *
     * <p>渐变和光晕都画在静态层，**不加呼吸动画**（那是首页最贵的 60fps 开销）。
     */
    public static FrameLayout heroCard(Context ctx, String emoji, String name,
                                       String subtitle, int heights) {
        FrameLayout root = new FrameLayout(ctx);
        View bg = canvasView(ctx, heights, (c, w, h) -> {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            // 天空渐变
            p.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                    SKY_TOP, SKY_BOTTOM, Shader.TileMode.CLAMP));
            c.drawRoundRect(new RectF(0, 0, w, h), dp(ctx, 28), dp(ctx, 28), p);
            // 右上光晕
            p.setShader(new RadialGradient(w * 0.82f, h * 0.18f, h * 0.9f,
                    new int[]{0x55FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRoundRect(new RectF(0, 0, w, h), dp(ctx, 28), dp(ctx, 28), p);
            p.setShader(null);
            // 装饰星星
            drawStar(c, w * 0.86f, h * 0.30f, dp(ctx, 7), STAR, true, 0, ctx);
            drawStar(c, w * 0.76f, h * 0.62f, dp(ctx, 5), STAR, true, 0, ctx);
            drawStar(c, w * 0.92f, h * 0.72f, dp(ctx, 4), 0x99FFD23F, true, 0, ctx);
        });
        root.addView(bg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(ctx, 20), dp(ctx, 18), dp(ctx, 20), dp(ctx, 18));

        TextView ic = new TextView(ctx);
        ic.setText(emoji);
        ic.setTextSize(34);
        col.addView(ic);

        TextView nm = new TextView(ctx);
        nm.setText(name);
        nm.setTextSize(23);
        nm.setTypeface(Typeface.DEFAULT_BOLD);
        nm.setTextColor(Color.WHITE);
        nm.setShadowLayer(dp(ctx, 1), 0, dp(ctx, 1), 0x55000000);
        col.addView(nm);

        TextView sub = new TextView(ctx);
        sub.setText(subtitle);
        sub.setTextSize(14);
        sub.setTextColor(0xEEFFFFFF);
        col.addView(sub);

        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return root;
    }

    /**
     * 悬浮数据条（压在英雄区下沿）。
     */
    public static LinearLayout statStrip(Context ctx, String[][] items) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setCornerRadius(dp(ctx, 20));
        row.setBackground(g);
        row.setElevation(dp(ctx, 6));
        row.setPadding(dp(ctx, 8), dp(ctx, 12), dp(ctx, 8), dp(ctx, 12));
        for (String[] it : items) {
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            TextView num = new TextView(ctx);
            num.setText(it[0]);
            num.setTextSize(20);
            num.setTypeface(Typeface.DEFAULT_BOLD);
            num.setTextColor(INK);
            num.setGravity(Gravity.CENTER);
            col.addView(num);
            TextView lab = new TextView(ctx);
            lab.setText(it[1]);
            lab.setTextSize(12);
            lab.setTextColor(MUTED);
            lab.setGravity(Gravity.CENTER);
            col.addView(lab);
            row.addView(col, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return row;
    }

    /**
     * 彩色科目卡（不是 Button —— 用 FrameLayout 保证高度不被系统最小尺寸干扰）。
     */
    public static View subjectCard(Context ctx, int idx, String emoji, String title,
                                   boolean selected, int heightDp,
                                   View.OnClickListener l) {
        FrameLayout f = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SUB_FACE[idx % SUB_FACE.length]);
        bg.setCornerRadius(dp(ctx, 24));
        bg.setStroke(dp(ctx, selected ? 3 : 1),
                selected ? INK : SUB_EDGE[idx % SUB_EDGE.length]);
        f.setBackground(bg);
        f.setClickable(true);
        f.setFocusable(true);
        f.setContentDescription(title + (selected ? "，已选中" : ""));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        TextView ic = new TextView(ctx);
        ic.setText(emoji);
        ic.setTextSize(26);
        ic.setGravity(Gravity.CENTER);
        col.addView(ic);
        TextView tx = new TextView(ctx);
        tx.setText(title);
        tx.setTextSize(15);
        tx.setTypeface(Typeface.DEFAULT_BOLD);
        tx.setTextColor(INK);           // 8.64:1 起，实测达标
        tx.setGravity(Gravity.CENTER);
        col.addView(tx);
        f.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (selected) {
            // 右上角选中勾（Canvas 画）
            View check = canvasView(ctx, 22, (c, w, h) -> {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(INK);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(w / 2f, h / 2f, w / 2f - dp(ctx, 1), p);
                p.setColor(Color.WHITE);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dpf(ctx, 2.5f));
                p.setStrokeCap(Paint.Cap.ROUND);
                Path path = new Path();
                path.moveTo(w * 0.28f, h * 0.52f);
                path.lineTo(w * 0.44f, h * 0.68f);
                path.lineTo(w * 0.74f, h * 0.34f);
                c.drawPath(path, p);
            });
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                    dp(ctx, 22), dp(ctx, 22), Gravity.END | Gravity.TOP);
            cp.setMargins(0, dp(ctx, 8), dp(ctx, 8), 0);
            f.addView(check, cp);
        }
        f.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(ctx, heightDp), 1f);
        f.setLayoutParams(lp);
        return f;
    }

    /** 宝石进度点：当前题放大 + 深色描边（菱形比圆更像游戏道具）。 */
    public static View gemProgress(Context ctx, int total, int current) {
        final int tot = Math.max(1, total);
        return canvasView(ctx, 26, (c, w, h) -> {
            float gap = dp(ctx, 10);
            float r = dp(ctx, 5);
            float totalW = tot * r * 2 + (tot - 1) * gap;
            float x = (w - totalW) / 2f + r;
            float cy = h / 2f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (int i = 0; i < tot; i++, x += r * 2 + gap) {
                boolean now = i == current;
                boolean done = i < current;
                float rr = now ? r * 1.6f : r;
                Path path = new Path();
                path.moveTo(x, cy - rr);
                path.lineTo(x + rr, cy);
                path.lineTo(x, cy + rr);
                path.lineTo(x - rr, cy);
                path.close();
                p.setStyle(Paint.Style.FILL);
                p.setColor(now ? STAR : (done ? OK_TXT : GEM_TODO));
                c.drawPath(path, p);
                if (now) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dpf(ctx, 1.5f));
                    p.setColor(INK);
                    c.drawPath(path, p);
                }
            }
        });
    }

    /** 名次徽章：前 3 名金银铜，其余中性描边。 */
    public static View rankBadge(Context ctx, int rank, int sizeDp) {
        return canvasView(ctx, sizeDp, (c, w, h) -> {
            float cx = w / 2f, cy = h / 2f, r = w / 2f - dpf(ctx, 1.5f);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
            txt.setTypeface(Typeface.DEFAULT_BOLD);
            txt.setTextAlign(Paint.Align.CENTER);
            if (rank >= 1 && rank <= 3) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(PODIUM[rank - 1]);
                c.drawCircle(cx, cy, r, p);
                txt.setColor(INK);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dpf(ctx, 1.5f));
                p.setColor(BADGE_LINE);
                c.drawCircle(cx, cy, r, p);
                txt.setColor(MUTED);
            }
            txt.setTextSize(dp(ctx, rank < 100 ? 14 : 11));
            Paint.FontMetrics fm = txt.getFontMetrics();
            c.drawText(String.valueOf(rank), cx, cy - (fm.ascent + fm.descent) / 2f, txt);
        });
    }

    /** 星级条：点亮 filled 颗，其余描边。 */
    public static View starRow(Context ctx, int got, int total) {
        final int g = Math.max(0, got), t = Math.max(1, total);
        return canvasView(ctx, 30, (c, w, h) -> {
            float size = dp(ctx, 11);
            float gap = dp(ctx, 6);
            float totalW = t * size * 2 + (t - 1) * gap;
            float x = (w - totalW) / 2f + size;
            for (int i = 0; i < t; i++, x += size * 2 + gap) {
                drawStar(c, x, h / 2f, size, i < g ? STAR : BADGE_LINE, i < g, 1.5f, ctx);
            }
        });
    }

    /** 答错抖动（不含爆炸，避免惩罚感）。 */
    /**
     * 3.9.33：平板/横屏自适应限宽。
     *
     * <p>手机竖屏铺满；平板或横屏时，如果内容仍然铺满整横屏，一行会长到
     * 1000dp 以上，孩子读一行要横着扫半天。这里把内容限制在一个舒适的
     * 阅读宽度并居中——竖屏手机不受影响（可用宽度本来就不超过上限）。
     */
    public static int adaptiveWidth(Context ctx) {
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        float density = ctx.getResources().getDisplayMetrics().density;
        int maxDp = isWide(ctx) ? 640 : 100000;
        int limit = (int) (maxDp * density);
        return Math.min(w, limit);
    }

    /** 当前是否处于「平板或横屏」——决定要不要限宽。 */
    public static boolean isWide(Context ctx) {
        try {
            int wDp = (int) (ctx.getResources().getDisplayMetrics().widthPixels
                    / ctx.getResources().getDisplayMetrics().density);
            return wDp >= 600;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 给根容器套一层居中限宽，返回应被 setContentView 的 FrameLayout。 */
    public static FrameLayout adaptiveFrame(Context ctx, View content) {
        FrameLayout frame = new FrameLayout(ctx);
        frame.setBackgroundColor(PAGE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                adaptiveWidth(ctx), FrameLayout.LayoutParams.MATCH_PARENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
        content.setLayoutParams(lp);
        frame.addView(content);
        return frame;
    }

    public static void shake(View v) {
        if (v == null || reduceMotion(v.getContext())) {
            return;
        }
        v.animate().cancel();
        float d = dp(v.getContext(), 8);
        v.animate().translationX(-d).setDuration(40)
                .withEndAction(() -> v.animate().translationX(d).setDuration(40)
                        .withEndAction(() -> v.animate().translationX(-d * 0.5f).setDuration(40)
                                .withEndAction(() -> v.animate().translationX(0)
                                        .setDuration(40).start()).start()).start()).start();
    }

    /** 弹跳放大（连击/答对反馈）。 */
    public static void pop(View v) {
        if (v == null || reduceMotion(v.getContext())) {
            return;
        }
        v.animate().cancel();
        v.animate().scaleX(1.3f).scaleY(1.3f).setDuration(120)
                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(160).start()).start();
    }
}
