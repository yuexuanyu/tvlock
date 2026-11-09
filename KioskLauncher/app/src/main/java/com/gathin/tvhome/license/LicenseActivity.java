package com.gathin.tvhome.license;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * LicenseActivity —— 离线激活界面。遥控器可完整操作：屏上 32 键 Base32 键盘（A-Z + 2-7），
 * 方向键在格子里移动、OK 键输入；另有退格 / 清空 / 激活 / 返回。全程不需要触摸，也不弹系统软键盘。
 *
 * 展示：状态、机器码（大字，方便家长报给客服），已输入内容按 4 位分组实时显示，激活后给明确反馈。
 */
public class LicenseActivity extends Activity {

    // 2.0.0：颜色统一走 Design 令牌（值与原 Color.rgb 一致，仅 OK/WARN 微调成全局语义色）。
    private static final int BG = com.gathin.tvhome.Design.BG;
    private static final int CARD = com.gathin.tvhome.Design.SURFACE;
    private static final int FOCUS = com.gathin.tvhome.Design.FOCUS;
    private static final int TEXT = com.gathin.tvhome.Design.TEXT;
    private static final int DIM = com.gathin.tvhome.Design.TEXT_DIM;
    private static final int OK_GREEN = com.gathin.tvhome.Design.SUCCESS;
    private static final int WARN_RED = com.gathin.tvhome.Design.WARN;

    /** Base32 字符集，和 LicenseCrypto 完全一致。 */
    private static final String KEYS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int CODE_LEN = 16;

    private LicenseManager lm;
    private final StringBuilder entry = new StringBuilder(CODE_LEN);
    private TextView statusView;
    private TextView machineView;
    private TextView entryView;
    private TextView feedback;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        lm = LicenseManager.get(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int pad = dp(36);
        root.setPadding(pad, pad, pad, pad);
        setContentView(root);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE);

        head(root, "授权 / 激活　（激活码 99 元永久）");

        statusView = new TextView(this);
        statusView.setTextColor(DIM);
        statusView.setTextSize(22);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(6);
        statusView.setLayoutParams(sp);
        root.addView(statusView);

        machineView = new TextView(this);
        machineView.setTextColor(TEXT);
        machineView.setTextSize(30);
        machineView.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = dp(14);
        machineView.setLayoutParams(mp);
        root.addView(machineView);

        TextView hint = new TextView(this);
        // 2.0.0：v2 码有 119 个字符，32 键小键盘输不了，明确告诉用户该走哪条路，
        // 免得他拿着新码在这一页反复输到怀疑人生。
        hint.setText("把上面这串机器码报给售后。16 位老码用下面的键盘输入（26 个字母 + 数字 2-7）；"
                + "如果售后给的是以 TV2. 开头的长码，让他在电脑上远程激活即可，这一页不用输。");
        hint.setTextColor(DIM);
        hint.setTextSize(18);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(4);
        hint.setLayoutParams(hp);
        root.addView(hint);

        entryView = new TextView(this);
        entryView.setTextColor(TEXT);
        entryView.setTextSize(30);
        entryView.setTypeface(Typeface.MONOSPACE);
        entryView.setGravity(Gravity.CENTER);
        entryView.setPadding(0, dp(10), 0, dp(10));
        entryView.setBackground(paint(CARD));
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ep.topMargin = dp(12);
        entryView.setLayoutParams(ep);
        root.addView(entryView);

        buildKeyboard(root);

        feedback = new TextView(this);
        feedback.setTextColor(DIM);
        feedback.setTextSize(20);
        feedback.setPadding(0, dp(10), 0, 0);
        root.addView(feedback);

        // 返回：一行独立按钮，DPAD 可达。
        LinearLayout bottom = row(root);
        TextView back = key("返回桌面", v -> finish());
        back.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bottom.addView(back);

        refresh();
        root.post(() -> {
            if (firstKey != null) {
                firstKey.requestFocus();
            }
        });
    }

    private TextView firstKey;

    private void buildKeyboard(LinearLayout root) {
        for (int r = 0; r < 4; r++) {
            LinearLayout line = row(root);
            for (int c = 0; c < 8; c++) {
                int idx = r * 8 + c;
                final char ch = KEYS.charAt(idx);
                TextView k = key(String.valueOf(ch), v -> append(ch));
                LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                kp.leftMargin = dp(4);
                kp.rightMargin = dp(4);
                k.setLayoutParams(kp);
                k.setGravity(Gravity.CENTER);
                line.addView(k);
                if (firstKey == null) {
                    firstKey = k;
                }
            }
        }
        // 控制行：退格 / 清空 / 激活
        LinearLayout controls = row(root);
        TextView bs = key("⌫ 退格", v -> {
            if (entry.length() > 0) {
                entry.deleteCharAt(entry.length() - 1);
            }
            updateEntry();
        });
        TextView clr = key("清空", v -> {
            entry.setLength(0);
            updateEntry();
        });
        TextView act = key("✓ 激活", v -> doActivate());
        act.setTextColor(OK_GREEN);
        for (TextView t : new TextView[]{bs, clr, act}) {
            t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            controls.addView(t);
        }
    }

    private void append(char c) {
        if (entry.length() < CODE_LEN) {
            entry.append(c);
            updateEntry();
            feedback.setText("");
        }
    }

    private void updateEntry() {
        entryView.setText(grouped(entry.toString()));
    }

    private static String grouped(String s) {
        StringBuilder sb = new StringBuilder(19);
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(s.charAt(i));
        }
        // 用下划线补齐剩余位数，让家长知道还差几位
        int typed = s.length();
        for (int i = typed; i < CODE_LEN; i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append('＿');
        }
        return sb.toString();
    }

    private void doActivate() {
        LicenseManager.ActivateResult r = lm.activate(entry.toString());
        feedback.setTextColor(r.ok ? OK_GREEN : WARN_RED);
        feedback.setText((r.ok ? "✓ " : "✗ ") + r.reason);
        refresh();
        if (r.ok) {
            entry.setLength(0);
            updateEntry();
        }
    }

    private void refresh() {
        statusView.setText("当前状态：" + lm.statusText());
        machineView.setText("机器码：" + lm.machineCode());
        updateEntry();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (lm != null) {
            refresh();
        }
    }

    // ────────────────────────── UI helpers ──────────────────────────

    private interface OnTap {
        void tap(View v);
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        line.setLayoutParams(lp);
        parent.addView(line);
        return line;
    }

    private void head(LinearLayout parent, String s) {
        TextView h = new TextView(this);
        h.setText(s);
        h.setTextColor(TEXT);
        h.setTextSize(30);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(h);
    }

    private TextView key(String label, OnTap onTap) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(TEXT);
        t.setTextSize(24);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8), dp(10), dp(8), dp(10));
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(paint(CARD));
        t.setOnClickListener(v -> onTap.tap(v));
        t.setOnFocusChangeListener((v, f) -> v.setBackground(paint(f ? FOCUS : CARD)));
        return t;
    }

    private GradientDrawable paint(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(10));
        return d;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
