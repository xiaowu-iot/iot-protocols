package io.github.xiaowuiot.protocol.jt809.body;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;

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

    // 从链路动态信息交换 0x9200 的子业务（上级平台 → 下级平台），数据体以标准原文为准
    /** 交换车辆定位信息：GNSS_DATA */
    public static final int DOWN_CAR_LOCATION = 0x9202;
    /** 车辆定位信息交换补发：个数 BYTE | GNSS_DATA × 个数 */
    public static final int DOWN_HISTORY_LOCATION = 0x9203;
    /** 交换车辆静态信息：和 0x1601 一样的"键:=值;"文本 */
    public static final int DOWN_CAR_INFO = 0x9204;
    /** 启动车辆定位信息交换请求：原因 BYTE（不解析，保留原始字节） */
    public static final int DOWN_RETURN_STARTUP = 0x9205;
    /** 结束车辆定位信息交换请求：原因 BYTE（不解析，保留原始字节） */
    public static final int DOWN_RETURN_END = 0x9206;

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
     * 解析从链路动态信息交换 0x9200：信封和 0x1200 一样，另外解析 0x9202 定位、0x9203 补发、0x9204 静态信息这几个子业务，
     * 其他子业务保留原始字节。
     * <p>
     * 这几个子业务没有放进 {@link VehicleMsg} 的公共登记表：已有的使用方按"0x9200 的子业务是原始字节"自己解析，改了会影响它们
     */
    public static ExgMsg decodeDown(ByteBuf b) {
        String plate = ByteBufUtils.readString(b, 21, ByteBufUtils.GBK);
        int color = b.readUnsignedByte();
        int sub = b.readUnsignedShort();
        int len = (int) b.readUnsignedInt();
        ByteBuf d = b.readSlice(len);
        Object data;
        switch (sub) {
            case DOWN_CAR_LOCATION:
                data = GnssData.decode(d);
                break;
            case DOWN_HISTORY_LOCATION:
                data = VehicleBodies.HistoryLocations.decode(d);
                break;
            case DOWN_CAR_INFO:
                data = VehicleBodies.StaticInfo.decode(d);
                break;
            default:
                data = ByteBufUtil.getBytes(d);
        }
        return new ExgMsg(plate, color, sub, data);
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
