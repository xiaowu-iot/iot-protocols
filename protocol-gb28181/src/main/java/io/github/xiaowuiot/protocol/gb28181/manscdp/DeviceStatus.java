package io.github.xiaowuiot.protocol.gb28181.manscdp;

/**
 * 设备状态查询应答。
 */
public final class DeviceStatus {

    public final String deviceId;
    public final String result;
    /** ONLINE / OFFLINE */
    public final String online;
    /** OK / ERROR */
    public final String status;
    public final String reason;
    /** ON / OFF */
    public final String encode;
    public final String record;
    public final String deviceTime;

    private DeviceStatus(MansMessage m) {
        XmlNode r = m.root();
        this.deviceId = m.deviceId();
        this.result = r.childText("Result");
        this.online = r.childText("Online");
        this.status = r.childText("Status");
        this.reason = r.childText("Reason");
        this.encode = r.childText("Encode");
        this.record = r.childText("Record");
        this.deviceTime = r.childText("DeviceTime");
    }

    public static DeviceStatus of(MansMessage m) {
        return new DeviceStatus(m);
    }
}
