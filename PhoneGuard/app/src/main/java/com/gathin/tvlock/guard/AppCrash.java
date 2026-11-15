package com.gathin.tvlock.guard;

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
 * 手机端崩溃取证与上报（2.3.3）。
 *
 * <p>为什么要有：用户真机反馈「一打开摄像头就崩溃」，但手机不在我们手上，
 * 现场没有 USB、没有 adb。没有栈就只能猜——上一次「恢复功能等于死代码」
 * 就是这么猜错的。所以现在把栈抓到本地，下一次进程起来时随状态上报一起送到服务端。
 *
 * <p>三个动作：
 * <ol>
 *   <li>{@link #install}：全局未捕获异常处理器，崩溃栈写 logcat（tag=GuardCrash）+ 文件；</li>
 *   <li>文件落盘后再崩：下次 {@link GuardService#onCreate} 起来时读出来；</li>
 *   <li>{@link #drain}：上报成功后清掉，避免同一条反复上传。</li>
 * </ol>
 *
 * <p>边界：只存**最近 5 条**，每条截断到 8KB（防止一次崩溃把 prefs 撑爆）；
 * 不含任何用户内容（只有调用栈、线程名、版本号、时间）。
 * 这里处在崩溃路径上，所有代码必须 try/catch，绝不能二次抛异常。
 */
public final class AppCrash {

    public static final String TAG = "GuardCrash";
    private static final String FILE = "crashes.txt";
    private static final int MAX_ENTRIES = 5;
    private static final int MAX_CHARS = 8000;
    private static boolean installed = false;

    private AppCrash() {
    }

    /** 幂等安装。GuardService.onCreate 里调用一次即可。 */
    public static synchronized void install(Context ctx) {
        if (installed) {
            return;
        }
        installed = true;
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                record(app, thread, error);
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                prev.uncaughtException(thread, error);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    /** 主动记一条（在 catch 里用）：异常被我们吞掉了，但也要留下证据。 */
    public static void recordHandled(Context ctx, String where, Throwable t) {
        try {
            Log.w(TAG, "handled: " + where, t);
            append(ctx, "已捕获 · " + where, Thread.currentThread().getName(), t);
        } catch (Throwable ignored) {
        }
    }

    private static void record(Context ctx, Thread thread, Throwable t) {
        String where = "未捕获异常";
        Log.e(TAG, where, t);
        append(ctx, where, thread == null ? "?" : thread.getName(), t);
        try {
            ctx.getSharedPreferences("crash_flag", Context.MODE_PRIVATE)
                    .edit().putBoolean("pending", true).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 是否有尚未给家长看过的崩溃；取一次就清标记。 */
    public static boolean consumePendingCrash(Context ctx) {
        try {
            android.content.SharedPreferences sp =
                    ctx.getSharedPreferences("crash_flag", Context.MODE_PRIVATE);
            boolean p = sp.getBoolean("pending", false);
            if (p) {
                sp.edit().putBoolean("pending", false).apply();
            }
            return p;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void append(Context ctx, String where, String thread, Throwable t) {
        if (t == null) {
            return;
        }
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String stack = sw.toString();
        if (stack.length() > MAX_CHARS) {
            stack = stack.substring(0, MAX_CHARS) + "\n…(截断)";
        }
        String stamp = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        String entry = "[" + stamp + "] " + where + " · 线程 " + thread
                + " · v" + BuildInfo.versionName(ctx) + "\n" + stack + "\n";
        try {
            File f = new File(ctx.getFilesDir(), FILE);
            StringBuilder sb = new StringBuilder();
            if (f.exists()) {
                try (java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.FileReader(f))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
            }
            sb.append(entry);
            // 只留最近 MAX_ENTRIES 条：按 "[" 开头的行切分
            String all = sb.toString();
            String[] parts = all.split("(?m)^(?=\\[)");
            int from = Math.max(0, parts.length - MAX_ENTRIES);
            StringBuilder keep = new StringBuilder();
            for (int i = from; i < parts.length; i++) {
                keep.append(parts[i]);
            }
            try (FileWriter w = new FileWriter(f, false)) {
                w.write(keep.toString());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读出全部待上报的崩溃记录；没有则返回空串。 */
    public static String pending(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), FILE);
            if (!f.exists() || f.length() == 0) {
                return "";
            }
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0) {
                    bo.write(b, 0, n);
                }
            }
            String s = bo.toString("UTF-8");
            return s.length() > 40000 ? s.substring(0, 40000) : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 上报成功后清空。 */
    public static void drain(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), FILE);
            if (f.exists() && !f.delete()) {
                Log.w(TAG, "崩溃记录删不掉");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 取版本号，读不到给 "?"，绝不抛。 */
    static final class BuildInfo {
        static String versionName(Context ctx) {
            try {
                return ctx.getPackageManager()
                        .getPackageInfo(ctx.getPackageName(), 0).versionName;
            } catch (Throwable t) {
                return "?";
            }
        }
    }
}
