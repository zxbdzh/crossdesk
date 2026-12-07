package cn.crossdesk.mobile;

import android.view.Gravity;
import android.widget.FrameLayout;

/** 远端输入和鼠标条都使用侧栏内侧的局部坐标。 */
@android.annotation.SuppressLint("ViewConstructor")
final class SessionVideoArea extends FrameLayout {
    private final RemoteVideoView video;
    private final MobileUi ui;
    // 栏收起时占位归零，画面和触摸坐标一起恢复全宽。
    private boolean barVisible = true;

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

    void setBarVisible(boolean visible) {
        if (barVisible == visible) return;
        barVisible = visible;
        requestLayout();
    }

    static int railWidth(MobileUi ui, int width) { return Math.min(ui.dp(62), width / 4); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        boolean landscape = width > MeasureSpec.getSize(heightSpec);
        // 横屏固定侧栏独立占位，画面宽度等于屏宽减栏宽。
        int rail = landscape && barVisible && !video.isPictureInPicture() ? railWidth(ui, width) : 0;
        if (getPaddingRight() != rail) setPadding(0, 0, rail, 0);
        video.setLandscapeLayout(landscape);
        super.onMeasure(widthSpec, heightSpec);
    }
}
