package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * 宠物陪伴 · 手绘宠物 View（docs/76 P1）。
 *
 * <p>纯 Canvas Path 手绘，零新依赖、复用 KidsUi 的「减动画」开关：
 * 呼吸（整体轻微缩放）、眨眼（每隔几秒）、点一下弹跳 + 开心表情。
 * 四种形态用「蛋 → 幼崽 → 小兽 → 神兽」的体色与装饰区分（最终形态加光环）。
 *
 * <p>只负责「画」和「点一下回传」，不碰网络、不碰数据——与 GameMapView 同一套边界。
 */
public final class PetView extends View {

    /** 点宠物：交给 Activity 调 /pet/interact 并刷新。 */
    public interface OnPetClickListener {
        void onPet();
    }

    private static final int[] BODY = {
            Color.parseColor("#FFE3A8"),   // 1 蛋宝宝
            Color.parseColor("#FFB26B"),   // 2 小奶兽
            Color.parseColor("#F2723C"),   // 3 小狐狸
            Color.parseColor("#9B6BFF")    // 4 守护神兽
    };
    private static final int[] LIGHT = {
            Color.parseColor("#FFF4D6"),
            Color.parseColor("#FFD9A8"),
            Color.parseColor("#FFB08A"),
            Color.parseColor("#D3BCFF")
    };
    private static final String[] MOODS = {"happy", "sad"};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int form = 1;
    private String mood = "normal";
    private long animStart = System.currentTimeMillis();
    private long happyUntil = 0;
    private long bounceStart = 0;
    private OnPetClickListener listener;

    public PetView(Context ctx) {
        super(ctx);
        init();
    }

    public PetView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        setClickable(true);
        setOnClickListener(v -> {
            happyUntil = System.currentTimeMillis() + 1400;
            bounceStart = System.currentTimeMillis();
            if (listener != null) {
                listener.onPet();
            }
            postInvalidateOnAnimation();
        });
    }

    public void setForm(int f) {
        form = Math.max(1, Math.min(4, f));
        invalidate();
    }

    public void setMood(String m) {
        mood = m == null ? "normal" : m;
        invalidate();
    }

    public void setOnPetClickListener(OnPetClickListener l) {
        listener = l;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean motion = !KidsUi.reduceMotion(getContext());
        float t = (now - animStart) / 1000f;

        // 呼吸：整体半径轻微起伏
        float breathe = motion ? (1f + 0.028f * (float) Math.sin(t * 2.0)) : 1f;
        // 点一下弹跳
        float bounce = 0f;
        if (motion && bounceStart > 0 && now - bounceStart < 620) {
            float p = (now - bounceStart) / 620f;
            bounce = -Math.abs((float) Math.sin(p * Math.PI)) * h * 0.12f;
        }

        float cx = w / 2f;
        float cy = h / 2f + bounce;
        float r = Math.min(w, h) * 0.30f * breathe;
        int idx = form - 1;
        int body = BODY[idx];
        int light = LIGHT[idx];

        drawHalo(c, cx, cy, r, motion, t);
        drawEars(c, cx, cy, r, body);
        drawBody(c, cx, cy, r, light, body);
        drawBlush(c, cx, cy, r);
        drawEyes(c, cx, cy, r, motion, now);
        drawMouth(c, cx, cy, r, now < happyUntil ? "happy" : mood);
        if (form == 1) {
            drawCrack(c, cx, cy, r);
        }

        if (motion) {
            postInvalidateOnAnimation();
        }
    }

    /** 神兽光环 + 蛋壳斑点之外的形态装饰。 */
    private void drawHalo(Canvas c, float cx, float cy, float r, boolean motion, float t) {
        if (form < 4) {
            return;
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(KidsUi.dpf(getContext(), 3f));
        paint.setColor(Color.parseColor("#FFD23F"));
        paint.setAlpha(motion ? (int) (150 + 90 * Math.sin(t * 1.5f)) : 200);
        c.drawCircle(cx, cy - r * 0.05f, r * 1.28f, paint);
        paint.setAlpha(255);
        // 头顶小星星
        KidsUi.drawStar(c, cx, cy - r * 1.5f, r * 0.24f, Color.parseColor("#FFD23F"), true, 0, getContext());
    }

    private void drawEars(Canvas c, float cx, float cy, float r, int body) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(body);
        Path ear = new Path();
        // 左耳
        ear.moveTo(cx - r * 0.82f, cy - r * 0.42f);
        ear.lineTo(cx - r * 0.62f, cy - r * 1.18f);
        ear.lineTo(cx - r * 0.16f, cy - r * 0.74f);
        ear.close();
        c.drawPath(ear, paint);
        // 右耳
        ear.reset();
        ear.moveTo(cx + r * 0.82f, cy - r * 0.42f);
        ear.lineTo(cx + r * 0.62f, cy - r * 1.18f);
        ear.lineTo(cx + r * 0.16f, cy - r * 0.74f);
        ear.close();
        c.drawPath(ear, paint);
        // 耳内粉
        paint.setColor(Color.parseColor("#FF9EB5"));
        ear.reset();
        ear.moveTo(cx - r * 0.68f, cy - r * 0.55f);
        ear.lineTo(cx - r * 0.58f, cy - r * 0.98f);
        ear.lineTo(cx - r * 0.30f, cy - r * 0.70f);
        ear.close();
        c.drawPath(ear, paint);
        ear.reset();
        ear.moveTo(cx + r * 0.68f, cy - r * 0.55f);
        ear.lineTo(cx + r * 0.58f, cy - r * 0.98f);
        ear.lineTo(cx + r * 0.30f, cy - r * 0.70f);
        ear.close();
        c.drawPath(ear, paint);
    }

    private void drawBody(Canvas c, float cx, float cy, float r, int light, int body) {
        paint.setStyle(Paint.Style.FILL);
        RadialGradient g = new RadialGradient(
                cx - r * 0.25f, cy - r * 0.35f, r * 0.15f,
                light, body, Shader.TileMode.CLAMP);
        paint.setShader(g);
        c.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
    }

    private void drawBlush(Canvas c, float cx, float cy, float r) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#FF8FA8"));
        paint.setAlpha(110);
        c.drawCircle(cx - r * 0.55f, cy + r * 0.16f, r * 0.16f, paint);
        c.drawCircle(cx + r * 0.55f, cy + r * 0.16f, r * 0.16f, paint);
        paint.setAlpha(255);
    }

    private void drawEyes(Canvas c, float cx, float cy, float r, boolean motion, long now) {
        float eyeY = cy - r * 0.08f;
        float dx = r * 0.36f;
        float er = r * 0.14f;
        // 眨眼：3.1 秒一周期，收 0.18 秒
        float blink = 1f;
        if (motion) {
            long mod = (now - animStart) % 3100;
            if (mod < 200) {
                blink = Math.max(0.08f, Math.abs(mod - 100) / 100f);
            }
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(KidsUi.INK);
        c.drawOval(new RectF(cx - dx - er, eyeY - er * blink, cx - dx + er, eyeY + er * blink), paint);
        c.drawOval(new RectF(cx + dx - er, eyeY - er * blink, cx + dx + er, eyeY + er * blink), paint);
        // 高光
        paint.setColor(Color.WHITE);
        float hr = er * 0.32f;
        c.drawCircle(cx - dx - er * 0.3f, eyeY - er * blink * 0.35f, hr, paint);
        c.drawCircle(cx + dx - er * 0.3f, eyeY - er * blink * 0.35f, hr, paint);
    }

    private void drawMouth(Canvas c, float cx, float cy, float r, String m) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(KidsUi.dpf(getContext(), 2.4f));
        paint.setColor(KidsUi.INK);
        Path mouth = new Path();
        float my = cy + r * 0.30f;
        if ("happy".equals(m)) {
            // 张嘴笑
            paint.setStyle(Paint.Style.FILL);
            mouth.moveTo(cx - r * 0.20f, my);
            mouth.quadTo(cx, my + r * 0.34f, cx + r * 0.20f, my);
            mouth.close();
            paint.setColor(KidsUi.INK);
            c.drawPath(mouth, paint);
            paint.setColor(Color.parseColor("#FF6B8A"));
            Path tongue = new Path();
            tongue.moveTo(cx - r * 0.08f, my + r * 0.16f);
            tongue.quadTo(cx, my + r * 0.30f, cx + r * 0.08f, my + r * 0.16f);
            tongue.close();
            c.drawPath(tongue, paint);
        } else if ("sad".equals(m)) {
            mouth.moveTo(cx - r * 0.16f, my + r * 0.08f);
            mouth.quadTo(cx, my - r * 0.14f, cx + r * 0.16f, my + r * 0.08f);
            paint.setStyle(Paint.Style.STROKE);
            c.drawPath(mouth, paint);
        } else {
            mouth.moveTo(cx - r * 0.16f, my);
            mouth.quadTo(cx, my + r * 0.20f, cx + r * 0.16f, my);
            paint.setStyle(Paint.Style.STROKE);
            c.drawPath(mouth, paint);
        }
    }

    /** 蛋形态的裂纹，让它一眼区别于幼崽。 */
    private void drawCrack(Canvas c, float cx, float cy, float r) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(KidsUi.dpf(getContext(), 2f));
        paint.setColor(Color.parseColor("#C99A3B"));
        Path crack = new Path();
        crack.moveTo(cx - r * 0.4f, cy - r * 0.30f);
        crack.lineTo(cx - r * 0.15f, cy - r * 0.05f);
        crack.lineTo(cx - r * 0.32f, cy + r * 0.10f);
        crack.lineTo(cx - r * 0.05f, cy + r * 0.38f);
        c.drawPath(crack, paint);
    }
}
