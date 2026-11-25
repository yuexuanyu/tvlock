package com.gathin.tvlock.guard;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 底部四栏导航壳（2.3.3）。
 *
 * <p>为什么改：原来 14 个分区全堆在一个长滚动页里，「自检」和「规则」隔了七八屏，
 * 家长找东西要一直划；而且口令卡取消后 Activity 直接 finish，用户看到的就是「返回桌面」。
 * 现在按常规 App 的样子分成四栏，每栏一个独立可滚动页，返回键在非首栏时回到首栏而不是退出。
 *
 * <p>四栏的划分依据是「家长来这儿想问什么」：
 * <ul>
 *   <li><b>数据</b>：今天用了多久、答了几轮、设备状态——最常看，放第一栏</li>
 *   <li><b>配置</b>：规则、免打扰、游戏管控、摄像头——偶尔改</li>
 *   <li><b>应用</b>：账号、远程管理、检查更新、版本说明——过一段时间动一次</li>
 *   <li><b>诊断</b>：自检、权限、答题记录、题库——出问题时才来</li>
 * </ul>
 */
public final class TabBar {

    /** 四栏索引，语义化命名，避免用裸数字（0..3）散落在代码里。 */
    public static final int TAB_DATA = 0;
    public static final int TAB_CONFIG = 1;
    public static final int TAB_APP = 2;
    public static final int TAB_DIAG = 3;
    /** 4.1.4：家长反馈摄像头检测藏三级太深，单独提到底部一栏，一步直达。 */
    public static final int TAB_VISION = 4;

    // 3.9.22：家长反馈「概览/管控」太抽象看不懂——改成一眼就明白的功能词。
    // 4.1.4：追加第 5 栏「视觉」。前四栏索引不变，避免碰 refresh() 里的 page 引用。
    public static final String[] LABELS = {"今日", "设置", "账号", "设备", "视觉"};
    /** 图标用 emoji（比 ▤⚙ 单符号直白），无需图片资源。 */
    private static final String[] ICONS = {"📊", "🛠", "👤", "📺", "📷"};

    private final Context ctx;
    private final LinearLayout root;
    private final FrameLayout content;
    private final LinearLayout bar;
    private final TextView[] tabs = new TextView[LABELS.length];
    private int current = -1;

    /** 内容回调：给每个 tab 生成页面内容。 */
    public interface PageBuilder {
        View build(int tab, LinearLayout container);
    }

    public TabBar(Context ctx) {
        this.ctx = ctx;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        content = new FrameLayout(ctx);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Ui.CARD);
        bar.setElevation(Ui.dp(ctx, 8));
        bar.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 8));
        int h = Ui.dp(ctx, 58);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h + Ui.dp(ctx, 14)));

        for (int i = 0; i < LABELS.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setFocusable(true);

            TextView icon = new TextView(ctx);
            icon.setText(ICONS[i]);
            icon.setTextSize(20);
            icon.setGravity(Gravity.CENTER);
            item.addView(icon);

            TextView label = new TextView(ctx);
            label.setText(LABELS[i]);
            label.setTextSize(13);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, Ui.dp(ctx, 2), 0, 0);
            item.addView(label);

            item.setOnClickListener(v -> select(idx));
            tabs[i] = icon;
            // 用 label 承载文字，icon 只承载颜色 —— 选中态两者一起变
            tabs[i].setTag(label);
            bar.addView(item, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
    }

    /** 外壳 View，交给 setContentView。 */
    public View view() {
        return root;
    }

    /** 当前栏。 */
    public int current() {
        return current;
    }

    /** 切到某一栏；同一栏重复点不重建（避免闪烁）。 */
    public void select(int tab) {
        if (tab == current) {
            return;
        }
        current = tab;
        paintTabs();
        content.removeAllViews();
        ScrollView sv = new ScrollView(ctx);
        sv.setBackgroundColor(Ui.BG);
        sv.setFillViewport(true);
        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(ctx, 16);
        page.setPadding(pad, pad, pad, pad);
        sv.addView(page, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(sv);
        if (builder != null) {
            View built = builder.build(tab, page);
            if (built != null && built != page) {
                content.removeAllViews();
                content.addView(built);
            }
        }
    }

    private PageBuilder builder;

    /** 设置内容生成器后立刻渲染首栏。 */
    public void bind(PageBuilder b, int initialTab) {
        builder = b;
        current = -1;
        select(initialTab);
    }

    /** 通知内容变了（数据刷新）：重建当前页，但保持栏目不变。 */
    public void reload() {
        int keep = current;
        current = -1;
        select(keep);
    }

    private void paintTabs() {
        for (int i = 0; i < tabs.length; i++) {
            boolean on = i == current;
            tabs[i].setTextColor(on ? Ui.PRIMARY : Ui.SUB);
            View label = (View) tabs[i].getTag();
            if (label instanceof TextView) {
                ((TextView) label).setTextColor(on ? Ui.PRIMARY : Ui.SUB);
                ((TextView) label).setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
        }
    }

    /** 返回键：不在首栏时回首栏并返回 true（表示已消费）。 */
    public boolean goBack() {
        if (current != TAB_DATA) {
            select(TAB_DATA);
            return true;
        }
        return false;
    }
}
