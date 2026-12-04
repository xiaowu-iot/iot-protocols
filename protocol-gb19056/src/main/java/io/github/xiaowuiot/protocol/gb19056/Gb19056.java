package io.github.xiaowuiot.protocol.gb19056;

import io.github.xiaowuiot.protocol.codec.util.BcdUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GB/T 19056-2012 汽车行驶记录仪的数据包和命令字。
 * <pre>
 * 起始字头 WORD（平台发给记录仪 AA 75，记录仪回给平台 55 7A） | 命令字 BYTE | 数据块长度 WORD | 备用字 BYTE
 * | 数据块 | 校验字 BYTE（前面所有字节异或）
 * </pre>
 * 在 808 里，这个完整的数据包放在 0x8700 / 0x8701 的"数据块"和 0x0700 的"数据块"里，808 只是信封。
 * <p>
 * 记录仪出错时回的是 55 7A + 错误标志（采集出错 FA，设置出错 FB），后面只有一个备用字和校验字，没有长度。
 */
public final class Gb19056 {

    public static final int HEAD_DOWN = 0xAA75;
    public static final int HEAD_UP = 0x557A;
    public static final int ERROR_COLLECT = 0xFA;
    public static final int ERROR_SET = 0xFB;

    // ---------- 采集命令 ----------
    public static final int CMD_STANDARD_VERSION = 0x00;
    public static final int CMD_DRIVER = 0x01;
    public static final int CMD_TIME = 0x02;
    public static final int CMD_MILEAGE = 0x03;
    public static final int CMD_PULSE = 0x04;
    public static final int CMD_VEHICLE = 0x05;
    public static final int CMD_SIGNAL_CONFIG = 0x06;
    public static final int CMD_UNIQUE_ID = 0x07;
    public static final int CMD_SPEED_RECORDS = 0x08;
    public static final int CMD_POSITION_RECORDS = 0x09;
    public static final int CMD_ACCIDENT_RECORDS = 0x10;
    public static final int CMD_OVERTIME_RECORDS = 0x11;
    public static final int CMD_DRIVER_RECORDS = 0x12;
    public static final int CMD_POWER_RECORDS = 0x13;
    public static final int CMD_PARAM_RECORDS = 0x14;
    public static final int CMD_SPEED_STATUS_LOGS = 0x15;

    // ---------- 设置命令 ----------
    public static final int SET_VEHICLE = 0x82;
    public static final int SET_INSTALL_DATE = 0x83;
    public static final int SET_SIGNAL_CONFIG = 0x84;
    public static final int SET_TIME = 0xC2;
    public static final int SET_PULSE = 0xC3;
    public static final int SET_INITIAL_MILEAGE = 0xC4;

    private static final Map<Integer, String> NAMES = new LinkedHashMap<>();

    static {
        NAMES.put(CMD_STANDARD_VERSION, "执行标准版本");
        NAMES.put(CMD_DRIVER, "当前驾驶人信息");
        NAMES.put(CMD_TIME, "实时时间");
        NAMES.put(CMD_MILEAGE, "累计行驶里程");
        NAMES.put(CMD_PULSE, "脉冲系数");
        NAMES.put(CMD_VEHICLE, "车辆信息");
        NAMES.put(CMD_SIGNAL_CONFIG, "状态信号配置信息");
        NAMES.put(CMD_UNIQUE_ID, "记录仪唯一性编号");
        NAMES.put(CMD_SPEED_RECORDS, "行驶速度记录");
        NAMES.put(CMD_POSITION_RECORDS, "位置信息记录");
        NAMES.put(CMD_ACCIDENT_RECORDS, "事故疑点记录");
        NAMES.put(CMD_OVERTIME_RECORDS, "超时驾驶记录");
        NAMES.put(CMD_DRIVER_RECORDS, "驾驶人身份记录");
        NAMES.put(CMD_POWER_RECORDS, "外部供电记录");
        NAMES.put(CMD_PARAM_RECORDS, "参数修改记录");
        NAMES.put(CMD_SPEED_STATUS_LOGS, "速度状态日志");
        NAMES.put(SET_VEHICLE, "设置车辆信息");
        NAMES.put(SET_INSTALL_DATE, "设置初次安装日期");
        NAMES.put(SET_SIGNAL_CONFIG, "设置状态量配置信息");
        NAMES.put(SET_TIME, "设置记录仪时间");
        NAMES.put(SET_PULSE, "设置脉冲系数");
        NAMES.put(SET_INITIAL_MILEAGE, "设置初始里程");
    }

    private Gb19056() {
    }

    public static String name(int cmd) {
        String n = NAMES.get(cmd);
        return n != null ? n : String.format("命令 %02XH", cmd);
    }

    public static Map<Integer, String> commands() {
        return NAMES;
    }

    /**
     * 08H~15H 是按时间段取记录的命令，下行数据块要带时间范围
     */
    public static boolean needsTimeRange(int cmd) {
        return cmd >= CMD_SPEED_RECORDS && cmd <= CMD_SPEED_STATUS_LOGS;
    }

    /**
     * 组一个数据包
     *
     * @param up true 表示记录仪上行（55 7A），false 表示下行（AA 75）
     */
    public static byte[] frame(boolean up, int cmd, byte[] data) {
        ByteBuf b = Unpooled.buffer(7 + data.length);
        try {
            b.writeShort(up ? HEAD_UP : HEAD_DOWN);
            b.writeByte(cmd);
            b.writeShort(data.length);
            b.writeByte(0);
            b.writeBytes(data);
            b.writeByte(xor(b, 0, b.writerIndex()));
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }

    /**
     * 08H~15H 的下行数据块：开始时间 BCD[6] | 结束时间 BCD[6] | 最大单位数据块个数 WORD
     */
    public static byte[] timeRange(LocalDateTime from, LocalDateTime to, int maxBlocks) {
        ByteBuf b = Unpooled.buffer(14);
        try {
            BcdUtils.writeBcdTime(b, from);
            BcdUtils.writeBcdTime(b, to);
            b.writeShort(maxBlocks);
            return ByteBufUtil.getBytes(b);
        } finally {
            b.release();
        }
    }

    /**
     * 解开一个上行数据包
     *
     * @throws Gb19056Exception 字头、长度、校验不对，或者记录仪回了出错应答
     */
    public static Packet parse(byte[] packet) {
        if (packet.length < 4) {
            throw new Gb19056Exception("数据包太短：" + packet.length + " 字节");
        }
        ByteBuf b = Unpooled.wrappedBuffer(packet);
        int head = b.readUnsignedShort();
        if (head != HEAD_UP && head != HEAD_DOWN) {
            throw new Gb19056Exception(String.format("起始字头不对：%04X", head));
        }
        int cmd = b.readUnsignedByte();
        if (head == HEAD_UP && (cmd == ERROR_COLLECT || cmd == ERROR_SET)) {
            throw new Gb19056Exception(cmd == ERROR_COLLECT ? "记录仪应答：采集数据出错" : "记录仪应答：设置参数出错");
        }
        if (packet.length < 7) {
            throw new Gb19056Exception("数据包太短：" + packet.length + " 字节");
        }
        int len = b.readUnsignedShort();
        b.skipBytes(1);
        if (b.readableBytes() != len + 1) {
            throw new Gb19056Exception("数据块长度不对：长度字段 " + len + "，实际 " + (b.readableBytes() - 1));
        }
        int expected = packet[packet.length - 1] & 0xFF;
        int actual = xor(b, 0, packet.length - 1);
        if (expected != actual) {
            throw new Gb19056Exception(String.format("校验错误：数据包里是 %02X，计算结果是 %02X", expected, actual));
        }
        byte[] data = new byte[len];
        b.readBytes(data);
        return new Packet(head == HEAD_UP, cmd, data);
    }

    private static int xor(ByteBuf b, int from, int to) {
        int x = 0;
        for (int i = from; i < to; i++) {
            x ^= b.getByte(i);
        }
        return x & 0xFF;
    }

    /**
     * 一个解开的数据包
     */
    public static final class Packet {
        private final boolean up;
        private final int cmd;
        private final byte[] data;

        public Packet(boolean up, int cmd, byte[] data) {
            this.up = up;
            this.cmd = cmd;
            this.data = data;
        }

        public boolean isUp() {
            return up;
        }

        public int getCmd() {
            return cmd;
        }

        public byte[] getData() {
            return data;
        }
    }
}
