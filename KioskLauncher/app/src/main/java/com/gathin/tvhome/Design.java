package com.gathin.tvhome;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;

/**
 * Design —— 全项目唯一的视觉令牌表（2.0.0 · 设计系统落地）。
 *
 * <p>为什么要有这个类：1.x 期间每个界面各自在文件头写一串 {@code Color.rgb(...)}，
 * 同一个「卡片蓝」在 QuizActivity / ParentSettingsActivity / PauseChooser / LicenseActivity
 * 里各抄了一遍，字号也是散落的魔法数字。改一次配色要改四个文件、漏一个就出现两套视觉。
 * 现在颜色、字号、间距、圆角只有这一份定义，界面里只允许引用令牌。
 *
 * <p><b>令牌值全部等于 1.x 的既有取值</b>，所以这次落地是「零视觉变更」的重构：
 * 唯一有意改变的是桌面 HUD（见 MainActivity.addRuleBanner）——17sp 在 3 米外看不清。
 *
 * <p><b>字号纪律（TV 主交互区）</b>：可聚焦控件与主信息一律 ≥ {@link #T_MIN}（18sp）。
 * 电视的观看距离是手机的 4~6 倍，18sp 相当于手机上的 11sp，已经是下限；
 * 再小的字（版本号、图表坐标）只允许出现在「非交互的辅助信息」上。
 *
 * <p>本类刻意只依赖 {@link GradientDrawable}（一个 drawable 工具方法），
 * 其余都是纯常量，方便被任何界面引用。
 */
public final class Design {

    private Design() {
    }

    // ────────────────────────── 颜色 ──────────────────────────

    /** 页面底色（卡通浅天蓝）。 */
    public static final int BG = 0xFFEAF3FF;
    /** 卡片 / 未聚焦控件底色（白）。 */
    public static final int SURFACE = 0xFFFFFFFF;
    /** 次级表面（图表空柱、分隔，浅蓝）。 */
    public static final int SURFACE_2 = 0xFFE8F1FF;
    /** 三级表面（刻度、弱分隔，浅蓝描边色）。 */
    public static final int SURFACE_3 = 0xFFD9E6FB;

    /** 品牌主色 / 焦点态（卡通蓝）。全项目焦点只允许这一种蓝。 */
    public static final int FOCUS = 0xFF54A0FF;
    /** 已选中（选中项填充，友好绿以区别于焦点蓝）。 */
    public static final int SELECTED = 0xFF4FD1A0;
    /** 正确 / 通过（柔绿）。 */
    public static final int SUCCESS = 0xFF3FBE8C;
    /** 错误 / 答错（柔红，不用纯红）。 */
    public static final int DANGER = 0xFFE26A78;
    /** 警告文字（橙）。 */
    public static final int WARN = 0xFFE89A4C;
    /** 提示横幅底色（半透明琥珀）。 */
    public static final int AMBER_BG = 0xCCFFD66B;

    /** 主文字（柔墨蓝）。 */
    public static final int TEXT = 0xFF3A4A66;
    /** 次级文字（说明、单位、副标题）。 */
    public static final int TEXT_DIM = 0xFF8C9AB5;
    /** 三级文字（脚注、版本号）。 */
    public static final int TEXT_FAINT = 0xFF6B7A99;

    /** 休息页底色（浅薄荷，与答题页刻意区分：一个是"停下来"，一个是"做件事"）。 */
    public static final int REST_BG = 0xFFE8F7F0;
    /** 休息页主文字。 */
    public static final int REST_TEXT = 0xFF3A4A66;
    /** 休息页次级文字。 */
    public static final int REST_DIM = 0xFF8C9AB5;
    /** 休息页数字键底色。 */
    public static final int REST_KEY = 0xFFE8F1FF;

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

    /** 单色圆角矩形。界面里画背景一律走它，不要各写各的 GradientDrawable。 */
    public static GradientDrawable round(Context ctx, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp * ctx.getResources().getDisplayMetrics().density);
        return d;
    }

    /** 把 dp 换成像素。 */
    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
