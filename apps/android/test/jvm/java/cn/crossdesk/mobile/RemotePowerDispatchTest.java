package cn.crossdesk.mobile;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 远程电源回执的 Android 分发回归：事件编号必须与桌面端序列化一致。
 * 用状态机替身验证分发结果，不触发任何真实关机/重启。
 */
public class RemotePowerDispatchTest {
    // 字段与 Windows RemoteAction::ToJson 的 power_status 输出一致。
    private static JSONObject receipt(long id, boolean accepted, String reason) throws Exception {
        return new JSONObject("{\"type\":21,\"power_status\":{\"request_id\":" + id
                + ",\"accepted\":" + accepted + ",\"reason\":\"" + reason + "\"}}");
    }

    @Test public void windowsPowerStatusReachesStateMachine() throws Exception {
        RemotePowerControl control = new RemotePowerControl();
        control.setSupported(true);
        long id = control.begin(true, 1000);
        assertTrue(id > 0);

        assertTrue("21 回执必须进入电源处理",
                RemotePowerControl.receiveEvent(receipt(id, true, ""), control, 1100));
        assertTrue(control.feedback().contains("处理期间"));
        // accepted 只是中间态：仍在等待，不能开始新请求。
        assertEquals(-1, control.begin(true, 1100));

        assertTrue(RemotePowerControl.receiveEvent(receipt(id, false, "system_rejected"), control, 1200));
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
        assertFalse("19 是 fork 的麦克风状态，不能当电源回执",
                RemotePowerControl.receiveEvent(old, control, 1100));
        assertEquals(waiting, control.feedback());
        assertEquals("电源请求仍在等待", -1, control.begin(true, 1100));
    }
}
