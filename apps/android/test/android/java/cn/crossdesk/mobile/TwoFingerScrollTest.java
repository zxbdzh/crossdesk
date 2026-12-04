package cn.crossdesk.mobile;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 双指手势分类、滚动累积与方向锁定的回归检查。 */
@RunWith(AndroidJUnit4.class)
public class TwoFingerScrollTest {
    @Test public void sameDirectionStartIsNotMistakenForPinch() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        // 两指同向起步但不同步：3/22dp。质心只走 12.5dp，指距却变了 19dp。
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(3, 0, 122, 0));
        // 落后手指也给出同向证据后才锁定滚动，并保留此前累积的位移。
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(40, 0, 159, 0));
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(70, 0, 100, 0));
    }

    @Test public void twoFingersMovingTogetherButUnevenlyScroll() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 0, 100);
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(0, 40, 0, 140));
        // 同向滑动中指距变化不改变已锁定的动作。
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(0, 60, 0, 180));
    }

    @Test public void fingersMovingApartLocksPinchAndNeverScrolls() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(10, 0, 90, 0));
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(0, 0, 120, 0));
    }

    @Test public void oneFixedFingerNeedsAClearStretchBeforePinch() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        // 另一指尚未移动，先留在灰区，避免把轻微不同步当成捏合。
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(0, 0, 120, 0));
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(0, 0, 140, 0));
    }

    @Test public void movementBelowBothThresholdsStaysUndecided() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, -50, 0, 50);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(0, -42, 0, 58));
    }

    @Test public void newContactsResetThePreviousGestureBaseline() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 0, 100);
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(0, 20, 0, 120));
        gesture.begin(2, 200, 300, 300, 300);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(204, 300, 304, 300));
    }

    @Test public void addingAndRemovingThirdFingerKeepsPanningSeparateFromWheelAndPinch() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 0, 100);
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(0, 40, 0, 140));
        gesture.begin(3, 80, 50, 100, 50);
        assertEquals(TwoFingerGesture.Mode.PAN, gesture.update(80, 82, 100, 82));
        gesture.begin(2, 20, 80, 20, 180);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(20, 85, 20, 185));
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(20, 110, 20, 210));
    }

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

    @Test public void changingDirectionWithoutLiftingSwitchesTheAxis() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, 12); // 锁定纵向
        scroll.add(0, 20);
        assertEquals(1, scroll.takeVertical());
        // 不抬手改滑横向：另一轴明显占优后解除上一个主轴。
        scroll.add(100, 0);
        assertEquals(3, scroll.takeHorizontal());
        assertEquals(0, scroll.takeVertical());
    }

    @Test public void slightCrossAxisMovementKeepsTheLockedAxis() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, 12); // 锁定纵向
        scroll.add(0, 20);
        assertEquals(1, scroll.takeVertical());
        scroll.add(20, 0); // 不足一格，不换向
        assertEquals(0, scroll.takeHorizontal());
    }

    @Test public void shortSlideEmitsOneNotchWhenTheFingersLift() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, 30); // 不足一格
        assertEquals(0, scroll.takeVertical());
        assertEquals(1, scroll.flushVertical());
        assertEquals(0, scroll.flushVertical());
    }

    @Test public void tinyRemainderIsNotFlushed() {
        TwoFingerScroll scroll = new TwoFingerScroll(32);
        scroll.add(0, 10);
        assertEquals(0, scroll.flushVertical());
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
