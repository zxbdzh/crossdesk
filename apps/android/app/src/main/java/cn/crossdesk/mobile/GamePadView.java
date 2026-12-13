package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

import static cn.crossdesk.mobile.PadLayout.*;

@android.annotation.SuppressLint({"ViewConstructor","ClickableViewAccessibility"})
final class GamePadView extends FrameLayout {
    final PadLibrary library;
    final SessionControls host;
    final SessionControls.InputSession session;
    final RemoteVideoView video;
    final MobileUi ui;
    final PadDialogs dialogs;
    final PadInput input;
    final SharedPreferences settings;
    final List<PadKey> buttons=new ArrayList<>();
    private final View surface;
    private final TextView status;
    private final LinearLayout tools;
    private final TextView title;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private PadKey wheel;
    private float wheelX,wheelY,wheelDownX,wheelDownY;
    private int choice=-1;
    private boolean hidden,paused,looking;
    private float lastX,lastY,span;
    private int lookFinger=-1;
    private long tapTime;
    private Button selected;
    private PadKey drag;
    private float downX,downY,originX,originY;
    private int initialSize;
    private boolean moving,pinching,editTouch;
    PadLayout draft;
    int direction;

    GamePadView(SessionControls host,SessionControls.InputSession session,RemoteVideoView video,SharedPreferences device,boolean game){
        super(host.getContext());
        this.host=host;this.session=session;this.video=video;
        density=getResources().getDisplayMetrics().density;
        ui=new MobileUi(getContext());
        settings=getContext().getSharedPreferences("game_controls",Context.MODE_PRIVATE);
        library=new PadLibrary(settings,device,game);
        dialogs=new PadDialogs(this);
        input=new PadInput(this::send,this::allowStep,this::updateStatus);
        // 一个按键一个触摸目标。系统按落指位置拆分触点，空白处收到的仍是完整、独立的手势。
        setMotionEventSplittingEnabled(true);
        surface=new View(getContext());
        surface.setOnTouchListener((v,event)->background(event));
        addView(surface,new LayoutParams(-1,-1));
        status=chip("",this::statusAction);
        addView(status,new LayoutParams(-2,ui.dp(48),Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        tools=ui.row();tools.setBackgroundColor(0xf2212530);
        tools.addView(chip(L10n.tr("取消"),this::cancelEdit));
        HorizontalScrollView scroll=new HorizontalScrollView(getContext());
        LinearLayout options=ui.row();scroll.addView(options);
        tools.addView(scroll,new LinearLayout.LayoutParams(0,-1,1));
        title=chip("",()->dialogs.nameDraft());title.setMaxWidth(ui.dp(116));options.addView(title);
        options.addView(chip("＋ "+L10n.tr("按键"),()->dialogs.addKey()));
        options.addView(chip("＋ "+L10n.tr("组合键"),()->dialogs.addChord()));
        options.addView(chip("＋ "+L10n.tr("更多操作"),()->dialogs.addFunction()));
        options.addView(chip(L10n.tr("视角"),()->dialogs.camera()));
        options.addView(chip(L10n.tr("清空"),()->dialogs.clear()));
        TextView save=chip(L10n.tr("保存"),()->dialogs.saveDraft());
        save.setBackgroundColor(0xff356bd0);tools.addView(save);
        addView(tools,new LayoutParams(-1,ui.dp(48),Gravity.TOP));
        rebuild();
        if(library.damaged)message("方案无效");
    }
    private TextView chip(String text,Runnable action){
        TextView view=ui.action(text,0xffffffff,action);
        view.setTextSize(14);view.setSingleLine();view.setGravity(Gravity.CENTER);
        view.setMinHeight(ui.dp(48));view.setMinWidth(ui.dp(48));view.setPadding(ui.dp(12),0,ui.dp(12),0);
        view.setBackground(ui.background(0xe528303c,10));
        return view;
    }
    void message(String key){Toast.makeText(getContext(),L10n.tr(key),Toast.LENGTH_SHORT).show();}
    boolean editing(){return draft!=null;}
    boolean camera(){return !editing()&&!hidden&&!paused&&video.nextRightClick==null&&library.current().camera&&session.supportsRelativeMouse();}
    boolean hidden(){return hidden;}
    void pause(boolean value){
        if(paused==value)return;
        release();paused=value;
    }
    void beginEdit(PadLayout value){
        release();hidden=false;draft=value;selected=null;
        rebuild();host.mappingChanged();
        message("轻点选中，双指缩放，再点编辑");
    }
    void cancelEdit(){
        draft=null;selected=null;
        rebuild();host.mappingChanged();
    }
    void use(String id){
        release();hidden=false;draft=null;selected=null;
        library.select(id);rebuild();host.mappingChanged();
    }
    void add(Button b){
        if(draft.buttons.size()>=MAX_BUTTONS){message("方案已满");return;}
        draft.buttons.add(b);selected=b;rebuild();
    }
    void rebuild(){
        for(PadKey key:buttons)removeView(key);
        buttons.clear();
        if(!hidden)for(Button b:(editing()?draft:library.current()).buttons){
            PadKey key=new PadKey(b);
            buttons.add(key);addView(key,buttons.size(),new LayoutParams(1,1));
        }
        tools.setVisibility(editing()?VISIBLE:GONE);
        if(editing())title.setText(draft.name);
        updateStatus();requestLayout();invalidate();
    }
    private void updateStatus(){
        String text=hidden?L10n.tr("显示按键"):input.running!=null?L10n.tr("停止")+" · "+input.running.name:
            video.nextRightClick!=null?L10n.tr("临时右键")+" ×":"";
        status.setText(text);status.setVisibility(text.isEmpty()?GONE:VISIBLE);
    }
    private void statusAction(){
        if(hidden)toggleHidden();
        else if(input.running!=null)input.stop();
        else rightClick();
    }
    private void toggleHidden(){
        release();hidden=!hidden;rebuild();host.mappingChanged();
    }
    private void rightClick(){
        boolean arm=video.nextRightClick==null;
        release();
        if(arm)video.nextRightClick=this::rightClick;
        updateStatus();host.mappingChanged();
    }
    private void send(int code,boolean down){
        if(code>0)session.mappedKey(code,down);
        else if(code==UP||code==DOWN){if(down)video.mappedWheel(code==UP?1:-1);}
        else if(camera())session.gameInput(2-code,down?1:0,0,code);
        else video.mouseInput.mappedButton(-code,down);
    }
    void release(){
        input.release();lookFinger=-1;looking=false;span=0;
        wheel=null;choice=-1;drag=null;editTouch=false;
        for(PadKey key:buttons)key.reset();
        if(video.nextRightClick!=null){video.nextRightClick=null;post(host::mappingChanged);}
        video.releaseMouse();updateStatus();invalidate();
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);
        if(!focus)release();
    }
    @Override protected void onDetachedFromWindow(){release();dialogs.dismiss();super.onDetachedFromWindow();}
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        if(oldW!=0||oldH!=0)release();
    }
    private boolean background(MotionEvent e){
        if(!session.canMapInput()||paused)return true;
        if(editing())return true;
        if(!camera())return host.forwardPadTouch(e);
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            lastX=e.getX();lastY=e.getY();tapTime=e.getEventTime();
            lookFinger=e.getPointerId(0);looking=false;
        }else if(e.getPointerCount()>1){
            lookFinger=-1;
            float distance=distance(e);
            if(action==MotionEvent.ACTION_MOVE&&span>0&&settings.getBoolean("pinch",true)&&distance>0)
                video.zoomLocally(distance/span);
            span=action==MotionEvent.ACTION_POINTER_UP?0:distance;
        }else if(lookFinger==e.getPointerId(0)){
            float dx=e.getX()-lastX,dy=e.getY()-lastY;
            if(action==MotionEvent.ACTION_MOVE&&(looking||Math.hypot(dx,dy)>ui.dp(5))){
                float factor=settings.getInt("sensitivity",100)*.02f/density;
                session.gameInput(2,dx*factor,dy*factor,0);
                lastX=e.getX();lastY=e.getY();looking=true;
            }else if(action==MotionEvent.ACTION_UP&&!looking&&e.getEventTime()-tapTime<=400&&Math.hypot(dx,dy)<=ui.dp(5))
                video.sendGameTap(lastX,lastY);
        }
        return true;
    }
    private static float distance(MotionEvent e){return (float)Math.hypot(e.getX(1)-e.getX(),e.getY(1)-e.getY());}
    // 普通映射键、功能夹和宏共用一次画外检查，防止宏先点击看不见的窗口。
    private boolean allowStep(int[] codes){
        if(!session.canMapInput()||editing()||hidden||paused||!isShown())return false;
        return codes.length==0||codes[0]>0||codes[0]<MIDDLE||camera()||video.prepareMappedMouse();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int a=e.getActionMasked();
        if(a==MotionEvent.ACTION_CANCEL){super.dispatchTouchEvent(e);release();return true;}
        if(editing()){
            if(a==MotionEvent.ACTION_DOWN)editTouch=e.getY()>=tools.getBottom();
            if(editTouch){edit(e);return true;}
            // 从编辑栏起手时第二指也不能穿透到远端。
            super.dispatchTouchEvent(e);return true;
        }
        return super.dispatchTouchEvent(e);
    }
    private PadKey find(Button b){for(PadKey key:buttons)if(key.b==b)return key;return null;}
    private void edit(MotionEvent e){
        float x=e.getX(),y=e.getY();int a=e.getActionMasked();
        if(a==MotionEvent.ACTION_DOWN){
            downX=x;downY=y;moving=pinching=false;drag=null;
            for(PadKey key:buttons)if(Math.hypot(key.cx-x,key.cy-y)<=key.radius){drag=key;break;}
            if(drag!=null){originX=drag.cx;originY=drag.cy;}
        }else if(e.getPointerCount()>=2){
            if(drag==null)drag=find(selected);
            if(drag==null)return;
            if(!pinching){
                pinching=true;span=Math.max(1,distance(e));selected=drag.b;
                initialSize=drag.b.places[direction].size();
            }
            drag.resize(Math.round(initialSize*distance(e)/span));
        }else if(!pinching&&drag!=null){
            moving|=Math.hypot(x-downX,y-downY)>ViewConfiguration.get(getContext()).getScaledTouchSlop();
            if(moving)drag.move(originX+x-downX,originY+y-downY);
            if(a==MotionEvent.ACTION_UP&&!moving&&selected==drag.b)dialogs.edit(drag.b);
            if(moving||a==MotionEvent.ACTION_UP)selected=drag.b;
        }else if(a==MotionEvent.ACTION_UP&&!pinching)selected=null;
        for(PadKey key:buttons)key.invalidate();
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int w=MeasureSpec.getSize(widthSpec),h=MeasureSpec.getSize(heightSpec);
        int scale=settings.getInt("scale",100);
        for(PadKey key:buttons)key.project(w,h,scale);
        super.onMeasure(widthSpec,heightSpec);
    }
    private final class PadKey extends View {
        final Button b;
        int cx,cy,radius,travelX,travelY;
        float stickX,stickY;
        int finger=-1;
        final Runnable wheelRepeat=new Runnable(){
            public void run(){
                if(finger<0||!session.canMapInput())return;
                input.tap(b.steps.get(0));postDelayed(this,90);
            }
        };
        PadKey(Button b){
            super(GamePadView.this.getContext());this.b=b;
            setContentDescription(b.summary(library.keys));
            setAlpha(editing()?1f:b.opacity*settings.getInt("opacity",80)/10000f);
        }
        void project(int w,int h,int scale){
            Place p=b.places[direction];
            radius=Math.max(ui.dp(24),Math.round((b.kind==Kind.STICK?56:26)*density*p.size()*scale/10000f));
            radius=Math.min(radius,Math.max(1,Math.min(w,h-ui.dp(52))/2-ui.dp(4)));
            travelX=Math.max(0,w-2*radius-ui.dp(8));
            travelY=Math.max(0,h-2*radius-ui.dp(60));
            int left=Math.round(p.x()*travelX/1000f),top=Math.round(p.y()*travelY/1000f);
            cx=left+radius+ui.dp(4);cy=top+radius+ui.dp(56);
            // 临时缩小可用区域时按最近空位避让，不把键盘、折栏造成的位移写回方案。
            if(overlap(cx,cy)){
                int ox=cx,oy=cy,step=Math.max(1,ui.dp(12));
                double best=Double.MAX_VALUE;
                for(int y=travelY;y>=0;y-=step)for(int x=travelX;x>=0;x-=step){
                    int px=x+radius+ui.dp(4),py=y+radius+ui.dp(56);
                    double dist=Math.hypot(px-ox,py-oy);
                    if(dist<best&&!overlap(px,py)){cx=px;cy=py;best=dist;}
                }
            }
            LayoutParams lp=(LayoutParams)getLayoutParams();
            lp.width=lp.height=2*radius;lp.gravity=Gravity.TOP|Gravity.LEFT;
            lp.leftMargin=cx-radius;lp.topMargin=cy-radius;
        }
        boolean overlap(int x,int y){
            for(PadKey other:buttons){
                if(other==this)break;
                if(Math.hypot(other.cx-x,other.cy-y)<radius+other.radius+ui.dp(2))return true;
            }
            return false;
        }
        void resize(int size){
            Place p=b.places[direction];b.places[direction]=new Place(p.x(),p.y(),Math.max(50,Math.min(300,size)));requestLayout();
        }
        void move(float x,float y){
            Place p=b.places[direction];
            b.places[direction]=new Place(travelX==0?p.x():coord(x-radius-ui.dp(4),travelX),
                travelY==0?p.y():coord(y-radius-ui.dp(56),travelY),p.size());
            requestLayout();
        }
        int coord(float value,int max){return Math.max(0,Math.min(1000,Math.round(1000*value/max)));}
        void reset(){
            finger=-1;stickX=stickY=0;removeCallbacks(wheelRepeat);invalidate();
        }
        private void stick(float x,float y){
            float range=Math.max(radius*.8f,(float)Math.hypot(x,y));
            stickX=x/range;stickY=y/range;
            float threshold=Math.max(.25f,.42f*Math.max(Math.abs(stickX),Math.abs(stickY)));
            int[] codes=new int[2];int count=0;
            if(Math.abs(stickY)>threshold)codes[count++]=b.steps.get(stickY<0?0:2).keys()[0];
            if(Math.abs(stickX)>threshold)codes[count++]=b.steps.get(stickX<0?1:3).keys()[0];
            input.press(this,java.util.Arrays.copyOf(codes,count));invalidate();
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            int a=e.getActionMasked(),idx=e.getActionIndex();
            if(a==MotionEvent.ACTION_CANCEL){input.release();reset();return true;}
            if(a==MotionEvent.ACTION_DOWN){
                if(Math.hypot(e.getX()-radius,e.getY()-radius)>radius)return false;
                if(editing()||!session.canMapInput()||!host.prepareMapping())return true;
                finger=e.getPointerId(0);
                if(settings.getBoolean("vibrate",true))performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                switch(b.kind){
                    case KEY -> {
                        int key=b.steps.get(0).keys()[0];
                        if(key==UP||key==DOWN){input.tap(b.steps.get(0));postDelayed(wheelRepeat,360);}
                        else input.press(this,b.steps.get(0).keys());
                    }
                    case REPEAT,ONCE -> dialogs.macro(b);
                    case RADIAL -> {
                        if(wheel!=null){reset();return true;}
                        wheel=this;choice=-1;
                        // 贴边时轮盘会向内移动，绘制、选向和中心取消必须共用同一圆心。
                        int marginX=ui.dp(78)+ui.dp(38),marginY=ui.dp(78)+ui.dp(22);
                        wheelX=Math.max(marginX,Math.min(GamePadView.this.getWidth()-marginX,cx));
                        wheelY=Math.max(marginY,Math.min(GamePadView.this.getHeight()-marginY,cy));
                        wheelDownX=e.getX();wheelDownY=e.getY();
                    }
                    default -> {}
                }
                invalidate();
            }
            if(finger<0)return true;
            if(a==MotionEvent.ACTION_MOVE||a==MotionEvent.ACTION_DOWN||a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_POINTER_UP){
                int at=e.findPointerIndex(finger);
                if(at<0)return true;
                float dx=e.getX(at)-radius,dy=e.getY(at)-radius;
                if(b.kind==Kind.STICK&&(a==MotionEvent.ACTION_MOVE||a==MotionEvent.ACTION_DOWN))stick(dx,dy);
                if(wheel==this){
                    int n=b.steps.size();
                    float x=cx+dx-wheelX,y=cy+dy-wheelY;
                    // 从按键边缘落指、没有滑动或退回起点时都不执行。
                    boolean atStart=Math.hypot(e.getX(at)-wheelDownX,e.getY(at)-wheelDownY)
                            <=ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    choice=atStart||Math.hypot(x,y)<ui.dp(24)?-1:
                            Math.floorMod((int)Math.round((Math.atan2(y,x)+Math.PI/2)*n/(2*Math.PI)),n);
                    GamePadView.this.invalidate();
                }
                if((a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_POINTER_UP)&&idx==at){
                    boolean canceled=(e.getFlags()&MotionEvent.FLAG_CANCELED)!=0;
                    input.up(this);input.lift(b);reset();
                    if(wheel==this){wheel=null;GamePadView.this.invalidate();}
                    if(canceled){input.stop();return true;}
                    switch(b.kind){
                        case LIST -> dialogs.list(b);
                        case RADIAL -> {if(choice>=0&&choice<b.steps.size())input.tap(b.steps.get(choice));choice=-1;}
                        case HIDE -> toggleHidden();
                        case ZOOM -> video.zoomLocally(1.5f);
                        case RIGHT_CLICK -> rightClick();
                        case INPUT -> host.padKeyboard();
                        default -> {}
                    }
                }
            }
            return true;
        }
        @Override protected void onDraw(Canvas c){
            float r=radius-density;
            paint.setStyle(Paint.Style.FILL);paint.setColor(finger>=0?0xed2557aa:0xdf222a38);
            c.drawCircle(radius,radius,r,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth((selected==b?3:1)*density);
            paint.setColor(selected==b?0xffffc942:0xade7efff);c.drawCircle(radius,radius,r,paint);
            paint.setStyle(Paint.Style.FILL);paint.setColor(0xfff6f9ff);
            if(b.kind==Kind.STICK){
                c.drawCircle(radius+stickX*r*.56f,radius+stickY*r*.56f,r*.31f,paint);
            }else{
                paint.setTextAlign(Paint.Align.CENTER);paint.setTextSize(Math.min(15*density,r*.5f));
                float max=1.8f*r;
                String label=b.name;
                // 按实际字宽逐像素缩小，避免字体取整后把四字键名的末字挤成省略号。
                while(paint.getTextSize()>10*density&&paint.measureText(label)>max)
                    paint.setTextSize(Math.max(10*density,paint.getTextSize()-1));
                if(paint.measureText(label)>max)label=label.substring(0,paint.breakText(label,true,max-paint.measureText("…"),null))+"…";
                c.drawText(label,radius,radius-(paint.ascent()+paint.descent())/2,paint);
            }
        }
    }
    @Override protected void dispatchDraw(Canvas c){
        super.dispatchDraw(c);
        if(wheel==null)return;
        int n=wheel.b.steps.size();
        float arm=ui.dp(78),cx=wheelX,cy=wheelY;
        paint.setStyle(Paint.Style.FILL);paint.setColor(0xde151b25);c.drawCircle(cx,cy,arm+ui.dp(25),paint);
        paint.setTextAlign(Paint.Align.CENTER);paint.setTextSize(ui.dp(13));paint.setColor(0xffffffff);
        c.drawText(L10n.tr("取消"),cx,cy+ui.dp(4),paint);
        for(int i=0;i<n;i++){
            double angle=2*Math.PI*i/n;
            float x=cx+arm*(float)Math.sin(angle),y=cy-arm*(float)Math.cos(angle);
            paint.setColor(i==choice?0xff356bd0:0xff394554);
            c.drawRoundRect(x-ui.dp(34),y-ui.dp(19),x+ui.dp(34),y+ui.dp(19),ui.dp(10),ui.dp(10),paint);
            String label=wheel.b.steps.get(i).label(library.keys);
            paint.setColor(0xffffffff);paint.setTextSize(ui.dp(13));
            if(paint.measureText(label)>ui.dp(63))paint.setTextSize(paint.getTextSize()*ui.dp(63)/paint.measureText(label));
            c.drawText(label,x,y+ui.dp(4),paint);
        }
    }
}
