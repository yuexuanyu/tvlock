package com.gathin.tvlock.guard;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 关卡地图（2.9.69）。
 *
 * <p>把原来的「出发闯关」一个按钮，升级成章节 + 关卡节点的地图：
 * 已通关（显示星星）、当前关（可点，呼吸提示）、未解锁（灰锁）、Boss 关（红色）。
 *
 * <p>数据来自 `/api/v1/challenge/map`（服务端按历史成绩算星级与解锁进度）。
 */
public class ChallengeMapActivity extends Activity {

    private LinearLayout root;
    private Button skinBtn;
    private int childId;
    private String subject;
    private String grade;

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
        setTitle("闯关地图");
        childId = getSharedPreferences("guard", MODE_PRIVATE).getInt("kid_child_id", 0);
        subject = getSharedPreferences("guard", MODE_PRIVATE)
                .getString("kid_subject", "数学");
        grade = getSharedPreferences("guard", MODE_PRIVATE)
                .getString("kid_grade", "一年级");

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(KidsUi.PAGE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = KidsUi.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 3.9.33 平板/横屏：内容限宽居中
        setContentView(KidsUi.isWide(this) ? KidsUi.adaptiveFrame(this, sv) : sv);

        TextView t = new TextView(this);
        t.setText("🗺️ 闯关地图 · " + subject);
        t.setTextSize(22);
        t.setTextColor(KidsUi.INK);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, KidsUi.dp(this, 6));
        root.addView(t);

        TextView tip = new TextView(this);
        tip.setText("点亮的关卡可以重复挑战，星星取历史最高");
        tip.setTextSize(13);
        tip.setTextColor(KidsUi.MUTED);
        tip.setPadding(0, 0, 0, KidsUi.dp(this, 10));
        root.addView(tip);

        root.addView(KidsUi.softPill(this, "🔄 刷新地图", 46, v -> loadMap()));

        // 皮肤切换按钮：第 5 个固定控件（标题/提示/刷新/皮肤按钮）。
        // 点击循环 -1(跟随章节)→0→1→2→3→4→-1，写完立刻重建本页让配色生效。
        skinBtn = KidsUi.primaryThemed(this, "", KidsUi.CANDY_BLUE, v -> {
            int next = GuardState.challengeSkin(this) + 1;   // -1 → 0
            if (next >= ChapterTheme.SKIN_NAMES.length) {
                next = -1;                                    // 4 → -1
            }
            GuardState.setChallengeSkin(this, next);
            recreate();
        });
        root.addView(skinBtn);
        updateSkinLabel();
        loadMap();
    }

    /** 按当前选择刷新皮肤按钮文案：🎨 皮肤：跟随章节 / 森林（点此切换）。 */
    private void updateSkinLabel() {
        if (skinBtn == null) {
            return;
        }
        int skin = GuardState.challengeSkin(this);
        String name = skin >= 0 && skin < ChapterTheme.SKIN_NAMES.length
                ? ChapterTheme.SKIN_NAMES[skin] : "跟随章节";
        skinBtn.setText("🎨 皮肤：" + name + "（点此切换）");
    }

    // 2.9.70：从闯关页回到地图时自动刷新。
    // 原来只在 onCreate 拉一次，闯关后星星/解锁状态不更新，孩子会以为白做了。
    @Override
    protected void onResume() {
        super.onResume();
        loadMap();
    }

    private void loadMap() {
        if (!ConfigSync.loggedIn(this)) {
            Toast.makeText(this, "请家长先登录账号", Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            String resp = null;
            try {
                resp = ConfigSync.challengeGet(this,
                        "/api/v1/challenge/map?child_id=" + childId
                                + "&subject=" + java.net.URLEncoder.encode(subject, "UTF-8"));
            } catch (Throwable ignored) {
            }
            final String data = resp;
            runOnUiThread(() -> render(data));
        }, "map-load").start();
    }

    private void render(String data) {
        // 清掉旧章节（保留前 4 个固定控件：标题/提示/刷新按钮/皮肤按钮）
        // 3.9.33 修正：这里曾写成 >5，多留了一个旧视图，刷新后勋章墙会重复一整行
        updateSkinLabel();
        while (root.getChildCount() > 4) {
            root.removeViewAt(root.getChildCount() - 1);
        }
        if (data == null || data.isEmpty()) {
            root.addView(msg("地图加载失败，点上面刷新重试", KidsUi.BAD_TXT));
            return;
        }
        try {
            JSONObject o = new JSONObject(data);
            // 2.9.69：勋章墙（服务端算，未获得的置灰）
            JSONArray badges = o.optJSONArray("badges");
            if (badges != null && badges.length() > 0) {
                TextView bh = new TextView(this);
                int got = 0;
                for (int i = 0; i < badges.length(); i++) {
                    JSONObject b = badges.optJSONObject(i);
                    if (b != null && b.optBoolean("got", false)) {
                        got++;
                    }
                }
                bh.setText("🏅 我的勋章（" + got + "/" + badges.length() + "）");
                bh.setTextSize(17);
                bh.setTextColor(KidsUi.INK);
                bh.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                bh.setPadding(0, KidsUi.dp(this, 10), 0, KidsUi.dp(this, 6));
                root.addView(bh);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < badges.length(); i++) {
                    JSONObject b = badges.optJSONObject(i);
                    if (b == null) {
                        continue;
                    }
                    boolean has = b.optBoolean("got", false);
                    LinearLayout cell = new LinearLayout(this);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setGravity(Gravity.CENTER);
                    cell.setBackground(Ui.round(has ? KidsUi.OK_BG : 0xFFE3EAF5, 12, this));
                    TextView ic = new TextView(this);
                    ic.setText(has ? b.optString("icon", "🏅") : "🔒");
                    ic.setTextSize(18);
                    ic.setGravity(Gravity.CENTER);
                    cell.addView(ic);
                    TextView nm = new TextView(this);
                    nm.setText(b.optString("name", ""));
                    nm.setTextSize(10);
                    nm.setGravity(Gravity.CENTER);
                    nm.setTextColor(has ? KidsUi.OK_TXT : KidsUi.MUTED);
                    cell.addView(nm);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            0, KidsUi.dp(this, 64), 1f);
                    lp.rightMargin = KidsUi.dp(this, 4);
                    row.addView(cell, lp);
                }
                root.addView(row);
            }

            JSONArray chapters = o.optJSONArray("chapters");
            if (chapters == null || chapters.length() == 0) {
                root.addView(msg("还没有关卡数据", KidsUi.MUTED));
                return;
            }
            for (int i = 0; i < chapters.length(); i++) {
            final int chapterIdx = i + 1;
                JSONObject ch = chapters.optJSONObject(i);
                if (ch == null) {
                    continue;
                }
                // 2.9.69：章节皮肤 —— 每个章节自己的主题色，让地图像"解锁新区域"
                TextView name = new TextView(this);
                name.setText("📚 " + ch.optString("name", "章节")
                        + (chapterHasProgress(ch) ? "  ✨" : ""));
                name.setTextSize(17);
                name.setTextColor(ChapterTheme.colorOfChapterNo(
                        chapterIdx * 5 + 1));
                name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                name.setPadding(0, KidsUi.dp(this, 12), 0, KidsUi.dp(this, 6));
                root.addView(name);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                JSONArray levels = ch.optJSONArray("levels");
                if (levels != null) {
                    for (int j = 0; j < levels.length(); j++) {
                        JSONObject lv = levels.optJSONObject(j);
                        if (lv == null) {
                            continue;
                        }
                        View node = buildNode(lv);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                                0, KidsUi.dp(this, 84), 1f);
                        lp.rightMargin = KidsUi.dp(this, 6);
                        row.addView(node, lp);
                    }
                }
                root.addView(row);
            }
        } catch (Exception e) {
            root.addView(msg("地图数据异常：" + e.getClass().getSimpleName(), KidsUi.BAD_TXT));
        }
    }

    /** 单个关卡节点：显示关号 + 星级，三态用底色区分。 */
    private android.view.View buildNode(JSONObject lv) {
        int no = lv.optInt("no", 1);
        int stars = lv.optInt("stars", 0);
        boolean locked = lv.optBoolean("locked", false);
        boolean isBoss = lv.optBoolean("is_boss", false);
        boolean current = lv.optBoolean("current", false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        int bg;
        int txtColor;
        if (locked) {
            bg = 0xFFE3EAF5;
            txtColor = KidsUi.MUTED;
        } else if (isBoss) {
            bg = KidsUi.CTA_TOP;
            txtColor = 0xFFFFFFFF;
        } else if (current) {
            // 2.9.69：当前关用章节主题色，配合"解锁"的感觉
            bg = ChapterTheme.colorOfChapterNo(((no - 1) / 5) * 5 + 1);
            txtColor = 0xFFFFFFFF;
        } else {
            bg = KidsUi.OK_BG;
            txtColor = KidsUi.OK_TXT;
        }
        col.setBackground(Ui.round(bg, 16, this));

        TextView num = new TextView(this);
        num.setText(locked ? "🔒" : (isBoss ? "👾" : (current ? "▶" : String.valueOf(no))));
        num.setTextSize(20);
        num.setGravity(Gravity.CENTER);
        num.setTextColor(txtColor);
        col.addView(num);

        TextView star = new TextView(this);
        star.setText(stars > 0 ? repeatStar(stars) : (locked ? "" : "未通关"));
        star.setTextSize(11);
        star.setGravity(Gravity.CENTER);
        star.setTextColor(txtColor);
        col.addView(star);

        if (!locked) {
            final int levelNo = no;
            col.setOnClickListener(v -> {
                // 从当前关开始挑战（服务端按已闯关数推进，这里只做提示）
                Toast.makeText(this, "开始第 " + levelNo + " 关", Toast.LENGTH_SHORT).show();
                android.content.Intent it = new android.content.Intent(
                        this, ChallengeGameActivity.class);
                it.putExtra("child_id", childId);
                it.putExtra("subject", subject);
                it.putExtra("grade", grade);
                startActivity(it);
            });
        }
        return col;
    }

    /** 该章节是否有已通关关卡（用于显示 ✨）。 */
    private boolean chapterHasProgress(JSONObject ch) {
        JSONArray lvs = ch == null ? null : ch.optJSONArray("levels");
        if (lvs == null) {
            return false;
        }
        for (int i = 0; i < lvs.length(); i++) {
            JSONObject lv = lvs.optJSONObject(i);
            if (lv != null && lv.optInt("stars", 0) > 0) {
                return true;
            }
        }
        return false;
    }

    private String repeatStar(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append("⭐");
        }
        return sb.toString();
    }

    private TextView msg(String text, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, KidsUi.dp(this, 30), 0, KidsUi.dp(this, 30));
        return t;
    }
}
