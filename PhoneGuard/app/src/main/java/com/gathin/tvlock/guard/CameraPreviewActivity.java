package com.gathin.tvlock.guard;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 摄像头预览与检测对照页（2.3.9）。
 *
 * <p>给家长做对照测试用：右边（下）是实时画面，上面是当前判读结论与距离估计。
 * 帧率 **1 秒 1 帧**，不是视频流 —— 目的是「看清判得对不对」，
 * 不是为了当监控用，也避免耗电和发热。
 *
 * <p>隐私：只在本 Activity 存活期间取帧；退出页面立即停预览、回到 1.5 秒的常态节奏。
 * 画面不落盘、不上传。
 */
public class CameraPreviewActivity extends Activity implements PostureMonitor.PreviewSink {

    private ImageView frameView;
    private TextView verdictView;
    private TextView hintView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));

        TextView title = new TextView(this);
        title.setText("摄像头检测对照");
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        verdictView = new TextView(this);
        verdictView.setTextSize(20);
        verdictView.setTypeface(Typeface.DEFAULT_BOLD);
        verdictView.setGravity(Gravity.CENTER);
        verdictView.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 8));
        verdictView.setTextColor(Color.WHITE);
        verdictView.setText("等待第一帧…");
        root.addView(verdictView);

        frameView = new ImageView(this);
        frameView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        frameView.setBackgroundColor(0xFF0A141E);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(frameView, fp);

        hintView = new TextView(this);
        hintView.setTextSize(12);
        hintView.setTextColor(0xFFA9BFD4);
        hintView.setGravity(Gravity.CENTER);
        hintView.setPadding(0, Ui.dp(this, 10), 0, 0);
        hintView.setText("实时预览（约 9 fps）· 画面只在本机处理，不保存不上传\n"
                + "绿点=识别到的关节，橙色结论=姿势需要调整");
        root.addView(hintView);

        setContentView(root);

        PostureMonitor m = PostureMonitor.current();
        if (m == null) {
            verdictView.setText("摄像头服务没在跑\n请到「配置 → 启用摄像头提醒」关掉再打开一次");
            hintView.setText("如果开关已开但仍显示这句，说明服务启动失败；\n"
                    + "请到「我的 → 崩溃日志」看具体原因。");
            return;
        }
        m.setPreview(this);
        verdictView.setText(m.lastVerdict().isEmpty() ? "等待第一帧…" : m.lastVerdict());
        startDiagTick();
    }

    /** 2.4.3：每秒把「取帧链路状态」刷到 hint，黑屏时也能看出卡在哪一步。 */
    private void startDiagTick() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                PostureMonitor m = PostureMonitor.current();
                if (m != null) {
                    hintView.setText(m.diagnose()
                            + "\n每秒 1 帧 · 画面只在本机处理，不保存不上传");
                }
                ui.postDelayed(this, 1000L);
            }
        });
    }

    @Override
    public void onFrame(final Bitmap frame, final String verdict, final boolean ok) {
        ui.post(() -> {
            if (isFinishing()) {
                return;
            }
            frameView.setImageBitmap(frame);
            verdictView.setText(verdict);
            // 绿=正常，橙=违规（与遮挡层同一套判定）
            verdictView.setTextColor(ok ? 0xFF4FD1A0 : 0xFFFFB15C);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 2.6.2：进相机预览/对照页时，本 App 的家长界面在前台 ——
        // 不该继续累计"孩子使用时长"，也不该到点弹题把这个调试页盖住。
        MainActivityGate.onResume();
        GuardState.setParentUiPaused(this, true);
    }

    @Override
    protected void onPause() {
        MainActivityGate.onPause();
        GuardState.setParentUiPaused(this, false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        // 2.7.5：内部跳转结束，之后按正常规则判断「离开即失效」
        MainActivityGate.exitInternal();
        // 退出即停预览，回到常态帧率；不停整个监控（家长可能还要它继续工作）
        PostureMonitor m = PostureMonitor.current();
        if (m != null) {
            m.setPreview(null);
        }
        ui.removeCallbacksAndMessages(null);
        GuardState.setParentUiPaused(this, false);
        super.onDestroy();
    }
}
