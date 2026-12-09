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

/** 使用真实 MotionEvent 检查入口接线，发送器替换为内存记录，不连接远端。 */
@RunWith(AndroidJUnit4.class)
public class TwoFingerTapInputTest {
    private static final class Input {
        final RemoteVideoView view;
        final List<Integer> flags = new ArrayList<>();
        final List<float[]> positions = new ArrayList<>();
        final Method touch;
        final float density;

        Input(boolean relative) throws Exception {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            density = context.getResources().getDisplayMetrics().density;
            view = new RemoteVideoView(context, (RemoteVideoView.Session) null);
            view.setRelative(relative);
            Field sender = RemoteMouseInput.class.getDeclaredField("sender");
            sender.setAccessible(true);
            sender.set(view.mouseInput, (RemoteMouseInput.Sender) (x, y, flag, wheel) -> {
                flags.add(flag);
                positions.add(new float[]{x, y});
            });
            int size = Math.round(1000 * density);
            view.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY));
            view.layout(0, 0, size, size);
            Method fit = RemoteVideoView.class.getDeclaredMethod("fit");
            fit.setAccessible(true);
            fit.invoke(view);
            touch = RemoteVideoView.class.getDeclaredMethod("touch", MotionEvent.class);
            touch.setAccessible(true);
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

        void down() throws Exception {
            send(MotionEvent.ACTION_DOWN, 1000, new int[]{7}, 200, 400);
            send(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    1050, new int[]{7, 3}, 200, 400, 400, 400);
        }

        void up() throws Exception {
            send(MotionEvent.ACTION_POINTER_UP, 1100, new int[]{7, 3}, 200, 400, 400, 400);
            assertFalse(flags.contains(3));
            send(MotionEvent.ACTION_UP, 1150, new int[]{3}, 400, 400);
        }

        void noClicks() {
            assertFalse(flags.contains(1));
            assertFalse(flags.contains(3));
            assertFalse(flags.contains(4));
        }
    }

    private void onMain(Checked operation) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try { operation.run(); }
            catch (Exception error) { throw new AssertionError(error); }
        });
    }
    private interface Checked { void run() throws Exception; }

    @Test public void absoluteTapUsesMidpointAndNoLeftClick() {
        onMain(() -> {
            Input input = new Input(false);
            input.down();
            input.up();
            assertEquals(List.of(0, 0, 3, 4), input.flags);
            float[] position = input.positions.get(input.positions.size() - 1);
            assertEquals(.3f, position[0], .002f);
            assertEquals((400 - 218.75f) / 562.5f, position[1], .002f);
        });
    }

    @Test public void relativeTapKeepsCurrentCursor() {
        onMain(() -> {
            Input input = new Input(true);
            input.view.mouseInput.move(.7f, .8f);
            // 内存发送器替代 sendMouse 后，同步它原本维护的视图光标坐标。
            for (String name : new String[]{"x", "y"}) {
                Field coordinate = RemoteVideoView.class.getDeclaredField(name);
                coordinate.setAccessible(true);
                coordinate.setFloat(input.view, name.equals("x") ? .7f : .8f);
            }
            input.flags.clear();
            input.down();
            input.up();
            assertEquals(List.of(0, 3, 4), input.flags);
            float[] position = input.positions.get(input.positions.size() - 1);
            assertEquals(.7f, position[0], 0);
            assertEquals(.8f, position[1], 0);
        });
    }

    @Test public void releaseAndVirtualButtonRevisionCancelPendingTap() {
        onMain(() -> {
            Input input = new Input(false);
            input.down();
            input.view.releaseMouse();
            input.up();
            input.noClicks();
            input = new Input(false);
            input.down();
            input.view.mouseInput.virtualButton(true, true);
            input.view.mouseInput.virtualButton(true, false);
            input.flags.clear();
            input.up();
            input.noClicks();
        });
    }

    @Test public void letterboxMidpointCancelsButOneFingerInMarginIsAllowed() {
        onMain(() -> {
            Input input = new Input(false);
            input.send(MotionEvent.ACTION_DOWN, 1000, new int[]{7}, 200, 100);
            input.send(MotionEvent.ACTION_POINTER_DOWN | 256, 1050, new int[]{7, 3}, 200, 100, 400, 100);
            input.send(MotionEvent.ACTION_POINTER_UP, 1100, new int[]{7, 3}, 200, 100, 400, 100);
            input.send(MotionEvent.ACTION_UP, 1150, new int[]{3}, 400, 100);
            input.noClicks();
            input = new Input(false);
            input.send(MotionEvent.ACTION_DOWN, 1000, new int[]{7}, 200, 100);
            input.send(MotionEvent.ACTION_POINTER_DOWN | 256, 1050, new int[]{7, 3}, 200, 100, 400, 400);
            input.send(MotionEvent.ACTION_POINTER_UP, 1100, new int[]{7, 3}, 200, 100, 400, 400);
            input.send(MotionEvent.ACTION_UP, 1150, new int[]{3}, 400, 400);
            assertEquals(List.of(0, 3, 4), input.flags);
        });
    }

    @Test public void historicalMovementAndSystemCancelPreventRightClick() {
        onMain(() -> {
            Input input = new Input(false);
            input.down();
            MotionEvent move = input.event(MotionEvent.ACTION_MOVE, 1060, new int[]{7, 3}, 211, 400, 411, 400);
            MotionEvent.PointerCoords[] returned = {new MotionEvent.PointerCoords(), new MotionEvent.PointerCoords()};
            move.getPointerCoords(0, returned[0]);
            move.getPointerCoords(1, returned[1]);
            returned[0].x = 200 * input.density;
            returned[1].x = 400 * input.density;
            move.addBatch(1070, returned, 0);
            try { input.touch.invoke(input.view, move); }
            finally { move.recycle(); }
            input.up();
            input.noClicks();
            input = new Input(false);
            input.down();
            input.send(MotionEvent.ACTION_CANCEL, 1080, new int[]{7, 3}, 200, 400, 400, 400);
            input.up();
            input.noClicks();
        });
    }
}
