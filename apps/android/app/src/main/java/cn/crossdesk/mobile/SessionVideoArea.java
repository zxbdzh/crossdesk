package cn.crossdesk.mobile;

import android.view.Gravity;
import android.widget.FrameLayout;

/** 远端输入和鼠标条都使用侧栏内侧的局部坐标。 */
@android.annotation.SuppressLint("ViewConstructor")
final class SessionVideoArea extends FrameLayout {
    private final RemoteVideoView video;
    private final MobileUi ui;
    private boolean keyboardOpen;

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

    void setKeyboardOpen(boolean open) {
        if (keyboardOpen == open) return;
        keyboardOpen = open;
        requestLayout();
    }

    static int railWidth(MobileUi ui, int width) { return Math.min(ui.dp(62), width / 4); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        boolean landscape = width > MeasureSpec.getSize(heightSpec);
        int rail = landscape && !keyboardOpen && !video.isPictureInPicture() ? railWidth(ui, width) : 0;
        // 收起工具栏时同步释放占位，让画面和输入区域一起恢复到全宽。
        if (getPaddingRight() != rail) setPadding(0, 0, rail, 0);
        video.setLandscapeLayout(landscape);
        super.onMeasure(widthSpec, heightSpec);
    }
}
