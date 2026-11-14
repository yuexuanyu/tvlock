package com.gathin.tvlock.guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * 摄像头提醒的前台服务（{@code foregroundServiceType="camera"}）。
 *
 * <p>为什么要单独一个服务，而不是并进 {@link GuardService}：Android 10+ 的相机访问要求
 * 「前台服务 + camera 类型」；而 {@code GuardService} 是 {@code specialUse} 类型、开机自启、
 * 长期常驻，如果把 camera 类型也挂上去，等于声明「本服务随时在用相机」——系统会按更严的规则
 * 限制它，也会让用户看到常驻的相机占用提示。拆开后，只有家长真的打开「距离与姿势提醒」时
 * 才会起这个服务，关掉即停。
 *
 * <p>另一条边界：本服务只负责取帧与判读，不写任何文件、不上传、不截图。
 */
public final class CameraGuardService extends Service implements PostureMonitor.Nudge {
    private static final String TAG = "GuardCam";
    private static final String CH = "guard_cam";
    private static final int NOTI = 1002;

    private PostureMonitor monitor;

    /** 家长在设置里打开开关时调用（必须在前台 Activity 里调，Android 12+ 才允许起 camera 前台服务）。 */
    public static void start(Context ctx) {
        try {
            Intent i = new Intent(ctx, CameraGuardService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            Log.w(TAG, "启动摄像头服务失败（可能没给相机权限）", t);
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, CameraGuardService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // 2.3.3：整段包起来。真机反馈「一开摄像头就闪退」——服务里抛任何异常
        // 都会直接崩进程，而家长根本不知道发生了什么。现在失败只降级：
        // 上报一条已捕获异常，关掉开关，下次家长打开 App 能在自检里看到原因。
        try {
            createChannel();
            Notification n = build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTI, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            } else {
                startForeground(NOTI, n);
            }
        } catch (Throwable t) {
            AppCrash.recordHandled(this, "CameraGuardService.startForeground", t);
            stopSelf();
            return;
        }
        try {
            monitor = new PostureMonitor(this, this);
            monitor.start();
            // 2.4.6：start() 内部失败时会 return（不抛异常），服务却还挂着、
            // 开关还是 on，家长看到的就是「开着但没画面」。这里显式判定。
            if (!monitor.started()) {
                String d = monitor.diagnose();
                Log.w(TAG, "监控未真正启动：" + d);
                GuardState.setCamOn(this, false);
                GuardState.setQuizFailReason(this, "摄像头提醒未启动：" + d);
                AppCrash.recordHandled(this, "PostureMonitor.start 未就绪", null);
                stopSelf();
                return;
            }
        } catch (Throwable t) {
            // 模型/相机初始化失败：记证据 + 关掉开关，避免家长以为「开着」但实际没生效
            Log.w(TAG, "摄像头提醒启动失败", t);
            AppCrash.recordHandled(this, "CameraGuardService.monitor.start", t);
            GuardState.setCamOn(this, false);
            GuardState.setQuizFailReason(this,
                    "摄像头提醒启动失败（已自动关闭）：" + t.getClass().getSimpleName());
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 家长关掉开关时用 stopService；正常被系统杀掉时不要自动复活（开机/重启由 GuardService 决定）。
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        try {
            if (monitor != null) {
                monitor.stop();
                monitor = null;
            }
        } catch (Throwable t) {
            Log.w(TAG, "停止监控失败", t);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onNudge(String key, String text) {
        NudgeOverlay.show(this, text);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CH, "距离与姿势提醒",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("摄像头在端侧判断距离与姿势，只显示提醒，不录像");
        nm.createNotificationChannel(ch);
    }

    private Notification build() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setContentTitle("距离与姿势提醒")
                .setContentText("摄像头只在本机判断，不上传、不录像")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true);
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        b.setContentIntent(PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        return b.build();
    }
}
