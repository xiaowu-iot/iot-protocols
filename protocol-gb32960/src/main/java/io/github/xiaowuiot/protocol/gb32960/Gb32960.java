package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * GB/T 32960.3-2016 电动汽车远程服务与管理系统技术规范：通讯协议及数据格式。
 * <pre>
 * 命令：0x01 车辆登入 0x02 实时信息上报 0x03 补发信息上报 0x04 车辆登出 0x05 平台登入 0x06 平台登出 0x07 心跳 0x08 终端校时
 * 实时信息：采集时间 6 | 信息类型 1 + 信息体 | 信息类型 1 + 信息体 | ……
 *   0x01 整车 0x02 驱动电机 0x03 燃料电池 0x04 发动机 0x05 车辆位置 0x06 极值 0x07 报警
 *   0x08 可充电储能装置电压 0x09 可充电储能装置温度 0x80~0xFE 自定义（带 2 字节长度）
 * </pre>
 * 信息体没有长度字段（自定义的除外），必须按类型逐个解析才能知道下一个从哪开始；遇到不认识的类型只能停止。
 * 字段的单位和偏移量（比如电流偏移 -1000A、温度偏移 -40℃）按 2016 版实现，对接前请对照标准原文核对。
 */
public final class Gb32960 {

    public static final int LOGIN = 0x01;
    public static final int REALTIME = 0x02;
    public static final int REISSUE = 0x03;
    public static final int LOGOUT = 0x04;
    public static final int PLATFORM_LOGIN = 0x05;
    public static final int PLATFORM_LOGOUT = 0x06;
    public static final int HEARTBEAT = 0x07;
    public static final int TIME_SYNC = 0x08;

    /** 通用报警标志的 19 个位 */
    public static final String[] ALARM_NAMES = {"温度差异报警", "电池高温报警", "储能装置过压报警", "储能装置欠压报警", "SOC 低报警",
            "单体电池过压报警", "单体电池欠压报警", "SOC 过高报警", "SOC 跳变报警", "储能系统不匹配报警", "电池单体一致性差报警",
            "绝缘报警", "DC-DC 温度报警", "制动系统报警", "DC-DC 状态报警", "驱动电机控制器温度报警", "高压互锁状态报警",
            "驱动电机温度报警", "储能装置过充报警"};

    private Gb32960() {
    }

    /** 车辆登入：采集时间 | 登入流水号 WORD | ICCID 20 | 可充电储能子系统数 | 系统编码长度 | 系统编码 */
    public static final class Login {
        public LocalDateTime time;
        public int serial;
        public String iccid;
        /** 可充电储能系统编码（子系统数 × 编码长度），没有为空 */
        public final List<String> systemCodes = new ArrayList<>();

        public static Login decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Login l = new Login();
            l.time = GbFrame.readTime(b);
            l.serial = b.readUnsignedShort();
            l.iccid = b.readableBytes() >= 20 ? b.readCharSequence(20, StandardCharsets.US_ASCII).toString().trim() : "";
            if (b.readableBytes() >= 2) {
                int n = b.readUnsignedByte();
                int m = b.readUnsignedByte();
                for (int i = 0; i < n && m > 0 && b.readableBytes() >= m; i++) {
                    l.systemCodes.add(b.readCharSequence(m, StandardCharsets.US_ASCII).toString().trim());
                }
            }
            return l;
        }

        public static byte[] encode(LocalDateTime time, int serial, String iccid) {
            return encode(time, serial, iccid, new ArrayList<String>());
        }

        /**
         * 带可充电储能系统编码：子系统数 BYTE | 编码长度 BYTE | 编码 × 子系统数（所有编码按最长的那个补齐，以标准原文为准）
         */
        public static byte[] encode(LocalDateTime time, int serial, String iccid, List<String> systemCodes) {
            ByteBuf b = Unpooled.buffer();
            GbFrame.writeTime(b, time);
            b.writeShort(serial);
            writeAscii(b, iccid, 20);
            int m = 0;
            for (String c : systemCodes) {
                m = Math.max(m, c.length());
            }
            b.writeByte(systemCodes.size()).writeByte(m);
            for (String c : systemCodes) {
                writeAscii(b, c, m);
            }
            return bytes(b);
        }
    }

    /** 车辆登出 0x04：登出时间 6 | 登出流水号 WORD（和登入流水号一致） */
    public static final class Logout {
        public LocalDateTime time;
        public int serial;

        public static Logout decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Logout l = new Logout();
            l.time = GbFrame.readTime(b);
            l.serial = b.readableBytes() >= 2 ? b.readUnsignedShort() : 0;
            return l;
        }

        public static byte[] encode(LocalDateTime time, int serial) {
            ByteBuf b = Unpooled.buffer(8);
            GbFrame.writeTime(b, time);
            b.writeShort(serial);
            return bytes(b);
        }
    }

    /** 心跳 0x07：数据单元为空，平台回成功应答 */
    public static byte[] heartbeat() {
        return new byte[0];
    }

    /**
     * 终端校时 0x08：请求的数据单元为空；平台应答的数据单元是平台当前时间 6 字节（北京时间）。HJ 1239 的 0x05 格式相同
     */
    public static final class TimeSync {
        private TimeSync() {
        }

        public static byte[] request() {
            return new byte[0];
        }

        public static byte[] reply(LocalDateTime platformTime) {
            ByteBuf b = Unpooled.buffer(6);
            GbFrame.writeTime(b, platformTime);
            return bytes(b);
        }

        /**
         * 应答里的平台时间，没有时间（空数据单元）返回 null
         */
        public static LocalDateTime decode(byte[] d) {
            return d.length >= 6 ? GbFrame.readTime(Unpooled.wrappedBuffer(d)) : null;
        }
    }

    static void writeAscii(ByteBuf b, String s, int length) {
        byte[] fixed = new byte[length];
        byte[] src = (s == null ? "" : s).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(src, 0, fixed, 0, Math.min(length, src.length));
        b.writeBytes(fixed);
    }

    static byte[] bytes(ByteBuf b) {
        byte[] out = new byte[b.readableBytes()];
        b.readBytes(out);
        return out;
    }

    public static final class Motor {
        public int seq;
        public int status;
        public int controllerTemp;
        public int rpm;
        public double torque;
        public int temp;
        public double voltage;
        public double current;
    }

    /**
     * 一条实时（或补发）信息，解析成平铺的字段，平台直接用
     */
    public static final class Realtime {
        public LocalDateTime time;
        // 整车
        public int vehicleStatus;      // 1 启动 2 熄火 3 其他
        public int chargeStatus;       // 1 停车充电 2 行驶充电 3 未充电 4 充电完成
        public int runMode;            // 1 纯电 2 混动 3 燃油
        public double speed;           // km/h
        public double mileage;         // km
        public double voltage;         // V
        public double current;         // A，负值是充电
        public int soc;                // %
        public int dcdc;
        public int gear;
        public int insulation;         // kΩ
        public int accelerator;
        public int brake;
        // 驱动电机
        public final List<Motor> motors = new ArrayList<>();
        // 发动机
        public Integer engineStatus;
        public Integer crankRpm;
        public Double fuelRate;        // L/100km
        // 位置
        public boolean located;
        public double lng;
        public double lat;
        // 极值
        public double maxCellVoltage;
        public double minCellVoltage;
        public int maxTemp;
        public int minTemp;
        // 报警
        public int alarmLevel;         // 0 无 1 一级 2 二级 3 三级（最高）
        public long alarmFlags;
        public int batteryFaults;
        public int motorFaults;
        public int engineFaults;
        public int otherFaults;
        // 单体电压、探针温度（第一个子系统）
        public final List<Double> cellVoltages = new ArrayList<>();
        public final List<Integer> probeTemps = new ArrayList<>();

        public List<String> alarmNames() {
            List<String> list = new ArrayList<>();
            for (int i = 0; i < ALARM_NAMES.length; i++) {
                if ((alarmFlags >> i & 1) == 1) {
                    list.add(ALARM_NAMES[i]);
                }
            }
            return list;
        }

        public static Realtime decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Realtime r = new Realtime();
            r.time = GbFrame.readTime(b);
            while (b.isReadable()) {
                int type = b.readUnsignedByte();
                switch (type) {
                    case 0x01:
                        r.vehicleStatus = b.readUnsignedByte();
                        r.chargeStatus = b.readUnsignedByte();
                        r.runMode = b.readUnsignedByte();
                        r.speed = b.readUnsignedShort() / 10.0;
                        r.mileage = b.readUnsignedInt() / 10.0;
                        r.voltage = b.readUnsignedShort() / 10.0;
                        r.current = (b.readUnsignedShort() - 10000) / 10.0;
                        r.soc = b.readUnsignedByte();
                        r.dcdc = b.readUnsignedByte();
                        r.gear = b.readUnsignedByte();
                        r.insulation = b.readUnsignedShort();
                        r.accelerator = b.readUnsignedByte();
                        r.brake = b.readUnsignedByte();
                        break;
                    case 0x02: {
                        int n = b.readUnsignedByte();
                        for (int i = 0; i < n; i++) {
                            Motor m = new Motor();
                            m.seq = b.readUnsignedByte();
                            m.status = b.readUnsignedByte();
                            m.controllerTemp = b.readUnsignedByte() - 40;
                            m.rpm = b.readUnsignedShort() - 20000;
                            m.torque = (b.readUnsignedShort() - 20000) / 10.0;
                            m.temp = b.readUnsignedByte() - 40;
                            m.voltage = b.readUnsignedShort() / 10.0;
                            m.current = (b.readUnsignedShort() - 10000) / 10.0;
                            r.motors.add(m);
                        }
                        break;
                    }
                    case 0x03: {
                        // 燃料电池：电压、电流、氢消耗率、探针温度列表、氢系统最高温度及探针号、最高氢浓度及传感器号、最高压力及传感器号、DC/DC 状态
                        b.skipBytes(6);
                        int probes = b.readUnsignedShort();
                        b.skipBytes(probes + 2 + 1 + 2 + 1 + 2 + 1 + 1);
                        break;
                    }
                    case 0x04:
                        r.engineStatus = (int) b.readUnsignedByte();
                        r.crankRpm = b.readUnsignedShort();
                        r.fuelRate = b.readUnsignedShort() / 100.0;
                        break;
                    case 0x05: {
                        int st = b.readUnsignedByte();
                        double lng = b.readUnsignedInt() / 1_000_000.0;
                        double lat = b.readUnsignedInt() / 1_000_000.0;
                        // bit0：0 有效定位；bit1：1 南纬；bit2：1 西经
                        r.located = (st & 1) == 0;
                        r.lat = (st & 2) != 0 ? -lat : lat;
                        r.lng = (st & 4) != 0 ? -lng : lng;
                        break;
                    }
                    case 0x06:
                        b.skipBytes(2);
                        r.maxCellVoltage = b.readUnsignedShort() / 1000.0;
                        b.skipBytes(2);
                        r.minCellVoltage = b.readUnsignedShort() / 1000.0;
                        b.skipBytes(2);
                        r.maxTemp = b.readUnsignedByte() - 40;
                        b.skipBytes(2);
                        r.minTemp = b.readUnsignedByte() - 40;
                        break;
                    case 0x07: {
                        r.alarmLevel = b.readUnsignedByte();
                        r.alarmFlags = b.readUnsignedInt();
                        r.batteryFaults = b.readUnsignedByte();
                        b.skipBytes(r.batteryFaults * 4);
                        r.motorFaults = b.readUnsignedByte();
                        b.skipBytes(r.motorFaults * 4);
                        r.engineFaults = b.readUnsignedByte();
                        b.skipBytes(r.engineFaults * 4);
                        r.otherFaults = b.readUnsignedByte();
                        b.skipBytes(r.otherFaults * 4);
                        break;
                    }
                    case 0x08: {
                        int n = b.readUnsignedByte();
                        for (int i = 0; i < n; i++) {
                            b.skipBytes(1 + 2 + 2 + 2 + 2);
                            int cells = b.readUnsignedByte();
                            for (int c = 0; c < cells; c++) {
                                double v = b.readUnsignedShort() / 1000.0;
                                if (i == 0) {
                                    r.cellVoltages.add(v);
                                }
                            }
                        }
                        break;
                    }
                    case 0x09: {
                        int n = b.readUnsignedByte();
                        for (int i = 0; i < n; i++) {
                            b.skipBytes(1);
                            int probes = b.readUnsignedShort();
                            for (int p = 0; p < probes; p++) {
                                int t = b.readUnsignedByte() - 40;
                                if (i == 0) {
                                    r.probeTemps.add(t);
                                }
                            }
                        }
                        break;
                    }
                    default:
                        if (type >= 0x80 && type <= 0xFE && b.readableBytes() >= 2) {
                            b.skipBytes(Math.min(b.readUnsignedShort(), b.readableBytes()));
                            break;
                        }
                        // 不认识的信息类型：后面的长度无从得知，只能到此为止
                        return r;
                }
            }
            return r;
        }

        /**
         * 编码（模拟器用）：整车、驱动电机、位置、极值、报警、单体电压、温度
         */
        public byte[] encode() {
            ByteBuf b = Unpooled.buffer(512);
            GbFrame.writeTime(b, time);
            b.writeByte(0x01).writeByte(vehicleStatus).writeByte(chargeStatus).writeByte(runMode)
                    .writeShort((int) Math.round(speed * 10)).writeInt((int) Math.round(mileage * 10))
                    .writeShort((int) Math.round(voltage * 10)).writeShort((int) Math.round((current + 1000) * 10))
                    .writeByte(soc).writeByte(dcdc).writeByte(gear).writeShort(insulation).writeByte(accelerator).writeByte(brake);
            b.writeByte(0x02).writeByte(motors.size());
            for (Motor m : motors) {
                b.writeByte(m.seq).writeByte(m.status).writeByte(m.controllerTemp + 40).writeShort(m.rpm + 20000)
                        .writeShort((int) Math.round((m.torque + 2000) * 10)).writeByte(m.temp + 40)
                        .writeShort((int) Math.round(m.voltage * 10)).writeShort((int) Math.round((m.current + 1000) * 10));
            }
            b.writeByte(0x05).writeByte(located ? 0 : 1).writeInt((int) Math.round(lng * 1_000_000)).writeInt((int) Math.round(lat * 1_000_000));
            b.writeByte(0x06).writeByte(1).writeByte(1).writeShort((int) Math.round(maxCellVoltage * 1000)).writeByte(1).writeByte(2)
                    .writeShort((int) Math.round(minCellVoltage * 1000)).writeByte(1).writeByte(1).writeByte(maxTemp + 40)
                    .writeByte(1).writeByte(2).writeByte(minTemp + 40);
            b.writeByte(0x07).writeByte(alarmLevel).writeInt((int) alarmFlags).writeByte(0).writeByte(0).writeByte(0).writeByte(0);
            b.writeByte(0x08).writeByte(1).writeByte(1).writeShort((int) Math.round(voltage * 10))
                    .writeShort((int) Math.round((current + 1000) * 10)).writeShort(cellVoltages.size()).writeShort(1)
                    .writeByte(cellVoltages.size());
            for (double v : cellVoltages) {
                b.writeShort((int) Math.round(v * 1000));
            }
            b.writeByte(0x09).writeByte(1).writeByte(1).writeShort(probeTemps.size());
            for (int t : probeTemps) {
                b.writeByte(t + 40);
            }
            byte[] out = new byte[b.readableBytes()];
            b.readBytes(out);
            return out;
        }
    }
}
