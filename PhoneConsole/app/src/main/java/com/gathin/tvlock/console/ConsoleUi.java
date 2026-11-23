package com.gathin.tvlock.console;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 运维助手设计系统（Console Design System）。
 *
 * <p><b>为什么要有这个类</b>：改造前 {@code MainActivity} 与 {@code TvDeployActivity}
 * 各自在方法体里硬编码 {@code Color.parseColor("#F5F7FB")}、{@code setTextSize(13)},
 * 同一个「说明文字灰」在两个文件里各写一遍；改一次配色要全文搜索替换，漏一处就出现两套视觉。
 * 现在颜色 / 字号 / 间距 / 圆角只有这一份定义，界面里只允许引用令牌。
 *
 * <p><b>约束</b>：本模块刻意<b>零第三方依赖、零图片资源、零自定义字体</b>。
 * 所有形状都由 {@link GradientDrawable} 在代码里画；字体只用系统默认
 * （日志区用 {@link Typeface#MONOSPACE}，它是系统字体，不是打包进来的字体文件）。
 *
 * <p><b>无障碍</b>：下表每个前景/背景组合的对比度都是按 WCAG 2.1 相对亮度公式
 * 逐对算出来的实测值（不是估的），正文文字全部 ≥ 4.5:1（AA），
 * 见 {@code docs/57-手机端运维助手-UI重构规格.md} 的完整实测表。
 *
 * <p><b>与另外两个 App 的关系</b>：主色 {@link #PRIMARY} #2563BE 与次文字 {@link #SUB}
 * #5A6B82 和 PhoneGuard 的 {@code Ui.java} 是同一支蓝色家族，
 * 避免三个 App 装在同一台手机上像三家公司做的；但运维助手是「成年人在客户家里干活的工具」，
 * 所以底色更中性（#F4F6FA 而非卡通浅蓝）、字形更紧、日志区改用深色。
 */
public final class ConsoleUi {

    private ConsoleUi() {
    }

    // ══════════════════════ 颜色令牌 ══════════════════════
    // 写成 0xAARRGGBB 字面量而不是 Color.parseColor()：常量在编译期求值，
    // 不会因为一个手滑的非法字符串在启动时抛 IllegalArgumentException。

    /** 页面底色（中性冷灰，比改造前的 #F5F7FB 稍深，好让白卡片浮起来）。 */
    public static final int BG = 0xFFF4F6FA;
    /** 卡片底色。 */
    public static final int CARD = 0xFFFFFFFF;
    /** 主文字 / 标题。白底 15.70:1。 */
    public static final int INK = 0xFF16233B;
    /** 次文字：说明、字段标签、副标题。白底 5.44:1、页面底 5.03:1。 */
    public static final int SUB = 0xFF5A6B82;
    /**
     * 极弱文字：版本号、脚注。白底 5.18:1、页面底 4.79:1。
     *
     * <p>取值被 AA 顶死了：它比 {@link #SUB} 只浅一点点（5.44 → 5.18），
     * 再浅一档（如 #6B7A8F = 4.37:1）就跌破 4.5:1。所以这一层的层级感
     * <b>靠字号（12sp vs 14sp）和位置承载，不靠颜色</b>——12sp 已经是本 App 的下限。
     */
    public static final int FAINT = 0xFF5F6E85;

    /** 卡片描边 / 分隔线。纯装饰，不承担信息传达（对比度 1.23:1，见文档说明）。 */
    public static final int LINE = 0xFFE3E8F0;
    /** 输入框描边：白底 3.25:1，满足 WCAG 1.4.11 对「控件边界」的 3:1 要求。 */
    public static final int FIELD_STROKE = 0xFF7C90AE;
    /** 输入框底色（比卡片略灰，让「可输入」和「只读」一眼可分）。 */
    public static final int FIELD_BG = 0xFFFFFFFF;

    /** 主色：白字 5.82:1，白底上作文字 5.82:1。 */
    public static final int PRIMARY = 0xFF2563BE;
    /** 主色深：次级按钮文字、按下态。白底 7.91:1，浅蓝底 6.90:1。 */
    public static final int PRIMARY_DK = 0xFF1E4F9C;
    /** 主色浅底：次级按钮 / 选中态底色。 */
    public static final int PRIMARY_SOFT = 0xFFE8F0FD;
    /** 主色浅底按下态。 */
    public static final int PRIMARY_SOFT_DN = 0xFFD7E3FA;

    /** 中性浅底：未选中的胶囊、进度条轨道。 */
    public static final int NEUTRAL_SOFT = 0xFFEEF1F6;

    /** 成功色（文字）：白底 5.02:1。 */
    public static final int GOOD = 0xFF1B7F4B;
    /** 成功浅底。配 {@link #GOOD} 文字 4.54:1。 */
    public static final int GOOD_SOFT = 0xFFE9F7EF;

    /** 危险色（填充）：白字 5.58:1。 */
    public static final int DANGER = 0xFFC0323C;
    /** 危险色（文字/描边）：白底 6.48:1，浅红底 5.68:1。 */
    public static final int DANGER_TXT = 0xFFB02B34;
    /** 危险浅底。 */
    public static final int DANGER_SOFT = 0xFFFDECEE;

    /** 警告文字：浅黄底 5.81:1。 */
    public static final int WARN_TXT = 0xFF8A5300;
    /** 警告浅底。 */
    public static final int WARN_SOFT = 0xFFFFF4E0;

    /** 日志区底色（深色，与浅色控制区分开：一眼看出「这是机器的输出」）。 */
    public static final int LOG_BG = 0xFF0F1826;
    /** 日志正文：#CBD8E8 on #0F1826 = 12.32:1。 */
    public static final int LOG_TXT = 0xFFCBD8E8;
    /** 日志时间戳：#8A9CB4 on #0F1826 = 6.36:1。 */
    public static final int LOG_DIM = 0xFF8A9CB4;
    /** 日志成功行：#5BD6A4 = 9.84:1。 */
    public static final int LOG_OK = 0xFF5BD6A4;
    /** 日志失败行：#FF9AA2 = 8.82:1。 */
    public static final int LOG_ERR = 0xFFFF9AA2;
    /** 日志警告行：#FFC46B = 11.33:1。 */
    public static final int LOG_WARN = 0xFFFFC46B;

    // ══════════════════════ 字号阶梯（sp） ══════════════════════
    // 6 档，步进 2sp 到 18sp 后 +4。界面里不允许出现这 6 个以外的字号。

    /** 12sp · 日志正文、版本号、脚注。 */
    public static final int T_CAP = 12;
    /** 14sp · 说明文字、字段标签、胶囊、卡片副标题。 */
    public static final int T_SUB = 14;
    /** 16sp · 正文、输入框内容。 */
    public static final int T_BODY = 16;
    /** 18sp · 卡片标题。 */
    public static final int T_H2 = 18;
    /** 22sp · 页面主标题。 */
    public static final int T_H1 = 22;

    // ══════════════════════ 间距栅格（dp） ══════════════════════
    // 4dp 基准。界面里所有 margin / padding 必须取自这一组。

    public static final int S1 = 4;
    public static final int S2 = 8;
    public static final int S3 = 12;
    public static final int S4 = 16;
    public static final int S6 = 24;
    public static final int S8 = 32;
    public static final int S10 = 40;
    public static final int S12 = 48;

    // ══════════════════════ 圆角（dp） ══════════════════════

    /** 10dp · 输入框、日志块、小徽标。 */
    public static final int R_SM = 10;
    /** 12dp · 按钮、状态条。 */
    public static final int R_MD = 12;
    /** 16dp · 卡片。 */
    public static final int R_LG = 16;

    /** 所有可点区域的最小高度（dp）。低于 44dp 的触摸目标在单手操作时点不准。 */
    public static final int TOUCH = 48;

    // ══════════════════════ 基础工具 ══════════════════════

    public static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 纯色圆角矩形。界面里所有背景都必须经这里画，不要各写各的。 */
    public static GradientDrawable round(Context c, int fill, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** 圆角 + 描边。 */
    public static GradientDrawable roundStroke(Context c, int fill, int stroke, int strokeDp,
                                               int radiusDp) {
        GradientDrawable g = round(c, fill, radiusDp);
        g.setStroke(dp(c, strokeDp), stroke);
        return g;
    }

    /**
     * 给任意形状套一层涟漪。圆角形状的涟漪用同形状做遮罩，不会溢出到方角。
     *
     * <p>用 RippleDrawable 而不是 StateListDrawable：涟漪是叠加的，
     * 不需要为每一种背景色再准备一份「按下态」颜色，加一种按钮就少一处漏配。
     */
    public static Drawable pressable(Context c, Drawable content, int radiusDp) {
        ColorStateList csl = ColorStateList.valueOf(0x1A0B1D33);
        Drawable mask = round(c, 0xFFFFFFFF, radiusDp);
        return new RippleDrawable(csl, content, mask);
    }

    // ══════════════════════ 容器 ══════════════════════

    /**
     * 整页外壳：竖向 LinearLayout + 统一内边距。
     * 调用方拿到的就是「内容根」，往里 addView 即可。
     */
    public static LinearLayout page(Context c) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, S4);
        root.setPadding(p, dp(c, S3), p, dp(c, S8));
        return root;
    }

    /**
     * 白卡片：16dp 内边距、16dp 圆角、1dp 描边、2dp 投影。
     * 注意投影靠 {@code setElevation} —— 它按背景 drawable 的轮廓画，圆角会被正确跟随，
     * 不需要 CardView（那个要引 AndroidX）。
     */
    public static LinearLayout card(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, S4);
        box.setPadding(p, dp(c, S3), p, dp(c, S3));
        box.setBackground(roundStroke(c, CARD, LINE, 1, R_LG));
        box.setElevation(dp(c, 2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, S3);
        box.setLayoutParams(lp);
        return box;
    }

    /** 卡片标题（18sp / 半粗 / {@link #INK}）。 */
    public static TextView cardTitle(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(T_H2);
        t.setTextColor(INK);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 卡片副标题（14sp / {@link #SUB}），给标题下一行用，自带 6dp 上间距。 */
    public static TextView cardSub(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(T_SUB);
        t.setTextColor(SUB);
        t.setLineSpacing(dp(c, 3), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 6);
        t.setLayoutParams(lp);
        return t;
    }

    /** 页面主标题（22sp / 粗）。 */
    public static TextView pageTitle(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(T_H1);
        t.setTextColor(INK);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 通用说明文字（14sp / {@link #SUB}），可带上下间距。 */
    public static TextView note(Context c, String text, int topDp) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(T_SUB);
        t.setTextColor(SUB);
        t.setLineSpacing(dp(c, 4), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        t.setLayoutParams(lp);
        return t;
    }

    /** 整宽横向行（等分）。 */
    public static LinearLayout row(Context c, int topDp) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        r.setLayoutParams(lp);
        return r;
    }

    /** 行内子视图的等分参数（第二个及以后的元素左边留 8dp 槽）。 */
    public static LinearLayout.LayoutParams slot(Context c, boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!first) {
            lp.leftMargin = dp(c, S2);
        }
        return lp;
    }

    // ══════════════════════ 按钮 ══════════════════════
    // 四级权重，全 App 只允许这四种：
    //   PRIMARY  实心主色 —— 一屏最多一个，就是「用户来这里要干的那件事」
    //   SECONDARY 浅蓝底  —— 同一任务里的次要动作
    //   OUTLINE  白底描边 —— 跨任务跳转、低频动作
    //   DANGER   白底红边 —— 会改变客户侧状态且不好撤回的动作（必须再确认）

    private static Button base(Context c, String text, int fill, int stroke, int textColor,
                               boolean bold) {
        Button b = new Button(c);
        b.setText(text);
        b.setTextSize(T_BODY - 1);          // 15sp
        b.setTextColor(textColor);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        // 系统 Button 自带最小高宽与内部 inset，不清掉会对不齐 48dp 栅格
        b.setMinHeight(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinimumWidth(0);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);        // 否则按下会有一层 Material 阴影在跳
        b.setPadding(dp(c, S4), 0, dp(c, S4), 0);
        b.setBackground(pressable(c, roundStroke(c, fill, stroke, stroke == 0 ? 0 : 1, R_MD),
                R_MD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(c, TOUCH));
        lp.topMargin = dp(c, S3);
        b.setLayoutParams(lp);
        return b;
    }

    /** 主按钮：实心主色 + 白字。一屏最多一个。 */
    public static Button primary(Context c, String text, View.OnClickListener l) {
        Button b = base(c, text, PRIMARY, 0, 0xFFFFFFFF, true);
        b.setOnClickListener(l);
        return b;
    }

    /** 次按钮：浅蓝底 + 深蓝字。 */
    public static Button secondary(Context c, String text, View.OnClickListener l) {
        Button b = base(c, text, PRIMARY_SOFT, 0, PRIMARY_DK, false);
        b.setOnClickListener(l);
        return b;
    }

    /** 三级按钮：白底 + 描边 + 主文字色。用于低权重、跨任务的跳转。 */
    public static Button outline(Context c, String text, View.OnClickListener l) {
        Button b = base(c, text, CARD, FIELD_STROKE, INK, false);
        b.setOnClickListener(l);
        return b;
    }

    /** 危险按钮：白底 + 红描边 + 红字。不填满红色，避免它成为视觉焦点。 */
    public static Button danger(Context c, String text, View.OnClickListener l) {
        Button b = base(c, text, CARD, DANGER, DANGER_TXT, false);
        b.setOnClickListener(l);
        return b;
    }

    /** 文字按钮（无底、无描边，只有 48dp 触摸区）。用于「展开 / 复制 / 清空 / 设置」。 */
    public static Button textButton(Context c, String text, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setTextSize(T_SUB);
        b.setTextColor(PRIMARY);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinHeight(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinimumWidth(0);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setPadding(dp(c, S2), 0, dp(c, S2), 0);
        b.setBackground(pressable(c, round(c, 0x00000000, R_SM), R_SM));
        b.setOnClickListener(l);
        return b;
    }

    /** 把已有按钮改成「禁用」外观 + 不可点。 */
    public static void setEnabled(Context c, Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.45f);
    }

    // ══════════════════════ 胶囊 / 徽标 ══════════════════════

    /**
     * 可选中的胶囊（例如「30 天 / 90 天 / 365 天」）。
     * 选中 = 实心主色白字；未选中 = 中性浅底深色字。
     */
    public static Button chip(Context c, String text, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setTextSize(T_SUB);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinimumWidth(0);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setPadding(dp(c, S2), 0, dp(c, S2), 0);
        b.setOnClickListener(l);
        setChipSelected(c, b, false);
        return b;
    }

    /** 刷新胶囊的选中态（选中实心 / 未选中浅底）。 */
    public static void setChipSelected(Context c, Button b, boolean selected) {
        b.setTextColor(selected ? 0xFFFFFFFF : SUB);
        b.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setBackground(pressable(c,
                round(c, selected ? PRIMARY : NEUTRAL_SOFT, R_SM), R_SM));
        LinearLayout.LayoutParams lp = b.getLayoutParams() instanceof LinearLayout.LayoutParams
                ? (LinearLayout.LayoutParams) b.getLayoutParams() : null;
        if (lp != null) {
            lp.height = dp(c, TOUCH - 4);   // 44dp：一排 3~4 个胶囊时的折中高度
            b.setLayoutParams(lp);
        }
    }

    /**
     * 只读状态徽标（在线 / 离线 / 已装知守电视端 / 剩余天数）。
     * 与 chip 的区别：不可点、更小、不参与布局权重。
     */
    public static TextView badge(Context c, String text, int fg, int bg) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(T_CAP);
        t.setTextColor(fg);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setPadding(dp(c, S2), dp(c, 3), dp(c, S2), dp(c, 3));
        t.setBackground(round(c, bg, 6));
        return t;
    }

    // ══════════════════════ 表单 ══════════════════════

    /**
     * 带标签的输入框块（标签在上、输入框在下），整体作为一个 LinearLayout 返回。
     * 标签与输入框同处一个容器，是为了让「标签 ↔ 输入框」的间距不受外部布局影响。
     */
    public static LinearLayout field(Context c, String label, String hint, String value,
                                     int inputType) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(c, S3);
        box.setLayoutParams(blp);

        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(T_SUB);
        t.setTextColor(SUB);
        t.setIncludeFontPadding(false);
        box.addView(t);

        EditText e = input(c, hint, value, inputType);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(c, TOUCH));
        elp.topMargin = dp(c, S2);
        box.addView(e, elp);
        return box;
    }

    /** 裸输入框（无标签），高度 48dp、圆角 10dp、1dp 描边。 */
    public static EditText input(Context c, String hint, String value, int inputType) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setHintTextColor(FAINT);
        if (value != null) {
            e.setText(value);
        }
        e.setTextSize(T_BODY);
        e.setTextColor(INK);
        e.setSingleLine(true);
        e.setIncludeFontPadding(false);
        if (inputType != 0) {
            e.setInputType(inputType);
        }
        e.setBackground(roundStroke(c, FIELD_BG, FIELD_STROKE, 1, R_SM));
        e.setPadding(dp(c, S3), 0, dp(c, S3), 0);
        return e;
    }

    public static final int INPUT_TEXT = InputType.TYPE_CLASS_TEXT;
    public static final int INPUT_NUMBER = InputType.TYPE_CLASS_NUMBER;
    public static final int INPUT_PASSWORD =
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;

    // ══════════════════════ 日志 ══════════════════════

    /** 日志正文 TextView：深底、等宽字体、12sp、可选中。 */
    public static TextView logText(Context c) {
        TextView t = new TextView(c);
        t.setTextSize(T_CAP);
        t.setTextColor(LOG_TXT);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setLineSpacing(dp(c, 4), 1f);
        t.setPadding(dp(c, S3), dp(c, S3), dp(c, S3), dp(c, S3));
        return t;
    }

    /**
     * 给日志着色：时间戳压暗，{} 开头的成功行整行绿、✗ 开头的失败行整行红、⚠/! 开头的警告行琥珀。
     *
     * <p>整行着色而不是只给符号着色 —— 运维在客户家里是「扫一眼找红色」，不是「逐字读」。
     * 颜色只是<em>冗余</em>编码：符号本身（✓/✗）在灰度下同样可分辨，不违反 1.4.1。
     */
    public static CharSequence colorize(String text) {
        SpannableStringBuilder b = new SpannableStringBuilder(text);
        int i = 0;
        int n = text.length();
        while (i < n) {
            int nl = text.indexOf('\n', i);
            int end = nl < 0 ? n : nl;
            // 跳过 "[HH:mm:ss] " 前缀
            int after = text.indexOf(']', i);
            int body = (after >= 0 && after < end) ? after + 1 : i;
            while (body < end && text.charAt(body) == ' ') {
                body++;
            }
            int color = 0;
            if (body < end) {
                char ch = text.charAt(body);
                if (ch == '\u2713') {           // ✓
                    color = LOG_OK;
                } else if (ch == '\u2717') {    // ✗
                    color = LOG_ERR;
                } else if (ch == '\u26A0' || ch == '!') {   // ⚠ / !
                    color = LOG_WARN;
                }
            }
            if (after >= 0 && after < end) {
                b.setSpan(new ForegroundColorSpan(LOG_DIM), i, after + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (color != 0) {
                b.setSpan(new ForegroundColorSpan(color), body, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            i = end + 1;
        }
        return b;
    }

    /** 深色圆角日志底板。 */
    public static GradientDrawable logPad(Context c) {
        return round(c, LOG_BG, R_SM);
    }

    // ══════════════════════ 窗口 ══════════════════════

    /**
     * 统一窗口外观：页面底色 + 状态栏同色 + 浅色状态栏图标。
     * {@code Theme.Material.Light.NoActionBar} 默认状态栏是深色，会和浅底撞色。
     */
    public static void applyWindow(Activity a) {
        android.view.Window w = a.getWindow();
        w.setBackgroundDrawable(round(a, BG, 0));
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
        View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility()
                | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
    }
}
