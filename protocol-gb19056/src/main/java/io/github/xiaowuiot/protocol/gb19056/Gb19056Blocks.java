package io.github.xiaowuiot.protocol.gb19056;

import io.github.xiaowuiot.protocol.codec.util.BcdUtils;
import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 各命令字的数据块解析（GB/T 19056-2012）。
 * <p>
 * 08H~15H 返回的是"单位数据块"的列表，每个单位数据块定长：
 * <pre>
 * 08H 行驶速度记录   126 字节：开始时间 BCD[6] | 60 秒 × (速度 BYTE km/h, 状态信号 BYTE)
 * 09H 位置信息记录   666 字节：开始时间 BCD[6] | 60 分钟 × (经度 DWORD, 纬度 DWORD, 高程 WORD, 平均速度 BYTE)
 * 10H 事故疑点记录   234 字节：结束时间 BCD[6] | 驾驶证号 [18] | 100 × 0.2 秒 (速度 BYTE, 状态 BYTE) | 位置 [10]
 * 11H 超时驾驶记录    50 字节：驾驶证号 [18] | 开始时间 BCD[6] | 结束时间 BCD[6] | 开始位置 [10] | 结束位置 [10]
 * 12H 驾驶人身份记录  25 字节：时间 BCD[6] | 驾驶证号 [18] | 事件类型 BYTE（1 登录 2 退出）
 * 13H 外部供电记录     7 字节：时间 BCD[6] | 事件类型 BYTE（1 通电 2 断电）
 * 14H 参数修改记录     7 字节：时间 BCD[6] | 修改项（命令字）BYTE
 * 15H 速度状态日志   133 字节：速度状态 BYTE（1 正常 2 异常）| 开始时间 BCD[6] | 结束时间 BCD[6]
 *                              | 60 秒 × (记录速度 BYTE, 参考速度 BYTE)
 * </pre>
 * 位置里的经纬度单位是万分之一分（0.0001′），不是 808 里的百万分之一度，换算成度要除以 600000；
 * 无效位置填 0x7FFFFFFF。
 */
public final class Gb19056Blocks {

    private static final Charset GBK = Charset.forName("GBK");
    private static final int INVALID = 0x7FFFFFFF;

    private Gb19056Blocks() {
    }

    /**
     * 按命令字解析数据块。单条信息返回 Map，记录类返回 List；不认识的命令字返回 null
     */
    public static Object parse(int cmd, byte[] data) {
        ByteBuf b = Unpooled.wrappedBuffer(data);
        switch (cmd) {
            case Gb19056.CMD_STANDARD_VERSION: {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("standardYear", "20" + BcdUtils.readBcd(b, 1));
                m.put("revision", b.readUnsignedByte());
                return m;
            }
            case Gb19056.CMD_DRIVER:
                return single("driverLicense", ascii(b, 18));
            case Gb19056.CMD_TIME:
                return single("time", time(b));
            case Gb19056.CMD_MILEAGE: {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("time", time(b));
                m.put("installTime", time(b));
                m.put("initialKm", Long.parseLong(BcdUtils.readBcd(b, 4)) / 10.0);
                m.put("totalKm", Long.parseLong(BcdUtils.readBcd(b, 4)) / 10.0);
                return m;
            }
            case Gb19056.CMD_PULSE: {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("time", time(b));
                m.put("pulsePerKm", b.readUnsignedShort());
                return m;
            }
            case Gb19056.CMD_VEHICLE: {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("vin", ascii(b, 17));
                m.put("plate", ByteBufUtils.readString(b, 12, GBK));
                m.put("plateClass", ByteBufUtils.readString(b, 12, GBK));
                return m;
            }
            case Gb19056.CMD_SIGNAL_CONFIG: {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("time", time(b));
                int n = b.readUnsignedByte();
                List<String> names = new ArrayList<>();
                for (int i = 0; i < 8 * n && b.readableBytes() >= 10; i++) {
                    names.add(ByteBufUtils.readString(b, 10, GBK));
                }
                m.put("signals", names);
                return m;
            }
            case Gb19056.CMD_UNIQUE_ID: {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ccc", ascii(b, 7));
                m.put("model", ascii(b, 16));
                m.put("productionDate", "20" + BcdUtils.readBcd(b, 3));
                m.put("serialNo", b.readUnsignedInt());
                return m;
            }
            case Gb19056.CMD_SPEED_RECORDS:
                return records(b, 126, Gb19056Blocks::speedRecord);
            case Gb19056.CMD_POSITION_RECORDS:
                return records(b, 666, Gb19056Blocks::positionRecord);
            case Gb19056.CMD_ACCIDENT_RECORDS:
                return records(b, 234, Gb19056Blocks::accidentRecord);
            case Gb19056.CMD_OVERTIME_RECORDS:
                return records(b, 50, r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("driverLicense", ascii(r, 18));
                    m.put("start", time(r));
                    m.put("end", time(r));
                    m.put("startPosition", position(r));
                    m.put("endPosition", position(r));
                    return m;
                });
            case Gb19056.CMD_DRIVER_RECORDS:
                return records(b, 25, r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("time", time(r));
                    m.put("driverLicense", ascii(r, 18));
                    int t = r.readUnsignedByte();
                    m.put("event", t == 1 ? "登录" : t == 2 ? "退出" : "未知 " + t);
                    return m;
                });
            case Gb19056.CMD_POWER_RECORDS:
                return records(b, 7, r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("time", time(r));
                    int t = r.readUnsignedByte();
                    m.put("event", t == 1 ? "通电" : t == 2 ? "断电" : "未知 " + t);
                    return m;
                });
            case Gb19056.CMD_PARAM_RECORDS:
                return records(b, 7, r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("time", time(r));
                    int item = r.readUnsignedByte();
                    m.put("item", String.format("%02XH %s", item, Gb19056.name(item)));
                    return m;
                });
            case Gb19056.CMD_SPEED_STATUS_LOGS:
                return records(b, 133, r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    int s = r.readUnsignedByte();
                    m.put("status", s == 1 ? "正常" : s == 2 ? "异常" : "未知 " + s);
                    m.put("start", time(r));
                    m.put("end", time(r));
                    List<int[]> speeds = new ArrayList<>();
                    for (int i = 0; i < 60; i++) {
                        speeds.add(new int[]{r.readUnsignedByte(), r.readUnsignedByte()});
                    }
                    m.put("speeds", speeds);
                    return m;
                });
            default:
                return null;
        }
    }

    private static Map<String, Object> speedRecord(ByteBuf r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("start", time(r));
        int[] speeds = new int[60];
        int[] status = new int[60];
        for (int i = 0; i < 60; i++) {
            speeds[i] = r.readUnsignedByte();
            status[i] = r.readUnsignedByte();
        }
        m.put("speeds", speeds);
        m.put("status", status);
        return m;
    }

    private static Map<String, Object> positionRecord(ByteBuf r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("start", time(r));
        List<Map<String, Object>> points = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            Map<String, Object> p = position(r);
            p.put("speed", (int) r.readUnsignedByte());
            points.add(p);
        }
        m.put("points", points);
        return m;
    }

    private static Map<String, Object> accidentRecord(ByteBuf r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("end", time(r));
        m.put("driverLicense", ascii(r, 18));
        int[] speeds = new int[100];
        int[] status = new int[100];
        for (int i = 0; i < 100; i++) {
            speeds[i] = r.readUnsignedByte();
            status[i] = r.readUnsignedByte();
        }
        m.put("speeds", speeds);
        m.put("status", status);
        m.put("position", position(r));
        return m;
    }

    /**
     * 位置：经度 DWORD | 纬度 DWORD（单位 0.0001′，有符号）| 高程 WORD（米，有符号）
     */
    private static Map<String, Object> position(ByteBuf r) {
        int lng = r.readInt();
        int lat = r.readInt();
        short alt = r.readShort();
        Map<String, Object> p = new LinkedHashMap<>();
        if (lng == INVALID || lat == INVALID) {
            p.put("valid", false);
        } else {
            p.put("lng", Math.round(lng / 600000.0 * 1e6) / 1e6);
            p.put("lat", Math.round(lat / 600000.0 * 1e6) / 1e6);
        }
        p.put("altitude", (int) alt);
        return p;
    }

    private interface RecordParser {
        Map<String, Object> parse(ByteBuf r);
    }

    private static List<Map<String, Object>> records(ByteBuf b, int size, RecordParser parser) {
        List<Map<String, Object>> list = new ArrayList<>();
        while (b.readableBytes() >= size) {
            list.add(parser.parse(b.readSlice(size)));
        }
        return list;
    }

    private static Map<String, Object> single(String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    private static String time(ByteBuf b) {
        LocalDateTime t = BcdUtils.readBcdTime(b);
        return t == null ? null : t.toString().replace('T', ' ');
    }

    private static String ascii(ByteBuf b, int len) {
        return ByteBufUtils.readString(b, len, StandardCharsets.US_ASCII);
    }

    // ==================== 组数据块：模拟器和测试用 ====================

    /**
     * 位置：度 → 0.0001′
     */
    public static void writePosition(ByteBuf b, double lat, double lng, int altitude) {
        b.writeInt((int) Math.round(lng * 600000));
        b.writeInt((int) Math.round(lat * 600000));
        b.writeShort(altitude);
    }

    public static byte[] speedRecord(LocalDateTime start, int[] speeds, int status) {
        ByteBuf b = Unpooled.buffer(126);
        try {
            BcdUtils.writeBcdTime(b, start);
            for (int i = 0; i < 60; i++) {
                b.writeByte(i < speeds.length ? speeds[i] : 0);
                b.writeByte(status);
            }
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }

    public static byte[] positionRecord(LocalDateTime start, double[][] points, int[] speeds) {
        ByteBuf b = Unpooled.buffer(666);
        try {
            BcdUtils.writeBcdTime(b, start);
            for (int i = 0; i < 60; i++) {
                if (i < points.length) {
                    writePosition(b, points[i][0], points[i][1], 30);
                    b.writeByte(speeds[i]);
                } else {
                    b.writeInt(INVALID).writeInt(INVALID).writeShort(0).writeByte(0);
                }
            }
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }

    public static byte[] driverRecord(LocalDateTime time, String license, boolean login) {
        ByteBuf b = Unpooled.buffer(25);
        try {
            BcdUtils.writeBcdTime(b, time);
            ByteBufUtils.writeString(b, license, 18, StandardCharsets.US_ASCII);
            b.writeByte(login ? 1 : 2);
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }

    public static byte[] powerRecord(LocalDateTime time, boolean on) {
        ByteBuf b = Unpooled.buffer(7);
        try {
            BcdUtils.writeBcdTime(b, time);
            b.writeByte(on ? 1 : 2);
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }

    public static byte[] overtimeRecord(String license, LocalDateTime start, LocalDateTime end, double[] from, double[] to) {
        ByteBuf b = Unpooled.buffer(50);
        try {
            ByteBufUtils.writeString(b, license, 18, StandardCharsets.US_ASCII);
            BcdUtils.writeBcdTime(b, start);
            BcdUtils.writeBcdTime(b, end);
            writePosition(b, from[0], from[1], 30);
            writePosition(b, to[0], to[1], 30);
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }

    public static byte[] accidentRecord(LocalDateTime end, String license, int[] speeds, double lat, double lng) {
        ByteBuf b = Unpooled.buffer(234);
        try {
            BcdUtils.writeBcdTime(b, end);
            ByteBufUtils.writeString(b, license, 18, StandardCharsets.US_ASCII);
            for (int i = 0; i < 100; i++) {
                b.writeByte(i < speeds.length ? speeds[i] : 0);
                b.writeByte(i < speeds.length && speeds[i] > 0 ? 0x01 : 0x00);
            }
            writePosition(b, lat, lng, 30);
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }
}
