package io.github.xiaowuiot.protocol.gb28181.cascade;

import java.time.LocalDateTime;

/**
 * 发给上级的一条移动位置（NOTIFY / MobilePosition 的正文）。
 */
public final class PositionEntry {

    /** 通道（或设备）编码，写进 DeviceID */
    public final String deviceId;
    /** 定位时间，按协议时区的本地时间 */
    public final LocalDateTime time;
    public final double longitude;
    public final double latitude;
    /** km/h */
    public final double speed;
    /** 方向，正北为 0 顺时针，度 */
    public final double direction;
    /** 海拔，米 */
    public final double altitude;

    public PositionEntry(String deviceId, LocalDateTime time, double longitude, double latitude, double speed,
                         double direction, double altitude) {
        if (deviceId == null || deviceId.isEmpty()) {
            throw new IllegalArgumentException("deviceId");
        }
        this.deviceId = deviceId;
        this.time = time;
        this.longitude = longitude;
        this.latitude = latitude;
        this.speed = speed;
        this.direction = direction;
        this.altitude = altitude;
    }

    @Override
    public String toString() {
        return deviceId + " " + longitude + "," + latitude;
    }
}
