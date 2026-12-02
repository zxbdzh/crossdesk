package cn.crossdesk.mobile;

import android.content.pm.ActivityInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 快捷横屏的会话方向策略：按下锁横屏，再按回到会话默认。 */
@RunWith(AndroidJUnit4.class)
public class RemoteOrientationTest {
    @Test public void togglesLandscapeAndReturnsToDefault() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                RemoteOrientation orientation = new RemoteOrientation(activity);
                orientation.begin(false, true);
                assertFalse(orientation.lockedLandscape());
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, activity.getRequestedOrientation());

                orientation.toggleLandscape();
                assertTrue(orientation.lockedLandscape());
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.getRequestedOrientation());

                orientation.toggleLandscape();
                assertFalse(orientation.lockedLandscape());
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, activity.getRequestedOrientation());
            });
        }
    }

    @Test public void lockedDefaultSwitchesToPortraitFirst() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                RemoteOrientation orientation = new RemoteOrientation(activity);
                orientation.begin(true, true);
                assertTrue(orientation.lockedLandscape());
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.getRequestedOrientation());

                orientation.toggleLandscape();
                assertFalse(orientation.lockedLandscape());
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, activity.getRequestedOrientation());

                orientation.toggleLandscape();
                assertTrue(orientation.lockedLandscape());
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.getRequestedOrientation());
            });
        }
    }

    @Test public void tabletsAndMultiWindowKeepSystemOrientation() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                RemoteOrientation orientation = new RemoteOrientation(activity);
                orientation.begin(false, false);
                assertFalse(orientation.landscapeAvailable());
                orientation.toggleLandscape();
                assertFalse(orientation.lockedLandscape());
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, activity.getRequestedOrientation());
            });
        }
    }
}
