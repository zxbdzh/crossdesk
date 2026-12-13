package cn.crossdesk.mobile;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;

/** 只记录本地按键、计时和布局。文件里没有会话标识、回调或可执行表达式。 */
final class PadLayout {
    static final int MAX_BYTES=64*1024, MAX_BUTTONS=32, MAX_STEPS=32, MAX_TIME=60000;
    static final int LEFT=-1, RIGHT=-2, MIDDLE=-3, UP=-4, DOWN=-5;
    enum Kind { KEY, STICK, LIST, RADIAL, ONCE, REPEAT, HIDE, ZOOM, RIGHT_CLICK, INPUT }

    // 横竖屏共用动作，位置为可移动范围的千分比。临时占位只影响投影。
    record Place(int x,int y,int size) {
        JSONArray json(){return new JSONArray().put(x).put(y).put(size);}
    }
    record Step(int[] keys,int hold,int delay) {
        Step(int... keys){this(keys,80,80);}
        String label(Map<Integer,String> names){
            List<String> parts=new ArrayList<>();
            for(int code:keys)parts.add(names.get(code));
            return String.join("+",parts);
        }
        JSONArray json(){
            JSONArray chord=new JSONArray();
            for(int code:keys)chord.put(code);
            return new JSONArray().put(chord).put(hold).put(delay);
        }
    }
    static final class Button {
        String name;
        Kind kind;
        final Place[] places=new Place[2];
        int opacity=100;
        final List<Step> steps=new ArrayList<>();
        Button(String name,Kind kind,int x,int y,Step... actions){
            this.name=name;this.kind=kind;
            places[0]=places[1]=new Place(x,y,100);
            java.util.Collections.addAll(steps,actions);
        }
        boolean macro(){return kind==Kind.ONCE||kind==Kind.REPEAT;}
        boolean folder(){return kind==Kind.LIST||kind==Kind.RADIAL;}
        int duration(){int total=0;for(Step step:steps)total+=step.hold+step.delay;return total;}
        String summary(Map<Integer,String> keys){
            StringBuilder out=new StringBuilder(name);
            if(kind!=Kind.KEY)out.append(" · ").append(kindName(kind));
            for(Step step:steps){
                out.append(macro()?"\n    ":"  ").append(step.label(keys));
                if(macro())out.append("  ").append(step.hold).append(" ms + ").append(step.delay).append(" ms");
            }
            if(macro())out.append("\n    Σ ").append(duration()).append(" ms");
            return out.toString();
        }
    }
    String name;
    boolean camera;
    final List<Button> buttons=new ArrayList<>();
    PadLayout(String name){this.name=name;}
    static String kindName(Kind kind){
        return L10n.tr(switch(kind){
            case KEY -> "按键"; case STICK -> "摇杆"; case LIST -> "列表功能夹"; case RADIAL -> "轮盘功能夹";
            case ONCE -> "点按一次"; case REPEAT -> "按住重复"; case HIDE -> "隐藏";
            case ZOOM -> "放大"; case RIGHT_CLICK -> "临时右键"; case INPUT -> "输入法";
        });
    }
    static PadLayout office(){
        PadLayout p=new PadLayout(L10n.tr("办公"));
        p.buttons.add(new Button(L10n.tr("复制"),Kind.KEY,960,590,new Step(17,67)));
        p.buttons.add(new Button(L10n.tr("粘贴"),Kind.KEY,960,840,new Step(17,86)));
        p.buttons.add(new Button(L10n.tr("撤销"),Kind.KEY,40,590,new Step(17,90)));
        p.buttons.add(new Button(L10n.tr("切换窗口"),Kind.KEY,40,840,new Step(18,9)));
        return p;
    }
    static PadLayout terminal(){
        PadLayout p=new PadLayout(L10n.tr("终端"));
        p.buttons.add(new Button("Esc",Kind.KEY,35,420,new Step(27)));
        p.buttons.add(new Button("Tab",Kind.KEY,35,670,new Step(9)));
        p.buttons.add(new Button("Ctrl",Kind.LIST,35,920,new Step(17,67),new Step(17,68),new Step(17,76),new Step(17,82)));
        p.buttons.add(new Button("↑",Kind.KEY,790,650,new Step(38)));
        p.buttons.add(new Button("←",Kind.KEY,590,920,new Step(37)));
        p.buttons.add(new Button("↓",Kind.KEY,790,920,new Step(40)));
        p.buttons.add(new Button("→",Kind.KEY,990,920,new Step(39)));
        return p;
    }
    String encode(){
        JSONArray items=new JSONArray();
        for(Button b:buttons){
            JSONArray steps=new JSONArray();
            for(Step step:b.steps)steps.put(step.json());
            items.put(new JSONArray().put(b.name).put(b.kind.name()).put(b.opacity)
                .put(b.places[0].json()).put(b.places[1].json()).put(steps));
        }
        return new JSONArray().put("CrossDesk").put(2).put(name).put(camera).put(items).toString();
    }
    // 严格按固定层级读取，不递归解析未知对象，外部文件和本地保存走同一校验。
    static PadLayout decode(String data,Map<Integer,String> keys) throws IOException {
        require(data.length()<=MAX_BYTES&&data.getBytes(StandardCharsets.UTF_8).length<=MAX_BYTES);
        try(JsonReader in=new JsonReader(new StringReader(data))){
            in.beginArray();require("CrossDesk".equals(in.nextString()));number(in,2,2);
            PadLayout p=new PadLayout(name(in));p.camera=in.nextBoolean();
            in.beginArray();
            while(in.hasNext()){
                require(p.buttons.size()<MAX_BUTTONS);
                in.beginArray();
                Button b=new Button(name(in),Kind.valueOf(in.nextString()),0,0);
                b.opacity=number(in,15,100);
                for(int i=0;i<2;i++){
                    in.beginArray();b.places[i]=new Place(number(in,0,1000),number(in,0,1000),number(in,50,300));in.endArray();
                }
                int limit=b.macro()?MAX_STEPS:b.folder()?8:b.kind==Kind.STICK?4:b.kind==Kind.KEY?1:0;
                in.beginArray();
                while(in.hasNext()){
                    require(b.steps.size()<limit);in.beginArray();in.beginArray();
                    int[] codes=new int[5];int n=0;
                    while(in.hasNext()){
                        int code=number(in,DOWN,255);
                        require(n<codes.length&&keys.containsKey(code));
                        // 只允许前置修饰键，禁止在组合中嵌套动作或重复同一按键。
                        if(n>0)require(code>0&&modifier(codes[n-1]));
                        for(int i=0;i<n;i++)require(codes[i]!=code);
                        codes[n++]=code;
                    }
                    require(n>0&&(b.kind!=Kind.STICK||(n==1&&codes[0]>0)));
                    in.endArray();
                    b.steps.add(new Step(java.util.Arrays.copyOf(codes,n),number(in,30,10000),number(in,0,10000)));
                    in.endArray();
                }
                in.endArray();in.endArray();
                require(b.steps.size()>=(b.macro()||b.folder()?1:limit)&&b.duration()<=MAX_TIME);
                if(b.kind==Kind.REPEAT)require(b.duration()>=100);
                p.buttons.add(b);
            }
            in.endArray();in.endArray();require(in.peek()==JsonToken.END_DOCUMENT);
            return p;
        }catch(IllegalArgumentException|IllegalStateException error){throw new IOException(error);}
    }
    static boolean modifier(int code){return code==16||code==17||code==18||code==91;}
    private static void require(boolean valid)throws IOException{if(!valid)throw new IOException("Invalid layout");}
    private static int number(JsonReader in,int min,int max)throws IOException{
        require(in.peek()==JsonToken.NUMBER);int value=Integer.parseInt(in.nextString());
        require(value>=min&&value<=max);return value;
    }
    static boolean validName(String value){
        return !value.trim().isEmpty()&&value.getBytes(StandardCharsets.UTF_8).length<=64
            &&!value.matches("(?s).*[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}].*");
    }
    private static String name(JsonReader in)throws IOException{
        require(in.peek()==JsonToken.STRING);String value=in.nextString();require(validName(value));return value;
    }
}
