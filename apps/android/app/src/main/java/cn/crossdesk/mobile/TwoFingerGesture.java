package cn.crossdesk.mobile;

/**
 * 双指区分滚轮与捏合，三指及以上留给本地画面平移。
 *
 * <p>只比较质心位移和指距变化会把“两指同向但起手不同步”的滑动误判成捏合：
 * 两指分别移动 3/22dp 时质心只走 12.5dp，指距却变了 19dp。因此还比较两指
 * 各自的运动方向：同向判滚动，反向判捏合；起手时另一指还没给出方向，先留在
 * 灰区，确认后再锁定动作，直到触点组合改变或手势取消。
 */
final class TwoFingerGesture {
    enum Mode { UNDECIDED, SCROLL, PINCH, PAN }

    private final float scrollSlop;
    private final float directionSlop;
    private final float pinchSlop;
    private float startFocalX, startFocalY, startSpan;
    private float startX1, startY1, startX2, startY2;
    private Mode mode = Mode.UNDECIDED;

    TwoFingerGesture(float scrollSlop, float pinchSlop) {
        this.scrollSlop = scrollSlop;
        // 单指位移超过半个滚动阈值，方向才算可信，避免抖动参与分类。
        this.directionSlop = scrollSlop * .5f;
        this.pinchSlop = pinchSlop;
    }

    /** 触点组合变化时重建基线；x1/y1、x2/y2 是参与判断的两个触点。 */
    void begin(int contacts, float x1, float y1, float x2, float y2) {
        startX1 = x1;
        startY1 = y1;
        startX2 = x2;
        startY2 = y2;
        startFocalX = (x1 + x2) / 2;
        startFocalY = (y1 + y2) / 2;
        startSpan = span(x1, y1, x2, y2);
        // 三指平移与双指滚轮使用独立的触点组合，缩放比例不参与分类。
        mode = contacts >= 3 ? Mode.PAN : Mode.UNDECIDED;
    }

    Mode update(float x1, float y1, float x2, float y2) {
        if (mode != Mode.UNDECIDED) return mode;

        float focalX = (x1 + x2) / 2, focalY = (y1 + y2) / 2;
        float translation = (float) Math.hypot(focalX - startFocalX, focalY - startFocalY);
        float spacing = Math.abs(span(x1, y1, x2, y2) - startSpan);
        if (translation <= scrollSlop && spacing <= pinchSlop) return Mode.UNDECIDED;

        float d1x = x1 - startX1, d1y = y1 - startY1;
        float d2x = x2 - startX2, d2y = y2 - startY2;
        boolean moved1 = Math.hypot(d1x, d1y) > directionSlop;
        boolean moved2 = Math.hypot(d2x, d2y) > directionSlop;
        if (moved1 && moved2) {
            // 两指位移点积为正即同向滑动；反向张开或收拢才是捏合。
            mode = d1x * d2x + d1y * d2y >= 0 ? Mode.SCROLL : Mode.PINCH;
        } else if (translation > scrollSlop && spacing <= pinchSlop) {
            mode = Mode.SCROLL;
        } else if (spacing > pinchSlop * 1.5f) {
            // 另一指仍未移动，指距已明显拉开：按一指固定的捏合确认。
            mode = Mode.PINCH;
        }
        return mode;
    }

    private static float span(float x1, float y1, float x2, float y2) {
        return (float) Math.hypot(x2 - x1, y2 - y1);
    }
}
