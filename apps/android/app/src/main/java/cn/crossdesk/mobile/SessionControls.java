package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.Collections;
import java.util.Map;
import java.util.function.IntConsumer;
import static cn.crossdesk.mobile.MobileUi.*;

/** Android session toolbar, operation drawer and input overlays. */
@android.annotation.SuppressLint("ViewConstructor")
final class SessionControls extends FrameLayout {
    interface InputSession {
        boolean isViewOnly();
        boolean restricted();
        void setLocalViewing(boolean value);
        boolean supportsNativeTouch();
        boolean supportsRelativeMouse();
        boolean canMapInput();
        void mappedKey(int code,boolean down);
        void gameInput(int control,float x,float y,int binding);
    }
    interface Actions {
        void disconnect(); void display(); void clipboard(); void key(int code);
        void chord(int code,int[] modifiers); void shortcut(int code); void text(String value); void mute(); void mouse();
        default boolean textEdit(int deletions,String value){return false;}
        default boolean layoutTextEnabled() { return false; }
        // 共享麦克风：能力与状态由真实会话提供，面板按需显示入口。
        default void toggleMicrophone() { }
        default boolean microphoneAvailable() { return false; }
        default boolean microphoneSharing() { return false; }
        default void releasePhysicalKeys() { }
        void videoSettings(int field,int value);
        void retryVideoSettings();
        default void displayResolution(RemoteDisplayResolutions.Mode mode) { }
        void sendFile(); void saveFile(File file); void secureAttention();
        default void power(boolean reboot) { }
        default void togglePrivacy() { }
        /** 虚拟鼠标偏好由活动持有，会话内切换与设置页共用同一值。 */
        default void virtualMouse() { }
        // 快捷横屏：仅手机全屏会话可用，状态由会话方向策略提供。
        default boolean landscapeAvailable() { return false; }
        default boolean landscapeLocked() { return false; }
        default void toggleLandscape() { }
        // Windows 桌面动作按远端能力展示，不占用所有平台共用的工具栏。
        default boolean desktopShortcutsAvailable() { return false; }
        default void taskView() { }
        default void showDesktop() { }
        // 小窗模式复用系统画中画，不支持时按钮置灰。
        default boolean pictureInPictureAvailable() { return false; }
        default void enterPictureInPicture() { }
        default void layoutDocument(boolean export,java.util.function.Consumer<android.net.Uri> picked) { }
    }
    private enum Page {
        PANEL("操作"), DISPLAY("显示"), SAFETY("安全"), MORE("更多"),
        SYSTEM("系统快捷操作"), VIDEO("画面设置"), NETWORK("网络状态"), ZOOM("本机缩放"), FILES("收到的文件");
        final String title;
        Page(String title) { this.title = title; }
        Page parent() {
            switch (this) {
                case PANEL: return null;
                case VIDEO: case ZOOM: return DISPLAY;
                default: return PANEL;
            }
        }
    }
    private final MobileUi ui;
    private final Actions actions;
    private final LinearLayout waiting;
    private static final int PANEL_BG=0xFF25272C, CARD=0x243F485C, CARD_SELECTED=0xFF334B71,
            PANEL_TEXT=0xFFF2F3F5, PANEL_TEXT2=0xFFB7BDC8, ACCENT=0xFF356BD0, PANEL_DANGER=0xFFFF938A;
    private static final int BAR_BG=0xF21D1F24, RAIL_BG=0xFF1D1F24;
    private static final int BALL_SIZE_DP=48, BALL_GAP_DP=8, BAR_HEIGHT_DP=54, COLLAPSE_DP=48;
    private static final String[] BAR_LABELS={"操作","键盘","剪贴板","适应屏幕","显示桌面","展示所有窗口","发送文件","按键映射"};
    private static final String[] BAR_ICONS={"sliders","keyboard","clipboard","refresh","display","windows","folder","gamepad"};
    private static final int BAR_OPERATE=0, BAR_KEYBOARD=1, BAR_CLIPBOARD=2, BAR_FIT=3,
            BAR_DESKTOP=4, BAR_TASK_VIEW=5, BAR_FILE=6, BAR_MAPPING=7;
    private final int[] tools={BAR_OPERATE,BAR_KEYBOARD,BAR_CLIPBOARD,BAR_FIT};
    private final SharedPreferences toolbarPrefs;
    private static final String[] HIDE_MODES={"不自动隐藏","仅映射开启时","始终自动隐藏"};
    private int hideMode;
    private boolean collapseAfterMenu, collapsedBeforeMapping;
    private LinearLayout menu;
    private FrameLayout drawer;
    private TextView connectionStats, privacyStatus;
    private boolean animatePanel;
    private View shield;
    private final RemoteKeyboard keyboard;
    private final IntConsumer keyboardInsetChanged;
    private SessionVideoArea videoArea;
    private VirtualMouseBar mouseBar;
    // 指针模式默认只显示光标，按键显隐不沿用屏幕触控模式的设置。
    private boolean touchMouseVisible = true, pointerButtonsVisible, pictureInPicture;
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
    private TextView sendLabel,receiveLabel;
    private LinearLayout homeFiles,fileList;
    private String sendStatus="",receiveStatus="";
    private Map<File,SessionFiles.SaveState> receivedFiles=Collections.emptyMap();
    private Page menuPage;
    private Page networkParent=Page.PANEL;
    private ScrollView panelScroll;
    private RemoteNetworkStatistics.Snapshot network=new RemoteNetworkStatistics().snapshot(0);
    private RemoteVideoSettings settings=new RemoteVideoSettings(1);
    private final java.util.List<SettingRow> settingRows=new java.util.ArrayList<>();
    private TextView[][] trafficCells;
    private LinearLayout[] trafficRows;
    private static final int CONNECTION_MODE = 4, LOCAL_ENDPOINT = 5, REMOTE_ENDPOINT = 6, ENCRYPTION = 7;
    private TextView[] networkDetails;
    private boolean endpointsExpanded;
    private View encryptionLock,encryptionOpen;
    private boolean muted,relative=true,secureAttentionVisible,powerAvailable;
    // 自动收起只在首次出图或刚启用映射时触发，手动展开后保持可用。
    private boolean barCollapsed;
    private Boolean barLandscape;
    private final LinearLayout bar;
    private final View[] barButtons=new View[tools.length];
    private final View barCollapse;
    private final View panelBall;

    SessionControls(Context context,MobileUi ui,IntConsumer keyboardInsetChanged,Actions actions){
        super(context);this.ui=ui;this.actions=actions;
        this.keyboardInsetChanged = keyboardInsetChanged;
        keyboard=new RemoteKeyboard(context,ui,actions,()->{
            if(gameActive)mappingChanged();
            syncVideoRail();requestLayout();positionMouse();
        });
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
        bar=createBar();
        bar.setBackgroundColor(BAR_BG);
        toolbarPrefs=context.getSharedPreferences("session_toolbar",Context.MODE_PRIVATE);
        hideMode=toolbarPrefs.getInt("hide",0);
        if(hideMode<0||hideMode>=HIDE_MODES.length)hideMode=0;
        int a=toolbarPrefs.getInt("third",BAR_CLIPBOARD), b=toolbarPrefs.getInt("fourth",BAR_FIT);
        if(a>=2&&a<BAR_LABELS.length&&b>=2&&b<BAR_LABELS.length&&a!=b){tools[2]=a;tools[3]=b;}
        for(int i=0;i<tools.length;i++){
            int slot=i;
            LinearLayout button=ui.column();
            button.setGravity(Gravity.CENTER);
            button.setPadding(ui.dp(2),0,ui.dp(2),0);
            button.setFocusable(true);
            button.setOnClickListener(v->runTool(tools[slot]));
            barButtons[i]=button;
            bar.addView(button);
            bindTool(i);
        }
        TextView collapse=ui.action(L10n.tr("收起"),PANEL_TEXT2,this::collapseBar);
        collapse.setTextSize(12);
        collapse.setMinWidth(0);collapse.setMinHeight(0);
        collapse.setPadding(ui.dp(4),0,ui.dp(4),0);
        collapse.setContentDescription(L10n.tr("收起"));
        barCollapse=collapse;
        bar.addView(barCollapse);
        addView(bar,new LayoutParams(-1,ui.dp(BAR_HEIGHT_DP)));
        // 栏可见时球隐藏；整组收起后球是唯一入口，点球只恢复栏不弹面板。
        panelBall=panelIconButton("sliders","展开操作面板",this::expandBar);
        panelBall.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF),ui.background(RAIL_BG,BALL_SIZE_DP/2),null));
        panelBall.setVisibility(GONE);
        addView(panelBall,new LayoutParams(ui.dp(BALL_SIZE_DP),ui.dp(BALL_SIZE_DP)));
        updateBarAvailability();
    }
    private LinearLayout createBar(){
        LinearLayout toolbar=ui.row();
        toolbar.setGravity(Gravity.CENTER);
        toolbar.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        toolbar.setVisibility(GONE);
        toolbar.setClickable(true);
        return toolbar;
    }
    private void bindTool(int slot){
        int id=tools[slot];
        LinearLayout button=(LinearLayout)barButtons[slot];
        button.removeAllViews();
        button.addView(ui.icon(BAR_ICONS[id],PANEL_TEXT),ui.size(19,19));
        ui.gap(button,2);
        button.addView(caption(L10n.tr(BAR_LABELS[id]),11,PANEL_TEXT),ui.size(-1,24));
    }
    private void configureToolbar(){
        String[] names={L10n.tr(BAR_LABELS[tools[2]]),L10n.tr(BAR_LABELS[tools[3]]),L10n.tr("恢复默认")};
        new android.app.AlertDialog.Builder(getContext()).setTitle(L10n.tr("自定义工具栏"))
            .setItems(names,(dialog,slot)->{
                if(slot==2){saveTools(BAR_CLIPBOARD,BAR_FIT);return;}
                java.util.List<Integer> choices=new java.util.ArrayList<>();
                for(int i=2;i<BAR_LABELS.length;i++) if(i!=tools[3-slot])choices.add(i);
                String[] labels=choices.stream().map(i->L10n.tr(BAR_LABELS[i])).toArray(String[]::new);
                new android.app.AlertDialog.Builder(getContext()).setTitle(names[slot])
                    .setSingleChoiceItems(labels,choices.indexOf(tools[2+slot]),(d,index)->{
                        tools[2+slot]=choices.get(index);
                        saveTools(tools[2],tools[3]);d.dismiss();
                    }).show();
            }).show();
    }
    void saveTools(int third,int fourth){
        if(third==fourth||third<2||fourth<2||third>=BAR_LABELS.length||fourth>=BAR_LABELS.length)return;
        tools[2]=third;tools[3]=fourth;
        toolbarPrefs.edit().putInt("third",third).putInt("fourth",fourth).apply();
        bindTool(2);bindTool(3);updateBarAvailability();
    }
    void layoutDocument(boolean export,java.util.function.Consumer<android.net.Uri> picked){
        if(!viewing())actions.layoutDocument(export,picked);
    }
    void configureHiding(){
        String[] labels=java.util.Arrays.stream(HIDE_MODES).map(L10n::tr).toArray(String[]::new);
        new android.app.AlertDialog.Builder(getContext()).setTitle(L10n.tr("自动隐藏工具栏"))
            .setSingleChoiceItems(labels,hideMode,(d,i)->{
                hideMode=i;
                toolbarPrefs.edit().putInt("hide",i).apply();
                collapseAfterMenu=i==2||(i==1&&gameActive);
                d.dismiss();if(menuPage!=null)refreshMenu(menuPage);
            }).show();
    }
    private void runTool(int index){
        String reason=barReason(index);
        if(reason!=null){Toast.makeText(getContext(),reason,Toast.LENGTH_SHORT).show();return;}
        switch(index){
            case BAR_OPERATE -> {if(drawer==null)openMenu();else closeMenu();}
            case BAR_KEYBOARD -> toggleKeyboard();
            case BAR_DESKTOP -> desktopAction(actions::showDesktop);
            case BAR_TASK_VIEW -> desktopAction(actions::taskView);
            case BAR_CLIPBOARD -> openLocalTool(actions::clipboard);
            case BAR_FIT -> {closeMenu();zoom(0);}
            case BAR_FILE -> openLocalTool(actions::sendFile);
            case BAR_MAPPING -> toggleGame();
        }
    }
    private String barReason(int index){
        if(index==BAR_OPERATE||index==BAR_FIT)return null;
        if(viewing())return L10n.tr("仅观看");
        if(index==BAR_MAPPING&&gameSession==null)return L10n.tr("设备不支持");
        if((index==BAR_DESKTOP||index==BAR_TASK_VIEW)&&!actions.desktopShortcutsAvailable())return L10n.tr("设备不支持");
        return null;
    }
    private void updateBarAvailability(){
        for(int i=0;i<barButtons.length;i++){
            String reason=barReason(tools[i]);
            barButtons[i].setAlpha(reason==null?1f:.5f);
            barButtons[i].setContentDescription(L10n.tr(BAR_LABELS[tools[i]])+(reason==null?"":" — "+reason));
            barButtons[i].setSelected(tools[i]==BAR_MAPPING&&gameActive);
            barButtons[i].setBackground(barButtons[i].isSelected()?ui.background(ACCENT,8):null);
        }
    }
    private void openLocalTool(Runnable action){
        // 本地对话框接管输入前，先结束远端键盘和鼠标交互。
        closeMenu();
        closeKeyboard();
        cancelMouseInput();
        action.run();
    }
    private void desktopAction(Runnable action){
        if(viewing()||!actions.desktopShortcutsAvailable())return;
        closeMenu();
        action.run();
    }
    void setRelative(boolean value){relative=value;positionMouse();refreshMenu(Page.PANEL);}
    void setPowerAvailable(boolean value){
        if(powerAvailable==value)return;
        powerAvailable=value;
        refreshMenu(Page.SAFETY);
    }
    void setHostPlatform(String platform){
        keyboard.setPlatform(platform);
        boolean visible="windows".equals(platform);
        updateBarAvailability();
        if(secureAttentionVisible==visible)return;
        secureAttentionVisible=visible;
        refreshMenu(Page.SYSTEM);
        refreshMenu(Page.PANEL);
    }
    private InputSession gameSession;
    private RemoteVideoView gameVideo;
    private GamePadView gamePad;
    private boolean gameActive;
    private SharedPreferences inputDefaults;

    // 会话偏好决定游戏模式和原生触控的初始状态。
    private SharedPreferences padDevice;
    void attachGamePad(InputSession session,RemoteVideoView video,SharedPreferences defaults,SharedPreferences device){
        padDevice=device;
        gameSession = session;
        gameVideo = video;
        inputDefaults = defaults;
        if (session != null && !viewing() && defaults != null && defaults.getBoolean("gameMode", false)) setGameActive(true);
        updateBarAvailability();
        refreshTouchCapability();
        video.setStreamFrameRate(settings.applied.frameRate);
    }

    // 不传偏好时保持纯会话行为，不读写全局默认设置。
    void attachGamePad(InputSession session,RemoteVideoView video){
        attachGamePad(session,video,null,getContext().getSharedPreferences("session_pad",Context.MODE_PRIVATE));
    }

    boolean gameModeActive(){return gameActive&&gamePad.camera();}
    private boolean editing(){return gameActive&&gamePad.editing();}
    boolean forwardPadTouch(MotionEvent event){
        if(editing()||viewing()||drawer!=null)return true;
        // 同一安全区原点，保留鼠标条、多指滚动和原生触控原来的事件分发。
        if(videoArea!=null)videoArea.dispatchTouchEvent(event);else gameVideo.dispatchTouchEvent(event);
        return true;
    }
    boolean prepareMapping(){return !keyboard.isOpen()||keyboard.prepareShortcut();}
    void padKeyboard(){if(!keyboard.isOpen())toggleKeyboard();}
    void mappingChanged(){
        if(gameActive){
            boolean pause=keyboard.isOpen()&&gamePad.library.current().camera;
            gamePad.pause(pause);
            gamePad.setVisibility(!pause&&waiting.getVisibility()==GONE?VISIBLE:GONE);
            gameVideo.mappingPinch=gamePad.hidden()||gamePad.settings.getBoolean("pinch",true);
        }
        if(editing())actions.releasePhysicalKeys();
        refreshTouchCapability();syncVideoRail();requestLayout();
    }
    private void toggleNativeTouch() {
        boolean enabled = !gameVideo.nativeTouchEnabled();
        if (inputDefaults != null) inputDefaults.edit().putBoolean("nativeTouch", enabled).apply();
        else gameVideo.setNativeTouch(enabled);
        refreshTouchCapability();
    }
    private void toggleLandscape() {
        actions.toggleLandscape();
        refreshMenu(Page.DISPLAY);
        refreshMenu(Page.PANEL);
    }
    void refreshTouchCapability() {
        if (gameVideo == null) return;
        if (gameSession != null) {
            gameVideo.setGameMode(gameModeActive());
            // 游戏模式或远端能力不支持时只停用触控，不清除已保存的选择。
            if (inputDefaults != null) {
                gameVideo.setNativeTouch(!viewing()&&!editing()&&!gameModeActive()&&gameVideo.nextRightClick==null
                    &&inputDefaults.getBoolean("nativeTouch",false));
            } else if (!gameSession.supportsNativeTouch() && gameVideo.nativeTouchEnabled()) {
                gameVideo.setNativeTouch(false);
            }
        }
        positionMouse();
        refreshMenu(Page.PANEL);
    }
    private void toggleGame() {
        if(gameSession==null||viewing())return;
        closeKeyboard();cancelMouseInput();
        if(!gameActive)collapsedBeforeMapping=barCollapsed;
        setGameActive(!gameActive);
        collapseAfterMenu=gameActive&&hideMode!=0;
        if(!gameActive){
            barCollapsed=collapsedBeforeMapping;
            syncVideoRail();requestLayout();
        }else if(drawer==null&&collapseAfterMenu)collapseBar();
        refreshTouchCapability();
    }
    private void setGameActive(boolean active) {
        gameActive = active;
        if(active){
            gamePad=new GamePadView(this,gameSession,gameVideo,padDevice,
                inputDefaults!=null&&inputDefaults.getBoolean("gameMode",false));
            addView(gamePad,0,new LayoutParams(-1,-1));
            mappingChanged();
        }else{
            gameVideo.mappingPinch=true;
            removeView(gamePad);gamePad=null;
        }
        updateBarAvailability();
    }
    void attachMouseBar(SessionVideoArea videoArea, VirtualMouseBar bar) {
        this.videoArea=videoArea;
        videoArea.setBarVisible(!barCollapsed);
        mouseBar=bar;
        // 与视频共享画面区域坐标，仍可一指按键、另一指操作画面。
        videoArea.addMouseBar(bar);
        // 保留包 1 之前鼠标条自身的拖动阈值与跟随方式。
        dragMouseBar(bar.dragHandle);
        bar.setVisibility(GONE);
    }
    void cancelMouseInput(){
        if(gameActive)gamePad.release();
        else if(gameVideo!=null)gameVideo.releaseMouse();
        if(mouseBar!=null)mouseBar.cancelInput();
    }
    void setPictureInPicture(boolean value){
        pictureInPicture=value;
        if(value){cancelMouseInput();closeMenu();closeKeyboard();}
        setVisibility(value?GONE:VISIBLE);requestLayout();positionMouse();
    }
    private boolean mouseBarEnabled(){return relative?pointerButtonsVisible:touchMouseVisible;}
    private void toggleMouse(){
        cancelMouseInput();
        if(relative)pointerButtonsVisible=!pointerButtonsVisible;
        else {
            touchMouseVisible=!touchMouseVisible;
            actions.virtualMouse();
        }
        positionMouse();
        refreshMenu(Page.PANEL);
    }
    // 偏好由活动持久化，这里只同步当前会话视图。
    void setVirtualMouseVisible(boolean value){
        if(touchMouseVisible==value)return;
        touchMouseVisible=value;
        positionMouse();refreshMenu(Page.PANEL);
    }
    private void positionMouse(){
        if(mouseBar==null)return;
        // 面板打开或仅观看时隐藏鼠标条，避免第二指穿透面板操作电脑。
        boolean visible=drawer==null&&(gameSession==null||!gameSession.isViewOnly())
                &&VirtualMousePreference.shown(mouseBarEnabled(),gameModeActive()||editing(),pictureInPicture,
                waiting.getVisibility()!=GONE);
        if (!visible) {
            if (mouseBar.getVisibility() == VISIBLE) cancelMouseInput();
            mouseBar.setVisibility(GONE);
            gameVideo.positionMouseBar(null, 0, 0);
            return;
        }
        float height=ui.dp(VirtualMouseBar.HEIGHT_DP);
        int rail=railWidth();
        float maxX=getWidth()-rail-ui.dp(VirtualMouseBar.WIDTH_DP+8),maxY=getHeight()-height-ui.dp(8);
        if(keyboard.isOpen()&&keyboard.getHeight()>0)maxY=Math.min(maxY,keyboard.getTop()-height-ui.dp(6));
        // 竖屏底栏与悬浮球都要避开，横屏栏已计入 rail。
        if(rail==0&&bar.getVisibility()==VISIBLE&&bar.getHeight()>0)maxY=Math.min(maxY,bar.getTop()-height-ui.dp(6));
        if(panelBall.getVisibility()==VISIBLE)maxY=Math.min(maxY,panelBall.getTop()-height-ui.dp(BALL_GAP_DP));
        gameVideo.positionMouseBar(mouseBar,maxX,maxY);
        mouseBar.setVisibility(VISIBLE);
        positionPrivacyNotice();
    }
    void setMuted(boolean value){muted=value;refreshMenu(Page.PANEL);}
    void videoSize(int width,int height){
        if(waiting.getVisibility()!=GONE&&(hideMode==2||(hideMode==1&&gameActive)))barCollapsed=true;
        waiting.setVisibility(GONE);
        requestLayout();
        if(gameActive)mappingChanged();
        positionMouse();
    }
    void resetVideoStatistics(){statistics(new RemoteNetworkStatistics.Snapshot(network.report,0,0,0,Double.NaN,network.rtt,network.remoteEncoder,network.localDecoder));}
    void statistics(RemoteNetworkStatistics.Snapshot value){network=value;renderNetwork();renderPanelStatus();}
    void videoSettings(RemoteVideoSettings value){
        settings=value;
        if(gameVideo!=null)gameVideo.setStreamFrameRate(value.applied.frameRate);
        renderVideoSettings();
    }
    void displayResolutions(RemoteDisplayResolutions value,int display){resolutions=value;resolutionDisplay=display;renderResolutions();}
    void privacyScreen(RemotePrivacyScreen value){privacy=value;renderPrivacy();renderPanelStatus();}

    private void renderPanelStatus(){
        if(connectionStats==null)return;
        String stats=network.resolution()+" · "+network.fps+" FPS · "+RemoteNetworkStatistics.latency(network.latency);
        if(!android.text.TextUtils.equals(connectionStats.getText(),stats))connectionStats.setText(stats);
        long now=android.os.SystemClock.elapsedRealtime();
        String status=privacy.status(now);
        if(!android.text.TextUtils.equals(privacyStatus.getText(),status))privacyStatus.setText(status);
        privacyStatus.setTextColor(privacy.enabled(now)?PANEL_TEXT:0xFFFFC56D);
    }
    void videoBottomChanged(int bottom) {
        videoBottom = bottom;
        positionPrivacyNotice();
    }

    private void positionPrivacyNotice() {
        if (privacyNotice.getVisibility() != VISIBLE || privacyNotice.getHeight() == 0 || drawer!=null) return;
        int gap = ui.dp(12);
        int limit = keyboard.isOpen() ? keyboard.getTop() : getHeight();
        int lowestTop = limit - privacyNotice.getHeight() - gap;
        // Use the letterbox below the video when available, or overlay its lower edge.
        float y = videoBottom > 0 ? Math.min(videoBottom + gap, lowestTop) : lowestTop;
        y = aboveOverlappingControl(y, bar, gap);
        y = aboveOverlappingControl(y, panelBall, gap);
        y = aboveOverlappingControl(y, mouseBar, gap);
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
    void fileStatus(String sending,String receiving,Map<File,SessionFiles.SaveState> files){
        sendStatus=sending;receiveStatus=receiving;
        renderTransferLabels();
        if(receivedFiles==files)return;
        receivedFiles=files;
        renderReceivedFiles();
    }
    private void renderTransferLabels(){
        if(sendLabel==null)return;
        transferLabel(sendLabel,sendStatus);
        transferLabel(receiveLabel,receiveStatus);
    }
    private void transferLabel(TextView label,String status){
        if(!status.contentEquals(label.getText()))label.setText(status);
        label.setVisibility(status.isEmpty()?GONE:VISIBLE);
    }
    private void renderReceivedFiles(){
        if(homeFiles!=null){
            homeFiles.removeAllViews();
            if(receivedFiles.size()==1){
                var entry=receivedFiles.entrySet().iterator().next();
                addReceivedFile(homeFiles,entry.getKey(),entry.getValue(),true);
            }else if(!receivedFiles.isEmpty()){
                TextView view=ui.action(L10n.tr("收到的文件")+" ("+receivedFiles.size()+")",0xFF9CC1FF,()->showPage(Page.FILES));
                view.setTextSize(13);
                homeFiles.addView(view,ui.size(-1,-2));
            }
        }
        if(fileList==null)return;
        // 只更新收件区，保留当前页和滚动位置。
        fileList.removeAllViews();
        receivedFiles.forEach((file,state)->addReceivedFile(fileList,file,state,false));
    }
    private void addReceivedFile(LinearLayout parent,File file,SessionFiles.SaveState state,boolean home){
        LinearLayout row=ui.row();
        row.setMinimumHeight(ui.dp(48));
        row.setPadding(ui.dp(8),0,0,0);
        LinearLayout info=ui.column();
        TextView name=panelText(file.getName(),13,true,PANEL_TEXT);
        name.setMaxLines(2);name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(name);
        String status=switch(state){
            case SAVING -> L10n.tr("正在保存…");
            case SAVED -> L10n.tr("文件已保存");
            case FAILED -> L10n.tr("文件保存失败，请重试");
            case READY -> "";
        };
        if(!status.isEmpty())info.addView(panelText(status,12,false,state==SessionFiles.SaveState.FAILED?PANEL_DANGER:PANEL_TEXT2));
        row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        if(state==SessionFiles.SaveState.READY||state==SessionFiles.SaveState.FAILED){
            String action=L10n.tr(state==SessionFiles.SaveState.FAILED?"重试":"保存");
            TextView button=ui.action(action,0xFF9CC1FF,()->actions.saveFile(file));
            button.setTextSize(13);button.setMinWidth(ui.dp(56));button.setPadding(ui.dp(8),0,ui.dp(8),0);
            button.setContentDescription(action+" · "+file.getName());
            row.addView(button,ui.size(-2,-2));
        }
        if(!home&&parent.getChildCount()>0){
            View divider=new View(getContext());divider.setBackgroundColor(CARD);
            parent.addView(divider,ui.size(-1,1));
        }
        parent.addView(row,ui.size(-1,-2));
    }

    private Page parentPage(){return menuPage==Page.NETWORK?networkParent:menuPage.parent();}

    boolean back(){
        if(editing()){gamePad.cancelEdit();return true;}
        if(menuPage==null)return false;
        Page parent=parentPage();
        if(parent==null)closeMenu();else showPage(parent);
        return true;
    }

    private void refreshMenu(Page page){
        if(menuPage!=page)return;
        int scroll=panelScroll.getScrollY();
        showPage(page);
        ScrollView target=panelScroll;
        target.post(()->target.scrollTo(0,scroll));
    }

    private void clearPage(){
        if(resolutionDialog!=null){resolutionDialog.dismiss();resolutionDialog=null;}
        connectionStats=privacyStatus=null;
        resolutionButton=resolutionFeedback=null;
        videoFeedback=sendLabel=receiveLabel=null;
        homeFiles=fileList=null;
        privacyFeedback=privacyCaption=null;privacyButton=null;privacyIcon=null;
        trafficCells=null;trafficRows=null;networkDetails=null;encryptionLock=encryptionOpen=null;
        settingRows.clear();
    }

    // 官方新增的输入路由接口，映射到自用抽屉/面板状态。
    boolean menuOpen() { return drawer!=null||editing(); }
    boolean acceptsTouchpadScroll() { return !menuOpen() && waiting.getVisibility()==GONE && !viewing(); }
    boolean acceptsRemappedMouseButton() {
        return acceptsTouchpadScroll()&&!keyboard.isOpen()&&!gameModeActive();
    }
    void dismissPanelOnBack() {
        if(editing())gamePad.cancelEdit();else if(menuOpen())closeMenu();
        else closeKeyboard();
    }
    void refreshMicrophone() { if (menuPage != null) refreshMenu(menuPage); }
    private void closeMenu(){
        if(drawer==null)return;
        clearPage();
        drawer.animate().cancel();removeView(drawer);removeView(shield);
        drawer=null;shield=null;menu=null;menuPage=null;panelScroll=null;animatePanel=false;
        if(privacyNotice.getVisibility()==INVISIBLE)privacyNotice.setVisibility(VISIBLE);
        if(collapseAfterMenu){collapseAfterMenu=false;barCollapsed=true;syncVideoRail();}
        positionMouse();requestLayout();
    }

    /** 栏上的收起入口：面板和栏一起消失，画面恢复全宽，只剩右下角悬浮球。 */
    private void collapseBar(){
        closeMenu();
        if(barCollapsed)return;
        barCollapsed=true;
        panelBall.setVisibility(VISIBLE);
        syncVideoRail();
        requestLayout();positionMouse();
    }

    /** 点球只恢复原来的栏，不默认弹出操作面板。 */
    private void expandBar(){
        collapseAfterMenu=false;
        if(!barCollapsed)return;
        barCollapsed=false;
        panelBall.setVisibility(GONE);
        syncVideoRail();
        requestLayout();positionMouse();
    }

    private void syncVideoRail(){
        if(videoArea==null)return;
        // 横屏键盘打开时栏让位；竖屏底栏与键盘上下排布，无需让位。
        boolean landscape=getWidth()>getHeight();
        videoArea.setBarVisible(!editing()&&!barCollapsed&&!(landscape&&keyboard.isOpen()));
    }

    private void openMenu(){
        panelBall.setVisibility(GONE);
        // 面板与键盘分开使用，避免横屏上半屏只剩下标题；工具条仍可切回键盘。
        closeKeyboard();
        cancelMouseInput();
        shield=new View(getContext());
        shield.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        shield.setOnClickListener(v->closeMenu());
        addView(shield,new LayoutParams(-1,-1));
        drawer=new FrameLayout(getContext());
        drawer.setClickable(true);
        addView(drawer,new LayoutParams(-1,-1));
        if(privacyNotice.getVisibility()==VISIBLE)privacyNotice.setVisibility(INVISIBLE);
        positionMouse();
        // 栏与面板同屏：栏始终压在最上层，不被面板或遮罩盖住。
        bar.bringToFront();
        animatePanel=true;
        showPage(Page.PANEL);
    }

    private void showPage(Page page){
        if(page==Page.NETWORK&&menuPage!=Page.NETWORK)networkParent=menuPage;
        clearPage();if(menu!=null)drawer.removeView(menu);menuPage=page;
        menu=ui.column();
        menu.setPadding(ui.dp(12),ui.dp(8),ui.dp(12),ui.dp(8));
        menu.setBackground(ui.background(PANEL_BG,12));
        menu.setClickable(true);
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(menu,L10n.tr(page.title));
        if(page!=Page.PANEL){
            LinearLayout header=ui.row();
            header.addView(panelIconButton("back","返回",this::back),ui.size(44,44));
            TextView title=panelText(L10n.tr(page.title),17,true,PANEL_TEXT);
            androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
            header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
            header.addView(panelIconButton("close","关闭",this::closeMenu),ui.size(44,44));
            menu.addView(header);
        }
        ScrollView scroll=new ScrollView(getContext());
        panelScroll=scroll;
        menu.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout body=ui.column();
        scroll.addView(body);
        body.setPadding(0,0,0,ui.dp(4));
        switch(page){
            case PANEL:
                panelStatus(body);
                ui.gap(body,8);
                panelQuickActions(body);
                // 收到文件时优先给出保存入口，减少横屏面板里的滚动。
                panelTransfer(body);
                ui.gap(body,6);
                panelInput(body);
                ui.gap(body,7);
                panelTools(body);
                if(!viewing()&&actions.desktopShortcutsAvailable()){
                    LinearLayout desktop=ui.row();
                    body.addView(desktop,ui.size(-1,-2));
                    quickButton(desktop,"windows","展示所有窗口",PANEL_TEXT,false,()->desktopAction(actions::taskView));
                    quickButton(desktop,"display","显示桌面",PANEL_TEXT,false,()->desktopAction(actions::showDesktop));
                }
                ui.gap(body,7);
                group(body,Page.DISPLAY,"display");
                group(body,Page.SAFETY,"lock");
                group(body,Page.MORE,"grid");
                ui.gap(body,7);
                group(body,Page.SYSTEM,"settings");
                break;
            case DISPLAY:
                entry(body,"display",L10n.tr("显示器"),viewing()?L10n.tr("仅观看"):null,actions::display);
                group(body,Page.VIDEO,"sliders");group(body,Page.ZOOM,"display");
                break;
            case MORE:
                group(body,"sliders",L10n.tr("自定义工具栏"),this::configureToolbar);
                group(body,"eye",L10n.tr("自动隐藏工具栏")+" · "+L10n.tr(HIDE_MODES[hideMode]),this::configureHiding);
                group(body,Page.NETWORK,"chart");
                break;
            case FILES:
                fileList=body;
                renderReceivedFiles();
                break;
            case SAFETY:
                LinearLayout privacyRow=entry(body,"eye",L10n.tr("隐私屏"),viewing()?L10n.tr("仅观看"):privacy.desktopAvailable?null:L10n.tr("设备不支持"),actions::togglePrivacy);
                if(privacy.desktopAvailable){
                    privacyButton=privacyRow;privacyIcon=(MobileUi.Icon)privacyRow.getChildAt(0);
                    privacyCaption=(TextView)((LinearLayout)privacyRow.getChildAt(1)).getChildAt(0);
                    privacyFeedback=ui.text("",12,false);privacyFeedback.setTextColor(PANEL_TEXT2);
                    privacyFeedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(privacyFeedback);renderPrivacy();
                }
                // 仅在被控端声明并开启远程电源时显示，旧版电脑端不会出现入口。
                if(powerAvailable){
                    ui.gap(body,7);
                    String reason=viewing()?L10n.tr("仅观看"):null;
                    entry(body,"refresh",L10n.tr("重启"),reason,()->actions.power(true));
                    entry(body,"exit",L10n.tr("关机"),reason,()->actions.power(false));
                }
                break;
            case SYSTEM:
                entry(body,"lock","Ctrl+Alt+Del",viewing()?L10n.tr("仅观看"):secureAttentionVisible?null:L10n.tr("仅 Windows 被控端支持"),actions::secureAttention);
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
            TextView resolutionTitle=ui.text(L10n.tr("被控端分辨率"),12,false);resolutionTitle.setTextColor(PANEL_TEXT2);body.addView(resolutionTitle);ui.gap(body,5);
            resolutionButton=ui.action("",PANEL_TEXT,this::chooseResolution);resolutionButton.setTextSize(13);resolutionButton.setBackground(ui.background(CARD,7));body.addView(resolutionButton,ui.size(-1,34));
            resolutionFeedback=ui.text("",12,false);resolutionFeedback.setTextColor(PANEL_TEXT2);resolutionFeedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(resolutionFeedback);ui.gap(body,12);renderResolutions();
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
    }

    private FrameLayout panelIconButton(String icon,String label,Runnable click){
        FrameLayout button=new FrameLayout(getContext());
        button.addView(ui.icon(icon,PANEL_TEXT),new LayoutParams(ui.dp(20),ui.dp(20),Gravity.CENTER));
        button.setContentDescription(L10n.tr(label));
        button.setFocusable(true);
        button.setOnClickListener(v->click.run());
        return button;
    }

    private TextView panelText(String text,int size,boolean bold,int color){
        TextView view=ui.text(text,size,bold);
        view.setTextColor(color);
        return view;
    }

    private TextView caption(String label,int size,int color){
        TextView view=panelText(label,size,false,color);
        view.setGravity(Gravity.CENTER);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setIncludeFontPadding(false);
        view.setMaxLines(2);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        view.setAutoSizeTextTypeUniformWithConfiguration(8,size,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        return view;
    }

    private void panelStatus(LinearLayout body){
        LinearLayout status=ui.column();
        status.setPadding(ui.dp(10),ui.dp(5),ui.dp(8),ui.dp(6));
        status.setBackground(ui.background(CARD,8));
        LinearLayout top=ui.row();
        TextView heading=panelText(L10n.tr("网络状态"),12,true,PANEL_TEXT);
        top.addView(heading);
        View arrow=ui.icon("back",PANEL_TEXT2);
        arrow.setScaleX(-1);
        top.addView(arrow,ui.size(16,16));
        status.addView(top,ui.size(-1,-2));
        connectionStats=panelText("",11,false,PANEL_TEXT2);
        connectionStats.setFontFeatureSettings("tnum");
        status.addView(connectionStats,ui.size(-1,-2));
        privacyStatus=panelText("",11,false,PANEL_TEXT2);
        status.addView(privacyStatus,ui.size(-1,-2));
        status.setMinimumHeight(ui.dp(48));
        status.setFocusable(true);
        status.setOnClickListener(v->showPage(Page.NETWORK));

        // 与状态共用首屏空间，点击收起不会进入网络详情。
        LinearLayout first=ui.row();
        first.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        TextView collapse=ui.action(L10n.tr("收起"),PANEL_TEXT2,this::closeMenu);
        collapse.setTextSize(13);
        collapse.setMinWidth(ui.dp(48));
        collapse.setPadding(ui.dp(8),0,ui.dp(8),0);
        first.addView(collapse,ui.size(-2,48));
        body.addView(first,ui.size(-1,-2));
        renderPanelStatus();
    }

    private void panelTransfer(LinearLayout body){
        sendLabel=panelText("",12,false,PANEL_TEXT2);
        receiveLabel=panelText("",12,false,PANEL_TEXT2);
        for(TextView label:new TextView[]{sendLabel,receiveLabel}){
            label.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            label.setMaxLines(3);label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            body.addView(label,ui.size(-1,-2));
        }
        homeFiles=ui.column();
        body.addView(homeFiles,ui.size(-1,-2));
        renderTransferLabels();
        renderReceivedFiles();
    }

    private void panelQuickActions(LinearLayout body){
        HorizontalScrollView strip=new HorizontalScrollView(getContext());
        strip.setFillViewport(true);strip.setHorizontalScrollBarEnabled(false);
        body.addView(strip,ui.size(-1,-2));
        ui.gap(body,6);
        LinearLayout row=ui.row();
        row.setMinimumWidth(ui.dp(5*48+4*4));
        strip.addView(row,new FrameLayout.LayoutParams(-1,-2));
        quickButton(row,"rotate","旋转屏幕",PANEL_TEXT,actions.landscapeLocked(),
                actions.landscapeAvailable()?this::toggleLandscape:null);
        quickButton(row,"audio","声音",PANEL_TEXT,!muted,actions::mute);
        quickButton(row,"eye","仅观看",PANEL_TEXT,viewing(),gameSession==null?null:this::toggleViewing);
        quickButton(row,"pip","小窗模式",PANEL_TEXT,false,actions.pictureInPictureAvailable()?()->{
            closeMenu();actions.enterPictureInPicture();
        }:null);
        quickButton(row,"exit","退出远控",PANEL_DANGER,false,()->{closeMenu();actions.disconnect();});
    }

    private boolean viewing(){return gameSession!=null&&gameSession.isViewOnly();}
    private void toggleViewing(){
        if(gameSession==null)return;
        if(gameSession.restricted()){
            Toast.makeText(getContext(),L10n.tr("电脑仅允许观看"),Toast.LENGTH_SHORT).show();return;
        }
        // 先排队释放按键，再禁止输入。解除时不恢复麦克风或之前持续按下的动作。
        if(!viewing()){
            actions.releasePhysicalKeys();cancelMouseInput();closeKeyboard();
            if(gameActive)toggleGame();
        }
        gameSession.setLocalViewing(!viewing());
        updateBarAvailability();refreshTouchCapability();
    }

    private void panelTools(LinearLayout body){
        LinearLayout tools=ui.row();
        body.addView(tools,new LinearLayout.LayoutParams(-1,-2));
        quickButton(tools,"folder","发送文件",PANEL_TEXT,false,()->runTool(BAR_FILE));
        quickButton(tools,"clipboard","剪贴板",PANEL_TEXT,false,()->runTool(BAR_CLIPBOARD));
        quickButton(tools,"keyboard","键盘",PANEL_TEXT,false,()->runTool(BAR_KEYBOARD));
        quickButton(tools,"refresh","适应屏幕",PANEL_TEXT,false,()->runTool(BAR_FIT));
        if(actions.microphoneAvailable()){
            boolean sharing=actions.microphoneSharing();
            toggleRow(body,"microphone",sharing?"停止共享麦克风":"共享麦克风",sharing,
                    viewing()?L10n.tr("仅观看"):null,actions::toggleMicrophone);
        }
    }

    private void quickButton(LinearLayout row,String icon,String key,int color,boolean selected,Runnable click){
        LinearLayout button=ui.column();
        button.setGravity(Gravity.CENTER);
        button.setPadding(ui.dp(2),ui.dp(7),ui.dp(2),ui.dp(5));
        button.setBackground(ui.background(selected?ACCENT:CARD,10));
        button.setMinimumHeight(ui.dp(48));
        button.addView(ui.icon(icon,color),ui.size(21,21));
        ui.gap(button,3);
        String label=L10n.tr(key);
        button.addView(caption(label,11,click==null?PANEL_TEXT2:color),ui.size(-1,25));
        button.setContentDescription(label);
        button.setSelected(selected);
        button.setEnabled(click!=null);
        button.setAlpha(click==null?.56f:1f);
        if(click!=null){
            button.setFocusable(true);
            button.setOnClickListener(v->click.run());
        }
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);
        if(row.getChildCount()>0)params.setMarginStart(ui.dp(4));
        row.addView(button,params);
    }

    private void panelInput(LinearLayout body){
        toggleRow(body,"gamepad","启用按键映射",gameActive,barReason(BAR_MAPPING),this::toggleGame);
        if(gameActive){
            group(body,"gamepad",L10n.tr("切换操控方案")+" · "+gamePad.library.current().name,gamePad.dialogs::profiles);
            group(body,"sliders",L10n.tr("编辑当前方案"),()->{
                try{
                    PadLayout draft=gamePad.library.draft();
                    gamePad.dialogs.begin(draft,false);
                }catch(java.io.IOException invalid){gamePad.message("方案无效");}
            });
            group(body,"settings",L10n.tr("其他设置"),gamePad.dialogs::settings);
        }
        // 操作方式放在同一张卡内，能力限制仍由各开关独立判断。
        LinearLayout input=ui.column();
        input.setBackground(ui.background(CARD,8));
        input.setPadding(ui.dp(4),ui.dp(4),ui.dp(4),ui.dp(4));
        body.addView(input,ui.size(-1,-2));
        boolean nativeTouch=gameVideo!=null&&gameVideo.nativeTouchEnabled();
        // 触控/指针切换的是绝对/相对鼠标，平板触控独立走原生多点触控。
        SegmentedControl mode=new SegmentedControl(ui,new String[]{L10n.tr("屏幕触控"),L10n.tr("鼠标指针")},
                relative?1:0,!viewing()&&!gameModeActive()&&!nativeTouch,index->actions.mouse());
        mode.setColors(ui,CARD_SELECTED,ACCENT,PANEL_TEXT);
        input.addView(mode,ui.size(-1,-2));
        String gameReason=viewing()?L10n.tr("仅观看"):gameModeActive()?L10n.tr("游戏模式中不可用"):null;
        String touchReason=gameReason!=null?gameReason:gameSession==null||!gameSession.supportsNativeTouch()?L10n.tr("设备不支持"):null;
        toggleRow(input,"display","平板触控模式",nativeTouch,touchReason,this::toggleNativeTouch);
        String mouseReason=gameReason!=null?gameReason:nativeTouch?L10n.tr("原生触控开启时不可用"):null;
        toggleRow(input,"mouse",relative?"显示鼠标按键":"虚拟鼠标",mouseBarEnabled(),mouseReason,this::toggleMouse);
    }

    private void toggleRow(LinearLayout body,String icon,String key,boolean checked,String reason,Runnable click){
        String label=L10n.tr(key);
        LinearLayout row=entry(body,icon,label,reason,null);
        row.setBackground(null);
        ((LinearLayout.LayoutParams)row.getLayoutParams()).bottomMargin=0;
        row.setMinimumHeight(ui.dp(48));
        Switch toggle=new Switch(getContext());
        toggle.setContentDescription(label+(reason==null?"":" — "+reason));
        toggle.setChecked(checked);
        toggle.setEnabled(reason==null);
        toggle.setThumbTintList(android.content.res.ColorStateList.valueOf(PANEL_TEXT));
        toggle.setTrackTintList(android.content.res.ColorStateList.valueOf(checked?ACCENT:0xFF647084));
        row.addView(toggle,ui.size(-2,-2));
        if(reason==null){
            toggle.setOnClickListener(v->click.run());
            row.setOnClickListener(v->toggle.performClick());
        }
    }

    private void styleSegments(SegmentedControl mode){
        mode.setColors(ui,CARD,ACCENT,PANEL_TEXT);
    }

    private void group(LinearLayout body,Page page,String icon){
        group(body,icon,L10n.tr(page.title),()->showPage(page));
    }
    private void group(LinearLayout body,String icon,String title,Runnable open){
        LinearLayout row=entry(body,icon,title,null,open);
        row.setMinimumHeight(ui.dp(48));
        View arrow=ui.icon("back",PANEL_TEXT2);arrow.setScaleX(-1);row.addView(arrow,ui.size(16,16));
    }

    private LinearLayout entry(LinearLayout body,String icon,String title,String reason,Runnable click){
        LinearLayout row=ui.row();row.setMinimumHeight(ui.dp(44));row.setPadding(ui.dp(10),ui.dp(7),ui.dp(10),ui.dp(7));
        android.graphics.drawable.StateListDrawable background=new android.graphics.drawable.StateListDrawable();
        background.addState(new int[]{android.R.attr.state_selected},ui.background(CARD_SELECTED,8));
        background.addState(new int[0],ui.background(CARD,8));
        row.setBackground(background);row.addView(ui.icon(icon,reason==null?PANEL_TEXT:PANEL_TEXT2),ui.size(20,20));
        LinearLayout text=ui.column();text.setPadding(ui.dp(10),0,ui.dp(4),0);
        TextView label=panelText(title,13,true,PANEL_TEXT);text.addView(label);
        if(reason!=null){label.setTextColor(PANEL_TEXT2);ui.gap(text,3);TextView hint=ui.text(reason,12,false);hint.setTextColor(PANEL_TEXT2);text.addView(hint);}
        row.addView(text,new LinearLayout.LayoutParams(0,-2,1));
        if(reason==null&&click!=null){row.setFocusable(true);row.setOnClickListener(v->click.run());}
        LinearLayout.LayoutParams params=ui.size(-1,-2);params.bottomMargin=ui.dp(6);body.addView(row,params);
        return row;
    }

    private void renderPrivacy(){
        if(menuPage==Page.SAFETY&&(privacyButton!=null)!=privacy.desktopAvailable){
            showPage(Page.SAFETY);return;
        }
        long now=android.os.SystemClock.elapsedRealtime();privacy.tick(now);
        String warning = privacy.sessionWarning(now);
        // Acknowledging a warning hides it until the privacy state changes.
        if (!android.text.TextUtils.equals(privacyNoticeText.getText(), warning)) {
            privacyNotice.setVisibility(warning.isEmpty()?GONE:drawer==null?VISIBLE:INVISIBLE);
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
            TextView label=ui.text(title,12,false);label.setTextColor(PANEL_TEXT2);body.addView(label);ui.gap(body,5);
            group=new SegmentedControl(ui,labels,selectionIndex(),settings.supported,index->actions.videoSettings(field,values[index]));
            styleSegments(group);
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
        if(viewing()){Toast.makeText(getContext(),L10n.tr("仅观看"),Toast.LENGTH_SHORT).show();return;}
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
            videoFeedback.setTextColor(settings.failed ? 0xFF9CC1FF : PANEL_TEXT2);
            videoFeedback.setVisibility(feedback.isEmpty() ? GONE : VISIBLE);
        }
        for(SettingRow row:settingRows)row.render();
    }
    private void networkPage(LinearLayout body){
        endpointsExpanded = false;
        trafficCells=new TextView[4][3];trafficRows=new LinearLayout[4];String[] names={L10n.tr("视频"),L10n.tr("音频"),L10n.tr("数据"),L10n.tr("合计")};
        LinearLayout heading=trafficRow(body,"",new TextView[3],false);((TextView)heading.getChildAt(1)).setText(L10n.tr("接收"));((TextView)heading.getChildAt(2)).setText(L10n.tr("发送"));((TextView)heading.getChildAt(3)).setText(L10n.tr("丢包率"));
        for(int i=0;i<heading.getChildCount();i++)((TextView)heading.getChildAt(i)).setTextColor(PANEL_TEXT2);
        for(int i=0;i<4;i++)trafficRows[i]=trafficRow(body,names[i],trafficCells[i],i==3);
        ui.gap(body,10);ui.divider(body);ui.gap(body,10);
        String[] titles={L10n.tr("帧率"),L10n.tr("分辨率"),L10n.tr("画面延时"),L10n.tr("连接延时（RTT）"),L10n.tr("连接方式"),L10n.tr("本端地址"),L10n.tr("对端地址"),L10n.tr("媒体加密"),L10n.tr("被控端编码器"),L10n.tr("控制端解码器")};networkDetails=new TextView[titles.length];
        for(int i=0;i<titles.length;i++){LinearLayout row=ui.row();
            boolean longValue=i>=LOCAL_ENDPOINT && i!=ENCRYPTION;
            TextView title=ui.text(titles[i],12,false);title.setTextColor(PANEL_TEXT2);row.addView(title,longValue?new LinearLayout.LayoutParams(-2,-2):new LinearLayout.LayoutParams(0,-2,1));
            if(i==ENCRYPTION){encryptionLock=ui.icon("lock",GREEN);encryptionOpen=ui.icon("unlock",PANEL_TEXT2);for(View icon:new View[]{encryptionLock,encryptionOpen}){LinearLayout.LayoutParams p=ui.size(14,14);p.rightMargin=ui.dp(4);row.addView(icon,p);}}
            TextView value=panelText("—",12,false,PANEL_TEXT);value.setFontFeatureSettings("tnum");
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
        TextView label=panelText(title,11,total,PANEL_TEXT);row.addView(label,ui.size(28,-2));
        for(int i=0;i<3;i++){TextView cell=panelText("—",11,total,PANEL_TEXT);cell.setGravity(Gravity.END);cell.setSingleLine();cell.setFontFeatureSettings("tnum");cell.setAutoSizeTextTypeUniformWithConfiguration(8,11,1,android.util.TypedValue.COMPLEX_UNIT_SP);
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
        networkDetails[CONNECTION_MODE].setTextColor(direct?0xFF9CC1FF:PANEL_TEXT);
        networkDetails[ENCRYPTION].setTextColor(network.report!=null&&network.report.srtp?GREEN:PANEL_TEXT2);
        encryptionLock.setVisibility(network.report!=null&&network.report.srtp?VISIBLE:GONE);encryptionOpen.setVisibility(network.report!=null&&!network.report.srtp?VISIBLE:GONE);
    }
    boolean closeKeyboard(){return keyboard.close();}
    private boolean isKeyboardOpen(){return keyboard.isOpen();}
    void resetKeyboardContext(){keyboard.resetContext();}
    void keyboardInsets(int height,boolean visible,int navigation){keyboard.updateInsets(height,visible,navigation);}
    private void toggleKeyboard(){
        closeMenu();
        keyboard.bringToFront();
        keyboard.toggleInput();
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // 鼠标条把手只负责拖动位置。
    private void dragMouseBar(View handle){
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
                        if(!moved&&Math.hypot(dx,dy)<=ui.dp(4))break;
                        moved=true;x=event.getRawX();y=event.getRawY();gameVideo.moveMouseBar(dx,dy);break;
                    case MotionEvent.ACTION_POINTER_UP:
                        if(event.getPointerId(event.getActionIndex())==pointer)pointer=-1;
                        break;
                    case MotionEvent.ACTION_CANCEL: case MotionEvent.ACTION_UP:
                        pointer=-1;break;
                }
                return true;
            }
        });
    }

    void constrainPanels(){
        cancelMouseInput();
        if(menuPage==Page.DISPLAY)refreshMenu(Page.DISPLAY);
        syncVideoRail();
        requestLayout();positionMouse();
    }
    private int railWidth(){
        return getWidth()>getHeight()&&bar.getVisibility()==VISIBLE?SessionVideoArea.railWidth(ui,getWidth()):0;
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        super.onMeasure(widthSpec,heightSpec);
        int width=getMeasuredWidth(),height=getMeasuredHeight();
        boolean landscape=width>height;
        keyboard.setSessionSize(landscape,height);
        int usableHeight=height;
        if(keyboard.isOpen()){
            LayoutParams p=(LayoutParams)keyboard.getLayoutParams();
            p.height=keyboard.preferredHeight();
            p.bottomMargin=keyboard.bottomInset();
            usableHeight=Math.max(0,height-p.height-p.bottomMargin);
        }
        // 横屏为右侧固定竖栏，竖屏为底部横栏；按钮顺序两边一致，不再倒序。
        if(barLandscape==null||barLandscape!=landscape){
            barLandscape=landscape;
            bar.setOrientation(landscape?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
            bar.setBackgroundColor(landscape?RAIL_BG:BAR_BG);
            for(View button:barButtons)
                button.setLayoutParams(new LinearLayout.LayoutParams(landscape?-1:0,landscape?0:-1,1));
            barCollapse.setLayoutParams(landscape
                    ?new LinearLayout.LayoutParams(-1,ui.dp(COLLAPSE_DP))
                    :new LinearLayout.LayoutParams(ui.dp(COLLAPSE_DP),-1));
        }
        // 横屏键盘占满底部时整条竖栏让位，否则会盖住最右一列按键；竖屏底栏保持常驻。
        boolean barVisible=waiting.getVisibility()==GONE&&!barCollapsed&&!pictureInPicture&&!editing()
                &&!(landscape&&keyboard.isOpen());
        int rail=landscape&&barVisible?SessionVideoArea.railWidth(ui,width):0;
        LayoutParams toolbar=(LayoutParams)bar.getLayoutParams();
        toolbar.width=landscape?rail:width;
        toolbar.height=landscape?usableHeight:Math.min(usableHeight,ui.dp(BAR_HEIGHT_DP));
        bar.setVisibility(barVisible?VISIBLE:GONE);
        // 栏收起或让位时同步释放画面右侧占位，让视频和触摸一起恢复全宽。
        if(videoArea!=null)videoArea.setBarVisible(barVisible);
        LayoutParams notice=(LayoutParams)privacyNotice.getLayoutParams();
        notice.leftMargin=ui.dp(12);
        notice.rightMargin=rail+ui.dp(12);
        if(gamePad!=null){
            LayoutParams game=(LayoutParams)gamePad.getLayoutParams();
            gamePad.direction=landscape?1:0;
            game.rightMargin=rail;
            // 屏幕方向单独判断，软键盘挤矮可用区域时仍沿用竖屏布局。
            game.bottomMargin=height-usableHeight+(barVisible&&!landscape?toolbar.height:
                    barCollapsed&&!editing()?ui.dp(BALL_SIZE_DP+BALL_GAP_DP):0);
        }
        if(drawer!=null){
            LayoutParams panel=(LayoutParams)drawer.getLayoutParams();
            // 面板贴着栏左沿展开，与栏同屏且不覆盖栏。
            panel.width=landscape?Math.max(0,Math.min(width-rail,Math.round(width*.38f))):width;
            panel.height=landscape?usableHeight
                    :Math.min(Math.max(0,usableHeight-toolbar.height),Math.round(height*.65f));
        }
        // 球只在整组折叠后出现；面板打开时栏仍在，面板的可见性不再影响球。
        panelBall.setVisibility(!editing()&&barCollapsed&&waiting.getVisibility()==GONE&&!pictureInPicture?VISIBLE:GONE);
        super.onMeasure(widthSpec,heightSpec);
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        int usableHeight=keyboard.isOpen()?keyboard.getTop():getHeight();
        keyboardInsetChanged.accept(getHeight()-usableHeight);
        boolean landscape=getWidth()>getHeight();
        int rail=landscape&&bar.getVisibility()==VISIBLE?SessionVideoArea.railWidth(ui,getWidth()):0;
        int barLeft=landscape?getWidth()-rail:0;
        int barTop=landscape?0:Math.max(0,usableHeight-bar.getMeasuredHeight());
        if(bar.getVisibility()==VISIBLE)bar.layout(barLeft,barTop,getWidth(),usableHeight);
        // 整组收起后栏宽归零，球贴屏幕右下角。
        if(panelBall.getVisibility()==VISIBLE){
            int gap=ui.dp(BALL_GAP_DP),size=panelBall.getMeasuredWidth();
            int ballRight=getWidth()-gap;
            int ballBottom=Math.max(size,usableHeight-gap);
            panelBall.layout(ballRight-size,ballBottom-size,ballRight,ballBottom);
        }
        if(drawer!=null){
            int panelRight=landscape?barLeft:getWidth(),panelBottom=landscape?usableHeight:barTop;
            drawer.layout(panelRight-drawer.getMeasuredWidth(),panelBottom-drawer.getMeasuredHeight(),panelRight,panelBottom);
            if(animatePanel){
                animatePanel=false;
                if(isAttachedToWindow()){
                    drawer.setTranslationX(landscape?drawer.getWidth():0);
                    drawer.setTranslationY(landscape?0:drawer.getHeight());
                    drawer.animate().translationX(0).translationY(0).setDuration(180).start();
                }
            }
        }
        positionMouse();positionPrivacyNotice();
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();if(Build.VERSION.SDK_INT<30)getViewTreeObserver().addOnGlobalLayoutListener(legacyKeyboardLayout);}
    @Override protected void onDetachedFromWindow(){getViewTreeObserver().removeOnGlobalLayoutListener(legacyKeyboardLayout);cancelMouseInput();super.onDetachedFromWindow();}
}
