package cn.crossdesk.mobile;

import android.content.SharedPreferences;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import static cn.crossdesk.mobile.PadLayout.*;

final class PadLibrary {
    static final String OFFICE="office", TERMINAL="terminal", GAME="game";
    private static final String PREFIX="layout.v2.", SELECTED="selectedPad";
    final SharedPreferences prefs;
    private final SharedPreferences device;
    final Map<Integer,String> keys=new LinkedHashMap<>();
    final Map<String,PadLayout> profiles=new LinkedHashMap<>();
    String selected;
    boolean damaged;

    PadLibrary(SharedPreferences prefs,SharedPreferences device,boolean defaultGame){
        this.prefs=prefs;
        this.device=device;
        keys.put(LEFT,"LMB");keys.put(RIGHT,"RMB");keys.put(MIDDLE,"MMB");
        keys.put(UP,"Wheel ↑");keys.put(DOWN,"Wheel ↓");keys.put(91,"Win");keys.put(44,"PrtScr");
        profiles.put(OFFICE,office());profiles.put(TERMINAL,terminal());
        String fallback=GAME;
        try{
            // 原生层仍负责旧格式校验和键码表。只读 v1，12 套已满也不占用它的名额。
            JSONObject scene=scene("",0);
            JSONArray options=scene.getJSONArray("keys");
            for(int i=0;i<options.length();i++){
                JSONObject k=options.getJSONObject(i);keys.put(k.getInt("key"),k.getString("label"));
            }
            PadLayout game=legacy(scene,0);
            game.name=L10n.tr("游戏");profiles.put(GAME,game);
            String old=prefs.getString("layouts_v1","");
            if(!old.isEmpty()||prefs.contains("action0")||prefs.contains("action1")){
                JSONObject source=new JSONObject(old.isEmpty()?scene.getString("saved"):old);
                JSONArray list=source.getJSONArray("profiles");
                if(list.length()>12)throw new JSONException("Too many profiles");
                for(int i=0;i<list.length();i++){
                    String id="legacy."+i;
                    if(prefs.getBoolean("removed."+id,false))continue;
                    if(!prefs.contains(PREFIX+id)){
                        JSONObject item=scene(old,i);
                        if(item.getInt("active")!=i||item.getJSONArray("names").length()!=list.length())
                            throw new JSONException("Invalid legacy profile");
                        PadLayout layout=legacy(item,i);
                        if(!layout.name.equals(list.getJSONObject(i).getString("name")))throw new JSONException("Invalid name");
                        profiles.put(id,layout);
                    }
                    if(i==source.getInt("active"))fallback=id;
                }
            }
        }catch(JSONException|IllegalArgumentException error){damaged=true;}
        for(Map.Entry<String,?> item:prefs.getAll().entrySet()){
            if(!item.getKey().startsWith(PREFIX)||!(item.getValue() instanceof String data))continue;
            try{profiles.put(item.getKey().substring(PREFIX.length()),decode(data,keys));}
            catch(IOException invalid){damaged=true;}
        }
        String requested=device.getString(SELECTED,defaultGame?fallback:OFFICE);
        selected=profiles.containsKey(requested)?requested:OFFICE;
    }
    private JSONObject scene(String saved,int index)throws JSONException{
        JSONObject q=new JSONObject().put("saved",saved).put("op","select").put("id",index)
            .put("w",800).put("h",400).put("first",prefs.getInt("action0",32)).put("second",prefs.getInt("action1",82));
        String result=NativeSession.gameLayout(q.toString().getBytes(StandardCharsets.UTF_8));
        if(result==null)throw new JSONException("No legacy layout");
        return new JSONObject(result);
    }
    private PadLayout legacy(JSONObject scene,int index)throws JSONException{
        PadLayout p=new PadLayout(scene.getJSONArray("names").getString(index));p.camera=true;
        JSONArray controls=scene.getJSONArray("controls"),dirs=scene.getJSONArray("dirs");
        for(int i=0;i<controls.length();i++){
            JSONObject c=controls.getJSONObject(i);
            boolean stick=c.getInt("id")==1;
            Button b=new Button(stick?L10n.tr("摇杆"):keys.get(c.getInt("key")),stick?Kind.STICK:Kind.KEY,0,0);
            if(stick)for(int k=0;k<4;k++)b.steps.add(new Step(dirs.getInt(k)));
            else b.steps.add(new Step(c.getInt("key")));
            double r=c.getDouble("radius");
            int x=(int)Math.round((c.getDouble("x")-r-4)*1000/(792-2*r));
            int y=(int)Math.round((c.getDouble("y")-r-54)*1000/(342-2*r));
            b.places[0]=b.places[1]=new Place(x,y,c.getInt("size"));p.buttons.add(b);
        }
        return p;
    }
    PadLayout current(){return profiles.get(selected);}
    boolean template(String id){return OFFICE.equals(id)||TERMINAL.equals(id)||GAME.equals(id);}
    static SharedPreferences.Editor resetDeviceDefaults(SharedPreferences profile){
        String choice=profile.getString(SELECTED,null);
        return profile.edit().clear().putString(SELECTED,choice);
    }
    void select(String id){
        selected=profiles.containsKey(id)?id:OFFICE;
        device.edit().putString(SELECTED,selected).apply();
    }
    PadLayout draft()throws IOException{return decode(current().encode(),keys);}
    boolean available(String name,String id){
        if(!validName(name))return false;
        for(var item:profiles.entrySet())if(!item.getKey().equals(id)&&item.getValue().name.equals(name))return false;
        return true;
    }
    // 新建、模板编辑和导入一律分配新 ID。重命名不影响其他电脑选中的方案。
    String save(String id,PadLayout value)throws IOException{
        if(id==null||template(id))id=UUID.randomUUID().toString();
        if(!available(value.name,id)||(!profiles.containsKey(id)&&profiles.size()>=64))throw new IOException("Invalid profile");
        String data=value.encode();PadLayout checked=decode(data,keys);
        persist(id,data);
        profiles.put(id,checked);
        return id;
    }
    void remove(String id)throws IOException{
        if(template(id)||!profiles.containsKey(id))return;
        persist(id,null);
        profiles.remove(id);
        if(id.equals(selected))select(OFFICE);
    }
    private void persist(String id,String data)throws IOException{
        String key=PREFIX+id,old=prefs.getString(key,null);
        SharedPreferences.Editor editor=prefs.edit().putString(key,data);
        if(id.startsWith("legacy."))editor.putBoolean("removed."+id,data==null);
        if(!editor.commit()){
            // commit 失败时 SharedPreferences 已改内存，恢复到仍在使用的方案。
            prefs.edit().putString(key,old).remove("removed."+id).apply();
            throw new IOException("Cannot persist layout");
        }
    }
}
