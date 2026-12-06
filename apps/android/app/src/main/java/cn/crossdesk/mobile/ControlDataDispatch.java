package cn.crossdesk.mobile;

import org.json.JSONObject;

/**
 * 控制数据事件的路由。NativeSession 与回归测试共用这一入口，回执编号只在 dispatch 里判断，
 * 避免测试另写一套分流条件而漏掉 NativeSession 的真实缺陷。
 * 返回路由结果，UI 副作用由调用方按结果触发。
 */
final class ControlDataDispatch {
    static final int NOT_HANDLED = 0;
    // 电源回执且状态有变化，调用方需要刷新反馈。
    static final int POWER_CHANGED = 1;
    static final int PRIVACY = 2;
    static final int SERVICE = 3;

    static int dispatch(JSONObject event, RemotePowerControl power, RemotePrivacyScreen privacy, long now) {
        if (event.optInt("type", -1) == RemotePowerControl.TYPE_POWER_STATUS) {
            // 迟到的回执不会匹配当前请求，避免覆盖新的操作。
            JSONObject status = event.optJSONObject("power_status");
            return status != null && power.receive(status.optLong("request_id", 0),
                    status.optBoolean("accepted", false), status.optString("reason", ""), now)
                    ? POWER_CHANGED : NOT_HANDLED;
        }
        int type = event.optInt("type", -1);
        if (type == 10) {
            if (privacy != null) privacy.receive(event, now);
            return PRIVACY;
        }
        if (type == 5) {
            JSONObject service = event.optJSONObject("service_status");
            if (privacy != null)
                privacy.setInteractiveStage(service == null ? "" : service.optString("interactive_stage", ""));
            return SERVICE;
        }
        return NOT_HANDLED;
    }
}
