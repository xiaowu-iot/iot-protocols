package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * HJ 1239 重型车排放远程监控技术规范（车载终端），帧格式和 GB/T 32960 一样（见 {@link GbFrame}）。
 * <pre>
 * 命令：0x01 车辆登入 0x02 实时信息上报 0x03 补发信息上报 0x04 车辆登出 0x05 终端校时
 * 实时信息：采集时间 6 | 信息流水号 WORD | 信息类型 1 + 信息体 | ……
 *   0x01 OBD 信息（故障灯、诊断就绪状态、故障码）
 *   0x02 数据流信息（车速、发动机转速、扭矩、NOx 浓度、SCR 进出口温度、尿素余量、DPF 压差、位置、里程）
 * </pre>
 * 监管关心的是 NOx 排放和后处理是否在工作：下游 NOx 浓度高、尿素用完、SCR 温度一直上不去、故障灯亮，都要关注。
 * 字段的分辨率和偏移量按标准实现，对接前请对照标准原文和地方监管平台的要求核对。
 */
public final class Hj1239 {

    public static final int LOGIN = 0x01;
    public static final int REALTIME = 0x02;
    public static final int REISSUE = 0x03;
    public static final int LOGOUT = 0x04;
    public static final int TIME_SYNC = 0x05;

    private Hj1239() {
    }

    /**
     * 车辆登入 0x01：采集时间 6 | 登入流水号 WORD | SIM 卡 ICCID 20（以标准原文为准）。
     * 登出 0x04、校时 0x05 的数据单元和 GB/T 32960 一样，用 {@link Gb32960.Logout}、{@link Gb32960.TimeSync}
     */
    public static final class Login {
        public LocalDateTime time;
        public int serial;
        public String iccid;

        public static Login decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Login l = new Login();
            l.time = GbFrame.readTime(b);
            l.serial = b.readableBytes() >= 2 ? b.readUnsignedShort() : 0;
            l.iccid = b.readableBytes() >= 20 ? b.readCharSequence(20, StandardCharsets.US_ASCII).toString().trim() : "";
            return l;
        }

        public static byte[] encode(LocalDateTime time, int serial, String iccid) {
            ByteBuf b = Unpooled.buffer(28);
            GbFrame.writeTime(b, time);
            b.writeShort(serial);
            Gb32960.writeAscii(b, iccid, 20);
            return Gb32960.bytes(b);
        }
    }

    public static final class Realtime {
        public LocalDateTime time;
        public int flow;
        // OBD
        public Integer obdProtocol;
        public Integer mil;                // 故障指示灯：0 未点亮 1 点亮
        public int diagSupport;
        public int readiness;
        public String obdVin;
        public final List<Long> faultCodes = new ArrayList<>();
        // 数据流
        public boolean hasStream;
        public double speed;               // km/h
        public double pressure;            // 大气压力 kPa
        public int netTorque;              // 发动机净输出扭矩 %
        public int frictionTorque;         // 摩擦扭矩 %
        public double rpm;                 // 发动机转速
        public double fuelFlow;            // 燃料流量 L/h
        public double noxUp;               // SCR 上游 NOx ppm
        public double noxDown;             // SCR 下游 NOx ppm
        public double urea;                // 反应剂余量 %
        public double airFlow;             // 进气量 kg/h
        public double scrInTemp;           // SCR 入口温度 ℃
        public double scrOutTemp;          // SCR 出口温度 ℃
        public double dpfDiff;             // DPF 压差 kPa
        public int coolantTemp;            // 冷却液温度 ℃
        public double fuelLevel;           // 油箱液位 %
        public boolean located;
        public double lng;
        public double lat;
        public double mileage;             // km

        public static Realtime decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Realtime r = new Realtime();
            r.time = GbFrame.readTime(b);
            r.flow = b.readUnsignedShort();
            while (b.isReadable()) {
                int type = b.readUnsignedByte();
                if (type == 0x01) {
                    r.obdProtocol = (int) b.readUnsignedByte();
                    r.mil = (int) b.readUnsignedByte();
                    r.diagSupport = b.readUnsignedShort();
                    r.readiness = b.readUnsignedShort();
                    r.obdVin = b.readCharSequence(17, StandardCharsets.US_ASCII).toString().trim();
                    b.skipBytes(18 + 18 + 36);
                    int n = b.readUnsignedByte();
                    for (int i = 0; i < n; i++) {
                        r.faultCodes.add(b.readUnsignedInt());
                    }
                } else if (type == 0x02) {
                    r.hasStream = true;
                    r.speed = b.readUnsignedShort() / 256.0;
                    r.pressure = b.readUnsignedByte() * 0.5;
                    r.netTorque = b.readUnsignedByte() - 125;
                    r.frictionTorque = b.readUnsignedByte() - 125;
                    r.rpm = b.readUnsignedShort() * 0.125;
                    r.fuelFlow = round1(b.readUnsignedShort() * 0.05);
                    r.noxUp = round1(b.readUnsignedShort() * 0.05 - 200);
                    r.noxDown = round1(b.readUnsignedShort() * 0.05 - 200);
                    r.urea = round1(b.readUnsignedByte() * 0.4);
                    r.airFlow = round1(b.readUnsignedShort() * 0.05);
                    r.scrInTemp = round1(b.readUnsignedShort() * 0.03125 - 273);
                    r.scrOutTemp = round1(b.readUnsignedShort() * 0.03125 - 273);
                    r.dpfDiff = round1(b.readUnsignedShort() * 0.1);
                    r.coolantTemp = b.readUnsignedByte() - 40;
                    r.fuelLevel = round1(b.readUnsignedByte() * 0.4);
                    int st = b.readUnsignedByte();
                    r.located = (st & 1) == 0;
                    r.lng = b.readUnsignedInt() / 1_000_000.0;
                    r.lat = b.readUnsignedInt() / 1_000_000.0;
                    r.mileage = b.readUnsignedInt() / 10.0;
                } else if (type >= 0x80 && type <= 0xFE && b.readableBytes() >= 2) {
                    b.skipBytes(Math.min(b.readUnsignedShort(), b.readableBytes()));
                } else {
                    return r;
                }
            }
            return r;
        }

        private static double round1(double v) {
            return Math.round(v * 10) / 10.0;
        }

        /**
         * 编码（模拟器用）：OBD + 数据流
         */
        public byte[] encode(String vin) {
            ByteBuf b = Unpooled.buffer(256);
            GbFrame.writeTime(b, time);
            b.writeShort(flow);
            b.writeByte(0x01).writeByte(obdProtocol == null ? 1 : obdProtocol).writeByte(mil == null ? 0 : mil)
                    .writeShort(diagSupport).writeShort(readiness);
            byte[] v = new byte[17];
            byte[] src = vin.getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(src, 0, v, 0, Math.min(17, src.length));
            b.writeBytes(v);
            b.writeZero(18 + 18 + 36);
            b.writeByte(faultCodes.size());
            for (long c : faultCodes) {
                b.writeInt((int) c);
            }
            b.writeByte(0x02).writeShort((int) Math.round(speed * 256)).writeByte((int) Math.round(pressure / 0.5))
                    .writeByte(netTorque + 125).writeByte(frictionTorque + 125).writeShort((int) Math.round(rpm / 0.125))
                    .writeShort((int) Math.round(fuelFlow / 0.05)).writeShort((int) Math.round((noxUp + 200) / 0.05))
                    .writeShort((int) Math.round((noxDown + 200) / 0.05)).writeByte((int) Math.round(urea / 0.4))
                    .writeShort((int) Math.round(airFlow / 0.05)).writeShort((int) Math.round((scrInTemp + 273) / 0.03125))
                    .writeShort((int) Math.round((scrOutTemp + 273) / 0.03125)).writeShort((int) Math.round(dpfDiff / 0.1))
                    .writeByte(coolantTemp + 40).writeByte((int) Math.round(fuelLevel / 0.4)).writeByte(located ? 0 : 1)
                    .writeInt((int) Math.round(lng * 1_000_000)).writeInt((int) Math.round(lat * 1_000_000))
                    .writeInt((int) Math.round(mileage * 10));
            byte[] out = new byte[b.readableBytes()];
            b.readBytes(out);
            return out;
        }
    }
}
