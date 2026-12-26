package com.gathin.tvlock.guard;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Calendar;

/**
 * 主题套件：按「时间 + 系统深色 + 家长偏好」决定当前用哪套配色。
 *
 * <p>解决用户原话：「白色弹出来太晃眼了」。根因是 AndroidManifest 把主题硬编码成
 * {@code Theme.Material.Light.NoActionBar}，所有系统对话框都是纯白（#FFFFFF），
 * 夜里看非常刺眼。
 *
 * <p><b>硬约束</b>（务必遵守，否则会动到孩子端答题页已被认可的观感）：
 * <ul>
 *   <li>只<b>新增</b>文件和方法，不改 {@code Ui.java} 既有色值（家长端与答题页共享）；</li>
 *   <li>不改 {@code KidsUi} 既有常量（只加），孩子端闯关观感保持不变；</li>
 *   <li>判分 / 重练 / 书写 / 讲解 / 音乐 / 返回原应用等主流程逻辑一律不碰。</li>
 * </ul>
 *
 * <p>三档主题：{@link #MODE_DAY} 白天（保持现有浅色暖白）、
 * {@link #MODE_NIGHT} 夜间（深蓝底 + 柔和字，不刺眼）、
 * {@link #MODE_AUTO} 跟随时间（19:30–06:30 视为夜间）+ 系统深色优先。
 */
public final class ThemeKit {

    /** 家长选择：跟随时间/系统自动切换（默认）。 */
    public static final int MODE_AUTO = 0;
    /** 家长选择：永远白天浅色。 */
    public static final int MODE_DAY = 1;
    /** 家长选择：永远夜间深色。 */
    public static final int MODE_NIGHT = 2;

    private static final String PREFS = "guard";
    private static final String KEY_THEME_MODE = "theme_mode";

    /** 夜间起点（含）：19 点 30 分。 */
    private static final int NIGHT_START_MIN = 19 * 60 + 30;
    /** 夜间终点（不含）：早上 6 点 30 分。 */
    private static final int NIGHT_END_MIN = 6 * 60 + 30;

    // ── 白天（沿用现有暖白观感，与 KidsUi.PAGE/PANEL_BG 同族）──
    private static final int DAY_DIALOG_BG = 0xFFFFF6E5;   // 暖白，非纯白
    private static final int DAY_DIALOG_TXT = 0xFF1F3B73;
    private static final int DAY_DIALOG_SUB = 0xFF5B6B8C;

    // ── 夜间（深蓝底，压低亮度；文字对比度均 ≥ 4.5:1）──
    private static final int NIGHT_DIALOG_BG = 0xFF14203A;
    private static final int NIGHT_DIALOG_TXT = 0xFFE8EEF9;
    private static final int NIGHT_DIALOG_SUB = 0xFFA9B8D1;
    /** 夜间弹层上暗色业务状态字的浅色映射（2026-12-26 WCAG 复核）。 */
    private static final int NIGHT_BAD_TXT = 0xFFFF9EB0;   // 压 #243453 = 6.37:1
    private static final int NIGHT_OK_TXT  = 0xFF7BE0B8;   // 压 #243453 = 7.80:1

    private ThemeKit() {
    }

    // ───────────────────────── 偏好 ─────────────────────────

    public static int mode(Context ctx) {
        try {
            return prefs(ctx).getInt(KEY_THEME_MODE, MODE_AUTO);
        } catch (Throwable t) {
            return MODE_AUTO;
        }
    }

    public static void setMode(Context ctx, int mode) {
        try {
            prefs(ctx).edit().putInt(KEY_THEME_MODE, mode).apply();
        } catch (Throwable ignored) {
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ───────────────────────── 判定 ─────────────────────────

    /** 当前是否该用夜间配色。 */
    public static boolean isNight(Context ctx) {
        int m = mode(ctx);
        if (m == MODE_DAY) return false;
        if (m == MODE_NIGHT) return true;
        // MODE_AUTO：系统深色优先级最高（家长/系统已明确要深色就尊重）
        if (systemDark(ctx)) return true;
        return inNightHours();
    }

    /** 系统是否处于深色模式（Android 10+）。 */
    public static boolean systemDark(Context ctx) {
        try {
            int f = ctx.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
            return f == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 是否落在夜间时段（跨零点，例如 23:10 与 03:20 都算）。 */
    public static boolean inNightHours() {
        Calendar c = Calendar.getInstance();
        int min = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        return min >= NIGHT_START_MIN || min < NIGHT_END_MIN;
    }

    // ───────────────────────── 取色 ─────────────────────────

    /** 对话框/弹层背景色。 */
    public static int dialogBg(Context ctx) {
        return isNight(ctx) ? NIGHT_DIALOG_BG : DAY_DIALOG_BG;
    }

    /** 对话框正文（标题、主文字）颜色。 */
    public static int dialogText(Context ctx) {
        return isNight(ctx) ? NIGHT_DIALOG_TXT : DAY_DIALOG_TXT;
    }

    /** 对话框次要说明文字颜色。 */
    public static int dialogSubText(Context ctx) {
        return isNight(ctx) ? NIGHT_DIALOG_SUB : DAY_DIALOG_SUB;
    }

    /** 分隔线。 */
    public static int dialogDivider(Context ctx) {
        return isNight(ctx) ? 0xFF243453 : 0xFFE3E8F0;
    }

    /**
     * 主题化一个系统 {@link android.app.AlertDialog} 窗口。
     *
     * <p>调用时机：{@code dlg.show()} 之后。做法是最小侵入——只给 Window 刷背景
     * 和把根布局里的 TextView 染色，不重建视图、不动业务逻辑，因此不会影响
     * 任何既有对话框的排版与点击行为。
     *
     * <p>为什么不用 {@code Theme.Material.Dark.*} 整体换主题：那样会牵动
     * 所有既有 Activity 的系统控件外观（按钮、EditText 等），回归面太大，
     * 而用户要的只是「白底别晃眼」。
     */
    public static void apply(android.app.AlertDialog dlg, Context ctx) {
        if (dlg == null || ctx == null) return;
        try {
            Window w = dlg.getWindow();
            if (w == null) return;
            int bg = dialogBg(ctx);
            // 圆角背景：与卡片观感一致
            w.setBackgroundDrawable(roundRect(bg, ctx));
            // 状态栏/导航栏跟随，避免顶部仍刺眼
            if (isNight(ctx)) {
                w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                w.setStatusBarColor(NIGHT_DIALOG_BG);
                w.setNavigationBarColor(NIGHT_DIALOG_BG);
            }
            View decor = w.getDecorView();
            if (decor != null) {
                tintTexts(decor, ctx);
                if (isNight(ctx)) {
                    // 深色弹窗里若还嵌着白底输入框/白卡片，依然刺眼 —— 一并压暗
                    darkenSurfaces(decor, ctx);
                }
            }
            // apply() 通常在 show() 之前调用，那时内容视图还没挂到窗口上，
            // 递归会漏掉里面的格子（实测「我的档案」的 16 个头像格仍是亮底）。
            // 所以在真正显示完再走一遍，两趟都用同一套规则，重复执行是幂等的。
            dlg.setOnShowListener(d -> {
                try {
                    View dv = dlg.getWindow() == null ? null : dlg.getWindow().getDecorView();
                    if (dv == null) return;
                    tintTexts(dv, ctx);
                    if (isNight(ctx)) darkenSurfaces(dv, ctx);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
            // 主题化失败绝不能影响对话框本身可用
        }
    }

    // ── 深层压暗：把「浅底控件」换成夜间表面色，并保证其上文字变浅 ──

    /** 夜间表面色（比弹窗底色略亮一档，保留层次感）。 */
    private static final int NIGHT_SURFACE = 0xFF1E2C4A;
    private static final int NIGHT_SURFACE_2 = 0xFF243453;

    /**
     * 把视图树里「近白的背景」压成夜间表面色。
     *
     * <p>做法是两趟：先收集并替换浅底控件，再对它们的子树强制浅色文字。
     * 必须成对处理——只压背景不调文字会变成「黑底黑字」，比原来更糟。
     */
    private static void darkenSurfaces(View root, Context ctx) {
        java.util.List<View> changed = new java.util.ArrayList<>();
        collectDarken(root, changed);
        for (int i = 0; i < changed.size(); i++) {
            forceLightText(changed.get(i), ctx);
        }
    }

    private static void collectDarken(View v, java.util.List<View> changed) {
        if (v == null) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectDarken(g.getChildAt(i), changed);
            }
            return;
        }
        android.graphics.drawable.Drawable bg = v.getBackground();
        int solid;
        try {
            if (bg instanceof PixelShape) {
                // 像素贴纸：直接读填充色，保留描边与硬投影，只把亮底换成夜间表面色。
                solid = ((PixelShape) bg).getFillColor();
            } else if (bg instanceof android.graphics.drawable.GradientDrawable) {
                android.graphics.drawable.GradientDrawable gd =
                        (android.graphics.drawable.GradientDrawable) bg.mutate();
                android.content.res.ColorStateList cs = gd.getColor();
                if (cs == null) return;
                solid = cs.getDefaultColor();
                // 圆角路径：替换为同圆角的夜间 GradientDrawable
                if (!isVeryLight(solid)) return;
                float radius;
                try {
                    radius = gd.getCornerRadius();
                } catch (Throwable t) {
                    radius = dp(v.getContext(), 12);
                }
                android.graphics.drawable.GradientDrawable n =
                        new android.graphics.drawable.GradientDrawable();
                n.setColor(isNearWhite(solid) ? NIGHT_SURFACE : NIGHT_SURFACE_2);
                if (radius > 0) n.setCornerRadius(radius);
                v.setBackground(n);
                changed.add(v);
                return;
            } else {
                return;
            }
        } catch (Throwable t) {
            return;
        }
        // 只处理「很亮」的底（白卡片、浅蓝输入框）；绿色/红色等状态色保持原样
        if (!isVeryLight(solid)) return;
        PixelShape n = ((PixelShape) bg).withFill(
                isNearWhite(solid) ? NIGHT_SURFACE : NIGHT_SURFACE_2);
        v.setBackground(n);
        changed.add(v);
    }

    /** 很亮但有明显色调（浅蓝/浅粉等）也一起压暗；阈值取亮度 0.72。 */
    private static boolean isVeryLight(int c) {
        double lum = (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0;
        return lum > 0.72;
    }

    /** 把这些控件子树里所有文字改成浅色（被压暗的容器上必须配浅字）。 */
    private static void forceLightText(View v, Context ctx) {
        if (v == null) return;
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            // 深色默认字与暗色业务字（墨蓝/深红/深绿/灰蓝）在夜间压暗表面上都会掉到 1.1–3.1:1，统一映射到浅色
            int night = nightText(t.getCurrentTextColor(), ctx);
            if (night != 0) {
                t.setTextColor(night);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                forceLightText(g.getChildAt(i), ctx);
            }
        }
    }

    /** 返回夜间模式下该文字色的安全替代色；白天或无需转换时返回 0。 */
    private static int nightText(int cur, Context ctx) {
        if (!isNight(ctx)) return 0;
        int argb = cur | 0xFF000000;
        if (argb == KidsUi.INK || argb == 0xFF1F3B73) return NIGHT_DIALOG_TXT;
        if (argb == KidsUi.BAD_TXT || argb == Ui.BAD_TXT) return NIGHT_BAD_TXT;
        if (argb == KidsUi.OK_TXT || argb == Ui.GOOD_TXT) return NIGHT_OK_TXT;
        if (argb == KidsUi.MUTED || argb == Ui.SUB) return NIGHT_DIALOG_SUB;
        if (isNearBlack(cur) || Color.red(cur) == Color.green(cur)) return dialogText(ctx);
        return 0;
    }

    private static android.graphics.drawable.Drawable roundRect(int color, Context ctx) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(ctx, 18));
        return g;
    }

    /** 递归把 TextView 染色（只改颜色，不改字号/布局）。 */
    private static void tintTexts(View v, Context ctx) {
        if (v == null) return;
        int txt = dialogText(ctx);
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            int cur = t.getCurrentTextColor();
            // 只处理「接近白/接近黑」的默认色，避免覆盖业务方刻意设置的状态色
            if (isNearWhite(cur)) {
                t.setTextColor(txt);
            } else if (isNight(ctx) && isNearBlack(cur)) {
                t.setTextColor(txt);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                tintTexts(g.getChildAt(i), ctx);
            }
        }
    }

    private static boolean isNearWhite(int c) {
        return Color.red(c) > 235 && Color.green(c) > 235 && Color.blue(c) > 235;
    }

    private static boolean isNearBlack(int c) {
        return Color.red(c) < 40 && Color.green(c) < 40 && Color.blue(c) < 40;
    }

    /** 给 Activity 刷窗口底色（避免启动瞬间闪白）。 */
    public static void applyActivityBackground(Activity act) {
        if (act == null) return;
        try {
            if (!isNight(act)) return;
            Window w = act.getWindow();
            if (w == null) return;
            w.setBackgroundDrawable(new ColorDrawable(NIGHT_DIALOG_BG));
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(NIGHT_DIALOG_BG);
            w.setNavigationBarColor(NIGHT_DIALOG_BG);
        } catch (Throwable ignored) {
        }
    }

    /** 构造一个已套好主题的列表容器（供家长端弹层复用）。 */
    public static LinearLayout themedBox(Context ctx) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 16);
        box.setPadding(pad, pad, pad, pad);
        box.setBackgroundColor(dialogBg(ctx));
        return box;
    }

    /** 构造一个已套好主题的滚动容器。 */
    public static ScrollView themedScroll(Context ctx, View child) {
        ScrollView sv = new ScrollView(ctx);
        sv.setBackgroundColor(dialogBg(ctx));
        sv.addView(child, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    public static int dp(Context ctx, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics());
    }
}
