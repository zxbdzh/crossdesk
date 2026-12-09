package cn.crossdesk.mobile;

import android.content.Context;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** 双指滚轮使用当前有效指针：绝对模式跟屏上虚拟鼠标，相对模式保留光标。 */
@RunWith(AndroidJUnit4.class)
public class TwoFingerWheelInputTest {
    private static final class Input {
        final RemoteVideoView view;
        final List<float[]> wheels = new ArrayList<>();
        final Method touch;
        final float density;

        Input(boolean relative, boolean virtualMouse) throws Exception {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            density = context.getResources().getDisplayMetrics().density;
            view = new RemoteVideoView(context, (RemoteVideoView.Session) null);
            view.setRelative(relative);
            view.pointerSink = (x, y, flag, wheel) -> wheels.add(new float[]{x, y, flag, wheel});
            Field sender = RemoteMouseInput.class.getDeclaredField("sender");
            sender.setAccessible(true);
            sender.set(view.mouseInput, (RemoteMouseInput.Sender) (x, y, flag, wheel) -> { });
            int size = Math.round(1000 * density);
            view.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY));
            view.layout(0, 0, size, size);
            Method fit = RemoteVideoView.class.getDeclaredMethod("fit");
            fit.setAccessible(true);
            fit.invoke(view);
            if (virtualMouse) {
                view.positionMouseBar(new VirtualMouseBar(new MobileUi(context), view.mouseInput), size, size);
                set("virtualX", .7f);
                set("virtualY", .6f);
            }
            set("x", .2f);
            set("y", .3f);
            touch = RemoteVideoView.class.getDeclaredMethod("touch", MotionEvent.class);
            touch.setAccessible(true);
        }

        void set(String name, float value) throws Exception {
            Field field = RemoteVideoView.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setFloat(view, value);
        }

        float get(String name) throws Exception {
            Field field = RemoteVideoView.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.getFloat(view);
        }

        void send(int action, long time, int[] ids, float... points) throws Exception {
            MotionEvent event = event(action, time, ids, points);
            try { touch.invoke(view, event); }
            finally { event.recycle(); }
        }

        MotionEvent event(int action, long time, int[] ids, float... points) {
            MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[ids.length];
            MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[ids.length];
            for (int i = 0; i < ids.length; i++) {
                properties[i] = new MotionEvent.PointerProperties();
                properties[i].id = ids[i];
                properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                coords[i] = new MotionEvent.PointerCoords();
                coords[i].x = points[2 * i] * density;
                coords[i].y = points[2 * i + 1] * density;
                coords[i].pressure = coords[i].size = 1;
            }
            return MotionEvent.obtain(1000, time, action, ids.length, properties, coords,
                    0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        }

        /** 两指同向下滑 40dp 触发一格纵向滚轮。 */
        void scrollDown() throws Exception {
            send(MotionEvent.ACTION_DOWN, 1000, new int[]{7}, 200, 400);
            send(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    1010, new int[]{7, 3}, 200, 400, 400, 400);
            send(MotionEvent.ACTION_MOVE, 1020, new int[]{7, 3}, 200, 440, 400, 440);
        }

        float[] lastWheel() {
            assertFalse(wheels.isEmpty());
            return wheels.get(wheels.size() - 1);
        }
    }

    private void onMain(Checked operation) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try { operation.run(); }
            catch (Exception error) { throw new AssertionError(error); }
        });
    }
    private interface Checked { void run() throws Exception; }

    @Test public void absoluteWheelUsesTheVirtualPointerInsteadOfTheStaleTapPoint() {
        onMain(() -> {
            Input input = new Input(false, true);
            input.scrollDown();
            float[] wheel = input.lastWheel();
            assertEquals(7, wheel[2], 0);
            assertEquals(.7f, wheel[0], 0);
            assertEquals(.6f, wheel[1], 0);
        });
    }

    @Test public void absoluteWheelWithoutTheBarUsesTheCurrentPointer() {
        onMain(() -> {
            Input input = new Input(false, false);
            input.scrollDown();
            float[] wheel = input.lastWheel();
            assertEquals(7, wheel[2], 0);
            assertEquals(input.get("x"), wheel[0], 0);
            assertEquals(input.get("y"), wheel[1], 0);
        });
    }

    @Test public void relativeWheelStaysOnTheCursorInsteadOfJumpingToTheGestureCenter() {
        onMain(() -> {
            Input input = new Input(true, false);
            input.set("x", .7f);
            input.set("y", .8f);
            input.scrollDown();
            float[] wheel = input.lastWheel();
            assertEquals(7, wheel[2], 0);
            assertEquals(.7f, wheel[0], 0);
            assertEquals(.8f, wheel[1], 0);
        });
    }

    @Test public void pinchCompensatesFocalDriftWhenOneFingerStaysPut() {
        onMain(() -> {
            Input input = new Input(false, false);
            input.view.zoomLocally(2);
            Field field = RemoteVideoView.class.getDeclaredField("viewport");
            field.setAccessible(true);
            RemoteViewport viewport = (RemoteViewport) field.get(input.view);
            float fixedX = 300 * input.density, fixedY = 300 * input.density;
            float beforeX = viewport.normalizedX(fixedX), beforeY = viewport.normalizedY(fixedY);
            input.send(MotionEvent.ACTION_DOWN, 1000, new int[]{7}, 300, 300);
            input.send(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    1010, new int[]{7, 3}, 300, 300, 500, 500);
            // 第一指固定，第二指拉开：质心随之外移，固定手指下的内容不应漂移。
            input.send(MotionEvent.ACTION_MOVE, 1020, new int[]{7, 3}, 300, 300, 700, 700);
            assertEquals(beforeX, viewport.normalizedX(fixedX), .001f);
            assertEquals(beforeY, viewport.normalizedY(fixedY), .001f);
        });
    }
}
