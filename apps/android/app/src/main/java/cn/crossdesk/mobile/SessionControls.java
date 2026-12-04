package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.view.*;
import android.widget.*;
import java.util.function.IntConsumer;
import static cn.crossdesk.mobile.MobileUi.*;

/** Android session rail, operation drawer and existing input overlays. */
@android.annotation.SuppressLint("ViewConstructor")
final class SessionControls extends FrameLayout {
    interface Actions {
        void disconnect(); void display(); void clipboard(); void key(int code);
        void chord(int code,int[] modifiers); void shortcut(int code); void text(String value); void mute(); void mouse();
        default boolean textEdit(int deletions,String value){return false;}
        void videoSettings(int field,int value);
        void retryVideoSettings();
        default void displayResolution(RemoteDisplayResolutions.Mode mode) { }
        void sendFile(); void saveFile(); void secureAttention();
        default void togglePrivacy() { }
        // 快捷横屏：仅手机全屏会话可用，状态由会话方向策略提供。
        default boolean landscapeAvailable() { return false; }
        default boolean landscapeLocked() { return false; }
        default void toggleLandscape() { }
    }
    static final String RAIL_LEFT = "sessionRailLeft";
    private enum Page {
        PANEL("操作面板"), MOUSE("鼠标"), INPUT("操作"), DISPLAY("显示"),
        TRANSFER("声音与传输"), SYSTEM("系统"), VIDEO("画面设置"), NETWORK("网络状态"), ZOOM("本机缩放");
        final String title;
        Page(String title) { this.title = title; }
        Page parent() {
            switch (this) {
                case PANEL: case MOUSE: return null;
                case VIDEO: case ZOOM: return DISPLAY;
                case NETWORK: return SYSTEM;
                default: return PANEL;
            }
        }
    }
    private final MobileUi ui;
    private final Actions actions;
    private final View handle;
    private final MobileUi.Icon handleIcon;
    private final LinearLayout rail, waiting;
    private final ScrollView railScroll;
    private final View[] railButtons = new View[4];
    private final TextView[] railCaptions = new TextView[4];
    // 画面顶部的常驻状态条：分辨率、帧率、画面延时，点击进入网络状态页。
    private final LinearLayout statusBar;
    private final TextView statusText;
    private final MobileUi.Icon statusPrivacyIcon;
    // 有画面后状态条才该出现；面板打开期间临时隐藏，关闭时按此恢复。
    private boolean statusReady;
    private final Rect hitRect = new Rect();
    private LinearLayout menu;
    private FrameLayout drawer;
    private ImageView menuBlur;
    private final Rect backdropBounds=new Rect();
    private int backdropRequest;
    private View shield;
    private final RemoteKeyboard keyboard;
    private final IntConsumer keyboardInsetChanged;
    private VirtualMouseBar mouseBar;
    private boolean mouseVisible = true, pictureInPicture;
    private final ViewTreeObserver.OnGlobalLayoutListener legacyKeyboardLayout=this::legacyKeyboardLayout;
    private void legacyKeyboardLayout(){
        if(android.os.Build.VERSION.SDK_INT>=30)return;
        android.graphics.Rect visible=new android.graphics.Rect();getWindowVisibleDisplayFrame(visible);
        int height=Math.max(0,getRootView().getHeight()-visible.bottom);
        keyboardInsets(height,height>ui.dp(80),0);
    }
    private TextView videoFeedback,resolutionButton,resolutionFeedback;
    private RemoteDisplayResolutions resolutions=new RemoteDisplayResolutions();
    private int resolutionDisplay;
    private android.app.AlertDialog resolutionDialog;
    private RemotePrivacyScreen privacy=new RemotePrivacyScreen();
    private final LinearLayout privacyNotice;
    private final TextView privacyNoticeText;
    private int videoBottom;
    private View privacyButton;
    private MobileUi.Icon privacyIcon;
    private TextView privacyFeedback,privacyCaption;
    private TextView transferLabel,saveFileButton;
    private String transferStatus="";
    private boolean hasReceivedFile;
    private Page menuPage;
    private RemoteNetworkStatistics.Snapshot network=new RemoteNetworkStatistics().snapshot(0);
    private RemoteVideoSettings settings=new RemoteVideoSettings(1);
    private final java.util.List<SettingRow> settingRows=new java.util.ArrayList<>();
    private TextView[][] trafficCells;
    private LinearLayout[] trafficRows;
    private static final int CONNECTION_MODE = 4, LOCAL_ENDPOINT = 5, REMOTE_ENDPOINT = 6, ENCRYPTION = 7;
    private TextView[] networkDetails;
    private boolean endpointsExpanded;
    private View encryptionLock,encryptionOpen;
    private boolean muted,relative=true,secureAttentionVisible;
    private boolean dockedLeft, railOpen;
    private float handleCenter = .5f;

    SessionControls(Context context,MobileUi ui,IntConsumer keyboardInsetChanged,Actions actions){
        super(context);this.ui=ui;this.actions=actions;
        dockedLeft=context.getSharedPreferences("settings",Context.MODE_PRIVATE).getBoolean(RAIL_LEFT,false);
        this.keyboardInsetChanged = keyboardInsetChanged;
        keyboard=new RemoteKeyboard(context,ui,actions,()->{requestLayout();positionMouse();});
        addView(keyboard,new LayoutParams(-1,ui.dp(44),Gravity.BOTTOM));
        // This container must remain transparent to remote touch outside its controls.
        waiting=ui.column();waiting.setMinimumWidth(ui.dp(200));waiting.setGravity(Gravity.CENTER);waiting.setPadding(ui.dp(20),ui.dp(20),ui.dp(20),ui.dp(20));waiting.setBackground(ui.background(0xB0202024,14));
        ProgressBar progress=new ProgressBar(context);progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));waiting.addView(progress,ui.size(28,28));ui.gap(waiting,12);TextView message=ui.text(L10n.tr("等待远端画面…"),14,false);message.setTextColor(Color.WHITE);message.setGravity(Gravity.CENTER);waiting.addView(message);addView(waiting,new LayoutParams(-2,-2,Gravity.CENTER));
        privacyNotice = ui.row();
        android.graphics.drawable.GradientDrawable noticeBackground = ui.background(0xF224262B, 14);
        noticeBackground.setStroke(ui.dp(1), 0xFF46494F);
        privacyNotice.setBackground(noticeBackground);
        privacyNotice.setPadding(ui.dp(14), 0, 0, 0);
        // Taps on the warning must not reach the remote desktop behind it.
        privacyNotice.setClickable(true);
        privacyNotice.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        privacyNoticeText = ui.text("", 14, false);
        privacyNotice.addView(ui.icon("eye", 0xFFFFC56D), ui.size(20, 20));
        privacyNoticeText.setTextColor(Color.WHITE);
        privacyNoticeText.setPadding(ui.dp(10), ui.dp(9), 0, ui.dp(9));
        privacyNoticeText.setMaxWidth(ui.dp(420));
        privacyNoticeText.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        privacyNotice.addView(privacyNoticeText, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton dismissNotice = new ImageButton(context, null, android.R.attr.borderlessButtonStyle);
        dismissNotice.setImageResource(android.R.drawable.ic_menu_close_clear_cancel);
        dismissNotice.setColorFilter(0xFFD4D6DA);
        dismissNotice.setScaleType(ImageView.ScaleType.FIT_CENTER);
        dismissNotice.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        dismissNotice.setContentDescription(L10n.tr("知道了"));
        dismissNotice.setOnClickListener(v -> privacyNotice.setVisibility(GONE));
        privacyNotice.addView(dismissNotice, ui.size(48, 48));
        LayoutParams noticeLayout = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        noticeLayout.setMargins(ui.dp(12), 0, ui.dp(12), 0);
        privacyNotice.setVisibility(GONE);
        addView(privacyNotice, noticeLayout);
        // 常驻状态条独立于面板：连接出画面后一直可见，数据沿用每秒一次的网络统计。
        statusBar=ui.row();
        statusBar.setBackground(ui.background(0xB0202024,12));
        statusBar.setPadding(ui.dp(10),ui.dp(5),ui.dp(12),ui.dp(5));
        statusPrivacyIcon=ui.icon("eye_off",0xFFFFC56D);
        statusPrivacyIcon.setVisibility(GONE);
        statusBar.addView(statusPrivacyIcon,ui.size(15,15));
        statusText=ui.text("",12,false);
        statusText.setTextColor(Color.WHITE);
        statusText.setFontFeatureSettings("tnum");
        LinearLayout.LayoutParams statusTextParams=new LinearLayout.LayoutParams(-2,-2);
        statusTextParams.leftMargin=ui.dp(6);
        statusBar.addView(statusText,statusTextParams);
        statusBar.setClickable(true);statusBar.setFocusable(true);
        statusBar.setOnClickListener(v->openMenu(Page.NETWORK));
        statusBar.setVisibility(GONE);
        LayoutParams statusParams=new LayoutParams(-2,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        statusParams.topMargin=ui.dp(8);
        addView(statusBar,statusParams);
        rail=ui.column();
        railScroll=new ScrollView(context);railScroll.setVisibility(GONE);
        railScroll.setVerticalScrollBarEnabled(false);railScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        railScroll.addView(rail,new ScrollView.LayoutParams(-1,-2));
        String[] labels={"键盘","鼠标","显示","操作面板"};
        String[] icons={"keyboard","mouse","display","sliders"};
        Runnable[] clicks={this::toggleKeyboard,()->openMenu(Page.MOUSE),
                ()->openMenu(Page.DISPLAY),()->openMenu(Page.PANEL)};
        for(int i=0;i<labels.length;i++){
            LinearLayout button=ui.column();button.setGravity(Gravity.CENTER);
            button.setPadding(ui.dp(2),0,ui.dp(2),0);
            button.setBackground(ui.background(0xF5FFFFFF,9));
            button.setFocusable(true);
            button.setContentDescription(L10n.tr(labels[i]));
            button.addView(ui.icon(icons[i],INK),ui.size(18,18));
            ui.gap(button,3);
            TextView caption=ui.text(L10n.tr(labels[i]),11,true);caption.setGravity(Gravity.CENTER);
            caption.setMaxLines(2);
            caption.setAutoSizeTextTypeUniformWithConfiguration(8,11,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            button.addView(caption,ui.size(-1,22));railCaptions[i]=caption;
            int index=i;button.setOnClickListener(v->{
                String reason=index<2?railReason(index):null;
                if(reason!=null)Toast.makeText(getContext(),reason,Toast.LENGTH_SHORT).show();
                else clicks[index].run();
            });
            if(i>0)ui.gap(rail,3);
            rail.addView(button,ui.size(-1,49));railButtons[i]=button;
        }
        addView(railScroll,new LayoutParams(ui.dp(74),-2));
        handle=ui.iconButton("back","",()->setRailOpen(!railOpen));
        android.graphics.drawable.GradientDrawable grip=ui.background(0xE8212834,0);
        float r=ui.dp(10);
        grip.setCornerRadii(dockedLeft?new float[]{0,0,r,r,r,r,0,0}:new float[]{r,r,0,0,0,0,r,r});
        ((FrameLayout)handle).removeAllViews();
        // 留出明确的边缘方向，左右停靠只镜像箭头和位置。
        grip.setStroke(ui.dp(1),0x5578879B);handle.setBackground(grip);
        handleIcon=ui.icon("back",Color.WHITE);
        ((FrameLayout)handle).addView(handleIcon,new LayoutParams(ui.dp(14),ui.dp(14),Gravity.CENTER));
        addView(handle,new LayoutParams(ui.dp(20),ui.dp(96)));
        setRailOpen(false);
        dragHandle();
    }
    void setRelative(boolean value){relative=value;refreshMenu(Page.MOUSE);}
    void setHostPlatform(String platform){
        keyboard.setPlatform(platform);
        boolean visible="windows".equals(platform);
        if(secureAttentionVisible==visible)return;
        secureAttentionVisible=visible;
        refreshMenu(Page.SYSTEM);
    }
    private NativeSession gameSession;
    private RemoteVideoView gameVideo;
    private GamePadView gamePad;
    private boolean gameActive;

    void attachGamePad(NativeSession session, RemoteVideoView video) {
        gameSession = session;
        gameVideo = video;
        video.setStreamFrameRate(settings.applied.frameRate);
    }
    private void toggleNativeTouch() {
        gameVideo.setNativeTouch(!gameVideo.nativeTouchEnabled());
        refreshTouchCapability();
    }
    private void toggleLandscape() {
        actions.toggleLandscape();
        refreshMenu(Page.DISPLAY);
        refreshMenu(Page.PANEL);
    }
    void refreshTouchCapability() {
        if (gameVideo == null) return;
        if (!gameSession.supportsNativeTouch() && gameVideo.nativeTouchEnabled()) gameVideo.setNativeTouch(false);
        positionMouse();
        updateRailAvailability();
        refreshMenu(Page.INPUT);
        refreshMenu(Page.MOUSE);
    }
    private void toggleGame() {
        closeMenu(); closeKeyboard(); cancelMouseInput();
        gameActive = !gameActive;
        gameVideo.setGameMode(gameActive);
        if (gamePad == null) {
            gamePad = new GamePadView(getContext(), gameSession);
            addView(gamePad, 0, new LayoutParams(-1, -1));
        }
        gamePad.setVisibility(gameActive && waiting.getVisibility() == GONE ? VISIBLE : GONE);
        updateRailAvailability();
        positionMouse();
    }
    void attachMouseBar(FrameLayout safeArea, int controlsIndex, VirtualMouseBar bar) {
        mouseBar=bar;
        // 保留鼠标条与远端画面的分指触摸；侧栏、面板和键盘在它上方。
        safeArea.addView(bar,controlsIndex,new FrameLayout.LayoutParams(ui.dp(VirtualMouseBar.WIDTH_DP),ui.dp(VirtualMouseBar.HEIGHT_DP),Gravity.TOP|Gravity.LEFT));
        // 保留包 1 之前鼠标条自身的拖动阈值与跟随方式。
        drag(bar.dragHandle,4,(dx,dy)->gameVideo.moveMouseBar(dx,dy),null);
        bar.setVisibility(GONE);
    }
    void cancelMouseInput(){if(gameVideo!=null)gameVideo.releaseMouse();if(mouseBar!=null)mouseBar.cancelInput(); if(gameActive)gamePad.release();}
    void setPictureInPicture(boolean value){
        pictureInPicture=value;
        if(value){cancelMouseInput();setRailOpen(false);closeMenu();closeKeyboard();}
        setVisibility(value?GONE:VISIBLE);positionMouse();
    }
    private void toggleMouse(){cancelMouseInput();mouseVisible=!mouseVisible;positionMouse();refreshMenu(Page.MOUSE);refreshMenu(Page.PANEL);}
    private void positionMouse(){
        if(mouseBar==null)return;
        // 横屏面板会铺到画面底部，鼠标条压住最后一行，打开面板期间一并隐藏。
        boolean visible=!gameActive&&(gameVideo==null||!gameVideo.nativeTouchEnabled())&&!pictureInPicture&&mouseVisible&&waiting.getVisibility()==GONE&&drawer==null;
        if (!visible) {
            if (mouseBar.getVisibility() == VISIBLE) cancelMouseInput();
            mouseBar.setVisibility(GONE);
            gameVideo.positionMouseBar(null, 0, 0);
            return;
        }
        float height = ui.dp(VirtualMouseBar.HEIGHT_DP);
        float maxY = getHeight() - height - ui.dp(8);
        if (keyboard.isOpen() && keyboard.getHeight() > 0)
            maxY = Math.min(maxY, keyboard.getY() - height - ui.dp(6));
        gameVideo.positionMouseBar(mouseBar, getWidth() - ui.dp(VirtualMouseBar.WIDTH_DP + 8), maxY);
        mouseBar.setVisibility(VISIBLE);
    }
    void setMuted(boolean value){muted=value;refreshMenu(Page.TRANSFER);refreshMenu(Page.PANEL);}
    void videoSize(int width,int height){waiting.setVisibility(GONE);if(gameActive)gamePad.setVisibility(VISIBLE);positionMouse();
        // 有画面后才显示状态条，避免等待页上出现「— · 0 FPS」。
        statusReady=true;statusBar.setVisibility(VISIBLE);renderStatusBar();}
    void resetVideoStatistics(){statistics(new RemoteNetworkStatistics.Snapshot(network.report,0,0,0,Double.NaN,network.rtt,network.remoteEncoder,network.localDecoder));}
    void statistics(RemoteNetworkStatistics.Snapshot value){network=value;renderNetwork();renderStatusBar();}
    void videoSettings(RemoteVideoSettings value){
        settings=value;
        if(gameVideo!=null)gameVideo.setStreamFrameRate(value.applied.frameRate);
        renderVideoSettings();
    }
    void displayResolutions(RemoteDisplayResolutions value,int display){resolutions=value;resolutionDisplay=display;renderResolutions();}
    void privacyScreen(RemotePrivacyScreen value){privacy=value;renderPrivacy();renderStatusBar();}

    /** 状态条只读现有统计快照，不新增宿主回调；每秒最多刷新一次文本。 */
    private void renderStatusBar() {
        if (statusBar == null) return;
        String text = network.resolution() + " · " + network.fps + " FPS · " + RemoteNetworkStatistics.latency(network.latency);
        if (!android.text.TextUtils.equals(statusText.getText(), text)) statusText.setText(text);
        boolean privacyOn = privacy.enabled(android.os.SystemClock.elapsedRealtime());
        statusPrivacyIcon.setVisibility(privacyOn ? VISIBLE : GONE);
        // 读屏描述复用现有「网络状态」文案，不新增翻译键。
        statusBar.setContentDescription(L10n.tr("网络状态") + "：" + text);
    }
    void videoBottomChanged(int bottom) {
        if (bottom == videoBottom) return;
        videoBottom = bottom;
        positionPrivacyNotice();
    }

    private void positionPrivacyNotice() {
        if (privacyNotice.getVisibility() != VISIBLE || privacyNotice.getHeight() == 0) return;
        int gap = ui.dp(12);
        int limit = keyboard.isOpen() ? keyboard.getTop() : getHeight();
        int lowestTop = limit - privacyNotice.getHeight() - gap;
        // Use the letterbox below the video when available, or overlay its lower edge.
        float y = videoBottom > 0 ? Math.min(videoBottom + gap, lowestTop) : lowestTop;
        // 状态条占据顶部，提示条整体下移到它下方，避免互相遮挡。
        if (statusBar.getVisibility() == VISIBLE)
            y = Math.max(y, statusBar.getY() + statusBar.getHeight() + gap);
        y = aboveOverlappingControl(y, mouseBar, gap);
        y = aboveOverlappingControl(y, handle, gap);
        y = aboveOverlappingControl(y, railScroll, gap);
        privacyNotice.setY(Math.max(0, y));
    }

    private float aboveOverlappingControl(float y, View control, int gap) {
        if (control != null && control.getVisibility() == VISIBLE &&
                privacyNotice.getRight() > control.getX() && privacyNotice.getLeft() < control.getX() + control.getWidth() &&
                y + privacyNotice.getHeight() > control.getY() && y < control.getY() + control.getHeight()) {
            return control.getY() - privacyNotice.getHeight() - gap;
        }
        return y;
    }
    void fileStatus(String status,boolean received){transferStatus=status;hasReceivedFile=received;renderFileStatus();}
    private void renderFileStatus(){
        if(transferLabel!=null){transferLabel.setText(transferStatus);transferLabel.setVisibility(transferStatus.isEmpty()?GONE:VISIBLE);}
        if(saveFileButton!=null)saveFileButton.setVisibility(hasReceivedFile?VISIBLE:GONE);
    }
    private void setRailOpen(boolean open) {
        railOpen=open;
        // 工具条常驻：紧凑态只保留图标，展开态追加文字；不再整条隐藏。
        for(int i=0;i<railButtons.length;i++){
            View button=railButtons[i];TextView caption=railCaptions[i];
            if(button==null||caption==null)continue;
            caption.setVisibility(open?VISIBLE:GONE);
            ViewGroup.LayoutParams params=button.getLayoutParams();
            if(params!=null){params.height=ui.dp(open?49:40);button.setLayoutParams(params);}
        }
        railScroll.setVisibility(VISIBLE);
        handle.setContentDescription(L10n.tr(open?"收起远程控制菜单":"展开远程控制菜单"));
        handleIcon.setScaleX(open!=dockedLeft?-1:1);
        updateRailAvailability();
        requestLayout();
    }

    private String railReason(int index) {
        if(gameActive)return L10n.tr("游戏模式中不可用");
        return index==1&&gameVideo!=null&&gameVideo.nativeTouchEnabled()?L10n.tr("原生触控开启时不可用"):null;
    }

    private void updateRailAvailability() {
        for(int i=0;i<2;i++){
            View button=railButtons[i];String reason=railReason(i);
            // 保留点击区域供用户查看原因，但不执行对应动作。
            button.setAlpha(reason==null?1f:.62f);button.setTooltipText(reason);
            button.setContentDescription(L10n.tr(i==0?"键盘":"鼠标")+(reason==null?"":" — "+reason));
        }
    }

    boolean back() {
        if(menuPage!=null){
            Page parent=menuPage.parent();
            if(parent==null)closeMenu();else showPage(parent);
            return true;
        }
        if(!railOpen)return false;
        setRailOpen(false);return true;
    }

    private void refreshMenu(Page page){if(menuPage==page)showPage(page);}

    private void clearPage(){
        if(resolutionDialog!=null){resolutionDialog.dismiss();resolutionDialog=null;}
        resolutionButton=resolutionFeedback=null;
        videoFeedback=transferLabel=saveFileButton=null;
        privacyFeedback=privacyCaption=null;privacyButton=null;privacyIcon=null;
        trafficCells=null;trafficRows=null;networkDetails=null;encryptionLock=encryptionOpen=null;
        settingRows.clear();
    }

    private void closeMenu(){
        if(drawer==null)return;
        clearPage();
        drawer.animate().cancel();removeView(drawer);removeView(shield);
        drawer=null;shield=null;menu=null;menuBlur=null;menuPage=null;backdropBounds.setEmpty();
        rail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        handle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        statusBar.setVisibility(statusReady?VISIBLE:GONE);positionMouse();requestLayout();
    }

    private void openMenu(Page page){
        if(drawer==null){
            // 面板为模态；侧栏不设遮罩，按钮外的手势由下层处理。
            shield=new View(getContext());shield.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            shield.setOnClickListener(v->closeMenu());addView(shield,new LayoutParams(-1,-1));
            drawer=new FrameLayout(getContext());drawer.setClickable(true);
            addView(drawer,new LayoutParams(panelWidth(getWidth(),getHeight()),-1,Gravity.RIGHT));
            rail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            handle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            // 抽屉盖在状态条上会露出半截文字，打开面板期间先隐藏。
            statusBar.setVisibility(statusReady?INVISIBLE:GONE);positionMouse();
            if(Build.VERSION.SDK_INT>=31&&isHardwareAccelerated()){
                menuBlur=new ImageView(getContext());menuBlur.setScaleType(ImageView.ScaleType.FIT_XY);
                menuBlur.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                float blur=ui.dp(24);
                menuBlur.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(blur,blur,android.graphics.Shader.TileMode.CLAMP));
                drawer.addView(menuBlur,new LayoutParams(-1,-1));
            }
            // 仅打开面板时释放旧输入；换页和关闭不发送输入事件。
            cancelMouseInput();keyboard.bringToFront();
            drawer.setTranslationX(panelWidth(getWidth(),getHeight()));
            drawer.animate().translationX(0).setDuration(180).start();
        }
        showPage(page);
    }

    private void showPage(Page page){
        clearPage();if(menu!=null)drawer.removeView(menu);menuPage=page;
        menu=ui.column();menu.setPadding(ui.dp(14),ui.dp(8),ui.dp(14),ui.dp(12));
        menu.setBackgroundColor(0xEBF6F7FA);menu.setClickable(true);
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(menu,L10n.tr(page.title));
        LinearLayout header=ui.row();
        if(page.parent()!=null)header.addView(ui.iconButton("back",L10n.tr("返回"),()->showPage(page.parent())),ui.size(44,44));
        TextView title=ui.text(L10n.tr(page.title),17,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
        title.setGravity(Gravity.CENTER_VERTICAL);title.setPadding(ui.dp(4),0,ui.dp(4),0);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(ui.iconButton("close",L10n.tr("关闭"),this::closeMenu),ui.size(44,44));
        menu.addView(header);ui.gap(menu,8);ui.divider(menu);ui.gap(menu,8);
        ScrollView scroll=new ScrollView(getContext());menu.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout body=ui.column();scroll.addView(body);body.setPadding(0,0,ui.dp(3),ui.dp(8));
        switch(page){
            case PANEL:
                panelQuickActions(body);
                ui.gap(body,10);ui.divider(body);ui.gap(body,8);
                TextView disconnect=ui.action(L10n.tr("断开连接"),0xFFA8231E,()->{closeMenu();closeKeyboard();actions.disconnect();});
                disconnect.setBackground(ui.background(0xFFFCE6E5,8));body.addView(disconnect,ui.size(-1,46));
                ui.gap(body,10);
                group(body,Page.DISPLAY,"display");
                group(body,Page.INPUT,"gamepad");
                group(body,Page.TRANSFER,"audio");
                group(body,Page.SYSTEM,"settings");
                break;
            case MOUSE:
                entry(body,"mouse",L10n.tr(mouseVisible?"收起鼠标":"虚拟鼠标"),railReason(1),this::toggleMouse);
                entry(body,"sliders",L10n.tr(relative?"相对鼠标":"绝对鼠标"),railReason(1),actions::mouse);
                break;
            case INPUT:
                entry(body,"gamepad",L10n.tr(gameActive?"退出游戏模式":"游戏模式"),
                        gameSession==null?L10n.tr("设备不支持"):null,this::toggleGame);
                String touchUnavailable=gameActive?L10n.tr("游戏模式中不可用"):
                        gameSession==null||!gameSession.supportsNativeTouch()?L10n.tr("设备不支持"):null;
                entry(body,"mouse",L10n.tr("原生触控"),touchUnavailable,this::toggleNativeTouch)
                        .setSelected(gameVideo!=null&&gameVideo.nativeTouchEnabled());
                entry(body,"eye",L10n.tr("观看模式"),L10n.tr("后续支持"),null);
                entry(body,"key",L10n.tr("本机批注"),L10n.tr("后续支持"),null);
                break;
            case DISPLAY:
                entry(body,"display",L10n.tr("显示器"),null,actions::display);
                group(body,Page.VIDEO,"sliders");group(body,Page.ZOOM,"display");
                entry(body,"rotate",L10n.tr(actions.landscapeLocked()?"竖屏":"横屏"),
                        actions.landscapeAvailable()?null:L10n.tr("仅手机全屏时可用"),this::toggleLandscape)
                        .setSelected(actions.landscapeLocked());
                break;
            case TRANSFER:
                entry(body,"audio",L10n.tr(muted?"静音":"声音"),null,actions::mute).setSelected(!muted);
                entry(body,"folder",L10n.tr("发送文件"),null,actions::sendFile);
                transferLabel=ui.text("",12,false);transferLabel.setTextColor(SECONDARY);
                transferLabel.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(transferLabel);
                saveFileButton=ui.action(L10n.tr("保存收到的文件"),BLUE,actions::saveFile);body.addView(saveFileButton);renderFileStatus();
                entry(body,"clipboard",L10n.tr("剪贴板"),null,actions::clipboard);
                break;
            case SYSTEM:
                group(body,Page.NETWORK,"chart");
                LinearLayout privacyRow=entry(body,"eye",L10n.tr("隐私屏"),privacy.desktopAvailable?null:L10n.tr("设备不支持"),actions::togglePrivacy);
                if(privacy.desktopAvailable){
                    privacyButton=privacyRow;privacyIcon=(MobileUi.Icon)privacyRow.getChildAt(0);
                    privacyCaption=(TextView)((LinearLayout)privacyRow.getChildAt(1)).getChildAt(0);
                    privacyFeedback=ui.text("",12,false);privacyFeedback.setTextColor(SECONDARY);
                    privacyFeedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(privacyFeedback);renderPrivacy();
                }
                entry(body,"lock","Ctrl+Alt+Del",secureAttentionVisible?null:L10n.tr("仅 Windows 被控端支持"),actions::secureAttention);
                break;
            case NETWORK:
                // 统计值右对齐，给滚动条留出间隔。
                scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_INSET);body.setPadding(0,0,ui.dp(6),0);
                networkPage(body);break;
            case ZOOM:
                entry(body,"display",L10n.tr("放大"),null,()->zoom(1.25f));
                entry(body,"display",L10n.tr("缩小"),null,()->zoom(.8f));
                entry(body,"refresh",L10n.tr("适应屏幕"),null,()->zoom(0));
                break;
            case VIDEO:
                videoFeedback=ui.text("",12,false);videoFeedback.setOnClickListener(v->actions.retryVideoSettings());
                videoFeedback.setPadding(0,0,0,ui.dp(9));body.addView(videoFeedback);
            TextView resolutionTitle=ui.text(L10n.tr("被控端分辨率"),12,false);resolutionTitle.setTextColor(SECONDARY);body.addView(resolutionTitle);ui.gap(body,5);
            resolutionButton=ui.action("",INK,this::chooseResolution);resolutionButton.setTextSize(13);resolutionButton.setBackground(ui.background(0xFFF0F0F2,7));body.addView(resolutionButton,ui.size(-1,34));
            resolutionFeedback=ui.text("",12,false);resolutionFeedback.setTextColor(SECONDARY);resolutionFeedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(resolutionFeedback);ui.gap(body,12);renderResolutions();
            settingRows.add(new SettingRow(body,0,L10n.tr("画面质量"),new String[]{L10n.tr("低"),L10n.tr("中"),L10n.tr("高")},new int[]{0,1,2}));ui.gap(body,12);
            settingRows.add(new SettingRow(body,1,L10n.tr("画面采集帧率"),new String[]{"30 fps","60 fps","120 fps","144 fps"},new int[]{30,60,120,144}));ui.gap(body,12);
            settingRows.add(new SettingRow(body,2,L10n.tr("画面偏好"),RemoteVideoSettings.preferences(),new int[]{0,1,2}));renderVideoSettings();
                break;
        }
        drawer.addView(menu,new LayoutParams(-1,-1));
    }

    private void zoom(float factor){
        if(gameVideo==null)return;
        gameVideo.zoomLocally(factor);
        backdropBounds.setEmpty();
        refreshBackdrop();
    }

    /** 面板首屏四个高频动作，顺序与下方四组目录一致。 */
    private void panelQuickActions(LinearLayout body) {
        LinearLayout row=ui.row();
        body.addView(row,new LinearLayout.LayoutParams(-1,-2));
        boolean landscape=actions.landscapeAvailable();
        row.addView(quickButton("rotate",L10n.tr(actions.landscapeLocked()?"竖屏":"横屏"),landscape,
                this::toggleLandscape),new LinearLayout.LayoutParams(0,ui.dp(70),1));
        row.addView(quickButton("audio",L10n.tr(muted?"静音":"声音"),true,
                actions::mute),new LinearLayout.LayoutParams(0,ui.dp(70),1));
        row.addView(quickButton("mouse",L10n.tr(mouseVisible?"收起鼠标":"虚拟鼠标"),true,
                this::toggleMouse),new LinearLayout.LayoutParams(0,ui.dp(70),1));
        row.addView(quickButton("display",L10n.tr("显示器"),true,
                ()->showPage(Page.DISPLAY)),new LinearLayout.LayoutParams(0,ui.dp(70),1));
    }

    private View quickButton(String icon,String label,boolean enabled,Runnable click){
        LinearLayout column=ui.column();column.setGravity(Gravity.CENTER);
        FrameLayout circle=new FrameLayout(getContext());
        circle.setBackground(ui.background(0xCCFFFFFF,14));
        circle.addView(ui.icon(icon,enabled?INK:SECONDARY),new FrameLayout.LayoutParams(ui.dp(22),ui.dp(22),Gravity.CENTER));
        column.addView(circle,ui.size(48,48));
        ui.gap(column,4);
        TextView caption=ui.text(label,10,false);caption.setGravity(Gravity.CENTER);caption.setMaxLines(1);
        caption.setTextColor(enabled?INK:SECONDARY);
        column.addView(caption,ui.size(-1,-2));
        column.setContentDescription(label);
        column.setClickable(true);column.setFocusable(true);column.setAlpha(enabled?1f:.5f);
        if(enabled)column.setOnClickListener(v->click.run());
        return column;
    }

    private void group(LinearLayout body,Page page,String icon){
        LinearLayout row=entry(body,icon,L10n.tr(page.title),null,()->showPage(page));
        View arrow=ui.icon("back",SECONDARY);arrow.setScaleX(-1);row.addView(arrow,ui.size(16,16));
    }

    private LinearLayout entry(LinearLayout body,String icon,String title,String reason,Runnable click){
        LinearLayout row=ui.row();row.setMinimumHeight(ui.dp(48));row.setPadding(ui.dp(10),ui.dp(7),ui.dp(10),ui.dp(7));
        android.graphics.drawable.StateListDrawable background=new android.graphics.drawable.StateListDrawable();
        background.addState(new int[]{android.R.attr.state_selected},ui.background(0xFFDFEBFC,9));
        background.addState(new int[0],ui.background(0xCCFFFFFF,9));
        row.setBackground(background);row.addView(ui.icon(icon,reason==null?INK:SECONDARY),ui.size(20,20));
        LinearLayout text=ui.column();text.setPadding(ui.dp(10),0,ui.dp(4),0);
        TextView label=ui.text(title,14,true);text.addView(label);
        if(reason!=null){label.setTextColor(SECONDARY);ui.gap(text,3);TextView hint=ui.text(reason,12,false);hint.setTextColor(SECONDARY);text.addView(hint);}
        row.addView(text,new LinearLayout.LayoutParams(0,-2,1));
        if(reason==null&&click!=null){row.setFocusable(true);row.setOnClickListener(v->click.run());}
        LinearLayout.LayoutParams params=ui.size(-1,-2);params.bottomMargin=ui.dp(6);body.addView(row,params);
        return row;
    }

    private void renderPrivacy(){
        if(menuPage==Page.SYSTEM&&(privacyButton!=null)!=privacy.desktopAvailable){
            showPage(Page.SYSTEM);return;
        }
        long now=android.os.SystemClock.elapsedRealtime();privacy.tick(now);
        String warning = privacy.sessionWarning(now);
        // Acknowledging a warning hides it until the privacy state changes.
        if (!android.text.TextUtils.equals(privacyNoticeText.getText(), warning)) {
            privacyNotice.setVisibility(warning.isEmpty() ? GONE : VISIBLE);
            privacyNoticeText.setText(warning);
        }
        if (privacyFeedback != null) {
            String feedback = privacy.feedback(now);
            if (!android.text.TextUtils.equals(privacyFeedback.getText(), feedback)) privacyFeedback.setText(feedback);
            privacyFeedback.setVisibility(feedback.isEmpty() ? GONE : VISIBLE);
        }
        if(privacyButton==null)return;
        boolean enabled=privacy.enabled(now);String action=privacy.active()?L10n.tr("关闭隐私屏"):L10n.tr("开启隐私屏");
        privacyIcon.setName(enabled?"eye_off":"eye");
        privacyCaption.setText(privacy.buttonTitle(now));
        privacyButton.setSelected(enabled);
        privacyButton.setContentDescription(action+"，"+privacy.status(now));
        privacyButton.setEnabled(privacy.canToggle(now));privacyButton.setAlpha(privacyButton.isEnabled()?1f:.45f);
    }
    private final class SettingRow {
        final int field;final int[] values;final SegmentedControl group;
        SettingRow(LinearLayout body,int field,String title,String[] labels,int[] values){
            this.field=field;this.values=values;
            TextView label=ui.text(title,12,false);label.setTextColor(SECONDARY);body.addView(label);ui.gap(body,5);
            group=new SegmentedControl(ui,labels,selectionIndex(),settings.supported,index->actions.videoSettings(field,values[index]));
            group.setPadding(ui.dp(2),ui.dp(2),ui.dp(2),ui.dp(2));body.addView(group);
            for(int i=0;i<labels.length;i++){
                TextView button=(TextView)group.getChildAt(i);button.setTextSize(12);button.setMinHeight(ui.dp(28));button.setSingleLine();button.setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);button.setContentDescription(title+"，"+labels[i]);
                button.setLayoutParams(new LinearLayout.LayoutParams(0,ui.dp(28),1));
            }
        }
        int selectionIndex(){
            if (!settings.pending && settings.appliedRequestId < 0) return -1;
            int selected=field==0?settings.selection.quality:field==1?settings.selection.frameRate:settings.selection.preference;
            for(int i=0;i<values.length;i++)if(values[i]==selected)return i;return 0;
        }
        void render(){
            group.setSelection(selectionIndex());group.setOptionsEnabled(settings.supported);
            if(field==1) for(int i=0;i<values.length;i++)
                group.getChildAt(i).setVisibility(values[i]<=60||settings.highFrameRate?VISIBLE:GONE);
        }
    }
    private void renderResolutions(){
        if(resolutionButton==null)return;
        RemoteDisplayResolutions.Display display=resolutions.display(resolutionDisplay);
        boolean enabled=display!=null&&!display.modes.isEmpty()&&!resolutions.pending;
        resolutionButton.setText(display==null?L10n.tr("设备不支持"):display.current.label()+" ▾");
        resolutionButton.setEnabled(enabled);resolutionButton.setAlpha(enabled?1f:.45f);
        String feedback=resolutions.feedback();resolutionFeedback.setText(feedback);resolutionFeedback.setVisibility(feedback.isEmpty()?GONE:VISIBLE);
    }
    private void chooseResolution(){
        RemoteDisplayResolutions.Display display=resolutions.display(resolutionDisplay);
        if(display==null||resolutions.pending||display.modes.isEmpty())return;
        String[] labels=new String[display.modes.size()];int selected=-1;
        for(int i=0;i<labels.length;i++){labels[i]=display.modes.get(i).label();if(display.current.same(display.modes.get(i)))selected=i;}
        resolutionDialog=new android.app.AlertDialog.Builder(getContext()).setTitle(L10n.tr("被控端分辨率"))
            .setSingleChoiceItems(labels,selected,(dialog,index)->{
                dialog.dismiss();resolutionDialog=null;
                RemoteDisplayResolutions.Display current=resolutions.display(resolutionDisplay);
                if(current!=null&&current.id==display.id&&current.key.equals(display.key))actions.displayResolution(display.modes.get(index));
            }).setNegativeButton(L10n.tr("取消"),null).show();
    }
    private void renderVideoSettings(){
        if (videoFeedback != null) {
            String feedback = settings.feedback();
            videoFeedback.setText(feedback);
            videoFeedback.setEnabled(settings.failed);
            videoFeedback.setTextColor(settings.failed ? BLUE : SECONDARY);
            videoFeedback.setVisibility(feedback.isEmpty() ? GONE : VISIBLE);
        }
        for(SettingRow row:settingRows)row.render();
    }
    private void networkPage(LinearLayout body){
        endpointsExpanded = false;
        trafficCells=new TextView[4][3];trafficRows=new LinearLayout[4];String[] names={L10n.tr("视频"),L10n.tr("音频"),L10n.tr("数据"),L10n.tr("合计")};
        LinearLayout heading=trafficRow(body,"",new TextView[3],false);((TextView)heading.getChildAt(1)).setText(L10n.tr("接收"));((TextView)heading.getChildAt(2)).setText(L10n.tr("发送"));((TextView)heading.getChildAt(3)).setText(L10n.tr("丢包率"));
        for(int i=0;i<heading.getChildCount();i++)((TextView)heading.getChildAt(i)).setTextColor(SECONDARY);
        for(int i=0;i<4;i++)trafficRows[i]=trafficRow(body,names[i],trafficCells[i],i==3);
        ui.gap(body,10);ui.divider(body);ui.gap(body,10);
        String[] titles={L10n.tr("帧率"),L10n.tr("分辨率"),L10n.tr("画面延时"),L10n.tr("连接延时（RTT）"),L10n.tr("连接方式"),L10n.tr("本端地址"),L10n.tr("对端地址"),L10n.tr("媒体加密"),L10n.tr("被控端编码器"),L10n.tr("控制端解码器")};networkDetails=new TextView[titles.length];
        for(int i=0;i<titles.length;i++){LinearLayout row=ui.row();
            boolean longValue=i>=LOCAL_ENDPOINT && i!=ENCRYPTION;
            TextView title=ui.text(titles[i],12,false);title.setTextColor(SECONDARY);row.addView(title,longValue?new LinearLayout.LayoutParams(-2,-2):new LinearLayout.LayoutParams(0,-2,1));
            if(i==ENCRYPTION){encryptionLock=ui.icon("lock",GREEN);encryptionOpen=ui.icon("unlock",SECONDARY);for(View icon:new View[]{encryptionLock,encryptionOpen}){LinearLayout.LayoutParams p=ui.size(14,14);p.rightMargin=ui.dp(4);row.addView(icon,p);}}
            TextView value=ui.text("—",12,false);value.setFontFeatureSettings("tnum");
            if(longValue){value.setGravity(Gravity.END);value.setSingleLine();value.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);value.setMarqueeRepeatLimit(-1);value.setSelected(true);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=ui.dp(8);row.addView(value,p);}else row.addView(value);
            if(i==CONNECTION_MODE) {
                row.setOnClickListener(v -> { endpointsExpanded=!endpointsExpanded; renderNetwork(); });
            }
            networkDetails[i]=value;
            LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(-1,-2);
            if(i>0)layout.topMargin=ui.dp(7);
            body.addView(row,layout);
        }
        renderNetwork();
    }
    private LinearLayout trafficRow(LinearLayout body,String title,TextView[] cells,boolean total){
        LinearLayout row=ui.row();row.setPadding(ui.dp(4),ui.dp(5),ui.dp(4),ui.dp(5));body.addView(row);if(total)row.setBackground(ui.background(0x122E7ADB,5));
        TextView label=ui.text(title,11,total);row.addView(label,ui.size(28,-2));
        for(int i=0;i<3;i++){TextView cell=ui.text("—",11,total);cell.setGravity(Gravity.END);cell.setSingleLine();cell.setFontFeatureSettings("tnum");cell.setAutoSizeTextTypeUniformWithConfiguration(8,11,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            LinearLayout.LayoutParams p=i==2?ui.size(46,16):new LinearLayout.LayoutParams(0,ui.dp(16),1);p.leftMargin=ui.dp(4);row.addView(cell,p);cells[i]=cell;}
        return row;
    }
    private void renderNetwork(){
        if(trafficCells==null)return;
        String[] names={L10n.tr("视频"),L10n.tr("音频"),L10n.tr("数据"),L10n.tr("合计")};
        for(int i=0;i<4;i++){
            RemoteNetworkStatistics.Traffic traffic=network.report==null?null:network.report.traffic[i];
            String in=RemoteNetworkStatistics.bitrate(traffic==null?-1:traffic.inbound),out=RemoteNetworkStatistics.bitrate(traffic==null?-1:traffic.outbound),loss=RemoteNetworkStatistics.loss(traffic==null?Double.NaN:traffic.loss);
            trafficCells[i][0].setText(in);trafficCells[i][1].setText(out);trafficCells[i][2].setText(loss);trafficRows[i].setContentDescription(L10n.format("{0}，接收 {1}，发送 {2}，丢包率 {3}",names[i],in,out,loss));
        }
        boolean direct=network.report!=null && network.report.mode==0
                && !network.report.localEndpoint.isEmpty() && !network.report.remoteEndpoint.isEmpty();
        if(!direct) endpointsExpanded=false;
        View modeRow=(View)networkDetails[CONNECTION_MODE].getParent();
        modeRow.setClickable(direct);
        modeRow.setFocusable(direct);
        String mode=network.mode();
        if(direct) mode+=endpointsExpanded?"  ▾":"  ▸";
        String[] values={network.fps+" FPS",network.resolution(),RemoteNetworkStatistics.latency(network.latency),
                RemoteNetworkStatistics.latency(network.rtt),mode,direct?network.report.localEndpoint:"",
                direct?network.report.remoteEndpoint:"",network.report==null?"—":network.report.srtp?L10n.tr("SRTP 已启用"):L10n.tr("未启用"),
                network.remoteEncoder.isEmpty()?"—":network.remoteEncoder,network.localDecoder.isEmpty()?"—":network.localDecoder};
        for(int i=LOCAL_ENDPOINT;i<=REMOTE_ENDPOINT;i++)
            ((View)networkDetails[i].getParent()).setVisibility(endpointsExpanded?VISIBLE:GONE);
        // Reassigning identical text every statistics tick restarts the marquee.
        for(int i=0;i<values.length;i++)if(!android.text.TextUtils.equals(networkDetails[i].getText(),values[i]))networkDetails[i].setText(values[i]);
        networkDetails[CONNECTION_MODE].setTextColor(direct?BLUE:INK);
        networkDetails[ENCRYPTION].setTextColor(network.report!=null&&network.report.srtp?GREEN:SECONDARY);
        encryptionLock.setVisibility(network.report!=null&&network.report.srtp?VISIBLE:GONE);encryptionOpen.setVisibility(network.report!=null&&!network.report.srtp?VISIBLE:GONE);
    }
    private static int panelWidth(int width,int height){
        return Math.max(1,Math.round(width*(width>height?.55f:.78f)));
    }

    private void layoutRail() {
        int availableHeight=keyboard.isOpen()?Math.max(0,keyboard.getTop()):getHeight();
        int w=handle.getMeasuredWidth(),h=handle.getMeasuredHeight();
        int center=Math.round(handleCenter*getHeight());
        int top=Math.round(bound(center-h/2f,0,availableHeight-h));
        int left=dockedLeft?0:getWidth()-w;
        handle.layout(left,top,left+w,top+h);
        int railWidth=railScroll.getMeasuredWidth(),railHeight=railScroll.getMeasuredHeight();
        int railTop=Math.round(bound(top+(h-railHeight)/2f,0,availableHeight-railHeight));
        int railLeft=dockedLeft?w+ui.dp(3):left-railWidth-ui.dp(3);
        railScroll.layout(railLeft,railTop,railLeft+railWidth,railTop+railHeight);
    }

    private void refreshBackdrop(){
        if(menuBlur==null||gameVideo==null||drawer.getWidth()==0)return;
        Rect region=new Rect(drawer.getLeft(),drawer.getTop(),drawer.getRight(),drawer.getBottom());
        if(backdropBounds.equals(region))return;
        backdropBounds.set(region);
        int request=++backdropRequest;
        ImageView target=menuBlur;
        // 每次打开或改变布局时取一帧，避免为面板持续复制视频。
        gameVideo.copyControlBackdrop(region,(bitmap,position)->{
            if(menuBlur!=target||backdropRequest!=request){
                bitmap.recycle();return;
            }
            // 取样不含光标、键盘和面板本身，也不把黑边拉伸成视频。
            LayoutParams layout=new LayoutParams(position.width(),position.height(),Gravity.TOP|Gravity.LEFT);
            layout.leftMargin=position.left-region.left;layout.topMargin=position.top-region.top;
            target.setLayoutParams(layout);target.setImageBitmap(bitmap);
        });
    }

    boolean closeKeyboard(){return keyboard.close();}
    void resetKeyboardContext(){keyboard.resetContext();}
    void keyboardInsets(int height,boolean visible,int navigation){keyboard.updateInsets(height,visible,navigation);}
    private void toggleKeyboard(){keyboard.bringToFront();keyboard.toggleComputer();}

    private void dragHandle(){
        drag(handle,8,(dx,dy)->{
            if(getHeight()==0)return;
            handleCenter=bound(handleCenter+dy/getHeight(),0,1);
            layoutRail();positionPrivacyNotice();
        },()->setRailOpen(!railOpen));
    }

    private interface Drag { void move(float dx,float dy); }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // 短按仍由 performClick 提供无障碍操作。
    private void drag(View handle,int slopDp,Drag onMove,Runnable tap){
        if(tap!=null)handle.setOnClickListener(v->tap.run());
        handle.setOnTouchListener(new View.OnTouchListener(){
            float x,y;
            boolean moved;
            int pointer=-1;
            @Override public boolean onTouch(View v,MotionEvent event){
                switch(event.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:
                        pointer=event.getPointerId(0);
                        x=event.getRawX();y=event.getRawY();moved=false;break;
                    case MotionEvent.ACTION_MOVE:
                        if(event.getPointerId(0)!=pointer)break;
                        float dx=event.getRawX()-x,dy=event.getRawY()-y;
                        if(!moved&&Math.hypot(dx,dy)<=ui.dp(slopDp))break;
                        moved=true;x=event.getRawX();y=event.getRawY();onMove.move(dx,dy);break;
                    case MotionEvent.ACTION_POINTER_DOWN:
                        // 多指不能误开侧栏，鼠标条仍按原规则跟随首指。
                        if(tap!=null)pointer=-1;
                        break;
                    case MotionEvent.ACTION_POINTER_UP:
                        if(event.getPointerId(event.getActionIndex())==pointer)pointer=-1;
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        pointer=-1;break;
                    case MotionEvent.ACTION_UP:
                        if(event.getPointerId(0)==pointer&&!moved&&tap!=null&&Math.hypot(event.getRawX()-x,event.getRawY()-y)<=ui.dp(slopDp))v.performClick();
                        pointer=-1;break;
                }
                return true;
            }
        });
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(railOpen&&drawer==null&&event.getActionMasked()==MotionEvent.ACTION_DOWN){
            int x=(int)event.getX(),y=(int)event.getY();
            boolean inside=contains(handle,x,y),overRail=contains(railScroll,x,y);
            for(View button:railButtons)inside|=overRail&&contains(button,x,y);
            // 不接管从按钮外开始的事件，收起侧栏后仍让原手势完整传递。
            if(!inside)setRailOpen(false);
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean contains(View view,int x,int y){
        view.getDrawingRect(hitRect);offsetDescendantRectToMyCoords(view,hitRect);return hitRect.contains(x,y);
    }

    void constrainPanels(){
        cancelMouseInput();
        if(menuPage==Page.DISPLAY)refreshMenu(Page.DISPLAY);
        requestLayout();positionMouse();
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        super.onMeasure(widthSpec,heightSpec);
        boolean resized=false;
        if(drawer!=null){
            LayoutParams p=(LayoutParams)drawer.getLayoutParams();
            int width=panelWidth(getMeasuredWidth(),getMeasuredHeight());
            int height=keyboard.isOpen()?Math.max(0,getMeasuredHeight()-keyboard.preferredHeight()-keyboard.bottomInset()):getMeasuredHeight();
            if(p.width!=width||p.height!=height){p.width=width;p.height=height;resized=true;}
        }
        if(keyboard.isOpen()){
            LayoutParams p=(LayoutParams)keyboard.getLayoutParams();
            int height=keyboard.preferredHeight(),inset=keyboard.bottomInset();
            if(p.height!=height||p.bottomMargin!=inset){p.height=height;p.bottomMargin=inset;resized=true;}
        }
        if(resized)super.onMeasure(widthSpec,heightSpec);
        // 键盘压缩可用高度时保持四个槽位与原按钮大小，允许侧栏内部滚动。
        int available=keyboard.isOpen()?Math.max(0,getMeasuredHeight()-keyboard.preferredHeight()-keyboard.bottomInset()):getMeasuredHeight();
        handle.measure(MeasureSpec.makeMeasureSpec(ui.dp(20),MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.min(ui.dp(96),available),MeasureSpec.EXACTLY));
        railScroll.measure(MeasureSpec.makeMeasureSpec(ui.dp(74),MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(available,MeasureSpec.AT_MOST));
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        keyboardInsetChanged.accept(keyboard.isOpen()?getHeight()-keyboard.getTop():0);
        layoutRail();positionMouse();positionPrivacyNotice();
        if(menuBlur!=null)post(this::refreshBackdrop);
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();if(Build.VERSION.SDK_INT<30)getViewTreeObserver().addOnGlobalLayoutListener(legacyKeyboardLayout);}
    @Override protected void onDetachedFromWindow(){getViewTreeObserver().removeOnGlobalLayoutListener(legacyKeyboardLayout);cancelMouseInput();super.onDetachedFromWindow();}
    private static float bound(float value,float min,float max){return Math.max(min,Math.min(value,Math.max(min,max)));}
}
