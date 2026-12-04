package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.util.BcdUtils;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.netty.buffer.ByteBuf;

import java.time.LocalDateTime;

/**
 * 主动安全报警附加信息的公共部分。四种报警的头尾结构一样：
 * <pre>
 * 报警 ID DWORD | 标志状态 BYTE | [报警类型 BYTE] | [报警级别 BYTE] | ……各自的字段…… |
 * 车速 BYTE | 高程 WORD | 纬度 DWORD | 经度 DWORD | 日期时间 BCD[6] | 车辆状态 WORD | 报警标识号 | ……各自的尾部……
 * </pre>
 * ADAS（0x64）、DSM（0x65）有类型和级别；盲区（0x67）有类型没有级别；胎压（0x66）两个都没有，
 * 报警类型在后面的每个轮胎里。
 * <p>
 * 报警里自带了一份位置和时间：附件（报警前后几秒的视频）对应的是报警发生的那一刻，
 * 不是这条 0x0200 上报的时刻，两者可能差好几秒。
 */
public abstract class SafetyAlarm implements Location.Extra {

    public static final int FLAG_NONE = 0;
    public static final int FLAG_START = 1;
    public static final int FLAG_END = 2;

    protected long alarmId;
    protected int flag;
    protected int type;
    protected int level;
    protected int speed;
    protected int altitude;
    protected double lat;
    protected double lng;
    protected LocalDateTime time;
    protected int vehicleStatus;
    protected AlarmMark mark;

    protected abstract void decodeDetail(ByteBuf b);

    protected abstract void encodeDetail(ByteBuf out);

    /**
     * 报警类型的中文名，平台展示和日志用
     */
    public abstract String typeName();

    /**
     * 外设 ID：0x64 ADAS、0x65 DSM、0x66 胎压、0x67 盲区。附件文件名、通道号里都会用到
     */
    public abstract int peripheralId();

    protected boolean hasType() {
        return true;
    }

    protected boolean hasLevel() {
        return true;
    }

    /**
     * 报警标识号后面还有内容的（胎压的轮胎列表），在这里解析
     */
    protected void decodeTail(ByteBuf b) {
    }

    protected void encodeTail(ByteBuf out) {
    }

    /**
     * 报警标识号是苏标（16 字节）还是粤标（39 字节）：默认按剩余长度判断，尾部还有内容的子类自己判断
     */
    protected Dialect detectDialect(ByteBuf b) {
        Dialect d = Dialect.ofMarkLength(b.readableBytes());
        return d != null ? d : Dialect.JIANGSU;
    }

    protected <T extends SafetyAlarm> T decodeFrom(ByteBuf b) {
        alarmId = b.readUnsignedInt();
        flag = b.readUnsignedByte();
        if (hasType()) {
            type = b.readUnsignedByte();
        }
        if (hasLevel()) {
            level = b.readUnsignedByte();
        }
        decodeDetail(b);
        speed = b.readUnsignedByte();
        altitude = b.readUnsignedShort();
        lat = b.readUnsignedInt() / 1_000_000.0;
        lng = b.readUnsignedInt() / 1_000_000.0;
        time = BcdUtils.readBcdTime(b);
        vehicleStatus = b.readUnsignedShort();
        mark = AlarmMark.decode(b, detectDialect(b));
        decodeTail(b);
        @SuppressWarnings("unchecked")
        T self = (T) this;
        return self;
    }

    @Override
    public void encode(ByteBuf out) {
        out.writeInt((int) alarmId);
        out.writeByte(flag);
        if (hasType()) {
            out.writeByte(type);
        }
        if (hasLevel()) {
            out.writeByte(level);
        }
        encodeDetail(out);
        out.writeByte(speed);
        out.writeShort(altitude);
        out.writeInt((int) Math.round(lat * 1_000_000));
        out.writeInt((int) Math.round(lng * 1_000_000));
        BcdUtils.writeBcdTime(out, time);
        out.writeShort(vehicleStatus);
        mark.encode(out);
        encodeTail(out);
    }

    @SuppressWarnings("unchecked")
    public <T extends SafetyAlarm> T base(long alarmId, int flag, int type, int level, int speed,
                                          double lat, double lng, LocalDateTime time, AlarmMark mark) {
        this.alarmId = alarmId;
        this.flag = flag;
        this.type = type;
        this.level = level;
        this.speed = speed;
        this.lat = lat;
        this.lng = lng;
        this.time = time;
        this.mark = mark;
        return (T) this;
    }

    public long getAlarmId() {
        return alarmId;
    }

    public int getFlag() {
        return flag;
    }

    public int getType() {
        return type;
    }

    public int getLevel() {
        return level;
    }

    public int getSpeed() {
        return speed;
    }

    public int getAltitude() {
        return altitude;
    }

    public double getLat() {
        return lat;
    }

    public double getLng() {
        return lng;
    }

    public LocalDateTime getTime() {
        return time;
    }

    public int getVehicleStatus() {
        return vehicleStatus;
    }

    public AlarmMark getMark() {
        return mark;
    }

    protected String baseString() {
        return "id=" + alarmId + ", " + typeName() + "(0x" + Integer.toHexString(type) + "), 级别" + level
                + ", flag=" + flag + ", speed=" + speed + ", time=" + time + ", mark=" + mark;
    }
}
