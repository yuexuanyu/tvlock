package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 真机 bug「误触即锁」（2.5.4）的回归测试。
 *
 * <p>现场：家长在口令九宫格上用方向键挪焦点 / 误触，CENTER 落在「1」上，
 * 旧版把这一下直接当成「提交了一位错误口令」→ {@code notePinFail()} → {@code PIN_FAIL_CAP=1}
 * → 锁定 {@code watchMinutes} 分钟（复现时 146 分钟）。
 *
 * <p>要钉住的行为：<b>方向键只挪焦点，永不提交；数字只累积，只有「确认」才判定。</b>
 */
public class PinSubmitKeyTest {

    // ---------------------------------------------------------------- 方向键

    @Test public void navigationNeverSubmitsNoMatterWhereFocusIs() {
        for (PinPad.Slot slot : PinPad.Slot.values()) {
            assertFalse("方向键落在 " + slot + " 上不得提交", PinPad.submits(PinPad.Key.NAV, slot));
        }
    }

    /**
     * 真机那条路径的最小复现：焦点停在「1」（Slot.DIGIT）上、家长按的是方向键 —
     * 修复前这一下等于提交了「1」；修复后必须一个字节都不记账。
     */
    @Test public void movingFocusOntoDigitOneDoesNotCountAsAWrongPin() {
        assertFalse(PinPad.submits(PinPad.Key.NAV, PinPad.Slot.DIGIT));
        // 连按一百下方向键（家长「乱按」的极端情况）也一次都不提交
        for (int i = 0; i < 100; i++) {
            assertFalse(PinPad.submits(PinPad.Key.NAV, PinPad.Slot.DIGIT));
        }
    }

    // ---------------------------------------------------------------- 确认键

    @Test public void onlyConfirmOnTheConfirmSlotSubmits() {
        assertTrue(PinPad.submits(PinPad.Key.CONFIRM, PinPad.Slot.CONFIRM));
        assertFalse(PinPad.submits(PinPad.Key.CONFIRM, PinPad.Slot.DIGIT));
        assertFalse(PinPad.submits(PinPad.Key.CONFIRM, PinPad.Slot.BACKSPACE));
        assertFalse(PinPad.submits(PinPad.Key.CONFIRM, PinPad.Slot.NONE));
    }

    @Test public void confirmOnADigitAppendsTheDigitInsteadOfSubmitting() {
        // 焦点在数字格上按 CENTER = 「选中这个数字」，只追加一位
        assertTrue(PinPad.appends(PinPad.Key.CONFIRM, PinPad.Slot.DIGIT));
        assertFalse(PinPad.submits(PinPad.Key.CONFIRM, PinPad.Slot.DIGIT));
    }

    // ---------------------------------------------------------------- 数字键

    @Test public void digitKeysNeverSubmitDirectly() {
        for (PinPad.Slot slot : PinPad.Slot.values()) {
            assertFalse("数字键落在 " + slot + " 上不得直接提交",
                    PinPad.submits(PinPad.Key.DIGIT, slot));
            assertFalse("小键盘数字键落在 " + slot + " 上不得直接提交",
                    PinPad.submits(PinPad.Key.NUMPAD_DIGIT, slot));
        }
    }

    @Test public void digitKeysAlwaysAppend() {
        assertTrue(PinPad.appends(PinPad.Key.DIGIT, PinPad.Slot.CONFIRM));
        assertTrue(PinPad.appends(PinPad.Key.DIGIT, PinPad.Slot.NONE));
        assertTrue(PinPad.appends(PinPad.Key.NUMPAD_DIGIT, PinPad.Slot.DIGIT));
    }

    @Test public void nothingElseSubmits() {
        for (PinPad.Slot slot : PinPad.Slot.values()) {
            assertFalse(PinPad.submits(PinPad.Key.OTHER, slot));
            assertFalse(PinPad.submits(PinPad.Key.NAV, slot));
        }
    }

    // ---------------------------------------------------------------- keyCode → 数字

    // android.view.KeyEvent 在 JVM 单测里不可用，这里用真实常量值钉住映射。
    private static final int KEYCODE_0 = 7;      // KeyEvent.KEYCODE_0
    private static final int KEYCODE_9 = 16;     // KeyEvent.KEYCODE_9
    private static final int KEYCODE_NUMPAD_0 = 144;
    private static final int KEYCODE_NUMPAD_9 = 153;
    private static final int KEYCODE_DPAD_CENTER = 23;

    @Test public void plainDigitKeysResolve() {
        assertEquals(0, PinPad.digitOf(KEYCODE_0, KEYCODE_0, KEYCODE_NUMPAD_0));
        assertEquals(9, PinPad.digitOf(KEYCODE_9, KEYCODE_0, KEYCODE_NUMPAD_0));
        assertEquals(5, PinPad.digitOf(KEYCODE_0 + 5, KEYCODE_0, KEYCODE_NUMPAD_0));
    }

    @Test public void numpadDigitKeysResolve() {
        assertEquals(0, PinPad.digitOf(KEYCODE_NUMPAD_0, KEYCODE_0, KEYCODE_NUMPAD_0));
        assertEquals(9, PinPad.digitOf(KEYCODE_NUMPAD_9, KEYCODE_0, KEYCODE_NUMPAD_0));
    }

    /** 方向键 / CENTER 不能被当成数字输入 —— 这正是「误触即锁」的第一环。 */
    @Test public void navigationAndConfirmAreNotDigits() {
        assertEquals(-1, PinPad.digitOf(KEYCODE_DPAD_CENTER, KEYCODE_0, KEYCODE_NUMPAD_0));
        assertEquals(-1, PinPad.digitOf(19, KEYCODE_0, KEYCODE_NUMPAD_0)); // KEYCODE_DPAD_UP
        assertEquals(-1, PinPad.digitOf(20, KEYCODE_0, KEYCODE_NUMPAD_0)); // KEYCODE_DPAD_DOWN
        assertEquals(-1, PinPad.digitOf(21, KEYCODE_0, KEYCODE_NUMPAD_0)); // KEYCODE_DPAD_LEFT
        assertEquals(-1, PinPad.digitOf(22, KEYCODE_0, KEYCODE_NUMPAD_0)); // KEYCODE_DPAD_RIGHT
        assertEquals(-1, PinPad.digitOf(66, KEYCODE_0, KEYCODE_NUMPAD_0)); // KEYCODE_ENTER
    }

    // ---------------------------------------------------------------- 焦点邻居表

    @Test public void digitIndexMatchesTheKeypadLayout() {
        assertEquals(0, PinPad.indexOf("1"));
        assertEquals(8, PinPad.indexOf("9"));
        assertEquals(9, PinPad.indexOf("0"));
        assertEquals(-1, PinPad.indexOf(""));
        assertEquals(-1, PinPad.indexOf("10"));
        assertEquals(-1, PinPad.indexOf("x"));
    }

    @Test public void gridWiresRowsAndColumnsSymmetrically() {
        PinPad.Neighbors n = PinPad.grid();
        for (int i = 0; i < 9; i++) {
            if (i % 3 > 0) {
                assertEquals("格子 " + i + " 的左边", i - 1, n.left(i));
            }
            if (i % 3 < 2) {
                assertEquals("格子 " + i + " 的右边", i + 1, n.right(i));
            }
            if (i >= 3) {
                assertEquals("格子 " + i + " 的上边", i - 3, n.up(i));
            }
            if (i < 6) {
                assertEquals("格子 " + i + " 的下边", i + 3, n.down(i));
            }
        }
        // 邻居关系必须双向一致，否则从 A 能挪到 B、从 B 挪不回 A（家长会「卡住」）
        for (int i = 0; i < 10; i++) {
            int l = n.left(i);
            if (l >= 0) assertEquals("左邻双向一致 " + i, i, n.right(l));
            int u = n.up(i);
            if (u >= 0) assertEquals("上邻双向一致 " + i, i, n.down(u));
        }
    }

    @Test public void bottomRowFallsIntoTheZeroKey() {
        PinPad.Neighbors n = PinPad.grid();
        assertEquals(9, n.down(6));
        assertEquals(9, n.down(7));
        assertEquals(9, n.down(8));
        assertEquals(7, n.up(9));
        // 「0」左右是空位，不能假装有邻居（否则方向键会撞进不可聚焦的空格）
        assertEquals(-1, n.left(9));
        assertEquals(-1, n.right(9));
    }

    /**
     * 邻接表里不该出现「自己指自己」或越界下标 —— 那会让方向键原地打转。
     */
    @Test public void noSelfLoopsOrOutOfRangeNeighbours() {
        PinPad.Neighbors n = PinPad.grid();
        for (int i = 0; i < 10; i++) {
            for (int v : new int[] {n.left(i), n.right(i), n.up(i), n.down(i)}) {
                if (v < 0) continue;
                assertTrue("越界邻居 " + v, v >= 0 && v < 10);
                assertTrue("自指邻居 " + i, v != i);
            }
        }
    }
}
