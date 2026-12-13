package cn.crossdesk.mobile;

import android.app.AlertDialog;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import static cn.crossdesk.mobile.PadLayout.*;

/** 对话框只改草稿，离开编辑界面前不会改写当前方案。 */
final class PadDialogs {
    private final GamePadView pad;
    private final PadLibrary library;
    private final MobileUi ui;
    private final Context context;
    private AlertDialog current;
    private boolean creating;

    PadDialogs(GamePadView pad){
        this.pad=pad;library=pad.library;ui=pad.ui;context=pad.getContext();
    }
    private static String t(String key){return L10n.tr(key);}
    void dismiss(){if(current!=null)current.dismiss();current=null;}
    private AlertDialog.Builder dialog(String title){
        return new AlertDialog.Builder(context).setTitle(title).setNegativeButton(t("取消"),null);
    }
    private void choose(String title,List<String> items,IntConsumer pick){
        current=dialog(title).setItems(items.toArray(new String[0]),(d,i)->pick.accept(i)).show();
    }
    private void confirm(String title,String text,Runnable ok){
        current=dialog(title).setMessage(text).setPositiveButton(t("确认"),(d,i)->ok.run()).show();
    }
    private LinearLayout column(){
        LinearLayout v=ui.column();int p=ui.dp(20);v.setPadding(p,ui.dp(8),p,0);return v;
    }
    private void form(String title,View content,Runnable save){
        ScrollView scroll=new ScrollView(context);scroll.addView(content);
        AlertDialog.Builder builder=dialog(title).setView(scroll);
        if(save!=null)builder.setPositiveButton(t("保存"),null);
        AlertDialog shown=current=builder.show();
        if(save!=null)shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{save.run();shown.dismiss();}catch(IllegalArgumentException invalid){pad.message("方案无效");}
        });
    }
    private void row(LinearLayout body,String text,Runnable click){
        var view=ui.text(text,15,false);view.setMinHeight(ui.dp(48));
        view.setGravity(android.view.Gravity.CENTER_VERTICAL);view.setPadding(0,ui.dp(6),0,ui.dp(6));
        view.setOnClickListener(v->{dismiss();click.run();});body.addView(view,ui.size(-1,-2));
    }
    private EditText field(LinearLayout body,String hint,String value){
        EditText edit=new EditText(context);edit.setSingleLine();edit.setHint(hint);edit.setText(value);
        body.addView(edit,ui.size(-1,-2));return edit;
    }
    private EditText numeric(LinearLayout body,String title,int value,int min,int max){
        body.addView(ui.text(title+"  ("+min+"–"+max+")",13,false));
        EditText view=field(body,title,Integer.toString(value));view.setInputType(InputType.TYPE_CLASS_NUMBER);
        view.setTag(new int[]{min,max});return view;
    }
    private int read(EditText field){
        int[] range=(int[])field.getTag();int value;
        try{value=Integer.parseInt(field.getText().toString());}catch(NumberFormatException error){value=-1;}
        if(value<range[0]||value>range[1]){
            field.setError(range[0]+" – "+range[1]);field.requestFocus();throw new IllegalArgumentException();
        }
        return value;
    }
    private CheckBox check(LinearLayout body,String label,boolean checked){
        CheckBox option=new CheckBox(context);option.setText(label);option.setChecked(checked);
        option.setMinHeight(ui.dp(48));body.addView(option);return option;
    }
    private void name(String title,String initial,Predicate<String> valid,Consumer<String> next){
        LinearLayout body=column();EditText edit=field(body,t("名称"),initial);edit.selectAll();
        form(title,body,()->{
            String value=edit.getText().toString().trim();
            if(!valid.test(value)){edit.setError(t("名称无效或已存在"));throw new IllegalArgumentException();}
            next.accept(value);
        });
    }
    void profiles(){
        LinearLayout body=column(),list=ui.column();
        EditText search=field(body,t("搜索"),"");body.addView(list);
        Runnable filter=()->{
            String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.removeAllViews();
            library.profiles.forEach((id,p)->{
                if(p.name.toLowerCase(Locale.ROOT).contains(query))
                    row(list,(id.equals(library.selected)?"✓  ":"")+p.name,()->pad.use(id));
            });
        };
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s){filter.run();}
        });
        filter.run();
        String id=library.selected;
        row(body,"＋ "+t("新建"),()->name(t("新建"),"",s->library.available(s,null),s->begin(new PadLayout(s),true)));
        row(body,t("复制布局")+" · "+library.current().name,()->{
            try{saveCopy(library.draft(),true);}catch(IOException error){pad.message("方案无效");}
        });
        if(!library.template(id)){
            row(body,t("重命名"),()->name(t("重命名"),library.current().name,s->library.available(s,id),s->{
                try{PadLayout draft=library.draft();draft.name=s;pad.use(library.save(id,draft));}
                catch(IOException failure){pad.message("保存失败，请重试");}
            }));
            row(body,t("删除"),()->confirm(t("删除"),library.current().name+"?",()->{
                try{library.remove(id);pad.use(library.selected);}catch(IOException failure){pad.message("保存失败，请重试");}
            }));
        }
        row(body,t("导入"),()->document(null));
        row(body,t("导出")+" · "+library.current().name,()->document(library.current().encode()));
        form(t("布局方案"),body,null);
    }
    private void document(String export){
        pad.host.layoutDocument(export!=null,uri->{
            var resolver=context.getApplicationContext().getContentResolver();
            CompletableFuture.supplyAsync(()->{
                try{return PadDocument.transfer(resolver,uri,export,library.keys);}
                catch(IOException failure){throw new java.util.concurrent.CompletionException(failure);}
            }).whenComplete((layout,error)->new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{
                if(!pad.isAttachedToWindow()||!pad.session.canMapInput())return;
                if(error!=null){pad.message(export==null?"方案无效":"保存失败，请重试");return;}
                if(export!=null){pad.message("文件已保存");return;}
                StringBuilder preview=new StringBuilder(layout.name);
                if(layout.camera)preview.append(" · ").append(t("视角"));
                for(Button b:layout.buttons)preview.append("\n\n").append(b.summary(library.keys));
                confirm(t("导入"),preview.toString(),()->saveCopy(layout,false));
            }));
        });
    }
    private void saveCopy(PadLayout copy,boolean select){
        String prompt=select?t("复制布局"):t("导入");
        name(prompt,copy.name,s->library.available(s,null),s->{
            copy.name=s;
            try{
                String id=library.save(null,copy);
                if(select)pad.use(id);else pad.message("文件已保存");
            }catch(IOException failure){pad.message("保存失败，请重试");}
        });
    }
    void begin(PadLayout draft,boolean fresh){
        creating=fresh||library.template(library.selected);
        pad.host.dismissPanelOnBack();pad.beginEdit(draft);
    }
    void nameDraft(){
        name(t("重命名"),pad.draft.name,s->library.available(s,creating?null:library.selected),s->{pad.draft.name=s;pad.rebuild();});
    }
    void saveDraft(){
        String id=creating?null:library.selected;
        if(!library.available(pad.draft.name,id)){
            name(t("复制布局"),"",s->library.available(s,null),s->{pad.draft.name=s;saveDraft();});
            return;
        }
        try{pad.use(library.save(id,pad.draft));}
        catch(IOException failure){pad.message("保存失败，请重试");}
    }
    void clear(){confirm(t("清空"),pad.draft.name+"?",()->{pad.draft.buttons.clear();pad.rebuild();});}
    void camera(){
        if(!pad.session.supportsRelativeMouse()&&!pad.draft.camera){
            pad.message("设备不支持");return;
        }
        String title=t("视角")+" · "+t("相对鼠标");
        current=dialog(title).setSingleChoiceItems(new String[]{t("关闭"),t("开启")},pad.draft.camera?1:0,
            (d,i)->{pad.draft.camera=i==1;d.dismiss();}).show();
    }
    void settings(){
        var prefs=pad.settings;
        LinearLayout body=column();
        EditText opacity=numeric(body,t("透明度")+" %",prefs.getInt("opacity",80),15,100);
        EditText scale=numeric(body,t("调整大小")+" %",prefs.getInt("scale",100),70,150);
        CheckBox vibrate=check(body,t("按键振动"),prefs.getBoolean("vibrate",true));
        CheckBox pinch=check(body,t("双指缩放"),prefs.getBoolean("pinch",true));
        EditText speed=numeric(body,t("视角灵敏度")+" %",prefs.getInt("sensitivity",100),25,300);
        if(!pad.session.supportsRelativeMouse()){
            speed.setEnabled(false);body.addView(ui.text(t("相对鼠标")+" · "+t("设备不支持"),13,false));
        }
        // 打开子选项时保留当前表单，避免丢掉尚未保存的大小和透明度。
        var hide=ui.action(t("自动隐藏工具栏")+"  ›",MobileUi.BLUE,pad.host::configureHiding);
        body.addView(hide);
        form(t("其他设置"),body,()->{
            prefs.edit().putInt("opacity",read(opacity)).putInt("scale",read(scale))
                .putBoolean("vibrate",vibrate.isChecked()).putBoolean("pinch",pinch.isChecked())
                .putInt("sensitivity",read(speed)).apply();
            pad.rebuild();pad.host.mappingChanged();
        });
    }
    private void key(boolean keyboardOnly,IntConsumer callback){
        List<Integer> codes=new ArrayList<>();List<String> labels=new ArrayList<>();
        library.keys.forEach((code,label)->{
            if(!keyboardOnly||code>0){codes.add(code);labels.add(label);}
        });
        choose(t("按键"),labels,i->callback.accept(codes.get(i)));
    }
    private void chord(Consumer<Step> callback){
        int[] modifiers=RemoteShortcuts.MODIFIERS;
        boolean[] selected=new boolean[modifiers.length];
        String[] names=new String[modifiers.length];
        for(int i=0;i<names.length;i++)names[i]=library.keys.get(modifiers[i]);
        current=dialog(t("组合键")).setMultiChoiceItems(names,selected,(d,i,on)->selected[i]=on)
            .setPositiveButton(t("主按键"),(d,i)->key(true,code->{
                int[] codes=new int[5];int count=0;
                for(int j=0;j<selected.length;j++)if(selected[j]&&modifiers[j]!=code)codes[count++]=modifiers[j];
                codes[count++]=code;callback.accept(new Step(java.util.Arrays.copyOf(codes,count),80,80));
            })).show();
    }
    void addKey(){key(false,code->newKey(new Step(code)));}
    void addChord(){chord(this::newKey);}
    private void newKey(Step action){pad.add(new Button(action.label(library.keys),Kind.KEY,500,450,action));}
    void addFunction(){
        Kind[] options={Kind.STICK,Kind.LIST,Kind.RADIAL,Kind.ONCE,Kind.REPEAT,Kind.HIDE,Kind.ZOOM,Kind.RIGHT_CLICK,Kind.INPUT};
        List<String> labels=new ArrayList<>();
        for(Kind kind:options)labels.add((kind==Kind.ONCE||kind==Kind.REPEAT?t("宏")+" · ":"")+kindName(kind));
        choose(t("更多操作"),labels,i->{
            Kind kind=options[i];Button b=new Button(kindName(kind),kind,500,450);
            if(b.kind==Kind.STICK)for(int code:new int[]{87,65,83,68})b.steps.add(new Step(code));
            if(b.macro()||b.folder())sequence(b,new ArrayList<>());else pad.add(b);
        });
    }
    void edit(Button b){
        LinearLayout body=column();
        if(b.kind==Kind.KEY){
            row(body,t("按键")+" · "+b.steps.get(0).label(library.keys),()->key(false,code->bind(b,new Step(code))));
            row(body,t("组合键"),()->chord(step->bind(b,step)));
        }else if(b.kind==Kind.STICK){
            String[] dirs={"↑","←","↓","→"};
            for(int index=0;index<4;index++){
                int at=index;
                row(body,dirs[at]+"   "+b.steps.get(at).label(library.keys),()->key(true,code->{
                    b.steps.set(at,new Step(code));pad.rebuild();
                }));
            }
        }else if(b.macro()||b.folder()){
            row(body,t("编辑")+" · "+kindName(b.kind),()->sequence(b,new ArrayList<>(b.steps)));
            Kind alternative=switch(b.kind){
                case LIST -> Kind.RADIAL;case RADIAL -> Kind.LIST;case ONCE -> Kind.REPEAT;default -> Kind.ONCE;
            };
            row(body,"↔  "+kindName(alternative),()->{
                if(alternative==Kind.REPEAT&&b.duration()<100){pad.message("方案无效");return;}
                b.kind=alternative;pad.rebuild();
            });
        }
        row(body,t("重命名"),()->name(t("重命名"),b.name,PadLayout::validName,s->{b.name=s;pad.rebuild();}));
        row(body,t("调整大小")+" · "+t("透明度"),()->{
            LinearLayout values=column();int orientation=pad.direction;
            Place p=b.places[orientation];
            EditText size=numeric(values,t("调整大小")+" %",p.size(),50,300);
            EditText opacity=numeric(values,t("透明度")+" %",b.opacity,15,100);
            form(b.name,values,()->{
                int percent=read(size);b.opacity=read(opacity);
                b.places[orientation]=new Place(p.x(),p.y(),percent);pad.rebuild();
            });
        });
        row(body,t("删除"),()->{pad.draft.buttons.remove(b);pad.rebuild();});
        form(b.name,body,null);
    }
    private void bind(Button b,Step step){
        if(b.name.equals(b.steps.get(0).label(library.keys)))b.name=step.label(library.keys);
        b.steps.set(0,step);pad.rebuild();
    }
    // 在单独的列表里调整步骤，取消时不留下空宏或半成品。
    private void sequence(Button b,List<Step> steps){
        LinearLayout body=column();int total=0;
        for(int i=0;i<steps.size();i++){
            int at=i;Step step=steps.get(i);total+=step.hold()+step.delay();
            String time=b.macro()?"   "+step.hold()+" ms + "+step.delay()+" ms":"";
            row(body,(i+1)+".   "+step.label(library.keys)+time,()->{
                List<String> items=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
                if(b.macro()){
                    items.add(t("按住时长")+" · "+t("等待时间"));
                    actions.add(()->{
                        LinearLayout times=column();
                        EditText hold=numeric(times,t("按住时长")+" ms",step.hold(),30,10000);
                        EditText delay=numeric(times,t("等待时间")+" ms",step.delay(),0,10000);
                        form(step.label(library.keys),times,()->{
                            steps.set(at,new Step(step.keys(),read(hold),read(delay)));sequence(b,steps);
                        });
                    });
                }
                if(at>0){items.add("↑");actions.add(()->{Collections.swap(steps,at,at-1);sequence(b,steps);});}
                if(at+1<steps.size()){items.add("↓");actions.add(()->{Collections.swap(steps,at,at+1);sequence(b,steps);});}
                items.add(t("删除"));actions.add(()->{steps.remove(at);sequence(b,steps);});
                choose(step.label(library.keys),items,j->actions.get(j).run());
            });
        }
        if(steps.size()<(b.macro()?MAX_STEPS:8)){
            row(body,"＋ "+t("按键"),()->key(false,code->{steps.add(new Step(code));sequence(b,steps);}));
            row(body,"＋ "+t("组合键"),()->chord(step->{steps.add(step);sequence(b,steps);}));
        }
        String label=kindName(b.kind);
        if(b.macro())label+="  ·  Σ "+total+" ms";
        int duration=total;
        form(label,body,()->{
            if(steps.isEmpty()||duration>MAX_TIME||b.kind==Kind.REPEAT&&duration<100)throw new IllegalArgumentException();
            b.steps.clear();b.steps.addAll(steps);
            if(pad.draft.buttons.contains(b))pad.rebuild();else pad.add(b);
        });
    }
    void list(Button b){
        List<String> items=new ArrayList<>();
        for(Step step:b.steps)items.add(step.label(library.keys));
        choose(b.name,items,i->{if(!pad.editing()&&library.current().buttons.contains(b))pad.input.tap(b.steps.get(i));});
    }
    private final java.util.Set<Button> confirmed=new java.util.HashSet<>();
    void macro(Button b){
        if(pad.input.running!=null||confirmed.contains(b)){pad.input.start(b);return;}
        // 首次展示真实键序列，避免导入的自定义名称掩盖动作。确认本身不会执行。
        confirm(kindName(b.kind),b.summary(library.keys)+"\n\n"+t("确认后再次按键执行"),()->confirmed.add(b));
    }
}
