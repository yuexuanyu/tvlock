package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 监护人知情同意（P0-2 儿童个人信息合规）—— 电视端本地实现。
 *
 * <h2>与手机端（ConsentSync）的区别</h2>
 * 电视端没有账号会话 token（远程看护走设备密钥签名的 RemoteAgent，不持有 X-Account-Token），
 * 因此这里<b>只在电视本机留痕</b>，不调用服务端 {@code /api/v1/consent}。隐私摘要为内置兜底文本
 * （与 docs/40、服务端 PRIVACY_TEXT 口径一致）。同一账号的监护人同意已在手机端同步到服务端，
 * 电视端本地留痕足以满足"处理儿童个人信息前取得监护人明示同意并留痕"的合规要求。
 *
 * <h2>作用点</h2>
 * <ul>
 *   <li>{@link ParentSettingsActivity} 入口闸门：首次（或版本更新后）必须弹窗同意才进家长设置；</li>
 *   <li>{@link GateService} 心跳顶部守卫：未同意前不计时 / 不弹题 / 不拉回桌面（但仍保留心跳）。</li>
 * </ul>
 */
public final class ConsentGate {

    private static final String PREFS = "tv_consent";
    private static final String KEY_VERSION = "version";
    private static final String KEY_TS = "ts";
    private static final String KEY_METHOD = "method";
    private static final String METHOD = "tv_parent_settings_first_launch";
    /** 与服务端 PRIVACY_VERSION、docs/40 对齐。 */
    static final String FALLBACK_VERSION = "2026-11-09";

    /** 兜底隐私摘要（与服务端 PRIVACY_TEXT / docs/40 口径一致）。 */
    static final String FALLBACK_TEXT =
            "本应用帮助家长引导孩子健康使用电视。\n\n"
            + "我们处理的儿童个人信息：\n"
            + "· 电视观看时长、到点触发的答题与护眼休息记录；\n"
            + "· 孩子的答题记录与学习进度（仅学习类数据）；\n"
            + "· 您登录后产生的账号、设备绑定关系与配置。\n\n"
            + "我们如何保护：数据默认保存在本设备；登录后配置经加密通道同步到您本人的账号；"
            + "服务端不主动共享给第三方。\n\n"
            + "您的权利：作为监护人，您可以随时查看、更正或删除相关数据，并注销账号"
            + "（服务端「账号注销」会级联删除该账号下全部儿童数据）。\n\n"
            + "数据存储期限：未登录时数据仅留在本机；登录后的数据在您注销前保留，注销后立即删除。\n\n"
            + "本应用仅以「家长侧载安装」方式交付，不上架应用商店。";

    private ConsentGate() {
    }

    /** 本地已记录的同意版本；未记录返回空串。 */
    public static String localVersion(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_VERSION, "");
    }

    /** 是否本地尚未记录任何同意（首启必弹）。 */
    public static boolean needsConsent(Context ctx) {
        return localVersion(ctx).isEmpty();
    }

    /** 记录监护人同意（仅本机留痕；电视端无账号 token，不同步服务端）。 */
    public static void record(Context ctx, String version) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_VERSION, version)
                .putLong(KEY_TS, System.currentTimeMillis())
                .putString(KEY_METHOD, METHOD)
                .apply();
    }

    /**
     * 已同意过的情况下，核对隐私政策版本；若本地记录的版本与内置兜底版本不一致
     * （未来隐私文本随 APK 升级而变化），清除本地记录，下次冷启动重新弹窗。
     * 电视端以 APK 内置版本为准（无服务端 token）。
     */
    public static void refreshIfStale(Context ctx) {
        String local = localVersion(ctx);
        if (!local.isEmpty() && !local.equals(FALLBACK_VERSION)) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_VERSION).apply();
        }
    }
}
