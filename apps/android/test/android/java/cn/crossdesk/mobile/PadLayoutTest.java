package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import static cn.crossdesk.mobile.PadLayout.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PadLayoutTest {
    final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
    final String prefix="test-pad-"+UUID.randomUUID();
    final SharedPreferences prefs=store("layouts"),a=store("a"),b=store("b");
    private SharedPreferences store(String id){return context.getSharedPreferences(prefix+id,0);}
    @After public void cleanup(){for(String id:new String[]{"layouts","a","b"})context.deleteSharedPreferences(prefix+id);}

    @Test public void editAndImportAreSeparateFromSelection()throws Exception{
        PadLibrary library=new PadLibrary(prefs,a,false);
        assertEquals(3,library.profiles.size());
        assertEquals(PadLibrary.OFFICE,library.selected);
        PadLayout draft=library.draft();
        draft.buttons.get(0).places[1]=new Place(125,800,150);
        assertNotEquals(draft.buttons.get(0).places[1],library.current().buttons.get(0).places[1]);
        draft.name="work";
        String id=library.save(library.selected,draft);
        assertEquals(PadLibrary.OFFICE,library.selected);
        library.select(id);
        PadLibrary other=new PadLibrary(prefs,b,false);
        assertEquals(PadLibrary.OFFICE,other.selected);
        other.select(PadLibrary.TERMINAL);
        PadLibrary again=new PadLibrary(prefs,a,false);
        assertEquals(id,again.selected);
        assertEquals(draft.encode(),again.current().encode());
        assertEquals(100,again.current().buttons.get(0).places[0].size());
        assertEquals(150,again.current().buttons.get(0).places[1].size());
        draft.name="import";
        again.save(null,decode(draft.encode(),again.keys));
        assertEquals(id,again.selected);
        other.remove(id);
        assertEquals(PadLibrary.OFFICE,new PadLibrary(prefs,a,false).selected);
        assertEquals(PadLibrary.TERMINAL,new PadLibrary(prefs,b,false).selected);
    }
    @Test public void profileDefaultsCanBeResetWithoutForgettingTheChosenLayout(){
        PadLibrary library=new PadLibrary(prefs,a,false);
        library.select(PadLibrary.TERMINAL);
        a.edit().putBoolean("gameMode",true).apply();
        PadLibrary.resetDeviceDefaults(a).apply();
        assertFalse(a.contains("gameMode"));
        assertEquals(PadLibrary.TERMINAL,new PadLibrary(prefs,a,false).selected);
    }
    @Test public void allTwelveLegacyProfilesRemainReadable()throws Exception{
        JSONArray layouts=new JSONArray();
        for(int i=0;i<12;i++)layouts.put(new JSONObject().put("name","legacy"+i)
            .put("dirs",new JSONArray("[87,65,83,68]")).put("stick",new JSONArray("[30,860,125]"))
            .put("buttons",new JSONArray("[[-1,900,400],[32,800,600,150]]")));
        String old=new JSONObject().put("active",11).put("profiles",layouts).toString();
        prefs.edit().putString("layouts_v1",old).apply();
        PadLibrary game=new PadLibrary(prefs,a,true);
        assertFalse(game.damaged);
        assertEquals(15,game.profiles.size());
        assertEquals("legacy11",game.current().name);
        assertEquals(150,game.draft().buttons.get(2).places[0].size());
        PadLayout copy=game.draft();copy.name="new";
        game.save(game.selected,copy);
        assertEquals("new",new PadLibrary(prefs,a,true).current().name);
        assertEquals(old,prefs.getString("layouts_v1",""));
        assertEquals(PadLibrary.OFFICE,new PadLibrary(prefs,b,false).selected);
    }
    @Test public void onlyBoundedLocalActionsRoundTrip()throws Exception{
        PadLibrary library=new PadLibrary(prefs,a,false);
        PadLayout p=new PadLayout("sample");
        Button action=new Button("run",Kind.REPEAT,500,500,new Step(17,67),new Step(18,9));
        p.buttons.add(action);
        String data=p.encode();
        assertEquals(data,decode(data,library.keys).encode());
        for(String invalid:new String[]{data.replace(",2,",",3,"),data.replace("500","1001"),data.replace("REPEAT","SCRIPT"),
                data.replace("17,67","0,67"),data.replace("17,67","67,17"),data.replace("17,67","17,17"),
                data.replace("80,80","0,0"),data.replace("80,80","80,10001"),data+"[]","[",data.replace("run","\\u0000")})
            reject(library,invalid);
        action.steps.clear();
        for(int i=0;i<4;i++)action.steps.add(new Step(new int[]{67},10000,10000));
        reject(library,p.encode());
        for(int i=0;i<MAX_BUTTONS;i++)p.buttons.add(new Button("x",Kind.INPUT,50,50));
        action.steps.clear();action.steps.add(new Step(65));
        reject(library,p.encode());
        assertEquals(3,library.profiles.size());
        assertTrue(prefs.getAll().isEmpty());
    }
    private void reject(PadLibrary library,String data){
        try{decode(data,library.keys);fail(data.substring(0,Math.min(120,data.length())));}
        catch(IOException expected){}
    }
}
