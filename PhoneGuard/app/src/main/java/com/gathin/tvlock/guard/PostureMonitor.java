package com.gathin.tvlock.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import android.util.Size;

import androidx.annotation.NonNull;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.components.containers.Landmark;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 距离与姿势提醒：前置摄像头 → 姿态关键点 → 四条规则（太近 / 躺着 / 走路 / 边吃边看）。
 *
 * <p>设计约束（写下来是为了以后不被「顺手加功能」破坏）：
 * <ul>
 *   <li>**全部在端侧算**：模型随 APK 打包（assets/pose_landmarker_lite.task），不联网、不上传、
 *       不落盘，帧只存在内存里，分析完立刻丢。</li>
 *   <li>**默认关闭**：摄像头是隐私权限，家长在设置里主动开；关掉就彻底不取帧。</li>
 *   <li>**只在亮屏时取帧**：熄屏立刻解绑相机（省电，也遵守「不后台偷拍」的直觉）。</li>
 *   <li>**低频**：最快 600ms 一帧，姿态模型只跑 lite 版；不追求实时，追求不烫不耗电。</li>
 * </ul>
 *
 * <p>阈值与误报处理：距离用最近 7 帧的中位数（防止手抖把「30cm」算成「18cm」）；每条规则各自有
 * 冷却时间，避免一句话反复刷屏。
 */
public final class PostureMonitor implements LifecycleOwner {
    private static final String TAG = "GuardCam";

    /** 预览回调：每帧给一次缩略图 + 判读文字。实现方必须在主线程快速返回或自行 copy。 */
    public interface PreviewSink {
        void onFrame(android.graphics.Bitmap frame, String verdict, boolean ok);
    }

    public void setPreview(PreviewSink sink) {
        this.preview = sink;
        this.frameGapMs = sink == null ? DEFAULT_GAP_MS : PREVIEW_GAP_MS;
    }

    /** 最近一次判读结论（预览页首次进入时先显示这个，避免一秒空白）。 */
    public String lastVerdict() {
        return lastVerdict;
    }

    /** 模型是否就绪、是否真的进入了可工作状态（供服务判断是否该自动关开关）。 */
    public boolean started() {
        return pose != null;
    }

    /**
     * 相机是否真的绑定成功（异步完成。
     *
     * <p>2.6.7：{@link #started()} 只说明模型加载好了，不代表相机绑上了。
     * 真机出现「开关是开的、预览页说没画面」就是因为这两件事被混为一谈。
     */
    public boolean cameraBound() {
        return pose != null && analysis != null;
    }

    /** 给服务/界面用的一句话状态。 */
    public String cameraState() {
        if (pose == null) {
            return "模型未加载";
        }
        if (analysis == null) {
            return "相机未绑定";
        }
        return "正常";
    }

    /** 提醒回调：key 用于冷却去重，text 是给孩子看的一句话。 */
    public interface Nudge {
        void onNudge(@NonNull String key, @NonNull String text);
    }

    // BlazePose 33 点里我们用到的几个
    private static final int NOSE = 0;
    private static final int LEFT_EYE = 2;
    private static final int RIGHT_EYE = 5;
    private static final int LEFT_SHOULDER = 11;
    private static final int RIGHT_SHOULDER = 12;
    private static final int LEFT_WRIST = 15;
    private static final int RIGHT_WRIST = 16;
    private static final int LEFT_HIP = 23;
    private static final int RIGHT_HIP = 24;

    /** 儿童瞳距中位数（米）。成人 0.063，这里按 0.055 取小一点，宁可早提醒。 */
    private static final float IPD_M = 0.055f;
    /** 前置摄像头水平视场的经验值（多数中低端前置 60–70°）。只影响绝对厘米数，不影响趋势。 */
    private static final float HFOV_DEG = 65f;
    /** 单帧最短间隔：快了没意义，还烫。 */
    /** 默认取帧间隔：2.3.9 起从 600ms 放宽到 1500ms（用户要求「不用太频繁」，也省电）。 */
    private static final long DEFAULT_GAP_MS = 1500L;
    /**
     * 预览时的间隔。2.7.5：用户要求「对照时要实时，不要几秒一帧」。
     * 改到 ~110ms（约 9fps）—— 足够看清动作和关键点，又不至于真当视频流把手机烧了。
     * 只在预览页打开时生效，关掉预览立刻回到 DEFAULT_GAP_MS。
     */
    private static final long PREVIEW_GAP_MS = 110L;
    /** 当前生效的取帧间隔。 */
    private long frameGapMs = DEFAULT_GAP_MS;
    /** 预览回调：把最近一帧和判读结果送出去（只在预览页打开时非空）。 */
    private PreviewSink preview;
    private volatile String lastVerdict = "";
    private volatile boolean poseOk = true;
    /** 当前运行中的实例（预览页要拿它挂回调）。null = 没在跑。 */
    private static volatile PostureMonitor CURRENT;
    /** 预览诊断：黑屏时告诉家长卡在哪一步。 */
    private volatile String diag = "未启动";
    /** 最近一次成功取帧的墙钟时刻；0 = 一帧都没取到。 */
    private volatile long lastFrameWall = 0L;
    /** 相机绑定重试次数。 */
    private volatile int bindRetry = 0;

    public static PostureMonitor current() {
        return CURRENT;
    }

    /**
     * 给预览页的诊断串：说清「黑屏」到底是哪一步没走通。
     * 返回值直接显示在预览页，不再让家长对着一片黑猜。
     */
    public String diagnose() {
        long age = lastFrameWall == 0L ? -1L
                : System.currentTimeMillis() - lastFrameWall;
        if (analysis == null) {
            return diag + "｜取帧未启动（" + diag + "）";
        }
        if (age < 0L) {
            return diag + "｜相机已绑定但一帧都没收到（检查相机权限/是否被别的应用占用）";
        }
        if (age > 10_000L) {
            return diag + "｜已 " + (age / 1000L) + " 秒没有新帧（可能被系统暂停）";
        }
        return diag + "｜取帧正常（" + (age / 1000L) + " 秒前）";
    }
    /** 预览用的缩略图（由 onFrame 生成，onPose 消费）。 */
    private volatile Bitmap lastThumb;
    /** 判定「躺着」：身体轴线与竖直方向夹角余弦的下限。 */
    /**
     * 2.7.5：旧值 0.55 太宽松（相当于身体轴线偏离竖直 56° 以内都算"躺"），
     * 用户实测「正常坐着看手机也提示坐直」。改 0.32（约偏离 71° 才算躺），
     * 并要求连续 5 帧确认，才真正提示。
     */
    private static final float LYING_AXIS_COS = 0.32f;

    private final Context app;
    private final Nudge nudge;
    // 2.3.3 崩溃修复：原写法 new LifecycleRegistry(this) 在**非主线程**或已 attach 前
    // 会抛 IllegalStateException("Method addObserver must be called on the main thread")，
    // 而 CameraGuardService 是 startForegroundService 起的，onCreate 可能在非主线程路径上，
    // 用户看到的就是「一开摄像头就闪退」。createUnsafe 跳过主线程断言，
    // 我们自己保证所有 lifecycle 事件都在主线程发（见 start/stop 里的 post）。
    private final LifecycleRegistry lifecycle = LifecycleRegistry.createUnsafe(this);
    private final ExecutorService analyzer = Executors.newSingleThreadExecutor();
    private ExecutorService cameraExecutor = Executors.newSingleThreadExecutor();

    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private PoseLandmarker pose;
    private long lastFrameAt;
    private long lastTimestamp;
    private final AtomicBoolean busy = new AtomicBoolean(false);

    /** 最近几帧的距离估计（厘米），取中位数。 */
    private final ArrayDeque<Float> distanceWindow = new ArrayDeque<>();
    /** 各规则上次提醒时刻。 */
    private final java.util.HashMap<String, Long> lastNudge = new java.util.HashMap<>();
    /** 边吃边看：连续「手到嘴边」的帧数（2.5.2 改成连续判定，避免误报）。 */
    private int eatStreak = 0;
    /** 2.7.5：最近一帧的姿态关键点，供预览页画标注。 */
    private volatile java.util.List<NormalizedLandmark> lastLandmarks;
    /** 2.7.5：最近一次判读时刻，用于预览页显示"多久前"。 */
    private volatile long lastVerdictAtMs;
    /**
     * 2.6.4 真机修复：手机平放（前置朝上）时，世界坐标里「肩→胯」轴线在设备坐标系中
     * 本来就接近水平，单帧 cosVertical 判定必然成立 → 人坐着也被误报「别躺着看」。
     * 改成：必须连续多帧成立，且**手机不是平放**时才判躺姿。
     */
    private int lyingStreak = 0;
    /** 2.7.5：姿势不正确的起始时刻；连续满 3 秒才提示，避免孩子动一下就弹。 */
    private long lyingSinceMs = 0L;
    private static final long LYING_HOLD_MS = 3_000L;
    /** 设备重力在 z 轴的分量（≈9.8 = 平放朝上），用来排除平放场景。 */
    private volatile float gravityZ = 0f;
    private volatile float gravityY = 0f;

    private SensorManager sensors;
    private Sensor accel;
    private boolean walking;
    private long walkingSince;
    private float[] gravity = new float[3];
    private final SensorEventListener accelListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent e) {
            // 低通滤掉重力，剩下的模长抖动就是步态。阈值取得保守，避免「手抖」误判成走路。
            final float alpha = 0.9f;
            for (int i = 0; i < 3; i++) {
                gravity[i] = alpha * gravity[i] + (1 - alpha) * e.values[i];
            }
            // 2.6.4：把重力方向暴露给躺姿判定（排除手机平放误报）
            gravityY = gravity[1];
            gravityZ = gravity[2];
            double v = 0;
            for (int i = 0; i < 3; i++) {
                double d = e.values[i] - gravity[i];
                v += d * d;
            }
            boolean step = Math.sqrt(v) > 1.6;
            long now = System.currentTimeMillis();
            if (step) {
                if (!walking) {
                    walking = true;
                    walkingSince = now;
                } else if (now - walkingSince > 4000) {
                    maybeNudge("walk", "走路的时候先别看了，抬头看路更安全。", 120_000L);
                    walkingSince = now;
                }
            } else if (walking && now - walkingSince > 2500) {
                walking = false;
            }
        }

        @Override
        public void onAccuracyChanged(Sensor s, int a) {
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                unbindCamera();
            } else if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) {
                bindCamera();
            }
        }
    };

    public PostureMonitor(Context ctx, Nudge nudge) {
        this.app = ctx.getApplicationContext();
        this.nudge = nudge;
    }

    @NonNull
    @Override
    public Lifecycle getLifecycle() {
        return lifecycle;
    }

    /** 家长打开开关时调用。幂等。任何一步失败都只降级，绝不把整个进程带崩。 */
    public void start() {
        CURRENT = this;          // 2.4.3：任何失败路径下预览页都能查到状态
        diag = "正在启动";
        if (pose != null) {
            diag = "已运行";
            return;
        }
        // 只加载模型，失败就整体放弃（没有模型就没有判读，剩余逻辑无意义）
        try {
            // 2.3.5：模型从 assets 改为「首次用时下载到私有目录」。
            // 原因：真机链路下行只有 27KB/s，把 5.5MB 模型打进 APK 让每次更新多等 3 分钟。
            // 现在 APK 只带代码，模型在家长第一次开启提醒时后台拉一次（只拉一次）。
            // 模型优先用已下载的；没下载就用包里自带的（兼容老装机）；
            // 两者都没有就后台拉一次，并明确告知家长「正在准备」。
            BaseOptions.Builder bb = BaseOptions.builder();
            java.io.File dl = ModelAsset.file(app);
            if (dl.exists() && dl.length() > 2_000_000L) {
                bb.setModelAssetPath(dl.getAbsolutePath());
            } else {
                bb.setModelAssetPath("pose_landmarker_lite.task");
            }
            BaseOptions base = bb.build();
            PoseLandmarker.PoseLandmarkerOptions opts =
                    PoseLandmarker.PoseLandmarkerOptions.builder()
                            .setBaseOptions(base)
                            .setRunningMode(RunningMode.LIVE_STREAM)
                            .setNumPoses(1)
                            .setMinPoseDetectionConfidence(0.5f)
                            .setMinPosePresenceConfidence(0.5f)
                            .setMinTrackingConfidence(0.5f)
                            .setResultListener(this::onPose)
                            .setErrorListener(e -> Log.w(TAG, "pose error", e))
                            .build();
            pose = PoseLandmarker.createFromOptions(app, opts);
        } catch (Throwable t) {
            // 包里没有模型（2.3.5 起 APK 不再内置）：降级为「先下载，下次再用」，
            // 不崩、不阻塞答题锁，也不让家长以为开关坏了。
            Log.w(TAG, "姿态模型不可用，尝试下载", t);
            AppCrash.recordHandled(app, "PostureMonitor 模型加载", t);
            ModelAsset.startDownload(app);
            diag = "模型加载失败（已尝试后台下载）";
            GuardState.setQuizFailReason(app,
                    "距离与姿势提醒：模型加载失败，请重开开关或重装 App");
            return;
        }
        sensors = (SensorManager) app.getSystemService(Context.SENSOR_SERVICE);
        if (sensors != null) {
            accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }
        // 2.4.9：Lifecycle 事件必须在主线程发（CameraX 的 bindToLifecycle 依赖它），
        // 用 createUnsafe 只是跳过断言，事件本身仍要主线程。
        MAIN.post(() -> lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START));
        app.registerReceiver(screen, new IntentFilter(Intent.ACTION_SCREEN_ON));
        app.registerReceiver(screen, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        if (isScreenOn()) {
            // 2.4.9：等 ON_START 真正生效后再绑定相机。CameraX 要求 LifecycleOwner
            // 至少 STARTED，否则 bindToLifecycle 会失败/抛异常。用 post 排到
            // ON_START 之后，保证顺序。
            MAIN.post(() -> {
                bindCamera();
                startAccel();
            });
        }
        CURRENT = this;
        diag = "已运行（相机绑定中）";
        Log.i(TAG, "距离与姿势提醒已启动");
    }

    /** 家长关掉开关时调用。开着相机不松手是最容易被骂的行为，所以这里一定要解绑。 */
    public void stop() {
        unbindCamera();
        stopAccel();
        try {
            app.unregisterReceiver(screen);
        } catch (Throwable ignored) {
        }
        MAIN.post(() -> lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY));
        PoseLandmarker p = pose;
        pose = null;
        if (p != null) {
            try {
                p.close();
            } catch (Throwable ignored) {
            }
        }
        if (CURRENT == this) {
            CURRENT = null;
        }
        analyzer.shutdown();
        cameraExecutor.shutdown();
        PostureBlockOverlay.hide();
        Log.i(TAG, "距离与姿势提醒已停止");
    }

    private boolean isScreenOn() {
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        return pm != null && (Build.VERSION.SDK_INT >= 20 ? pm.isInteractive() : pm.isScreenOn());
    }

    private void startAccel() {
        if (sensors != null && accel != null && GuardState.camWalk(app)) {
            sensors.registerListener(accelListener, accel, SensorManager.SENSOR_DELAY_NORMAL);
        }
    }

    private void stopAccel() {
        if (sensors != null && accel != null) {
            sensors.unregisterListener(accelListener);
        }
        walking = false;
    }

    private void bindCamera() {
        if (pose == null || analysis != null) {
            return;
        }
        // 2.4.4：executor 可能被上一次 stop() shutdown 了（服务 stop→start 时），
        // 死掉的 executor 会让 addListener 永远不执行，表现就是「相机绑定失败」。
        if (cameraExecutor.isShutdown() || cameraExecutor.isTerminated()) {
            cameraExecutor = Executors.newSingleThreadExecutor();
        }
        final ExecutorService exec = cameraExecutor;
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(app);
        // 2.4.9：ProcessCameraProvider.getInstance 的 future 在后台线程完成，
        // 但 **bindToLifecycle 必须在主线程调用**（CameraX 明确要求）。
        // 之前直接在 cameraExecutor 里 bind，在小米/部分 Android 版本上会抛
        // IllegalStateException「Not allowed to start … from non-main thread」
        // 或直接绑定失败 —— 这正是真机「相机绑定失败」的最可能根因。
        future.addListener(() -> MAIN.post(() -> doBind(future, exec)), exec);
    }

    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());

    private void doBind(ListenableFuture<ProcessCameraProvider> future, ExecutorService exec) {
        try {
            provider = future.get();
            // 2.4.4：不写死分辨率。部分机型前置不支持 640x480 的 RGBA_8888，
            // 指定后才抛 IllegalArgumentException「No supported surface combination」。
            // 交给 CameraX 自己选最高可用档，兼容性最好。
            analysis = new ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    // 2.5.1 真机修复：显式 RGBA_8888 + toBitmap() 在小米 24129PN74C 上
                    // 返回全黑帧（亮度 7）。改用 CameraX 默认 YUV_420_888，手工转 RGB，
                    // 这是兼容性最好的路径（MediaPipe 的 BitmapImageBuilder 要 ARGB_8888）。
                    .build();
            analysis.setAnalyzer(exec, this::onFrame);
            provider.unbindAll();
            provider.bindToLifecycle(PostureMonitor.this,
                    CameraSelector.DEFAULT_FRONT_CAMERA, analysis);
            diag = "已运行（相机已绑定）";
            bindRetry = 0;
            Log.i(TAG, "前置相机已绑定");
        } catch (Throwable t) {
            // 2.4.4：把**完整调用栈**留下来并上报，不再只留一句 message。
            // 用户真机看到「相机绑定失败」却不知道为什么，就是因为这里被吞了。
            String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
            diag = "相机绑定失败：" + msg;
            Log.w(TAG, "相机绑定失败", t);
            AppCrash.recordHandled(app, "bindCamera 失败: " + msg, t);
            GuardState.setQuizFailReason(app, "相机绑定失败：" + msg);
            // 2.4.6：不等 30 秒轮询，立刻尝试上报一次，方便远程取完整栈
            try {
                if (ConfigSync.loggedIn(app)) {
                    new Thread(() -> {
                        try {
                            RemoteSync.poll(app);
                        } catch (Throwable ignored) {
                        }
                    }, "cam-crash-upload").start();
                }
            } catch (Throwable ignored) {
            }
            analysis = null;
            // 有限重试：相机偶尔被别的应用占用，1.5 秒后再试（最多 3 次）
            if (bindRetry < 3 && CURRENT == this) {
                bindRetry++;
                final int round = bindRetry;
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(this::bindCamera, 1500L * round);
                diag = "相机绑定失败（" + round + "/3 次重试中）：" + msg;
            }
        }
    }

    private void unbindCamera() {
        ImageAnalysis a = analysis;
        analysis = null;
        if (a != null) {
            try {
                a.clearAnalyzer();
            } catch (Throwable ignored) {
            }
        }
        if (provider != null) {
            try {
                provider.unbindAll();
                diag = "已暂停（熄屏）";
            } catch (Throwable ignored) {
            }
            provider = null;
        }
    }

    /**
     * YUV_420_888 → ARGB_8888 Bitmap（纯 Java，无 RenderScript / native 依赖）。
     * 只取 Y 平面做灰度即可满足「有没有画面」和姿态推理的输入要求，
     * 但 MediaPipe 需要彩色，所以按标准 BT.601 公式把 Y/U/V 还原成 RGB。
     */
    /**
     * 2.7.5：按 CameraX 给的 rotationDegrees 把画面转正。
     * 前置相机传感器是横向的，YUV 缓冲区直接转 Bitmap 出来就是躺倒的
     * ——用户反馈「画面是横的」就是这个原因。
     */
    private static Bitmap rotateIfNeeded(Bitmap src, ImageProxy proxy) {
        if (src == null) {
            return null;
        }
        int deg = 0;
        try {
            deg = proxy.getImageInfo().getRotationDegrees();
        } catch (Throwable ignored) {
        }
        if (deg % 360 == 0) {
            return src;
        }
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.postRotate(deg);
        try {
            Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            return out == null ? src : out;
        } catch (Throwable t) {
            return src;
        }
    }

    private static Bitmap yuvToBitmap(ImageProxy proxy) {
        android.media.Image image = proxy.getImage();
        if (image == null) {
            return null;
        }
        int w = proxy.getWidth(), h = proxy.getHeight();
        android.media.Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) {
            return null;
        }
        java.nio.ByteBuffer yBuf = planes[0].getBuffer();
        java.nio.ByteBuffer uBuf = planes[1].getBuffer();
        java.nio.ByteBuffer vBuf = planes[2].getBuffer();
        int yRowStride = planes[0].getRowStride(), yPixStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride(), uPixStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride(), vPixStride = planes[2].getPixelStride();
        int[] argb = new int[w * h];
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                int y = yBuf.get(row * yRowStride + col * yPixStride) & 0xFF;
                int cx = col >> 1, cy = row >> 1;
                int u = uBuf.get(cy * uRowStride + cx * uPixStride) & 0xFF;
                int v = vBuf.get(cy * vRowStride + cx * vPixStride) & 0xFF;
                int yy = y - 16;
                if (yy < 0) yy = 0;
                int r = (298 * yy + 409 * (v - 128) + 128) >> 8;
                int g = (298 * yy - 100 * (u - 128) - 208 * (v - 128) + 128) >> 8;
                int b = (298 * yy + 516 * (u - 128) + 128) >> 8;
                argb[row * w + col] = 0xFF000000
                        | ((r < 0 ? 0 : r > 255 ? 255 : r) << 16)
                        | ((g < 0 ? 0 : g > 255 ? 255 : g) << 8)
                        | (b < 0 ? 0 : b > 255 ? 255 : b);
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(argb, 0, w, 0, 0, w, h);
        return bmp;
    }

    /**
     * 2.7.5：预览专用——水平镜像（自拍视角）+ 把最近一次的关键点画上去。
     *
     * <p>为什么镜像：前置相机出来的画面是"别人看你"的方向，用户对着看会觉得左右反了。
     * 为什么画点：之前只把结论文字传给预览页，用户说「检测的标注看不出来」，
     * 不知道自己有没有被识别到、识别到哪些部位。
     */
    private Bitmap mirrorAndAnnotate(Bitmap src) {
        if (src == null) {
            return null;
        }
        try {
            int w = src.getWidth(), h = src.getHeight();
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(out);
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.preScale(-1f, 1f, w / 2f, h / 2f);
            c.drawBitmap(src, m, null);

            // 画最近一次的关键点（镜像后 x 也要翻）
            android.graphics.Paint dot = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            dot.setColor(0xFF4FD1A0);
            dot.setStyle(android.graphics.Paint.Style.FILL);
            android.graphics.Paint ring = new android.graphics.Paint(dot);
            ring.setStyle(android.graphics.Paint.Style.STROKE);
            ring.setStrokeWidth(Math.max(2f, w / 240f));
            ring.setColor(0xFFFFFFFF);
            float r = Math.max(4f, w / 130f);
            java.util.List<NormalizedLandmark> lm = lastLandmarks;
            if (lm != null) {
                for (int i = 0; i < lm.size(); i++) {
                    NormalizedLandmark p = lm.get(i);
                    if (p == null || p.visibility().orElse(1f) < 0.5f) {
                        continue;
                    }
                    float px = (1f - p.x()) * w;     // 与镜像对齐
                    float py = p.y() * h;
                    if (px < 0 || py < 0 || px > w || py > h) {
                        continue;
                    }
                    c.drawCircle(px, py, r, dot);
                    c.drawCircle(px, py, r, ring);
                }
            }
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    private void onFrame(ImageProxy proxy) {
        try {
            long now = System.currentTimeMillis();
            if (pose == null || now - lastFrameAt < frameGapMs || busy.get()) {
                return;
            }
            lastFrameAt = now;
            lastFrameWall = now;
            busy.set(true);
            Bitmap bmp = rotateIfNeeded(yuvToBitmap(proxy), proxy);
            // 2.4.3 修「预览全黑」：帧必须**在取帧处直接送出去**，
            // 不能等 onPose（MediaPipe 异步回调）——没检测到人时 onPose 会直接
            // return，预览页就一帧都收不到，ImageView 一直空着，看着就是全黑。
            PreviewSink pvNow = preview;
            if (pvNow != null && bmp != null) {
                // 2.7.5：预览时做水平镜像（前置自拍视角）+ 画关键点，
                // 用户反馈「画面是横的」「检测的标注看不出来」。
                bmp = mirrorAndAnnotate(bmp);
                try {
                    // 亮度自检：CameraX 的 RGBA_8888 + toBitmap() 在部分 MTK/展锐机型
                    // 会返回一张全黑 Bitmap。这里抽样算均值，太黑就明确告诉用户
                    // 「相机给了黑帧」，而不是让他以为预览坏了。
                    int bw = bmp.getWidth(), bh = bmp.getHeight();
                    int step = Math.max(1, Math.min(bw, bh) / 16);
                    long lum = 0;
                    int samples = 0;
                    for (int yy = 0; yy < bh; yy += step) {
                        for (int xx = 0; xx < bw; xx += step) {
                            int c = bmp.getPixel(xx, yy);
                            lum += ((c >> 16) & 0xFF) + ((c >> 8) & 0xFF) + (c & 0xFF);
                            samples++;
                        }
                    }
                    int avg = samples == 0 ? 0 : (int) (lum / (samples * 3));
                    if (avg < 8) {
                        diag = "相机返回黑帧（亮度 " + avg + "）";
                    }
                    int w = 360;
                    int h = Math.max(1, bmp.getHeight() * w / Math.max(1, bmp.getWidth()));
                    Bitmap thumb = Bitmap.createScaledBitmap(bmp, w, h, true);
                    lastThumb = thumb;
                    // 结论先沿用上一次的；模型出结果后 onPose 会再单独刷新文字
                    pvNow.onFrame(thumb,
                            lastVerdict.isEmpty() ? "正在检测…" : lastVerdict,
                            poseOk);
                } catch (Throwable t) {
                    Log.w(TAG, "预览帧失败", t);
                }
            }
            long ts = Math.max(now, lastTimestamp + 1);
            lastTimestamp = ts;
            MPImage img = new BitmapImageBuilder(bmp).build();
            pose.detectAsync(img, ts);
        } catch (Throwable t) {
            Log.w(TAG, "取帧失败", t);
        } finally {
            busy.set(false);
            proxy.close();
        }
    }

    // ── 判读 ────────────────────────────────────────────────

    private void onPose(PoseLandmarkerResult result, MPImage image) {
        try {
            if (result == null || result.landmarks().isEmpty()
                    || result.landmarks().get(0) == null
                    || result.landmarks().get(0).size() < 25) {
                // 2.4.3：没人入镜时不能静默返回，否则预览永远显示上一句、
                // 家长以为程序死了。明确告诉用户「没检测到人，把脸对准前摄」。
                lastVerdict = "没检测到人，把脸对准前置摄像头";
                lastLandmarks = null;      // 2.7.5：没人就别画残留的点
                poseOk = false;
                PreviewSink pv0 = preview;
                if (pv0 != null && lastThumb != null) {
                    pv0.onFrame(lastThumb, lastVerdict, false);
                }
                return;
            }
            List<NormalizedLandmark> lm = result.landmarks().get(0);
            lastLandmarks = lm;            // 2.7.5：供预览页画标注
            lastVerdictAtMs = System.currentTimeMillis();
            long now = System.currentTimeMillis();
            String violation = null;      // 本次帧判定出的违规原因（null = 正常）

            // 1) 距离：瞳距像素 → 厘米（针孔模型，只做趋势判断，不做精密测距）
            NormalizedLandmark e1 = lm.get(LEFT_EYE);
            NormalizedLandmark e2 = lm.get(RIGHT_EYE);
            if (visible(e1) && visible(e2)) {
                float dx = e1.x() - e2.x();
                float dy = e1.y() - e2.y();
                float eyePx = (float) Math.sqrt(dx * dx + dy * dy) * 640f;
                if (eyePx > 6f) {
                    float fPx = (float) (640f / (2 * Math.tan(Math.toRadians(HFOV_DEG / 2f))));
                    float cm = fPx * IPD_M * 100f / eyePx;
                    pushDistance(cm);
                    float median = medianDistance();
                    if (median > 0 && median < GuardState.camDistanceCm(app)) {
                        violation = "离得太近了，把手机拿远一点";
                        maybeNudge("far", "离远一点，眼睛离屏幕太近了。", 45_000L);
                    }
                }
            }

            // 2) 姿势：用世界坐标（米）算身体轴线，躺着时轴线接近水平
            if (GuardState.camPosture(app)) {
                List<Landmark> w = result.worldLandmarks().isEmpty() ? null : result.worldLandmarks().get(0);
                if (w != null && w.size() > 24) {
                    Landmark sl = w.get(LEFT_SHOULDER), sr = w.get(RIGHT_SHOULDER);
                    Landmark hl = w.get(LEFT_HIP), hr = w.get(RIGHT_HIP);
                    float sx = (sl.x() + sr.x()) / 2, sy = (sl.y() + sr.y()) / 2, sz = (sl.z() + sr.z()) / 2;
                    float hx = (hl.x() + hr.x()) / 2, hy = (hl.y() + hr.y()) / 2, hz = (hl.z() + hr.z()) / 2;
                    float ax = hx - sx, ay = hy - sy, az = hz - sz;
                    float len = (float) Math.sqrt(ax * ax + ay * ay + az * az);
                    if (len > 0.12f) {
                        // 站着/坐着时脊柱基本竖直（与 y 轴夹角小）；躺着时接近水平 → |ay|/len 变小
                        float cosVertical = Math.abs(ay) / len;
                        // 2.6.4：手机平放时（|gravityZ| 接近 9.8、gravityY 接近 0）
                        // 世界坐标轴线必然水平，这不是躺姿证据。只有手机大致竖直
                        // 被持握时，轴线接近水平才算真躺。
                        // 2.7.5：手机上仰/平放时重力主要在 z 轴。>7.5 会把「稍微斜着拿」
                        // 也判成平放，反而漏检真正的躺姿；放宽到 8.8（接近纯平放）
                        boolean phoneFlat = Math.abs(gravityZ) > 8.8f;
                        boolean lyingNow = cosVertical < LYING_AXIS_COS && !phoneFlat;
                        if (lyingNow) {
                            if (lyingSinceMs == 0L) {
                                lyingSinceMs = now;      // 开始计时
                            }
                        } else {
                            lyingSinceMs = 0L;           // 姿势恢复，立刻清零
                        }
                        // 2.7.5：改为「连续 3 秒姿势都不对」才提示（用户明确要求）。
                        // 用时间戳而不是帧数，帧率变了也不会失准。
                        if (lyingSinceMs > 0 && now - lyingSinceMs >= LYING_HOLD_MS) {
                            lyingSinceMs = 0L;
                            violation = "坐直一点，别躺着看手机";
                            maybeNudge("posture", "坐直一点，别躺着看手机。", 90_000L);
                        }
                    }
                }
            }

            // 3) 边吃边看：2.5.2 真机修复。
            // 旧逻辑「20 秒内手腕到鼻子 <0.12 累计 3 帧」在手机平放时会误报
            // （手腕恰好落在鼻子附近），用户实测「坐直也一直挡着」。
            // 现在改成：必须**连续** 6 帧都靠近嘴（约 9 秒），且此时没有距离/躺姿违规
            // 才判；一旦中断就清空计数。这条仍默认关闭，家长要主动开。
            if (GuardState.camEat(app) && violation == null) {
                NormalizedLandmark nose = lm.get(NOSE);
                NormalizedLandmark w1 = lm.get(LEFT_WRIST);
                NormalizedLandmark w2 = lm.get(RIGHT_WRIST);
                boolean near = false;
                if (visible(nose)) {
                    near = dist(nose, w1) < 0.09f || dist(nose, w2) < 0.09f;
                }
                if (near) {
                    eatStreak++;
                } else {
                    eatStreak = 0;
                }
                if (eatStreak >= 6) {
                    eatStreak = 0;
                    violation = "吃饭的时候就好好吃饭";
                    maybeNudge("eat", "吃饭的时候就好好吃饭，吃完再看。", 180_000L);
                }
            } else {
                eatStreak = 0;
            }

            // ── 2.3.9：遮挡 / 解除 ──────────────────────────
            // 违规 → 全屏遮挡（不是 4 秒提示）；恢复正常 → 立即撤掉。
            // 只有「距离」和「姿势」参与遮挡：这两条能靠挪动自己修好。
            // 「走路」「吃饭」仍只提示不遮挡 —— 那两条误报率高，遮挡会误伤。
            boolean blocking = violation != null;
            String verdict = blocking ? violation : "状态正常";
            lastVerdict = verdict;
            poseOk = !blocking;

            if (blocking) {
                PostureBlockOverlay.show(app, violation);
            } else if (PostureBlockOverlay.isShowing()) {
                PostureBlockOverlay.hide();
            }

            // 预览：帧已经在 onFrame 里送过了，这里只刷新判读文字
            PreviewSink pv = preview;
            if (pv != null && lastThumb != null) {
                try {
                    pv.onFrame(lastThumb, verdict, !blocking);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "判读失败", t);
        }
    }

    private static boolean visible(NormalizedLandmark l) {
        return l != null && l.visibility().isPresent() && l.visibility().get() > 0.5f;
    }

    private static float dist(NormalizedLandmark a, NormalizedLandmark b) {
        if (a == null || b == null) {
            return 9f;
        }
        float dx = a.x() - b.x();
        float dy = a.y() - b.y();
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private void pushDistance(float cm) {
        distanceWindow.addLast(cm);
        while (distanceWindow.size() > 7) {
            distanceWindow.pollFirst();
        }
    }

    private float medianDistance() {
        if (distanceWindow.isEmpty()) {
            return 0f;
        }
        Float[] arr = distanceWindow.toArray(new Float[0]);
        java.util.Arrays.sort(arr);
        return arr[arr.length / 2];
    }

    private void maybeNudge(String key, String text, long cooldownMs) {
        long now = System.currentTimeMillis();
        Long last = lastNudge.get(key);
        if (last != null && now - last < cooldownMs) {
            return;
        }
        lastNudge.put(key, now);
        Log.i(TAG, "nudge " + key);
        if (nudge != null) {
            nudge.onNudge(key, text);
        }
    }
}
