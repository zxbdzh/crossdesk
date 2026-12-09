package cn.crossdesk.mobile;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;

final class RemoteOrientation {
    static final String AUTO_ROTATE = "autoRotate";
    private final Activity activity;
    private boolean autoLandscape;
    private boolean fullScreenPhone;
    /** 本次会话的临时方向覆盖；null 表示沿用会话默认策略，不写入设置。 */
    private Integer override;

    RemoteOrientation(Activity activity) { this.activity = activity; }

    static boolean enabled(SharedPreferences profile, SharedPreferences global) {
        // Older versions only stored a global landscape lock, including for device profiles.
        return profile.getBoolean(AUTO_ROTATE, !global.getBoolean("autoLandscape", false));
    }

    void begin(boolean autoLandscape, boolean fullScreenPhone) {
        this.autoLandscape = autoLandscape;
        this.fullScreenPhone = fullScreenPhone;
        this.override = null;
        apply();
    }

    boolean autoLandscape() { return autoLandscape; }

    /** 快捷横屏只在手机全屏会话可用：平板和多窗口保持系统方向，与设置的锁定逻辑一致。 */
    boolean landscapeAvailable() { return fullScreenPhone; }

    /** 当前是否锁在横屏，驱动菜单按钮的高亮与「横屏/竖屏」文案。 */
    boolean lockedLandscape() {
        if (!fullScreenPhone) return false;
        return override != null
            ? override == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            : autoLandscape;
    }

    /**
     * 快捷横屏：未锁横屏时锁到横屏，已锁横屏时回到会话默认策略。
     * 默认策略本身就是横屏时（设置已开启），先临时锁竖屏，
     * 保证每次按下都有可见变化，再按回到默认横屏。
     */
    void toggleLandscape() {
        if (!fullScreenPhone) return;
        if (lockedLandscape()) {
            // 默认策略已是横屏时先临时锁竖屏；否则回到默认策略（跟随系统）。
            if (autoLandscape) override = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
            else override = null;
        } else {
            override = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        }
        apply();
    }

    void end() {
        autoLandscape = false;
        override = null;
    }

    void update(boolean fullScreenPhone) {
        this.fullScreenPhone = fullScreenPhone;
        apply();
    }

    private void apply() {
        int orientation;
        if (!fullScreenPhone) {
            // 平板和多窗口不受锁定影响，保持跟随设备方向。
            orientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
        } else if (override != null) {
            orientation = override;
        } else {
            orientation = autoLandscape
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
        }
        if (activity.getRequestedOrientation() != orientation) activity.setRequestedOrientation(orientation);
    }
}
