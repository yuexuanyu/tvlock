package com.gathin.tvlock.guard;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * PixelShape —— 像素风卡通的底板：硬直角 + 粗墨线描边 + 右下硬投影（贴纸厚底）。
 *
 * <p>与电视端 {@code com.gathin.tvhome.PixelBox} 同款实现，只是包名不同：两端共享同一套
 * 「贴纸厚底」语言，投影画在 bounds 内部（主体缩进 4dp），不会被子 View 的裁剪边界切掉。
 * 无状态、无动画、无抗锯齿（Paint#setAntiAlias(false)）。
 */
public final class PixelShape extends Drawable {

    private final Paint paint = new Paint();
    private int fill;
    private int outline;
    private int outlinePx;
    private int shadow;
    private int shadowPx;

    public PixelShape(int fill, int outline, int outlinePx, int shadow, int shadowPx) {
        this.fill = fill;
        this.outline = outline;
        this.outlinePx = Math.max(0, outlinePx);
        this.shadow = shadow;
        this.shadowPx = Math.max(0, shadowPx);
        paint.setAntiAlias(false);
    }

    /** 纯色直角块（进度条等细小元素用，没有描边/投影，避免被 insets 吃掉）。 */
    public static PixelShape flat(int fill) {
        return new PixelShape(fill, 0, 0, 0, 0);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect r = getBounds();
        int w = r.width();
        int h = r.height();
        if (w <= 0 || h <= 0) return;
        // 投影 = 右下错位的一块实色；主体缩进同样大小，投影只露出右边与下边两条硬边。
        int sh = Math.min(shadowPx, Math.min(w, h) / 3);
        int right = r.right - sh;
        int bottom = r.bottom - sh;
        paint.setStyle(Paint.Style.FILL);
        if (shadowPx > 0 && (shadow >>> 24) != 0) {
            paint.setColor(shadow);
            canvas.drawRect(r.left + sh, r.top + sh, r.right, r.bottom, paint);
        }
        paint.setColor(fill);
        canvas.drawRect(r.left, r.top, right, bottom, paint);
        int ow = Math.min(outlinePx, Math.min(right - r.left, bottom - r.top) / 2);
        if (ow > 0 && (outline >>> 24) != 0) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ow);
            paint.setColor(outline);
            // 描边必须落在色块内：整条边向内缩一半线宽。
            canvas.drawRect(r.left + ow / 2f, r.top + ow / 2f,
                    right - ow / 2f, bottom - ow / 2f, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    /** 供夜间主题压暗时读取。 */
    public int getFillColor() {
        return fill;
    }

    /** 替换填充色（ThemeKit 夜间压暗用）。 */
    public PixelShape withFill(int newFill) {
        return new PixelShape(newFill, outline, outlinePx, shadow, shadowPx);
    }

    @Override
    public void setAlpha(int alpha) {
        fill = (fill & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
        outline = (outline & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
