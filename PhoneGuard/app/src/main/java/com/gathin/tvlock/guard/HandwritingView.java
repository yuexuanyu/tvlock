package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import com.google.mlkit.vision.digitalink.recognition.Ink;

/**
 * 手写画板（3.9.11 书写题）。孩子用手指在格子里默写汉字，抬笔后把整块画板
 * 导出成 Bitmap 交给 ML Kit 离线 OCR 识别。
 *
 * <p>纯 View 自绘：一条 {@link Path} 串起一次落笔→移动→抬笔的轨迹，
 * 白色底（OCR 对纯白底黑字最稳），笔画用深墨色 + 圆头圆角避免锯齿。
 * 不依赖任何第三方绘图库。
 */
public class HandwritingView extends View {

    private final Paint strokePaint;
    private final Paint bgPaint;
    private Path currentPath;
    /** 是否已经写过（用于"重写"按钮判断是否为空板）。 */
    private boolean hasInk;

    /* 3.9.15 书写题：Digital Ink 联机笔迹（带时间戳的点，Gboard 同源手写识别）。
       与 Path 并行收集——Path 用于屏幕显示/toBitmap 降级 OCR，inkBuilder 用于 Digital Ink 识别。 */
    private Ink.Builder inkBuilder;
    private Ink.Stroke.Builder inkStroke;

    /* 3.9.28 逐字手写板：孩子落笔写一个字、停笔约 0.9 秒后自动上报"这一个字"识别上屏，
       然后画板自动清空写下个字。与输入法手写板一致，避免一行诗挤在一个小框里。 */
    public interface OnStrokeEndListener {
        void onStrokeEnd();
    }

    private OnStrokeEndListener strokeEndListener;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable strokeEndRunnable;
    private static final long STROKE_END_DELAY_MS = 900L;

    public HandwritingView(Context ctx) {
        this(ctx, null);
    }

    public HandwritingView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        setWillNotDraw(false);
        bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(Color.WHITE);
        bgPaint.setStyle(Paint.Style.FILL);
        strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        strokePaint.setColor(Color.rgb(24, 32, 48));
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth( Ui.dp(ctx, 5) );
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawRect(0, 0, getWidth(), getHeight(), bgPaint);
        // 田字格：淡灰虚线十字，给孩子书写定位，不影响 OCR（识别前只取黑字）。
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
        guide.setColor(Color.rgb(226, 232, 240));
        guide.setStrokeWidth(1.5f);
        guide.setStyle(Paint.Style.STROKE);
        c.drawLine(cx, 0, cx, getHeight(), guide);
        c.drawLine(0, cy, getWidth(), cy, guide);
        for (Path p : strokes) {
            c.drawPath(p, strokePaint);
        }
        if (currentPath != null) {
            c.drawPath(currentPath, strokePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float x = ev.getX(), y = ev.getY();
        long t = System.currentTimeMillis();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                currentPath = new Path();
                currentPath.moveTo(x, y);
                // Digital Ink：新的一笔
                if (inkBuilder == null) inkBuilder = Ink.builder();
                inkStroke = Ink.Stroke.builder();
                inkStroke.addPoint(Ink.Point.create(x, y, t));
                hasInk = true;
                scheduleStrokeEnd();
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (currentPath != null) {
                    currentPath.lineTo(x, y);
                    if (inkStroke != null) inkStroke.addPoint(Ink.Point.create(x, y, t));
                    scheduleStrokeEnd();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (currentPath != null) {
                    currentPath.lineTo(x, y);
                    strokes.add(currentPath);   // 抬笔固化，避免重绘时消失
                    currentPath = null;
                    if (inkStroke != null && inkBuilder != null) {
                        inkStroke.addPoint(Ink.Point.create(x, y, t));
                        inkBuilder.addStroke(inkStroke.build());
                        inkStroke = null;
                    }
                    invalidate();
                }
                return true;
            default:
                return super.onTouchEvent(ev);
        }
    }

    /** 设置"停笔自动上报"监听器（逐字手写板用）。 */
    public void setOnStrokeEndListener(OnStrokeEndListener l) {
        this.strokeEndListener = l;
    }

    /** 每次落笔/移动后重置停笔计时；停笔 STROKE_END_DELAY_MS 后回调一次。 */
    private void scheduleStrokeEnd() {
        if (strokeEndListener == null) return;
        if (strokeEndRunnable != null) handler.removeCallbacks(strokeEndRunnable);
        strokeEndRunnable = () -> {
            strokeEndRunnable = null;
            if (strokeEndListener != null && hasInk) strokeEndListener.onStrokeEnd();
        };
        handler.postDelayed(strokeEndRunnable, STROKE_END_DELAY_MS);
    }

    /** 当前是否写过字。 */
    public boolean hasInk() {
        return hasInk;
    }

    /** 是否已经收集到 Digital Ink 笔迹（至少一次抬笔固化）。 */
    public boolean hasDigitalInk() {
        return inkBuilder != null;
    }

    /** 导出 Digital Ink 笔迹供联机手写识别（Gboard 同源）。 */
    public Ink getInk() {
        return inkBuilder == null ? null : inkBuilder.build();
    }

    /** 清空画板（Path 与 Digital Ink 笔迹一起清，防止"重写"后残留旧笔迹）。 */
    public void clear() {
        strokes.clear();
        currentPath = null;
        inkBuilder = null;
        inkStroke = null;
        hasInk = false;
        if (strokeEndRunnable != null) {
            handler.removeCallbacks(strokeEndRunnable);
            strokeEndRunnable = null;
        }
        invalidate();
    }

    /** 已抬笔固化的所有笔画（每次抬笔把 currentPath 存进来）。 */
    private final java.util.List<Path> strokes = new java.util.ArrayList<>();

    /** 把画板导出成白底 Bitmap 供 OCR。 */
    public Bitmap toBitmap() {
        Bitmap bmp = Bitmap.createBitmap(
                Math.max(1, getWidth()), Math.max(1, getHeight()), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        for (Path p : strokes) {
            c.drawPath(p, strokePaint);
        }
        if (currentPath != null) {
            c.drawPath(currentPath, strokePaint);
        }
        return bmp;
    }
}
