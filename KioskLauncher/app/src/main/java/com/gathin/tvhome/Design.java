package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;

/**
 * Design —— 全项目唯一的视觉令牌表（2.0.0 · 设计系统落地）。
 *
 * <p>为什么要有这个类：1.x 期间每个界面各自在文件头写一串 {@code Color.rgb(...)}，
 * 同一个「卡片蓝」在 QuizActivity / ParentSettingsActivity / PauseChooser / LicenseActivity
 * 里各抄了一遍，字号也是散落的魔法数字。改一次配色要改四个文件、漏一个就出现两套视觉。
 * 现在颜色、字号、间距、圆角只有这一份定义，界面里只允许引用令牌。
 *
 * <p><b>2.2 像素风卡通改版</b>：令牌从「圆润柔和」换成「贴纸像素」——页面底色暖奶油、焦点橙、
 * 描边统一墨蓝；圆角不再使用，所有底板走 {@link #round}，底层由 {@link PixelBox}
 * 画出硬直角、粗墨线和右下硬投影。
 *
 * <p><b>字号纪律（TV 主交互区）</b>：可聚焦控件与主信息一律 ≥ {@link #T_MIN}（18sp）。
 * 电视的观看距离是手机的 4~6 倍，18sp 相当于手机上的 11sp，已经是下限；
 * 再小的字（版本号、图表坐标）只允许出现在「非交互的辅助信息」上。
 *
 * <p>本类只依赖 {@link PixelBox}（一个 drawable 工具方法），
 * 其余都是纯常量，方便被任何界面引用。
 */
public final class Design {

    private Design() {
    }

    // ────────────────────────── 颜色 ──────────────────────────

    /** 页面底色（奶油底，像素贴纸的底纸）。 */
    public static final int BG = 0xFFFFF4D9;
    /** 卡片 / 未聚焦控件底色（白）。 */
    public static final int SURFACE = 0xFFFFFDF4;
    /** 次级表面（图表空柱、分隔，沙色）。 */
    public static final int SURFACE_2 = 0xFFFDEBC8;
    /** 三级表面（刻度、弱分隔，深沙色）。 */
    public static final int SURFACE_3 = 0xFFE8D4A8;

    /** 品牌主色 / 焦点态（橙）。全项目焦点只允许这一种橙，配墨蓝描边最跳。 */
    /** 2026-12-23 对比度修正：白字在其上的对比度需 ≥4.5（原 #FF8A3D 仅 2.35）。 */
    public static final int FOCUS = 0xFFB74A0E;
    /** 已选中（选中项填充，青绿以区别于焦点橙）。 */
    /** 2026-12-23 对比度修正：白字在原 #3DD68C 上仅 1.88。 */
    public static final int SELECTED = 0xFF177A50;
    /** 正确 / 通过（翠绿）。 */
    /** 2026-12-23 对比度修正：SUCCESS 自身当文字用时在 BG/SURFACE_2/SURFACE_3 上均需 ≥3.0。 */
    public static final int SUCCESS = 0xFF1E7F4F;
    /** 错误 / 答错（纯红）。 */
    public static final int DANGER = 0xFFE5484D;
    /** 警告文字（琥珀）。 */
    public static final int WARN = 0xFFE08314;
    /** 提示横幅底色（奶油黄）。 */
    public static final int AMBER_BG = 0xFFFFE07A;

    /** 主文字（墨蓝）。 */
    public static final int TEXT = 0xFF2B2A44;
    /** 次级文字（说明、单位、副标题）。 */
    /** 2026-12-23 对比度修正：TEXT_DIM 压在 SURFACE_3 上原 4.38，不足 4.5。 */
    public static final int TEXT_DIM = 0xFF4C4A66;
    /** 三级文字（脚注、版本号）。 */
    /** 2026-12-23 对比度修正：TEXT_FAINT 当脚注在 BG 上原 3.67，不足 4.5。 */
    public static final int TEXT_FAINT = 0xFF6B6884;

    /** 休息页底色（浅薄荷，与答题页刻意区分：一个是"停下来"，一个是"做件事"）。 */
    public static final int REST_BG = 0xFFE8F7F0;
    /** 休息页主文字。 */
    public static final int REST_TEXT = 0xFF2B2A44;
    /** 休息页次级文字。 */
    public static final int REST_DIM = 0xFF5E5C7A;
    /** 休息页数字键底色。 */
    public static final int REST_KEY = 0xFFFFFDF4;

    /** 像素描边色（所有贴纸的墨蓝边），全项目唯一的描边令牌。 */
    public static final int INK = 0xFF2B2A44;
    /** 像素硬投影色（主体右下错位 4dp 的深块）。 */
    public static final int SHADOW = 0x552B2A44;

    /** 桌面 HUD 的半透明底（压在壁纸/视频上，保证任何壁纸下都读得清，保留深色）。 */
    public static final int HUD_BG = 0xB30B1220;

    // ────────────────────────── 字号阶梯（sp） ──────────────────────────

    /** 超大数字（倒计时、机器码）。 */
    public static final int T_DISPLAY = 64;
    /** 大数字（结算页对错数）。 */
    public static final int T_HERO = 46;
    /** 页面主标题 / 题干。 */
    public static final int T_TITLE = 34;
    /** 区块标题。 */
    public static final int T_HEAD = 30;
    /** 副标题 / 选项文字。 */
    public static final int T_SUB = 28;
    /** 正文。 */
    public static final int T_BODY = 24;
    /** 列表项 / 按钮。 */
    public static final int T_LABEL = 22;
    /** 次级信息 / 说明。 */
    public static final int T_CAP = 20;
    /** 下限：主交互区最小字号，不允许更小。 */
    public static final int T_MIN = 18;

    // ────────────────────────── 间距（dp） ──────────────────────────

    public static final int S_XS = 4;
    public static final int S_SM = 8;
    public static final int S_MD = 12;
    public static final int S_LG = 16;
    public static final int S_XL = 24;
    public static final int S_2XL = 32;

    // ────────────────────────── 圆角（dp） ──────────────────────────

    public static final int R_SM = 12;
    public static final int R_MD = 16;
    public static final int R_LG = 24;

    // ────────────────────────── 工具 ──────────────────────────

    /**
     * 像素贴纸底板。界面里画背景一律走它，不要各写各的 Drawable。
     *
     * <p>半径参数在像素风里只保留语义：≤6dp（进度条等细长元素）返回无描边无投影的纯色块，
     * 避免投影把细条吃掉；≥16dp 的卡片/按钮才带 4dp 硬投影；其余（12dp 档）只带描边。
     */
    public static Drawable round(Context ctx, int color, int radiusDp) {
        float d = ctx.getResources().getDisplayMetrics().density;
        if (radiusDp <= 6) return new PixelBox(color, 0, 0, 0, 0);
        boolean light = luminance(color) > 0.22 && (color >>> 24) > 200;
        int outline = light ? INK : 0;
        int ow = light ? Math.max(2, Math.round(2f * d)) : 0;
        int lip = radiusDp >= 16 ? Math.max(2, Math.round(4f * d)) : Math.max(2, Math.round(2f * d));
        int shadow = radiusDp >= 16 && light ? SHADOW : 0;
        return new PixelBox(color, outline, ow, shadow, lip);
    }

    /** 相对亮度（决定要不要给描边）。 */
    private static double luminance(int c) {
        return (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0;
    }

    /** 把 dp 换成像素。 */
    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
