package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 像素风卡通设计系统（集中配色、贴纸底板与文字层级）。
 *
 * <p>设计取向：浅色、明亮、圆润、友好 —— 给孩子看也不刺眼，给家长看也清楚。
 * 之前主界面是商务蓝灰、悬浮/答题页是深色，三套风格割裂、零圆角、字号杂乱；
 * 这里把所有颜色与圆角收口到一套 token，所有界面统一调用，避免再出现「每个框都不一样」。</p>
 */
public final class Ui {

    // ── 像素风卡通配色（奶油底纸 + 墨蓝描边 + 高饱和贴纸色）──
    public static final int BG        = Color.parseColor("#FFF4D9"); // 奶油底纸（页面底色）
    public static final int CARD      = Color.parseColor("#FFFDF4"); // 卡片（近白奶油）
    public static final int INK       = Color.parseColor("#2B2A44"); // 主文字 / 墨蓝描边（AA 达标）
    // 2.9.54：对比度修偏（WCAG AA 实测）
    //   SUB #8C9AB5 on 白=2.84:1、on BG=2.53:1  → 全 App 20 处 13sp 说明文字不达标
    //   白字 on PRIMARY #54A0FF=2.68:1          → 主按钮字难读
    // 2026-12-26 WCAG 复核：#667795 只在纯白 4.53:1，压在 BG/SOFT/CARD 等米黄浅底只有 3.86–4.44:1；
    //   改 #566681（最差浅底 SOFT 4.95:1）一次覆盖 40+ 处次级文字。主色不变 #2563BE（白字 5.82:1）。
    public static final int SUB       = Color.parseColor("#566681"); // 次文字（浅底 AA 达标）
    public static final int PRIMARY   = Color.parseColor("#2563BE"); // 主色 深蓝（白字 5.82:1）
    public static final int PRIMARY_DK= Color.parseColor("#1E4F9C"); // 主色按下/深蓝字
    public static final int SOFT      = Color.parseColor("#FDEBC8"); // 沙色底（未选中）
    public static final int SOFT_LINE = Color.parseColor("#E8D4A8"); // 沙色描边
    public static final int GREEN     = Color.parseColor("#4FD1A0"); // 答对 柔绿
    public static final int RED       = Color.parseColor("#FF8F9C"); // 答错 柔红
    public static final int YELLOW    = Color.parseColor("#FFD66B"); // 高亮黄
    public static final int ORANGE    = Color.parseColor("#FFB15C"); // 橙（仅装饰，不压文字）
    /** 2.9.69：可压白字的深橙（对比度 4.6:1）。ORANGE 上白字只有 1.80:1 不可用。 */
    public static final int ORANGE_DEEP = Color.parseColor("#B15C00");
    public static final int GOOD_TXT  = Color.parseColor("#1F7A5C"); // 状态成功文字（AA 达标）
    public static final int BAD_TXT   = Color.parseColor("#B3323F"); // 状态警示文字（AA 达标）

    /** 像素描边色（贴纸墨蓝边），与 INK 同色，全项目唯一的描边令牌。 */
    public static final int INK_LINE = Color.parseColor("#2B2A44");
    /** 像素硬投影色（主体右下错位 4dp 的深块）。 */
    public static final int SHADOW    = Color.parseColor("#552B2A44");

    /** 默认圆角（dp）。 */
    public static final int R = 18;

    private Ui() {
    }

    public static int dp(Context ctx, int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    /**
     * 像素贴纸底板（硬直角 + 墨蓝粗描边 + 右下硬投影）。
     * 半径参数只保留语义：≤6dp 的细长元素返回无描边无投影的纯色块；≥16dp 才带硬投影。
     */
    public static PixelShape round(int fill, int radiusDp, Context ctx) {
        if (radiusDp <= 6) return new PixelShape(fill, 0, 0, 0, 0);
        boolean light = luminance(fill) > 0.22 && (fill >>> 24) > 200;
        int outline = light ? INK : 0;
        int ow = light ? Math.max(2, dp(ctx, 2)) : 0;
        int lip = radiusDp >= 16 ? Math.max(2, dp(ctx, 4)) : Math.max(2, dp(ctx, 2));
        int shadow = radiusDp >= 16 && light ? SHADOW : 0;
        return new PixelShape(fill, outline, ow, shadow, lip);
    }

    /** 像素贴纸 + 描边背景（描边色优先，未给时按填充色自动取墨蓝）。 */
    public static PixelShape roundStroke(int fill, int stroke, int wDp, int radiusDp,
                                         Context ctx) {
        if (stroke == 0) return round(fill, radiusDp, ctx);
        int ow = Math.max(2, dp(ctx, wDp));
        boolean light = luminance(fill) > 0.22 && (fill >>> 24) > 200;
        int lip = radiusDp >= 16 ? Math.max(2, dp(ctx, 4)) : Math.max(2, dp(ctx, 2));
        int shadow = radiusDp >= 16 && light ? SHADOW : 0;
        return new PixelShape(fill, stroke, ow, shadow, lip);
    }

    /** 相对亮度（决定要不要自动补墨蓝描边）。 */
    private static double luminance(int c) {
        return (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0;
    }

    /** 竖直渐变背景（暖奶油天空感），用于悬浮/全屏页。 */
    public static GradientDrawable sky(Context ctx) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#FFF7E0"), Color.parseColor("#FDEBC8")});
        return g;
    }

    /** 奶油底卡片，带沙色描边 + 贴纸硬投影，默认下边距 14dp。 */
    public static LinearLayout card(Context ctx) {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(CARD);
        c.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));
        c.setBackground(roundStroke(CARD, SOFT_LINE, 1, R, ctx));
        try {
            c.setElevation(dp(ctx, 3));
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 14);
        c.setLayoutParams(lp);
        return c;
    }

    /** 主按钮：实心卡通蓝、白字、大圆角、足够高。 */
    public static Button primary(Context ctx, String text, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setBackground(round(PRIMARY, R, ctx));
        b.setMinHeight(dp(ctx, 52));
        b.setPadding(dp(ctx, 16), 0, dp(ctx, 16), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 10);
        b.setLayoutParams(lp);
        return b;
    }

    /** 次按钮：浅蓝底、蓝字。 */
    public static Button ghost(Context ctx, String text, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setTextColor(PRIMARY_DK);
        b.setBackground(round(SOFT, R, ctx));
        b.setMinHeight(dp(ctx, 48));
        b.setPadding(dp(ctx, 16), 0, dp(ctx, 16), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 10);
        b.setLayoutParams(lp);
        return b;
    }

    /** 分组小标题（胶囊蓝字）。 */
    public static TextView header(Context ctx, String s) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(15);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setTextColor(PRIMARY_DK);
        t.setPadding(0, dp(ctx, 6), 0, dp(ctx, 8));
        return t;
    }

    /** 大标题。 */
    public static TextView title(Context ctx, String s) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(24);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setTextColor(INK);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        return t;
    }

    /** 说明 / 次要文字。 */
    public static TextView note(Context ctx, String s) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(13);
        t.setTextColor(SUB);
        t.setLineSpacing(dp(ctx, 3), 1f);
        return t;
    }

    /** 圆角输入框。 */
    public static EditText edit(Context ctx, String hint, String val, int inputType) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        if (val != null) {
            e.setText(val);
        }
        e.setTextSize(16);
        e.setTextColor(INK);
        e.setSingleLine(true);
        if (inputType != 0) {
            e.setInputType(inputType);
        }
        e.setBackground(roundStroke(SOFT, SOFT_LINE, 1, 14, ctx));
        e.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 6);
        e.setLayoutParams(lp);
        return e;
    }

    /** 选中 / 未选中胶囊（科目、年级、设备按钮共用）。 */
    public static Button chip(Context ctx, String text, boolean selected, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setTextColor(selected ? Color.WHITE : PRIMARY_DK);
        b.setBackground(round(selected ? PRIMARY : SOFT, 14, ctx));
        b.setPadding(dp(ctx, 4), 0, dp(ctx, 4), 0);
        b.setMinHeight(dp(ctx, 48));
        if (l != null) {
            b.setOnClickListener(l);
        }
        return b;
    }

    /** 答题选项大按钮（白底圆角，文字深色；颜色可被调用方动态改）。 */
    public static Button option(Context ctx, String text, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextSize(20);
        b.setAllCaps(false);
        b.setTextColor(INK);
        b.setBackground(round(CARD, 16, ctx));
        b.setMinHeight(dp(ctx, 0));
        b.setPadding(dp(ctx, 12), dp(ctx, 14), dp(ctx, 12), dp(ctx, 14));
        if (l != null) {
            b.setOnClickListener(l);
        }
        return b;
    }

    public static final int INPUT_NUMBER = InputType.TYPE_CLASS_NUMBER;
    public static final int INPUT_NUMBER_PW =
            InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    public static final int INPUT_TEXT_PW =
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
}
