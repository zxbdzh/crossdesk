package cn.crossdesk.mobile;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 仅测本机控制层，不建立连接，不把入口测试当成远端动作验收。 */
@RunWith(AndroidJUnit4.class)
public class SessionControlsTest {
    private static class Actions implements SessionControls.Actions {
        int disconnects,mouseChanges,keys,mutes,landscapes;
        public void disconnect(){disconnects++;} public void display(){} public void clipboard(){}
        public void key(int code){keys++;} public void chord(int code,int[] modifiers){}
        public void shortcut(int code){} public void text(String value){} public void mute(){mutes++;}
        public void mouse(){mouseChanges++;} public void videoSettings(int field,int value){}
        public boolean landscapeAvailable(){return true;} public void toggleLandscape(){landscapes++;}
        public void retryVideoSettings(){} public void sendFile(){} public void saveFile(){}
        public void secureAttention(){}
    }
    private static Object field(Object target,String name){
        try{var f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
        catch(Exception error){throw new AssertionError(error);}
    }
    private static TextView text(View view,String key){
        if(view instanceof TextView&&((TextView)view).getText().toString().equals(L10n.tr(key)))return (TextView)view;
        if(view instanceof ViewGroup){var group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++){var found=text(group.getChildAt(i),key);if(found!=null)return found;}}
        return null;
    }
    private static View row(SessionControls controls,String key){
        TextView title=text((View)field(controls,"menu"),key);assertNotNull(key,title);
        return (View)title.getParent().getParent();
    }
    private static void layout(View controls,int width,int height){
        controls.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        controls.layout(0,0,width,height);
    }
    private static boolean touch(View target,int action,float x,float y){
        MotionEvent event=MotionEvent.obtain(0,10,action,x,y,0);
        try{return target.dispatchTouchEvent(event);}finally{event.recycle();}
    }
    private static SessionControls controls(Actions actions){
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        return new SessionControls(context,new MobileUi(context),ignored->{},actions);
    }
    @Test public void fourSlotsAndFourGroupsKeepDisconnectOnlyInDirectory(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Actions actions=new Actions();SessionControls controls=controls(actions);layout(controls,400,800);
            View handle=(View)field(controls,"handle");assertFalse((Boolean)field(controls,"railOpen"));
            handle.performClick();View[] buttons=(View[])field(controls,"railButtons");assertEquals(4,buttons.length);
            String[] labels={"键盘","鼠标","显示","操作面板"};
            for(int i=0;i<4;i++)assertEquals(L10n.tr(labels[i]),buttons[i].getContentDescription());
            buttons[3].performClick();layout(controls,400,800);
            assertEquals(312,((View)field(controls,"drawer")).getWidth());
            for(String key:new String[]{"操作","显示","声音与传输","系统"})assertTrue(row(controls,key).isClickable());
            assertNotNull(text((View)field(controls,"menu"),"断开连接"));
            row(controls,"显示").performClick();assertNull(text((View)field(controls,"menu"),"断开连接"));
            row(controls,"画面设置").performClick();assertTrue(controls.back());
            assertEquals("DISPLAY",field(controls,"menuPage").toString());
            assertTrue(controls.back());assertEquals("PANEL",field(controls,"menuPage").toString());
            View shield=(View)field(controls,"shield");
            assertTrue(touch(controls,MotionEvent.ACTION_DOWN,1,1));
            assertTrue(touch(controls,MotionEvent.ACTION_UP,1,1));
            // 离屏 View 的点击回调可能排队到 attach；单独断言遮罩点击的关闭结果。
            if(field(controls,"drawer")!=null)shield.performClick();
            assertNull(field(controls,"drawer"));
            assertEquals(0,actions.disconnects);assertEquals(0,actions.keys);
        });
    }
    @Test public void keyboardOpensComputerDirectlyAndRailCollapseKeepsItOpen(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Actions actions=new Actions();SessionControls controls=controls(actions);layout(controls,800,400);
            View handle=(View)field(controls,"handle");handle.performClick();
            ((View[])field(controls,"railButtons"))[0].performClick();layout(controls,800,400);
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            assertTrue(keyboard.isOpen());assertTrue(keyboard.isComputer());
            assertTrue(controls.indexOfChild(keyboard)>controls.indexOfChild((View)field(controls,"railScroll")));
            handle.performClick();assertTrue(keyboard.isOpen());assertTrue((Boolean)field(controls,"mouseVisible"));
            handle.performClick();layout(controls,800,400);
            View scroll=(View)field(controls,"railScroll");assertTrue(scroll.getBottom()<=keyboard.getTop());
            assertTrue(handle.getBottom()<=keyboard.getTop());controls.closeKeyboard();
        });
    }
    @Test public void hiddenMouseRemainsHiddenWhenPositioningChanges(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Actions actions=new Actions();SessionControls controls=controls(actions);layout(controls,400,800);
            ((View)field(controls,"handle")).performClick();((View[])field(controls,"railButtons"))[1].performClick();
            row(controls,"收起鼠标").performClick();assertFalse((Boolean)field(controls,"mouseVisible"));
            row(controls,"相对鼠标").performClick();assertEquals(1,actions.mouseChanges);
            controls.setRelative(false);assertFalse((Boolean)field(controls,"mouseVisible"));
            row(controls,"虚拟鼠标").performClick();assertTrue((Boolean)field(controls,"mouseVisible"));
            assertNotNull(text((View)field(controls,"menu"),"绝对鼠标"));
            controls.back();
        });
    }
    @Test public void dragCancelAndOutsideGestureDoNotTurnIntoClicks(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            SessionControls controls=controls(new Actions());
            FrameLayout parent=new FrameLayout(controls.getContext());
            View remote=new View(controls.getContext());
            var received=new java.util.ArrayList<Integer>();
            remote.setOnTouchListener((view,event)->{received.add(event.getActionMasked());return true;});
            parent.addView(remote,new FrameLayout.LayoutParams(-1,-1));
            parent.addView(controls,new FrameLayout.LayoutParams(-1,-1));
            layout(parent,400,800);
            View handle=(View)field(controls,"handle");float old= (Float)field(controls,"handleCenter");
            touch(handle,MotionEvent.ACTION_DOWN,5,5);touch(handle,MotionEvent.ACTION_MOVE,5,150);touch(handle,MotionEvent.ACTION_UP,5,150);
            assertFalse((Boolean)field(controls,"railOpen"));assertNotEquals(old,(Float)field(controls,"handleCenter"));
            touch(handle,MotionEvent.ACTION_DOWN,5,5);touch(handle,MotionEvent.ACTION_CANCEL,5,5);touch(handle,MotionEvent.ACTION_UP,5,5);
            assertFalse((Boolean)field(controls,"railOpen"));
            handle.performClick();layout(parent,400,800);
            touch(parent,MotionEvent.ACTION_DOWN,1,1);
            // 从按钮外开始，移进把手区域后仍由下层接收整个手势。
            touch(parent,MotionEvent.ACTION_MOVE,handle.getLeft()+1,handle.getTop()+1);
            touch(parent,MotionEvent.ACTION_UP,handle.getLeft()+1,handle.getTop()+1);
            assertEquals(java.util.Arrays.asList(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP),received);
            assertFalse((Boolean)field(controls,"railOpen"));
        });
    }
    @Test public void leftDockOnlyMirrorsPositionAndLandscapeDrawerUses55Percent(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            var prefs=context.getSharedPreferences("settings",Context.MODE_PRIVATE);boolean existed=prefs.contains(SessionControls.RAIL_LEFT),saved=prefs.getBoolean(SessionControls.RAIL_LEFT,false);
            try{
                prefs.edit().putBoolean(SessionControls.RAIL_LEFT,true).commit();
                SessionControls controls=controls(new Actions());layout(controls,800,400);
                View handle=(View)field(controls,"handle");assertEquals(0,handle.getLeft());handle.performClick();layout(controls,800,400);
                assertTrue(((View)field(controls,"railScroll")).getLeft()>=handle.getRight());
                View[] buttons=(View[])field(controls,"railButtons");assertEquals(L10n.tr("键盘"),buttons[0].getContentDescription());
                buttons[3].performClick();layout(controls,800,400);assertEquals(440,((View)field(controls,"drawer")).getWidth());controls.back();
            }finally{if(existed)prefs.edit().putBoolean(SessionControls.RAIL_LEFT,saved).commit();else prefs.edit().remove(SessionControls.RAIL_LEFT).commit();}
        });
    }
    @Test public void railStaysVisibleBeforeHandleIsOpened(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            SessionControls controls=controls(new Actions());layout(controls,400,800);
            assertEquals(View.VISIBLE,((View)field(controls,"railScroll")).getVisibility());
            assertFalse((Boolean)field(controls,"railOpen"));
            // 紧凑态不展开也能直接进入操作面板。
            ((View[])field(controls,"railButtons"))[3].performClick();layout(controls,400,800);
            assertEquals("PANEL",field(controls,"menuPage").toString());
        });
    }
    @Test public void panelQuickActionsReachHostActions(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Actions actions=new Actions();SessionControls controls=controls(actions);layout(controls,400,800);
            ((View[])field(controls,"railButtons"))[3].performClick();layout(controls,400,800);
            // 快捷行标签是 caption 的唯一文本，父级 column 承载点击。
            ((View)text((View)field(controls,"menu"),"横屏").getParent()).performClick();
            assertEquals(1,actions.landscapes);
            ((View)text((View)field(controls,"menu"),"声音").getParent()).performClick();
            assertEquals(1,actions.mutes);
            ((View)text((View)field(controls,"menu"),"收起鼠标").getParent()).performClick();
            assertFalse((Boolean)field(controls,"mouseVisible"));
            ((View)text((View)field(controls,"menu"),"显示器").getParent()).performClick();
            assertEquals("DISPLAY",field(controls,"menuPage").toString());
        });
    }
    @Test public void statusBarShowsStatisticsAndOpensNetworkPage(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            SessionControls controls=controls(new Actions());layout(controls,400,800);
            View bar=(View)field(controls,"statusBar");assertEquals(View.GONE,bar.getVisibility());
            controls.videoSize(1920,1080);assertEquals(View.VISIBLE,bar.getVisibility());
            controls.statistics(new RemoteNetworkStatistics.Snapshot(null,60,1920,1080,12,20,"",""));
            String shown=((TextView)field(controls,"statusText")).getText().toString();
            assertTrue(shown.contains("1920 × 1080"));assertTrue(shown.contains("60 FPS"));assertTrue(shown.contains("12 ms"));
            bar.performClick();assertEquals("NETWORK",field(controls,"menuPage").toString());
            // 抽屉压住状态条会露半截文字，面板打开时隐藏、关闭后恢复。
            assertEquals(View.INVISIBLE,bar.getVisibility());
            while(field(controls,"drawer")!=null)controls.back();
            assertEquals(View.VISIBLE,bar.getVisibility());
        });
    }
    @Test public void statusBarReflectsPrivacyScreen(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            SessionControls controls=controls(new Actions());layout(controls,400,800);controls.videoSize(1920,1080);
            RemotePrivacyScreen privacy=new RemotePrivacyScreen();
            privacy.state=3;privacy.overlay=true;privacy.received=true;privacy.supported=true;
            privacy.receivedAt=android.os.SystemClock.elapsedRealtime();
            controls.privacyScreen(privacy);
            View icon=(View)field(controls,"statusPrivacyIcon");assertEquals(View.VISIBLE,icon.getVisibility());
            privacy.state=1;privacy.overlay=false;privacy.receivedAt=android.os.SystemClock.elapsedRealtime();
            controls.privacyScreen(privacy);assertEquals(View.GONE,icon.getVisibility());
        });
    }
}
