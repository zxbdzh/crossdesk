package cn.crossdesk.mobile;

import android.os.Handler;
import android.os.Looper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import static cn.crossdesk.mobile.PadLayout.*;

/** 所有触点和宏在主线程串行处理，远端只接收普通按键。 */
final class PadInput {
    private static final int[] NO_KEYS={};
    interface Sender { void key(int code,boolean down); }
    private final Sender sender;
    private final Predicate<int[]> allowed;
    private final Runnable changed;
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final Map<Object,int[]> held=new LinkedHashMap<>();
    private final int[] users=new int[261];
    private final Object macroOwner=new Object();
    private int index;
    private boolean down;
    Button running;

    PadInput(Sender sender,Predicate<int[]> allowed,Runnable changed){
        this.sender=sender;this.allowed=allowed;this.changed=changed;
    }
    void press(Object owner,int... codes){
        if(!allowed.test(codes)){release();return;}
        // 摇杆变向先接管新方向再松开旧方向，两个动作共享 Ctrl 时也只发送一次边沿。
        for(int code:codes)if(++users[code+5]==1)sender.key(code,true);
        up(owner);
        held.put(owner,codes);
    }
    void up(Object owner){
        int[] keys=held.remove(owner);
        if(keys==null)return;
        for(int i=keys.length-1;i>=0;i--)if(--users[keys[i]+5]==0)sender.key(keys[i],false);
    }
    void tap(Step step){press(step,step.keys());up(step);}
    void start(Button b){
        if(running!=null){stop();return;}
        if(!b.macro()||b.steps.isEmpty()||!allowed.test(NO_KEYS))return;
        running=b;index=0;down=false;
        changed.run();advance();
    }
    void lift(Button b){if(running==b&&b.kind==Kind.REPEAT)stop();}
    private void advance(){
        if(running==null)return;
        if(!allowed.test(NO_KEYS)){release();return;}
        if(index==running.steps.size()){
            if(running.kind!=Kind.REPEAT){stop();return;}
            index=0;
        }
        Step step=running.steps.get(index);
        down=!down;
        if(down)press(macroOwner,step.keys());
        else{up(macroOwner);index++;}
        if(running!=null)timer.postDelayed(this::advance,down?step.hold():step.delay());
    }
    void stop(){
        timer.removeCallbacksAndMessages(null);up(macroOwner);
        if(running!=null){running=null;changed.run();}
    }
    void release(){
        stop();
        for(Object owner:held.keySet().toArray())up(owner);
    }
}
