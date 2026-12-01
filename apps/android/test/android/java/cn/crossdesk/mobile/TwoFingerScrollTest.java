package cn.crossdesk.mobile;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 双指滚动累积、方向与主方向锁定的回归检查。 */
@RunWith(AndroidJUnit4.class)
public class TwoFingerScrollTest {
    @Test public void wholeNotchesAreEmittedAndTheRemainderIsKept() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, 20);
        assertEquals(0, scroll.takeVertical());
        scroll.add(0, 20); // 40 → 一格，余 8
        assertEquals(1, scroll.takeVertical());
        assertEquals(0, scroll.takeVertical());
        scroll.add(0, 24); // 8 + 24 → 一格
        assertEquals(1, scroll.takeVertical());
    }

    @Test public void fingerDownScrollsUpAndFingerLeftScrollsRight() {
        TwoFingerScroll vertical = new TwoFingerScroll(32);
        vertical.add(0, 40);
        assertEquals(1, vertical.takeVertical());
        TwoFingerScroll horizontal = new TwoFingerScroll(32);
        horizontal.add(40, 0);
        assertEquals(1, horizontal.takeHorizontal());
    }

    @Test public void firstDominantDirectionLocksTheAxisForTheGesture() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, 12); // 锁定纵向
        scroll.add(0, 20);
        assertEquals(1, scroll.takeVertical());
        scroll.add(100, 0); // 已锁纵向，横向位移被忽略
        assertEquals(0, scroll.takeHorizontal());
        assertEquals(0, scroll.takeVertical());
    }

    @Test public void resetClearsAccumulationAndAxis() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(40, 0);
        scroll.reset();
        assertEquals(0, scroll.takeHorizontal());
        scroll.add(0, 40);
        assertEquals(1, scroll.takeVertical());
    }

    @Test public void upwardFingerEmitsNegativeNotches() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, -40);
        assertEquals(-1, scroll.takeVertical());
    }

    @Test public void tinyMovementBelowTheAxisThresholdDoesNotScroll() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, 7); // 小于 8dp 的方向判定阈值
        assertEquals(0, scroll.takeVertical());
    }
}
