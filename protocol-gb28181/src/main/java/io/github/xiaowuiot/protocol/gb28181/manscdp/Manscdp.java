package io.github.xiaowuiot.protocol.gb28181.manscdp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * MANSCDP 常量和平台下发消息的构造。
 */
public final class Manscdp {

    public static final String QUERY = "Query";
    public static final String CONTROL = "Control";
    public static final String RESPONSE = "Response";
    public static final String NOTIFY = "Notify";

    public static final String KEEPALIVE = "Keepalive";
    public static final String CATALOG = "Catalog";
    public static final String DEVICE_INFO = "DeviceInfo";
    public static final String DEVICE_STATUS = "DeviceStatus";
    public static final String DEVICE_CONTROL = "DeviceControl";
    public static final String MOBILE_POSITION = "MobilePosition";
    public static final String ALARM = "Alarm";
    public static final String RECORD_INFO = "RecordInfo";
    public static final String MEDIA_STATUS = "MediaStatus";
    public static final String BROADCAST = "Broadcast";

    private Manscdp() {
    }

    /** {@code <Query><CmdType/><SN/><DeviceID/>...</Query>} */
    public static XmlNode query(String cmdType, long sn, String deviceId, XmlNode... extra) {
        return message(QUERY, cmdType, sn, deviceId, extra);
    }

    public static XmlNode catalogQuery(long sn, String deviceId) {
        return query(CATALOG, sn, deviceId);
    }

    public static XmlNode deviceInfoQuery(long sn, String deviceId) {
        return query(DEVICE_INFO, sn, deviceId);
    }

    public static XmlNode deviceStatusQuery(long sn, String deviceId) {
        return query(DEVICE_STATUS, sn, deviceId);
    }

    /**
     * 移动设备位置订阅的正文（SUBSCRIBE，Event: presence）。
     *
     * @param interval 上报间隔，秒
     */
    public static XmlNode mobilePositionSubscribe(long sn, String deviceId, int interval) {
        return query(MOBILE_POSITION, sn, deviceId, XmlNode.text("Interval", interval));
    }

    /** 云台控制：{@code <Control><CmdType>DeviceControl</CmdType>...<PTZCmd>A50F...</PTZCmd></Control>} */
    public static XmlNode ptzControl(long sn, String channelId, PtzCmd cmd) {
        return message(CONTROL, DEVICE_CONTROL, sn, channelId, XmlNode.text("PTZCmd", cmd.hex()),
                XmlNode.of("Info", XmlNode.text("ControlPriority", 5)));
    }

    /** 应答（模拟设备、测试用）。 */
    public static XmlNode response(String cmdType, long sn, String deviceId, XmlNode... extra) {
        return message(RESPONSE, cmdType, sn, deviceId, extra);
    }

    /** 通知（模拟设备、测试用）。 */
    public static XmlNode notify(String cmdType, long sn, String deviceId, XmlNode... extra) {
        return message(NOTIFY, cmdType, sn, deviceId, extra);
    }

    public static XmlNode message(String rootType, String cmdType, long sn, String deviceId, XmlNode... extra) {
        List<XmlNode> children = new ArrayList<>();
        children.add(XmlNode.text("CmdType", cmdType));
        children.add(XmlNode.text("SN", sn));
        children.add(XmlNode.text("DeviceID", deviceId));
        children.addAll(Arrays.asList(extra));
        return XmlNode.of(rootType, children.toArray(new XmlNode[0]));
    }
}
