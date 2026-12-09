package cn.crossdesk.mobile;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 双指手势分类、滚动累积与转轴迟滞的回归检查。 */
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




    @Test public void twoFingerTranslationLocksScrollDespiteLaterSpacingChanges() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(0, 8, 100, 8));
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(0, 15, 100, 15));
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(-30, 15, 130, 15));
    }

    @Test public void unevenCoTravelWaitsThenScrolls() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        // 指距先变了 19dp，质心只走了 12.5dp；不能抢锁捏合。
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(3, 0, 122, 0));
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(63, 0, 182, 0));
    }

    @Test public void opposingFingersLockPinchAndNeverSwitchToScroll() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(-5, 0, 105, 0));
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(-10, 0, 110, 0));
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(-10, 80, 110, 80));
    }

    @Test public void oneFingerStationaryAllowsImmediatePinchInEitherDirection() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(0, 0, 180, 0));
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(80, 0, 100, 0));
    }

    @Test public void delayedSecondFingerAndTrueAnchoredPinchCanBeSeparated() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(0, 0, 122, 0));
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(12, 0, 134, 0));
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(2.7f, 0, 121, 0));
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(5, 0, 180, 0));
    }

    @Test public void nonParallelMovesWithCompetingEvidenceWaitForClearerIntent() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        // 指距约变了 23dp，质心约走了 20dp；两证据都过门槛但不足以决定意图。
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(0, 36, 118, 0));
        assertEquals(TwoFingerGesture.Mode.PINCH, gesture.update(0, 36, 182, 0));
    }

    @Test public void rotationWithoutSpacingOrTranslationStaysUndecided() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(50, -50, 50, 50));
    }

    @Test public void addingAndRemovingThirdFingerResetsModeAndBaseline() {
        TwoFingerGesture gesture = new TwoFingerGesture(14, 18);
        gesture.begin(2, 0, 0, 100, 0);
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(0, 40, 100, 40));
        gesture.begin(3, 20, 50, 80, 50);
        assertEquals(TwoFingerGesture.Mode.PAN, gesture.update(20, 50, 160, 70));
        gesture.begin(2, 200, 300, 280, 300);
        assertEquals(TwoFingerGesture.Mode.UNDECIDED, gesture.update(194, 308, 286, 308));
        assertEquals(TwoFingerGesture.Mode.SCROLL, gesture.update(200, 320, 280, 320));
    }

    @Test public void wholeNotchesAreEmittedAndTheRemainderIsKept() {
        TwoFingerScroll scroll = new TwoFingerScroll(16);
        scroll.add(0, 10);
        assertSteps(scroll, 0, 0);
        scroll.add(0, 28); // 38 → 两格，余 6
        assertSteps(scroll, 0, 2);
        assertSteps(scroll, 0, 0);
        scroll.add(0, 10);
        assertSteps(scroll, 0, 1);
    }

    @Test public void naturalScrollSignsArePreservedInBothAxes() {
        TwoFingerScroll scroll = new TwoFingerScroll(16);
        scroll.add(16, 0);
        assertSteps(scroll, 1, 0);
        scroll.add(-16, 0);
        assertSteps(scroll, -1, 0);
        scroll.reset();
        scroll.add(0, 16);
        assertSteps(scroll, 0, 1);
        scroll.add(0, -16);
        assertSteps(scroll, 0, -1);
    }

    @Test public void comparableDiagonalComponentsNeverMixAxes() {
        TwoFingerScroll scroll = new TwoFingerScroll(16);
        scroll.add(0, 16);
        assertSteps(scroll, 0, 1);
        for (int i = 0; i < 4; i++) {
            scroll.add(10, 9);
            assertSteps(scroll, 0, 0);
            scroll.add(6, 7);
            assertSteps(scroll, 0, 1);
        }
        // 斜滑期间的横向噪声不会被加入后续转轴位移。
        scroll.add(8, 0);
        assertSteps(scroll, 0, 0);
        scroll.add(8, 0);
        assertSteps(scroll, 1, 0);
    }

    @Test public void deliberateTurnNeedsOneNotchAndCanSwitchBack() {
        TwoFingerScroll scroll = new TwoFingerScroll(16);
        scroll.add(0, 27); // 原轴剩 11dp
        assertSteps(scroll, 0, 1);
        for (int i = 0; i < 3; i++) {
            scroll.add(4, 2);
            assertSteps(scroll, 0, 0); // 确认转轴前，转向时夹带的原轴 2dp 不会补发。
        }
        scroll.add(4, 2);
        assertSteps(scroll, 1, 0);
        scroll.add(8, 0); // 横轴剩 8dp
        assertSteps(scroll, 0, 0);
        scroll.add(0, -16);
        assertSteps(scroll, 0, -1);
        scroll.add(15, 0); // 旧的 8dp 不会被加到新的转向。
        assertSteps(scroll, 0, 0);
        scroll.add(1, 0);
        assertSteps(scroll, 1, 0);
    }

    @Test public void interruptedAndAlternatingTurnCandidatesDoNotAccumulate() {
        TwoFingerScroll scroll = new TwoFingerScroll(16);
        scroll.add(0, 16);
        assertSteps(scroll, 0, 1);
        for (int i = 0; i < 3; i++) {
            scroll.add(15, 0);
            assertSteps(scroll, 0, 0);
            scroll.add(-15, 0);
            assertSteps(scroll, 0, 0);
        }
        scroll.add(1, 3); // 回到原轴，取消转向候选。
        assertSteps(scroll, 0, 0);
        scroll.add(-8, 0);
        assertSteps(scroll, 0, 0);
        scroll.add(-8, 0);
        assertSteps(scroll, -1, 0);
    }

    @Test public void switchingDiscardsUnconsumedNotchesOnOldAxis() {
        TwoFingerScroll scroll = new TwoFingerScroll(16);
        scroll.add(0, 48);
        scroll.add(16, 0);
        assertSteps(scroll, 1, 0);
    }

    @Test public void resetClearsOldAxisItsNotchesAndPendingTurn() {
        TwoFingerScroll scroll = new TwoFingerScroll(16);
        scroll.add(0, 20);
        scroll.add(15, 0); // 几乎确认的转轴与原轴整格都应被清除。
        scroll.reset();
        assertSteps(scroll, 0, 0);
        scroll.add(3, 0);
        assertSteps(scroll, 0, 0);
        scroll.add(0, 16);
        assertSteps(scroll, 0, 1);
        scroll.add(1, 0);
        assertSteps(scroll, 0, 0);
    }

    private static void assertSteps(TwoFingerScroll scroll, int horizontal, int vertical) {
        assertEquals(horizontal, scroll.takeHorizontal());
        assertEquals(vertical, scroll.takeVertical());
    }
}
