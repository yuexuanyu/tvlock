package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * PixelBox —— 像素风卡通的底板：硬直角 + 粗墨线描边 + 右下硬投影（贴纸厚底）。
 *
 * <p>取代 1.x/2.x 的圆角渐变底板：像素风不用任何圆角和羽化，只用整像素的直角色块、
 * 2~3dp 的深色描边和一块偏移的实色投影来制造「贴纸 / 游戏按钮」的厚度感。
 * 投影画在 bounds 内部（主体缩进 4dp），所以不会被子 View 的裁剪边界切掉。
 *
 * <p>无状态、无动画、无抗锯齿（Paint#setAntiAlias(false)），在低端电视盒子上开销接近纯色。
 */
public final class PixelBox extends Drawable {

    private final Paint paint = new Paint();
    private int fill;
    private int outline;
    private int outlinePx;
    private int shadow;
    private int shadowPx;

    public PixelBox(int fill, int outline, int outlinePx, int shadow, int shadowPx) {
        this.fill = fill;
        this.outline = outline;
        this.outlinePx = Math.max(0, outlinePx);
        this.shadow = shadow;
        this.shadowPx = Math.max(0, shadowPx);
        paint.setAntiAlias(false);
    }

    /** 纯色直角块（进度条等细小元素用，没有描边/投影，避免被 insets 吃掉）。 */
    public static PixelBox flat(int fill) {
        return new PixelBox(fill, 0, 0, 0, 0);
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

    public int getOutlineWidth() {
        return outlinePx;
    }

    /** 替换填充色（ThemeKit 夜间压暗用）。 */
    public PixelBox withFill(int newFill) {
        PixelBox b = new PixelBox(newFill, outline, outlinePx, shadow, shadowPx);
        return b;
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
