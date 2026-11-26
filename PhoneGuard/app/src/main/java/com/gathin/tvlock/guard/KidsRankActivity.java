package com.gathin.tvlock.guard;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 闯关排行榜（2.9.68）：闯关数 / 正确率双榜，按年级科目分榜，
 * "我在第几名"置顶展示（微信步数式）。
 */
public class KidsRankActivity extends Activity {

    private static final String[] EMOJIS = {
            "🦊", "🐼", "🐯", "🐨", "🦁", "🐸", "🐵", "🐰",
            "🐻", "🐶", "🐱", "🦄", "🐲", "🐧", "🦉", "🐢"
    };
    private static final String[] AVATAR_IDS = {
            "fox_01", "panda_02", "tiger_03", "koala_04", "lion_05", "frog_06",
            "monkey_07", "rabbit_08", "bear_09", "dog_10", "cat_11", "unicorn_12",
            "dragon_13", "penguin_14", "owl_15", "turtle_16"
    };
    private static final String[] GRADES = {
            "一年级", "二年级", "三年级", "四年级", "五年级", "六年级"
    };
    private static final String[] SUBJECTS = {"数学", "语文", "英语"};

    private LinearLayout root;
    private String board = "levels";
    /** 2.9.69：榜单内容独立容器，避免用 getChildCount() 魔法数当边界（快速切榜会重复叠加）。 */
    private LinearLayout rankBox;
    /** 加载序号：快速切榜时丢弃过期回调，防止旧结果覆盖新结果。 */
    private int loadSeq = 0;
    private String grade;
    private String subject;

    @Override
    protected void onResume() {
        super.onResume();
        // 看排行也是学习场景，不被知守打断（护眼/休息照常）
        ChallengeGate.onEnter();
    }

    @Override
    protected void onPause() {
        ChallengeGate.onExit();
        super.onPause();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 2.9.69：手机锁竖屏；平板(sw600dp)允许横屏走专用布局
        try {
            if (getResources().getBoolean(R.bool.allow_landscape)) {
                setRequestedOrientation(android.content.pm.ActivityInfo
                        .SCREEN_ORIENTATION_UNSPECIFIED);
            }
        } catch (Throwable ignored) {
        }
        setTitle("排行榜");
        grade = getSharedPreferences("guard", MODE_PRIVATE)
                .getString("kid_grade", GRADES[0]);
        subject = getSharedPreferences("guard", MODE_PRIVATE)
                .getString("kid_subject", SUBJECTS[0]);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 3.9.33 平板/横屏：内容限宽居中
        setContentView(KidsUi.isWide(this) ? KidsUi.adaptiveFrame(this, sv) : sv);

        TextView title = new TextView(this);
        title.setText("🏆 排行榜");
        title.setTextSize(24);
        title.setTextColor(Ui.INK);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title);

        // 双榜 tab
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        final Button b1 = Ui.chip(this, "🚀 闯关数", true, null);
        final Button b2 = Ui.chip(this, "🎯 正确率", false, null);
        // 2.9.69：切榜后必须更新选中态，原来只改 board 不改颜色，
        // 孩子看不出切没切。
        b1.setOnClickListener(v -> {
            board = "levels";
            paintTabs(b1, b2);
            load();
        });
        b2.setOnClickListener(v -> {
            board = "accuracy";
            paintTabs(b1, b2);
            load();
        });
        paintTabs(b1, b2);
        tabs.addView(b1, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1f));
        tabs.addView(b2, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1f));
        root.addView(tabs);

        // 年级/科目筛选（简化：点按钮循环切换）
        TextView filter = new TextView(this);
        filter.setTextSize(13);
        filter.setTextColor(Ui.SUB);
        filter.setText(grade + " · " + subject + "（到「我的档案」修改）");
        filter.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
        root.addView(filter);

        root.addView(Ui.ghost(this, "🔄 刷新榜单", v -> load()));
        rankBox = new LinearLayout(this);
        rankBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(rankBox);
        load();
    }

    /** 双榜 tab 的选中态（选中=主色底白字）。 */
    private void paintTabs(Button b1, Button b2) {
        boolean lv = "levels".equals(board);
        b1.setBackground(Ui.round(lv ? Ui.PRIMARY : Ui.SOFT, 12, this));
        b1.setTextColor(lv ? android.graphics.Color.WHITE : Ui.INK);
        b2.setBackground(Ui.round(lv ? Ui.SOFT : Ui.PRIMARY, 12, this));
        b2.setTextColor(lv ? Ui.INK : android.graphics.Color.WHITE);
    }

    private void load() {
        final int seq = ++loadSeq;      // 本次加载序号
        if (!ConfigSync.loggedIn(this)) {
            Toast.makeText(this, "请家长先登录账号", Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            try {
                String url = "/api/v1/leaderboard?board=" + board
                        + "&grade=" + java.net.URLEncoder.encode(grade, "UTF-8")
                        + "&subject=" + java.net.URLEncoder.encode(subject, "UTF-8");
                String resp = ConfigSync.challengeGet(this, url);
                JSONObject o = new JSONObject(resp);
                JSONArray items = o.optJSONArray("items");
                JSONObject me = o.optJSONObject("me");
                final JSONArray fitems = items == null ? new JSONArray() : items;
                final int rankInt = me == null ? 0 : me.optInt("rank", 0);
                final int myValue = me == null ? 0 : me.optInt("value", 0);
                final boolean hasMe = me != null && rankInt > 0;
                runOnUiThread(() -> {
                    if (seq != loadSeq) {
                        return;         // 已有更新的请求，丢弃这次结果
                    }
                    render(fitems, rankInt, myValue, hasMe);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> {
                    if (rankBox != null) {
                        rankBox.removeAllViews();
                        TextView err = new TextView(this);
                        err.setText("榜单加载失败（" + msg + "）\n点上面「🔄 刷新榜单」重试");
                        err.setTextSize(15);
                        err.setTextColor(Ui.BAD_TXT);
                        err.setGravity(Gravity.CENTER);
                        err.setPadding(0, Ui.dp(this, 30), 0, Ui.dp(this, 30));
                        rankBox.addView(err);
                    }
                });
            }
        }, "rank-load").start();
    }

    private void render(JSONArray items, int myRank, int myValue, boolean hasMe) {
        if (rankBox == null) {
            return;
        }
        rankBox.removeAllViews();
        // 4.1.8：先显示"我的成绩"卡片——即使榜单空也要显示，并说明为什么没上榜。
        // 原来空榜直接 early-return，把"我在第几名"卡片一起藏了 → 家长以为没排名。
        TextView myCard = new TextView(this);
        String valText = board.equals("accuracy")
                ? String.format(java.util.Locale.US, "%.1f%%", myValue / 100.0)
                : (myValue + " 关");
        if (hasMe) {
            myCard.setText("🎖 我在" + (board.equals("levels") ? "闯关数榜" : "正确率榜")
                    + "第 " + myRank + " 名 · " + valText);
        } else {
            // 没进榜：给出明确原因，而不是空白或"没我排名"
            String why;
            if (board.equals("accuracy")) {
                why = "正确率榜要答够 20 题才参与排名，你先多闯几关～";
            } else {
                why = "闯关闯过一关就会有成绩；若还没显示，请家长确认已开启榜单授权、且档案已保存。";
            }
            myCard.setText("你还没有上这个榜\n" + why);
        }
        myCard.setTextSize(16);
        myCard.setTextColor(Ui.INK);
        myCard.setBackground(Ui.round(0xFFFFF3CC, 16, this));
        myCard.setPadding(Ui.dp(this, 16), Ui.dp(this, 16),
                Ui.dp(this, 16), Ui.dp(this, 16));
        rankBox.addView(myCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 空榜提示（但上面的"我的成绩"卡片已经保留）
        if (items == null || items.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText("还没有人上榜～\n快去闯关，让你成为第一名！");
            empty.setTextSize(15);
            empty.setTextColor(Ui.SUB);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 24));
            rankBox.addView(empty, new LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }

        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) {
                continue;
            }
            int rank = it.optInt("rank", i + 1);
            String nick = it.optString("nickname", "小朋友");
            int val = it.optInt("value", 0);
            String av = it.optString("avatar_id", "");
            String emoji = "🌟";
            for (int k = 0; k < AVATAR_IDS.length; k++) {
                if (AVATAR_IDS[k].equals(av)) {
                    emoji = EMOJIS[k];
                    break;
                }
            }
            String medal = rank == 1 ? "🥇" : rank == 2 ? "🥈" : rank == 3 ? "🥉" : "";
            // 2.9.69：改用横向布局排版（原来用全角空格对齐，不同字体必然错位）
            String value = board.equals("accuracy")
                    ? String.format(java.util.Locale.US, "%.1f%%", val / 100.0)
                    : val + " 关";
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 12),
                    Ui.dp(this, 12), Ui.dp(this, 12));

            TextView rankTv = new TextView(this);
            rankTv.setText(medal + " " + rank);
            rankTv.setTextSize(16);
            rankTv.setTextColor(Ui.SUB);
            row.addView(rankTv, new LinearLayout.LayoutParams(
                    Ui.dp(this, 56), android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView nameTv = new TextView(this);
            nameTv.setText(emoji + " " + nick);
            nameTv.setTextSize(16);
            nameTv.setTextColor(Ui.INK);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(nameTv, nlp);

            TextView valTv = new TextView(this);
            valTv.setText(value);
            valTv.setTextSize(16);
            valTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            valTv.setTextColor(board.equals("accuracy") ? KidsUi.OK_TXT : Ui.PRIMARY);
            row.addView(valTv);
            if (it.optBoolean("is_me", false)) {
                row.setBackground(Ui.round(Ui.SOFT, 12, this));
            }
            rankBox.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }
}
