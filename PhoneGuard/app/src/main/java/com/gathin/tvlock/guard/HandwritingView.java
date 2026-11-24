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
 *
 * <p>3.9.34：改成「写一个字 → 点确定上字」的手动模式（不再停笔自动识别），
 * 并禁止父 ScrollView 抢 touch，否则孩子写字时屏幕跟着滑、只能写半笔。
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
        strokePaint.setStrokeWidth( Ui.dp(ctx, 6) );
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    /** 3.9.34：强制正方形——宽高取较小值，格子够大孩子才写得准。 */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        int size = Math.min(w, h);
        setMeasuredDimension(size, size);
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
        // 正方形米字格再加两条对角线，帮助孩子把字写正（很淡，不影响识别）。
        c.drawLine(0, 0, getWidth(), getHeight(), guide);
        c.drawLine(getWidth(), 0, 0, getHeight(), guide);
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
                // 关键：告诉父 ScrollView 别抢 touch，否则写字时屏幕跟着滑、只能写半笔。
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                currentPath = new Path();
                currentPath.moveTo(x, y);
                if (inkBuilder == null) inkBuilder = Ink.builder();
                inkStroke = Ink.Stroke.builder();
                inkStroke.addPoint(Ink.Point.create(x, y, t));
                hasInk = true;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (currentPath != null) {
                    currentPath.lineTo(x, y);
                    if (inkStroke != null) inkStroke.addPoint(Ink.Point.create(x, y, t));
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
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
