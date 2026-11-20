package com.gathin.tvhome;

/**
 * 口令键盘的纯逻辑（无 android.view 依赖，可在 JVM 单测里跑）。
 *
 * <p><b>为什么需要它（真机 bug「误触即锁」，2.5.4）：</b>
 * 旧版口令屏把「移动焦点」和「提交口令」压成了同一个物理动作——
 * 九宫格的每个数字都是 {@code setClickable(true)} 的 TextView 且没有显式焦点邻居表，
 * 于是遥控器 CENTER 落在哪个格子上就直接 {@code appendPin()} 一次提交；
 * 而 {@code PIN_FAIL_CAP=1}，错一次即锁 {@code watchMinutes} 分钟（真机复现时是 146 分钟）。
 * 家长只是想用方向键挪一下焦点，就把自己锁在门外了。
 *
 * <p>本类把「这一下按键该不该算提交」抽成纯函数，口令屏只负责把
 * 按键映射成 {@link Key} + 当前焦点格，判定交给这里；单测 {@code PinSubmitKeyTest}
 * 直接钉住「方向键永不提交」这条规则。
 */
final class PinPad {

    /** 口令屏要区分的按键类别：只关心「会不会提交」，不关心具体往哪挪。 */
    enum Key {
        /** 上 / 下 / 左 / 右：只挪焦点。 */
        NAV,
        /** CENTER / ENTER / 小键盘 ENTER：在确认键上才算提交。 */
        CONFIRM,
        /** 0-9 数字键：追加一位，永不直接提交。 */
        DIGIT,
        /** 数字键盘（KEYCODE_NUMPAD_*）：同 {@link #DIGIT}。 */
        NUMPAD_DIGIT,
        /** 其余按键（音量、菜单、频道……）：不参与口令。 */
        OTHER
    }

    /** 键盘上的格子种类。 */
    enum Slot {
        /** 0-9 的数字格：按下只追加一位。 */
        DIGIT,
        /** 「确认」键：按下才真正校验并提交口令。 */
        CONFIRM,
        /** 「删除」键：删掉最后一位。 */
        BACKSPACE,
        /** 口令框以外的普通控件（这是第几行、时间、返回提示……）。 */
        NONE
    }

    private PinPad() {
    }

    /**
     * 这个按下动作会不会提交口令（= 会不会动 {@code pin_fails} / 触发锁定）。
     *
     * <p>规则（真机 bug 的修复口径）：
     * <ul>
     *   <li>方向键（{@link Key#NAV}）<b>永不</b>提交——哪怕焦点正停在「确认」键上。</li>
     *   <li>数字键（{@link Key#DIGIT} / {@link Key#NUMPAD_DIGIT}）<b>永不</b>直接提交——
     *       只追加一位，等家长按确认。旧版「按一位立即判定」正是误触即锁的上游。</li>
     *   <li>只有 {@link Key#CONFIRM} 落在 {@link Slot#CONFIRM} 上才算提交。</li>
     * </ul>
     */
    static boolean submits(Key key, Slot focused) {
        return key == Key.CONFIRM && focused == Slot.CONFIRM;
    }

    /** 这个按下动作会不会往口令里追加一位（数字键或数字格）。 */
    static boolean appends(Key key, Slot focused) {
        if (key == Key.DIGIT || key == Key.NUMPAD_DIGIT) {
            return true;
        }
        return focused == Slot.DIGIT && (key == Key.CONFIRM);
    }

    /**
     * 遥控器数字键 keyCode 是否可解出 0-9；解不出返回 -1。
     *
     * <p>为什么要自己算：{@code android.view.KeyEvent} 在 JVM 单测里没有，
     * 调用方传 {@code view.KeyEvent.KEYCODE_0..KEYCODE_9} / {@code KEYCODE_NUMPAD_0..9}
     * 的常量值进来即可，这里只做减法，便于单测。
     */
    static int digitOf(int keyCode, int keycode0, int keycodeNumpad0) {
        int d = keyCode - keycode0;
        if (d >= 0 && d <= 9) {
            return d;
        }
        int n = keyCode - keycodeNumpad0;
        if (n >= 0 && n <= 9) {
            return n;
        }
        return -1;
    }

    /**
     * 焦点邻居表的构造结果：{@code index} 是格子在九宫格数组里的下标
     * （0-8 = 1..9，9 = 0），值是对应方向上应当跳到的下标，-1 = 不指定（交给系统）。
     *
     * <p>为什么要在纯逻辑里算：旧版九宫格<b>一个 setNextFocus* 都没设</b>，
     * 方向键靠平台几何搜索猜邻居；猜错的那一下 CENTER 就落在孩子手里。
     * 显式邻居表让「方向键 = 只挪焦点」成为确定行为，单测也能逐格核对。
     */
    static final class Neighbors {
        final int[] left = new int[10];
        final int[] right = new int[10];
        final int[] up = new int[10];
        final int[] down = new int[10];

        Neighbors() {
            java.util.Arrays.fill(left, -1);
            java.util.Arrays.fill(right, -1);
            java.util.Arrays.fill(up, -1);
            java.util.Arrays.fill(down, -1);
        }

        int left(int i) {
            return left[i];
        }

        int right(int i) {
            return right[i];
        }

        int up(int i) {
            return up[i];
        }

        int down(int i) {
            return down[i];
        }
    }

    /** 数字格在九宫格数组里的下标：{@code "1"} → 0，{@code "9"} → 8，{@code "0"} → 9。 */
    static int indexOf(String digit) {
        if (digit == null || digit.length() != 1) {
            return -1;
        }
        char c = digit.charAt(0);
        if (c < '0' || c > '9') {
            return -1;
        }
        return c == '0' ? 9 : (c - '0' - 1);
    }

    /**
     * 生成 3×3 + 底部居中「0」的显式焦点邻居表（外加把「0」往下接到确认/删除行）。
     *
     * @param actionRowFirst 确认行第一个控件是否紧贴在「0」下面（true 时 0.down → 交给调用方处理）
     */
    static Neighbors grid() {
        Neighbors n = new Neighbors();
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                int i = r * 3 + c;
                if (c > 0) {
                    n.left[i] = i - 1;
                    n.right[i - 1] = i;
                }
                if (r > 0) {
                    n.up[i] = i - 3;
                    n.down[i - 3] = i;
                }
            }
        }
        // 第四行只有中间的「0」（下标 9）：最下一行三个数字都往下走到它，
        // 它的「上」回到中间那一列（8），「下」由调用方接到确认行。
        n.down[6] = 9;
        n.down[7] = 9;
        n.down[8] = 9;
        n.up[9] = 7;
        // 0 左右不跳：左边是空位（gap 不可聚焦），自己也不接。
        return n;
    }
}
