package cn.crossdesk.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.CancellationSignal;
import android.util.SparseIntArray;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 系统输入法与电脑键盘共用输入状态，横竖屏分别组织键位。 */
@android.annotation.SuppressLint("ViewConstructor")
final class RemoteKeyboard extends LinearLayout {
    private final MobileUi ui;
    private final SessionControls.Actions actions;
    final RemoteKeyboardInput editor;
    private final Runnable changed;
    private static final int LANDSCAPE_HEADER_DP=40;
    private static final int KEY_SURFACE=0xFF28282F, KEYBED=0xFF111114, KEY_INK=0xFFE5E5E6, KEY_ACCENT=0xFF3A7BFC;
    private static final String[][] LANDSCAPE_ROWS={
            {"1","2","3","4","5","6","7","8","9","0"},
            {"q","w","e","r","t","y","u","i","o","p"},
            {"a","s","d","f","g","h","j","k","l","⌫"},
            {"z","x","c","v","b","n","m","空格","Enter"}
    };
    // 双标键保存未按 Shift 时的键位，和主键面共用同一组修饰键。
    private static final String[][] LANDSCAPE_FUNCTION_ROWS={
            {"-","=","[","]","\\",";","'",",",".","/"},
            {"F1","F2","F3","F4","PrtScr","ScrLK","Pause","Esc","Tab","`"},
            {"F5","F6","F7","F8","Ins","Home","PgUp","Caps","↑",""},
            {"F9","F10","F11","F12","Del","End","PgDn","←","↓","→"}
    };
    private final FrameLayout header;
    private final LinearLayout keys,portraitToolbar,portraitPages,landscapeToolbar;
    private final TextView switchButton,lettersButton,functionsButton;
    private final TextView[] tabs=new TextView[3];
    private boolean landscape, combinationMode, landscapeFunctions;
    private int sessionHeight;
    private final LinearLayout quickKeys;
    private final HorizontalScrollView quickScroll;
    private final TextView panelTitle;
    private final RemoteShortcutPanel shortcutPanel;
    private String hostPlatform="unknown";
    private boolean shortcuts;
    private final Set<Integer> modifiers=new LinkedHashSet<>();
    private final SparseIntArray heights=new SparseIntArray();
    private boolean opened,computer,functions,imeVisible,switching,targetComputer;
    private int imeHeight,navigationBottom,layoutWidth,layoutHeight,revision,lastInsetsHeight=-1,lastInsetsKey;
    private CancellationSignal transition;
    private final Map<String,TextView> keyViews=new HashMap<>();
    private static final int REPEAT_DELAY_MS=400, REPEAT_INTERVAL_MS=60;
    private TextView repeatView;
    private int repeatPointer;
    private int repeatCode;
    private boolean repeatSent;
    private float repeatDownX,repeatDownY;
    private int[] repeatModifiers=new int[0];
    private final Runnable repeatAction=this::repeatKey;

    RemoteKeyboard(Context context,MobileUi ui,SessionControls.Actions actions,Runnable changed) {
        super(context);this.ui=ui;this.actions=actions;this.changed=changed;setOrientation(VERTICAL);
        setVisibility(GONE);setClickable(true);
        editor=new RemoteKeyboardInput(context,new RemoteKeyboardInput.Sender(){
            public boolean edit(int count,String text){return actions.textEdit(count,text);}
            public void key(int code){actions.key(code);}
        });
        shortcutPanel=new RemoteShortcutPanel(context,ui,this::sendShortcut,()->{render();changed.run();});
        header=new FrameLayout(context);addView(header,new LayoutParams(-1,ui.dp(44)));
        header.addView(editor,new FrameLayout.LayoutParams(1,1,Gravity.BOTTOM));
        portraitToolbar=ui.row();portraitToolbar.setGravity(Gravity.CENTER_VERTICAL);portraitToolbar.setPadding(ui.dp(6),0,ui.dp(6),0);
        header.addView(portraitToolbar,new FrameLayout.LayoutParams(-1,-1));
        switchButton=button(L10n.tr("电脑键盘"),()->switchKeyboard(false));
        portraitToolbar.addView(switchButton,new LayoutParams(-2,-1));
        portraitPages=ui.row();portraitPages.setGravity(Gravity.CENTER);portraitToolbar.addView(portraitPages,new LayoutParams(0,-1,1));
        quickScroll=new HorizontalScrollView(context);quickScroll.setHorizontalScrollBarEnabled(false);
        quickKeys=ui.row();quickScroll.addView(quickKeys);
        panelTitle=ui.text(L10n.tr("快捷键"),13,false);panelTitle.setGravity(Gravity.CENTER);portraitPages.addView(panelTitle,new LayoutParams(-1,-1));
        lettersButton=button(L10n.tr("字母数字"),()->page(false));functionsButton=button(L10n.tr("符号功能"),()->page(true));
        portraitPages.addView(lettersButton,new LayoutParams(-2,ui.dp(32)));portraitPages.addView(functionsButton,new LayoutParams(-2,ui.dp(32)));
        TextView more=button("⋯",this::showShortcuts);more.setContentDescription(L10n.tr("更多快捷键"));portraitToolbar.addView(more,new LayoutParams(ui.dp(44),ui.dp(44)));
        portraitToolbar.addView(closeButton("keyboard_hide",foreground()),ui.size(44,44));

        landscapeToolbar=ui.row();landscapeToolbar.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(landscapeToolbar,new FrameLayout.LayoutParams(-1,-1));
        landscapeToolbar.addView(new Space(context),new LayoutParams(0,1,14));
        String[] labels={"输入法","快捷键","电脑键盘"};
        for(int i=0;i<tabs.length;i++){
            int index=i;
            tabs[i]=button(L10n.tr(labels[i]),()->selectTab(index));
            tabs[i].setMaxLines(2);
            tabs[i].setTextSize(16);
            landscapeToolbar.addView(tabs[i],new LayoutParams(0,-1,24));
        }
        landscapeToolbar.addView(closeButton("close",KEY_INK),new LayoutParams(0,-1,14));
        portraitPages.addView(quickScroll,0,new LayoutParams(-1,-1));
        keys=ui.column();keys.setPadding(ui.dp(3),ui.dp(4),ui.dp(3),ui.dp(4));addView(keys,new LayoutParams(-1,0,1));
        render();
    }
    private View closeButton(String icon,int color){
        FrameLayout hide=new FrameLayout(getContext());
        hide.setContentDescription(L10n.tr("收起键盘"));hide.setClickable(true);hide.setFocusable(true);
        View symbol=ui.icon(icon,color);
        if(icon.equals("close"))symbol.setBackground(ui.background(0xFF47474F,12));
        hide.addView(symbol,new FrameLayout.LayoutParams(ui.dp(24),ui.dp(24),Gravity.CENTER));
        hide.setOnClickListener(v->{feedback(v);close();});
        return hide;
    }
    private boolean dark(){return (getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;}
    private int foreground(){return dark()?Color.WHITE:0xFF202124;}
    private TextView button(String label,Runnable action){
        TextView view=ui.action(label,foreground(),action);view.setTypeface(android.graphics.Typeface.DEFAULT);
        view.setTextSize(13);view.setMinHeight(0);view.setPadding(ui.dp(8),0,ui.dp(8),0);
        view.setOnClickListener(v->{feedback(v);action.run();});return view;
    }
    private void feedback(View view){view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);}
    boolean isOpen(){return opened;}
    boolean isComputer(){return computer;}
    void setPlatform(String value){hostPlatform=RemoteShortcuts.platform(value);shortcutPanel.platform(hostPlatform);if(opened)render();}
    int bottomInset(){return opened&&!computer?imeHeight:0;}
    private int sizeKey(){Configuration c=getResources().getConfiguration();return c.screenWidthDp*10000+c.screenHeightDp;}
    void setSessionSize(boolean landscape,int height){
        sessionHeight=height;
        if(this.landscape==landscape)return;
        this.landscape=landscape;
        stopRepeat();
        modifiers.clear();
        combinationMode=false;
        render();
    }
    private int headerHeight(){return ui.dp(landscape?LANDSCAPE_HEADER_DP:44);}
    private int keyAreaHeight(){
        int header=headerHeight();
        if(landscape){
            // 键盘使用与 UU 实拍相同的屏高比例，平板上限制高度以保留远端画面。
            return Math.max(0,Math.min(Math.round(sessionHeight*.8f),ui.dp(360))-header);
        }
        // 没有该尺寸的缓存时先用默认高度，等用户切到系统键盘后再记录实际高度。
        int height=heights.get(sizeKey(),ui.dp(280));
        int available=sessionHeight-header;
        return available>0?Math.min(height,available):height;
    }
    int preferredHeight(){return headerHeight()+(computer?keyAreaHeight():0);}
    void toggleInput(){
        if(close())return;
        opened=true;computer=shortcuts=combinationMode=landscapeFunctions=false;
        modifiers.clear();setVisibility(VISIBLE);render();changed.run();
        editor.start();
        post(()->{if(opened&&!computer&&!switching)normalIme(true);});
    }
    void toggleComputer(){
        // 明确指定电脑键盘时，不触发手机输入法。
        if(close())return;
        opened=computer=true;shortcuts=false;combinationMode=false;landscapeFunctions=false;modifiers.clear();
        setVisibility(VISIBLE);render();changed.run();
    }
    boolean close(){
        stopRepeat();shortcutPanel.close();if(!opened)return false;opened=false;switching=false;cancelTransition();modifiers.clear();editor.stop();
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(),0);
        setVisibility(GONE);changed.run();return true;
    }
    void resetContext(){editor.finishInputContext();}
    private void page(boolean next){functions=next;render();}
    private void selectTab(int index){
        if(!opened||switching)return;
        if(index==0){
            if(computer)switchKeyboard(false);
        }else if(!computer){
            switchKeyboard(index==1);
        }else if(shortcuts!=(index==1)){
            shortcuts=index==1;
            combinationMode=false;
            modifiers.clear();
            render();
        }
    }
    private void switchKeyboard(boolean showShortcuts){
        if(!opened||switching)return;
        if(!computer&&!prepareShortcut())return;
        stopRepeat();shortcuts=showShortcuts;
        combinationMode=false;
        targetComputer=!computer;switching=true;modifiers.clear();
        if(targetComputer){
            editor.pause();computer=true;render();changed.run();
        }else editor.start();
        // 没有弹出的输入法时不会收到隐藏动画的回调。
        if(targetComputer&&!imeVisible){finishSwitch();normalIme(false);return;}
        // Lay out computer keys behind the still-visible IME before onReady,
        // which runs after layout. Keep them until the native IME is ready too.
        if(targetComputer&&Build.VERSION.SDK_INT>=30&&isHardwareAccelerated()){
            int token=revision;
            // Insets surfaces can update ahead of the app's render thread.
            // Submit the replacement frame before releasing the IME surface.
            getViewTreeObserver().registerFrameCommitCallback(()->post(()->{
                if(opened&&switching&&targetComputer&&token==revision)changeIme(false);
            }));
            invalidate();
        }else changeIme(!targetComputer);
    }
    private boolean prepareShortcut(){
        if(computer)return true;
        if(editor.hasPendingComposition()){Toast.makeText(getContext(),L10n.tr("请先选词或取消组词"),Toast.LENGTH_SHORT).show();return false;}
        return editor.prepareShortcut();
    }
    private void showShortcuts(){
        if(!opened||switching)return;
        if(!computer){
            switchKeyboard(true);
        }else if(shortcuts){
            switchKeyboard(false);
        }else{
            shortcuts=true;
            modifiers.clear();
            render();
        }
    }
    private void sendShortcut(RemoteShortcuts.Item item){
        if(!opened||switching||!item.platform.equals(hostPlatform)||!prepareShortcut())return;
        stopRepeat();clearKeyModifiers();
        if(item.service)actions.secureAttention();else actions.chord(item.key,item.modifiers);
    }
    private void finishSwitch(){
        if(!switching)return;switching=false;
        if(computer!=targetComputer){computer=targetComputer;render();}
        changed.run();
    }
    void updateInsets(int height,boolean visible,int navigation){
        int key=sizeKey();
        if(lastInsetsHeight==height&&lastInsetsKey==key&&imeVisible==visible&&navigationBottom==navigation)return;
        lastInsetsHeight=height;lastInsetsKey=key;
        navigationBottom=navigation;imeHeight=Build.VERSION.SDK_INT>=30?Math.max(0,height):0;
        boolean wasVisible=imeVisible;imeVisible=visible;
        if(visible&&height>ui.dp(80))heights.put(sizeKey(),height);
        if(switching&&visible!=targetComputer&&(!visible||height>ui.dp(80)))finishSwitch();
        if(opened&&!computer&&!switching&&wasVisible&&!visible&&transition==null){close();return;}
        if(opened){renderKeysIfNeeded(getMeasuredWidth());changed.run();}
    }
    private void cancelTransition(){revision++;if(transition!=null){CancellationSignal old=transition;transition=null;old.cancel();}}
    private void changeIme(boolean show){
        cancelTransition();if(!opened)return;
        if(Build.VERSION.SDK_INT>=30&&getWindowInsetsController()!=null){
            // Request control directly: showSoftInput first starts a competing
            // system animation before we can replace the computer keyboard.
            if(show)editor.start();
            int token=revision;transition=new CancellationSignal();
            getWindowInsetsController().controlWindowInsetsAnimation(WindowInsets.Type.ime(),0,null,transition,new WindowInsetsAnimationControlListener(){
                public void onReady(WindowInsetsAnimationController controller,int types){
                    if(token!=revision||!opened){controller.finish(false);return;}
                    int height=controller.getShownStateInsets().bottom-navigationBottom;
                    if(height>ui.dp(80)){
                        heights.put(sizeKey(),height);
                        imeHeight=show?height:0;finishSwitch();
                    }
                    controller.finish(show);
                    renderKeysIfNeeded(getMeasuredWidth());changed.run();
                }
                public void onFinished(WindowInsetsAnimationController controller){if(token==revision)transition=null;}
                public void onCancelled(WindowInsetsAnimationController controller){
                    if(token!=revision)return;transition=null;
                    if(opened)normalIme(show);
                }
            });
        }else normalIme(show);
    }
    private void normalIme(boolean show){
        InputMethodManager manager=getContext().getSystemService(InputMethodManager.class);
        if(show){if(computer)editor.requestFocus();else editor.start();manager.showSoftInput(editor,InputMethodManager.SHOW_IMPLICIT);}
        else manager.hideSoftInputFromWindow(editor.getWindowToken(),0);
    }
    private void render(){
        setBackgroundColor(shortcuts?0xFF111114:landscape?KEYBED:dark()?0xFF202124:0xFFE8EAED);
        landscapeToolbar.setBackgroundColor(KEY_SURFACE);
        header.getLayoutParams().height=headerHeight();
        landscapeToolbar.setVisibility(landscape?VISIBLE:GONE);
        portraitToolbar.setVisibility(landscape?GONE:VISIBLE);
        int selectedTab=!computer?0:shortcuts?1:2;
        for(int i=0;i<tabs.length;i++){
            boolean selected=i==selectedTab;
            TextView tab=tabs[i];
            tab.setSelected(selected);
            tab.setTextColor(selected?KEY_ACCENT:KEY_INK);
            LayerDrawable background=new LayerDrawable(new android.graphics.drawable.Drawable[]{
                    new ColorDrawable(KEY_SURFACE),new ColorDrawable(selected?KEY_ACCENT:Color.TRANSPARENT)});
            background.setLayerGravity(1,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
            background.setLayerWidth(1,ui.dp(i==2?64:48));
            background.setLayerHeight(1,ui.dp(2));
            tab.setBackground(background);
        }
        switchButton.setText(computer?L10n.tr("系统键盘"):L10n.tr("电脑键盘"));switchButton.setTextColor(foreground());
        lettersButton.setVisibility(computer&&!shortcuts?VISIBLE:GONE);functionsButton.setVisibility(computer&&!shortcuts?VISIBLE:GONE);
        // 常用键沿用同一份置顶顺序；横屏与页签共用一行，小屏允许独立横滑。
        LinearLayout parent=landscape?landscapeToolbar:portraitPages;
        if(quickScroll.getParent()!=parent){
            ((ViewGroup)quickScroll.getParent()).removeView(quickScroll);
            parent.addView(quickScroll,landscape?1:0,landscape?new LayoutParams(0,-1,60):new LayoutParams(-1,-1));
        }
        landscapeToolbar.getChildAt(0).setVisibility(computer?VISIBLE:GONE);
        quickScroll.setVisibility(computer?GONE:VISIBLE);
        panelTitle.setVisibility(computer&&shortcuts?VISIBLE:GONE);panelTitle.setTextColor(foreground());
        quickKeys.removeAllViews();
        for(RemoteShortcuts.Item item:shortcutPanel.store.pinned(hostPlatform)){
            TextView key=button(item.title(),()->sendShortcut(item));
            key.setContentDescription(item.title()+", "+item.chord());
            if(landscape)key.setTextColor(KEY_INK);
            key.setMinWidth(ui.dp(48));
            quickKeys.addView(key,new LayoutParams(-2,headerHeight()));
        }
        for(TextView view:new TextView[]{lettersButton,functionsButton}){
            boolean selected=(view==functionsButton)==functions;view.setSelected(selected);
            view.setTextColor(selected?(dark()?0xFFA8C7FA:0xFF185ABC):foreground());
            view.setBackground(ui.background(selected?(dark()?0xFF394457:0xFFD2E3FC):Color.TRANSPARENT,6));
        }
        boolean fullWidthKeys=landscape&&!shortcuts;
        keys.setPadding(ui.dp(shortcuts?4:fullWidthKeys?5:3),ui.dp(shortcuts?4:fullWidthKeys?5:4),ui.dp(shortcuts?4:fullWidthKeys?5:3),ui.dp(fullWidthKeys?0:4));
        keys.setVisibility(computer?VISIBLE:GONE);layoutWidth=layoutHeight=0;renderKeysIfNeeded(getMeasuredWidth());
    }
    private void renderKeysIfNeeded(int width){
        if(!computer)return;int height=keyAreaHeight();
        if(layoutWidth==width&&layoutHeight==height)return;
        stopRepeat();
        int scrollY=landscape&&!shortcuts&&keys.getChildCount()==1&&keys.getChildAt(0) instanceof ScrollView old
                ?old.getScrollY():0;
        layoutWidth=width;layoutHeight=height;keyViews.clear();keys.removeAllViews();
        if(shortcuts){keys.addView(shortcutPanel.create(landscape),new LayoutParams(-1,-1));return;}
        if(landscape){
            // 极矮的分屏可滚动到底行，不压缩常用键的触控高度。
            int bottomGap=Math.min(ui.dp(33),height/8);
            int available=height-keys.getPaddingTop()-bottomGap;
            int rowHeight=Math.max(ui.dp(44),available/(LANDSCAPE_ROWS.length+1));
            LandscapeKeyScroll scroll=new LandscapeKeyScroll(rowHeight,bottomGap);
            LinearLayout rows=ui.column();
            scroll.addView(rows,new FrameLayout.LayoutParams(-1,-2));
            keys.addView(scroll,new LayoutParams(-1,-1));
            LinearLayout modifierRow=landscapeRow(new String[]{"Ctrl","⇧","Alt","Win"});
            CheckBox combination=new CheckBox(getContext());
            combination.setText(L10n.tr("组合键模式"));
            combination.setTextSize(14);
            combination.setTextColor(KEY_INK);
            combination.setButtonTintList(new ColorStateList(new int[][]{
                    {android.R.attr.state_checked},{}},new int[]{KEY_ACCENT,KEY_INK}));
            combination.setChecked(combinationMode);
            combination.setOnCheckedChangeListener((view,checked)->{
                combinationMode=checked;
                if(!checked){stopRepeat();clearKeyModifiers();}
            });
            modifierRow.addView(combination,0,new LayoutParams(0,-1,.86f));
            rows.addView(modifierRow,new LayoutParams(-1,rowHeight));
            rows.addView(scroll.keyFace,new LayoutParams(-1,rowHeight*LANDSCAPE_ROWS.length));
            rows.addView(scroll.indicators,new LayoutParams(-1,bottomGap));
            scroll.showPage(landscapeFunctions);
            if(scrollY>0)scroll.post(()->scroll.scrollTo(0,scrollY));
            return;
        }
        String[][] upper;
        if(!functions)upper=new String[][]{{"1","2","3","4","5","6","7","8","9","0"},{"q","w","e","r","t","y","u","i","o","p"},{"a","s","d","f","g","h","j","k","l"}};
        else upper=new String[][]{{"`","-","=","[","]","\\",";","'",",",".","/"},{"F1","F2","F3","F4","F5","F6"},{"F7","F8","F9","F10","F11","F12"},{"Esc","Tab","Caps","Ins","Del","Home","End"}};
        LinearLayout upperKeys=ui.column();keys.addView(upperKeys,new LayoutParams(-1,0,1));
        for(String[] row:upper)upperKeys.addView(keyRow(row),new LayoutParams(-1,0,1));
        // The same bottom two rows keep their geometry on both pages.
        int rowHeight=Math.max(1,(height-ui.dp(8))/5);
        keys.addView(keyRow(functions?new String[]{"⇧","←","↓","↑","→","PgUp","PgDn","⌫"}:new String[]{"⇧","z","x","c","v","b","n","m","⌫"}),new LayoutParams(-1,rowHeight));
        keys.addView(keyRow(hostPlatform.equals("windows")
                ? new String[]{"Ctrl","Start","Win","Alt","空格","Enter"}
                : new String[]{"Ctrl","Win","Alt","空格","Enter"}),new LayoutParams(-1,rowHeight));
    }
    private final class LandscapeKeyScroll extends ScrollView {
        final LinearLayout keyFace=ui.column(), indicators=ui.row();
        private final int rowHeight;
        private final int touchSlop=ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private float downX,downY;
        private boolean startedOnKeys,dragging;

        LandscapeKeyScroll(int rowHeight,int bottomGap){
            super(RemoteKeyboard.this.getContext());
            this.rowHeight=rowHeight;
            setFillViewport(true);
            setVerticalScrollBarEnabled(false);
            // 键缝也可作为滑动起点，纵向手势仍交给外层滚动容器。
            keyFace.setOnTouchListener((view,event)->true);
            keyFace.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            keyFace.setAccessibilityDelegate(new View.AccessibilityDelegate(){
                @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){
                    super.onInitializeAccessibilityNodeInfo(host,info);
                    info.setScrollable(true);
                    info.addAction(pageAction());
                }
                @Override public boolean performAccessibilityAction(View host,int action,android.os.Bundle args){
                    if(action!=pageAction())return super.performAccessibilityAction(host,action,args);
                    showPage(!landscapeFunctions);
                    keyFace.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED);
                    return true;
                }
            });
            indicators.setGravity(Gravity.CENTER);
            indicators.setTranslationY(-Math.min(ui.dp(4),bottomGap/4f));
            for(int i=0;i<2;i++){
                LinearLayout.LayoutParams dot=new LinearLayout.LayoutParams(ui.dp(20),Math.min(ui.dp(4),bottomGap));
                dot.setMargins(ui.dp(5),0,ui.dp(5),0);
                indicators.addView(new View(getContext()),dot);
            }
        }
        private int pageAction(){
            return landscapeFunctions
                    ?android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    :android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
        }
        void showPage(boolean functions){
            stopRepeat();
            landscapeFunctions=functions;
            // 横滑只换主键面，保留修饰键视图和选中状态。
            keyViews.keySet().removeIf(value->modifier(value)==0);
            keyFace.removeAllViews();
            String[][] face=functions?LANDSCAPE_FUNCTION_ROWS:LANDSCAPE_ROWS;
            for(String[] row:face)keyFace.addView(landscapeRow(row),new LinearLayout.LayoutParams(-1,rowHeight));
            for(int i=0;i<2;i++)indicators.getChildAt(i).setBackground(ui.background(i==(functions?1:0)?KEY_INK:0xFF7A7A7B,2));
        }
        @Override public boolean onInterceptTouchEvent(MotionEvent event){
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_DOWN -> {
                    downX=event.getX();downY=event.getY();dragging=false;
                    float y=downY+getScrollY();
                    startedOnKeys=y>=keyFace.getTop()&&y<keyFace.getBottom();
                }
                case MotionEvent.ACTION_POINTER_DOWN -> startedOnKeys=false;
                case MotionEvent.ACTION_MOVE -> {
                    float dx=Math.abs(event.getX()-downX),dy=Math.abs(event.getY()-downY);
                    if(startedOnKeys&&dx>touchSlop&&dx>dy){
                        // 越过横向阈值即取消子键点击，松手才决定是否跨页。
                        dragging=true;
                        stopRepeat();
                        return true;
                    }
                }
            }
            boolean intercepted=super.onInterceptTouchEvent(event);
            if(intercepted){startedOnKeys=false;stopRepeat();}
            return intercepted;
        }
        @Override public boolean onTouchEvent(MotionEvent event){
            if(!dragging)return super.onTouchEvent(event);
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_POINTER_DOWN -> startedOnKeys=false;
                case MotionEvent.ACTION_CANCEL -> dragging=false;
                case MotionEvent.ACTION_UP -> {
                    dragging=false;
                    float dx=event.getX()-downX;
                    int distance=Math.max(touchSlop*2,Math.min(ui.dp(44),getWidth()/6));
                    if(startedOnKeys&&Math.abs(dx)>=distance&&(dx<0)!=landscapeFunctions)showPage(dx<0);
                }
            }
            return true;
        }
    }
    private LinearLayout landscapeRow(String[] values){
        LinearLayout row=ui.row();
        for(String value:values){
            if(value.isEmpty()){
                LayoutParams gap=new LayoutParams(0,-1,1);
                gap.setMargins(ui.dp(3),0,ui.dp(3),0);
                row.addView(new Space(getContext()),gap);
                continue;
            }
            int modifier=modifier(value);
            TextView key=button("",()->key(value));
            keyViews.put(value,key);updateKeyFace(value,key);
            key.setSingleLine();
            key.setTextSize(modifier!=0||value.length()>1?15:17);
            key.setTextColor(KEY_INK);
            key.setPadding(0,0,0,0);
            if(value.equals("⌫"))key.setContentDescription(L10n.tr("退格"));
            // macOS 的远端键表没有这两个 Windows 专用键，避免点了却无响应。
            if(hostPlatform.equals("macos")&&(value.equals("ScrLK")||value.equals("Pause"))){
                key.setEnabled(false);
                key.setAlpha(.5f);
            }
            StateListDrawable background=new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_pressed},ui.background(0xFF494951,6));
            if(modifier!=0)background.addState(new int[]{android.R.attr.state_selected},ui.background(KEY_ACCENT,6));
            background.addState(new int[]{},ui.background(KEY_SURFACE,6));
            key.setBackground(background);
            if(value.equals("⌫")||value.equals("Del"))repeatable(key,keyCode(value));
            float weight=value.equals("空格")||value.equals("Enter")?1.5f:1;
            LayoutParams params=new LayoutParams(0,-1,weight);
            params.setMargins(ui.dp(3),ui.dp(3),ui.dp(3),ui.dp(3));
            row.addView(key,params);
        }
        return row;
    }
    private LinearLayout keyRow(String[] values){
        LinearLayout line=ui.row();line.setGravity(Gravity.CENTER);
        for(String value:values){
            TextView key=button("",()->key(value));
            keyViews.put(value,key);
            key.setPadding(0,0,0,0);
            updateKeyFace(value,key);
            key.setTextSize(value.length()>1?12:18);key.setSingleLine(true);
            int color=value.length()>1||value.equals("⇧")||value.equals("⌫")?(dark()?0xFF30343B:0xFFD0D5DC):(dark()?0xFF3C4043:Color.WHITE);
            StateListDrawable background=new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_pressed},ui.background(dark()?0xFF525C6A:0xFFBDC9D8,7));
            if(modifier(value)!=0)background.addState(new int[]{android.R.attr.state_selected},ui.background((dark()?0xFF596D8C:0xFFA8C7FA),7));
            background.addState(new int[]{},ui.background(color,7));key.setBackground(background);
            if(value.equals("⇧"))key.setContentDescription("Shift");else if(value.equals("⌫"))key.setContentDescription(L10n.tr("退格"));
            if(value.equals("⌫")||value.equals("Del"))repeatable(key,keyCode(value));
            // Both penultimate rows allocate exactly 1/8 to Shift and Backspace.
            boolean penultimate=values[0].equals("⇧");float weight=value.equals("空格")?4:1;
            if(penultimate)weight=value.equals("⇧")||value.equals("⌫")?1:(6f/(values.length-2));
            boolean edge=penultimate&&(value.equals("⇧")||value.equals("⌫"));
            int edgeWidth=Math.max(1,(layoutWidth-ui.dp(6))/8-ui.dp(5));
            LayoutParams p=new LayoutParams(edge?edgeWidth:0,-1,edge?0:weight);p.setMargins(ui.dp(2.5f),ui.dp(3),ui.dp(2.5f),ui.dp(3));line.addView(key,p);
        }
        return line;
    }
    private void updateKeyFace(String value,TextView key){
        boolean shift=modifiers.contains(16);
        int modifier=modifier(value);
        String label=shift&&value.length()==1?shifted(value):value;
        if(modifier!=0&&landscape)label=RemoteShortcuts.modifierName(modifier,hostPlatform);
        else if(value.equals("Start"))label="Win";
        else if(value.equals("Win"))label=hostPlatform.equals("windows")?"Win+":RemoteShortcuts.modifierName(91,hostPlatform);
        else if(value.equals("Alt"))label=RemoteShortcuts.modifierName(18,hostPlatform);
        else if(landscape&&value.equals("空格"))label="Space";
        else if(landscape&&value.equals("⌫"))label="⬅";
        else if(landscape&&value.length()==1&&!shift)label=value.toUpperCase(java.util.Locale.ROOT);
        if(landscape&&landscapeFunctions&&value.length()==1&&KeyMap.ascii(value.charAt(0))!=0&&modifier==0){
            // 原地刷新双标字符强调，不能重建仍在接收触摸的删键。
            android.text.SpannableString glyphs=new android.text.SpannableString(shifted(value)+"  "+value);
            int secondary=shift?3:0;
            glyphs.setSpan(new android.text.style.RelativeSizeSpan(.76f),secondary,secondary+1,0);
            key.setText(glyphs);key.setContentDescription(label);
        }else key.setText(landscape?label:L10n.tr(label));
        key.setSelected(modifier!=0&&modifiers.contains(modifier));
    }
    private void clearKeyModifiers(){
        if(modifiers.isEmpty())return;
        modifiers.clear();keyViews.forEach(this::updateKeyFace);
    }
    private void consumeKeyModifiers(){
        // 组合键模式保留面板选择；一次性模式只刷新键面，不中断触摸流。
        if(!landscape||!combinationMode)clearKeyModifiers();
    }
    private static int modifier(String value){return switch(value){case "⇧"->16;case "Ctrl"->17;case "Alt"->18;case "Win"->91;default->0;};}
    private static String shifted(String value){
        String plain="1234567890`-=[]\\;',./",shifted="!@#$%^&*()~_+{}|:\"<>?";int index=plain.indexOf(value);
        return index>=0?shifted.substring(index,index+1):value.toUpperCase(java.util.Locale.ROOT);
    }
    private void key(String value){
        stopRepeat();
        if(value.equals("Start")){clearKeyModifiers();actions.key(91);return;}
        int modifier=modifier(value);
        if(modifier!=0){
            if(!modifiers.add(modifier))modifiers.remove(modifier);
            keyViews.forEach(this::updateKeyFace);return;
        }
        int code=keyCode(value);
        boolean shift=modifiers.contains(16);
        // 非 Windows 被控端把普通按键当文本交给系统输入法，其余仍走按键事件。
        if (!hostPlatform.equals("windows") && value.length() == 1 && KeyMap.ascii(value.charAt(0)) != 0
                && (modifiers.isEmpty() || shift && modifiers.size() == 1)
                && actions.layoutTextEnabled()) {
            actions.text(shift ? shifted(value) : value);
        } else {
            actions.chord(code,modifiers.stream().mapToInt(Integer::intValue).toArray());
        }
        consumeKeyModifiers();
    }
    private static int keyCode(String value){
        return switch(value){
            case "空格"->32;case "Enter"->13;case "⌫"->8;case "Esc"->27;case "Tab"->9;case "Caps"->20;
            case "Ins"->45;case "Del"->46;case "Home"->36;case "End"->35;case "PgUp"->33;case "PgDn"->34;
            case "←"->37;case "↑"->38;case "→"->39;case "↓"->40;
            case "PrtScr"->KeyMap.windowsCode(KeyEvent.KEYCODE_SYSRQ);
            case "ScrLK"->KeyMap.windowsCode(KeyEvent.KEYCODE_SCROLL_LOCK);
            case "Pause"->KeyMap.windowsCode(KeyEvent.KEYCODE_BREAK);
            default->value.startsWith("F")?111+Integer.parseInt(value.substring(1)):KeyMap.ascii(value.charAt(0))&255;
        };
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility") // 点击监听仍处理无障碍和实体键盘激活。
    private void repeatable(TextView key,int code){
        key.setOnTouchListener((v,event)->{
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_DOWN -> {
                    stopRepeat();repeatView=key;repeatPointer=event.getPointerId(0);repeatCode=code;
                    repeatDownX=event.getX();repeatDownY=event.getY();repeatSent=false;
                    repeatModifiers=modifiers.stream().mapToInt(Integer::intValue).toArray();
                    key.setPressed(true);
                    // 横屏先判定轻点或长按，给横滑翻页与纵滚机会取消，避免起手误删。
                    if(!landscape)sendRepeat();
                    key.postDelayed(repeatAction,REPEAT_DELAY_MS);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if(repeatView!=key)return true;
                    int index=event.findPointerIndex(repeatPointer);
                    if(index<0){stopRepeat();return true;}
                    float x=event.getX(index),y=event.getY(index);
                    int slop=ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if(x<0||x>=key.getWidth()||y<0||y>=key.getHeight()
                            ||landscape&&(Math.abs(x-repeatDownX)>slop||Math.abs(y-repeatDownY)>slop))stopRepeat();
                }
                case MotionEvent.ACTION_POINTER_UP -> {
                    if(repeatView==key&&event.getPointerId(event.getActionIndex())==repeatPointer)stopRepeat();
                }
                case MotionEvent.ACTION_UP -> {
                    if(repeatView==key){
                        int index=event.findPointerIndex(repeatPointer);
                        if(!repeatSent&&index>=0&&event.getX(index)>=0&&event.getX(index)<key.getWidth()
                                &&event.getY(index)>=0&&event.getY(index)<key.getHeight())sendRepeat();
                        stopRepeat();
                    }
                }
                case MotionEvent.ACTION_CANCEL -> {if(repeatView==key)stopRepeat();}
            }
            return true;
        });
    }
    private void sendRepeat(){
        if(!repeatSent){feedback(repeatView);consumeKeyModifiers();repeatSent=true;}
        actions.chord(repeatCode,repeatModifiers);
    }
    private void repeatKey(){
        if(repeatView==null)return;
        sendRepeat();repeatView.postDelayed(repeatAction,REPEAT_INTERVAL_MS);
    }
    private void stopRepeat(){
        if(repeatView==null)return;
        repeatView.removeCallbacks(repeatAction);repeatView.setPressed(false);repeatView=null;
    }
    @Override public void onWindowFocusChanged(boolean hasWindowFocus){
        super.onWindowFocusChanged(hasWindowFocus);if(!hasWindowFocus)stopRepeat();
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        renderKeysIfNeeded(MeasureSpec.getSize(widthSpec));super.onMeasure(widthSpec,heightSpec);
    }
    @Override protected void onDetachedFromWindow(){close();super.onDetachedFromWindow();}
}
