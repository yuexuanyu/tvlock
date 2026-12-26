package com.gathin.tvlock.guard;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 2.9.52：摄像头检测——**独立菜单页**。
 *
 * <p>用户要求：把摄像头检测从配置页抽出来单独一个菜单，并且它属于
 * **收费功能**（会员制：基础功能免费，此功能需会员开通或 7 天试用）。
 *
 * <p><b>防破解要点</b>：是否可用**只在云端判定**（{@link FeatureGate}）。
 * 页面打开时向云端确认授权；未开通则整页置灰，只留「免费试用 7 天」和
 * 「去开通」入口。改本地数据或破解 APK 都不解锁。
 *
 * <p>设置项改完需点底部「保存」，不再像旧版那样点一下立即生效 ——
 * 用户要求「单独的保存按钮」。
 */
public class CameraGuardActivity extends Activity {

    private Switch camSwitch;
    private Switch camPosture;
    private Switch camWalk;
    private Switch camEat;
    private Switch camRequireFace;
    private EditText camDistanceEdit;

    /**
     * 2.9.59：授权**三态**。
     * 审查实测到竞态：licensed 是普通 boolean，refreshLicense() 先起线程再赋值，
     * 首次恒为 false → 已付费家长在冷启动/弱网下点保存会被告知"未开通"。
     * 把"还没结论"当成"没权限"是本次第三次犯同一类错，故改成三态。
     */
    private static final int LIC_UNKNOWN = 0;
    private static final int LIC_YES = 1;
    private static final int LIC_NO = 2;
    private volatile int licState = LIC_UNKNOWN;

    private LinearLayout body;
    private TextView statusView;
    private Button trialBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("摄像头检测");
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);

        // ── 标题 + 授权状态 ──
        TextView title = new TextView(this);
        title.setText("摄像头检测");
        title.setTextSize(22);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(Ui.INK);
        root.addView(title);

        TextView note = new TextView(this);
        note.setTextSize(13);
        note.setTextColor(Ui.SUB);
        note.setLineSpacing(Ui.dp(this, 3), 1f);
        note.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 10));
        note.setText("打开后，前置摄像头会在亮屏时偶尔看一眼（约每 1.5 秒一帧；"
                + "违规时加密、检测预览时约 0.1 秒一帧），只在本机判断距离和姿势："
                + "离太近、躺着看、边走边看、边吃边看。\n"
                + "不录像、不截图、不上传；关掉开关立刻停止取帧。");
        root.addView(note);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setTextColor(Ui.PRIMARY_DK);
        statusView.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        root.addView(statusView);

        trialBtn = Ui.primary(this, "免费试用 7 天", v -> onStartTrial());
        trialBtn.setVisibility(View.GONE);
        root.addView(trialBtn);

        // ── 设置区（未授权时整体禁用）──
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, Ui.dp(this, 12), 0, 0);
        buildSettings(body);
        root.addView(body);

        // ── 底部固定按钮：保存 ──
        Button save = Ui.primary(this, "保存", v -> onSave());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
        sp.topMargin = Ui.dp(this, 24);
        save.setLayoutParams(sp);
        root.addView(save);

        sv.addView(root);
        setContentView(sv);

        // 打开时向云端确认授权（不本地判定）
        refreshLicense();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 2.9.53：接上家长界面门禁 —— 否则家长在这页改设置时计时照跑、
        // 到点答题页会盖在这页上（UX 审查指出的问题）。
        MainActivityGate.onResume();
        GuardState.setParentUiPaused(this, true);
        refreshLicense();
    }

    @Override
    protected void onPause() {
        MainActivityGate.onPause();
        GuardState.setParentUiPaused(this, false);
        super.onPause();
    }

    /**
     * 2.9.53：向云端确认授权（**必须在后台线程**）。
     *
     * <p>真机/审查发现：旧版在 onCreate/onResume 里同步调 refreshLicense()，
     * 里面是同步 HttpURLConnection —— targetSdk 34 会抛 NetworkOnMainThreadException，
     * 而 FeatureGate.refresh 用 catch(Throwable) 吞掉 → 恒返回 false →
     * **付费功能对所有人永久锁定，包括已付费家长**。
     */
    private void refreshLicense() {
        new Thread(() -> {
            boolean ok = false;
            try {
                ok = FeatureGate.refresh(this)
                        && FeatureGate.enabled(this, FeatureGate.CAMERA_GUARD);
            } catch (Throwable ignored) {
            }
            final boolean okf = ok;
            licState = okf ? LIC_YES : LIC_NO;
            runOnUiThread(() -> applyLicenseUi(okf));
        }, "license-check").start();
    }

    private void applyLicenseUi(final boolean ok) {
            if (statusView != null) {
                String desc = FeatureGate.describe(this, FeatureGate.CAMERA_GUARD);
                // 4.1.7：正式授权时 describe 本身就是「已开通」，别再拼成「已开通 · 已开通」。
                String text = ok
                        ? (desc.startsWith("已开通") ? desc : ("已开通 · " + desc))
                        : ("未开通 · " + desc);
                statusView.setText(text);
                // 2026-12-26 WCAG：Ui.GREEN 填充色压浅底仅 1.75:1，状态文字改用 GOOD_TXT（4.80:1）
                statusView.setTextColor(ok ? Ui.GOOD_TXT : Ui.BAD_TXT);
            }
            if (trialBtn != null) {
                boolean canTrial = !ok && "not_started".equals(
                        FeatureGate.reason(FeatureGate.CAMERA_GUARD));
                trialBtn.setVisibility(canTrial ? View.VISIBLE : View.GONE);
            }
            setBodyEnabled(ok);
    }

    /** 整页设置项的启用/禁用（视觉 + 不可点）。 */
    private void setBodyEnabled(boolean on) {
        if (body == null) {
            return;
        }
        body.setAlpha(on ? 1f : 0.4f);
        setEnabledDeep(body, on);
        // 2.9.53：**未授权时不再停摄像头**。
        // 旧版一未授权就 stopCamera()，导致断网 30 分钟就把服务停掉，
        // 而 camOn 仍为 true → "开关开着其实没跑"，且休息页的护眼约束
        // 因 faceSeenRecently 恒 false 而静默失效。
        // 现在只禁用界面；是否真的该停由家长主动关开关决定。
    }

    private void setEnabledDeep(View v, boolean on) {
        v.setEnabled(on);
        v.setClickable(on);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                setEnabledDeep(g.getChildAt(i), on);
            }
        }
    }

    private void onStartTrial() {
        // 4.1.6 真机修复：FeatureGate.startTrial 内部是网络请求（httpPost），
        // 原来直接在主线程调用 → NetworkOnMainThreadException → 永远走 else 分支
        // 提示"开通失败请检查网络"，而服务端账号其实早已 enabled。
        // 与 MembershipActivity.startTrial / MainActivity 远程数据试用保持一致：
        // 网络放后台线程，Toast 与界面刷新回主线程。
        Toast.makeText(this, "正在开通…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final boolean ok = FeatureGate.startTrial(this, FeatureGate.CAMERA_GUARD);
            runOnUiThread(() -> {
                Toast.makeText(this, ok ? "已开始 7 天试用" : "开通失败，请检查网络或先登录账号",
                        Toast.LENGTH_LONG).show();
                refreshLicense();
            });
        }, "cam-trial").start();
    }

    /** 4.4.16 真机修复：本页此前从不申请 CAMERA 运行时权限（全库只有本页的保存入口会启动相机前台服务）。 */
    private static final int REQ_CAMERA = 77;

    /** 保存：把界面上的值写入配置，并按需启停相机服务。 */
    private void onSave() {
        if (licState == LIC_UNKNOWN) {
            Toast.makeText(this, "正在校验授权，请稍候再保存", Toast.LENGTH_SHORT).show();
            return;
        }
        if (licState == LIC_NO) {
            Toast.makeText(this, "该功能未开通，无法保存", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean wantCam = camSwitch != null && camSwitch.isChecked();
        if (wantCam && !hasCameraPermission()) {
            // 华为真机实测：android.permission.CAMERA granted=false，开关勾着但 CameraGuardService.start()
            // 只会返回「没有相机权限…」。先弹系统授权，回调里再落配置。
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        applySave(wantCam);
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_CAMERA) {
            return;
        }
        boolean granted = grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (granted) {
            applySave(camSwitch != null && camSwitch.isChecked());
        } else {
            // 拒绝权限：开关自动弹回关闭，不保存 cam_on（docs/43 §11 第 2 项）。
            if (camSwitch != null) {
                camSwitch.setChecked(false);
            }
            GuardState.setCamOn(this, false);
            Toast.makeText(this, "没有相机权限，距离与姿势提醒打不开", Toast.LENGTH_LONG).show();
        }
    }

    /** 权限确认后真正落盘并启停相机服务。 */
    private void applySave(boolean wantCam) {
        GuardState.setCamPosture(this, camPosture != null && camPosture.isChecked());
        GuardState.setCamWalk(this, camWalk != null && camWalk.isChecked());
        GuardState.setCamEat(this, camEat != null && camEat.isChecked());
        GuardState.setCamRequireFace(this, camRequireFace != null && camRequireFace.isChecked());
        if (camDistanceEdit != null) {
            try {
                int cm = Integer.parseInt(camDistanceEdit.getText().toString().trim());
                GuardState.setCamDistanceCm(this, Math.max(15, Math.min(60, cm)));
            } catch (Throwable ignored) {
            }
        }
        if (wantCam) {
            String err = CameraGuardService.start(this);
            if (err != null) {
                Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                return;
            }
            GuardState.setCamOn(this, true);
        } else {
            stopCamera();
            GuardState.setCamOn(this, false);
        }
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        finish();   // 内部跳转标记由 MainActivity.onResume 自动配平
    }

    private void stopCamera() {
        try {
            stopService(new android.content.Intent(this, CameraGuardService.class));
        } catch (Throwable ignored) {
        }
    }

    /** 构建设置项。 */
    private void buildSettings(LinearLayout box) {
        camSwitch = new Switch(this);
        camSwitch.setTextSize(14);
        camSwitch.setTextColor(Ui.INK);
        camSwitch.setText("启用摄像头提醒");
        camSwitch.setChecked(GuardState.camOn(this));
        box.addView(camSwitch);

        box.addView(Ui.ghost(this, "打开检测预览（对照测试）", v -> {
            if (licState != LIC_YES) {
                Toast.makeText(this, licState == LIC_UNKNOWN ? "正在校验授权…" : "该功能未开通",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            startActivity(new android.content.Intent(this, CameraPreviewActivity.class));
        }));

        // 距离阈值
        TextView dLabel = new TextView(this);
        dLabel.setTextSize(13);
        dLabel.setTextColor(Ui.SUB);
        dLabel.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 4));
        dLabel.setText("离得太近的距离阈值（厘米，15–60）");
        box.addView(dLabel);

        camDistanceEdit = new EditText(this);
        camDistanceEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        camDistanceEdit.setText(String.valueOf(GuardState.camDistanceCm(this)));
        box.addView(camDistanceEdit);
        box.addView(margin(Ui.dp(this, 10)));

        camPosture = new Switch(this);
        camPosture.setTextSize(14);
        camPosture.setTextColor(Ui.INK);
        camPosture.setText("躺着看的时候提醒");
        camPosture.setChecked(GuardState.camPosture(this));
        box.addView(camPosture);

        camWalk = new Switch(this);
        camWalk.setTextSize(14);
        camWalk.setTextColor(Ui.INK);
        camWalk.setText("走路看手机时提醒");
        camWalk.setChecked(GuardState.camWalk(this));
        box.addView(camWalk);

        camEat = new Switch(this);
        camEat.setTextSize(14);
        camEat.setTextColor(Ui.INK);
        camEat.setText("边吃边看时提醒");
        camEat.setChecked(GuardState.camEat(this));
        box.addView(camEat);

        camRequireFace = new Switch(this);
        camRequireFace.setTextSize(14);
        camRequireFace.setTextColor(Ui.INK);
        camRequireFace.setText("必须看着屏幕（看不到脸就不让看）");
        camRequireFace.setChecked(GuardState.camRequireFace(this));
        box.addView(camRequireFace);

        box.addView(margin(Ui.dp(this, 12)));
        box.addView(Ui.ghost(this, "摄像头诊断日志（发给售后）", v -> showDiag()));
    }

    /** 2.9.52：读取 CAM_DIAG.log 尾部（日志实际写在外置私有目录）。 */
    private void showDiag() {
        String text = readDiagTail(8000);
        final String body = (text == null || text.isEmpty())
                ? "还没有摄像头诊断记录。\n先打开「启用摄像头提醒」，正常用一会儿再来。"
                : text;
        { android.app.AlertDialog _tk = new android.app.AlertDialog.Builder(this)
                .setTitle("摄像头诊断日志")
                .setMessage(body)
                .setPositiveButton("复制", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager)
                                    getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("cam", body));
                        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .create();
ThemeKit.apply(_tk, this); _tk.show(); }
    }

    private String readDiagTail(int maxBytes) {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) {
                dir = getFilesDir();
            }
            java.io.File f = new java.io.File(dir, "CAM_DIAG.log");
            if (!f.exists()) {
                return "";
            }
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            try {
                long len = raf.length();
                long from = Math.max(0, len - maxBytes);
                raf.seek(from);
                byte[] buf = new byte[(int) (len - from)];
                raf.readFully(buf);
                return new String(buf, java.nio.charset.StandardCharsets.UTF_8);
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return "读取失败：" + t;
        }
    }

    private View margin(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        return v;
    }
}
