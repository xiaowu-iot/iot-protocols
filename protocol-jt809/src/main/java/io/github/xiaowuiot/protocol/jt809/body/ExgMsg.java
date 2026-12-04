package io.github.xiaowuiot.protocol.jt809.body;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;

import java.time.LocalDateTime;

/**
 * 主链路动态信息交换消息 0x1200。
 * <pre>车牌号 OCTET[21]（GBK）| 车牌颜色 BYTE | 子业务类型 UINT16 | 后续数据长度 UINT32 | 子业务数据体</pre>
 * 子业务：0x1201 上传车辆注册信息，0x1202 实时上传车辆定位信息，0x1203 车辆定位信息自动补报。信封格式见 {@link VehicleMsg}
 * <p>
 * 注意 809 里车辆用"车牌号 + 车牌颜色"标识，<b>不是终端手机号</b>：上级平台不关心车上装的是哪个终端。
 */
public class ExgMsg extends VehicleMsg {

    public static final int REGISTER = 0x1201;
    public static final int REAL_LOCATION = 0x1202;
    public static final int HISTORY_LOCATION = 0x1203;

    public ExgMsg(String plate, int plateColor, int subType, Object data) {
        super(plate, plateColor, subType, data);
    }

    public static ExgMsg decode(ByteBuf b) {
        String plate = ByteBufUtils.readString(b, 21, ByteBufUtils.GBK);
        int color = b.readUnsignedByte();
        int sub = b.readUnsignedShort();
        return new ExgMsg(plate, color, sub, decodeData(sub, b));
    }

    /**
     * 车辆定位信息 GNSS_DATA，36 字节。
     * <pre>
     * 加密标识 BYTE | 日 BYTE | 月 BYTE | 年 UINT16 | 时 BYTE | 分 BYTE | 秒 BYTE
     * | 经度 UINT32（10⁻⁶ 度）| 纬度 UINT32 | 速度 UINT16（km/h）| 行驶记录速度 UINT16
     * | 车辆当前总里程 UINT32（km）| 方向 UINT16 | 海拔 UINT16（m）| 车辆状态 UINT32 | 报警状态 UINT32
     * </pre>
     * 和 808 的 0x0200 对比：时间不是 BCD，而是二进制的年月日（年是 2 字节）；先经度后纬度；速度是整数 km/h；
     * 里程是整数 km。808 转 809 时这些都要换算，是最容易出错的地方。
     */
    public static final class GnssData {
        public final int encrypt;
        public final LocalDateTime time;
        public final double lng;
        public final double lat;
        public final int speed;
        public final int recorderSpeed;
        public final long mileageKm;
        public final int direction;
        public final int altitude;
        public final long status;
        public final long alarm;

        public GnssData(int encrypt, LocalDateTime time, double lng, double lat, int speed, int recorderSpeed,
                        long mileageKm, int direction, int altitude, long status, long alarm) {
            this.encrypt = encrypt;
            this.time = time;
            this.lng = lng;
            this.lat = lat;
            this.speed = speed;
            this.recorderSpeed = recorderSpeed;
            this.mileageKm = mileageKm;
            this.direction = direction;
            this.altitude = altitude;
            this.status = status;
            this.alarm = alarm;
        }

        public static GnssData decode(ByteBuf b) {
            int encrypt = b.readUnsignedByte();
            int day = b.readUnsignedByte();
            int month = b.readUnsignedByte();
            int year = b.readUnsignedShort();
            int hour = b.readUnsignedByte();
            int minute = b.readUnsignedByte();
            int second = b.readUnsignedByte();
            double lng = b.readUnsignedInt() / 1_000_000.0;
            double lat = b.readUnsignedInt() / 1_000_000.0;
            return new GnssData(encrypt, LocalDateTime.of(year, month, day, hour, minute, second), lng, lat,
                    b.readUnsignedShort(), b.readUnsignedShort(), b.readUnsignedInt(), b.readUnsignedShort(),
                    b.readUnsignedShort(), b.readUnsignedInt(), b.readUnsignedInt());
        }

        public void encode(ByteBuf out) {
            out.writeByte(encrypt);
            out.writeByte(time.getDayOfMonth()).writeByte(time.getMonthValue()).writeShort(time.getYear());
            out.writeByte(time.getHour()).writeByte(time.getMinute()).writeByte(time.getSecond());
            out.writeInt((int) Math.round(lng * 1_000_000));
            out.writeInt((int) Math.round(lat * 1_000_000));
            out.writeShort(speed).writeShort(recorderSpeed);
            out.writeInt((int) mileageKm);
            out.writeShort(direction).writeShort(altitude);
            out.writeInt((int) status).writeInt((int) alarm);
        }

        @Override
        public String toString() {
            return "GnssData{" + time + ", lng=" + lng + ", lat=" + lat + ", speed=" + speed + ", dir=" + direction
                    + ", mileage=" + mileageKm + "km, alarm=" + alarm + '}';
        }
    }
}
