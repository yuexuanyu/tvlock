package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathEffect;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.Xml;
import android.view.View;

import androidx.core.graphics.PathParser;

import org.xmlpull.v1.XmlPullParser;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4.16：教学图示的自绘 SVG 视图（替代 android.webkit.WebView）。
 *
 * <p>为什么不用 WebView：本页的图示只是服务端按题生成的静态 SVG（rect / circle / line /
 * path / text + stroke-dasharray + marker-end 箭头），没有 JS、没有网络、没有用户交互。
 * 但第一次 new WebView 会同步加载 Chromium 内核，主线程被阻塞 4–5 秒，进入答题页必现
 * ANR。Android 只允许在主线程创建/使用 WebView，不能把它挪到后台线程。
 *
 * <p>所以这里用原生 Canvas 直接画该 SVG 的最小子集：完全去掉 Chromium 冷启动，
 * 首次进入答题页零阻塞；绘制结果与 WebView 一致（320x180 viewBox 等比缩放居中）。
 *
 * <p>只接受服务端「图示渲染器」产出的安全子集：不支持脚本、外链、CSS 样式表、
 * 滤镜、渐变、动画、foreignObject —— 解析失败时静默降级为不显示（讲解文字照常）。
 */
public class DiagramSvgView extends View {

    private static final int C_RECT = 1;
    private static final int C_CIRCLE = 2;
    private static final int C_PATH = 3;
    private static final int C_TEXT = 4;
    private static final int C_LINE = 5;

    private static final Pattern NUM = Pattern.compile(
            "[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?");

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Shape[] items = new Shape[0];
    private float vbX = 0f, vbY = 0f, vbW = 320f, vbH = 180f;

    public DiagramSvgView(Context context) {
        super(context);
    }

    public DiagramSvgView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    /** 设置要显示的 SVG（服务端 diagram 字段）；空串或异常时显示为空白。 */
    public void setSvg(String svg) {
        if (svg == null || svg.trim().isEmpty()) {
            items = new Shape[0];
        } else {
            try {
                items = parse(svg).toArray(new Shape[0]);
            } catch (Throwable t) {
                items = new Shape[0];
            }
        }
        invalidate();
    }

    /** 释放解析结果（视图销毁前调用，避免持有 SVG 字符串）。 */
    public void clear() {
        items = new Shape[0];
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (items.length == 0) return;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float k = Math.min(w / vbW, h / vbH);
        float dx = (w - vbW * k) / 2f - vbX * k;
        float dy = (h - vbH * k) / 2f - vbY * k;
        canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(k, k);
        for (Shape s : items) {
            try {
                drawShape(canvas, s);
            } catch (Throwable ignored) {
            }
        }
        canvas.restore();
    }

    // ---------------------------------------------------------------- parse

    private List<Shape> parse(String svg) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(new StringReader(svg));
        List<Shape> out = new ArrayList<>();
        int event = p.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String name = p.getName();
                if ("svg".equals(name)) {
                    float[] vb = floats(attr(p, "viewBox"));
                    if (vb.length >= 4 && vb[2] > 0 && vb[3] > 0) {
                        vbX = vb[0]; vbY = vb[1]; vbW = vb[2]; vbH = vb[3];
                    }
                } else if ("defs".equals(name) || "marker".equals(name)) {
                    skipElement(p);
                } else {
                    Shape s = makeShape(p, name);
                    if (s != null) out.add(s);
                }
            }
            event = p.next();
        }
        return out;
    }

    /** 跳过当前 START_TAG 的整个子树，并停在它的 END_TAG 上（外层再 next()）。 */
    private static void skipElement(XmlPullParser p) throws Exception {
        int depth = 1;
        p.next();
        while (depth > 0 && p.getEventType() != XmlPullParser.END_DOCUMENT) {
            int t = p.getEventType();
            if (t == XmlPullParser.START_TAG) depth++;
            else if (t == XmlPullParser.END_TAG) depth--;
            if (depth <= 0) break;
            p.next();
        }
    }

    private Shape makeShape(XmlPullParser p, String name) {
        Shape s = new Shape();
        if ("rect".equals(name)) {
            s.kind = C_RECT;
            s.x = f(attr(p, "x")); s.y = f(attr(p, "y"));
            s.w = f(attr(p, "width")); s.h = f(attr(p, "height"));
            s.r = f(attr(p, "rx"));
            s.fill = color(attr(p, "fill"), true);
            s.stroke = color(attr(p, "stroke"), false);
            s.sw = f(attr(p, "stroke-width"));
            s.dash = attr(p, "stroke-dasharray");
        } else if ("circle".equals(name)) {
            s.kind = C_CIRCLE;
            s.x = f(attr(p, "cx")); s.y = f(attr(p, "cy")); s.r = f(attr(p, "r"));
            s.fill = color(attr(p, "fill"), true);
            s.stroke = color(attr(p, "stroke"), false);
            s.sw = f(attr(p, "stroke-width"));
            s.dash = attr(p, "stroke-dasharray");
        } else if ("line".equals(name)) {
            s.kind = C_LINE;
            s.x = f(attr(p, "x1")); s.y = f(attr(p, "y1"));
            s.w = f(attr(p, "x2")); s.h = f(attr(p, "y2"));
            s.stroke = color(attr(p, "stroke"), false);
            s.sw = f(attr(p, "stroke-width"));
            s.dash = attr(p, "stroke-dasharray");
        } else if ("path".equals(name)) {
            s.kind = C_PATH;
            s.data = attr(p, "d");
            s.coords = floats(s.data);
            s.fill = color(attr(p, "fill"), true);
            s.stroke = color(attr(p, "stroke"), false);
            s.sw = f(attr(p, "stroke-width"));
            s.dash = attr(p, "stroke-dasharray");
            String me = attr(p, "marker-end");
            s.marker = me != null && me.startsWith("url(");
        } else if ("text".equals(name)) {
            s.kind = C_TEXT;
            s.x = f(attr(p, "x")); s.y = f(attr(p, "y"));
            s.size = f(attr(p, "font-size"));
            s.fill = color(attr(p, "fill"), true);
            s.anchor = attr(p, "text-anchor");
            String tf = attr(p, "transform");
            if (tf != null && tf.startsWith("rotate")) {
                float[] rv = floats(tf);
                if (rv.length >= 3) { s.rot = rv[0]; s.rx = rv[1]; s.ry = rv[2]; }
            }
            try {
                s.text = p.nextText();
            } catch (Exception e) {
                s.text = "";
            }
            return s;
        } else {
            return null;
        }
        return s;
    }

    private static String attr(XmlPullParser p, String name) {
        try {
            return p.getAttributeValue(null, name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static float f(String v) {
        if (v == null) return 0f;
        try {
            return Float.parseFloat(v.trim());
        } catch (Throwable t) {
            return 0f;
        }
    }

    private static float[] floats(String v) {
        if (v == null || v.isEmpty()) return new float[0];
        List<Float> tmp = new ArrayList<>();
        Matcher m = NUM.matcher(v);
        while (m.find()) {
            try {
                tmp.add(Float.parseFloat(m.group()));
            } catch (Throwable ignored) {
            }
        }
        float[] r = new float[tmp.size()];
        for (int i = 0; i < r.length; i++) r[i] = tmp.get(i);
        return r;
    }

    private static int color(String v, boolean isFill) {
        if (v == null || v.isEmpty() || "none".equals(v.trim())) {
            return isFill ? 0xFF000000 : 0;
        }
        String s = v.trim();
        try {
            if (s.startsWith("#")) {
                if (s.length() == 7) {
                    return 0xFF000000 | Integer.parseInt(s.substring(1), 16);
                }
                if (s.length() == 4) {
                    int r = Integer.parseInt(s.substring(1, 2), 16);
                    int g = Integer.parseInt(s.substring(2, 3), 16);
                    int b = Integer.parseInt(s.substring(3, 4), 16);
                    return 0xFF000000 | (r * 17 << 16) | (g * 17 << 8) | (b * 17);
                }
            }
            if (s.startsWith("rgb")) {
                float[] c = floats(s);
                if (c.length >= 3) {
                    return 0xFF000000 | ((int) c[0] << 16) | ((int) c[1] << 8) | (int) c[2];
                }
            }
        } catch (Throwable ignored) {
        }
        return isFill ? 0xFF000000 : 0;
    }

    // ---------------------------------------------------------------- draw

    private PathEffect dashEffect(String dash) {
        if (dash == null || dash.isEmpty()) return null;
        float[] f = floats(dash);
        if (f.length == 0) return null;
        return new DashPathEffect(f, 0f);
    }

    private void drawShape(Canvas c, Shape s) {
        switch (s.kind) {
            case C_RECT: {
                Path p = new Path();
                if (s.r > 0) {
                    p.addRoundRect(s.x, s.y, s.x + s.w, s.y + s.h, s.r, s.r,
                            Path.Direction.CW);
                } else {
                    p.addRect(s.x, s.y, s.x + s.w, s.y + s.h, Path.Direction.CW);
                }
                drawFillStroke(c, p, s);
                break;
            }
            case C_CIRCLE: {
                Path p = new Path();
                p.addCircle(s.x, s.y, Math.max(0.5f, s.r), Path.Direction.CW);
                drawFillStroke(c, p, s);
                break;
            }
            case C_LINE: {
                if (s.stroke != 0) {
                    strokePaint.setStyle(Paint.Style.STROKE);
                    strokePaint.setStrokeWidth(Math.max(0.1f, s.sw));
                    strokePaint.setPathEffect(dashEffect(s.dash));
                    strokePaint.setColor(s.stroke);
                    c.drawLine(s.x, s.y, s.w, s.h, strokePaint);
                }
                break;
            }
            case C_PATH: {
                Path p = PathParser.createPathFromPathData(s.data);
                if (p == null) break;
                drawFillStroke(c, p, s);
                if (s.marker && s.stroke != 0) drawArrow(c, s);
                break;
            }
            case C_TEXT: {
                textPaint.setStyle(Paint.Style.FILL);
                textPaint.setTypeface(Typeface.DEFAULT);
                textPaint.setTextSize(s.size > 0 ? s.size : 16f);
                textPaint.setColor(s.fill != 0 ? s.fill : 0xFF000000);
                String t = s.text == null ? "" : s.text;
                float tx = s.x;
                float tw = textPaint.measureText(t);
                if ("middle".equals(s.anchor)) tx -= tw / 2f;
                else if ("end".equals(s.anchor)) tx -= tw;
                c.save();
                if (s.rot != 0f) c.rotate(s.rot, s.rx, s.ry);
                c.drawText(t, tx, s.y, textPaint);
                c.restore();
                break;
            }
            default:
                break;
        }
    }

    private void drawFillStroke(Canvas c, Path p, Shape s) {
        if (s.fill != 0) {
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(s.fill);
            c.drawPath(p, fillPaint);
        }
        if (s.stroke != 0 && s.sw > 0) {
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(s.sw);
            strokePaint.setPathEffect(dashEffect(s.dash));
            strokePaint.setColor(s.stroke);
            c.drawPath(p, strokePaint);
        }
    }

    /** marker-end 箭头：沿 path 最后一小段的方向画三角（服务端 marker 的等效物）。 */
    private void drawArrow(Canvas c, Shape s) {
        float[] co = s.coords;
        if (co == null || co.length < 4) return;
        int n = co.length;
        float x1 = co[n - 4], y1 = co[n - 3], x2 = co[n - 2], y2 = co[n - 1];
        float dx = x2 - x1, dy = y2 - y1;
        float len = (float) Math.hypot(dx, dy);
        if (len < 0.01f) return;
        float ux = dx / len, uy = dy / len;
        float al = Math.max(4f, 5f * Math.max(1f, s.sw));
        float half = al * 0.45f;
        float bx = x2 - ux * al, by = y2 - uy * al;
        float px = -uy, py = ux;
        Path tp = new Path();
        tp.moveTo(x2, y2);
        tp.lineTo(bx + px * half, by + py * half);
        tp.lineTo(bx - px * half, by - py * half);
        tp.close();
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(s.stroke);
        c.drawPath(tp, fillPaint);
    }

    private static final class Shape {
        int kind;
        float x, y, w, h, r;
        int fill, stroke;
        float sw;
        String dash;
        String data;
        float[] coords;
        boolean marker;
        String text;
        float size;
        String anchor;
        float rot, rx, ry;
    }
}
