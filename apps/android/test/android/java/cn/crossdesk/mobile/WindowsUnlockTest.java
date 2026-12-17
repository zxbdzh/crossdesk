package cn.crossdesk.mobile;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.assertEquals;

/** Runs the shipped native unlock implementation with throwaway host identities. */
@RunWith(AndroidJUnit4.class)
public class WindowsUnlockTest {
    static {
        System.loadLibrary("crossdesk_android");
        System.loadLibrary("windows_unlock_test");
    }
    private static native String runScenario(int scenario);
    @Test public void pairedHostCanOfferUnlock() { assertEquals("", runScenario(0)); }
    @Test public void otherHostCannotRequestPassword() { assertEquals("", runScenario(1)); }
    @Test public void unpairedHostCannotRequestPassword() { assertEquals("", runScenario(2)); }
    @Test public void oldSessionOfferIsRejectedAfterReconnect() { assertEquals("", runScenario(3)); }
    @Test public void submissionAndCiphertextAreBoundToSession() { assertEquals("", runScenario(4)); }
    @Test public void reconnectKeepsSavedAccountTarget() { assertEquals("", runScenario(5)); }
    @Test public void missingBindingAndOldProtocolAreRejected() { assertEquals("", runScenario(6)); }
}
