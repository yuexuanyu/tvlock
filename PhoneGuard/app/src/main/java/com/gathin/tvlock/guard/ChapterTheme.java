package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Color;
import android.widget.TextView;
import android.graphics.Paint;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 章节皮肤（2.9.69）。
 *
 * <p>每一章有自己的配色，让地图像"解锁新区域"，给孩子阶段感和探索感。
 * 颜色全部取自 KidsUi 已验证通过对比度的色板，不做自由调色。
 */
public final class ChapterTheme {

    /** 章节序号 -> 皮肤（按 (chapter-1) % 5 取模循环，避免颜色耗尽）。 */
    private static final int[][] THEMES = {
            // 主色(标题/按钮底) / 辅色(进度/卡片底) / 背景 / 文字
            {0xFF7C4DFF, 0xFFD6EEFF, 0xFFFFFBFF, 0xFF1F3B73},   // 蓝：数字森林
            {0xFF0B6B4F, 0xFFE2FFEE, 0xFFFBFFFA, 0xFF123B2E},   // 绿：算式山
            {0xFFB30838, 0xFFFFE3E8, 0xFFFFFBFC, 0xFF3B1230},   // 红：智慧城
            {0xFF9A3412, 0xFFFFEBD6, 0xFFFFFCFA, 0xFF3B1F0B},   // 橙：词语海
            {0xFF5B21B6, 0xFFEDE4FF, 0xFFFCFAFF, 0xFF2A1450},   // 紫：星空原
    };

    /** 用户可切换的 5 套皮肤名，顺序与 THEMES 一一对应。 */
    public static final String[] SKIN_NAMES = {"森林", "星际", "海洋", "古城", "霓虹"};

    private ChapterTheme() {
    }

    public static int colorAt(JSONObject chapter) {
        int no = 0;
        if (chapter != null) {
            no = Math.max(1, chapter.optInt("no", 1));
        }
        return THEMES[(no - 1) % THEMES.length][0];
    }

    public static int accentAt(JSONObject chapter) {
        int no = chapter == null ? 1 : Math.max(1, chapter.optInt("no", 1));
        return THEMES[(no - 1) % THEMES.length][1];
    }

    public static int bgAt(JSONObject chapter) {
        int no = chapter == null ? 1 : Math.max(1, chapter.optInt("no", 1));
        return THEMES[(no - 1) % THEMES.length][2];
    }

    public static int inkAt(JSONObject chapter) {
        int no = chapter == null ? 1 : Math.max(1, chapter.optInt("no", 1));
        return THEMES[(no - 1) % THEMES.length][3];
    }

    /**
     * 把皮肤应用到页面：标题文字、章节标题卡、当前关按钮。
     * 返回主色供调用方继续用（例如给宝石进度）。
     */
    public static void apply(android.view.View page, JSONObject chapter,
                             TextView title, android.view.View card) {
        int main = colorAt(chapter);
        if (page != null) {
            page.setBackgroundColor(bgAt(chapter));
        }
        if (title != null) {
            title.setTextColor(main);
        }
        if (card != null) {
            card.setBackgroundColor(accentAt(chapter));
        }
    }

    public static Paint paintOf(int color, float size) {
        Paint p = new Paint();
        p.setColor(color);
        p.setTextSize(size);
        return p;
    }

    /** 章节序号从关号推导：每 5 关一章。 */
    public static int chapterNoOf(int levelNo) {
        return (Math.max(1, levelNo) - 1) / 5 + 1;
    }

    public static int colorOfChapterNo(int chapterNo) {
        return THEMES[Math.max(0, chapterNo - 1) % THEMES.length][0];
    }

    public static int accentOfChapterNo(int chapterNo) {
        return THEMES[Math.max(0, chapterNo - 1) % THEMES.length][1];
    }

    public static int bgOfChapterNo(int chapterNo) {
        return THEMES[Math.max(0, chapterNo - 1) % THEMES.length][2];
    }

    public static int inkOfChapterNo(int chapterNo) {
        return THEMES[Math.max(0, chapterNo - 1) % THEMES.length][3];
    }

    public static int count() {
        return THEMES.length;
    }

    // ── 用户选定皮肤覆盖层 ─────────────────────────────────
    // 原有 colorAt/accentAt/... 全部按章节号自动取色，保持不变；
    // 下面这一组走 effectiveIndex：用户在地图上选了皮肤就以他选的为准，
    // 没选（-1）时回退到原来的"按章节 no 取模"行为。

    /** 当前生效的皮肤下标（0~4）：用户选定优先，否则按章节号取模。 */
    public static int effectiveIndex(Context ctx, JSONObject chapter) {
        int skin = -1;
        if (ctx != null) {
            try {
                skin = GuardState.challengeSkin(ctx);
            } catch (Throwable ignored) {
                skin = -1;
            }
        }
        if (skin >= 0 && skin < THEMES.length) {
            return skin;
        }
        int no = chapter == null ? 1 : Math.max(1, chapter.optInt("no", 1));
        return (no - 1) % THEMES.length;
    }

    /** 答题页主色（标题/按钮底）。 */
    public static int gameMain(Context ctx, JSONObject chapter) {
        return THEMES[effectiveIndex(ctx, chapter)][0];
    }

    /** 答题页辅色（进度/卡片底）。 */
    public static int gameAccent(Context ctx, JSONObject chapter) {
        return THEMES[effectiveIndex(ctx, chapter)][1];
    }

    /** 答题页背景色。 */
    public static int gameBg(Context ctx, JSONObject chapter) {
        return THEMES[effectiveIndex(ctx, chapter)][2];
    }

    /** 答题页文字色。 */
    public static int gameInk(Context ctx, JSONObject chapter) {
        return THEMES[effectiveIndex(ctx, chapter)][3];
    }
}
