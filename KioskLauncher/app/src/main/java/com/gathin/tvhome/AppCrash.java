package com.gathin.tvhome;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * AppCrash —— 崩溃取证。g33 新增。
 *
 * 为什么要有这个：交付后家长只会说「打不开」「闪了一下就没了」，
 * 而现场没有 USB、ADB 每次重启自动关、电视挂墙上不方便接键盘。
 * 没有证据就只能靠猜 —— g32 已经在「家长设置打不开」上吃过这个亏。
 *
 * 做法：
 *  1. 装全局未捕获异常处理器，崩溃栈同时写 logcat（tag=GateCrash）和外部文件；
 *  2. 把最近一次崩溃留在内存和文件里，家长设置页的「诊断」区直接显示第一行；
 *  3. 采集时不需要 root、不需要 adb 文件权限：`adb logcat -d -s GateCrash` 就能拿到全文。
 *
 * 注意：这里绝不能抛异常（本身在崩溃路径上），全部包 try/catch。
 */
public final class AppCrash {

    public static final String TAG = "GateCrash";
    private static final String FILE = "last_crash.txt";

    /** 最近一次崩溃摘要，给诊断页用。进程内共享。 */
    private static volatile String lastSummary = "";
    private static volatile long lastAtMs = 0L;
    private static boolean installed = false;

    private AppCrash() {
    }

    /** 幂等安装。任何 Activity / Service 的 onCreate 都可以调。 */
    public static synchronized void install(Context ctx) {
        if (installed) {
            return;
        }
        installed = true;
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            record(app, "未捕获异常", error);
            if (previous != null) {
                previous.uncaughtException(thread, error);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    /** 手工上报一处异常（Activity 里 try/catch 到的，不希望进程退出）。 */
    public static void record(Context ctx, String where, Throwable error) {
        if (error == null) {
            return;
        }
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        String stack = sw.toString();
        String stamp = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        String summary = stamp + " " + where + "：" + error.getClass().getSimpleName()
                + (error.getMessage() == null ? "" : ("(" + error.getMessage() + ")"));
        lastSummary = summary;
        lastAtMs = System.currentTimeMillis();
        try {
            Log.e(TAG, "==== " + summary + " ====");
            Log.e(TAG, stack);
        } catch (RuntimeException ignored) {
            // logcat 写不进去也不能再抛
        }
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) {
                dir = ctx.getFilesDir();
            }
            if (dir != null) {
                File f = new File(dir, FILE);
                // 只留最近一次，避免孩子反复触发把存储写满
                try (FileWriter w = new FileWriter(f, false)) {
                    w.write(summary);
                    w.write("\n\n");
                    w.write(stack);
                }
            }
        } catch (Exception ignored) {
            // 外部存储不可用（未挂载 / 权限）时只留 logcat
        }
    }

    /** 诊断页显示用：最近一次崩溃，没有就返回空串。 */
    public static String lastSummary() {
        return lastSummary;
    }

    public static long lastAtMs() {
        return lastAtMs;
    }

    /** 从文件回读（进程重启后 logcat 可能已滚掉，文件还在）。 */
    public static String readFile(Context ctx) {
        try {
            File dir = ctx.getExternalFilesDir(null);
            File f = new File(dir == null ? ctx.getFilesDir() : dir, FILE);
            if (!f.exists()) {
                return "";
            }
            byte[] buf = new byte[(int) Math.min(f.length(), 4096)];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int n = in.read(buf);
                return n <= 0 ? "" : new String(buf, 0, n, "UTF-8");
            }
        } catch (Exception e) {
            return "";
        }
    }
}
