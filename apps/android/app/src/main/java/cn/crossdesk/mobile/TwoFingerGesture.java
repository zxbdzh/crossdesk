package cn.crossdesk.mobile;

/** 两指移动先区分滚动与捏合，避免轻微指距变化抢走滚动手势。 */
final class TwoFingerGesture {
    enum Mode { UNDECIDED, SCROLL, PINCH }

    private final float scrollSlop;
    private final float pinchSlop;
    private float startFocalX, startFocalY, startSpan;
    private Mode mode = Mode.UNDECIDED;

    TwoFingerGesture(float scrollSlop, float pinchSlop) {
        this.scrollSlop = scrollSlop;
        this.pinchSlop = pinchSlop;
    }

    void begin(float focalX, float focalY, float span) {
        startFocalX = focalX;
        startFocalY = focalY;
        startSpan = span;
        mode = Mode.UNDECIDED;
    }

    Mode update(float focalX, float focalY, float span) {
        if (mode != Mode.UNDECIDED) return mode;

        float translation = (float) Math.hypot(focalX - startFocalX, focalY - startFocalY);
        float spacing = Math.abs(span - startSpan);
        boolean scrollCrossed = translation > scrollSlop;
        boolean pinchCrossed = spacing > pinchSlop;
        if (scrollCrossed && pinchCrossed) {
            // 同一帧都跨过阈值时，比较各自相对阈值的幅度。
            mode = translation / scrollSlop >= spacing / pinchSlop ? Mode.SCROLL : Mode.PINCH;
        } else if (scrollCrossed) {
            mode = Mode.SCROLL;
        } else if (pinchCrossed) {
            mode = Mode.PINCH;
        }
        return mode;
    }
}
