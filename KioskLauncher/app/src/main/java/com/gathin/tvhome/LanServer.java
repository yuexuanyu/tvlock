package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * LanServer —— 家长端的局域网入口（电视自己当服务器，不出网、不注册、没有云）。
 *
 * 手机扫电视首页上的二维码 → http://<电视IP>:8099/?t=<口令> → 规则 / 题库 / 记录。
 * 导入题库只在手机端做：遥控器打字太苦，这是家长实测出来的痛点。
 *
 * 只监听端口、只认 6 位口令、只允许局域网访问；数据全在电视本地。
 *
 * g32 加固：
 *   ① 根路径也要口令。旧版无条件吐出 admin.html，同一个 WiFi 上的孩子能看到
 *      "今天日期数字和的个位"这条 PIN 算法，等于家长口令直接泄露。
 *   ② /api/config 改为白名单 + 范围校验。旧版把任意 key / 任意值写进 gate_cfg，
 *      admin.html 的减号能把 questions_per_round 按到 0（被 clamp 成 1，
 *      于是"答对一道就放行"），也能把 learned_order 按到 0（题库全被过滤 → 白屏）；
 *      把数字写成字符串还会让 GateState.getInt 抛异常打断整条心跳。
 */
public class LanServer {

    public static final int PORT = 8099;
    private ServerSocket listener;
    private volatile boolean running;
    private final Context app;

    /** 管理端允许写的键，其余一律忽略，防止把内部状态键写脏。 */
    private static final Set<String> ALLOWED_KEYS = new HashSet<>(Arrays.asList(
            "watch_minutes", "questions_per_round", "pass_percent", "extra_cap",
            "rest_every_minutes", "rest_minutes", "learned_order",
            "grade", "term", "subjects", "pin", "pin_mode", "pin_with_hour", "wake_to_home",
            // 3.9.16：滚动窗口观看时长限制（与手机端同语义，电视端按最近 X 小时滑动窗口硬锁）
            "window_limit_on", "window_hours", "window_minutes",
            // 3.9.18：时段控制 + 节假日识别（schedule_slots 是 336 格的 '0'/'1' 串）
            "schedule_on", "schedule_mode", "schedule_slots",
            "schedule_wday_start", "schedule_wday_end",
            "schedule_wend_start", "schedule_wend_end",
            "schedule_holiday_on", "schedule_holiday_days", "schedule_workdays",
            // g33：在线题库源地址。手机端填一次，电视自己定时出站拉取（不依赖公网 IP / ADB）。
            // 空字符串表示关闭联网，只用内置题库——交付默认就是关闭。
            "quiz_url"));

    public LanServer(Context app) {
        this.app = app.getApplicationContext();
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        Thread t = new Thread(this::loop, "gate-lan");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        running = false;
        try {
            if (listener != null) {
                listener.close();
            }
        } catch (Exception ignored) {
        }
    }

    private void loop() {
        try {
            listener = new ServerSocket(PORT);
            while (running) {
                final Socket s = listener.accept();
                Thread w = new Thread(() -> serve(s));
                w.setDaemon(true);
                w.start();
            }
        } catch (Exception closed) {
            if (running) {
                android.util.Log.w("GateDiag", "LanServer stopped", closed);
            }
            running = false;
        }
    }

    private void serve(Socket s) {
        try {
            s.setSoTimeout(8000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), Charset.forName("UTF-8")));
            String line = in.readLine();
            if (line == null) {
                s.close();
                return;
            }
            String[] parts = line.split(" ");
            String method = parts[0];
            String path = parts.length > 1 ? parts[1] : "/";
            int len = 0;
            String l;
            while ((l = in.readLine()) != null && !l.isEmpty()) {
                if (l.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                    // g38：旧版 substring(17) 是 off-by-one —— "content-length:" 只有 15
                    // 个字符，标准头 "Content-Length: 103" 的数字从第 16 位起，用 17 会
                    // 把 "103" 读成 "03"=3。POST /api/config 与 /api/questions 的 body
                    // 因此被截断成 "{\"w"，保存规则、导入题库必然报「格式不对」。
                    // 改成按冒号定位，并加 1MB 上限（顺带挡住超大 Content-Length 打 OOM）。
                    try {
                        int parsed = Integer.parseInt(l.substring(l.indexOf(':') + 1).trim());
                        len = (parsed > 0 && parsed <= 1_048_576) ? parsed : 0;
                    } catch (NumberFormatException bad) {
                        len = 0;
                    }
                }
            }
            String body = "";
            if (len > 0) {
                char[] buf = new char[len];
                int read = 0;
                while (read < len) {
                    int n = in.read(buf, read, len - read);
                    if (n <= 0) {
                        break;
                    }
                    read += n;
                }
                body = new String(buf, 0, read);
            }
            String token = queryToken(path);
            respond(s, route(method, path, body, token));
        } catch (Exception broken) {
            // 单次请求出错不影响服务
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String queryToken(String path) {
        int q = path.indexOf("?t=");
        if (q < 0) {
            q = path.indexOf("&t=");
        }
        if (q < 0) {
            return "";
        }
        String v = path.substring(q + 3);
        int amp = v.indexOf('&');
        return amp > 0 ? v.substring(0, amp) : v;
    }

    private String[] route(String method, String path, String body, String token) {
        String clean = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        boolean tokenOk = GateState.get(app).adminToken().equals(token);
        if ("/".equals(clean) || "/admin".equals(clean) || "/index.html".equals(clean)) {
            if (!tokenOk) {
                // 不含 PIN 算法，也不含任何管理数据。
                // 带上机型（<meta name="tv-model">）给手机端局域网扫描解析，机型名不敏感。
                String model = esc(android.os.Build.MODEL);
                return html("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                        + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                        + "<meta name=\"tv-model\" content=\"" + model + "\">"
                        + "<title>知守电视端</title></head><body style=\"background:#0f1420;color:#eef2f8;"
                        + "font:16px/1.7 -apple-system,'PingFang SC',sans-serif;padding:32px\">"
                        + "<h2>请用电视上的完整地址打开</h2>"
                        + "<p>在电视「家长设置」里通过口令后可以看到「手机管理地址」，"
                        + "或用电视上的二维码；地址末尾带 <code>?t=</code> 口令，缺了它不能进管理页。</p>"
                        + "</body></html>");
            }
            return html(asset("admin.html"));
        }
        if (!tokenOk) {
            return json(401, "{\"error\":\"口令不对\"}");
        }
        try {
            if ("/api/state".equals(clean)) {
                return json(200, state().toString());
            }
            if ("/api/config".equals(clean) && "POST".equals(method)) {
                return json(200, applyConfig(body).toString());
            }
            if ("/api/questions".equals(clean) && "GET".equals(method)) {
                return json(200, Questions.exportJson(app).toString());
            }
            if ("/api/questions".equals(clean) && "POST".equals(method)) {
                JSONArray items = new JSONArray(body);
                int added = Questions.importJson(app, items);
                JSONObject out = new JSONObject();
                out.put("added", added);
                out.put("total", Questions.all(app).size());
                return json(200, out.toString());
            }
        } catch (Exception bad) {
            JSONObject err = new JSONObject();
            try {
                err.put("error", "格式不对：" + bad.getMessage());
            } catch (Exception ignored) {
            }
            return json(400, err.toString());
        }
        return json(404, "{\"error\":\"没有这个接口\"}");
    }

    /** 白名单 + 范围校验后的配置写入；非法值直接忽略，不写脏、不让 clamp 悄悄改规则。 */
    private JSONObject applyConfig(String body) throws Exception {
        JSONObject patch = new JSONObject(body);
        SharedPreferences.Editor e = app.getSharedPreferences("gate_cfg", Context.MODE_PRIVATE).edit();
        JSONArray keys = patch.names() == null ? new JSONArray() : patch.names();
        int applied = 0;
        for (int i = 0; i < keys.length(); i++) {
            String k = keys.getString(i);
            if (!ALLOWED_KEYS.contains(k)) continue;
            Object v = patch.get(k);
            int[] range = intRange(k);
            if (range != null) {
                int n = asInt(v);
                if (n < range[0] || n > range[1]) {
                    android.util.Log.w("GateDiag", "api/config 忽略越界值 " + k + "=" + v);
                    continue;
                }
                e.putInt(k, n);
            } else if (v instanceof Boolean) {
                e.putBoolean(k, (Boolean) v);
            } else {
                e.putString(k, String.valueOf(v));
            }
            applied++;
        }
        e.commit();
        // 立刻重读，state() 返回的就是刚保存的值，不用等下一个 5 秒心跳。
        GateState.get(app).refresh();
        Questions.reload();
        JSONObject out = state();
        out.put("applied", applied);
        return out;
    }

    /** 数值键的合法区间，与 GateState / 电视端 stepper 保持一致。 */
    private static int[] intRange(String key) {
        switch (key) {
            case "watch_minutes": return new int[]{1, 600};
            case "questions_per_round": return new int[]{GateState.MIN_QUESTIONS_PER_ROUND,
                    GateState.MAX_QUESTIONS_PER_ROUND};
            case "pass_percent": return new int[]{1, 100};
            case "extra_cap": return new int[]{0, 10};
            case "rest_every_minutes": return new int[]{0, 600};
            case "rest_minutes": return new int[]{0, 240};
            case "learned_order": return new int[]{GateState.MIN_LEARNED_ORDER,
                    GateState.MAX_LEARNED_ORDER};
            case "window_hours": return new int[]{1, 24};
            case "window_minutes": return new int[]{1, 1440};
            case "schedule_mode": return new int[]{0, 1};
            case "schedule_wday_start":
            case "schedule_wday_end":
            case "schedule_wend_start":
            case "schedule_wend_end": return new int[]{0, 23};
            default: return null;
        }
    }

    private static int asInt(Object v) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try {
                return Integer.parseInt(((String) v).trim());
            } catch (NumberFormatException bad) {
                return Integer.MIN_VALUE;
            }
        }
        return Integer.MIN_VALUE;
    }

    private JSONObject state() throws Exception {
        GateState g = GateState.get(app);
        g.refresh();
        JSONObject o = new JSONObject();
        o.put("watch_minutes", g.watchMinutesValue());
        o.put("questions_per_round", g.questionsPerRound());
        o.put("rest_every_minutes", g.restEveryMinutes());
        o.put("rest_minutes", g.restMinutes());
        o.put("grade", g.grade());
        o.put("term", g.term());
        o.put("learned_order", g.learnedOrder());
        o.put("subjects", g.subjects());
        o.put("pin_mode", g.pinModeName());
        o.put("today_minutes", g.todayMinutes());
        // 3.9.16：滚动窗口状态，手机管理页据此显示「最近 N 小时已看 M 分钟」与是否锁着。
        o.put("window_limit_on", g.windowLimitOn());
        o.put("window_hours", g.windowHours());
        o.put("window_minutes", g.windowMinutes());
        o.put("window_used_minutes", g.windowUsedMs() / 60_000L);
        o.put("window_exceeded", g.windowExceeded());
        o.put("window_release_until_ms", g.windowReleaseUntil());
        // 3.9.18：时段控制状态，手机管理页据此显示「现在不在允许时段／下一段 HH:mm」。
        o.put("schedule_on", g.scheduleOn());
        o.put("schedule_mode", g.scheduleMode());
        o.put("schedule_allowed_now", g.allowedNow());
        o.put("schedule_locked_now", g.scheduleLockedNow());
        o.put("schedule_next_allowed_ms", g.nextAllowedAt());
        o.put("schedule_day_index", g.scheduleDayIndex());
        o.put("schedule_holiday_on", g.holidayAsWeekend());
        o.put("schedule_holiday_days", g.holidayDayCount());
        o.put("schedule_makeup_days", g.makeupWorkdayCount());
        o.put("accumulated_ms", g.accumulatedMs());
        // 2.1.4：手机管理页要显示「电视当前时间（24 小时制）」但不能显示口令规则。
        // 直接给可信时间的 epoch 毫秒（与 GateState.datePinMatches 同源），
        // 前端按本地经过时间自己往前走，避免每分每秒都轮询 /api/state。
        // 刻意不返回算好的口令值 —— 印在手机上等于把答案递给孩子。
        o.put("clock_ms", TrustedClock.now());
        // 同时下发电视侧已格式化好的 24 小时制 HH:mm。
        // 手机浏览器可能在别的时区，不能用 new Date(clock_ms).getHours() 自行格式化——
        // 那会跟电视屏上显示的时间不一致，家长照着算就输错。
        o.put("clock_hhmm", TrustedClock.hhmm24());
        // 2.1.3：手机管理端也能看到「我不会 / 没学过」，与电视看板、周报同一本账
        int[] sk = StatsStore.skipToday(app);
        o.put("skip_unknown_today", sk[0]);
        o.put("skip_not_learned_today", sk[1]);
        int[] sk30 = StatsStore.skipRange(app, 30);
        o.put("skip_unknown_30d", sk30[0]);
        o.put("skip_not_learned_30d", sk30[1]);
        o.put("bank", Questions.all(app).size());
        o.put("weak", g.weakPoints());
        o.put("ip", localIp());
        o.put("port", PORT);
        o.put("url", "http://" + localIp() + ":" + PORT + "/?t=" + g.adminToken());
        return o;
    }

    static String localIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifs = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                java.net.NetworkInterface n = ifs.nextElement();
                if (!n.isUp() || n.isLoopback()) {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = n.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    // 3.9.x：旧实现只认 "192.168." 前缀，10.x / 172.16-31 等私有网段
                    // 一律回退 127.0.0.1，导致这些网段下局域网管理失效。
                    // 用 isSiteLocalAddress() 覆盖全部 RFC1918 私有网段。
                    if (a.isSiteLocalAddress() && a instanceof java.net.Inet4Address) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }

    private String asset(String name) {
        try {
            InputStream in = app.getAssets().open(name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            return new String(out.toByteArray(), Charset.forName("UTF-8"));
        } catch (Exception missing) {
            return "<h3>缺少 admin.html</h3>";
        }
    }

    private static String[] html(String body) {
        return new String[]{"200 OK", "text/html; charset=utf-8", body};
    }

    private static String[] json(int code, String body) {
        String status = code == 200 ? "200 OK" : (code == 401 ? "401 Unauthorized"
                : (code == 404 ? "404 Not Found" : "400 Bad Request"));
        return new String[]{status, "application/json; charset=utf-8", body};
    }

    private void respond(Socket s, String[] r) throws Exception {
        byte[] body = r[2].getBytes(Charset.forName("UTF-8"));
        String head = "HTTP/1.1 " + r[0] + "\r\nContent-Type: " + r[1]
                + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(head.getBytes(Charset.forName("UTF-8")));
        out.write(body);
        out.flush();
    }

    /**
     * 今日日期 yyyy-MM-dd。3.9.x 起改用可信时钟：旧实现用墙钟 {@code new Date()}，
     * 孩子改系统日期就能污染「今日观看/今日统计」的跨天判断；现在与 TrustedClock 同源。
     */
    static String today() {
        return TrustedClock.day();
    }

    /** HTML 转义，防止机型名里出现引号/尖括号破坏 meta 标签。 */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }
}
