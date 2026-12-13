package cn.crossdesk.mobile;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

import static cn.crossdesk.mobile.PadLayout.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PadInputTest {
    private final List<Integer> events=new ArrayList<>();
    private boolean connected=true;
    private final PadInput input=new PadInput((code,down)->events.add(down?code:-code),codes->connected,()->{});
    private static void main(Runnable action){InstrumentationRegistry.getInstrumentation().runOnMainSync(action);}

    @Test public void modifiersAndStickBindingsAreReleasedByLastOwner(){
        main(()->{
            input.press("a",17,16,65);input.press("b",17,66);
            input.up("a");input.up("b");input.up("b");
            assertEquals(List.of(17,16,65,66,-65,-16,-66,-17),events);
            events.clear();
            input.press("stick",87,65);input.press("stick",87,68);
            input.press("shortcut",68);input.up("stick");input.release();input.release();
            assertEquals(List.of(87,65,68,-65,-87,-68),events);
        });
    }
    @Test public void stopRepeatAndDisconnectCancelPendingWork()throws Exception{
        Button hold=new Button("repeat",Kind.REPEAT,300,100,new Step(17,67));
        Button once=new Button("once",Kind.ONCE,250,300,new Step(new int[]{27},35,70),new Step(18,9));
        main(()->{
            input.start(hold);input.lift(hold);assertNull(input.running);
            input.start(once);input.start(once);assertNull(input.running);
            input.start(once);input.lift(once);assertSame(once,input.running);
            connected=false;
        });
        CountDownLatch elapsed=new CountDownLatch(1);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(elapsed::countDown,250);
        assertTrue(elapsed.await(3,TimeUnit.SECONDS));
        main(()->{
            connected=true;assertNull(input.running);
            assertEquals(List.of(17,67,-67,-17,27,-27,27,-27),events);
        });
    }
    @Test public void completesOnceInOrderAndCanCancelDuringWait()throws Exception{
        Button once=new Button("once",Kind.ONCE,250,300,new Step(new int[]{17,67},40,40),new Step(18,9));
        CountDownLatch done=new CountDownLatch(1);
        main(()->{
            input.start(once);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(done::countDown,500);
        });
        assertTrue(done.await(3,TimeUnit.SECONDS));
        main(()->{
            assertNull(input.running);
            assertEquals(List.of(17,67,-67,-17,18,9,-9,-18),events);
        });
        CountDownLatch waiting=new CountDownLatch(1);
        main(()->{
            events.clear();
            once.steps.set(0,new Step(new int[]{17,67},40,250));
            input.start(once);
            var handler=new android.os.Handler(android.os.Looper.getMainLooper());
            handler.postDelayed(input::stop,100);
            handler.postDelayed(waiting::countDown,400);
        });
        assertTrue(waiting.await(3,TimeUnit.SECONDS));
        main(()->assertEquals(List.of(17,67,-67,-17),events));
    }
    @Test public void rejectsOversizedAndMalformedUtf8BeforeParsing()throws Exception{
        for(byte[] bytes:new byte[][]{new byte[MAX_BYTES+1],new byte[]{(byte)0xc0,(byte)0x80}}){
            try{PadDocument.read(new ByteArrayInputStream(bytes),java.util.Collections.emptyMap());fail();}
            catch(IOException expected){}
        }
    }
}
