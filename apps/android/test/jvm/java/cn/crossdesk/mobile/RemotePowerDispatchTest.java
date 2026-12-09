package cn.crossdesk.mobile;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 远程电源回执的分发回归：走 NativeSession 实际使用的 ControlDataDispatch 入口，
 * 事件结构与桌面端 RemoteAction::ToJson 一致。用状态机替身验证，不触发任何真实关机/重启。
 */
public class RemotePowerDispatchTest {
    private static JSONObject receipt(long id, boolean accepted, String reason) throws Exception {
        return new JSONObject("{\"type\":23,\"power_status\":{\"request_id\":" + id
                + ",\"accepted\":" + accepted + ",\"reason\":\"" + reason + "\"}}");
    }

    private static int dispatch(JSONObject event, RemotePowerControl control) {
        return ControlDataDispatch.dispatch(event, control, new RemotePrivacyScreen(), 1100);
    }

    @Test public void windowsPowerStatusReachesStateMachine() throws Exception {
        RemotePowerControl control = new RemotePowerControl();
        control.setSupported(true);
        long id = control.begin(true, 1000);
        assertTrue(id > 0);

        assertEquals("23 回执必须进入电源处理", ControlDataDispatch.POWER_CHANGED,
                dispatch(receipt(id, true, ""), control));
        assertTrue(control.feedback().contains("处理期间"));
        // accepted 只是中间态：仍在等待，不能开始新请求。
        assertEquals(-1, control.begin(true, 1100));

        assertEquals(ControlDataDispatch.POWER_CHANGED,
                dispatch(receipt(id, false, "system_rejected"), control));
        assertTrue(control.feedback().contains("system_rejected"));
        assertTrue("最终回执应结束等待", control.begin(true, 1200) > 0);
    }

    @Test public void legacyType19IsNotTreatedAsPowerStatus() throws Exception {
        RemotePowerControl control = new RemotePowerControl();
        control.setSupported(true);
        long id = control.begin(true, 1000);
        String waiting = control.feedback();

        JSONObject old = new JSONObject("{\"type\":19,\"power_status\":{\"request_id\":" + id
                + ",\"accepted\":false,\"reason\":\"disabled\"}}");
        assertEquals("19 是 fork 的麦克风状态，不能当电源回执", ControlDataDispatch.NOT_HANDLED,
                dispatch(old, control));
        assertEquals(waiting, control.feedback());
        assertEquals("电源请求仍在等待", -1, control.begin(true, 1100));
    }
}
