package io.github.xiaowuiot.protocol.gb28181.manscdp;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;

/**
 * 移动设备位置通知（Notify / MobilePosition）。DeviceID 可能是设备编码，也可能是通道编码。
 */
public final class MobilePosition {

    public final String deviceId;
    /** 设备上报的时间（标准里是本地时间、没有时区），解析不了为 null */
    public final LocalDateTime time;
    public final String timeText;
    public final double longitude;
    public final double latitude;
    /** km/h，没报为 null */
    public final Double speed;
    /** 方向，正北为 0 顺时针，度 */
    public final Double direction;
    /** 海拔，米 */
    public final Double altitude;

    private MobilePosition(MansMessage m) {
        XmlNode r = m.root();
        this.deviceId = m.deviceId();
        this.timeText = r.childText("Time");
        this.time = parseTime(timeText);
        Double lng = r.childDouble("Longitude");
        Double lat = r.childDouble("Latitude");
        if (lng == null || lat == null) {
            throw new ManscdpException("位置通知缺少经纬度：" + deviceId);
        }
        this.longitude = lng;
        this.latitude = lat;
        this.speed = r.childDouble("Speed");
        this.direction = r.childDouble("Direction");
        this.altitude = r.childDouble("Altitude");
    }

    public static MobilePosition of(MansMessage m) {
        return new MobilePosition(m);
    }

    /** 2016-07-01T12:00:00 或带毫秒、带空格分隔的写法都认 */
    static LocalDateTime parseTime(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim().replace(' ', 'T');
        try {
            return LocalDateTime.parse(t);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
