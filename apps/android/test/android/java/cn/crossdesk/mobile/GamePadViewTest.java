package cn.crossdesk.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.widget.FrameLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static android.view.MotionEvent.*;
import static cn.crossdesk.mobile.PadLayout.*;
import static cn.crossdesk.mobile.SessionControlsTest.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class GamePadViewTest implements SessionControls.InputSession,RemoteVideoView.Session {
    private final List<Integer> keys=new ArrayList<>(),mouse=new ArrayList<>(),game=new ArrayList<>();
    private boolean viewing,relative=true;
    public boolean isViewOnly(){return viewing;}
    public boolean restricted(){return false;}
    public void setLocalViewing(boolean value){viewing=value;}
    public boolean canMapInput(){return !viewing;}
    public boolean supportsRelativeMouse(){return relative;}
    public boolean supportsNativeTouch(){return false;}
    public void mappedKey(int code,boolean down){keys.add(down?code:-code);}
    public void gameInput(int id,float x,float y,int binding){game.add(id);}
    public void pointer(float x,float y,int flag,int wheel){if(flag!=0)mouse.add(flag);}
    public void surface(Surface surface){}
    public void touch(float[] points){}

    private ActivityScenario<MainActivity> scenario;
    private Dialog window;
    private FrameLayout root;
    private SessionControls controls;
    private GamePadView pad;
    private RemoteVideoView video;
    private String prefix;
    private long down;
    private int elapsed;

    @Before public void open(){
        scenario=ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(activity->{
            prefix="test-mapping-"+UUID.randomUUID();
            // 测试只用独立偏好和记录输入的会话，不需要网络或真实桌面。
            Context c=new ContextThemeWrapper(activity,android.R.style.Theme_Material_Light_NoActionBar_Fullscreen){
                @Override public SharedPreferences getSharedPreferences(String name,int mode){
                    return super.getSharedPreferences(prefix+name,mode);
                }
            };
            MobileUi ui=new MobileUi(c);
            root=new FrameLayout(c);video=new RemoteVideoView(c,this);
            SessionVideoArea area=new SessionVideoArea(video,ui);root.addView(area);
            controls=new SessionControls(c,ui,video::setKeyboardInset,new Actions());
            root.addView(controls);controls.setHostPlatform("windows");
            controls.attachGamePad(this,video,null,c.getSharedPreferences("device",0));
            controls.attachMouseBar(area,new VirtualMouseBar(ui,video.mouseInput));
            controls.setRelative(true);video.setRelative(true);
            window=new Dialog(activity,android.R.style.Theme_Material_Light_NoActionBar_Fullscreen);
            window.setContentView(root);window.show();
            controls.videoSize(1920,1080);video.videoSize(1920,1080);
            openPanel(controls);row(controls,"启用按键映射").performClick();
            pad=(GamePadView)field(controls,"gamePad");
            assertNotNull(pad);closePanel(controls);
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }
    @After public void close(){
        if(scenario==null)return;
        try{
            scenario.onActivity(a->{
                if(window!=null)window.dismiss();
                for(String name:new String[]{"game_controls","session_toolbar","device"})a.deleteSharedPreferences(prefix+name);
            });
        }finally{scenario.close();}
    }
    private void send(int action,float... xy){
        if(action==ACTION_DOWN){down=android.os.SystemClock.uptimeMillis();elapsed=0;}
        int count=xy.length/2;
        PointerProperties[] props=new PointerProperties[count];PointerCoords[] points=new PointerCoords[count];
        for(int i=0;i<count;i++){
            props[i]=new PointerProperties();props[i].id=i;props[i].toolType=TOOL_TYPE_FINGER;
            points[i]=new PointerCoords();points[i].x=xy[2*i];points[i].y=xy[2*i+1];points[i].pressure=1;
        }
        MotionEvent e=MotionEvent.obtain(down,down+elapsed,action,count,props,points,0,0,1,1,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
        elapsed+=15;
        try{assertTrue(controls.dispatchTouchEvent(e));}finally{e.recycle();}
    }
    private View key(int at){return pad.getChildAt(at+1);}
    private float x(int at){return key(at).getX()+key(at).getWidth()/2f;}
    private float y(int at){return key(at).getY()+key(at).getHeight()/2f;}
    private void tap(int at){float x=x(at),y=y(at);send(ACTION_DOWN,x,y);send(ACTION_UP,x,y);}
    private static final int SECOND_DOWN=ACTION_POINTER_DOWN|(1<<ACTION_POINTER_INDEX_SHIFT);
    private static final int SECOND_UP=ACTION_POINTER_UP|(1<<ACTION_POINTER_INDEX_SHIFT);

    @Test public void officeAndGameKeepFingerOwnershipUntilRelease(){
        scenario.onActivity(activity->{
            layout(root,400,800);
            float cx=video.getWidth()*.5f,cy=video.getHeight()*.5f;
            send(ACTION_DOWN,x(0),y(0));
            assertEquals(List.of(17,67),keys);
            send(SECOND_DOWN,x(0),y(0),cx,cy);
            send(SECOND_UP,x(0),y(0),cx,cy);
            assertEquals(List.of(1,2),mouse);
            send(ACTION_MOVE,cx,cy);send(ACTION_UP,cx,cy);
            assertEquals(List.of(17,67,-67,-17),keys);
            assertEquals(List.of(1,2),mouse);
            keys.clear();mouse.clear();
            pad.use(PadLibrary.GAME);layout(root,800,400);
            assertTrue(controls.gameModeActive());
            cx=video.getWidth()*.5f;cy=video.getHeight()*.5f;
            float sx=x(0),sy=y(0)-key(0).getHeight()*.3f;
            send(ACTION_DOWN,sx,sy);send(SECOND_DOWN,sx,sy,cx,cy);
            send(ACTION_MOVE,sx,sy,cx+80,cy);
            assertEquals(List.of(87),keys);assertTrue(game.contains(2));
            controls.constrainPanels();
            send(SECOND_UP,sx,sy,cx+80,cy);send(ACTION_UP,sx,sy);
            assertEquals(List.of(87,-87),keys);
            barButton(controls,"键盘").performClick();
            assertEquals(View.GONE,pad.getVisibility());assertFalse(controls.gameModeActive());
            controls.closeKeyboard();assertTrue(controls.gameModeActive());
            relative=false;controls.refreshTouchCapability();assertFalse(controls.gameModeActive());
        });
    }
    @Test public void editAcrossRotationAndCancelLeavesOriginalAndToolbarIntact(){
        scenario.onActivity(activity->{
            layout(root,400,800);
            String original=pad.library.current().encode();
            openPanel(controls);row(controls,"编辑当前方案").performClick();layout(root,400,800);
            assertTrue(pad.editing());assertFalse(controls.acceptsTouchpadScroll());
            assertEquals(View.GONE,bar(controls).getVisibility());
            Place before=pad.draft.buttons.get(0).places[0];
            send(ACTION_DOWN,x(0),y(0));send(ACTION_MOVE,250,300);send(ACTION_UP,250,300);
            Place after=pad.draft.buttons.get(0).places[0];
            assertNotEquals(before,after);
            layout(root,800,400);
            assertEquals(1,pad.direction);assertEquals(before,pad.draft.buttons.get(0).places[1]);
            assertEquals(root.getWidth(),video.getWidth());
            assertEquals(video.getWidth(),pad.getWidth());
            assertTrue(controls.back());layout(root,800,400);
            assertEquals(original,pad.library.current().encode());
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertEquals(bar(controls).getLeft(),video.getRight());
            assertEquals(video.getWidth(),pad.getWidth());
            openPanel(controls);row(controls,"编辑当前方案").performClick();
            pad.draft.name="custom";pad.draft.buttons.get(0).places[0]=after;
            pad.dialogs.saveDraft();layout(root,800,400);
            assertEquals("custom",pad.library.current().name);
            assertEquals(original,pad.library.profiles.get(PadLibrary.OFFICE).encode());
            assertTrue(keys.isEmpty()&&mouse.isEmpty());
        });
    }
    @Test public void edgeWheelUsesTheVisibleCenterAndIgnoresStationaryTouches(){
        scenario.onActivity(activity->{
            MobileUi ui=new MobileUi(root.getContext());
            PadLayout p=pad.library.current();p.buttons.clear();
            p.buttons.add(new Button("menu",Kind.RADIAL,0,500,new Step(27),new Step(9),new Step(13),new Step(32)));
            pad.rebuild();layout(root,400,800);
            // 贴左边的轮盘向内移，手指退回画出的「取消」才算取消。
            float center=ui.dp(78)+ui.dp(38),y=y(0);
            send(ACTION_DOWN,x(0),y);send(ACTION_MOVE,center,y-ui.dp(78));send(ACTION_UP,center,y);
            assertTrue(keys.isEmpty());
            send(ACTION_DOWN,x(0),y);send(ACTION_UP,center,y-ui.dp(78));
            assertEquals(List.of(27,-27),keys);
            // 从键边缘落下但没有滑动，也不能误选方向。
            float rim=x(0)+ui.dp(25);
            send(ACTION_DOWN,rim,y);send(ACTION_UP,rim,y);
            assertEquals(List.of(27,-27),keys);
            assertTrue(mouse.isEmpty());
        });
    }
    @Test public void wheelRightClickAndHideNeverLeakAnExtraClick(){
        scenario.onActivity(activity->{
            PadLayout p=pad.library.current();p.buttons.clear();
            p.buttons.add(new Button("menu",Kind.RADIAL,100,850,new Step(27),new Step(9)));
            p.buttons.add(new Button("right",Kind.RIGHT_CLICK,900,850));
            p.buttons.add(new Button("hide",Kind.HIDE,100,200));
            pad.rebuild();layout(root,400,800);
            send(ACTION_DOWN,x(0),y(0));send(ACTION_MOVE,x(0),y(0)-140);send(ACTION_UP,x(0),y(0));
            assertTrue(keys.isEmpty());
            send(ACTION_DOWN,x(0),y(0));send(ACTION_UP,x(0),y(0)-140);
            assertEquals(List.of(27,-27),keys);
            tap(1);assertNotNull(video.nextRightClick);
            float cx=video.getWidth()/2f,cy=video.getHeight()/2f;
            send(ACTION_DOWN,cx,cy);send(ACTION_UP,cx,cy);
            assertNull(video.nextRightClick);assertEquals(List.of(3,4),mouse);
            tap(2);layout(root,400,800);assertTrue(pad.hidden());
            ((View)field(pad,"status")).performClick();layout(root,400,800);
            assertFalse(pad.hidden());assertEquals(List.of(3,4),mouse);
        });
    }
    @Test public void quickZoomFitAndInputKeepOfficeKeysUsableWithoutClicking(){
        scenario.onActivity(activity->{
            PadLayout p=pad.library.current();
            p.buttons.add(new Button("zoom",Kind.ZOOM,200,180));
            p.buttons.add(new Button("input",Kind.INPUT,800,180));
            pad.rebuild();layout(root,800,400);
            RemoteViewport viewport=(RemoteViewport)field(video,"viewport");
            tap(4);assertEquals(1.5f,viewport.scale(),.01f);
            barButton(controls,"适应屏幕").performClick();
            assertEquals(1,viewport.scale(),.01f);
            tap(5);layout(root,800,400);
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            assertTrue(keyboard.isOpen());assertFalse(keyboard.isComputer());
            assertEquals(View.VISIBLE,pad.getVisibility());
            assertEquals(root.getWidth(),video.getWidth());
            assertEquals(keyboard.getTop(),pad.getBottom());
            assertTrue(keys.isEmpty()&&mouse.isEmpty()&&game.isEmpty());
        });
    }
    @Test public void phoneKeyboardInsetsKeepMappingsAboveTheKeyboardAcrossRotation(){
        if(android.os.Build.VERSION.SDK_INT<30)return; // 旧版由系统调整窗口高度。
        scenario.onActivity(activity->{
            MobileUi ui=new MobileUi(root.getContext());
            pad.use(PadLibrary.TERMINAL);layout(root,800,400);
            barButton(controls,"键盘").performClick();
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            // 即使模拟器把物理键盘当作输入法，也覆盖手机键盘实际占据底部的情况。
            controls.keyboardInsets(ui.dp(170),true,0);layout(root,800,400);
            assertEquals(root.getHeight()-ui.dp(170),keyboard.getBottom());
            assertEquals(keyboard.getTop(),pad.getBottom());
            assertEquals(View.GONE,bar(controls).getVisibility());
            assertEquals(1,pad.direction);
            controls.keyboardInsets(ui.dp(300),true,0);layout(root,400,800);
            assertEquals(root.getHeight()-ui.dp(300),keyboard.getBottom());
            assertEquals(keyboard.getTop(),bar(controls).getBottom());
            assertEquals(bar(controls).getTop(),pad.getBottom());
            // 整个场景在主线程同一轮内，模拟转屏布局后到达的视频尺寸回调。
            video.videoSize(1920,1080);
            RemoteViewport viewport=(RemoteViewport)field(video,"viewport");
            // 输入法和底栏都挡住了桌面，指针找回和输入避让要用同一条可见边界。
            assertEquals(bar(controls).getTop(),viewport.visibleHeight());
            assertEquals(0,pad.direction);
            controls.keyboardInsets(0,false,0);layout(root,400,800);
            assertFalse(keyboard.isOpen());
            assertEquals(root.getHeight(),bar(controls).getBottom());
            assertEquals(bar(controls).getTop(),viewport.visibleHeight());
            assertTrue(keys.isEmpty()&&mouse.isEmpty());
        });
    }
    @Test public void hiddenPointerStopsMouseMacroBeforeClickOrNextStep(){
        scenario.onActivity(activity->{
            layout(root,400,800);
            video.mouseInput.move(.95f,.5f);video.zoomLocally(3);
            pad.input.start(new Button("click",Kind.ONCE,0,0,new Step(LEFT),new Step(27)));
            assertNull(pad.input.running);assertTrue(mouse.isEmpty());assertTrue(keys.isEmpty());
            pad.input.tap(new Step(LEFT));assertEquals(List.of(1,2),mouse);
        });
    }
    @Test public void mappingOnlyAutoHideWaitsForCloseAndRespectsManualExpansion(){
        scenario.onActivity(activity->{
            openPanel(controls);row(controls,"启用按键映射").performClick();closePanel(controls);
            controls.getContext().getSharedPreferences("session_toolbar",0).edit().putInt("hide",1).apply();
            Context c=controls.getContext();
            SessionControls next=new SessionControls(c,new MobileUi(c),ignored->{},new Actions());
            next.attachGamePad(this,video);next.videoSize(1920,1080);layout(next,400,800);
            assertEquals(View.VISIBLE,bar(next).getVisibility());
            openPanel(next);row(next,"启用按键映射").performClick();layout(next,400,800);
            assertEquals(View.VISIBLE,bar(next).getVisibility());
            closePanel(next);layout(next,400,800);assertEquals(View.VISIBLE,ball(next).getVisibility());
            ball(next).performClick();layout(next,800,400);
            openPanel(next);closePanel(next);layout(next,800,400);
            assertEquals(View.VISIBLE,bar(next).getVisibility());
            openPanel(next);row(next,"启用按键映射").performClick();closePanel(next);layout(next,800,400);
            assertEquals(View.VISIBLE,bar(next).getVisibility());
        });
    }
    @Test public void terminalListAndMacroPreviewRequireAnExplicitChoice(){
        scenario.onActivity(activity->{
            pad.use(PadLibrary.TERMINAL);layout(root,400,800);
            tap(2);assertTrue(keys.isEmpty());
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity->{
            var list=((android.app.AlertDialog)field(pad.dialogs,"current")).getListView();
            list.performItemClick(list.getChildAt(1),1,1);
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity->{
            assertEquals(List.of(17,68,-68,-17),keys);keys.clear();
            Button action=new Button("once",Kind.ONCE,0,0,new Step(27));
            pad.library.current().buttons.add(action);pad.rebuild();layout(root,400,800);
            tap(7);assertTrue(keys.isEmpty());assertNull(pad.input.running);
            ((android.app.AlertDialog)field(pad.dialogs,"current")).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity->{
            assertTrue(keys.isEmpty());layout(root,400,800);
            tap(7);assertEquals(List.of(27),keys);assertNotNull(pad.input.running);
            ((View)field(pad,"status")).performClick();
            assertNull(pad.input.running);assertEquals(List.of(27,-27),keys);
        });
    }
    @Test public void viewingStopsMacroAndDoesNotRestoreIt(){
        scenario.onActivity(activity->{
            layout(root,400,800);
            pad.input.start(new Button("test",Kind.REPEAT,0,0,new Step(17,86)));
            openPanel(controls);quick(controls,"仅观看").performClick();
            assertTrue(viewing);assertNull(pad.input.running);assertNull(field(controls,"gamePad"));
            quick(controls,"仅观看").performClick();
            assertFalse(viewing);assertEquals(List.of(17,86,-86,-17),keys);
        });
    }
}
