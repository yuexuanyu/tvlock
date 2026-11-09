package com.gathin.tvlock.guard;

import android.content.Context;
import android.os.SystemClock;

import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 2.2.8：可信时间（与电视端 {@code com.gathin.tvhome.TrustedClock} 同一套实现）。
 *
 * <h3>为什么手机端也必须要有</h3>
 * 手机端的口令是「24 小时制 小时+分钟 之和的个位」，家长屏上看到的也是这个时间。
 * 若读系统墙钟，孩子只要进「设置 → 日期与时间」把手机时间调成和电视/屏上一致，
 * 或者干脆把时间固定在某个能凑出已知口令的时刻，口令门禁就形同虚设 ——
 * 而家长那边一切正常，根本发现不了。
 *
 * <p>这里做三件事：
 * <ol>
 *   <li>联网时静默取一次网络时间（HTTP 响应的 {@code Date} 头，不依赖任何第三方 SDK）；</li>
 *   <li>用「可信墙钟 + elapsedRealtime 增量」推算当前时间 —— 系统时间被改也不受影响；</li>
 *   <li>对外暴露 {@link #skewMs()} / {@link #skewed()}，调用方可以知道「系统时间偏了多少」。</li>
 * </ol>
 *
 * <p><b>边界（如实说明）</b>：没网、或刚开机还没校过时 {@code trusted=false}，退回系统时间。
 * 这时不是「防住了」，而是「没法判断」——所以界面必须如实显示「时间未校验」，不能假装安全。
 */
public final class TrustedClock {

    private TrustedClock() {
    }

    private static volatile boolean trusted;
    private static volatile long baseWallMs;
    private static volatile long baseElapsedMs;
    private static volatile long lastSyncMs;

    /** 超过这个偏差就认为系统时间被人动过。 */
    public static final long SKEW_TOLERANCE_MS = 5 * 60_000L;

    /** 校时源：谁先返回用谁。都是纯 HEAD，不带参数。 */
    private static final String[] SOURCES = {
            "https://www.baidu.com",
            "https://www.qq.com",
            "http://connect.rom.miui.com/generate_204",
    };

    /** 后台线程校时；30 分钟内不重复。 */
    public static void syncAsync(final Context ctx) {
        long now = System.currentTimeMillis();
        if (now - lastSyncMs < 30 * 60_000L) {
            return;
        }
        lastSyncMs = now;
        Thread t = new Thread(TrustedClock::syncOnce, "trusted-clock");
        t.setDaemon(true);
        t.start();
    }

    private static void syncOnce() {
        for (String src : SOURCES) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(src).openConnection();
                c.setRequestMethod("HEAD");
                c.setConnectTimeout(4000);
                c.setReadTimeout(4000);
                c.setInstanceFollowRedirects(false);
                c.connect();
                long server = c.getHeaderFieldDate("Date", 0L);
                if (server > 1_600_000_000_000L) {   // 2020 年以后才算有效
                    baseWallMs = server;
                    baseElapsedMs = SystemClock.elapsedRealtime();
                    trusted = true;
                    android.util.Log.i("GateDiag", "CLOCK synced from " + src
                            + " skew=" + skewMs() + "ms");
                    return;
                }
            } catch (Exception ignored) {
                // 换下一个源
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        android.util.Log.w("GateDiag", "CLOCK sync failed, fallback to system time");
    }

    /** 当前时间（可信优先）。 */
    public static long now() {
        if (!trusted) {
            return System.currentTimeMillis();
        }
        return baseWallMs + (SystemClock.elapsedRealtime() - baseElapsedMs);
    }

    /** 系统时间 − 可信时间。正数 = 系统快了，负数 = 系统慢了；没校过时为 0。 */
    public static long skewMs() {
        return trusted ? System.currentTimeMillis() - now() : 0L;
    }

    /** 系统时间是否明显被人动过。 */
    public static boolean skewed() {
        return trusted && Math.abs(skewMs()) > SKEW_TOLERANCE_MS;
    }

    public static boolean trusted() {
        return trusted;
    }

    /** 可信时间的小时（0–23）。 */
    public static int hourOfDay() {
        return hourMinute()[0];
    }

    /**
     * 一次取出可信时间的「24 小时制小时 + 分钟」。
     *
     * <p>为什么必须一次取：口令 = (小时 + 分钟) % 10，若分别调 hourOfDay() 和
     * minuteOfHour()，两次 now() 之间刚好跨过整分钟时，会拿到「上一小时的 59 分」或
     * 「新分钟的旧小时」这种不存在的组合，家长照屏算出来的数就对不上。
     */
    public static int[] hourMinute() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(now());
        return new int[]{c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE)};
    }

    /** 可信时间的 24 小时制 HH:mm（05:07 会补零），专供口令屏显示。 */
    public static String hhmm24() {
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(now()));
    }

    /** 可信时间的月份（1–12）。 */
    public static int month() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(now());
        return c.get(java.util.Calendar.MONTH) + 1;
    }

    /** 可信时间的日期 yyyy-MM-dd。 */
    public static String day() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(now()));
    }

    /** 可信时间的日期 yyyyMMdd（手机端「今日统计」换日用）。 */
    public static String dayCompact() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(now()));
    }
}
