package cn.crossdesk.mobile;

import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ReviewBoundaryTest {
    @Test public void coldOpenComputerKeyboardDoesNotRequestSystemIme() {
        verifyComputerOpen(false);
    }

    @Test public void cachedComputerKeyboardDoesNotRequestSystemIme() {
        verifyComputerOpen(true);
    }

    private static void verifyComputerOpen(boolean cached) {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            RemoteKeyboard keyboard = attachKeyboard(activity);
            var ime = Shadows.shadowOf(activity.getSystemService(InputMethodManager.class));
            var ui = new MobileUi(activity);
            if (cached) {
                keyboard.updateInsets(ui.dp(160),true,0);
                keyboard.updateInsets(0,false,0);
            }
            keyboard.toggleComputer();
            layoutAndIdle(keyboard,600,300);
            assertTrue(keyboard.isOpen());
            assertTrue(keyboard.isComputer());
            if (cached) assertEquals(ui.dp(44)+ui.dp(160),keyboard.preferredHeight());
            assertFalse("Cold-open computer keyboard requested system IME",ime.isSoftInputVisible());

            // 再排一次不同大小，覆盖尺寸改变后排队的回调。
            layoutAndIdle(keyboard,800,400);
            assertTrue(keyboard.isOpen());
            assertTrue(keyboard.isComputer());
            assertFalse("Uncached landscape layout requested system IME",ime.isSoftInputVisible());
        }
    }

    @Test public void explicitSwitchToSystemKeyboardStillRequestsIme() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            RemoteKeyboard keyboard = attachKeyboard(activity);
            var ime = Shadows.shadowOf(activity.getSystemService(InputMethodManager.class));
            keyboard.toggleComputer();
            layoutAndIdle(keyboard,600,300);
            assertFalse(ime.isSoftInputVisible());
            // 真实按钮在标题栏左侧，点击走原有用户切换入口。
            var toolbar = (android.view.ViewGroup)((android.view.ViewGroup)keyboard.getChildAt(0)).getChildAt(1);
            assertTrue(((TextView)toolbar.getChildAt(0)).performClick());
            layoutAndIdle(keyboard,600,300);
            assertTrue("Explicit system switch must request IME",ime.isSoftInputVisible());
            keyboard.updateInsets(new MobileUi(activity).dp(160),true,0);
            layoutAndIdle(keyboard,600,300);
            assertFalse(keyboard.isComputer());
        }
    }

    private static RemoteKeyboard attachKeyboard(Activity activity) {
        RemoteKeyboard keyboard = new RemoteKeyboard(activity,new MobileUi(activity),null,()->{});
        activity.setContentView(keyboard);
        return keyboard;
    }

    private static void layoutAndIdle(View view,int width,int height) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        view.layout(0,0,width,height);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
    }
}
