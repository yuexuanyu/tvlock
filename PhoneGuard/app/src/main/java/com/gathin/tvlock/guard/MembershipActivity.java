package com.gathin.tvlock.guard;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * 会员中心（2.9.68）。
 *
 * <p>客户在一个页面里就能看全：订阅状态、两个付费功能、试用期、开通入口。
 * 判定全部来自云端（{@link FeatureGate} + /api/v1/devices 的 subscription），
 * 客户端只显示，不做任何本地授权判断。
 */
public class MembershipActivity extends Activity {

    private LinearLayout root;
    private TextView subTitle;
    private TextView subDetail;
    private TextView cameraState;
    private TextView remoteState;
    private Button cameraTrial;
    private Button remoteTrial;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("会员中心");

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);

        buildUi();
        refresh();
    }

    private void buildUi() {
        TextView title = new TextView(this);
        title.setText("会员中心");
        title.setTextSize(22);
        title.setTextColor(Ui.INK);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView note = new TextView(this);
        note.setText("基础功能（计时、答题、护眼休息、家长口令）永久免费。\n"
                + "下面两项是会员功能，可先免费试用 7 天。授权判定在服务器，换设备登录同样生效。");
        note.setTextSize(13);
        note.setTextColor(Ui.SUB);
        note.setLineSpacing(Ui.dp(this, 3), 1f);
        note.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 12));
        root.addView(note);

        // 订阅状态卡
        root.addView(Ui.header(this, "我的订阅"));
        subTitle = new TextView(this);
        subTitle.setTextSize(18);
        subTitle.setTextColor(Ui.INK);
        root.addView(subTitle);
        subDetail = new TextView(this);
        subDetail.setTextSize(13);
        subDetail.setTextColor(Ui.SUB);
        subDetail.setLineSpacing(Ui.dp(this, 3), 1f);
        subDetail.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 10));
        root.addView(subDetail);

        // 功能一：摄像头
        root.addView(Ui.header(this, "① 摄像头距离与姿势检测"));
        cameraState = new TextView(this);
        cameraState.setTextSize(14);
        cameraState.setTextColor(Ui.SUB);
        cameraState.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));
        root.addView(cameraState);
        cameraTrial = Ui.primary(this, "免费试用 7 天", v ->
                startTrial(FeatureGate.CAMERA_GUARD, "摄像头检测"));
        root.addView(cameraTrial);
        root.addView(Ui.ghost(this, "进入摄像头检测设置 →", v ->
                startActivity(new android.content.Intent(this, CameraGuardActivity.class))));

        // 功能二：远程数据
        root.addView(Ui.header(this, "② 家长远程查看数据"));
        remoteState = new TextView(this);
        remoteState.setTextSize(14);
        remoteState.setTextColor(Ui.SUB);
        remoteState.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));
        root.addView(remoteState);
        remoteTrial = Ui.primary(this, "免费试用 7 天", v ->
                startTrial(FeatureGate.REMOTE_DATA, "远程数据"));
        root.addView(remoteTrial);

        TextView hint = new TextView(this);
        hint.setText("开通 / 续期：把账号发给售后即可，无需在这里付款。\\n"
                + "订阅状态每 30 天自动从服务器刷新一次。");
        hint.setTextSize(12);
        hint.setTextColor(Ui.SUB);
        hint.setPadding(0, Ui.dp(this, 16), 0, 0);
        root.addView(hint);
    }

    /** 后台拉取云端状态，主线程更新 UI。 */
    private void refresh() {
        new Thread(() -> {
            FeatureGate.refresh(this);
            // 订阅状态从 devices 接口拿（带 subscription）
            String subInfo = "";
            try {
                String body = ConfigSync.getForMembership(this);
                JSONObject o = new JSONObject(body);
                JSONObject sub = o.optJSONObject("subscription");
                if (sub != null) {
                    String state = sub.optString("state", "");
                    int days = sub.optInt("days_left", 0);
                    subInfo = "state=" + state + ";days=" + days
                            + ";notice=" + sub.optString("notice", "");
                }
            } catch (Throwable ignored) {
            }
            final String info = subInfo;
            runOnUiThread(() -> applyState(info));
        }, "membership-refresh").start();
    }

    private void applyState(String info) {
        // 订阅
        if (info == null || info.isEmpty()) {
            subTitle.setText("未登录 / 无法连接服务器");
            subDetail.setText("请先在「我的」页登录账号");
            subTitle.setTextColor(Ui.BAD_TXT);
        } else {
            String[] kv = info.split(";", 3);
            String state = kv.length > 0 && kv[0].startsWith("state=")
                    ? kv[0].substring(6) : "";
            String days = kv.length > 1 && kv[1].startsWith("days=")
                    ? kv[1].substring(5) : "0";
            String notice = kv.length > 2 && kv[2].startsWith("notice=")
                    ? kv[2].substring(7) : "";
            subTitle.setText("状态：" + stateText(state)
                    + ("active".equals(state) ? "（剩 " + days + " 天）" : ""));
            subTitle.setTextColor("active".equals(state) || "grace".equals(state)
                    ? Ui.GOOD_TXT : Ui.BAD_TXT);
            subDetail.setText(notice.isEmpty() ? "" : notice);
        }

        // 两个功能
        cameraState.setText("摄像头检测：" + FeatureGate.describe(this, FeatureGate.CAMERA_GUARD));
        remoteState.setText("远程数据：" + FeatureGate.describe(this, FeatureGate.REMOTE_DATA));
        cameraTrial.setVisibility(showTrial(FeatureGate.CAMERA_GUARD));
        remoteTrial.setVisibility(showTrial(FeatureGate.REMOTE_DATA));
    }

    private int showTrial(String feature) {
        String r = FeatureGate.reason(feature);
        return "not_started".equals(r) ? android.view.View.VISIBLE : android.view.View.GONE;
    }

    private String stateText(String state) {
        if ("active".equals(state)) return "会员有效期内";
        if ("grace".equals(state)) return "宽限期";
        if ("expired".equals(state)) return "已过期";
        if ("free".equals(state)) return "免费用户";
        if ("disabled".equals(state)) return "已停用";
        return state;
    }

    private void startTrial(String feature, String label) {
        Toast.makeText(this, "正在开通…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = FeatureGate.startTrial(this, feature);
            runOnUiThread(() -> {
                Toast.makeText(this, ok ? (label + "已开始 7 天试用") : "开通失败，请检查网络或先登录",
                        Toast.LENGTH_LONG).show();
                refresh();
            });
        }, "trial").start();
    }
}
