package io.github.xiaowuiot.protocol.gb28181.manscdp;

/**
 * 设备信息查询应答。
 */
public final class DeviceInfo {

    public final String deviceId;
    public final String deviceName;
    public final String result;
    public final String manufacturer;
    public final String model;
    public final String firmware;
    /** 视频输入通道数 */
    public final Integer channel;

    private DeviceInfo(MansMessage m) {
        XmlNode r = m.root();
        this.deviceId = m.deviceId();
        this.deviceName = r.childText("DeviceName");
        this.result = r.childText("Result");
        this.manufacturer = r.childText("Manufacturer");
        this.model = r.childText("Model");
        this.firmware = r.childText("Firmware");
        this.channel = r.childInt("Channel");
    }

    public static DeviceInfo of(MansMessage m) {
        return new DeviceInfo(m);
    }

    public boolean ok() {
        return result == null || result.equalsIgnoreCase("OK");
    }
}
