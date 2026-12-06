package cn.crossdesk.mobile;

import org.json.JSONObject;

/**
 * 远程电源请求的待确认状态；所有访问都属于主线程。
 * 主机回执分两阶段：accepted 只表示已接收并进入处理，最终失败或连接断开前都不能结束等待。
 */
final class RemotePowerControl {
    // 与 libs/wire/include/remote_action.h 的 ControlType 对齐；fork 的 18/19 已用于麦克风，电源顺延到 20/21。
    static final int TYPE_POWER_STATUS = 21;
    private static final long TIMEOUT_MS = 15000;
    private volatile boolean supported;
    private volatile boolean pending;
    private long nextRequestId = 1, requestId, requestedAt;
    private volatile String feedback = "";

    /** 处理控制数据事件；返回 true 表示识别为电源回执且状态有变化。 */
    static boolean receiveEvent(JSONObject event, RemotePowerControl control, long now) {
        if (event.optInt("type", -1) != TYPE_POWER_STATUS) return false;
        // 迟到的回执不会匹配当前请求，避免覆盖新的操作。
        JSONObject status = event.optJSONObject("power_status");
        return status != null && control.receive(status.optLong("request_id", 0),
                status.optBoolean("accepted", false), status.optString("reason", ""), now);
    }

    void setSupported(boolean value) {
        supported = value;
        if (!value) finish("");
    }

    boolean supported() { return supported; }

    long begin(boolean reboot, long now) {
        if (!supported || pending) return -1;
        pending = true;
        requestedAt = now;
        requestId = nextRequestId++;
        feedback = L10n.tr("已发送电源请求，等待电脑确认…");
        return requestId;
    }

    void failed(long id) {
        if (!pending || requestId != id) return;
        finish(L10n.tr("电源指令发送失败，请重试"));
    }

    /** 返回 true 表示状态有变化，界面应展示最新反馈。 */
    boolean receive(long id, boolean accepted, String reason, long now) {
        if (!pending || id != requestId) return false;
        if (accepted) {
            // 仅确认主机已接收并进入处理；不声称关机/重启已成功，后续失败回执仍可能到达。
            requestedAt = now;
            feedback = L10n.tr("电脑已接收请求，处理期间连接可能中断");
        } else {
            finish(reason(reason));
        }
        return true;
    }

    boolean tick(long now) {
        if (!pending || now - requestedAt < TIMEOUT_MS) return false;
        finish(L10n.tr("电源请求超时，未确认电脑是否执行"));
        return true;
    }

    String feedback() { return feedback; }

    private void finish(String value) {
        pending = false;
        feedback = value;
    }

    private static String reason(String code) {
        if ("disabled".equals(code)) return L10n.tr("电脑未允许远程电源操作");
        if ("unauthorized".equals(code)) return L10n.tr("连接未获授权");
        return L10n.format("电脑拒绝或无法执行电源请求（{0}）",
                code.isEmpty() ? "unknown" : code);
    }
}
