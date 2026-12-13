package cn.crossdesk.mobile;

import android.view.Gravity;
import android.widget.FrameLayout;

/** 远端输入和鼠标条共用工具栏内侧的画面坐标。 */
@android.annotation.SuppressLint("ViewConstructor")
final class SessionVideoArea extends FrameLayout {
    private final RemoteVideoView video;
    private final MobileUi ui;
    private boolean barExpanded, keyboardOpen;

    SessionVideoArea(RemoteVideoView video, MobileUi ui) {
        super(video.getContext());
        this.video = video;
        this.ui = ui;
        addView(video, new LayoutParams(-1, -1));
    }

    void addMouseBar(VirtualMouseBar bar) {
        addView(bar, new LayoutParams(ui.dp(VirtualMouseBar.WIDTH_DP), ui.dp(VirtualMouseBar.HEIGHT_DP),
                Gravity.TOP | Gravity.LEFT));
    }

    void setBarState(boolean expanded, boolean keyboard) {
        if (barExpanded == expanded && keyboardOpen == keyboard) return;
        barExpanded = expanded;
        keyboardOpen = keyboard;
        requestLayout();
    }

    static int railWidth(MobileUi ui, int width) { return Math.min(ui.dp(62), width / 4); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        boolean landscape = width > height;
        // 画面先于控件测量，转屏时须用本轮宽高判断键盘是否挤掉侧栏。
        boolean reserve = barExpanded && !(landscape && keyboardOpen) && !video.isPictureInPicture();
        int rail = landscape && reserve ? railWidth(ui, width) : 0;
        int bottom = !landscape && reserve ? Math.min(height, ui.dp(SessionControls.BAR_HEIGHT_DP)) : 0;
        if (getPaddingRight() != rail || getPaddingBottom() != bottom) setPadding(0, 0, rail, bottom);
        video.setLandscapeLayout(landscape);
        super.onMeasure(widthSpec, heightSpec);
    }
}
