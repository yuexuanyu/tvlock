package com.gathin.tvlock.guard;

import android.app.Activity;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.util.Log;

import java.util.concurrent.Executor;

/**
 * 家长模式人脸/指纹认证（3.9.22）。
 *
 * <p>用 Android 9+ 自带的 {@link BiometricPrompt}（系统 API，零新增依赖），
 * 不引 androidx.biometric —— 那个要 FragmentActivity，而本项目 MainActivity
 * 是 android.app.Activity，改继承会牵动整个工程。
 *
 * <p><b>安全边界（如实告知）</b>：系统生物识别只判断「是不是本机录入的人脸/手指」，
 * 区分不了是谁的脸。孩子的脸若也录进手机解锁，一样能刷脸进家长模式。
 * 这里用 BIOMETRIC_WEAK（覆盖大部分手机的 2 级人脸/指纹），始终提供「改用密码」
 * 出口；设备没有生物特征或刷脸失败到底时，调用方回退到原有动态 PIN。
 */
public final class ParentBiometric {
    private static final String TAG = "Guard";

    public interface Callback {
        /** 生物识别成功。 */
        void onSuccess();
        /** 未录入 / 取消 / 失败到底 —— 调用方回退 PIN。 */
        void onFallback();
    }

    /** 设备是否具备可用的生物识别（已录入且当前可用）。 */
    public static boolean available(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false;
        try {
            BiometricManager m = (BiometricManager) ctx.getSystemService(Context.BIOMETRIC_SERVICE);
            if (m == null) return false;
            final int r;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // 只认生物特征，不接受锁屏密码顶替（否则孩子用自己解锁密码也能进）。
                r = m.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK);
            } else {
                r = m.canAuthenticate();
            }
            Log.i(TAG, "家长生物识别可用性=" + r);
            return r == BiometricManager.BIOMETRIC_SUCCESS;
        } catch (Throwable t) {
            Log.w(TAG, "检测生物识别失败：" + t);
            return false;
        }
    }

    /** 发起认证；成功走 cb.onSuccess，未录入/取消/失败走 cb.onFallback。 */
    public static void authenticate(Activity act, final Callback cb) {
        if (!available(act)) {
            cb.onFallback();
            return;
        }
        Executor exe = new Executor() {
            @Override public void execute(Runnable r) { act.runOnUiThread(r); }
        };
        try {
            BiometricPrompt.Builder b = new BiometricPrompt.Builder(act)
                    .setTitle("家长验证")
                    .setSubtitle("刷脸或指纹进入家长模式")
                    .setDescription("验证通过后可自选免打扰时长")
                    .setNegativeButton("改用密码", exe, (d, w) -> cb.onFallback());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Android 11+：明确只认生物特征，不用 DEVICE_CREDENTIAL 顶替。
                b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK);
            }
            BiometricPrompt prompt = b.build();
            final boolean[] done = {false};   // 成功/错误只回调一次，防「改用密码」重复触发
            prompt.authenticate(new CancellationSignal(), exe,
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (done[0]) return;
                            done[0] = true;
                            Log.i(TAG, "家长人脸/指纹认证成功");
                            cb.onSuccess();
                        }

                        @Override
                        public void onAuthenticationError(int errorCode, CharSequence err) {
                            if (done[0]) return;
                            done[0] = true;
                            Log.w(TAG, "家长生物识别未通过 code=" + errorCode + " msg=" + err);
                            cb.onFallback();
                        }

                        @Override
                        public void onAuthenticationFailed() {
                            // 单次没刷成功，系统自己会重试，不在这里回退 PIN。
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "生物识别弹窗失败：" + t);
            cb.onFallback();
        }
    }

    private ParentBiometric() {}
}
