package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathEffect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 数学动画图（服务端 anim_for 下发，与 SVG 同一数据来源）。
 *
 * <p>把服务端的 ops 按 step 累积绘制：第 i 步画所有 step <= i 的 ops，题目页显示
 * step 0（只画题图、不泄露答案），讲解页逐步揭示。所有坐标/字号都按「设计像素」
 * （320x180）先乘缩放比再落画布，view 尺寸变不拉伸变形。
 *
 * <p>支持的 op：rect{x,y,w,h,rx,fill,stroke,sw,dash}、circle{x,y,r,fill,stroke,sw}、
 * text{x,y,text,size,fill,anchor,rot}、line{x,y,x2,y2,stroke,sw,dash,arrow}。
 * 新一步的 op 做 250ms 淡入，避免整页闪变。
 */
public class MathFigureView extends View {
    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint TEXT = new Paint(Paint.ANTI_ALIAS_FLAG);

    private JSONObject anim;
    private JSONArray ops;
    private double w = 1, h = 1;
    private int step = 0;
    private double fade = 1;
    private ValueAnimator fadeAnim;

    public MathFigureView(Context ctx) { super(ctx); }

    public MathFigureView(Context ctx, AttributeSet a) { super(ctx, a); }

    public void setAnim(JSONObject anim) {
        if (fadeAnim != null) {
            fadeAnim.cancel();
            fadeAnim = null;
        }
        this.anim = anim;
        if (anim == null) {
            ops = null;
            fade = 1;
            invalidate();
            return;
        }
        this.ops = anim.optJSONArray("ops");
        this.w = Math.max(1, anim.optDouble("w", 320));
        this.h = Math.max(1, anim.optDouble("h", 180));
        this.step = 0;
        this.fade = 1;
        invalidate();
    }

    /** 切到第 step 步（累积绘制所有 step <= step 的 op）。animate=true 时新步淡入。 */
    public void setStep(int step, boolean animate) {
        if (fadeAnim != null) {
            fadeAnim.cancel();
            fadeAnim = null;
        }
        int old = this.step;
        this.step = Math.max(0, step);
        if (animate && old != this.step && ops != null && this.step > 0) {
            fadeAnim = ValueAnimator.ofFloat(0f, 1f);
            fadeAnim.setDuration(250L);
            final double base = this.fade;
            fadeAnim.addUpdateListener(v -> {
                this.fade = base + (1 - base) * (float) v.getAnimatedValue();
                invalidate();
            });
            fadeAnim.start();
        } else {
            this.fade = 1;
        }
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (fadeAnim != null) {
            fadeAnim.cancel();
            fadeAnim = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (ops == null) return;
        int vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0) return;
        double s = Math.min((double) vw / w, (double) vh / h);
        double ox = (vw - w * s) / 2.0, oy = (vh - h * s) / 2.0;

        // 画布内边留一点，保证贴近边缘的文字/线不被切掉。
        double pad = Math.max(1.0, Math.min(vw, vh) * 0.02);
        canvas.save();
        canvas.translate((float) ox, (float) oy);
        canvas.scale((float) s, (float) s);

        if (anim != null && !anim.optString("bg", "").isEmpty()) {
            PAINT.setStyle(Paint.Style.FILL_AND_STROKE);
            PAINT.setColor(color(anim.optString("bg", "#FFFFFF"), 255));
            PAINT.setStrokeWidth(0f);
            RectF b = new RectF(0, 0, (float) w, (float) h);
            canvas.drawRoundRect(b, 6, 6, PAINT);
        }

        for (int i = 0; i < ops.length(); i++) {
            JSONObject op = ops.optJSONObject(i);
            if (op == null) continue;
            int opStep = Math.max(0, op.optInt("step", 0));
            if (opStep > step) continue;
            double alpha = opStep == step ? fade : 1.0;
            drawOp(canvas, op, s, alpha);
        }
        canvas.restore();
        // 外圈留白只起视觉分隔作用，不参与内容绘制。
    }

    private void drawOp(Canvas canvas, JSONObject op, double s, double alpha) {
        String kind = op.optString("k", "");
        if (kind.isEmpty()) return;
        float a = (float) Math.max(0, Math.min(1, alpha));
        switch (kind) {
            case "rect": {
                float x = (float) op.optDouble("x", 0), y = (float) op.optDouble("y", 0);
                float ww = (float) op.optDouble("w", 0), hh = (float) op.optDouble("h", 0);
                RectF r = new RectF(x, y, x + ww, y + hh);
                fillStroke(canvas, r, rx(op), op, s, a);
                break;
            }
            case "circle": {
                float cx = (float) op.optDouble("x", 0), cy = (float) op.optDouble("y", 0);
                float r = (float) op.optDouble("r", 0);
                if (r <= 0) return;
                fillStroke(canvas, new RectF(cx - r, cy - r, cx + r, cy + r), 0, op, s, a);
                break;
            }
            case "line": {
                float x1 = (float) op.optDouble("x", 0), y1 = (float) op.optDouble("y", 0);
                float x2 = (float) op.optDouble("x2", x1), y2 = (float) op.optDouble("y2", y1);
                Paint p = stroke(op, s, a);
                if (p == null) return;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth((float) op.optDouble("sw", 0));
                canvas.drawLine(x1, y1, x2, y2, p);
                if (op.optBoolean("arrow", false)) drawArrow(canvas, x1, y1, x2, y2, p, s);
                break;
            }
            case "text": {
                String t = op.optString("text", "");
                if (t.isEmpty()) return;
                float x = (float) op.optDouble("x", 0), y = (float) op.optDouble("y", 0);
                float size = (float) op.optDouble("size", 12);
                TEXT.setStyle(Paint.Style.FILL);
                TEXT.setColor(color(op.optString("fill", "#333333"), (int) (255 * a)));
                TEXT.setTextSize(size);
                Paint.Align al = Paint.Align.LEFT;
                String an = op.optString("anchor", "start");
                if ("middle".equals(an) || "center".equals(an)) al = Paint.Align.CENTER;
                else if ("end".equals(an)) al = Paint.Align.RIGHT;
                TEXT.setTextAlign(al);
                float rot = (float) op.optDouble("rot", 0);
                if (rot != 0f) {
                    canvas.save();
                    canvas.rotate(rot, x, y);
                    canvas.drawText(t, x, y, TEXT);
                    canvas.restore();
                } else {
                    canvas.drawText(t, x, y, TEXT);
                }
                break;
            }
            default: break;
        }
    }

    private float rx(JSONObject op) {
        return (float) (op.optDouble("rx", 0));
    }

    private void fillStroke(Canvas canvas, RectF r, float rx, JSONObject op, double s, float a) {
        Paint fill = paint(op.optString("fill", ""), s, a, false);
        if (fill != null) {
            fill.setStyle(Paint.Style.FILL);
            fill.setStrokeWidth(0f);
            canvas.drawRoundRect(r, rx, rx, fill);
        }
        Paint line = paint(op.optString("stroke", ""), s, a, true);
        if (line != null) {
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth((float) op.optDouble("sw", 0));
            PathEffect pe = dash(op.optString("dash", ""), s, line.getStrokeWidth());
            if (pe != null) line.setPathEffect(pe);
            canvas.drawRoundRect(r, rx, rx, line);
        }
    }

    private Paint stroke(JSONObject op, double s, float a) {
        return paint(op.optString("stroke", ""), s, a, true);
    }

    private Paint paint(String spec, double s, float a, boolean strokeOnly) {
        if (spec == null || spec.isEmpty() || "none".equals(spec)) return null;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color(spec, (int) (255 * a)));
        return p;
    }

    private PathEffect dash(String spec, double s, float sw) {
        if (spec == null || spec.isEmpty()) return null;
        float w = Math.max(1.5f, sw);
        return new DashPathEffect(new float[]{w * 2f, w}, 0f);
    }

    private void drawArrow(Canvas canvas, float x1, float y1, float x2, float y2, Paint p, double s) {
        double dx = x2 - x1, dy = y2 - y1;
        double len = Math.hypot(dx, dy);
        if (len < 1) return;
        double ux = dx / len, uy = dy / len;
        double head = Math.max(5, s * 4);
        float x0 = x2 - (float) (ux * head), y0 = y2 - (float) (uy * head);
        float x3 = x2 - (float) (ux * head * 0.35f + uy * head * 0.55f);
        float y3 = y2 - (float) (uy * head * 0.35f - ux * head * 0.55f);
        float x4 = x2 - (float) (ux * head * 0.35f - uy * head * 0.55f);
        float y4 = y2 - (float) (uy * head * 0.35f + ux * head * 0.55f);
        p.setStyle(Paint.Style.STROKE);
        canvas.drawLine(x2, y2, x3, y3, p);
        canvas.drawLine(x2, y2, x4, y4, p);
        canvas.drawLine(x1, y1, x0, y0, p);
    }

    private static int color(String spec, int alpha) {
        int c;
        try {
            c = Color.parseColor(spec.startsWith("#") ? spec : "#" + spec);
        } catch (IllegalArgumentException e) {
            return alpha << 24 | 0x000000;
        }
        return (c & 0x00FFFFFF) | (alpha << 24);
    }
}
