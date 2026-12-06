package cn.crossdesk.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

/** 远程电源回执状态机；纯 JVM 测试，不连接设备。 */
public class RemotePowerControlTest {
    @Test public void acceptedKeepsWaitingAndSurfacesFinalFailure() {
        RemotePowerControl control = new RemotePowerControl();
        control.setSupported(true);
        long id = control.begin(true, 1000);
        assertTrue(id > 0);
        assertTrue(control.receive(id, true, "", 1100));
        assertTrue("accepted 不是最终结果", control.feedback().contains("处理期间"));
        // 主机随后拒绝执行时仍须提示最终失败，而不是停留在“已接收”。
        assertTrue(control.receive(id, false, "system_rejected", 1200));
        assertNotEquals("电脑已接收请求，处理期间连接可能中断", control.feedback());
        assertTrue(control.feedback().contains("system_rejected"));
    }

    @Test public void acceptedStillTimesOutWithoutFinalResult() {
        RemotePowerControl control = new RemotePowerControl();
        control.setSupported(true);
        long id = control.begin(false, 0);
        assertTrue(control.receive(id, true, "", 0));
        assertFalse(control.tick(14999));
        assertTrue(control.tick(15000));
        assertTrue(control.feedback().contains("超时"));
    }

    @Test public void pendingRequestRejectsSecondBeginAndStaleReceipt() {
        RemotePowerControl control = new RemotePowerControl();
        control.setSupported(true);
        long id = control.begin(true, 0);
        assertEquals(-1, control.begin(true, 0));
        assertFalse(control.receive(id + 1, false, "disabled", 10));
        assertTrue(control.receive(id, false, "disabled", 10));
        assertTrue(control.feedback().contains("未允许远程电源操作"));
    }

    @Test public void capableHostInfoDoesNotClearAcceptedPending() {
        RemotePowerControl control = new RemotePowerControl();
        control.setSupported(true);
        long id = control.begin(true, 0);
        assertTrue(control.receive(id, true, "", 10));
        // 能力重发（仍支持）不能清掉已接受、仍在等待最终结果的请求。
        control.setSupported(true);
        assertTrue(control.receive(id, false, "system_rejected", 20));
        assertTrue(control.feedback().contains("system_rejected"));
    }

    @Test public void sendFailureAndUnsupportedAreReported() {
        RemotePowerControl control = new RemotePowerControl();
        assertEquals(-1, control.begin(true, 0));
        control.setSupported(true);
        long id = control.begin(true, 0);
        control.failed(id);
        assertTrue(control.feedback().contains("发送失败"));
        // 重新声明为不支持时必须清掉待确认状态，避免旧提示残留。
        control.begin(true, 0);
        control.setSupported(false);
        assertEquals("", control.feedback());
        assertEquals(-1, control.begin(true, 0));
    }
}
