package com.gathin.tvlock.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * 家长模式。
 *
 * <h3>门禁</h3>
 * 首次进来要先过监护人同意闸门，再输家长口令（与电视端同一套时间动态口令）；
 * 没这道门，孩子自己就能把锁关掉。
 *
 * <h3>能改什么</h3>
 * 亮屏多久弹题、答对几道、多久强制休息、休息几分钟、免打扰、开关、重置今日。
 */
public class MainActivity extends Activity {

    private TextView statusView;
    // 2.2.11 首屏状态卡（一眼看到「管没管住 + 今天用了多久」）
    private TextView heroBig;
    private TextView heroSub;
    private TextView statusPill;
    private View heroFill;
    private TextView permView;
    /** 2.3.2 自检区容器（点在 refresh() 里重建）。 */
    private LinearLayout selfCheckBox;
    /** 2.3.3 底部四栏与主滚动容器。 */
    private TabBar tabBar;
    /** 2.9.31：当前 setContentView 是否为门禁占位页（用于自愈，不依赖 tabBar）。 */
    private boolean gatePlaceholderShown;
    /** 是否已通过家长口令进入正常界面。 */
    private boolean entered;
    /** 等相机权限回调后自动开启摄像头提醒。 */
    private boolean pendingEnableCam;
    /** 我的栏：关于信息。 */
    private TextView appAbout;
    private ScrollView mainScroll;
    private EditText minutesEdit;
    private EditText questionsEdit;
    private EditText restEveryEdit;
    private EditText restMinutesEdit;
    private Button toggleBtn;
    private Button pauseBtn;
    private Switch gameSwitch;
    // 2.9.52：摄像头相关控件已迁到 CameraGuardActivity（独立菜单页）
    private static final int REQ_CAMERA = 42;
    private EditText gameMinEdit;
    private EditText gameQEdit;
    private Button[] gradeBtns;
    private Button[] subjectBtns;
    private static final String[] SUBJECTS = {"数学", "语文", "英语"};
    private TextView accountInfo;
    private LinearLayout loginBox;
    /** 2.9.69：闯关入口按钮只创建一次，避免 refresh() 时无限累加。 */
    private Button kidsEntryBtn;
    private LinearLayout deviceBox;
    private TextView deviceSummary;
    /** 2.9.57：远程数据（会员功能）开通入口。 */
    private Button remoteDataBtn;
    private TextView pinModeInfo;
    private static final String[] GRADES =
            {"一年级", "二年级", "三年级", "四年级", "五年级", "六年级"};
    private TextView gameInfo;
    private TextView quizInfo;
    /** 上次通过 PIN 的时间：5 分钟内再进不用重复输（家长连续改设置时不烦）。 */
    private static long lastAuthAt = 0;
    /** 同意流程只走一次的保险：勾选框与「同意并继续」按钮都能触发，防 onAgree 跑两遍。 */
    private boolean consentFired;
    /** 3.9.21 视觉统一：正文次色复用孩子端 KidsUi.MUTED(#5B6B8C, 5.35:1 on 白)，
     *  比 Ui.SUB(#667795, 4.05:1 on 浅蓝底)更可读；只在本类内部用，不改 Ui.java、答题页零影响。 */
    private static final int P_SUB = KidsUi.MUTED;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeKit.applyActivityBackground(this);
        // 2.2.12：手机端只认时间动态口令，清掉老版本可能留下的固定口令
        GuardState.clearLegacyPin(this);
        // 2.9.68：真机自测入口。MIUI 的 Greezer 会拦截发给本应用的广播
        //（日志：Greezer Denial ... need cached broadcast），所以改走
        // Activity 启动参数 —— am start 不会被拦。
        //   adb shell am start -n com.ts.guard/.MainActivity --es debug rest
        handleDebugIntent(getIntent());
        // 2.4.8：上次崩溃过就立刻把栈弹给家长看（不用摸进「我的」找），
        // 同时方便拍照发售后。标记取一次即清，不会反复弹。
        showCrashIfAny();

        // 先铺占位页，再走门禁。
        // 为什么：口令卡是独立悬浮窗，可能被系统回收、被 onUserLeaveHint 收起、或用户按返回键
        // 取消；以前 MainActivity 在 buildUi() 之前没有任何内容视图，卡一消失就是**纯白屏**
        // （真机 2.2.13 家长原话「取消直接白屏了」）。占位页不含任何配置信息，孩子看到也无害。
        showGatePlaceholder();
        // P0-2 合规闸门：监护人知情同意（首次 / 隐私政策更新后必弹），通过后才进口令门禁。
        ensureConsent(this::enterGate);
    }

    /** 口令门禁前的入口：豁免期直通 → 冷却期 → 口令 → 自愈启动服务。 */
    private void enterGate() {
        // 4.1.5：豁免期内（家长验证通过后自选的授权时段）直接进家长模式，
        // 跳过冷却期和 PIN —— 用户原话「选了之后在时间范围内不管干嘛都不弹家长验证」。
        // 用轻量放行（不 markEntered、不设冷却），避免自己给自己制造 60 秒冷却。
        if (enterIfExempt()) {
            return;
        }
        // 冷却期内直接拒绝 —— 家长刚走、孩子立刻重开也进不来
        long cd = GuardState.enterCooldownLeft(this);
        if (cd > 0) {
            showCooldown((int) ((cd + 999) / 1000));
            return;
        }
        askPin();
    }

    /**
     * 4.1.5：豁免期内轻量放行家长模式（不重复弹 PIN、不写冷却时间戳）。
     *
     * @return true 表示已放行，调用方应直接返回。
     */
    private boolean enterIfExempt() {
        if (GuardState.pausedUntil(this) <= GuardState.now()) {
            return false;
        }
        entered = true;
        lastAuthAt = System.currentTimeMillis();
        buildUi();
        if (GuardState.enabled(this)) {
            try { startServiceCompat(); } catch (Throwable ignored) { }
        }
        return true;
    }

    // ────────────────────────── 监护人知情同意（P0-2） ──────────────────────────

    /**
     * 监护人知情同意闸门。本地从未记录同意 → 必须弹窗；已记录 → 放行并后台核对版本。
     * 不同意则直接退出应用（未获监护人同意不得处理儿童个人信息）。
     */
    private void ensureConsent(Runnable next) {
        if (ConsentSync.needsConsent(this)) {
            showConsentDialog(next);
            return;
        }
        // 已同意：本次直接放行，后台核对隐私政策版本，过期则下次冷启动重弹
        new Thread(() -> ConsentSync.refreshIfStale(this), "consent-refresh").start();
        next.run();
    }

    /** 首启同意弹窗：拉取隐私政策摘要，监护人勾选「已阅读并理解」后明确同意。 */
    private void showConsentDialog(Runnable onAgree) {
        consentFired = false;
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(18), dp(20), dp(18));
        box.setBackground(Ui.roundStroke(Ui.CARD, Ui.SOFT_LINE, 1, 20, this));
        sv.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("家长知情同意");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Ui.INK);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("本应用会处理您孩子的设备使用情况、使用时长、游戏识别与答题记录等"
                + "儿童个人信息。请作为监护人阅读以下说明并明确同意。");
        sub.setTextSize(14);
        sub.setTextColor(P_SUB);
        sub.setLineSpacing(dp(4), 1f);
        sub.setPadding(0, dp(10), 0, dp(8));
        box.addView(sub);

        TextView body = new TextView(this);
        body.setText("正在加载隐私政策…");
        body.setTextSize(14);
        body.setTextColor(Ui.INK);
        body.setLineSpacing(dp(4), 1f);
        box.addView(body);

        final CheckBox cb = new CheckBox(this);
        cb.setText("我已作为监护人，阅读并理解上述儿童个人信息处理规则");
        cb.setTextSize(14);
        cb.setTextColor(Ui.INK);
        cb.setPadding(0, dp(14), 0, dp(4));
        cb.setEnabled(false); // 等文本加载完才允许勾选
        box.addView(cb);

        // 拉到的服务端隐私政策版本；离线兜底用 FALLBACK_VERSION
        final String[] fetchedVersion = {ConsentSync.FALLBACK_VERSION};

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(sv)
                .setCancelable(false)
                .setPositiveButton("同意并继续", null)
                .setNegativeButton("不同意并退出", (d, w) -> finish())
                .create();
        dlg.show();
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        // 同意按钮默认关闭：文本未加载 / 未勾选时都不可点
        if (dlg.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(Ui.PRIMARY_DK);
        }

        // 拉取隐私政策（公开接口），失败用内置兜底文本
        new Thread(() -> {
            final String[] p = ConsentSync.fetchPrivacy(this);
            h.post(() -> {
                if (p == null) {
                    body.setText(ConsentSync.FALLBACK_TEXT);
                    fetchedVersion[0] = ConsentSync.FALLBACK_VERSION;
                } else {
                    body.setText(p[1]);
                    fetchedVersion[0] = p[0];
                }
                cb.setEnabled(true);
                updateConsentPositive(dlg, cb);
            });
        }, "consent-fetch").start();

        cb.setOnCheckedChangeListener((b, checked) -> {
            updateConsentPositive(dlg, cb);
            // 勾选即视为同意，自动走通同意流程（去掉「同意并继续」那一下多余点击）
            if (checked) {
                consentAgree(dlg, fetchedVersion[0], onAgree);
            }
        });

        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!cb.isChecked()) {
                Toast.makeText(this, "请先勾选同意", Toast.LENGTH_SHORT).show();
                return;
            }
            consentAgree(dlg, fetchedVersion[0], onAgree);
        });
    }

    private void updateConsentPositive(AlertDialog dlg, CheckBox cb) {
        if (dlg.isShowing() && dlg.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(cb.isEnabled() && cb.isChecked());
        }
    }

    /** 记录监护人同意并放行（在 UI 线程 dismiss 弹窗 + 跑 onAgree 回调）。只走一次。 */
    private void consentAgree(AlertDialog dlg, String ver, Runnable onAgree) {
        if (consentFired) {
            return;
        }
        consentFired = true;
        new Thread(() -> {
            ConsentSync.record(this, ver);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                dlg.dismiss();
                if (onAgree != null) {
                    onAgree.run();
                }
            });
        }, "consent-rec").start();
    }

    // ────────────────────────── 口令门禁 ──────────────────────────

    /**
     * 口令门禁：和电视端同一套规则 —— 屏上只显示当前时间，
     * 家长按「小时+分钟之和的倒序」那 1~2 位数字进来。
     * 规则不写在界面上（孩子看到时间也不知道要干什么）。
     */
    private void askPin() {
        // 4.1.5：家长验证通过后自选的豁免时长（pausedUntil）内直接放行，不再重复弹 PIN。
        // 用户原话：「选了之后在时间范围内不管干嘛都不弹家长验证，不然得一直输」。
        // 豁免期本身就是家长授权的时段（验证通过后自己选的 30分钟/1小时/3小时/今天），
        // 到期 pausedUntil<=now 后自动恢复 PIN 校验，安全不降级。
        // 这里只调 onParentAuthSuccess()（进家长模式），不再弹 askExemptDuration()——
        // 否则每次进来都弹时长选择器，比输 PIN 还烦。
        if (enterIfExempt()) {
            return;
        }
        // 3.9.22：家长验证优先用本机人脸/指纹（系统 BiometricPrompt，零新增依赖）。
        // 只在设备确实录入了生物特征时弹；取消/失败/未录入一律回退原来的动态 PIN，
        // 保证家长永远进得去。注意：系统刷脸区分不了本人/孩子，风险已如实告知用户。
        if (ParentBiometric.available(this)) {
            ParentBiometric.authenticate(this, new ParentBiometric.Callback() {
                @Override public void onSuccess() {
                    onParentAuthSuccess();
                    askExemptDuration();
                }
                @Override public void onFallback() {
                    startPinFlow();
                }
            });
            return;
        }
        startPinFlow();
    }

    /** 进入家长模式的公共成功动作：生物识别和 PIN 两条路径都走这里。 */
    private void onParentAuthSuccess() {
        GuardState.clearPinFails(this);
        GuardState.markEntered(this);
        entered = true;
        lastAuthAt = System.currentTimeMillis();
        buildUi();
        // 自愈：锁开着但服务没跑（重装/被系统杀/更新后），进家长模式补拉一次。
        if (GuardState.enabled(this)) {
            try { startServiceCompat(); } catch (Throwable ignored) { }
        }
        // 4.0.2：首次进入家长模式，主动列出缺失权限引导去开（每个版本一次）。
        // 延迟几秒，等豁免时长弹窗先处理完，避免两个弹窗抢焦点。
        new android.os.Handler(getMainLooper()).postDelayed(() -> {
            if (!isFinishing() && entered) {
                promptMissingPermissions();
            }
        }, 3500L);
    }

    /**
     * 3.9.22：家长验证通过后自选「接下来多久不计时、不弹题」。
     * 复用现有免打扰 pauseFor/pausedUntil 机制，到期自动恢复守护。
     * 选「不豁免」就清掉，立即恢复计时。
     */
    private void askExemptDuration() {
        // 4.1.3：彻底改用「挂在 Activity 自己 decorView 上的覆盖层」，不再用 Dialog。
        // 根因：刷脸/PIN 成功后系统正在关闭 BiometricPrompt 窗口，此时 Dialog.show()
        // 的 window token 会冲突被拒（真机多次复现"授权后不弹"），350ms+重试也不稳。
        // 直接往自己的根 View 加一层 FrameLayout，100% 可见、无 token 问题。
        try {
            final android.view.ViewGroup decor =
                    (android.view.ViewGroup) getWindow().getDecorView().getRootView();
            final android.widget.FrameLayout shade = new android.widget.FrameLayout(this);
            shade.setBackgroundColor(0xB3000000);
            shade.setClickable(true);   // 吃掉背后点击，防误触

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundColor(Color.WHITE);
            int pad = Ui.dp(this, 22);
            box.setPadding(pad, pad, pad, pad);

            TextView title = new TextView(this);
            title.setText("家长使用豁免");
            title.setTextSize(20);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            title.setTextColor(Ui.INK);
            title.setPadding(0, 0, 0, Ui.dp(this, 8));
            box.addView(title);

            TextView desc = new TextView(this);
            desc.setText("验证通过后，接下来多久不计时、不弹题？（家长临时用手机时选）");
            desc.setTextSize(14);
            desc.setTextColor(Ui.SUB);
            desc.setPadding(0, 0, 0, Ui.dp(this, 12));
            box.addView(desc);

            final String[] labels = {"不豁免（立即开始守护）", "30 分钟", "1 小时", "3 小时", "今天剩下的时间"};
            for (int i = 0; i < labels.length; i++) {
                final int which = i;
                Button opt = Ui.primary(this, labels[i], v -> {
                    int minutes;
                    switch (which) {
                        case 0:
                            GuardState.clearPause(MainActivity.this);
                            Toast.makeText(MainActivity.this, "已恢复守护，正常计时", Toast.LENGTH_SHORT).show();
                            break;
                        case 1: minutes = 30;
                            GuardState.pauseFor(MainActivity.this, minutes);
                            Toast.makeText(MainActivity.this, "已豁免 30 分钟，期间不计时不弹题", Toast.LENGTH_SHORT).show();
                            break;
                        case 2: minutes = 60;
                            GuardState.pauseFor(MainActivity.this, minutes);
                            Toast.makeText(MainActivity.this, "已豁免 1 小时，期间不计时不弹题", Toast.LENGTH_SHORT).show();
                            break;
                        case 3: minutes = 180;
                            GuardState.pauseFor(MainActivity.this, minutes);
                            Toast.makeText(MainActivity.this, "已豁免 3 小时，期间不计时不弹题", Toast.LENGTH_SHORT).show();
                            break;
                        default:
                            java.util.Calendar c = java.util.Calendar.getInstance();
                            minutes = Math.max(1, 24 * 60 - (c.get(java.util.Calendar.HOUR_OF_DAY) * 60
                                    + c.get(java.util.Calendar.MINUTE)));
                            GuardState.pauseFor(MainActivity.this, minutes);
                            Toast.makeText(MainActivity.this, "已豁免到今天结束", Toast.LENGTH_SHORT).show();
                            break;
                    }
                    try { decor.removeView(shade); } catch (Throwable ignored) {}
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
                lp.bottomMargin = Ui.dp(this, 8);
                opt.setLayoutParams(lp);
                box.addView(opt);
            }
            android.widget.FrameLayout.LayoutParams bp = new android.widget.FrameLayout.LayoutParams(
                    Ui.dp(this, 340), ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.gravity = Gravity.CENTER;
            shade.addView(box, bp);
            decor.addView(shade, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            android.util.Log.i("Guard", "家长豁免时长覆盖层已显示");
        } catch (Throwable t) {
            android.util.Log.w("Guard", "豁免时长覆盖层失败：" + t);
        }
    }

    /** 原动态 PIN 流程（生物识别不可用/失败时的兜底）。 */
    private void startPinFlow() {
        // 2.7.5：口令卡是独立 overlay 窗口，它下面如果是「家长验证中…」占位页，
        // 一旦卡被系统收走，家长看到的就是那个没用的页面（用户实测反馈）。
        // 所以进口令流程前，**不要**把界面留成占位页；已有界面就保持，
        // 没有界面（首次冷启动）才铺占位页防白屏。
        if (tabBar == null && !entered) {
            showGatePlaceholder();
        }
        // 2.7.5：口令卡显示 1.8 秒后自检——若窗口被系统收走（真机复现：
        // PinGate 日志说"已正常显示"，但截图只有占位页），重新拉起一次。
        final android.os.Handler gateH = new android.os.Handler(getMainLooper());
        final int[] tries = {0};
        gateH.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (entered || isFinishing()) {
                    return;
                }
                if (!PinGate.isShowing() && tries[0] < 2) {
                    tries[0]++;
                    android.util.Log.w("Guard", "口令卡不见了，第 " + tries[0] + " 次重建");
                    // 直接重新 verify，不再走 askPin 全流程（避免又排一轮自检）
                    PinGate.verify(MainActivity.this, () -> {
                        GuardState.clearPinFails(MainActivity.this);
                        GuardState.markEntered(MainActivity.this);
                        entered = true;
                        lastAuthAt = System.currentTimeMillis();
                        buildUi();
                    }, () -> MainActivity.this.showGatePlaceholder());
                }
            }
        }, 1800L);
        // 2.4.1：按返回键可以退出这张卡 —— 但必须先 finish() 这个 Activity。
        // 之前是 dismiss 掉卡面留在空 Activity 上，家长看到的就是白屏。
        PinGate.verify(this, () -> {
            // 3.9.22：和生物识别走同一套成功动作 + 自选豁免时长。
            onParentAuthSuccess();
            askExemptDuration();
        }, () -> {
            // 2.6.7 真机修复：取消口��卡后旧版只把内容换成「家长验证中…」占位页，
            // 然后**什么都不做** —— 家长看到的就是永久卡在那一句话上（真机复现）。
            // 正确行为：取消 = 放弃进入家长模式，直接退出 Activity 回桌面。
            showGatePlaceholder();
            finish();
        });
    }

    /** 冷却期提示：不给输入框，倒计时每秒递减；归零后自动进入口令页。 */
    private void showCooldown(int seconds) {
        final int[] left = {seconds};
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final AlertDialog[] dlgRef = {null};
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (left[0] <= 0) {
                    h.removeCallbacks(this);
                    return;
                }
                left[0]--;
                if (left[0] <= 0) {
                    h.removeCallbacks(this);
                    if (dlgRef[0] != null) {
                        dlgRef[0].dismiss();
                    }
                    askPin();
                    return;
                }
                if (dlgRef[0] != null && dlgRef[0].isShowing()) {
                    dlgRef[0].setMessage("刚进入过，为防孩子接着进来改配置，\n请 "
                            + left[0] + " 秒后再试。");
                }
                h.postDelayed(this, 1000);
            }
        };
        dlgRef[0] = new AlertDialog.Builder(this)
                .setTitle("家长模式")
                .setMessage("刚进入过，为防孩子接着进来改配置，\n请 " + seconds + " 秒后再试。")
                .setCancelable(false)
                .setPositiveButton("知道了", (d, w) -> {
                    h.removeCallbacks(tick);
                    finish();
                })
                .show();
        h.postDelayed(tick, 1000);
    }

    // ────────────────────────── 主界面 ──────────────────────────

    /** 真正打开摄像头提醒（开关和权限回调共用）。 */
    private void enableCamera() {
        // 2.6.7：先启动、成功才记账。旧版先 setCamOn(true) 再 start()，
        // 而 start() 失败是静默的 —— 开关显示"开"、服务没跑、预览按钮说"请先打开"。
        String err = CameraGuardService.start(this);
        if (err != null) {
            GuardState.setCamOn(this, false);
            Toast.makeText(this, "摄像头提醒没开起来：" + err, Toast.LENGTH_LONG).show();
            GuardState.setQuizFailReason(this, "摄像头启动失败：" + err);
            refresh();
            return;
        }
        GuardState.setCamOn(this, true);
        Toast.makeText(this,
                "摄像头提醒已开启\n系统相机指示灯会亮，离太近会提醒",
                Toast.LENGTH_LONG).show();
        refresh();
    }

    private boolean hasCameraPermission() {
        return androidx.core.content.ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_CAMERA) {
            boolean ok = results.length > 0
                    && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            if (ok) {
                if (pendingEnableCam) {
                    pendingEnableCam = false;
                    enableCamera();
                }
            } else {
                Toast.makeText(this, "没有相机权限，距离与姿势提醒打不开", Toast.LENGTH_LONG).show();
            }
            refresh();
        }
    }

    /** 2.3.2：重建自检列表。每次 refresh() 都跑一遍，成本可忽略（纯内存判断）。 */
    private void renderSelfCheck() {
        if (selfCheckBox == null) {
            return;
        }
        selfCheckBox.removeAllViews();
        java.util.List<SelfCheck.Item> items = SelfCheck.run(this);
        for (SelfCheck.Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(6), dp(8), dp(6));
            row.setBackground(Ui.round(it.ok ? Ui.CARD : 0xFFFFF1F3, 12, this));

            TextView dot = new TextView(this);
            dot.setText(it.ok ? "✓" : "✗");
            dot.setTextSize(15);
            dot.setTypeface(Typeface.DEFAULT_BOLD);
            dot.setTextColor(it.ok ? Ui.GOOD_TXT : Ui.BAD_TXT);
            dot.setPadding(0, 0, dp(8), 0);
            row.addView(dot);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(this);
            name.setText(it.name);
            name.setTextSize(14);
            name.setTextColor(Ui.INK);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            col.addView(name);
            TextView detail = new TextView(this);
            detail.setText(it.detail);
            detail.setTextSize(12);
            detail.setTextColor(it.ok ? P_SUB : Ui.BAD_TXT);
            detail.setLineSpacing(dp(2), 1f);
            col.addView(detail);
            row.addView(col, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (it.action != null && !it.ok) {
                Button go = Ui.chip(this, "去开", false, null);
                go.setTextSize(12);
                go.setOnClickListener(v -> SelfCheck.open(this, it.action));
                row.addView(go);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            row.setLayoutParams(lp);
            selfCheckBox.addView(row);
        }
    }

    /** 当前正在往哪一栏 addView（14 个分区共享同一段代码，靠这个变量分发）。 */
    private int page = TabBar.TAB_DATA;
    /** 五栏的内容容器（4.1.4：新增「视觉」栏，摄像头检测一步直达）。 */
    private final LinearLayout[] pageBox = new LinearLayout[5];
    /** 五栏各自的 ScrollView（切栏时直接挂这个，避免靠 getParent 反推结构）。 */
    private final ScrollView[] pageScroller = new ScrollView[5];

    /** 当前栏的内容容器。 */
    private LinearLayout box() {
        LinearLayout b = pageBox[page];
        return b == null ? pageBox[TabBar.TAB_DATA] : b;
    }

    private ScrollView makePage(int tab) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        sv.setFillViewport(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, pad);
        sv.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pageBox[tab] = box;
        pageScroller[tab] = sv;
        return sv;
    }

    private void buildUi() {
        gatePlaceholderShown = false;      // 2.9.31：真正 UI 已建，不是占位页
        page = TabBar.TAB_DATA;
        // 五个栏目各自一个可滚动页；下面所有 box().addView(...) 会被
        // rootForPage() 转发到当前 page 对应的容器。（4.1.4：新增视觉栏）
        for (int i = 0; i < 5; i++) {
            makePage(i);
        }
        // ── 顶部状态卡（2.2.11）：产品化的第一屏 ──
        LinearLayout hero = Ui.card(this);
        hero.setBackground(Ui.round(Ui.CARD, 22, this));

        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);

        TextView heroTitle = new TextView(this);
        heroTitle.setText("知守家长端");
        heroTitle.setTextSize(20);
        heroTitle.setTypeface(Typeface.DEFAULT_BOLD);
        heroTitle.setTextColor(Ui.INK);
        heroTop.addView(heroTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusPill = new TextView(this);
        statusPill.setTextSize(12);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setTextColor(Color.WHITE);
        statusPill.setPadding(dp(10), dp(5), dp(10), dp(5));
        statusPill.setBackground(Ui.round(Ui.PRIMARY, 14, this));
        heroTop.addView(statusPill);
        hero.addView(heroTop);

        heroBig = new TextView(this);
        heroBig.setTextSize(30);
        heroBig.setTypeface(Typeface.DEFAULT_BOLD);
        heroBig.setTextColor(Ui.INK);
        heroBig.setPadding(0, dp(12), 0, 0);
        hero.addView(heroBig);

        heroSub = new TextView(this);
        heroSub.setTextSize(13);
        heroSub.setTextColor(P_SUB);
        heroSub.setLineSpacing(dp(3), 1f);
        heroSub.setPadding(0, dp(6), 0, 0);
        hero.addView(heroSub);

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(Ui.round(Ui.SOFT, 4, this));
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        trackLp.topMargin = dp(14);
        track.setLayoutParams(trackLp);

        heroFill = new View(this);
        heroFill.setBackground(Ui.round(Ui.PRIMARY, 4, this));
        track.addView(heroFill, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        hero.addView(track);

        box().addView(hero);

        // ── 状态（详细口径，首屏只要结论，细节放这里）──
        page = TabBar.TAB_DATA;
        box().addView(Ui.header(this, "详细状态"));
        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(Ui.INK);
        statusView.setBackground(Ui.roundStroke(Ui.SOFT, Ui.SOFT_LINE, 1, 14, this));
        statusView.setPadding(dp(14), dp(14), dp(14), dp(14));
        statusView.setLineSpacing(dp(3), 1f);
        box().addView(statusView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3.9.27：家长端也能看孩子错题（目标硬要求，孩子端零改动）。
        // 接口 /api/v1/mistakes 用账号 token 自动查本账号所有孩子的错题。
        box().addView(Ui.ghost(this, "📕 查看孩子错题本", v -> showParentMistakes()));
        box().addView(Ui.ghost(this, "📊 学习掌握清单", v -> showLearningStatus()));
        // 4.2.0：云端(闯关/每日练习)+本地(答题锁)合并的全量趋势周报
        box().addView(Ui.ghost(this, "📈 学习趋势周报（近 30 天）", v -> showTrend()));

        // ── 账号（电视和手机同一份配置）──
        page = TabBar.TAB_APP;
        box().addView(Ui.header(this, "账号"));
        accountInfo = new TextView(this);
        accountInfo.setTextSize(13);
        accountInfo.setLineSpacing(dp(3), 1f);
        accountInfo.setPadding(0, dp(2), 0, dp(6));
        accountInfo.setTextColor(P_SUB);
        box().addView(accountInfo);

        loginBox = new LinearLayout(this);
        loginBox.setOrientation(LinearLayout.VERTICAL);
        loginBox.addView(Ui.primary(this, "登录账号", v -> showLoginDialog()));
        loginBox.addView(Ui.ghost(this, "没有账号？点这里注册（新用户免费试用 7 天）",
                v -> showRegisterDialog()));
        box().addView(loginBox);
        box().addView(Ui.ghost(this, "会员中心（查看订阅与会员功能）", v ->
                startActivity(new Intent(MainActivity.this, MembershipActivity.class))));

        box().addView(Ui.ghost(this, "立即同步配置", v -> doSyncConfig()));
        box().addView(Ui.ghost(this, "退出登录", v -> {
            ConfigSync.logout(this);
            refresh();
            Toast.makeText(this, "已退出，本地规则保留", Toast.LENGTH_SHORT).show();
        }));

        // 合规 P0：排行榜上榜必须家长显式授权。默认关闭，且不再依赖是否绑定电视——
        // 没有电视的家庭也要能看到这个开关，否则家长永远无法完成授权。
        // 3.9.10：从 renderDevices 的设备卡循环里挪到这里（每个账号固定可见一处）。
        {
            LinearLayout boardCard = Ui.card(this);
            boardCard.addView(Ui.title(this, "隐私与榜单"));
            Switch boardSw = new Switch(this);
            boardSw.setText("允许孩子上排行榜（家长授权）");
            boardSw.setTextSize(14);
            boardSw.setChecked(GuardState.leaderboardOptIn(this));
            boardSw.setOnCheckedChangeListener((b, on) -> {
                GuardState.setLeaderboardOptIn(this, on);
                // 立即把授权状态同步到服务端，避免要等孩子下次闯关才生效。
                new Thread(() -> {
                    try {
                        android.content.SharedPreferences p =
                                getSharedPreferences("guard", MODE_PRIVATE);
                        int cid = p.getInt("kid_child_id", 0);
                        if (cid <= 0) {
                            runOnUiThread(() -> Toast.makeText(this,
                                    "已本地保存，孩子建档后同步到榜单",
                                    Toast.LENGTH_SHORT).show());
                            return;
                        }
                        org.json.JSONObject req = new org.json.JSONObject();
                        req.put("child_id", cid);
                        req.put("nickname", p.getString("kid_nickname", "小朋友"));
                        req.put("avatar_id", p.getString("kid_avatar", "fox_01"));
                        req.put("grade", p.getString("kid_grade", "一年级"));
                        req.put("leaderboard_opt_in", on);
                        ConfigSync.challengePost(this,
                                "/api/v1/child/profile", req.toString());
                        runOnUiThread(() -> Toast.makeText(this,
                                on ? "已开启：孩子可上榜，排行榜可见"
                                   : "已关闭：孩子不再出现在排行榜",
                                Toast.LENGTH_SHORT).show());
                    } catch (Exception e) {
                        runOnUiThread(() -> Toast.makeText(this,
                                "已本地保存，联网后同步到榜单",
                                Toast.LENGTH_SHORT).show());
                    }
                }).start();
            });
            boardSw.setPadding(0, dp(6), 0, dp(8));
            boardCard.addView(boardSw);
            box().addView(boardCard);
        }

        // ── 远程管理（方案A：归入「设备」栏 TAB_DIAG，与权限/自检相邻）──
        page = TabBar.TAB_DIAG;
        box().addView(Ui.header(this, "远程管理"));
        deviceSummary = new TextView(this);
        deviceSummary.setTextSize(13);
        deviceSummary.setLineSpacing(dp(3), 1f);
        deviceSummary.setPadding(0, dp(2), 0, dp(6));
        deviceSummary.setTextColor(P_SUB);
        box().addView(deviceSummary);

        deviceBox = new LinearLayout(this);
        deviceBox.setOrientation(LinearLayout.VERTICAL);
        box().addView(deviceBox);

        box().addView(Ui.ghost(this, "刷新设备列表", v -> refreshDevices()));
        // 2.9.57：远程数据是会员功能，家长需要一个能看到状态、能开试用的入口
        remoteDataBtn = Ui.ghost(this, "", v -> onRemoteDataTrial());
        box().addView(remoteDataBtn);

        // ── 自检（2.3.2）：家长自己就能看出「为什么不提醒」 ──
        page = TabBar.TAB_DIAG;
        box().addView(Ui.header(this, "自检（为什么不提醒）"));
        TextView selfTip = new TextView(this);
        selfTip.setTextSize(12);
        selfTip.setTextColor(P_SUB);
        selfTip.setText("逐项检查；红的点一下就能跳到对应的系统设置。改完回来自动刷新。");
        selfTip.setPadding(dp(4), 0, dp(4), dp(8));
        box().addView(selfTip);
        selfCheckBox = new LinearLayout(this);
        selfCheckBox.setOrientation(LinearLayout.VERTICAL);
        box().addView(selfCheckBox);

        // ── 权限 ──
        page = TabBar.TAB_DIAG;
        box().addView(Ui.header(this, "权限"));
        permView = new TextView(this);
        permView.setTextSize(13);
        permView.setPadding(dp(4), dp(6), dp(4), dp(6));
        permView.setTextColor(P_SUB);
        box().addView(permView);
        box().addView(Ui.ghost(this, "检查 / 去授权", v -> {
            if (!Settings.canDrawOverlays(this)) {
                openSettingsInternal(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else {
                Toast.makeText(this, "悬浮窗权限已允许", Toast.LENGTH_SHORT).show();
            }
        }));
        // 2.9.0：无障碍服务授权入口。横屏全屏/游戏场景靠它稳定顶起答题页，
        // 没有它就只能退回通知提醒（在 MIUI 上通知可能不弹全屏）。
        box().addView(Ui.ghost(this, "无障碍权限（横屏弹题更稳）", v -> {
            if (QuizAccessibilityService.isReady()) {
                Toast.makeText(this, "无障碍服务已开启", Toast.LENGTH_SHORT).show();
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("开启无障碍服务")
                    .setMessage("开启后，横屏看视频或玩游戏到点时，"
                            + "答题页能稳定弹出（Android 10 起普通应用无法从后台打开页面）。\n\n"
                            + "本服务只感知当前用哪个应用，不读取、不记录、不上传任何屏幕内容。"
                            + "\n\n在接下来的系统设置页里找到「知守」并打开即可。")
                    .setPositiveButton("去开启", (d, w) -> {
                        try {
                            openSettingsInternal(new Intent(
                                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        } catch (Throwable ignored) {
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        }));

        // ── 规则 ──
        page = TabBar.TAB_CONFIG;
        box().addView(Ui.header(this, "规则"));
        addGradeRow(box());
        addSubjectRow(box());
        minutesEdit = addEdit(box(), "亮屏多少分钟弹题", GuardState.watchMinutes(this), Ui.INPUT_NUMBER);
        minutesEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        minutesEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveRules();
                pushConfigAsync();
                refresh();
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        questionsEdit = addEdit(box(), "答对几道才放行", GuardState.questionsPerRound(this), Ui.INPUT_NUMBER);
        questionsEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        questionsEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveRules();
                pushConfigAsync();
                refresh();
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        restEveryEdit = addEdit(box(), "连续用多久强制休息（0 = 不休息）",
                GuardState.restEveryMinutes(this), Ui.INPUT_NUMBER);
        restEveryEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        restEveryEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveRules();
                pushConfigAsync();
                refresh();
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        restMinutesEdit = addEdit(box(), "每次休息几分钟", GuardState.restMinutes(this), Ui.INPUT_NUMBER);
        restMinutesEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        restMinutesEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveRules();
                pushConfigAsync();
                refresh();
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        box().addView(Ui.primary(this, "保存规则", v -> {
            saveRules();
            pushConfigAsync();
            refresh();
            Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        }));

        // ── 免打扰（3.9.22：家长反馈老找不到，从「设置」移到「今日」概览栏，紧跟详细状态之后）──
        page = TabBar.TAB_DATA;
        box().addView(Ui.header(this, "免打扰"));
        pauseBtn = Ui.ghost(this, "", v -> showPauseMenu());
        box().addView(pauseBtn);

        // ── 家长口令（方案A：补上设置入口——此前 showSetPinDialog 有定义无调用，家长改不了口令）──
        page = TabBar.TAB_CONFIG;
        box().addView(Ui.header(this, "家长口令"));
        pinModeInfo = new TextView(this);
        pinModeInfo.setTextSize(13);
        pinModeInfo.setTextColor(P_SUB);
        pinModeInfo.setPadding(0, dp(2), 0, dp(6));
        box().addView(pinModeInfo);
        box().addView(Ui.primary(this, "设置 / 修改家长口令", v -> showSetPinDialog()));

        // ── 开关（管控总闸，属于配置）──
        page = TabBar.TAB_CONFIG;
        box().addView(Ui.header(this, "总开关"));
        toggleBtn = Ui.ghost(this, "", v -> {
            boolean on = !GuardState.enabled(this);
            GuardState.setEnabled(this, on);
            if (on) {
                startServiceCompat();
            } else {
                GuardService.cancelWatchdog(MainActivity.this);
                stopService(new Intent(this, GuardService.class));
                QuizOverlay.hide();
                RestOverlay.hide();
            }
            refresh();
        });
        box().addView(toggleBtn);

        box().addView(Ui.ghost(this, "立即测试弹题", v -> {
            GuardState.markQuiz(this);
            if (!QuizOverlay.show(this)) {
                Toast.makeText(this, "悬浮窗权限没开，无法弹出", Toast.LENGTH_LONG).show();
            }
        }));
        box().addView(Ui.ghost(this, "立即测试休息", v -> {
            if (!RestOverlay.show(this)) {
                Toast.makeText(this, "悬浮窗权限没开，无法弹出", Toast.LENGTH_LONG).show();
            }
        }));

        // ── 高级设置（方案A密度优化：低频的摄像头/游戏管控默认折叠，减少配置栏一长滚）──
        page = TabBar.TAB_CONFIG;
        final LinearLayout adv = new LinearLayout(this);
        adv.setOrientation(LinearLayout.VERTICAL);
        // 3.9.22：家长反馈原来的普通文字「不像能点的」——改成实心主按钮 + 展开箭头
        // ── 学习与防沉迷（3.9.33 从电视卡循环搬出：0 台电视也要能看到）──
        {
            LinearLayout lsCard = Ui.card(this);
            LinearLayout lsBox = new LinearLayout(this);
            lsBox.setOrientation(LinearLayout.VERTICAL);
            lsCard.addView(lsBox);
            addSettingsSection(lsBox);
            box().addView(lsCard);
        }

        final Button advToggle = Ui.primary(this, "⚙ 展开高级设置（游戏管控 · 摄像头检测）▾", v -> { });
        adv.setVisibility(View.GONE);
        advToggle.setOnClickListener(v -> {
            boolean open = adv.getVisibility() == View.VISIBLE;
            adv.setVisibility(open ? View.GONE : View.VISIBLE);
            advToggle.setText(open
                    ? "⚙ 展开高级设置（游戏管控 · 摄像头检测）▾"
                    : "⚙ 收起高级设置 ▴");
        });
        box().addView(advToggle);
        // ── 摄像头检测（2.9.52：抽成独立菜单页 + 收费功能）────────
        page = TabBar.TAB_CONFIG;
        adv.addView(Ui.header(this, "摄像头检测（会员功能）"));
        TextView camEntryNote = new TextView(this);
        camEntryNote.setTextSize(13);
        camEntryNote.setTextColor(P_SUB);
        camEntryNote.setLineSpacing(dp(3), 1f);
        camEntryNote.setPadding(0, dp(4), 0, dp(8));
        camEntryNote.setText("离太近、躺着看、走路看、边吃边看时提醒。\n"
                + "只在本机判断，不录像、不上传。此功能需会员开通或 7 天免费试用。");
        adv.addView(camEntryNote);
        adv.addView(Ui.ghost(this, "进入摄像头检测 →", v -> {
            // 2.9.52：进页面前做一次自愈 —— 开关是开的但监控没在跑
            // （重装/MIUI 杀进程后常见），自动把服务拉起来，避免"假开启"。
            if (GuardState.camOn(this) && PostureMonitor.current() == null) {
                String err = CameraGuardService.start(this);
                if (err != null) {
                    GuardState.setCamOn(this, false);
                    GuardState.setQuizFailReason(this, "摄像头启动失败：" + err);
                }
            }
            // 2.9.53：必须标记内部跳转，否则返回时家长模式被撤销、要重输口令。
            MainActivityGate.enterInternal();
            startActivity(new Intent(MainActivity.this, CameraGuardActivity.class));
        }));
        // ── 游戏管控 ────────────────────────────────────────
        page = TabBar.TAB_CONFIG;
        adv.addView(Ui.header(this, "游戏管控"));
        gameSwitch = new Switch(this);
        gameSwitch.setTextSize(14);
        gameSwitch.setTextColor(Ui.INK);
        gameSwitch.setChecked(GuardState.gameControl(this));
        gameSwitch.setOnCheckedChangeListener((b, checked) -> {
            GuardState.setGameControl(this, checked);
            refresh();
        });
        adv.addView(gameSwitch);

        gameInfo = new TextView(this);
        gameInfo.setTextSize(13);
        gameInfo.setTextColor(P_SUB);
        gameInfo.setLineSpacing(dp(3), 1f);
        gameInfo.setPadding(0, dp(8), 0, dp(6));
        adv.addView(gameInfo);

        gameMinEdit = addEdit(adv, "游戏每多少分钟算一轮", GuardState.gameMinutesPer(this), Ui.INPUT_NUMBER);
        gameMinEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        gameMinEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveGameRule();
                pushConfigAsync();
                refresh();
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        gameQEdit = addEdit(adv, "每轮补几道题", GuardState.gameQuestionsPer(this), Ui.INPUT_NUMBER);
        gameQEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        gameQEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveGameRule();
                pushConfigAsync();
                refresh();
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
                return true;
            }
            return false;
        });
        adv.addView(Ui.primary(this, "保存游戏规则", v -> {
            saveGameRule();
            pushConfigAsync();
            refresh();
            Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        }));

        adv.addView(Ui.ghost(this, "选择哪些应用算游戏", v ->
                GamePicker.show(this, this::refresh)));

        adv.addView(Ui.ghost(this, "选择豁免应用（如网课不管控）", v ->
                ExemptPicker.show(this, this::refresh)));

        adv.addView(Ui.ghost(this, "去开「使用情况访问」权限", v -> {
            try {
                openSettingsInternal(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this,
                        "打不开设置页，请手动到 设置 → 应用 → 特殊权限 → 使用情况访问",
                        Toast.LENGTH_LONG).show();
            }
        }));

        adv.addView(Ui.ghost(this, "现在结算游戏时长", v -> {
            int n = GuardState.settleGame(this);
            GuardState.setGamePkg(this, "");
            refresh();
            Toast.makeText(this, n > 0
                    ? "记入 " + n + " 道待答题"
                    : "这次没累计到 1 分钟，不用补题", Toast.LENGTH_LONG).show();
        }));

        box().addView(adv);
        // ── 题库（方案A：归入「我的」栏 TAB_APP，与账号/关于/说明相邻）──
        page = TabBar.TAB_APP;
        box().addView(Ui.header(this, "题库"));
        quizInfo = new TextView(this);
        quizInfo.setTextSize(13);
        quizInfo.setTextColor(P_SUB);
        quizInfo.setLineSpacing(dp(3), 1f);
        quizInfo.setPadding(0, dp(6), 0, dp(6));
        box().addView(quizInfo);

        box().addView(Ui.ghost(this, "立即同步题库", v -> {
            QuestionBank.setRemote(QuizSync.loadCached(this));
            Toast.makeText(this, "正在同步…", Toast.LENGTH_SHORT).show();
            // 4.4.10：不再用 postDelayed(3500) 猜下载时间——题库 4300+ 题大包可能更久，
            // 猜早了就一直显示「尚未同步」。改为同步真正结束后回调里刷新。
            QuizSync.requestSync(this, true, () -> {
                if (!isFinishing()) {
                    QuestionBank.setRemote(QuizSync.loadCached(this));
                    refresh();
                    Toast.makeText(this, QuizSync.lastResult(this), Toast.LENGTH_LONG).show();
                }
            });
        }));

        box().addView(Ui.ghost(this, "重置今日统计", v -> {
            GuardState.resetToday(this);
            refresh();
            Toast.makeText(this, "已重置", Toast.LENGTH_SHORT).show();
        }));
        box().addView(Ui.ghost(this, "口令规则说明", v -> new AlertDialog.Builder(this)
                .setTitle("家长口令怎么算")
                .setMessage("家长口令规则写在《交付卡》上（装机时一并交付），不在应用内展示。\n"
                        + "若交付卡遗失，请联系售后重新设置口令。\n\n"
                        + "口令每分钟变化一次，请家长现场按屏幕上显示的时间计算后输入。")
                .setPositiveButton("知道了", null)
                .show()));
        // ── 我的：关于 App 本身（2.3.4）──────────────────────
        page = TabBar.TAB_APP;
        box().addView(Ui.header(this, "关于"));
        appAbout = new TextView(this);
        appAbout.setTextSize(13);
        appAbout.setTextColor(P_SUB);
        appAbout.setLineSpacing(dp(3), 1f);
        appAbout.setPadding(dp(4), dp(4), dp(4), dp(8));
        box().addView(appAbout);

        box().addView(Ui.ghost(this, "版本说明（当前 " + BuildConfig.VERSION_NAME + "）",
                v -> showChangelog()));
        box().addView(Ui.ghost(this, "检查更新", v ->
                Updater.check(this, "guard", BuildConfig.VERSION_CODE, false)));
        box().addView(Ui.ghost(this, "隐私政策与儿童信息处理规则", v -> showPrivacy()));
        box().addView(Ui.ghost(this, "崩溃日志（发给售后）", v -> showCrashLog()));
        // 2.8.4：摄像头判定的诊断日志——家长/售后不用连电脑就能看
        box().addView(Ui.ghost(this, "摄像头诊断日志（发给售后）", v -> showCamDiagLog()));
        box().addView(Ui.ghost(this, "开机自启动状态", v -> showAutostartInfo()));
        page = TabBar.TAB_APP;
        box().addView(Ui.header(this, "说明"));
        TextView note = new TextView(this);
        note.setText("说明\n"
                + "· 手机亮着就算使用时间（含桌面），到点弹题，答对才放行。\n"
                + "· 「管控游戏」关掉时不打断游戏，但退出后按每满 1 分钟补 1 道题。\n"
                + "· 游戏要在「选择哪些应用算游戏」里勾一下才会被识别 —— "
                + "国内游戏大多没打系统分类标记，自动识别会漏。\n"
                + "· 要临时不弹题，用「免打扰」。\n"
                + "· 孩子仍可在系统设置里强行停止本应用；专用机建议配成 Device Owner。");
        note.setTextSize(13);
        note.setTextColor(P_SUB);
        note.setLineSpacing(dp(3), 1f);
        note.setPadding(0, dp(16), 0, dp(20));
        box().addView(note);

        // ── 4.1.4：第 5 栏「视觉检测」——摄像头检测一步直达 ────────────
        // 家长反馈「摄像头检测藏在账号→会员中心→摄像头检测三级太深」，
        // 单独提到底部菜单栏，点进去就是开关页。原高级设置入口保留（向后兼容）。
        page = TabBar.TAB_VISION;
        box().addView(Ui.header(this, "视觉检测"));
        TextView visionNote = new TextView(this);
        visionNote.setTextSize(13);
        visionNote.setTextColor(P_SUB);
        visionNote.setLineSpacing(dp(3), 1f);
        visionNote.setPadding(0, dp(4), 0, dp(8));
        visionNote.setText("离太近、躺着看、走路看、边吃边看时提醒。\n"
                + "只在本机判断，不录像、不上传。此功能需会员开通或 7 天免费试用。");
        box().addView(visionNote);
        // 当前状态一眼可见（开关本身在 CameraGuardActivity 里管，这里只展示+跳转，避免两处状态打架）
        TextView visionState = new TextView(this);
        visionState.setTextSize(14);
        visionState.setTextColor(GuardState.camOn(this) ? Ui.GREEN : P_SUB);
        visionState.setText("当前状态：" + (GuardState.camOn(this) ? "已开启" : "未开启")
                + "（点下面按钮开启/关闭）");
        visionState.setPadding(0, dp(4), 0, dp(10));
        box().addView(visionState);
        box().addView(Ui.primary(this, "打开视觉检测设置 →", v -> {
            if (GuardState.camOn(this) && PostureMonitor.current() == null) {
                String err = CameraGuardService.start(this);
                if (err != null) {
                    GuardState.setCamOn(this, false);
                    GuardState.setQuizFailReason(this, "摄像头启动失败：" + err);
                }
            }
            MainActivityGate.enterInternal();
            startActivity(new Intent(MainActivity.this, CameraGuardActivity.class));
        }));
        box().addView(Ui.ghost(this, "摄像头诊断日志（发给售后）", v -> showCamDiagLog()));

        // 2.3.3：四栏真正分页。上面 14 个分区通过 page 变量被分发到四个容器，
        // 每栏是一个独立的可滚动页；TabBar 切栏时直接换 View，不是锚点跳转。
        // 注意：变量引用（statusView / minutesEdit / selfCheckBox 等）在 buildUi 时
        // 一次性绑定完，切栏只换显示，不会重建控件 —— 所以 refresh() 依然生效。
        tabBar = new TabBar(this);
        tabBar.bind((tab, container) -> {
            container.setVisibility(android.view.View.GONE);
            android.widget.FrameLayout holder = new android.widget.FrameLayout(this);
            ScrollView sv = pageScroller[tab];
            if (sv == null) {
                // 理论上不会发生；兜底也给一个能用的空页，绝不返回 null
                sv = makePage(tab);
            }
            // View 只能有一个父容器：切栏回来时要先从旧 holder 摘下来
            if (sv.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) sv.getParent()).removeView(sv);
            }
            holder.addView(sv, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            return holder;
        }, TabBar.TAB_DATA);
        // 3.9.33 平板/横屏：家长端内容限宽居中，避免一行横跨整屏
        View tabView = tabBar.view();
        if (KidsUi.isWide(this)) {
            FrameLayout wrap = new FrameLayout(this);
            wrap.setBackgroundColor(Ui.BG);
            int wDp = (int) (getResources().getDisplayMetrics().widthPixels
                    / getResources().getDisplayMetrics().density);
            int maxDp = wDp >= 900 ? 760 : 640;
            int limit = (int) (maxDp * getResources().getDisplayMetrics().density);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    Math.min(getResources().getDisplayMetrics().widthPixels, limit),
                    FrameLayout.LayoutParams.MATCH_PARENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
            tabView.setLayoutParams(lp);
            wrap.addView(tabView);
            setContentView(wrap);
        } else {
            setContentView(tabView);
        }
        refresh();
    }

    /*
     * ── 2.3.6 返回键与退出的完整规则（四类场景，别再混）────────────────
     *
     *  场景                          │ 按返回键              │ 按 Home / 切后台
     *  ──────────────────────────────┼───────────────────────┼──────────────────
     *  A 门禁占位页（还没输口令）     │ 退出（回原来的地方）   │ 退出（防孩子看到）
     *  B 已进家长模式、在非首栏       │ 回首栏「数据」         │ 退后台，回来还在原栏
     *  C 已进家长模式、在首栏         │ 退后台（不销毁）       │ 退后台，回来还在
     *  D 答题页 / 休息页被放行        │ ——（浮层自己关）       │ 回原 App，不是桌面
     *
     *  历史坑：D 类曾经因为「放行后调用 finish 关的是家长页而不是浮层」，
     *  导致孩子放行后直接被丢到桌面。现在浮层关闭只关自己，不动宿主 Activity。
     */

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        PinGate.closeIfShowing();
        // 2.3.8：**离开即失效**。用户反馈「退出应用再进来就不用输密码了」——
        // 根因是 entered 只在 onCreate 初始化，进程没死就一直 true，
        // 而 onUserLeaveHint 又不 finish，于是再回来直接是家长界面。
        // 现在只要用户按 Home / 切后台，就把 entered 清掉、回到占位页，
        // 下次进来必须重新验证。（设置页里有家长隐私，不能靠「进程还活着」当凭证。）
        revokeEntry();
    }

    /**
     * 撤销家长模式：回到占位页并清掉 entered，下次进入必须重新验证。
     *
     * <p>2.7.5：本 App 内部跳转（如进相机��览页）**不撤销** —— 否则返回后
     * 看到的是「知守 / 家长验证中…」占位页，把孩子/家长卡在一个没用的界面上。
     * 「离开即失效」只针对切到别的 App。
     */
    private void revokeEntry() {
        if (!entered) {
            return;
        }
        if (MainActivityGate.isInternalHop()) {
            return;               // 内部跳转，保持家长模式
        }
        entered = false;
        PinGate.closeIfShowing();
        showGatePlaceholder();
    }

    /**
     * 2.9.31：跳系统设置页（授权）前标记"内部跳转"。
     * 这样离开时 revokeEntry() 不会撤销家长模式、返回后直接回到配置页，
     * 而不是卡在"知守"占位页（用户实测"去开通知权限返回就卡住"）。
     */
    private void openSettingsInternal(Intent intent) {
        MainActivityGate.enterInternal();
        try {
            startActivity(intent);
        } catch (Throwable t) {
            MainActivityGate.exitInternal();     // 启动失败要配平
            throw t;
        }
    }

    /** 门禁期间显示的中性占位页（不含任何配置信息，仅防白屏）。 */
    private void showGatePlaceholder() {
        gatePlaceholderShown = true;       // 2.9.31：标记当前是占位页，供 onResume 自愈
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Ui.BG);
        TextView name = new TextView(this);
        name.setText("知守家长端");
        name.setTextSize(20);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        name.setTextColor(Ui.INK);
        name.setGravity(Gravity.CENTER);
        box.addView(name);
        TextView sub = new TextView(this);
        sub.setText("家长验证中…");
        sub.setTextSize(13);
        sub.setTextColor(P_SUB);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(10), 0, 0);
        box.addView(sub);
        setContentView(box);
    }

    /**
     * 2.3.3：返回键先回首栏，再退出。
     * 用户反馈「二级页面一返回就到桌面」——原来 Activity 只有一个页面，
     * 返回键必然 finish。现在有了四栏，返回键在非首栏时回首栏，
     * 在首栏时保持原行为（家长口令牌取消也走 finish，那是有意的门禁设计）。
     */
    @Override
    public void onBackPressed() {
        // 场景 A：门禁中按返回 = 退出
        if (!entered) {
            super.onBackPressed();
            return;
        }
        // 场景 B：非首栏 → 回首栏
        if (tabBar != null && tabBar.goBack()) {
            return;
        }
        // 场景 C：已在首栏 → 回到闯关首页（3.9.22：家长反馈「返回直接退出程序了」）。
        // 原实现是 moveTaskToBack(true) 退到后台，家长一脸懵；现在明确回 KidsHomeActivity。
        // KidsHomeActivity 是 singleTask，会把栈里它之上的 MainActivity 清掉，正好回到闯关页。
        startActivity(new Intent(this, KidsHomeActivity.class));
        finish();
    }

    @Override
    protected void onPause() {
        stopGateHeartbeat();
        MainActivityGate.onPause();
        // 2.6.2：配置页/我的/诊断都属于家长界面，离开即恢复计时
        GuardState.setParentUiPaused(this, false);
        super.onPause();
    }

    private final android.os.Handler gateBeat =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable gateBeatTask = new Runnable() {
        @Override
        public void run() {
            MainActivityGate.touchResumed();
            gateBeat.postDelayed(this, 3000L);
        }
    };

    private void startGateHeartbeat() {
        gateBeat.removeCallbacks(gateBeatTask);
        gateBeat.post(gateBeatTask);
    }

    private void stopGateHeartbeat() {
        gateBeat.removeCallbacks(gateBeatTask);
    }

    /**
     * 2.3.8：兜底。个别 ROM（MIUI 省电模式、多窗口）不回调 onUserLeaveHint，
     * 但一定会走 onStop。这里再撤一次，宁可多验证一次也不能漏。
     * 注意：口令卡弹出会让 Activity 失去焦点但不会 onStop，所以不会误杀。
     */
    @Override
    protected void onStop() {
        super.onStop();
        revokeEntry();
    }

    /** 2.9.68：处理调试启动参数（仅 adb 可用；普通用户无从触发）。 */
    private void handleDebugIntent(android.content.Intent it) {
        if (it == null) {
            return;
        }
        String act = it.getStringExtra("debug");
        if (act == null || act.isEmpty()) {
            // 2.9.69：闯关页「家长登录/注册」直达入口（跳过口令，家长自己操作）
            if (it.getBooleanExtra("direct_login", false)) {
                new android.os.Handler(getMainLooper()).postDelayed(this::showLoginDialog, 300L);
            } else if (it.getBooleanExtra("direct_register", false)) {
                new android.os.Handler(getMainLooper()).postDelayed(this::showRegisterDialog, 300L);
            }
            return;
        }
        // 稍等，等 UI 与悬浮窗权限状态就绪
        new android.os.Handler(getMainLooper()).postDelayed(() -> {
            switch (act) {
                case "rest":
                    RestOverlay.show(this);
                    break;
                case "quiz":
                    QuizOverlay.show(this);
                    break;
                case "kids":
                    // 2.9.68 调试：直达闯关页（exported=false 无法用 adb 直启）
                    startActivity(new Intent(this, KidsHomeActivity.class));
                    break;
                case "challengegate": {
                    // 调试：切换闯关豁免标记，验证知守被豁免但休息照常
                    if (ChallengeGate.isActive()) {
                        ChallengeGate.onExit();
                    } else {
                        ChallengeGate.onEnter();
                    }
                    android.util.Log.i("Guard", "DEBUG闯关标记=" + ChallengeGate.isActive());
                    break;
                }
                case "close":
                    QuizOverlay.hide();
                    RestOverlay.hide();
                    break;
                case "state":
                    android.util.Log.i("Guard", "DEBUG状态 休息剩余="
                            + GuardState.restLeftMs(this) / 1000 + "s"
                            + " 本轮剩余=" + GuardState.leftMs(this) / 1000 + "s"
                            + " 摄像头=" + GuardState.camOn(this)
                            + " 无障碍=" + (QuizAccessibilityService.isReady() ? "在线" : "掉线"));
                    break;
                default:
                    break;
            }
        }, 800L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        MainActivityGate.onResume();
        // 2.9.31：从系统设置页返回（内部跳转）→ 配平标记，保持原配置页不撤销
        if (MainActivityGate.isInternalHop()) {
            MainActivityGate.exitInternal();
        }
        // 2.6.2：家长在配置/我的/诊断页时暂停计时，避免到点弹题把当前页盖住
        GuardState.setParentUiPaused(this, true);
        // 2.9.42：家长界面在前台期间持续刷新心跳（每 3 秒一次），
        // 否则 MainActivityGate 的 8 秒新鲜度窗口会把"静置阅读配置"误判成已离开。
        startGateHeartbeat();
        // 2.6.6：真机实测——OTA 覆盖安装后 MIUI 会把 SYSTEM_ALERT_WINDOW 的 appop
        // 重置成 ignore，此时 addView 仍"成功"但窗口 isOnScreen=false，
        // 表现为「该弹题时什么都不弹」且家长查不出原因。这里在窗口就绪后提示。
        warnIfOverlayLost();
        // 2.9.12：**确保计时服务在跑**。
        // 真机反复出现的「突然不弹题了」根因就是它：adb 重装 / MIUI 强杀后
        // GuardService 停止且不会自动回来（BOOT_COMPLETED 收不到），
        // 而 startServiceCompat() 只在「打开开关」「恢复免打扰」时调用，
        // 正常打开 App 不会拉起它 —— 服务不在跑就完全不计时、不弹题。
        // 这里每次回到 App 都检查一次，不在跑就补上（用户态度：「修，别再出现这种」）。
        ensureGuardService();
        // 2.9.31：占位页自愈（含"从系统设置页返回"）。
        // 旧判断 `!entered && tabBar == null` 进过一次后 tabBar 永不为空 → 死页面。
        // 现在用显式 gatePlaceholderShown：只要当前是占位页且未进入家长模式，
        // 回到前台就重新拉口令卡（内部跳转如系统设置页除外）。
        if ((!entered && gatePlaceholderShown)
                || (!entered && !MainActivityGate.isInternalHop())) {
            final android.os.Handler rp = new android.os.Handler(getMainLooper());
            rp.postDelayed(() -> {
                if (!entered && !isFinishing() && !PinGate.isShowing()) {
                    askPin();
                }
            }, 300L);
        }
        // 2.3.3：有新版就在通知栏留一条（6 小时频控，同一版本只提醒一次）
        try {
            Updater.checkQuiet(this, "guard", BuildConfig.VERSION_CODE);
        } catch (Throwable ignored) {
        }
        // 从「有新版本」通知点进来：直接走一次检查（有新版会弹安装对话框）
        if (getIntent() != null && getIntent().getBooleanExtra("ota_open", false)) {
            getIntent().removeExtra("ota_open");
            try {
                Updater.check(this, "guard", BuildConfig.VERSION_CODE, true);
            } catch (Throwable ignored) {
            }
        }
    }

    private void onResumeLegacy() {
        super.onResume();
        if (statusView != null) {
            refresh();
        }
    }

    /**
     * 2.9.69：保存规则。原实现每个字段一个空 catch，输入非法（空/超大数/负号）
     * 就静默忽略 —— 家长以为改了其实没改。现在统一：逐项校验、越界自动纠正、
     * 非法值明确提示并回填写入框，最后给一次总的保存结果。
     */
    private void saveRules() {
        StringBuilder bad = new StringBuilder();
        int wm = readInt(minutesEdit, 1, 600, GuardState.watchMinutes(this), "亮屏分钟", bad);
        int q = readInt(questionsEdit, 1, 10, GuardState.questionsPerRound(this), "答对道数", bad);
        int re = readInt(restEveryEdit, 0, 600, GuardState.restEveryMinutes(this), "休息间隔", bad);
        int rm = readInt(restMinutesEdit, 1, 120, GuardState.restMinutes(this), "休息分钟", bad);
        GuardState.setWatchMinutes(this, wm);
        GuardState.setQuestionsPerRound(this, q);
        GuardState.setRestEveryMinutes(this, re);
        GuardState.setRestMinutes(this, rm);
        if (bad.length() > 0) {
            Toast.makeText(this, bad + "已按合法范围自动纠正", Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 读取一个整数输入并 clamp 到 [lo,hi]。
     * 非法（空/非数字/超长溢出）时回填 fallback，并把说明追加到 bad。
     */
    private int readInt(android.widget.EditText ed, int lo, int hi, int fallback,
                        String label, StringBuilder bad) {
        if (ed == null) {
            return fallback;
        }
        String raw = ed.getText() == null ? "" : ed.getText().toString().trim();
        int v;
        try {
            v = Integer.parseInt(raw);
        } catch (Throwable t) {
            // 空、非数字、超出 int（如 22 位）都会走这里
            ed.setText(String.valueOf(fallback));
            bad.append(label).append("填的不是有效数字；");
            return fallback;
        }
        if (v < lo || v > hi) {
            int fixed = Math.max(lo, Math.min(hi, v));
            ed.setText(String.valueOf(fixed));
            bad.append(label).append("超出 ").append(lo).append("~").append(hi)
                    .append(" 范围；");
            return fixed;
        }
        return v;
    }

    /**
     * 2.9.68：注册对话框。客户自己开通账号，不必找售后。
     * 新账号送 7 天会员试用（服务端 create_account 里设）。
     */
    private void showRegisterDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);

        TextView hint = new TextView(this);
        hint.setText("注册后即可管理规则、远程看护。新用户免费试用 7 天。\n"
                + "如果电视已经出现绑定码，可以一并填上完成绑定。");
        hint.setTextSize(13);
        hint.setTextColor(P_SUB);
        box.addView(hint);

        final EditText userEd = Ui.edit(this, "账号（2-32 个字符）", "", 0);
        userEd.setSingleLine(true);
        box.addView(userEd);

        final EditText pwEd = Ui.edit(this, "密码（至少 6 位）", null, Ui.INPUT_TEXT_PW);
        box.addView(pwEd);

        final EditText codeEd = Ui.edit(this, "电视绑定码（可选，8 位）", "", 0);
        codeEd.setSingleLine(true);
        box.addView(codeEd);

        new AlertDialog.Builder(this)
                .setTitle("注册账号")
                .setView(box)
                .setPositiveButton("注册并登录", (d, w) -> doRegister(
                        userEd.getText().toString().trim(),
                        pwEd.getText().toString().trim(),
                        codeEd.getText().toString().trim()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doRegister(String u, String p, String code) {
        if (u.isEmpty() || p.isEmpty()) {
            Toast.makeText(this, "账号和密码都要填", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "注册中…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String warn = ConfigSync.register(this, u, p, code);
            // register 成功返回 null 或 warning；这里用 token 是否生成判断成功
            boolean ok = ConfigSync.loggedIn(this);
            if (ok) {
                ConfigSync.pull(this);
            }
            final boolean okf = ok;
            final String w = warn;
            runOnUiThread(() -> {
                refresh();
                if (okf) {
                    String msg = "注册成功" + (w == null || w.isEmpty() ? "" : "：" + w);
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "注册失败：" + (w == null ? "未知错误" : w),
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "cfg-register").start();
    }

    /** 账号密码用弹窗填，避免键盘挡住页面上的按钮。 */
    private void showLoginDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);

        TextView hint = new TextView(this);
        hint.setText("用电视端绑定的那个账号登录，规则会自动同步到两端。");
        hint.setTextSize(13);
        hint.setTextColor(P_SUB);
        box.addView(hint);

        final EditText userEd = Ui.edit(this, "账号（手机号 / 邮箱）", ConfigSync.user(this), 0);
        userEd.setSingleLine(true);
        box.addView(userEd);

        final EditText pwEd = Ui.edit(this, "密码", null, Ui.INPUT_TEXT_PW);
        box.addView(pwEd);
        pwEd.setImeOptions(EditorInfo.IME_ACTION_DONE);

        // 4.4.8：不再用 AlertDialog 自带的 positive/negative 按钮。
        // 华为 EMUI / 小米 HyperOS 上，自定义 view 对话框的按钮点击回调会被吞掉
        // （表现为点「登录」弹窗纹丝不动、doLogin 一次都不进）。
        // 改成弹窗内容里的普通按钮，走和页面上其他按钮完全一样的点击链路。
        final AlertDialog[] holder = new AlertDialog[1];
        Runnable submit = () -> {
            String u = userEd.getText().toString().trim();
            String p = pwEd.getText().toString().trim();
            android.util.Log.i("Guard", "login submit clicked u=" + u + " passLen=" + p.length());
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            doLogin(u, p);
        };
        pwEd.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit.run();
                return true;
            }
            return false;
        });

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(14), 0, 0);
        row.addView(Ui.ghost(this, "取消", v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
        }), new LinearLayout.LayoutParams(0, dp(48), 1f));
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        okLp.leftMargin = dp(10);
        row.addView(Ui.primary(this, "登录", v -> submit.run()), okLp);
        box.addView(row);

        holder[0] = new AlertDialog.Builder(this)
                .setTitle("登录账号")
                .setView(box)
                .create();
        holder[0].show();
    }

    private void doLogin(String u, String p) {
        if (u.isEmpty() || p.isEmpty()) {
            Toast.makeText(this, "账号和密码都要填", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "登录中…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String err = ConfigSync.login(this, u, p);
            android.util.Log.i("Guard", "doLogin api -> " + (err == null ? "OK" : ("FAIL " + err)));
            if (err == null) {
                err = ConfigSync.pull(this);
                android.util.Log.i("Guard", "doLogin pull -> " + (err == null ? "OK" : ("FAIL " + err)));
            }
            final String e = err;
            runOnUiThread(() -> {
                refresh();
                Toast.makeText(this, e == null ? "登录成功，配置已同步"
                        : ("失败：" + e), Toast.LENGTH_LONG).show();
            });
        }, "cfg-login").start();
    }

    private void doSyncConfig() {
        if (!ConfigSync.loggedIn(this)) {
            Toast.makeText(this, "先登录账号", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            String err = ConfigSync.pull(this);
            final String e = err;
            runOnUiThread(() -> {
                refresh();
                Toast.makeText(this, e == null ? "已同步：" + ConfigSync.lastSync(this)
                        : ("失败：" + e), Toast.LENGTH_LONG).show();
            });
        }, "cfg-pull").start();
    }

    /** 拉账号下的设备清单并重建卡片。 */
    /**
     * 2.9.57：远程数据（会员功能）—— 显示状态 + 一键开始 7 天试用。
     * 判定在云端（FeatureGate），客户端只负责展示与发起。
     */
    private void onRemoteDataTrial() {
        String r = FeatureGate.reason(FeatureGate.REMOTE_DATA);
        if ("granted".equals(r) || "trial".equals(r)) {
            Toast.makeText(this, FeatureGate.describe(this, FeatureGate.REMOTE_DATA),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (!"not_started".equals(r)) {
            new AlertDialog.Builder(this)
                    .setTitle("远程数据")
                    .setMessage(FeatureGate.describe(this, FeatureGate.REMOTE_DATA)
                            + "\n\n试用已结束，需要开通后才能继续远程查看。"
                            + "请把账号或设备码发给售后开通。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("开启远程数据（免费试用 7 天）")
                .setMessage("不开通也能在本机管控，只是\"不在家时看不到、也停不了\"。\n\n"
                        + "试用期 7 天，到期后需要开通才能继续使用。"
                        + "\n\n判定在服务器，换设备登录同样生效。")
                .setPositiveButton("开始试用", (d, w) -> {
                    Toast.makeText(this, "正在开通…", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        final boolean ok = FeatureGate.startTrial(this, FeatureGate.REMOTE_DATA);
                        runOnUiThread(() -> {
                            Toast.makeText(this, ok ? "已开始 7 天试用" : "开通失败，请检查网络或先登录",
                                    Toast.LENGTH_LONG).show();
                            refreshDevices();
                        });
                    }, "trial").start();
                })
                .setNegativeButton("先不用", null)
                .show();
    }

    /** 刷新远程数据按钮上的状态文案（配合云端结果）。 */
    private void refreshRemoteDataBtn() {
        if (remoteDataBtn == null) {
            return;
        }
        String txt = "远程数据：" + FeatureGate.describe(this, FeatureGate.REMOTE_DATA);
        if ("not_started".equals(FeatureGate.reason(FeatureGate.REMOTE_DATA))) {
            txt = "远程数据 —— 点这里免费试用 7 天";
        }
        remoteDataBtn.setText(txt);
    }

    private void refreshDevices() {
        if (!ConfigSync.loggedIn(this)) {
            if (deviceSummary != null) {
                deviceSummary.setText("登录账号后，可以在这里看和管理家里所有设备。");
                deviceSummary.setTextColor(P_SUB);
            }
            if (deviceBox != null) {
                deviceBox.removeAllViews();
            }
            return;
        }
        if (deviceSummary != null) {
            deviceSummary.setText("正在读取设备…");
            deviceSummary.setTextColor(P_SUB);
        }
        new Thread(() -> {
            final org.json.JSONObject r = RemoteSync.fetchDevices(this);
            runOnUiThread(() -> renderDevices(r));
        }, "devices").start();
    }


    /**
     * 3.9.33：学习与防沉迷设置（赞时长/星级/重练/禁改设置/闯关音乐/讲解朗读/时段控制/界面主题）。
     *
     * <p>历史 bug：这一整块曾写在 {@code renderDevices()} 的电视卡循环里，
     * 于是「账号下 0 台电视」的家长根本看不到这些设置（和榜单 Switch 同一个坑）。
     * 现在抽成独立方法，由 buildUi 无条件调用。
     */
    private void addSettingsSection(LinearLayout card) {
        // ── 3.9.2：赞时长模式开关 ────────────────────────
        // StudyOnTV 的核心正反馈：答对赚时间，而不是"做完题还是只有 45 分钟"。
        // 默认关（老用户行为不变），开后余额独立计算，答题时间不扣。
        {
            Switch earnSw = new Switch(this);
            earnSw.setText("赞时长模式（答对赚时间）");
            earnSw.setTextSize(14);
            earnSw.setChecked(GuardState.earnMode(this));
            earnSw.setOnCheckedChangeListener((b, on) -> {
                GuardState.setEarnMode(this, on);
                if (!on) {
                    Toast.makeText(this, "已切回固定时长模式", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "已开启：答对题目往余额里加时间，每日上限 "
                            + GuardState.earnCapMin(this) + " 分钟", Toast.LENGTH_LONG).show();
                }
                refresh();
            });
            earnSw.setPadding(0, dp(6), 0, dp(2));
            card.addView(earnSw);

            TextView earnHint = new TextView(this);
            earnHint.setText("开启后：答题闯关不扣时间，答对按星级加时间"
                    + "（默认 1 星 1 分钟 / 2 星 3 分钟 / 3 星 5 分钟），"
                    + "余额用完才锁定。每日赚得上限可设 0 = 不限。");
            earnHint.setTextSize(12);
            earnHint.setTextColor(P_SUB);
            earnHint.setPadding(0, 0, 0, dp(8));
            card.addView(earnHint);

            LinearLayout capRow = new LinearLayout(this);
            capRow.setOrientation(LinearLayout.HORIZONTAL);
            capRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView capLabel = new TextView(this);
            capLabel.setText("每日赚得上限（分钟，0=不限）");
            capLabel.setTextSize(13);
            capLabel.setTextColor(Ui.INK);
            capLabel.setPadding(0, dp(4), dp(10), dp(4));
            capRow.addView(capLabel);
            EditText capEdit = new EditText(this);
            capEdit.setText(String.valueOf(GuardState.earnCapMin(this)));
            capEdit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            capEdit.setTextSize(13);
            capEdit.setSingleLine(true);
            capEdit.setPadding(dp(8), dp(4), dp(8), dp(4));
            capRow.addView(capEdit);
            capRow.addView(smallBtn("保存上限", () -> {
                int v = 0;
                try {
                    v = Integer.parseInt(capEdit.getText().toString().trim());
                } catch (Exception e) {
                    v = 0;
                }
                GuardState.setEarnCapMin(this, v);
                Toast.makeText(this, "上限已设为 " + (v <= 0 ? "不限" : v + " 分钟"),
                        Toast.LENGTH_SHORT).show();
            }));
            card.addView(capRow);

            // 3.9.3：星级差异化奖励 —— 1/2/3 星各值多少分钟（支持一位小数）
            TextView starHint = new TextView(this);
            starHint.setText("答得越准给得越多：3 星那局又快又准，1 星是磕磕绊绊蒙对的。");
            starHint.setTextSize(12);
            starHint.setTextColor(Ui.INK);
            starHint.setPadding(0, dp(6), 0, dp(2));
            card.addView(starHint);

            EditText[] starEdits = new EditText[3];
            String[] starNames = {"1 星", "2 星", "3 星"};
            for (int si = 1; si <= 3; si++) {
                LinearLayout starRow = new LinearLayout(this);
                starRow.setOrientation(LinearLayout.HORIZONTAL);
                starRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
                TextView starLabel = new TextView(this);
                starLabel.setText(starNames[si - 1] + " 值多少分钟");
                starLabel.setTextSize(13);
                starLabel.setTextColor(Ui.INK);
                starLabel.setPadding(0, dp(4), dp(10), dp(4));
                starRow.addView(starLabel);
                EditText starEdit = new EditText(this);
                int tenths = GuardState.earnStarTenths(this, si);
                starEdit.setText(String.format(java.util.Locale.US, "%.1f", tenths / 10.0));
                starEdit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                        | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
                starEdit.setTextSize(13);
                starEdit.setSingleLine(true);
                starEdit.setPadding(dp(8), dp(4), dp(8), dp(4));
                starRow.addView(starEdit);
                starEdits[si - 1] = starEdit;
                card.addView(starRow);
            }
            card.addView(smallBtn("保存星级奖励", () -> {
                for (int si = 1; si <= 3; si++) {
                    double v = 0;
                    try {
                        v = Double.parseDouble(
                                starEdits[si - 1].getText().toString().trim());
                    } catch (Exception e) {
                        continue;
                    }
                    int tenths = (int) Math.round(Math.max(0, v) * 10);
                    GuardState.setEarnStarTenths(this, si, tenths);
                }
                Toast.makeText(this,
                        "已保存：" + fmtStarRewardText(this), Toast.LENGTH_SHORT).show();
            }));

            // 3.9.6：答错立即重练（StudyOnTV 借鉴项）——答错不直接翻页，
            // 换个选项顺序把同一题再问一遍，直到答对（最多 3 次）。
            {
                Switch retrySw = new Switch(this);
                retrySw.setText("答错立即重练（同题换个顺序再做）");
                retrySw.setTextSize(14);
                retrySw.setChecked(GuardState.retryOnWrong(this));
                retrySw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setRetryOnWrong(this, on);
                    Toast.makeText(this, on ? "已开启：答错会换个选项顺序重来，直到答对"
                            : "已关闭：答错按原节奏直接进入下一题", Toast.LENGTH_SHORT).show();
                });
                retrySw.setPadding(0, dp(6), 0, dp(8));
                card.addView(retrySw);
            }

            // Phase3：答错自动跳过（与 retryOnWrong 独立，默认开）
            {
                Switch autoSw = new Switch(this);
                autoSw.setText("答错自动跳过，换一题继续（不卡同题）");
                autoSw.setTextSize(14);
                autoSw.setChecked(GuardState.autoSkipWrong(this));
                autoSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setAutoSkipWrong(this, on);
                    Toast.makeText(this, on ? "已开启：答错直接下一题，不卡"
                            : "已关闭：答错会留在当前题，直到答对或超时", Toast.LENGTH_SHORT).show();
                });
                autoSw.setPadding(0, dp(6), 0, dp(8));
                card.addView(autoSw);
            }

            // 3.9.7：锁定时禁止改系统设置（StudyOnTV 借鉴项）——
            // 锁定态下孩子溜进设置关权限/卸载时，无障碍服务自动踢回桌面。
            {
                Switch blockSw = new Switch(this);
                blockSw.setText("锁定时禁止改系统设置（防关权限/卸载）");
                blockSw.setTextSize(14);
                blockSw.setChecked(GuardState.blockSettingsWhenLocked(this));
                blockSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setBlockSettingsWhenLocked(this, on);
                    Toast.makeText(this, on ? "已开启：锁定时间进设置会自动退出"
                                    : "已关闭：锁定时间也能进系统设置",
                            Toast.LENGTH_SHORT).show();
                });
                blockSw.setPadding(0, dp(6), 0, dp(8));
                card.addView(blockSw);
            }

            // 3.9.18：闯关背景音乐 + 答对/答错音效（孩子提议，像消消乐）。
            // 默认开，尊重系统静音，家长可一键关。
            {
                Switch musicSw = new Switch(this);
                musicSw.setText("闯关音乐（背景音乐+答对答错音效）");
                musicSw.setTextSize(14);
                musicSw.setChecked(GuardState.challengeMusic(this));
                musicSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setChallengeMusic(this, on);
                    Toast.makeText(this, on ? "已开启：闯关时有背景音乐和答对/答错音效"
                                    : "已关闭：闯关静音，只保留震动与文字反馈",
                            Toast.LENGTH_SHORT).show();
                });
                musicSw.setPadding(0, dp(6), 0, dp(8));
                card.addView(musicSw);
            }

            // 6篇文章借鉴A：分步讲解朗读（给识字少的孩子念讲解，系统TTS+降级）
            {
                Switch ttsSw = new Switch(this);
                ttsSw.setText("讲解朗读（念出错题的分步讲解）");
                ttsSw.setTextSize(14);
                ttsSw.setChecked(GuardState.explainTts(this));
                ttsSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setExplainTts(this, on);
                    Toast.makeText(this, on ? "已开启：答错后讲解可点🔊朗读"
                                    : "已关闭：讲解只显示文字",
                            Toast.LENGTH_SHORT).show();
                });
                ttsSw.setPadding(0, dp(6), 0, dp(8));
                card.addView(ttsSw);
            }

            // 界面主题：白色弹窗夜里太晃眼，允许按时间/系统自动切换或用家长指定
            {
                TextView themeTitle = Ui.title(this, "界面主题（弹窗不会白得晃眼）");
                themeTitle.setPadding(0, dp(10), 0, dp(4));
                card.addView(themeTitle);

                final int curMode = ThemeKit.mode(this);
                final String[] names = {"自动（白天浅色、夜间深色）", "始终浅色（白天）", "始终深色（夜间）"};
                final RadioGroup tg = new RadioGroup(this);
                tg.setOrientation(RadioGroup.VERTICAL);
                for (int k = 0; k < names.length; k++) {
                    RadioButton rb = new RadioButton(this);
                    rb.setId(100 + k);
                    rb.setText(names[k]);
                    rb.setTextSize(14);
                    rb.setChecked(k == curMode);
                    final int m = k;
                    rb.setOnClickListener(v -> {
                        ThemeKit.setMode(this, m);
                        Toast.makeText(this, "已切换：" + names[m] + "，重开应用后完全生效",
                                Toast.LENGTH_SHORT).show();
                        buildUi();
                    });
                    tg.addView(rb);
                }
                card.addView(tg);

                TextView themeNote = Ui.note(this,
                        "当前：" + (ThemeKit.isNight(this) ? "夜间深色" : "白天浅色")
                                + "（19:30–06:30 自动视为夜间）");
                themeNote.setPadding(0, dp(2), 0, dp(8));
                card.addView(themeNote);
            }

            addWindowLimitCard(card);
            addScheduleCard(card);
        }
    }

    /** 4.3.0：滚动窗口观看时长限制（X 小时内最多看 M 分钟，超出硬锁，家长可 PIN 放行）。 */
    private void addWindowLimitCard(LinearLayout card) {
        card.addView(Ui.title(this, "观看时长窗口（滚动限制）"));
        TextView hint = new TextView(this);
        hint.setText("最近 X 小时里累计观看不能超过 M 分钟，超了就先锁住，" +
                "等最早那段时间过去、累计降下来就能继续看（不用答题）。");
        hint.setTextSize(12);
        hint.setTextColor(P_SUB);
        hint.setPadding(0, 0, 0, dp(8));
        card.addView(hint);

        Switch sw = new Switch(this);
        sw.setText("启用观看时长窗口限制");
        sw.setTextSize(14);
        sw.setChecked(GuardState.windowLimitOn(this));
        card.addView(sw);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        final EditText hoursEt = new EditText(this);
        hoursEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        hoursEt.setText(String.valueOf(GuardState.windowHours(this)));
        hoursEt.setTextSize(14);
        hoursEt.setWidth(dp(72));
        hoursEt.setGravity(android.view.Gravity.CENTER);
        final EditText minsEt = new EditText(this);
        minsEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        minsEt.setText(String.valueOf(GuardState.windowMinutes(this)));
        minsEt.setTextSize(14);
        minsEt.setWidth(dp(72));
        minsEt.setGravity(android.view.Gravity.CENTER);
        TextView h1 = Ui.note(this, "小时");
        TextView h2 = Ui.note(this, "分钟内最多看");
        TextView h3 = Ui.note(this, "分钟");
        row.addView(hoursEt); row.addView(h1); row.addView(minsEt);
        row.addView(h2); row.addView(h3);
        card.addView(row);

        Button save = Ui.primary(this, "保存窗口设置", v -> {
            try {
                int h = Integer.parseInt(hoursEt.getText().toString().trim());
                int m = Integer.parseInt(minsEt.getText().toString().trim());
                GuardState.setWindowHours(this, h);
                GuardState.setWindowMinutes(this, m);
                GuardState.setWindowLimitOn(this, sw.isChecked());
                Toast.makeText(this, "已保存：" + GuardState.windowHours(this) + " 小时内最多 "
                        + GuardState.windowMinutes(this) + " 分钟", Toast.LENGTH_SHORT).show();
            } catch (NumberFormatException e) {
                Toast.makeText(this, "请填数字", Toast.LENGTH_SHORT).show();
            }
        });
        save.setPadding(0, dp(4), 0, dp(4));
        card.addView(save);

        long used = GuardState.windowUsedMs(this);
        int usedMin = (int) (used / 60_000L);
        TextView status = Ui.note(this, "最近 " + GuardState.windowHours(this) + " 小时已看 "
                + usedMin + " / " + GuardState.windowMinutes(this) + " 分钟"
                + (GuardState.windowExceeded(this)
                        ? "（已超限，孩子端已锁住）"
                        : (GuardState.windowReleaseActive(this) ? "（家长临时放行中）" : "")));
        status.setPadding(0, dp(2), 0, dp(10));
        card.addView(status);
    }

    private void renderDevices(org.json.JSONObject r) {
        if (deviceBox == null || deviceSummary == null) {
            return;
        }
        deviceBox.removeAllViews();
        if (r == null || !r.optBoolean("ok")) {
            deviceSummary.setText("读取失败，检查网络或重新登录");
            deviceSummary.setTextColor(Ui.BAD_TXT);
            return;
        }
        org.json.JSONObject sub = r.optJSONObject("subscription");
        boolean paid = sub != null && sub.optBoolean("allowed");
        org.json.JSONArray devs = r.optJSONArray("devices");
        int tvCount = devs == null ? 0 : devs.length();

        // 2.9.57：区分「订阅到期」与「远程数据功能未开通」——
        // 家长看到"续费"和"开通功能"是两件不同的事，不能混成一句话。
        String need = sub == null ? "" : sub.optString("need", "");
        String why;
        if (paid) {
            why = "";
        } else if ("remote_data".equals(need)) {
            why = "远程数据功能未开通（会员功能，可免费试用 7 天）";
        } else {
            why = "订阅未开通（" + (sub == null ? "" : sub.optString("notice", "")) + "）";
        }
        deviceSummary.setText(paid
                ? "账号下 " + tvCount + " 台电视 · 远程管控可用"
                : "账号下 " + tvCount + " 台电视 · " + why);
        deviceSummary.setTextColor(paid ? Ui.GOOD_TXT : Ui.BAD_TXT);
        refreshRemoteDataBtn();      // 2.9.57：同步会员功能状态

        // 电视卡片
        for (int i = 0; i < tvCount; i++) {
            org.json.JSONObject d = devs.optJSONObject(i);
            if (d == null) {
                continue;
            }
            String id = d.optString("id", "");
            boolean online = d.optBoolean("online");
            org.json.JSONObject st = d.optJSONObject("status");
            org.json.JSONObject gate = st == null ? null : st.optJSONObject("gate");
            org.json.JSONObject today = st == null ? null : st.optJSONObject("today");

            LinearLayout card = Ui.card(this);
            // 顶部色条：在线绿、离线灰
            View bar = new View(this);
            bar.setBackground(Ui.round(online ? Ui.GREEN : Ui.SUB, 0, this));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
            bar.setLayoutParams(blp);
            card.addView(bar);

            TextView title = new TextView(this);
            title.setText((online ? "● " : "○ ") + "电视 " + id.substring(0, Math.min(8, id.length()))
                    + (online ? "　在线" : "　离线"));
            title.setTextSize(15);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(online ? Ui.GOOD_TXT : P_SUB);
            card.addView(title);

            TextView info = new TextView(this);
            // 3.9.2：挣时长模式下文案与规则说明都跟着变，避免家长以为没生效
            boolean earn = GuardState.earnMode(this);
            long leftMin = GuardState.quotaLeftMs(this) / 60000;
            String infoText;
            if (earn) {
                infoText = "今天已用 " + (today == null ? 0 : today.optInt("watched_minutes"))
                        + " 分钟 · 答题 " + (today == null ? 0 : today.optInt("answered")) + " 道"
                        + "　赚到的余额 " + leftMin + " 分钟"
                        + "　奖励：" + fmtStarRewardText(this);
            } else {
                infoText = "今天 " + (today == null ? 0 : today.optInt("watched_minutes"))
                        + " 分钟 · 答题 " + (today == null ? 0 : today.optInt("answered")) + " 道"
                        + "　规则：看满 " + (gate == null ? "-" : gate.optString("watch_minutes"))
                        + " 分钟答 " + (gate == null ? "-" : gate.optString("questions_per_round")) + " 道";
            }
            info.setText(infoText);
            info.setTextSize(13);
            info.setTextColor(P_SUB);
            info.setPadding(0, dp(4), 0, dp(8));
            card.addView(info);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            // 2.9.69：文案说清"1 小时内不弹题"，并在发命令后给反馈
            row.addView(smallBtn("暂停 1 小时", () ->
                    sendCmdAsync(id, "pause", 60, "已暂停 1 小时，期间不弹题")));
            row.addView(smallBtn("放行", () ->
                    sendCmdAsync(id, "release", 0, "已放行，孩子可以继续使用")));
            row.addView(smallBtn("强制休息", () ->
                    sendCmdAsync(id, "force_rest", 15, "已下发强制休息 15 分钟")));
            card.addView(row);
            deviceBox.addView(card);
        }

        // 本机卡片
        org.json.JSONObject ph = r.optJSONObject("phone");
        if (ph != null) {
            TextView self = new TextView(this);
            self.setText("手机（本机）　今天 " + ph.optInt("today_minutes") + " 分钟 · 答题 "
                    + ph.optInt("rounds_today") + " 轮 · 待补 " + ph.optInt("game_debt") + " 道");
            self.setTextSize(13);
            self.setTextColor(P_SUB);
            self.setPadding(0, dp(4), 0, dp(8));
            deviceBox.addView(self);
        }
        if (tvCount == 0) {
            TextView tip = new TextView(this);
            tip.setText("还没有绑定电视。在电视「家长设置」页顶部拿绑定码，用网页 /bind 绑定。");
            tip.setTextSize(13);
            tip.setTextColor(P_SUB);
            deviceBox.addView(tip);
        }
    }

    /**
     * 3.9.4：时段控制设置 —— 一星期 × 48 格的网格。
     *
     * <p>交互取舍：336 个格子逐个点太累，所以每格只有 12dp 宽（一行 48 格刚好铺满），
     * 顶部给整行开关（点「一 / 二 …」列头整列切换），再加两个最常用模板
     * （睡觉时间、上学日）一键铺好，家长基本只用点模板。
     */
    private void addScheduleCard(LinearLayout card) {
        card.addView(Ui.title(this, "时段控制"));
        TextView hint = new TextView(this);
        hint.setText("画出「可以用手机」的时间。灰格 = 不许用，点了就锁屏提醒休息。"
                + "不做任何设置 = 全天可用。");
        hint.setTextSize(12);
        hint.setTextColor(P_SUB);
        hint.setPadding(0, 0, 0, dp(8));
        card.addView(hint);

        Switch sw = new Switch(this);
        sw.setText("启用时段控制");
        sw.setTextSize(14);
        sw.setChecked(GuardState.scheduleOn(this));
        card.addView(sw);

        // 模式选择（三档语义，Phase2 新增 MODE_LOCK_IN）
        android.widget.RadioGroup rg = new android.widget.RadioGroup(this);
        rg.setOrientation(android.widget.RadioGroup.VERTICAL);
        android.widget.RadioButton rbLock = new android.widget.RadioButton(this);
        rbLock.setText("允许时段外：锁定，不许用（睡觉/上课时间用这个）");
        rbLock.setTextSize(13);
        rbLock.setId(1001);
        android.widget.RadioButton rbFree = new android.widget.RadioButton(this);
        rbFree.setText("允许时段外：自由看，不锁");
        rbFree.setTextSize(13);
        rbFree.setId(1002);
        android.widget.RadioButton rbLockIn = new android.widget.RadioButton(this);
        rbLockIn.setText("仅时段内需答题锁（推荐）——时段外完全不锁");
        rbLockIn.setTextSize(13);
        rbLockIn.setId(1003);
        rg.addView(rbLock);
        rg.addView(rbFree);
        rg.addView(rbLockIn);
        int sm = GuardState.scheduleMode(this);
        rg.check(sm == GuardState.MODE_FREE_OUT ? 1002
                : sm == GuardState.MODE_LOCK_IN ? 1003 : 1001);
        card.addView(rg);

        // 网格
        final int cellW = dp(12);
        final int cellH = dp(16);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        grid.setPadding(0, dp(10), 0, dp(6));

        // 左侧行标签
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        String[] dayNames = {"日", "一", "二", "三", "四", "五", "六"};
        for (int d = 0; d < 7; d++) {
            TextView t = new TextView(this);
            t.setText(dayNames[d]);
            t.setTextSize(11);
            t.setTextColor(Ui.INK);
            t.setHeight(cellH);
            t.setGravity(android.view.Gravity.CENTER_VERTICAL);
            labels.addView(t);
        }
        grid.addView(labels);

        final View[][] cells = new View[7][48];
        for (int d = 0; d < 7; d++) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            for (int sl = 0; sl < 48; sl++) {
                View v = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cellW, cellH);
                lp.setMargins(1, 1, 1, 1);
                v.setLayoutParams(lp);
                v.setBackgroundColor(GuardState.slotAllowed(this, d, sl)
                        ? Ui.SOFT : Ui.SOFT_LINE);
                final int fd = d;
                final int fs = sl;
                v.setOnClickListener(x -> {
                    boolean nowOn = GuardState.slotAllowed(this, fd, fs);
                    GuardState.setSlot(this, fd, fs, !nowOn);
                    v.setBackgroundColor(!nowOn ? Ui.SOFT : Ui.SOFT_LINE);
                });
                cells[d][sl] = v;
                col.addView(v);
            }
            grid.addView(col);
        }
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(grid);
        card.addView(hs);

        // 模板 + 整行开关
        final Runnable refreshGrid = () -> {
            for (int d = 0; d < 7; d++) {
                for (int sl = 0; sl < 48; sl++) {
                    cells[d][sl].setBackgroundColor(GuardState.slotAllowed(this, d, sl)
                            ? Ui.SOFT : Ui.SOFT_LINE);
                }
            }
        };
        LinearLayout tplRow = new LinearLayout(this);
        tplRow.setOrientation(LinearLayout.HORIZONTAL);
        tplRow.setPadding(0, dp(8), 0, dp(4));
        tplRow.addView(smallBtn("睡觉时间 22-6:30", () -> {
            GuardState.applySleepTemplate(this);
            refreshGrid.run();
            Toast.makeText(this, "已设为 22:00–06:30 不可用", Toast.LENGTH_SHORT).show();
        }));
        tplRow.addView(smallBtn("上学日 7-21:30", () -> {
            GuardState.applySchoolTemplate(this);
            refreshGrid.run();
            Toast.makeText(this, "上学日 07:00–21:30 可用，周末放开", Toast.LENGTH_SHORT).show();
        }));
        card.addView(tplRow);

        LinearLayout dayRow = new LinearLayout(this);
        dayRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int d = 0; d < 7; d++) {
            final int fd = d;
            Button b = Ui.chip(this, dayNames[d], false, null);
            b.setTextSize(12);
            b.setOnClickListener(x -> {
                // 整列切换：当前列哪怕有一格允许就全禁，全禁则全放开
                boolean anyOn = false;
                for (int sl = 0; sl < 48; sl++) {
                    if (GuardState.slotAllowed(this, fd, sl)) {
                        anyOn = true;
                        break;
                    }
                }
                GuardState.setDaySlots(this, fd, !anyOn);
                refreshGrid.run();
                Toast.makeText(this, "周" + dayNames[fd] + (anyOn ? " 整天禁用" : " 全天放开"),
                        Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            lp.setMargins(1, 0, 1, 0);
            b.setLayoutParams(lp);
            dayRow.addView(b);
        }
        card.addView(dayRow);

        // ---------- 节假日 ----------
        LinearLayout holiBox = new LinearLayout(this);
        holiBox.setOrientation(LinearLayout.VERTICAL);
        holiBox.setPadding(0, dp(10), 0, 0);

        TextView holiTitle = new TextView(this);
        holiTitle.setText("节假日与调休");
        holiTitle.setTextSize(15);
        holiTitle.setTextColor(Ui.INK);
        holiBox.addView(holiTitle);

        TextView holiHint = new TextView(this);
        holiHint.setText("放假的日子按周末规则走，调休上班的周六按上学日走。"
                + "不用联网，下面是本地表，可以自己加（寒暑假记得填上）。");
        holiHint.setTextSize(12);
        holiHint.setTextColor(P_SUB);
        holiHint.setPadding(0, dp(2), 0, dp(6));
        holiBox.addView(holiHint);

        Switch swHoliday = new Switch(this);
        swHoliday.setText("节假日按周末规则");
        swHoliday.setTextSize(14);
        swHoliday.setChecked(GuardState.holidayAsWeekend(this));
        holiBox.addView(swHoliday);

        EditText holiEdit = new EditText(this);
        holiEdit.setTextSize(12);
        holiEdit.setHint("放假日期，如 2026-10-01,2026-10-02");
        holiEdit.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        holiEdit.setMinLines(2);
        holiEdit.setMaxLines(4);
        holiEdit.setText(GuardState.holidayDaysRaw(this));
        holiBox.addView(holiEdit);

        EditText workEdit = new EditText(this);
        workEdit.setTextSize(12);
        workEdit.setHint("调休上班日，如 2026-10-10");
        workEdit.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        workEdit.setText(GuardState.workdaysRaw(this));
        holiBox.addView(workEdit);

        TextView holiStatus = new TextView(this);
        holiStatus.setTextSize(12);
        holiStatus.setTextColor(Ui.GOOD_TXT);
        holiStatus.setPadding(0, dp(4), 0, dp(2));
        holiStatus.setText("今天：" + (GuardState.isMakeupWorkday(this) ? "调休上班日（按上学日）"
                : GuardState.isHolidayToday(this) ? "节假日（按周末）" : "普通日子"));
        holiBox.addView(holiStatus);

        LinearLayout holiRow = new LinearLayout(this);
        holiRow.setOrientation(LinearLayout.HORIZONTAL);
        int thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        holiRow.addView(smallBtn("按 " + thisYear + " 年填好", () -> {
            GuardState.fillHolidayTable(this, thisYear);
            holiEdit.setText(GuardState.holidayDaysRaw(this));
            workEdit.setText(GuardState.workdaysRaw(this));
            Toast.makeText(this, "已填入 " + thisYear + " 年节假日（" 
                    + GuardState.holidayDaysRaw(this).split(",").length + " 天）",
                    Toast.LENGTH_SHORT).show();
        }));
        holiRow.addView(smallBtn("保存节假日", () -> {
            GuardState.setHolidayAsWeekend(this, swHoliday.isChecked());
            GuardState.setHolidayDaysRaw(this, holiEdit.getText().toString());
            GuardState.setWorkdaysRaw(this, workEdit.getText().toString());
            holiEdit.setText(GuardState.holidayDaysRaw(this));
            workEdit.setText(GuardState.workdaysRaw(this));
            holiStatus.setText("今天：" + (GuardState.isMakeupWorkday(this) ? "调休上班日（按上学日）"
                    : GuardState.isHolidayToday(this) ? "节假日（按周末）" : "普通日子"));
            Toast.makeText(this, "节假日表已保存", Toast.LENGTH_SHORT).show();
        }));
        holiBox.addView(holiRow);
        card.addView(holiBox);

        card.addView(smallBtn("保存时段设置", () -> {
            GuardState.setScheduleOn(this, sw.isChecked());
            int checkedId = rg.getCheckedRadioButtonId();
            int mode = checkedId == 1002 ? GuardState.MODE_FREE_OUT
                    : checkedId == 1003 ? GuardState.MODE_LOCK_IN
                    : GuardState.MODE_LOCK_OUT;
            GuardState.setScheduleMode(this, mode);
            String modeName = mode == GuardState.MODE_FREE_OUT ? "时段外自由看"
                    : mode == GuardState.MODE_LOCK_IN ? "仅时段内需答题"
                    : "时段外锁定";
            String msg = sw.isChecked()
                    ? "时段控制已开启（" + modeName + "）"
                    : "时段控制已关闭，全天可用";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }));
    }

    private Button smallBtn(String text, Runnable onClick) {
        Button b = Ui.chip(this, text, false, null);
        b.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        lp.rightMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * 2.9.69：带自定义成功提示的版本。
     * 原来的成功提示写死"已下发，设备最多 30 秒内执行"，
     * 对"暂停 1 小时"这类操作没有说明效果，家长不知道是否生效。
     */
    private void sendCmdAsync(String device, String op, int minutes, String doneMsg) {
        new Thread(() -> {
            org.json.JSONObject args = new org.json.JSONObject();
            try {
                if (minutes > 0) {
                    args.put("minutes", minutes);
                }
            } catch (Throwable ignored) {
            }
            final String err = RemoteSync.sendCmd(this, device, op, args);
            runOnUiThread(() -> {
                Toast.makeText(this, err == null ? doneMsg
                        : ("失败：" + err), Toast.LENGTH_LONG).show();
                refreshDevices();
            });
        }, "cmd").start();
    }

    /** 本地改了规则就推回云端，电视那边随即收到。 */
    private void pushConfigAsync() {
        if (!ConfigSync.loggedIn(this)) {
            return;
        }
        new Thread(() -> {
            String err = ConfigSync.push(this, ConfigSync.localPatch(this));
            if (err != null) {
                android.util.Log.w("Guard", "配置回写失败: " + err);
            }
        }, "cfg-push").start();
    }

    private void saveGameRule() {
        try {
            GuardState.setGameMinutesPer(this,
                    Integer.parseInt(gameMinEdit.getText().toString().trim()));
        } catch (NumberFormatException ignored) {
        }
        try {
            GuardState.setGameQuestionsPer(this,
                    Integer.parseInt(gameQEdit.getText().toString().trim()));
        } catch (NumberFormatException ignored) {
        }
    }

    /** 科目多选：和电视端一致，不选 = 不限。 */
    private void addSubjectRow(LinearLayout root) {
        TextView label = new TextView(this);
        label.setText("出题科目（不选 = 不限）");
        label.setTextSize(13);
        label.setTextColor(P_SUB);
        label.setPadding(0, dp(10), 0, dp(4));
        root.addView(label);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        subjectBtns = new Button[SUBJECTS.length];
        for (int i = 0; i < SUBJECTS.length; i++) {
            final String sub = SUBJECTS[i];
            subjectBtns[i] = Ui.chip(this, sub, false, v -> {
                java.util.Set<String> cur = GuardState.subjects(this);
                if (!cur.remove(sub)) {
                    cur.add(sub);
                }
                GuardState.setSubjects(this, cur);
                QuestionBank.setSubjects(cur);
                pushConfigAsync();
                refresh();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            lp.rightMargin = dp(4);
            subjectBtns[i].setLayoutParams(lp);
            row.addView(subjectBtns[i]);
        }
        root.addView(row);
    }

    /** 年级选择：和电视端一致，一到六年级。 */
    private void addGradeRow(LinearLayout root) {
        TextView label = new TextView(this);
        label.setText("出题年级");
        label.setTextSize(13);
        label.setTextColor(P_SUB);
        label.setPadding(0, dp(8), 0, dp(4));
        root.addView(label);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        gradeBtns = new Button[GRADES.length];
        for (int i = 0; i < GRADES.length; i++) {
            final String g = GRADES[i];
            gradeBtns[i] = Ui.chip(this, g.replace("年级", ""), false, v -> {
                GuardState.setGrade(this, g);
                QuestionBank.setAppContext(this);
                QuestionBank.setGrade(g);
                pushConfigAsync();
                refresh();
                Toast.makeText(this, "出题年级：" + g, Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            lp.rightMargin = dp(4);
            gradeBtns[i].setLayoutParams(lp);
            row.addView(gradeBtns[i]);
        }
        root.addView(row);
    }

    private void refresh() {
        boolean on = GuardState.enabled(this);
        long used = GuardState.usedMs(this);
        long left = GuardState.leftMs(this);
        long restLeft = GuardState.restLeftMs(this);
        statusView.setText(String.format(Locale.US,
                "%s\n今日已用：%d 分钟　·　今日答题：%d 轮\n"
                        + "本轮还剩：%d 分 %02d 秒\n"
                        + "下次休息：%s\n规则：亮屏 %d 分钟弹题 · 答对 %d 道",
                on ? "● 运行中" : "○ 未开启",
                GuardState.todayMs(this) / 60000L,
                GuardState.todayAnswered(this),
                left / 60000L, (left % 60000L) / 1000L,
                restLeft < 0 ? "不休息"
                        : String.format(Locale.US, "%d 分 %02d 秒后",
                        restLeft / 60000L, (restLeft % 60000L) / 1000L),
                GuardState.watchMinutes(this),
                GuardState.questionsPerRound(this)));

        // 2.9.68：儿童闯关入口。2.9.69 修复：refresh() 会被大量路径调用，
        // 原来每次都 addView 一个按钮 → 点几下就堆十几个，页面越来越长。
        page = TabBar.TAB_DATA;
        if (kidsEntryBtn == null) {
            kidsEntryBtn = Ui.primary(this, "🚀 儿童闯关乐园（答题闯关 + 排行榜）",
                    v -> startActivity(new Intent(MainActivity.this, KidsHomeActivity.class)));
        }
        if (kidsEntryBtn.getParent() != null) {
            ((android.view.ViewGroup) kidsEntryBtn.getParent()).removeView(kidsEntryBtn);
        }
        box().addView(kidsEntryBtn);

        // ── 顶部状态卡：结论先行，其余压成一行 ──
        boolean pausedHero = GuardState.paused(this);
        long leftSafe = Math.max(0L, left);
        if (statusPill != null) {
            statusPill.setText(!on ? "已关闭" : (pausedHero ? "免打扰" : "守护中"));
            statusPill.setBackground(Ui.round(
                    !on ? Ui.SUB : (pausedHero ? Ui.ORANGE_DEEP : Ui.PRIMARY), 14, this));
        }
        // 2.9.54：主数字改成「本轮还剩」—— 家长 5 秒内要回答的是
        // "孩子还能玩多久"，而不是一个只增不减的累计值（UX 审查指出）。
        // 进度条方向与主数字保持一致（都是剩余）。
        if (heroBig != null) {
            heroBig.setText(String.format(Locale.US, "本轮还剩 %d:%02d",
                    leftSafe / 60000L, (leftSafe % 60000L) / 1000L));
        }
        if (heroSub != null) {
            heroSub.setText("今日已用 " + (GuardState.todayMs(this) / 60000L) + " 分钟"
                    + "　·　今日答题 " + GuardState.todayAnswered(this) + " 轮"
                    + "\n" + (restLeft < 0 ? "不作息提醒"
                    : "约 " + (restLeft / 60000L) + " 分 "
                    + String.format(Locale.US, "%02d", (restLeft % 60000L) / 1000L)
                    + " 秒后强制休息"));
        }
        if (heroFill != null) {
            long span = Math.max(60_000L, GuardState.watchMinutes(this) * 60_000L);
            float frac = leftSafe <= 0 ? 0f : Math.min(1f, leftSafe / (float) span);
            heroFill.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.02f, frac)));
        }

        // 2.6.7：不能只看 canDrawOverlays —— MIUI 在 appop=ignore 时它仍可能返回 true，
        // 而窗口实际不可见（正是「该弹不弹」的根因）。两个条件都要满足。
        boolean overlay = Settings.canDrawOverlays(this) && overlayAppOpAllowed();
        boolean usage = GameWatcher.hasPermission(this);
        // 2.2.10：两项一起显示。原来只报悬浮窗，家长看到「✓」就以为装好了，
        // 实际没有「使用情况访问」时根本无法统计时长/判断在看什么——等于白装。
        permView.setText((overlay ? "✓ 悬浮窗权限已允许（能弹答题页）"
                        : "✗ 悬浮窗权限未允许（弹不出答题页，必须开）")
                + "\n"
                + (usage ? "✓ 使用情况访问已允许（能判断孩子在看什么、累计多久）"
                        : "✗ 使用情况访问未允许（统计不到时长，等于没管控，必须开）"));
        permView.setTextColor(overlay && usage ? Ui.GOOD_TXT : Ui.BAD_TXT);
        renderSelfCheck();
        renderAbout();

        // 2.6.4：这里只该看「家长主动设的免打扰」，不能用 GuardState.paused()
        // ——后者 2.6.2 起还包含 parentUiPaused（家长界面在前台自动暂停），
        // 于是配置页里会一直显示「免打扰中，还剩 0 分钟」，把家长看糊涂。
        long pausedUntil = GuardState.pausedUntil(this);
        int pausedLeft = GuardState.pausedLeftMinutes(this);
        boolean paused = pausedUntil > GuardState.now() && pausedLeft > 0;
        pauseBtn.setText(paused
                ? "免打扰中，还剩 " + pausedLeft + " 分钟（点这里关闭）"
                : "开启免打扰");

        // 开关按钮：开启态用橙色警示（可关闭），关闭态用蓝色 CTA（可开启）
        if (toggleBtn != null) {
            // 2.9.69：原用 Ui.ORANGE(#FFB15C)+白字只有 1.80:1，改用深橙（白字 4.6:1）
            toggleBtn.setBackground(Ui.round(on ? Ui.ORANGE_DEEP : Ui.PRIMARY, Ui.R, this));
            toggleBtn.setTextColor(Color.WHITE);
            toggleBtn.setText(on ? "关闭知守守护" : "开启知守守护");
        }

        if (gameSwitch != null) {
            gameSwitch.setText(GuardState.gameControl(this)
                    ? "管控游戏：开（到点直接拦，答完才能继续玩）"
                    : "管控游戏：关（不拦，退出后按分钟补题）");
        }
        if (gameInfo != null) {
            boolean canWatch = GameWatcher.hasPermission(this);
            String g = "本次游戏：" + (GuardState.gameMs(this) / 60000L) + " 分钟\n"
                    + "换算规则：每 " + GuardState.gameMinutesPer(this) + " 分钟 → 补 "
                    + GuardState.gameQuestionsPer(this) + " 道题\n"
                    + "待补答题：" + GuardState.gameDebt(this) + " 道"
                    + (GuardState.gameDebt(this) > 0 ? "（下次退游戏后继续补）" : "") + "\n"
                    + "已标记 " + GuardState.gamePkgs(this).size() + " 个应用为游戏\n"
                    + (canWatch ? "✓ 已授权读取使用情况，能识别游戏"
                    : "✗ 未授权「使用情况访问」，识别不了游戏（点下面按钮去开）");
            gameInfo.setText(g);
            gameInfo.setTextColor(canWatch ? P_SUB : Ui.BAD_TXT);
        }
        if (subjectBtns != null) {
            java.util.Set<String> subs = GuardState.subjects(this);
            for (int i = 0; i < subjectBtns.length && i < SUBJECTS.length; i++) {
                boolean sel = subs.contains(SUBJECTS[i]);
                subjectBtns[i].setBackground(Ui.round(sel ? Ui.PRIMARY : Ui.SOFT, 14, this));
                subjectBtns[i].setTextColor(sel ? Color.WHITE : Ui.PRIMARY_DK);
            }
        }
        if (accountInfo != null && loginBox != null) {
            boolean in = ConfigSync.loggedIn(this);
            loginBox.setVisibility(in ? View.GONE : View.VISIBLE);
            accountInfo.setText(in
                    ? "已登录：" + ConfigSync.user(this)
                    + "\n上次同步：" + ConfigSync.lastSync(this)
                    + "\n电视和手机共用这一份配置，改哪边都一样"
                    : "未登录。用电视端绑定的账号登录后，规则自动同步到两端。");
            accountInfo.setTextColor(in ? Ui.GOOD_TXT : P_SUB);
        }
        if (gradeBtns != null) {
            String cur = GuardState.grade(this);
            for (int i = 0; i < gradeBtns.length && i < GRADES.length; i++) {
                boolean sel = GRADES[i].equals(cur);
                gradeBtns[i].setBackground(Ui.round(sel ? Ui.PRIMARY : Ui.SOFT, 14, this));
                gradeBtns[i].setTextColor(sel ? Color.WHITE : Ui.PRIMARY_DK);
            }
        }
        if (pinModeInfo != null) {
            pinModeInfo.setText("口令＝把屏幕上时间的「时 + 分」之和倒过来输入（如 16:34 → 50 → 05；07:42 → 49 → 94），每分钟变一次（倒过来若有前导 0，按不按都算）；"
                    + "输错 1 次即锁定，锁定时长＝当前观看阈值（最少 1 分钟）。规则印在《家长交付卡》上。");
            pinModeInfo.setTextColor(P_SUB);
        }
        refreshDevices();
        if (quizInfo != null) {
            quizInfo.setText((QuestionBank.usingRemote() ? "在线题库：" : "内置题库（尚未同步）：")
                    + QuestionBank.poolSize() + " 题\n上次同步：" + QuizSync.lastResult(this));
        }
    }

    /** 2.3.3：版本说明。写清楚「这一版修了什么」，家长和我们排障时都能对上。 */
    private void showChangelog() {
        String text =
                "2.3.3（当前）\n"
                + "· 修：打开摄像头提醒时闪退\n"
                + "· 修：二级页面按返回直接退出到桌面\n"
                + "· 修：通知里的倒计时不再卡住\n"
                + "· 修：通知正文压成一行，只显示最近的一项\n"
                + "· 新：底部四栏（数据 / 配置 / 应用 / 诊断）\n"
                + "· 新：崩溃日志自动上传，便于定位问题\n"
                + "· 新：有新版本时通知栏提醒\n\n"
                + "2.3.2\n"
                + "· 新：自检页（逐项检查为什么不提醒）\n"
                + "· 新：常驻通知显示剩余时长\n"
                + "· 改：更新支持断点续传与进度显示\n\n"
                + "2.3.0\n"
                + "· 新：距离与姿势提醒（离太近 / 躺着看 / 边走边看）";
        new android.app.AlertDialog.Builder(this)
                .setTitle("版本说明")
                .setMessage(text)
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 上次崩溃未看过的：直接弹出来。 */
    /**
     * 悬浮窗权限丢了就主动提示。
     *
     * <p>为什么必须主动：真机实测——每次 OTA 覆盖安装后 MIUI 会把
     * SYSTEM_ALERT_WINDOW 的 appop 重置成 ignore，此时 addView 仍"成功"，
     * 但窗口 isOnScreen=false，表现为「该弹题时什么都不弹」，家长看不出原因。
     */
    private void warnIfOverlayLost() {
        try {
            // 2.6.6：不能只信 Settings.canDrawOverlays —— 实测 MIUI 在 appop=ignore 时
            // 它仍可能返回 true，而窗口实际 isOnScreen=false。这里再直接查一次 appops。
            boolean ok = Settings.canDrawOverlays(this) && overlayAppOpAllowed();
            if (ok) {
                return;
            }
            long now = System.currentTimeMillis();
            if (overlayWarned && now - overlayWarnAt < 10 * 60_000L) {
                return;                    // 同一进程 10 分钟内只提示一次，避免弹窗循环
            }
            overlayWarned = true;
            overlayWarnAt = now;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("需要重新开启悬浮窗权限")
                    .setMessage("系统更新或重装应用后，知守需要「显示在其他应用上层」权限才能到点弹题。"
                            + "\n\n不开启的话，孩子用手机时不会弹题、也不会弹休息。")
                    .setPositiveButton("去开启", (d, w) -> {
                        try {
                            startActivity(new android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    android.net.Uri.parse("package:" + getPackageName())));
                        } catch (Throwable ignored) {
                        }
                    })
                    .setNegativeButton("稍后", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 4.0.2：进家长模式时主动自检，把所有「缺失且影响功能」的权限一次列清。
     *
     * <p>家长原话：「每次新装后把所有权限都开一次，每次都缺好几个权限；功能不能
     * 正常使用时，在已经进程序就要提醒缺什么权限、引导去配置」。原来的做法把
     * 自检埋在「设备」栏里，家长根本找不到；悬浮窗丢了又只有一条单独提示。
     * 这里进入家长模式后把全部可跳转的缺失权限一次列出，每项一键直达设置页。
     *
     * <p>防弹窗循环：static 节流，同一进程首启只弹一次；用户去配置再回来，
     * 若仍有缺失且距上次超过 30 秒才再提示（给系统设置生效留时间）。
     */
    private void promptMissingPermissions() {
        // 依赖 SelfCheck 的判定（单一真源），只取「红 + 有跳转入口」的权限项
        final java.util.List<SelfCheck.Item> missing = new java.util.ArrayList<>();
        try {
            for (SelfCheck.Item it : SelfCheck.run(this)) {
                if (!it.ok && it.action != null && !it.action.isEmpty()) {
                    missing.add(it);
                }
            }
        } catch (Throwable ignored) {
            return;
        }
        if (missing.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (permNudgeShown && now - permNudgeAt < 30_000L) {
            return;
        }
        // 每个版本只主动弹一次（新装/升级后第一次进家长模式），避免天天烦家长。
        // 功能真出问题时仍有 warnIfOverlayLost 与「设备」栏自检兜底。
        try {
            android.content.SharedPreferences sp = getSharedPreferences("guard", MODE_PRIVATE);
            int vc = BuildConfig.VERSION_CODE;
            if (sp.getInt("perm_nudge_vc", 0) == vc) {
                return;
            }
            sp.edit().putInt("perm_nudge_vc", vc).apply();
        } catch (Throwable ignored) {
        }
        permNudgeShown = true;
        permNudgeAt = now;
        // 若其中包含悬浮窗，顺带标记 warnIfOverlayLost，避免 onResume 再弹一次重复的
        for (SelfCheck.Item it : missing) {
            if (SelfCheck.A_OVERLAY.equals(it.action)) {
                overlayWarned = true;
                overlayWarnAt = now;
            }
        }

        final android.app.Dialog dlg = new android.app.Dialog(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("先开好这些权限，功能才正常");
        title.setTextSize(19);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(Ui.INK);
        title.setPadding(0, 0, 0, Ui.dp(this, 4));
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("检测到 " + missing.size() + " 项权限没开，功能会不正常。点每一项去开启，开完回来会自动更新。");
        sub.setTextSize(13);
        sub.setTextColor(P_SUB);
        sub.setPadding(0, 0, 0, Ui.dp(this, 12));
        box.addView(sub);

        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (final SelfCheck.Item it : missing) {
            Button row = Ui.primary(this, "去开启｜" + it.name, v -> {
                try {
                    SelfCheck.open(MainActivity.this, it.action);
                } catch (Throwable ignored) {
                    Toast.makeText(MainActivity.this, "打不开设置页，请手动到系统设置里开启",
                            Toast.LENGTH_LONG).show();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(this, 8);
            row.setLayoutParams(lp);
            list.addView(row);
            TextView detail = new TextView(this);
            detail.setText(it.detail);
            detail.setTextSize(12);
            detail.setTextColor(Ui.BAD_TXT);
            detail.setPadding(Ui.dp(this, 4), 0, Ui.dp(this, 4), Ui.dp(this, 10));
            list.addView(detail);
        }
        sv.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button done = Ui.ghost(this, "我知道了，稍后再开", v -> dlg.dismiss());
        box.addView(done, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(box);
        try {
            dlg.show();
        } catch (Throwable ignored) {
        }
    }

    /** 4.0.2：权限引导节流（static，防 Activity 重建/弹窗返回导致重复弹）。 */
    private static boolean permNudgeShown = false;
    private static long permNudgeAt = 0L;

    /** 直接查 SYSTEM_ALERT_WINDOW 的 appops 是否 allow（MIUI 上比 canDrawOverlays 更准）。 */
    /**
     * 2.7.2 真机修复：必须是 **static** —— 之前是实例字段，
     * 而 AlertDialog 关闭会触发 onResume → 又调 warnIfOverlayLost()
     * → 实例字段在 Activity 重建时归 false → 弹窗无限循环，家长点不掉。
     */
    private static boolean overlayWarned = false;
    private static long overlayWarnAt = 0L;

    private boolean overlayAppOpAllowed() {
        try {
            android.app.AppOpsManager aom = (android.app.AppOpsManager)
                    getSystemService(Context.APP_OPS_SERVICE);
            if (aom == null) {
                return true;
            }
            int mode = aom.checkOpNoThrow("android:system_alert_window",
                    android.os.Process.myUid(), getPackageName());
            android.util.Log.i("Guard", "overlay appop mode=" + mode
                    + " (ALLOWED=" + android.app.AppOpsManager.MODE_ALLOWED
                    + ", canDraw=" + Settings.canDrawOverlays(this) + ")");
            return mode == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return true;               // 查不了就别打扰家长
        }
    }

    private void showCrashIfAny() {
        if (!AppCrash.consumePendingCrash(this)) {
            return;
        }
        String crash = AppCrash.pending(this);
        if (crash.isEmpty()) {
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("上次异常退出（可复制发给售后）")
                .setMessage(crash.length() > 1500 ? crash.substring(0, 1500) : crash)
                .setPositiveButton("复制", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", crash));
                        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("知道了", null)
                .show();
    }

    /** 我的栏「关于」块的正文。 */
    private void renderAbout() {
        if (appAbout == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("知守家长端\n");
        sb.append("版本 ").append(BuildConfig.VERSION_NAME)
                .append("（").append(BuildConfig.VERSION_CODE).append("）\n");
        sb.append("包名 ").append(getPackageName()).append("\n");
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            sb.append("安装于 ").append(new java.text.SimpleDateFormat("yyyy-MM-dd",
                    java.util.Locale.US).format(new java.util.Date(pi.firstInstallTime)));
        } catch (Throwable ignored) {
        }
        long hb = GuardState.heartbeatAgoMs(this);
        sb.append("\n守护服务：");
        if (hb < 0) {
            sb.append("未启动");
        } else if (hb < 180_000L) {
            sb.append("运行中");
        } else {
            sb.append("已停 ").append(hb / 60_000L).append(" 分钟");
        }
        appAbout.setText(sb.toString());
    }

    /** 隐私政策从 assets 读，避免在代码里硬编码大段文本。 */
    private void showPrivacy() {
        String text;
        try {
            java.io.InputStream in = getAssets().open("privacy.txt");
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) {
                bo.write(b, 0, n);
            }
            in.close();
            text = bo.toString("UTF-8");
        } catch (Throwable t) {
            text = "隐私说明文件未找到。请联系售后。";
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("隐私政策与儿童信息处理规则")
                .setMessage(text)
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 崩溃日志：家长可以一键复制发给售后，或直接看有没有。 */
    /** 2.8.4：显示 CAM_DIAG.log 的尾部，可一键复制。 */
    private void showCamDiagLog() {
        String text;
        try {
            java.io.File f = new java.io.File(getFilesDir(), "CAM_DIAG.log");
            if (!f.exists()) {
                text = "还没有摄像头诊断记录。\n先打开「启用摄像头提醒」，正常用一会儿再来。";
            } else {
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                try {
                    long len = raf.length();
                    long from = Math.max(0, len - 8000);
                    raf.seek(from);
                    byte[] buf = new byte[(int) (len - from)];
                    raf.readFully(buf);
                    text = new String(buf, "UTF-8");
                } finally {
                    raf.close();
                }
            }
        } catch (Throwable t) {
            text = "读取失败：" + t;
        }
        final String body = text;
        new AlertDialog.Builder(this)
                .setTitle("摄像头诊断日志")
                .setMessage(body)
                .setPositiveButton("复制", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("cam", body));
                        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showCrashLog() {
        String crash = AppCrash.pending(this);
        if (crash.isEmpty()) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("崩溃日志")
                    .setMessage("没有记录到崩溃。\n\n如果 App 出现异常退出，这里会自动记下原因，"
                            + "并在联网后自动上报。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("最近崩溃（可复制发给售后）")
                .setMessage(crash)
                .setPositiveButton("复制", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", crash));
                        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("清除", (d, w) -> {
                    AppCrash.drain(this);
                    Toast.makeText(this, "已清除", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    /** 自启动/省电策略：给出这台机器上该点哪几个开关。 */
    private void showAutostartInfo() {
        String brand = android.os.Build.BRAND == null ? "" : android.os.Build.BRAND.toLowerCase();
        StringBuilder sb = new StringBuilder();
        if (brand.contains("xiaomi") || brand.contains("redmi")) {
            sb.append("小米 / Redmi：\n")
                    .append("1. 设置 → 应用设置 → 应用管理 → 知守 → 自启动：允许\n")
                    .append("2. 同上 → 省电策略：无限制\n")
                    .append("3. 最近任务里下拉本应用卡片，加锁\n");
        } else if (brand.contains("huawei") || brand.contains("honor")) {
            sb.append("华为 / 荣耀：\n")
                    .append("1. 设置 → 应用 → 应用启动管理 → 知守：手动管理，三项全开\n")
                    .append("2. 电池 → 更多电池设置 → 休眠时保持网络连接：始终\n");
        } else if (brand.contains("oppo") || brand.contains("vivo")) {
            sb.append("OPPO / vivo：\n")
                    .append("1. 设置 → 电池 → 后台耗电管理 → 知守：允许后台运行\n")
                    .append("2. 设置 → 应用 → 自启动：允许\n");
        } else {
            sb.append("Android 通用：\n")
                    .append("设置 → 应用 → 知守 → 电池 → 不受限制\n");
        }
        sb.append("\n当前守护服务：");
        long hb = GuardState.heartbeatAgoMs(this);
        sb.append(hb < 0 ? "未启动（请先开启知守守护）"
                : (hb < 180_000L ? "运行中，正常" : "已停 " + (hb / 60_000L) + " 分钟，需要处理"));
        new android.app.AlertDialog.Builder(this)
                .setTitle("开机自启动与保活")
                .setMessage(sb.toString())
                .setPositiveButton("去应用详情", (d, w) -> {
                    try {
                        openSettingsInternal(new Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Throwable ignored) {
                    }
                })
                .setNegativeButton("知道了", null)
                .show();
    }

    /**
     * 3.9.27：家长端错题本。复用账号 token 拉 /api/v1/mistakes，
     * 展示本账号所有孩子的错题（含重做前的每一次答错）。与孩子端 showMistakes 等价。
     */
    private void showParentMistakes() {
        Toast.makeText(this, "正在加载孩子错题本…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String body;
            try {
                body = ConfigSync.challengeGet(this, "/api/v1/mistakes?limit=200");
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "错题本加载失败：" + msg,
                        Toast.LENGTH_LONG).show());
                return;
            }
            final String resp = body;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                ScrollView sv = new ScrollView(this);
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                int pad = Ui.dp(this, 16);
                box.setPadding(pad, pad, pad, pad);
                try {
                    org.json.JSONObject o = new org.json.JSONObject(resp);
                    org.json.JSONArray items = o.optJSONArray("items");
                    TextView head = new TextView(this);
                    head.setText("📕 孩子错题本（共 " + o.optInt("count", 0) + " 道）");
                    head.setTextSize(18);
                    head.setTypeface(Typeface.DEFAULT_BOLD);
                    head.setTextColor(Ui.INK);
                    box.addView(head);
                    if (items == null || items.length() == 0) {
                        TextView empty = new TextView(this);
                        empty.setText("还没有错题记录");
                        empty.setTextSize(15);
                        empty.setTextColor(P_SUB);
                        empty.setPadding(0, Ui.dp(this, 16), 0, 0);
                        box.addView(empty);
                    } else {
                        for (int i = 0; i < items.length(); i++) {
                            org.json.JSONObject it = items.optJSONObject(i);
                            if (it == null) continue;
                            TextView row = new TextView(this);
                            String line = (i + 1) + ". [" + it.optString("subject", "")
                                    + "·" + it.optString("grade", "") + "] "
                                    + it.optString("stem", "");
                            line += "\n     你答：" + it.optString("chosen", "—")
                                    + "　正确：" + it.optString("correct", "—");
                            String kp = it.optString("kp", "");
                            if (!kp.isEmpty()) line += "\n     知识点：" + kp;
                            row.setText(line);
                            row.setTextSize(14);
                            row.setTextColor(Ui.INK);
                            row.setLineSpacing(Ui.dp(this, 2), 1f);
                            row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
                            box.addView(row);
                        }
                    }
                } catch (Exception e) {
                    TextView err = new TextView(this);
                    err.setText("错题本数据异常，稍后再试");
                    err.setTextSize(15);
                    box.addView(err);
                }
                sv.addView(box);
                new AlertDialog.Builder(this)
                        .setTitle("错题本")
                        .setView(sv)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "show-parent-mistakes").start();
    }

    /**
     * 3.9.32：学习掌握清单（家长端白话版）。
     *
     * <p>只显示「薄弱 / 还不稳 / 已经会了」三类，用家长看得懂的话，
     * 不摆分数不摆百分比 —— 家长要的是「接下来该陪他练哪一块」。
     */
    /**
     * 4.2.0：学习趋势周报（云端+本地结合的全量数据）。
     * 云端 = 闯关/每日练习（服务端 challenge_answer_details + challenge_results）；
     * 本地 = 答题锁作答（StatsStore 按天归档）。两流数据不重叠，按天相加即全量。
     * 云端拉取失败时降级为「只有本地」，不让家长看到空白。
     */
    private void showTrend() {
        Toast.makeText(this, "正在整理学习趋势…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final String[] cloud = {null};
            final String[] err = {null};
            try {
                cloud[0] = ConfigSync.challengeGet(this, "/api/v1/learning-trend?days=30");
            } catch (Exception e) {
                err[0] = e.getMessage() == null ? "网络错误" : e.getMessage();
            }
            final JSONArray local = StatsStore.series(this, 30);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                JSONArray cloudArr = null;
                boolean cloudOk = false;
                try {
                    if (cloud[0] != null) {
                        JSONObject co = new JSONObject(cloud[0]);
                        cloudArr = co.optJSONArray("days");
                        cloudOk = cloudArr != null;
                    }
                } catch (Exception ignored) {
                }
                final JSONArray merged = StatsStore.merge(cloudArr, local);
                ScrollView sv = new ScrollView(this);
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                int pad = Ui.dp(this, 16);
                box.setPadding(pad, pad, pad, pad);

                TextView head = new TextView(this);
                head.setText("📈 学习趋势周报（近 30 天）");
                head.setTextSize(18);
                head.setTypeface(Typeface.DEFAULT_BOLD);
                head.setTextColor(Ui.INK);
                box.addView(head);
                TextView sub = new TextView(this);
                sub.setText("闯关+每日练习(云端) 与 答题锁(本机) 合并的全量作答\n"
                        + (cloudOk ? "☁ 云端已同步" : "☁ 云端暂不可用，仅显示本机记录")
                        + "　下方柱图 每格≈4道题");
                sub.setTextSize(12);
                sub.setTextColor(P_SUB);
                sub.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 10));
                box.addView(sub);

                // Canvas 柱图（学习趋势）
                TrendChartView chart = new TrendChartView(this, merged);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        Ui.dp(this, TrendChartView.heightDp()));
                clp.topMargin = Ui.dp(this, 4);
                clp.bottomMargin = Ui.dp(this, 4);
                chart.setLayoutParams(clp);
                box.addView(chart);

                // 分科目进度条（如果 merged 里带 subject 字段才显示）
                JSONArray subjectStats = null;
                try {
                    for (int i = 0; i < merged.length(); i++) {
                        if (merged.optJSONObject(i) != null
                                && merged.optJSONObject(i).has("subject")) {
                            subjectStats = new JSONArray();
                            break;
                        }
                    }
                    if (subjectStats != null) {
                        java.util.HashMap<String, int[]> agg = new java.util.HashMap<>();
                        for (int i = 0; i < merged.length(); i++) {
                            JSONObject o = merged.optJSONObject(i);
                            if (o == null) continue;
                            String s = o.optString("subject", "");
                            if (s.isEmpty()) continue;
                            int[] v = agg.get(s);
                            if (v == null) { v = new int[2]; agg.put(s, v); }
                            v[0] += o.optInt("answered");
                            v[1] += o.optInt("wrong");
                        }
                        for (java.util.Map.Entry<String, int[]> e : agg.entrySet()) {
                            JSONObject o = new JSONObject();
                            o.put("subject", e.getKey());
                            o.put("answered", e.getValue()[0]);
                            o.put("wrong", e.getValue()[1]);
                            subjectStats.put(o);
                        }
                        if (subjectStats.length() > 0) {
                            SubjectChartView sc = new SubjectChartView(this, subjectStats);
                            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    Ui.dp(this, SubjectChartView.heightDp(subjectStats.length())));
                            slp.topMargin = Ui.dp(this, 6);
                            sc.setLayoutParams(slp);
                            box.addView(sc);
                        }
                    }
                } catch (Exception ignored) {}

                int totalAns = 0, totalCorrect = 0, activeDays = 0;
                try {
                    for (int i = 0; i < merged.length(); i++) {
                        JSONObject d = merged.optJSONObject(i);
                        if (d == null) continue;
                        int ans = d.optInt("answered");
                        int cor = d.optInt("correct");
                        totalAns += ans;
                        totalCorrect += cor;
                        if (ans == 0) continue;
                        activeDays++;
                    }
                } catch (Exception e) {
                    totalAns = 0; totalCorrect = 0; activeDays = 0;
                }

                if (activeDays == 0) {
                    TextView empty = new TextView(this);
                    empty.setText("这 30 天还没有作答记录～\n去闯关或答几道题，就能看到你的进步曲线啦 ✨");
                    empty.setTextSize(13);
                    empty.setTextColor(P_SUB);
                    empty.setPadding(0, Ui.dp(this, 6), 0, 0);
                    box.addView(empty);
                }

                TextView sum = new TextView(this);
                sum.setText("──────────\n30 天共作答 " + totalAns + " 道，答对 " + totalCorrect
                        + " 道，正确率 " + (totalAns > 0
                        ? Math.round(totalCorrect * 1000f / totalAns) / 10f : 0)
                        + "%，有效学习 " + activeDays + " 天");
                sum.setTextSize(14);
                sum.setTypeface(Typeface.DEFAULT_BOLD);
                sum.setTextColor(Ui.PRIMARY_DK);
                sum.setPadding(0, Ui.dp(this, 10), 0, 0);
                box.addView(sum);

                sv.addView(box);
                new android.app.AlertDialog.Builder(this)
                        .setView(sv)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "show-learning-trend").start();
    }

    private void showLearningStatus() {
        // 4.4.10：未登录时 challengeGet 会 401 抛异常，原先只有一闪而过的 Toast，
        // 走查时表现为「点了没反应」。改为明确的 dialog 提示。
        if (!ConfigSync.loggedIn(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("请先登录账号")
                    .setMessage("学习掌握清单需要从云端拉取记录。请家长先在「账号」栏登录，再来做题。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        Toast.makeText(this, "正在整理掌握情况…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String body;
            try {
                body = ConfigSync.challengeGet(this, "/api/v1/learning-status");
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this, "掌握清单加载失败：" + msg,
                        Toast.LENGTH_LONG).show());
                return;
            }
            final String resp = body;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                ScrollView sv = new ScrollView(this);
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                int pad = Ui.dp(this, 16);
                box.setPadding(pad, pad, pad, pad);
                try {
                    org.json.JSONObject o = new org.json.JSONObject(resp);
                    TextView head = new TextView(this);
                    head.setText("📊 学习掌握清单");
                    head.setTextSize(18);
                    head.setTypeface(Typeface.DEFAULT_BOLD);
                    head.setTextColor(Ui.INK);
                    box.addView(head);
                    TextView sub = new TextView(this);
                    sub.setText("答错标「还不稳」，同知识点再错标「薄弱」，连对两次恢复「已经会了」");
                    sub.setTextSize(12);
                    sub.setTextColor(P_SUB);
                    sub.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 10));
                    box.addView(sub);

                    org.json.JSONArray groups = o.optJSONArray("groups");
                    if (groups == null || groups.length() == 0) {
                        TextView empty = new TextView(this);
                        empty.setText("还没有足够记录。孩子做过几轮题后这里就会有内容。");
                        empty.setTextSize(15);
                        empty.setTextColor(P_SUB);
                        empty.setPadding(0, Ui.dp(this, 12), 0, 0);
                        box.addView(empty);
                    } else {
                        for (int i = 0; i < groups.length(); i++) {
                            org.json.JSONObject g = groups.optJSONObject(i);
                            if (g == null) continue;
                            addKpGroup(box, g);
                        }
                    }
                } catch (Exception e) {
                    TextView err = new TextView(this);
                    err.setText("掌握清单数据异常，稍后再试");
                    err.setTextSize(15);
                    err.setTextColor(P_SUB);
                    box.addView(err);
                }
                sv.addView(box);
                new android.app.AlertDialog.Builder(this)
                        .setView(sv)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "show-learning-status").start();
    }

    /** 一个科目下的三档知识点列表。 */
    private void addKpGroup(LinearLayout box, org.json.JSONObject g) {
        TextView title = new TextView(this);
        title.setText(g.optString("subject", "") + " · " + g.optString("grade", ""));
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Ui.INK);
        title.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        box.addView(title);

        addKpLine(box, "🔴 薄弱（要重点补）", g.optJSONArray("weak"), Ui.BAD_TXT);
        addKpLine(box, "🟡 还不稳（再练几道）", g.optJSONArray("unsteady"), Ui.ORANGE_DEEP);
        addKpLine(box, "🟢 已经会了", g.optJSONArray("mastered"), Ui.GOOD_TXT);
    }

    private void addKpLine(LinearLayout box, String label, org.json.JSONArray arr, int color) {
        if (arr == null || arr.length() == 0) return;
        TextView t = new TextView(this);
        StringBuilder sb = new StringBuilder(label).append("（").append(arr.length()).append("）\n");
        for (int i = 0; i < arr.length(); i++) {
            if (i > 0) sb.append("、");
            sb.append(arr.optString(i, ""));
        }
        t.setText(sb.toString());
        t.setTextSize(14);
        t.setTextColor(color);
        t.setLineSpacing(Ui.dp(this, 2), 1f);
        t.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        box.addView(t);
    }

    private void showPauseMenu() {
        // 2.7.2 真机修复：这里不能用 GuardState.paused() —— 2.6.2 起它包含
        // parentUiPaused（家长界面在前台自动暂停），在配置页里恒为 true，
        // 于是每次点都走「关闭免打扰」分支直接 return，菜单永远打不开。
        // 只看家长真正设过的 paused_until。
        if (GuardState.pausedUntil(this) > GuardState.now()) {
            GuardState.clearPause(this);
            refresh();
            return;
        }
        // 3.9.25：真机发现的同类缺陷——AlertDialog.setItems 在知守叠加场景下
        // 只渲染标题、列表项不显示（与 3.9.24 的豁免弹窗同因）。改用自定义
        // LinearLayout 按钮列表，每项文字/高度/点击自控，稳。
        String[] labels = {"30 分钟", "1 小时", "3 小时", "今天剩下的时间"};
        final android.app.Dialog dlg = new android.app.Dialog(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, pad, pad, pad);
        TextView ttl = new TextView(this);
        ttl.setText("免打扰多久");
        ttl.setTextSize(20);
        ttl.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        ttl.setTextColor(Ui.INK);
        ttl.setPadding(0, 0, 0, Ui.dp(this, 12));
        box.addView(ttl);
        for (int i = 0; i < labels.length; i++) {
            final int w = i;
            Button opt = Ui.primary(this, labels[i], v -> {
                int minutes;
                switch (w) {
                    case 0: minutes = 30; break;
                    case 1: minutes = 60; break;
                    case 2: minutes = 180; break;
                    default:
                        java.util.Calendar c = java.util.Calendar.getInstance();
                        int left = 24 * 60 - (c.get(java.util.Calendar.HOUR_OF_DAY) * 60
                                + c.get(java.util.Calendar.MINUTE));
                        minutes = Math.max(1, left);
                }
                GuardState.pauseFor(this, minutes);
                refresh();
                Toast.makeText(this, "已开启免打扰 " + minutes + " 分钟", Toast.LENGTH_SHORT).show();
                dlg.dismiss();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
            lp.bottomMargin = Ui.dp(this, 8);
            opt.setLayoutParams(lp);
            box.addView(opt);
        }
        dlg.setContentView(box);
        dlg.show();
    }

    /** 设置 / 修改自定义家长口令（4~6 位数字）；留空则清除，恢复时间动态口令。 */
    private void showSetPinDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);

        TextView hint = new TextView(this);
        hint.setText("设置 4~6 位数字口令，之后进入家长模式要输这个。\n留空并保存 = 清除，恢复成「时间动态口令」。");
        hint.setTextSize(13);
        hint.setTextColor(P_SUB);
        hint.setLineSpacing(dp(3), 1f);
        box.addView(hint);

        final EditText pinEd = Ui.edit(this, "新口令（4~6 位数字）", null, Ui.INPUT_NUMBER_PW);
        box.addView(pinEd);
        final EditText confirmEd = Ui.edit(this, "再输一次确认", null, Ui.INPUT_NUMBER_PW);
        box.addView(confirmEd);
        confirmEd.setImeOptions(EditorInfo.IME_ACTION_DONE);
        confirmEd.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveParentPin(pinEd.getText().toString().trim(),
                        confirmEd.getText().toString().trim());
                return true;
            }
            return false;
        });

        new AlertDialog.Builder(this)
                .setTitle("设置家长口令")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> saveParentPin(
                        pinEd.getText().toString().trim(),
                        confirmEd.getText().toString().trim()))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 保存 / 清除自定义家长口令（4~6 位数字）；留空即清除，恢复时间动态口令。 */
    private void saveParentPin(String p, String c) {
        if (p.isEmpty()) {
            GuardState.setParentPin(this, "");
            refresh();
            Toast.makeText(this, "已清除，恢复时间动态口令", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!p.matches("\\d{4,6}")) {
            Toast.makeText(this, "口令需为 4~6 位数字", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!p.equals(c)) {
            Toast.makeText(this, "两次输入不一致", Toast.LENGTH_SHORT).show();
            return;
        }
        GuardState.setParentPin(this, p);
        refresh();
        Toast.makeText(this, "已设置自定义口令", Toast.LENGTH_SHORT).show();
    }

    /**
     * 2.9.12：确认 GuardService 活着，不在跑就拉起。
     * 用 ActivityManager 查运行中的服务，比只发 start 更可靠
     * （重复 startForegroundService 是幂等的，但先查能避免无谓唤醒）。
     */
    private void ensureGuardService() {
        try {
            if (!GuardState.enabled(this)) {
                return;                       // 总开关关着，不该有服务
            }
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                for (android.app.ActivityManager.RunningServiceInfo rsi
                        : am.getRunningServices(Integer.MAX_VALUE)) {
                    if (rsi.service != null
                            && GuardService.class.getName()
                            .equals(rsi.service.getClassName())) {
                        return;               // 已在跑
                    }
                }
            }
            startServiceCompat();
        } catch (Throwable t) {
            android.util.Log.w("MainActivity", "确保计时服务启动失败", t);
        }
    }

    private void startServiceCompat() {
        Intent i = new Intent(this, GuardService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
    }

    // ────────────────────────── UI 小工具 ──────────────────────────

    private EditText addEdit(LinearLayout root, String label, int value, int inputType) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setTextColor(P_SUB);
        t.setPadding(0, dp(8), 0, 0);
        root.addView(t);
        EditText e = Ui.edit(this, "", String.valueOf(value), inputType);
        root.addView(e);
        return e;
    }

    /** Canvas 图表复用：学习趋势竖条柱（日回答数）。颜色走 Ui.PRIMARY / Ui.SOFT / Ui.SUB。 */
    private static final class TrendChartView extends View {
        private final JSONArray days;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bar = new RectF();
        private final float d;

        TrendChartView(Context c, JSONArray arr) {
            super(c);
            days = arr;
            d = c.getResources().getDisplayMetrics().density;
        }

        static int heightDp() { return 150; }

        @Override
        protected void onDraw(Canvas cv) {
            if (days == null || days.length() == 0) return;
            int max = 1, total = 0;
            for (int i = 0; i < days.length(); i++) {
                try {
                    int v = days.getJSONObject(i).optInt("answered");
                    max = Math.max(max, v);
                    total += v;
                } catch (Exception ignored) {}
            }
            float w = getWidth(), h = getHeight();
            float slot = w / days.length();
            float baseY = h - 22 * d;
            // 4.4.7：0 数据时不再画 30 个空柱 + 30 个日期（手机宽度只有电视一半，会糊成黑条）
            if (total <= 0) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.5f * d);
                p.setColor(Ui.SOFT_LINE);
                cv.drawLine(0, baseY, w, baseY, p);
                return;
            }
            // 4.4.7：日期标签抽稀 —— 按实际可容纳数量算步长，避免 30 个日期挤成一行
            p.setTextSize(11 * d);
            float labelW = p.measureText("30-10") + 10 * d;
            int maxLabels = Math.max(2, (int) (w / labelW));
            int step = Math.max(1, (int) Math.ceil(days.length() / (float) maxLabels));
            for (int i = 0; i < days.length(); i++) {
                int v = 0; String day = "";
                try {
                    JSONObject o = days.getJSONObject(i);
                    v = o.optInt("answered");
                    day = o.optString("day");
                } catch (Exception ignored) {}
                float bh = Math.max(v > 0 ? 3 * d : 0, (baseY - 8 * d) * v / (float) max);
                float left = i * slot + slot * 0.22f;
                float right = i * slot + slot * 0.78f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(v > 0 ? Ui.PRIMARY : Ui.SOFT);
                bar.set(left, baseY - bh, right, baseY);
                cv.drawRoundRect(bar, 4 * d, 4 * d, p);
                if (i % step == 0) {
                    p.setColor(Ui.SUB);
                    p.setTextSize(11 * d);
                    p.setTextAlign(Paint.Align.CENTER);
                    cv.drawText(day.length() >= 10 ? day.substring(5) : day, (left + right) / 2f, h - 5 * d, p);
                }
            }
        }
    }

    /** Canvas 图表复用：分科目答题进度条（答对绿 / 答错红），右侧 right / total。 */
    private static final class SubjectChartView extends View {
        private final JSONArray stats;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bar = new RectF();
        private final float d;

        SubjectChartView(Context c, JSONArray s) {
            super(c);
            stats = s;
            d = c.getResources().getDisplayMetrics().density;
        }

        static int heightDp(int rows) { return 56 * Math.max(1, rows) + 24; }

        @Override
        protected void onDraw(Canvas cv) {
            if (stats == null || stats.length() == 0) return;
            int max = 1;
            for (int i = 0; i < stats.length(); i++) {
                try { max = Math.max(max, stats.getJSONObject(i).optInt("answered", 0)); }
                catch (Exception ignored) {}
            }
            float rowH = 56 * d, labelW = 100 * d, numW = 128 * d;
            float trackL = labelW;
            float trackR = Math.max(trackL + 40 * d, getWidth() - numW);
            float trackW = trackR - trackL;
            for (int i = 0; i < stats.length(); i++) {
                String subject = ""; int answered = 0, wrong = 0;
                try {
                    JSONObject o = stats.getJSONObject(i);
                    subject = o.optString("subject", "");
                    answered = o.optInt("answered", 0);
                    wrong = o.optInt("wrong", 0);
                } catch (Exception ignored) {}
                int right = Math.max(0, answered - wrong);
                float cy = 12 * d + i * rowH + (rowH - 12 * d) / 2f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.INK); p.setTextSize(20 * d); p.setTextAlign(Paint.Align.LEFT);
                cv.drawText(subject, 0, cy + 7 * d, p);
                p.setColor(Ui.SOFT);
                bar.set(trackL, cy - 9 * d, trackR, cy + 9 * d);
                cv.drawRoundRect(bar, 9 * d, 9 * d, p);
                float wRight = answered <= 0 ? 0 : trackW * right / (float) max;
                if (wRight > 0) {
                    p.setColor(Ui.GREEN);
                    bar.set(trackL, cy - 9 * d, trackL + wRight, cy + 9 * d);
                    cv.drawRoundRect(bar, 9 * d, 9 * d, p);
                }
                float wWrong = answered <= 0 ? 0 : trackW * wrong / (float) max;
                if (wWrong > 0) {
                    p.setColor(Ui.RED);
                    bar.set(trackL + wRight, cy - 9 * d, trackL + wRight + wWrong, cy + 9 * d);
                    cv.drawRoundRect(bar, 9 * d, 9 * d, p);
                }
                p.setColor(Ui.SUB); p.setTextSize(18 * d); p.setTextAlign(Paint.Align.RIGHT);
                cv.drawText(right + " / " + answered, getWidth(), cy + 6 * d, p);
            }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 3.9.3：把三档星级单价说成一句人话，保存后给家长确认。 */
    private static String fmtStarRewardText(android.content.Context ctx) {
        StringBuilder sb = new StringBuilder();
        for (int si = 1; si <= 3; si++) {
            int tenths = com.gathin.tvlock.guard.GuardState.earnStarTenths(ctx, si);
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(si).append("星 ").append(fmtTenths(tenths)).append("分钟");
        }
        return sb.toString();
    }

    private static String fmtTenths(int tenths) {
        if (tenths % 10 == 0) {
            return String.valueOf(tenths / 10);
        }
        return String.format(java.util.Locale.US, "%.1f", tenths / 10.0);
    }
}
