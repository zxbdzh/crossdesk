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
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 只验证本机交互和宿主回调，远端动作另做联调。 */
@RunWith(AndroidJUnit4.class)
public class SessionControlsTest {
    static class Actions implements SessionControls.Actions {
        int disconnects, mouseChanges, mutes, rotations, taskViews, desktops, smallWindows;
        int filePickers, clipboards;
        final List<File> savedFiles=new ArrayList<>();
        boolean desktop = true, pip = true;
        public void disconnect(){disconnects++;}
        public void display(){}
        public void clipboard(){clipboards++;}
        int lastKey, chords;
        int[] lastModifiers;
        public void key(int code){}
        public void chord(int code,int[] modifiers){chords++;lastKey=code;lastModifiers=modifiers;}
        public void shortcut(int code){}
        public void text(String value){}
        public void mute(){mutes++;}
        public void mouse(){mouseChanges++;}
        public void videoSettings(int field,int value){}
        public boolean landscapeAvailable(){return true;}
        public void toggleLandscape(){rotations++;}
        public boolean desktopShortcutsAvailable(){return desktop;}
        public void taskView(){taskViews++;}
        public void showDesktop(){desktops++;}
        public boolean pictureInPictureAvailable(){return pip;}
        public void enterPictureInPicture(){smallWindows++;}
        public void retryVideoSettings(){}
        public void sendFile(){filePickers++;}
        public void saveFile(File file){savedFiles.add(file);}
        public void secureAttention(){}
    }

    static Object field(Object target,String name){
        try{var f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
        catch(ReflectiveOperationException error){throw new AssertionError(error);}
    }
    private static TextView text(View view,String key){
        if(view instanceof TextView label&&label.getText().toString().equals(L10n.tr(key)))return label;
        if(view instanceof ViewGroup group){
            for(int i=0;i<group.getChildCount();i++){
                var found=text(group.getChildAt(i),key);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private static TextView panelText(SessionControls controls,String key){
        TextView title=text((View)field(controls,"menu"),key);
        assertNotNull(key,title);
        return title;
    }
    static View row(SessionControls controls,String key){return (View)panelText(controls,key).getParent().getParent();}
    static View quick(SessionControls controls,String key){return (View)panelText(controls,key).getParent();}
    static View ball(SessionControls controls){return (View)field(controls,"panelBall");}
    static LinearLayout bar(SessionControls controls){return (LinearLayout)field(controls,"bar");}
    static View barButton(SessionControls controls,String key){
        TextView label=text(bar(controls),key);
        assertNotNull(key,label);
        return (View)label.getParent();
    }
    static void openPanel(SessionControls controls){barButton(controls,"操作").performClick();}
    private static void collapseBar(SessionControls controls){((View)field(controls,"barCollapse")).performClick();}
    static void closePanel(SessionControls controls){((View)field(controls,"shield")).performClick();}
    private static void openKeyboard(SessionControls controls){openPanel(controls);quick(controls,"键盘").performClick();}
    private static View drawer(SessionControls controls){return (View)field(controls,"drawer");}
    static void layout(View controls,int widthDp,int heightDp){
        MobileUi ui=new MobileUi(controls.getContext());
        int width=ui.dp(widthDp),height=ui.dp(heightDp);
        controls.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        controls.layout(0,0,width,height);
    }
    private static boolean touch(View target,int action,float x,float y){
        MotionEvent event=MotionEvent.obtain(0,10,action,x,y,0);
        try{return target.dispatchTouchEvent(event);}finally{event.recycle();}
    }
    private static SessionControls controls(Actions actions){
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SessionControls controls=new SessionControls(context,new MobileUi(context),ignored->{},actions);
        controls.videoSize(1920,1080);
        return controls;
    }
    private static void onMain(Runnable test){InstrumentationRegistry.getInstrumentation().runOnMainSync(test);}

    @Test public void composingTextStaysLocalUntilCommittedEvenAcrossRotation(){
        onMain(()->{
            var edits=new java.util.ArrayList<String>();
            Actions actions=new Actions(){
                public boolean textEdit(int count,String value){edits.add(count+":"+value);return true;}
            };
            SessionControls controls=controls(actions);
            controls.setHostPlatform("windows");
            layout(controls,400,800);
            barButton(controls,"键盘").performClick();
            layout(controls,400,800);
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            RemoteKeyboardInput input=(RemoteKeyboardInput)field(keyboard,"editor");
            var connection=input.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
            assertTrue(connection.setComposingText("zhong",1));
            visibleKey(keyboard,"复制").performClick();
            visibleKey(keyboard,"电脑键盘").performClick();
            layout(controls,800,400);
            assertTrue(edits.isEmpty());
            assertFalse(keyboard.isComputer());
            assertEquals(0,actions.chords);
            assertTrue(connection.commitText("中",1));
            visibleKey(keyboard,"电脑键盘").performClick();
            assertTrue(keyboard.isComputer());
            controls.closeKeyboard();
            barButton(controls,"键盘").performClick();
            assertFalse(keyboard.isComputer());
            assertEquals(List.of("0:中"),edits);
        });
    }

    @Test public void toolbarKeepsFixedButtonsAndViewingNeverUnlocksHost(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            Context context=controls.getContext();
            try(NativeSession session=new NativeSession(context,"test",1,"test-pc","",null)){
                controls.attachGamePad(session,new RemoteVideoView(context,session));
                controls.saveTools(4,5);
                layout(controls,400,800);
                barButton(controls,"展示所有窗口").performClick();
                assertEquals(1,actions.taskViews);
                controls.saveTools(4,4);
                layout(controls,800,400);
                barButton(controls,"显示桌面").performClick();
                assertEquals(1,actions.desktops);
                controls.saveTools(2,3);
                barButton(controls,"剪贴板").performClick();
                assertEquals(1,actions.clipboards);
                barButton(controls,"适应屏幕").performClick();
                openPanel(controls);
                quick(controls,"旋转屏幕").performClick();
                assertEquals(1,actions.rotations);
                quick(controls,"仅观看").performClick();
                assertTrue(session.isViewOnly());
                barButton(controls,"剪贴板").performClick();
                assertEquals(1,actions.clipboards);
                quick(controls,"仅观看").performClick();
                assertFalse(session.isViewOnly());
                session.setViewOnly(true);
                quick(controls,"仅观看").performClick();
                assertTrue(session.isViewOnly());
            }finally{controls.saveTools(2,3);}
        });
    }
    @Test public void barStaysFixedAndCollapsesIntoBallAfterRotation(){
        onMain(()->{
            Actions actions=new Actions();actions.desktop=false;
            SessionControls controls=controls(actions);
            controls.setHostPlatform("linux");
            MobileUi ui=new MobileUi(controls.getContext());
            // 竖屏：底部四按钮横栏默认可见，无球、无面板。
            layout(controls,400,800);
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertEquals(View.GONE,ball(controls).getVisibility());
            assertEquals(0,bar(controls).getLeft());
            assertEquals(controls.getHeight()-ui.dp(54),bar(controls).getTop());
            openPanel(controls);layout(controls,400,800);
            assertEquals(controls.getWidth(),drawer(controls).getWidth());
            assertEquals(bar(controls).getTop(),drawer(controls).getBottom());
            quick(controls,"发送文件").performClick();
            openPanel(controls);quick(controls,"剪贴板").performClick();
            assertEquals(1,actions.filePickers);assertEquals(1,actions.clipboards);

            // 横屏：竖栏固定在最右侧，面板贴着栏左沿展开，栏不被面板遮住。
            layout(controls,800,400);
            int rail=Math.min(ui.dp(62),controls.getWidth()/4);
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertEquals(controls.getWidth()-rail,bar(controls).getLeft());
            assertEquals(controls.getHeight(),bar(controls).getBottom());
            openPanel(controls);layout(controls,800,400);
            assertEquals(bar(controls).getLeft(),drawer(controls).getRight());
            assertEquals(Math.round(controls.getWidth()*.38f),drawer(controls).getWidth());
            closePanel(controls);
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertEquals(View.GONE,ball(controls).getVisibility());
        });
    }

    @Test public void videoReservesRailOnlyWhileBarIsShown(){
        onMain(()->{
            SessionControls controls=controls(new Actions());
            MobileUi ui=new MobileUi(controls.getContext());
            FrameLayout parent=new FrameLayout(controls.getContext());
            RemoteVideoView remote=new RemoteVideoView(controls.getContext(),(RemoteVideoView.Session)null);
            SessionVideoArea area=new SessionVideoArea(remote,ui);
            controls.attachGamePad(null,remote);
            controls.attachMouseBar(area,new VirtualMouseBar(ui,remote.mouseInput));
            parent.addView(area,new FrameLayout.LayoutParams(-1,-1));
            parent.addView(controls,new FrameLayout.LayoutParams(-1,-1));
            // 横屏栏占位：画面宽度等于屏宽减栏宽，边缘触摸落在栏上而不是远端。
            layout(parent,440,400);
            int rail=Math.min(ui.dp(62),parent.getWidth()/4);
            assertEquals(0,remote.getLeft());
            assertEquals(parent.getWidth()-rail,remote.getRight());

            var points=new java.util.ArrayList<Float>();
            View cursor=remote.getChildAt(1);
            cursor.setOnTouchListener((v,e)->{if(e.getActionMasked()==MotionEvent.ACTION_DOWN)points.add(e.getX());return true;});
            tap(parent,parent.getWidth()-2,1);
            assertTrue("栏上的触摸不能穿到远端",points.isEmpty());
            tap(parent,parent.getWidth()-rail-2,1);
            assertEquals(java.util.List.of((float)(parent.getWidth()-rail-2)),points);

            // 横屏键盘弹出时栏让位，收起后栏与占位一起回来。
            openKeyboard(controls);layout(parent,440,400);
            assertEquals(parent.getWidth(),remote.getRight());
            // 保持键盘打开转屏，第一帧就应按新方向给底栏留位、给侧栏让位。
            layout(parent,400,800);
            assertEquals(parent.getHeight()-bar(controls).getHeight(),remote.getBottom());
            layout(parent,440,400);
            assertEquals(parent.getWidth(),remote.getRight());
            assertEquals(parent.getHeight(),remote.getBottom());
            controls.closeKeyboard();layout(parent,440,400);
            assertEquals(parent.getWidth()-rail,remote.getRight());

            // 整组收起后画面恢复全宽，右下角触摸重新落到远端。
            collapseBar(controls);layout(parent,440,400);
            assertEquals(parent.getWidth(),remote.getRight());
            points.clear();
            tap(parent,parent.getWidth()-2,1);
            assertEquals(java.util.List.of(parent.getWidth()-2f),points);

            remote.setPictureInPicture(true);controls.setPictureInPicture(true);layout(parent,440,400);
            assertEquals(0,remote.getLeft());assertEquals(parent.getWidth(),remote.getRight());
            remote.setPictureInPicture(false);controls.setPictureInPicture(false);layout(parent,400,800);
            assertEquals(0,remote.getLeft());assertEquals(parent.getWidth(),remote.getRight());
            assertEquals(parent.getHeight(),remote.getBottom());
            ball(controls).performClick();layout(parent,400,800);
            assertEquals(bar(controls).getTop(),remote.getBottom());
            collapseBar(controls);layout(parent,400,800);
            assertEquals(parent.getHeight(),remote.getBottom());
        });
    }

    @Test public void onlyBarCollapseLeavesABallAndPanelCollapseKeepsBar(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            layout(controls,800,400);
            // 栏默认可见，此时没有球；面板打开后栏仍在原位。
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertEquals(View.GONE,ball(controls).getVisibility());
            openPanel(controls);
            assertNotNull(drawer(controls));
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            // 面板自己的「收起」只关面板，栏不折叠、不出现球。
            panelText(controls,"收起").performClick();layout(controls,800,400);
            assertNull(drawer(controls));
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertEquals(View.GONE,ball(controls).getVisibility());

            // 退出远控、返回键和点遮罩同样只关面板。
            openPanel(controls);quick(controls,"退出远控").performClick();
            assertEquals(1,actions.disconnects);assertNull(drawer(controls));
            openPanel(controls);assertTrue(controls.back());assertNull(drawer(controls));
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            openPanel(controls);closePanel(controls);assertNull(drawer(controls));

            // 栏上的收起：整组消失，只剩右下角悬浮球。
            openPanel(controls);collapseBar(controls);layout(controls,800,400);
            assertNull(drawer(controls));
            assertEquals(View.GONE,bar(controls).getVisibility());
            assertEquals(View.VISIBLE,ball(controls).getVisibility());
            assertTrue(ball(controls).getRight()<=controls.getWidth());
            assertTrue(ball(controls).getBottom()<=controls.getHeight());
            // 点球只恢复栏，不默认弹出操作面板。
            ball(controls).performClick();layout(controls,800,400);
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertNull(drawer(controls));
            assertEquals(View.GONE,ball(controls).getVisibility());

            // 键盘和文件工具从面板进入，关闭后栏仍是入口。
            openKeyboard(controls);
            assertTrue(((RemoteKeyboard)field(controls,"keyboard")).isOpen());assertNull(drawer(controls));
            controls.closeKeyboard();layout(controls,800,400);
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            openPanel(controls);quick(controls,"发送文件").performClick();
            openPanel(controls);quick(controls,"剪贴板").performClick();
            assertEquals(1,actions.filePickers);assertEquals(1,actions.clipboards);

            openPanel(controls);quick(controls,"小窗模式").performClick();
            assertEquals(1,actions.smallWindows);assertNull(drawer(controls));
        });
    }

    private static void tap(View target,float x,float y){
        touch(target,MotionEvent.ACTION_DOWN,x,y);
        touch(target,MotionEvent.ACTION_UP,x,y);
    }

    @Test public void sessionStartsWithBarAndNeverOpensPanelByItself(){
        onMain(()->{
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            SessionControls controls=new SessionControls(context,new MobileUi(context),ignored->{},new Actions());
            controls.videoSize(1920,1080);
            layout(controls,800,400);
            // 首帧只显示栏，不再自动弹出操作面板。
            assertNotNull(bar(controls));
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertNull("首帧不应自动展开面板",drawer(controls));
            assertEquals(View.GONE,ball(controls).getVisibility());

            collapseBar(controls);layout(controls,800,400);
            assertEquals(View.VISIBLE,ball(controls).getVisibility());
            ball(controls).performClick();layout(controls,800,400);
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            assertNull(drawer(controls));

            // 画面尺寸变化不会再次自动弹面板。
            controls.videoSize(1280,720);
            assertNull(drawer(controls));
        });
    }

    @Test public void desktopAndPanelShortcutsRespectAvailability(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            actions.desktop=false;
            controls.setHostPlatform("linux");
            openPanel(controls);
            assertNull(text(drawer(controls),"展示所有窗口"));
            assertNull(text(drawer(controls),"显示桌面"));
            actions.desktop=true;
            controls.setHostPlatform("windows");
            quick(controls,"展示所有窗口").performClick();
            assertNull(drawer(controls));
            openPanel(controls);quick(controls,"显示桌面").performClick();
            assertEquals(1,actions.taskViews);assertEquals(1,actions.desktops);
            actions.pip=false;
            openPanel(controls);
            assertFalse(quick(controls,"小窗模式").isEnabled());
            quick(controls,"声音").performClick();
            assertEquals(1,actions.mutes);
            quick(controls,"退出远控").performClick();
            assertEquals(1,actions.disconnects);assertNull(drawer(controls));
            actions.pip=true;
            openPanel(controls);quick(controls,"小窗模式").performClick();
            assertEquals(1,actions.smallWindows);assertNull(drawer(controls));
        });
    }

    @Test public void keyboardAndPanelCanSwitchWithoutOverlap(){
        onMain(()->{
            SessionControls controls=controls(new Actions());
            layout(controls,800,400);
            openKeyboard(controls);layout(controls,800,400);
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            assertTrue(keyboard.isOpen());assertFalse(keyboard.isComputer());
            assertTrue(visibleKey(keyboard,"输入法").isSelected());
            assertNull(drawer(controls));
            var closeButtons=new java.util.ArrayList<View>();
            keyboard.findViewsWithText(closeButtons,L10n.tr("收起键盘"),View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            closeButtons.stream().filter(v->((View)v.getParent()).getVisibility()==View.VISIBLE)
                    .findFirst().orElseThrow().performClick();
            layout(controls,800,400);
            assertFalse(keyboard.isOpen());
            assertEquals(View.VISIBLE,bar(controls).getVisibility());
            openPanel(controls);layout(controls,800,400);
            assertNotNull(drawer(controls));
        });
    }

    private static TextView visibleKey(View view,String key){
        if(view.getVisibility()!=View.VISIBLE)return null;
        if(view instanceof TextView label&&(label.getText().toString().equals(L10n.tr(key))
                ||L10n.tr(key).equals(label.getContentDescription())))return label;
        if(view instanceof ViewGroup group){
            for(int i=0;i<group.getChildCount();i++){
                TextView found=visibleKey(group.getChildAt(i),key);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void landscapeKeyboardKeepsCommonKeysInReach(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            controls.setHostPlatform("windows");
            layout(controls,730,410);
            openKeyboard(controls);
            layout(controls,730,410);
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            for(String key:new String[]{"Esc","Tab","复制","粘贴"})assertNotNull(key,visibleKey(keyboard,key));
            visibleKey(keyboard,"电脑键盘").performClick();
            layout(controls,730,410);
            assertTrue(visibleKey(keyboard,"电脑键盘").isSelected());
            assertNotNull(visibleKey(keyboard,"输入法"));
            assertNotNull(visibleKey(keyboard,"Space"));
            assertNull(visibleKey(keyboard,"F12"));
            assertNull(visibleKey(keyboard,"符号功能"));
            visibleKey(keyboard,"Ctrl").performClick();
            visibleKey(keyboard,"C").performClick();
            assertEquals(0x43,actions.lastKey);
            assertArrayEquals(new int[]{17},actions.lastModifiers);
            visibleKey(keyboard,"Space").performClick();
            assertEquals(32,actions.lastKey);
            assertArrayEquals(new int[0],actions.lastModifiers);
            visibleKey(keyboard,"Shift").performClick();
            visibleKey(keyboard,"!").performClick();
            assertEquals(0x31,actions.lastKey);
            assertArrayEquals(new int[]{16},actions.lastModifiers);

            visibleKey(keyboard,"组合键模式").performClick();
            visibleKey(keyboard,"Ctrl").performClick();
            visibleKey(keyboard,"C").performClick();
            visibleKey(keyboard,"V").performClick();
            assertEquals(0x56,actions.lastKey);
            assertArrayEquals(new int[]{17},actions.lastModifiers);
            visibleKey(keyboard,"组合键模式").performClick();
            visibleKey(keyboard,"V").performClick();
            assertArrayEquals(new int[0],actions.lastModifiers);

            visibleKey(keyboard,"快捷键").performClick();
            assertTrue(visibleKey(keyboard,"快捷键").isSelected());
            assertNull(visibleKey(keyboard,"按键"));
            assertNull(visibleKey(keyboard,"›"));
            ((View)visibleKey(keyboard,"F12").getParent()).performClick();
            assertEquals(0x7B,actions.lastKey);
            assertArrayEquals(new int[0],actions.lastModifiers);
            ((View)visibleKey(keyboard,"?").getParent()).performClick();
            assertEquals(0xBF,actions.lastKey);
            assertArrayEquals(new int[]{16},actions.lastModifiers);
            visibleKey(keyboard,"电脑键盘").performClick();
            assertNull(visibleKey(keyboard,"F12"));
            layout(controls,410,730);
            assertNotNull(visibleKey(keyboard,"符号功能"));
        });
    }

    @Test public void shortcutsUseScrollableUuGridWithoutDuplicateKeyLabels(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            controls.setHostPlatform("windows");
            layout(controls,730,410);
            openKeyboard(controls);
            layout(controls,730,410);
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            visibleKey(keyboard,"快捷键").performClick();
            layout(controls,730,410);
            for(String removed:new String[]{"常用","按键","系统","我的","上一页","下一页","管理与自定义"})
                assertNull(removed,visibleKey(keyboard,removed));
            TextView edit=visibleKey(keyboard,"编辑");
            assertNotNull(edit);
            View grid=findType(keyboard,android.widget.GridLayout.class);
            assertNotNull(grid);
            assertEquals(6,((android.widget.GridLayout)grid).getColumnCount());
            ViewGroup copy=(ViewGroup)visibleKey(keyboard,"复制").getParent();
            assertEquals("Ctrl+C",((TextView)copy.getChildAt(0)).getText().toString());
            assertEquals(L10n.tr("复制"),((TextView)copy.getChildAt(1)).getText().toString());
            ViewGroup closeWindow=(ViewGroup)visibleKey(keyboard,"关闭窗口").getParent();
            closeWindow.performClick();
            assertEquals(0x73,actions.lastKey);
            assertArrayEquals(new int[]{18},actions.lastModifiers);
            ViewGroup lockScreen=(ViewGroup)visibleKey(keyboard,"锁定屏幕").getParent();
            lockScreen.performClick();
            assertEquals(0x4C,actions.lastKey);
            assertArrayEquals(new int[]{91},actions.lastModifiers);
            actions.chords=0;
            assertEquals("长组合键仍保持一行，不把末尾字符挤到下一行",1,visibleKey(keyboard,"Ctrl+Shift+Esc").getMaxLines());
            assertTrue(((View)edit.getParent()).isClickable());
            ViewGroup esc=(ViewGroup)visibleKey(keyboard,"Esc").getParent();
            assertEquals("单按键不能重复展示标题和键名",1,esc.getChildCount());
            assertTrue(esc.getHeight()>=new MobileUi(controls.getContext()).dp(48));
            android.widget.ScrollView scroll=(android.widget.ScrollView)findType(keyboard,android.widget.ScrollView.class);
            assertNotNull(scroll);
            assertTrue("全部快捷键可纵向滚动，而非每页只留六项",grid.getHeight()>scroll.getHeight());
            dragAcrossKeyboard(keyboard,visibleKey(keyboard,"剪切"),visibleKey(keyboard,"复制"));
            assertEquals("滚动不向远端发键",0,actions.chords);
            copy.performClick();
            assertEquals(0x43,actions.lastKey);
            assertArrayEquals(new int[]{17},actions.lastModifiers);
            scroll.scrollTo(0,0);
            layout(controls,410,730);
            grid=findType(keyboard,android.widget.GridLayout.class);
            assertNotNull(grid);
            assertEquals(3,((android.widget.GridLayout)grid).getColumnCount());
            keyboard.close();
        });
    }

    private static View findType(View view,Class<?> type){
        if(view.getVisibility()!=View.VISIBLE)return null;
        if(type.isInstance(view))return view;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            View found=findType(group.getChildAt(i),type);
            if(found!=null)return found;
        }
        return null;
    }

    @Test public void landscapeComputerKeyboardSwipesWithoutSendingKeys(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            controls.setHostPlatform("windows");
            layout(controls,730,410);
            openKeyboard(controls);
            layout(controls,730,410);
            RemoteKeyboard keyboard=(RemoteKeyboard)field(controls,"keyboard");
            visibleKey(keyboard,"电脑键盘").performClick();
            layout(controls,730,410);
            TextView tab=visibleKey(keyboard,"电脑键盘");
            TextView ctrl=visibleKey(keyboard,"Ctrl");
            dragAcrossKeyboard(keyboard,visibleKey(keyboard,"Win"),visibleKey(keyboard,"组合键模式"));
            assertNotNull(visibleKey(keyboard,"T"));
            assertFalse(visibleKey(keyboard,"Win").isSelected());
            ctrl.performClick();
            layout(controls,730,410);
            ctrl=visibleKey(keyboard,"Ctrl");

            // 滑动从可点击的按键起手，并在同一行的另一个键上抬起。
            dragAcrossKeyboard(keyboard,visibleKey(keyboard,"T"),visibleKey(keyboard,"W"));
            layout(controls,730,410);
            assertEquals(0,actions.chords);
            assertSame(tab,visibleKey(keyboard,"电脑键盘"));
            assertSame(ctrl,visibleKey(keyboard,"Ctrl"));
            assertTrue(ctrl.isSelected());
            assertTrue(tab.isSelected());
            assertNull(visibleKey(keyboard,"T"));
            visibleKey(keyboard,"F12").performClick();
            assertEquals(0x7B,actions.lastKey);
            assertArrayEquals(new int[]{17},actions.lastModifiers);
            assertFalse(visibleKey(keyboard,"Ctrl").isSelected());
            visibleKey(keyboard,"Shift").performClick();
            visibleKey(keyboard,"?").performClick();
            assertEquals(0xBF,actions.lastKey);
            assertArrayEquals(new int[]{16},actions.lastModifiers);
            visibleKey(keyboard,"Shift").performClick();
            visibleKey(keyboard,"+").performClick();
            assertEquals(0xBB,actions.lastKey);
            assertArrayEquals(new int[]{16},actions.lastModifiers);
            visibleKey(keyboard,"PrtScr").performClick();
            assertEquals(0x2C,actions.lastKey);

            layout(controls,730,410);
            dragAcrossKeyboard(keyboard,visibleKey(keyboard,"F4"),visibleKey(keyboard,"F3"));
            assertNotNull(visibleKey(keyboard,"F12"));
            // 横滑已接管手势，即使抬手落到修饰键行也不能触发按键。
            dragAcrossKeyboard(keyboard,visibleKey(keyboard,"F2"),visibleKey(keyboard,"Win"));
            assertFalse(visibleKey(keyboard,"Win").isSelected());
            assertEquals(4,actions.chords);
            assertNull(visibleKey(keyboard,"F12"));
            assertNotNull(visibleKey(keyboard,"T"));
        });
    }

    private static void dragAcrossKeyboard(RemoteKeyboard keyboard,View from,View to){
        android.graphics.Rect start=new android.graphics.Rect(0,0,from.getWidth(),from.getHeight());
        android.graphics.Rect end=new android.graphics.Rect(0,0,to.getWidth(),to.getHeight());
        keyboard.offsetDescendantRectToMyCoords(from,start);
        keyboard.offsetDescendantRectToMyCoords(to,end);
        float x=start.exactCenterX(), y=start.exactCenterY(), dx=end.exactCenterX()-x;
        assertTrue(touch(keyboard,MotionEvent.ACTION_DOWN,x,y));
        touch(keyboard,MotionEvent.ACTION_MOVE,x+dx/2,y);
        touch(keyboard,MotionEvent.ACTION_MOVE,x+dx,end.exactCenterY());
        touch(keyboard,MotionEvent.ACTION_UP,x+dx,end.exactCenterY());
    }

    @Test public void outsideGesturesReachRemoteOnlyWhenPanelIsClosed(){
        onMain(()->{
            SessionControls controls=controls(new Actions());
            FrameLayout parent=new FrameLayout(controls.getContext());
            View remote=new View(controls.getContext());
            var events=new java.util.ArrayList<Integer>();
            remote.setOnTouchListener((view,event)->{events.add(event.getActionMasked());return true;});
            parent.addView(remote,new FrameLayout.LayoutParams(-1,-1));
            parent.addView(controls,new FrameLayout.LayoutParams(-1,-1));
            layout(parent,400,800);
            touch(parent,MotionEvent.ACTION_DOWN,1,1);
            touch(parent,MotionEvent.ACTION_MOVE,1,parent.getHeight()-2);
            touch(parent,MotionEvent.ACTION_UP,1,parent.getHeight()-2);
            assertEquals(java.util.List.of(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP),events);
            openPanel(controls);layout(parent,400,800);events.clear();
            assertTrue(touch(parent,MotionEvent.ACTION_DOWN,1,1));
            assertTrue(touch(parent,MotionEvent.ACTION_UP,1,1));
            assertTrue(events.isEmpty());
            if(drawer(controls)!=null)((View)field(controls,"shield")).performClick();
            assertNull(drawer(controls));
        });
    }

    @Test public void panelInputAndSubpagesKeepExistingRoutes(){
        onMain(()->{
            Actions actions=new Actions();SessionControls controls=controls(actions);
            openPanel(controls);
            // 底部工具栏移除后，发送文件、剪贴板、键盘都从操作首页进入。
            for(String key:new String[]{"发送文件","剪贴板","键盘"})assertNotNull(text(drawer(controls),key));
            for(String key:new String[]{"显示","安全","更多","系统快捷操作"})assertTrue(row(controls,key).isClickable());
            assertNotNull(text(drawer(controls),"启用按键映射"));
            assertNull(text(drawer(controls),"外设"));
            assertFalse(row(controls,"启用按键映射").isClickable());
            panelText(controls,"屏幕触控").performClick();
            assertEquals(1,actions.mouseChanges);
            controls.setRelative(false);
            panelText(controls,"虚拟鼠标");
            row(controls,"显示").performClick();row(controls,"画面设置").performClick();
            assertTrue(controls.back());assertTrue(row(controls,"显示器").isClickable());
            assertTrue(controls.back());assertNotNull(panelText(controls,"退出远控"));
            row(controls,"更多").performClick();
            assertTrue(row(controls,"网络状态").isClickable());
            for(String key:new String[]{"保存收到的文件"})assertNull(text(drawer(controls),key));
        });
    }

    @Test public void fileStatusAndSaveStayOnThePanelHome(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            SessionFiles files=new SessionFiles(uri->{},feedback->{});
            File first=new File("/received/first/sample.txt");
            openPanel(controls);
            assertNull(text(drawer(controls),"保存"));
            files.transfer(first.getName(),.42,false,null);
            controls.fileStatus(files.sendStatus(),files.receiveStatus(),files.received());
            assertTrue(panelText(controls,files.receiveStatus()).getText().toString().endsWith(" · 42%"));
            assertNull(text(drawer(controls),"保存"));
            files.transfer(first.getName(),1,false,first);
            controls.fileStatus(files.sendStatus(),files.receiveStatus(),files.received());
            TextView save=panelText(controls,"保存");
            var visible=new android.graphics.Rect();
            for(int[] size:new int[][]{{680,320},{320,680}}){
                layout(controls,size[0],size[1]);
                assertTrue(save.getGlobalVisibleRect(visible));
                assertEquals(save.getHeight(),visible.height());
            }
            save.performClick();
            assertEquals(List.of(first),actions.savedFiles);
            closePanel(controls);openPanel(controls);
            assertEquals(View.VISIBLE,panelText(controls,"保存").getVisibility());
        });
    }

    @Test public void receivedFilesOpenSeparatelyAndKeepTheirSaveResult(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            SessionFiles files=new SessionFiles(uri->{},feedback->{});
            File first=new File("/received/first/same.txt"),second=new File("/received/second/same.txt");
            files.transfer(first.getName(),1,false,first);
            files.transfer(second.getName(),1,false,second);
            controls.fileStatus(files.sendStatus(),files.receiveStatus(),files.received());
            openPanel(controls);
            panelText(controls,L10n.tr("收到的文件")+" (2)").performClick();
            LinearLayout list=(LinearLayout)field(controls,"fileList");
            text(list.getChildAt(0),"保存").performClick();
            text(list.getChildAt(2),"保存").performClick();
            assertEquals(List.of(first,second),actions.savedFiles);
            assertTrue(files.beginSave(first));
            assertTrue(files.beginSave(second));
            files.finishSave(first,false);
            files.finishSave(second,true);
            controls.fileStatus("incoming progress",files.receiveStatus(),files.received());
            assertSame(list,field(controls,"fileList"));
            assertNotNull(text(list.getChildAt(0),"文件保存失败，请重试"));
            assertNotNull(text(list.getChildAt(2),"文件已保存"));
            assertNull(text(list.getChildAt(2),"保存"));
            text(list.getChildAt(0),"重试").performClick();
            assertEquals(List.of(first,second,first),actions.savedFiles);
            assertTrue(controls.back());
            assertNotNull(panelText(controls,L10n.tr("收到的文件")+" (2)"));
        });
    }

    @Test public void pointerModeDefaultsToArrowOnlyAndKeepsItsOwnButtonSetting(){
        onMain(()->{
            Actions actions=new Actions();
            SessionControls controls=controls(actions);
            Context context=controls.getContext();
            MobileUi ui=new MobileUi(context);
            FrameLayout parent=new FrameLayout(context);
            RemoteVideoView remote=new RemoteVideoView(context,(RemoteVideoView.Session)null);
            VirtualMouseBar mouseBar=new VirtualMouseBar(ui,remote.mouseInput);
            SessionVideoArea area=new SessionVideoArea(remote,ui);
            parent.addView(area,new FrameLayout.LayoutParams(-1,-1));
            parent.addView(controls,new FrameLayout.LayoutParams(-1,-1));
            controls.attachGamePad(null,remote);
            controls.attachMouseBar(area,mouseBar);
            layout(parent,400,800);
            assertEquals(View.GONE,mouseBar.getVisibility());

            openPanel(controls);
            row(controls,"显示鼠标按键").performClick();
            assertEquals(View.GONE,mouseBar.getVisibility());
            closePanel(controls);
            assertEquals(View.VISIBLE,mouseBar.getVisibility());
            assertEquals(0,actions.mouseChanges);

            controls.setRelative(false);
            openPanel(controls);
            row(controls,"虚拟鼠标").performClick();
            closePanel(controls);
            assertEquals(View.GONE,mouseBar.getVisibility());
            controls.setRelative(true);
            assertEquals(View.VISIBLE,mouseBar.getVisibility());

            openPanel(controls);
            row(controls,"显示鼠标按键").performClick();
            closePanel(controls);
            layout(parent,800,400);
            assertEquals(View.GONE,mouseBar.getVisibility());
        });
    }

    @Test public void panelHomeKeepsCompactStatusAndGroupedInput(){
        onMain(()->{
            SessionControls controls=controls(new Actions());
            openPanel(controls);layout(controls,800,400);
            assertNotNull(panelText(controls,"隐私屏状态待确认"));
            ViewGroup menu=(ViewGroup)field(controls,"menu");
            assertNull("首页不再占用独立的大标题行",text(menu,"操作"));
            View collapse=panelText(controls,"收起");
            MobileUi ui=new MobileUi(controls.getContext());
            assertTrue(collapse.isClickable());
            assertTrue(collapse.getWidth()>=ui.dp(48));assertTrue(collapse.getHeight()>=ui.dp(48));
            View tile=quick(controls,"退出远控");
            assertNotNull("快捷项图文使用同一按钮背景",tile.getBackground());
            assertTrue(tile.getWidth()>=ui.dp(48));assertTrue(tile.getHeight()>=ui.dp(48));
            View touch=row(controls,"平板触控模式"),mouse=row(controls,"显示鼠标按键");
            assertSame(touch.getParent(),mouse.getParent());
            assertSame(touch.getParent(),panelText(controls,"屏幕触控").getParent().getParent());
            assertNull("组内行不再各套一张卡片",touch.getBackground());
            assertNotNull(((View)touch.getParent()).getBackground());
        });
    }

    @Test public void panelStatusUpdatesInPlaceAndOpensNetworkDetails(){
        onMain(()->{
            SessionControls controls=controls(new Actions());
            openPanel(controls);
            controls.statistics(new RemoteNetworkStatistics.Snapshot(null,60,1920,1080,12,20,"",""));
            String shown=((TextView)field(controls,"connectionStats")).getText().toString();
            assertTrue(shown.contains("1920 × 1080"));assertTrue(shown.contains("60 FPS"));assertTrue(shown.contains("12 ms"));
            RemotePrivacyScreen privacy=new RemotePrivacyScreen();
            privacy.state=3;privacy.overlay=true;privacy.received=true;privacy.supported=true;
            privacy.receivedAt=android.os.SystemClock.elapsedRealtime();
            controls.privacyScreen(privacy);panelText(controls,"隐私屏已开启");
            privacy.state=1;privacy.overlay=false;controls.privacyScreen(privacy);panelText(controls,"隐私屏已关闭");
            row(controls,"网络状态").performClick();panelText(controls,"连接延时（RTT）");
            assertTrue(controls.back());panelText(controls,"退出远控");
        });
    }
}
