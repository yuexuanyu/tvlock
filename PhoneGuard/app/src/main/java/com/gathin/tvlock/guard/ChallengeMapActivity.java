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

        // 4.1.3：去掉「🔄 刷新地图」大按钮（⑨/⑦）——进页面/onResume 自动刷新即可，
        // 孩子不用手动点；皮肤按钮也从小图标点一下即可换。
        // 皮肤切换按钮：现在是第 3 个固定控件（标题/提示/皮肤小按钮）。
        // 点击循环 -1(跟随章节)→0→1→2→3→4→-1，写完立刻重建本页让配色生效。
        skinBtn = KidsUi.softPill(this, "🎨", 40, v -> {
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
        // 4.1.3：小图标按钮，只显示 emoji+当前皮肤名，不再占一整行
        skinBtn.setText("🎨 " + name);
    }

    // 2.9.70：从闯关页回到地图时自动刷新。
    // 原来只在 onCreate 拉一次，闯关后星星/解锁状态不更新，孩子会以为白做了。
    @Override
    protected void onResume() {
        super.onResume();
        // 4.1.2：闯关地图页也是闯关场景——只护眼+距离检测，不弹答题锁、不计时。
        // 之前这里漏注册 ChallengeGate，孩子在地图选关时被答题锁打断（用户反馈）。
        ChallengeGate.onEnter();
        loadMap();
    }

    @Override
    protected void onPause() {
        ChallengeGate.onExit();
        super.onPause();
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
        // 4.1.3：固定控件现在是 3 个（标题/提示/皮肤小按钮），刷新大按钮已去掉
        updateSkinLabel();
        while (root.getChildCount() > 3) {
            root.removeViewAt(root.getChildCount() - 1);
        }
        if (data == null || data.isEmpty()) {
            root.addView(msg("地图加载失败，返回重新进入即可刷新", KidsUi.BAD_TXT));
            return;
        }
        try {
            JSONObject o = new JSONObject(data);
            final JSONArray badges = o.optJSONArray("badges");

            JSONArray chapters = o.optJSONArray("chapters");
            if (chapters == null || chapters.length() == 0) {
                root.addView(msg("还没有关卡数据", KidsUi.MUTED));
                return;
            }
            // 3.9.34 森林魔法地图：整章节点 + 蜿蜒连线交给独立 GameMapView 自绘。
            // 点击已解锁关卡仍回到下面既有的跳转代码（判分/数据逻辑零改动）。
            GameMapView map = new GameMapView(this, chapters, levelNo -> {
                Toast.makeText(this, "开始第 " + levelNo + " 关", Toast.LENGTH_SHORT).show();
                android.content.Intent it = new android.content.Intent(
                        this, ChallengeGameActivity.class);
                it.putExtra("child_id", childId);
                it.putExtra("subject", subject);
                it.putExtra("grade", grade);
                startActivity(it);
            });
            root.addView(map, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 4.1.3：勋章墙挪到地图下面（⑨），未解锁的点一下告诉怎么解锁（⑥）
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
                bh.setPadding(0, KidsUi.dp(this, 14), 0, KidsUi.dp(this, 6));
                root.addView(bh);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < badges.length(); i++) {
                    final JSONObject b = badges.optJSONObject(i);
                    if (b == null) {
                        continue;
                    }
                    final boolean has = b.optBoolean("got", false);
                    final String hint = b.optString("hint", "");
                    final String name = b.optString("name", "这枚勋章");
                    LinearLayout cell = new LinearLayout(this);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setGravity(Gravity.CENTER);
                    // 2026-12-26 WCAG：未解锁勋章名 10sp 压 0xFFE3EAF5 仅 4.42:1，提亮底到 0xFFF0F4FA（4.85:1）
                    cell.setBackground(Ui.round(has ? KidsUi.OK_BG : 0xFFF0F4FA, 12, this));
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
                    // 未解锁勋章可点：弹出「怎么解锁」
                    cell.setOnClickListener(v -> {
                        String msg = has
                                ? "🏅 " + name + "\n你已经拿到啦，继续加油！"
                                : "🔒 " + name + "\n怎么解锁：" + (hint.isEmpty() ? "多闯关、多得星星就能点亮" : hint);
                        new android.app.AlertDialog.Builder(ChallengeMapActivity.this)
                                .setTitle(name)
                                .setMessage(msg)
                                .setPositiveButton("知道啦", null)
                                .show();
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            0, KidsUi.dp(this, 64), 1f);
                    lp.rightMargin = KidsUi.dp(this, 4);
                    row.addView(cell, lp);
                }
                root.addView(row);
            }
        } catch (Exception e) {
            root.addView(msg("地图数据异常：" + e.getClass().getSimpleName(), KidsUi.BAD_TXT));
        }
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
