package cn.crossdesk.mobile;

import android.view.Surface;

/** 手势测试需要真实的会话能力判断，但不建立网络连接。 */
class GestureSession implements RemoteVideoView.Session {
    @Override public boolean supportsNativeTouch() { return false; }
    @Override public boolean supportsRelativeMouse() { return false; }
    @Override public void pointer(float x, float y, int flag, int wheel) { }
    @Override public void touch(float[] points) { }
    @Override public void surface(Surface surface) { }
}
