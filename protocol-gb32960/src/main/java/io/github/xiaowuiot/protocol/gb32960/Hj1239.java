package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static io.github.xiaowuiot.protocol.gb32960.EmissionFields.*;

/**
 * HJ 1239.3—2021 重型车排放远程监控（车载终端通信协议）。帧头按 GB 17691—2018 附录 Q 表 Q.2（{@link GbFrame.Header#GB17691}）：
 * 识别码是 17 位 VIN，后面跟终端软件版本号，没有应答标志。
 * <pre>
 * 命令：0x01 车辆登入 0x02 实时信息 0x03 补传信息 0x04 车辆登出 0x05 终端校时 0x06 拆除报警 0x07 激活信息 0x08 激活信息应答（下行）
 * 实时信息：发送时间 6 | 信息流水号 WORD | [信息类型 1 | 信息采集时间 6 | 信息体] × m | 签名
 *   0x01 OBD 信息（诊断协议、故障灯、诊断支持和就绪状态、VIN、软件标定号、CVN、IUPR、故障码）
 *   0x02 数据流：DPF/SCR（车速、转速、扭矩、NOx、SCR 温度、尿素余量、DPF 压差、位置、里程）
 *   0x03 数据流：TWC 无 NOx 传感器      0x05 数据流：TWC 有 NOx 传感器
 *   0x04 混动车附加数据流（电机、电池）  0x80 补充数据流（附录 B，非强制）
 * </pre>
 * 定位状态位（表 10）：bit0 1 无效定位，bit1 1 南纬，bit2 1 西经；经纬度按状态位带符号。
 * 字段的分辨率和偏移量按标准实现，无效值（0xFF / 0xFFFF / 0xFFFFFFFF）解出来是 null。对接前请对照地方监管平台的要求核对。
 */
public final class Hj1239 {

    public static final int LOGIN = 0x01;
    public static final int REALTIME = 0x02;
    public static final int REISSUE = 0x03;
    public static final int LOGOUT = 0x04;
    public static final int TIME_SYNC = 0x05;
    public static final int REMOVAL_ALARM = 0x06;
    public static final int ACTIVATION = 0x07;
    public static final int ACTIVATION_RESULT = 0x08;

    /** 信息类型 */
    public static final int TYPE_OBD = 0x01;
    public static final int TYPE_STREAM = 0x02;
    public static final int TYPE_TWC = 0x03;
    public static final int TYPE_HYBRID = 0x04;
    public static final int TYPE_TWC_NOX = 0x05;
    public static final int TYPE_SUPPLEMENT = 0x80;

    static final int OBD_FIXED_LENGTH = 1 + 1 + 2 + 2 + 17 + 18 + 18 + 36 + 1;
    static final int STREAM_LENGTH = 37;
    static final int TWC_LENGTH = 30;
    static final int TWC_NOX_LENGTH = 32;
    static final int HYBRID_LENGTH = 8;
    static final int SUPPLEMENT_LENGTH = 17;

    private Hj1239() {
    }

    /**
     * 车辆登入 0x01（GB 17691 表 Q.4）：采集时间 6 | 登入流水号 WORD | SIM 卡 ICCID 20。
     * ICCID 读流水号后面剩下的全部字节、只留字母和数字，19 位的也能读对。
     * 登出 0x04 的数据单元和 GB/T 32960 一样，用 {@link Gb32960.Logout}；校时 0x05 数据单元为空
     */
    public static final class Login {
        public LocalDateTime time;
        public int serial;
        public String iccid;

        public static Login decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Login l = new Login();
            l.time = time(b);
            l.serial = word(b);
            l.iccid = iccid(b);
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

    /**
     * 位置（定位状态 1 | 经度 DWORD | 纬度 DWORD），数据流里还跟着累计里程
     */
    public static final class Location {
        public int status;
        public boolean located;
        public Double lng;
        public Double lat;
        /** 累计里程 km */
        public Double mileage;

        public static Location of(double lng, double lat, Double mileage) {
            Location l = new Location();
            l.located = true;
            l.lng = lng;
            l.lat = lat;
            l.mileage = mileage;
            return l;
        }

        static Location read(ByteBuf b, boolean withMileage) {
            Location l = new Location();
            l.status = b.readUnsignedByte();
            long lng = b.readUnsignedInt();
            long lat = b.readUnsignedInt();
            l.located = (l.status & 0x01) == 0;
            // bit1：1 南纬；bit2：1 西经（和 HJ 1322 相反）
            l.lat = lat == 0xFFFFFFFFL ? null : ((l.status & 0x02) != 0 ? -1 : 1) * lat / 1_000_000.0;
            l.lng = lng == 0xFFFFFFFFL ? null : ((l.status & 0x04) != 0 ? -1 : 1) * lng / 1_000_000.0;
            if (withMileage) {
                l.mileage = dw(b, 0.1, 0);
            }
            return l;
        }

        static void write(ByteBuf b, Location l, boolean withMileage) {
            if (l == null) {
                b.writeByte(0x01).writeInt(-1).writeInt(-1);
                if (withMileage) {
                    b.writeInt(-1);
                }
                return;
            }
            int st = (l.status & ~0x07) | (l.located ? 0 : 0x01)
                    | (l.lat != null && l.lat < 0 ? 0x02 : 0) | (l.lng != null && l.lng < 0 ? 0x04 : 0);
            b.writeByte(st);
            b.writeInt(l.lng == null ? -1 : (int) Math.round(Math.abs(l.lng) * 1_000_000));
            b.writeInt(l.lat == null ? -1 : (int) Math.round(Math.abs(l.lat) * 1_000_000));
            if (withMileage) {
                dw(b, l.mileage, 0.1, 0);
            }
        }
    }

    /**
     * 0x01 OBD 信息（表 9）。
     * 诊断协议、故障灯 0xFE 无效；软件标定识别号、CVN、IUPR 整段 0xFF 无效；故障码总数 0~253，0xFF 无效
     * （大于 253 的都当无效，用 {@link #faultCountInvalid} 和 0 个故障区分开）。原文没给诊断支持、就绪状态的无效值，按原值给出。
     */
    public static final class Obd {
        public LocalDateTime time;
        /** 0 ISO 15765，1 ISO 27145，2 SAE J1939 */
        public Integer protocol;
        /** 故障灯：0 未点亮，1 点亮 */
        public Integer mil;
        /** 诊断支持状态，每位 1 = 支持 */
        public Integer diagSupport;
        /** 诊断就绪状态，每位 1 = 测试未完成 */
        public Integer readiness;
        public String vin;
        /** 软件标定识别号，原样给出（原文规定不足 18 位在后面补字符「0」，补的 0 不去掉） */
        public String calId;
        /** 标定验证码，同上 */
        public String cvn;
        /** 在用监测频率，36 字节原样（十六进制），无效时为空 */
        public String iupr;
        /** 故障码总数是无效值（终端读不到故障码），这时 {@link #faultCodes} 为空 */
        public boolean faultCountInvalid;
        public final List<Long> faultCodes = new ArrayList<>();

        static Obd read(ByteBuf b) {
            Obd o = new Obd();
            o.protocol = nullIfFe(b.readUnsignedByte());
            o.mil = nullIfFe(b.readUnsignedByte());
            o.diagSupport = b.readUnsignedShort();
            o.readiness = b.readUnsignedShort();
            o.vin = asciiOrNull(b, 17);
            o.calId = asciiOrNull(b, 18);
            o.cvn = asciiOrNull(b, 18);
            o.iupr = allFf(b, 36) ? null : hex(b, 36);
            if (o.iupr == null) {
                b.skipBytes(36);
            }
            int n = b.readUnsignedByte();
            o.faultCountInvalid = !faultCountValid(n);
            for (int i = 0; i < (o.faultCountInvalid ? 0 : n); i++) {
                o.faultCodes.add(b.readUnsignedInt());
            }
            return o;
        }

        void write(ByteBuf b) {
            b.writeByte(protocol == null ? 0xFE : protocol).writeByte(mil == null ? 0xFE : mil)
                    .writeShort(diagSupport == null ? 0 : diagSupport).writeShort(readiness == null ? 0 : readiness);
            if (vin == null) {
                writeFf(b, 17);
            } else {
                Gb32960.writeAscii(b, vin, 17);
            }
            writeZeroPadded(b, calId, 18);
            writeZeroPadded(b, cvn, 18);
            if (iupr != null && iupr.length() == 72) {
                b.writeBytes(io.netty.buffer.ByteBufUtil.decodeHexDump(iupr));
            } else {
                writeFf(b, 36);
            }
            if (faultCountInvalid) {
                b.writeByte(0xFF);
                return;
            }
            b.writeByte(faultCodes.size());
            for (long c : faultCodes) {
                b.writeInt((int) c);
            }
        }
    }

    /**
     * 0x02 DPF/SCR 数据流（表 5），37 字节
     */
    public static final class Stream {
        public LocalDateTime time;
        public Double speed;               // km/h
        public Double pressure;            // 大气压力 kPa
        public Integer netTorque;          // 发动机净输出扭矩 %
        public Integer frictionTorque;     // 摩擦扭矩 %
        public Double rpm;                 // 发动机转速 r/min
        public Double fuelFlow;            // 燃料流量 L/h
        public Double noxUp;               // SCR 上游 NOx ppm
        public Double noxDown;             // SCR 下游 NOx ppm
        public Double urea;                // 反应剂余量 %
        public Double airFlow;             // 进气量 kg/h
        public Double scrInTemp;           // SCR 入口温度 ℃
        public Double scrOutTemp;          // SCR 出口温度 ℃
        public Double dpfDiff;             // DPF 压差 kPa
        public Integer coolantTemp;        // 冷却液温度 ℃
        public Double fuelLevel;           // 油箱液位 %
        public Location location;

        static Stream read(ByteBuf b) {
            Stream s = new Stream();
            s.speed = w(b, 1 / 256.0, 0);
            s.pressure = u(b, 0.5, 0);
            s.netTorque = ui(b, -125);
            s.frictionTorque = ui(b, -125);
            s.rpm = w(b, 0.125, 0);
            s.fuelFlow = w(b, 0.05, 0);
            s.noxUp = w(b, 0.05, -200);
            s.noxDown = w(b, 0.05, -200);
            s.urea = u(b, 0.4, 0);
            s.airFlow = w(b, 0.05, 0);
            s.scrInTemp = w(b, 0.03125, -273);
            s.scrOutTemp = w(b, 0.03125, -273);
            s.dpfDiff = w(b, 0.1, 0);
            s.coolantTemp = ui(b, -40);
            s.fuelLevel = u(b, 0.4, 0);
            s.location = Location.read(b, true);
            return s;
        }

        void write(ByteBuf b) {
            w(b, speed, 1 / 256.0, 0);
            u(b, pressure, 0.5, 0);
            ui(b, netTorque, -125);
            ui(b, frictionTorque, -125);
            w(b, rpm, 0.125, 0);
            w(b, fuelFlow, 0.05, 0);
            w(b, noxUp, 0.05, -200);
            w(b, noxDown, 0.05, -200);
            u(b, urea, 0.4, 0);
            w(b, airFlow, 0.05, 0);
            w(b, scrInTemp, 0.03125, -273);
            w(b, scrOutTemp, 0.03125, -273);
            w(b, dpfDiff, 0.1, 0);
            ui(b, coolantTemp, -40);
            u(b, fuelLevel, 0.4, 0);
            Location.write(b, location, true);
        }
    }

    /**
     * 0x03 TWC 无 NOx 传感器（表 6，30 字节）/ 0x05 TWC 有 NOx 传感器（表 7，32 字节，多一个下游 NOx）
     */
    public static final class Twc {
        public LocalDateTime time;
        /** 有 NOx 传感器（信息类型 0x05） */
        public boolean withNox;
        public Double speed;               // km/h
        public Double pressure;            // 大气压力 kPa
        public Integer netTorque;          // %
        public Integer frictionTorque;     // %
        public Double rpm;                 // r/min
        public Double fuelFlow;            // L/h
        public Double o2Up;                // TWC 上游氧传感器输出（0.0000305/bit）
        public Double o2Down;              // TWC 下游氧传感器输出 V
        public Double noxDown;             // TWC 下游 NOx ppm（只有 0x05）
        public Double airFlow;             // kg/h
        public Integer coolantTemp;        // ℃
        public Double twcTemp;             // TWC 温度 ℃
        public Location location;

        static Twc read(ByteBuf b, boolean withNox) {
            Twc t = new Twc();
            t.withNox = withNox;
            t.speed = w(b, 1 / 256.0, 0);
            t.pressure = u(b, 0.5, 0);
            t.netTorque = ui(b, -125);
            t.frictionTorque = ui(b, -125);
            t.rpm = w(b, 0.125, 0);
            t.fuelFlow = w(b, 0.05, 0);
            t.o2Up = w(b, 0.0000305, 0);
            t.o2Down = u(b, 0.01, 0);
            if (withNox) {
                t.noxDown = w(b, 0.05, -200);
            }
            t.airFlow = w(b, 0.05, 0);
            t.coolantTemp = ui(b, -40);
            t.twcTemp = w(b, 0.03125, -273);
            t.location = Location.read(b, true);
            return t;
        }

        void write(ByteBuf b) {
            w(b, speed, 1 / 256.0, 0);
            u(b, pressure, 0.5, 0);
            ui(b, netTorque, -125);
            ui(b, frictionTorque, -125);
            w(b, rpm, 0.125, 0);
            w(b, fuelFlow, 0.05, 0);
            w(b, o2Up, 0.0000305, 0);
            u(b, o2Down, 0.01, 0);
            if (withNox) {
                w(b, noxDown, 0.05, -200);
            }
            w(b, airFlow, 0.05, 0);
            ui(b, coolantTemp, -40);
            w(b, twcTemp, 0.03125, -273);
            Location.write(b, location, true);
        }
    }

    /**
     * 0x04 混合动力电动车辆附加数据流（表 8），8 字节
     */
    public static final class Hybrid {
        public LocalDateTime time;
        public Double motorRpm;            // 电机转速 r/min
        public Integer motorLoad;          // 电机负荷 %
        public Double batteryVoltage;      // 电池电压 V
        public Double batteryCurrent;      // 电池电流 A（偏移 −1000 A）
        public Integer soc;                // 电池电量 %

        static Hybrid read(ByteBuf b) {
            Hybrid h = new Hybrid();
            h.motorRpm = w(b, 1, 0);
            h.motorLoad = ui(b, 0);
            h.batteryVoltage = w(b, 0.1, 0);
            h.batteryCurrent = w(b, 0.1, -1000);
            h.soc = ui(b, 0);
            return h;
        }

        void write(ByteBuf b) {
            w(b, motorRpm, 1, 0);
            ui(b, motorLoad, 0);
            w(b, batteryVoltage, 0.1, 0);
            w(b, batteryCurrent, 0.1, -1000);
            ui(b, soc, 0);
        }
    }

    /**
     * 0x80 补充数据流（附录 B，非强制），17 字节
     */
    public static final class Supplement {
        public LocalDateTime time;
        /** 发动机扭矩模式：0 超速失效 1 转速控制 2 扭矩控制 3 转速/扭矩控制 9 正常 */
        public Integer torqueMode;
        public Double accelerator;         // 油门踏板 %
        public Double totalFuel;           // 累计油耗 L
        public Integer ureaTankTemp;       // 尿素箱温度 ℃
        public Double ureaDosing;          // 实际尿素喷射量 ml/h
        public Double totalUrea;           // 累计尿素消耗 g
        public Double dpfExhaustTemp;      // DPF 排气温度 ℃

        static Supplement read(ByteBuf b) {
            Supplement s = new Supplement();
            s.torqueMode = ui(b, 0);
            s.accelerator = u(b, 0.4, 0);
            s.totalFuel = dw(b, 0.5, 0);
            s.ureaTankTemp = ui(b, -40);
            s.ureaDosing = dw(b, 0.01, 0);
            s.totalUrea = dw(b, 1, 0);
            s.dpfExhaustTemp = w(b, 0.03125, -273);
            return s;
        }

        void write(ByteBuf b) {
            ui(b, torqueMode, 0);
            u(b, accelerator, 0.4, 0);
            dw(b, totalFuel, 0.5, 0);
            ui(b, ureaTankTemp, -40);
            dw(b, ureaDosing, 0.01, 0);
            dw(b, totalUrea, 1, 0);
            w(b, dpfExhaustTemp, 0.03125, -273);
        }
    }

    /**
     * 实时信息 0x02 / 补传信息 0x03（表 2）。
     * 同一种信息类型出现多条时只保留第一条（标准规定按采集时间倒序排，第一条是最新的）；遇到不认识的信息类型（自定义类型没有长度字段）就停止解析。
     */
    public static final class Realtime {
        /** 数据发送时间 */
        public LocalDateTime time;
        public int flow;
        public Obd obd;
        public Stream stream;
        /** TWC 数据流（0x03 无 NOx 传感器或 0x05 有 NOx 传感器） */
        public Twc twc;
        public Hybrid hybrid;
        public Supplement supplement;
        public byte[] signR;
        public byte[] signS;
        /** 没解析的字节数（不认识的信息类型及之后的内容） */
        public int unparsed;
        /** 解析停在了哪个信息类型上（不认识的或自定义类型：自定义类型没有长度，后面读不了），-1 表示没有 */
        public int stopType = -1;

        /**
         * 位置：DPF/SCR 数据流优先，没有时取 TWC 数据流，都没有为空
         */
        public Location location() {
            if (stream != null && stream.location != null) {
                return stream.location;
            }
            return twc != null ? twc.location : null;
        }

        public static Realtime decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Realtime r = new Realtime();
            r.time = time(b);
            r.flow = word(b);
            while (b.isReadable()) {
                int at = b.readerIndex();
                int type = b.getUnsignedByte(at);
                int len = bodyLength(b, type, at);
                if (len < 0 || b.readableBytes() < 7 + len) {
                    r.stopType = type;
                    break;
                }
                b.skipBytes(1);
                LocalDateTime t = GbFrame.readTime(b);
                int end = b.readerIndex() + len;
                if (type == TYPE_OBD) {
                    Obd x = Obd.read(b);
                    x.time = t;
                    if (r.obd == null) {
                        r.obd = x;
                    }
                } else if (type == TYPE_STREAM) {
                    Stream x = Stream.read(b);
                    x.time = t;
                    if (r.stream == null) {
                        r.stream = x;
                    }
                } else if (type == TYPE_TWC || type == TYPE_TWC_NOX) {
                    Twc x = Twc.read(b, type == TYPE_TWC_NOX);
                    x.time = t;
                    if (r.twc == null) {
                        r.twc = x;
                    }
                } else if (type == TYPE_HYBRID) {
                    Hybrid x = Hybrid.read(b);
                    x.time = t;
                    if (r.hybrid == null) {
                        r.hybrid = x;
                    }
                } else {
                    Supplement x = Supplement.read(b);
                    x.time = t;
                    if (r.supplement == null) {
                        r.supplement = x;
                    }
                }
                b.readerIndex(end);
            }
            byte[][] sign = readSignature(b);
            if (sign != null) {
                r.signR = sign[0];
                r.signS = sign[1];
            }
            r.unparsed = b.readableBytes();
            if (r.unparsed == 0) {
                // 停下来的地方是签名（R 的长度字节），不算
                r.stopType = -1;
            }
            return r;
        }

        /** 信息体长度，不认识的类型返回 -1 */
        private static int bodyLength(ByteBuf b, int type, int at) {
            switch (type) {
                case TYPE_OBD:
                    if (b.readableBytes() < 7 + OBD_FIXED_LENGTH) {
                        return -1;
                    }
                    int n = b.getUnsignedByte(at + 7 + OBD_FIXED_LENGTH - 1);
                    return OBD_FIXED_LENGTH + (faultCountValid(n) ? n : 0) * 4;
                case TYPE_STREAM:
                    return STREAM_LENGTH;
                case TYPE_TWC:
                    return TWC_LENGTH;
                case TYPE_TWC_NOX:
                    return TWC_NOX_LENGTH;
                case TYPE_HYBRID:
                    return HYBRID_LENGTH;
                case TYPE_SUPPLEMENT:
                    return SUPPLEMENT_LENGTH;
                default:
                    return -1;
            }
        }

        /**
         * 编码（模拟器、测试用）：有值的信息体（OBD、DPF/SCR、TWC、混动、补充数据流的顺序）+ 签名（R、S 都有才写）。
         * 信息体的采集时间为空时用发送时间
         */
        public byte[] encode() {
            ByteBuf b = Unpooled.buffer(256);
            GbFrame.writeTime(b, time);
            b.writeShort(flow);
            if (obd != null) {
                item(b, TYPE_OBD, obd.time);
                obd.write(b);
            }
            if (stream != null) {
                item(b, TYPE_STREAM, stream.time);
                stream.write(b);
            }
            if (twc != null) {
                item(b, twc.withNox ? TYPE_TWC_NOX : TYPE_TWC, twc.time);
                twc.write(b);
            }
            if (hybrid != null) {
                item(b, TYPE_HYBRID, hybrid.time);
                hybrid.write(b);
            }
            if (supplement != null) {
                item(b, TYPE_SUPPLEMENT, supplement.time);
                supplement.write(b);
            }
            writeSignature(b, signR, signS);
            return Gb32960.bytes(b);
        }

        private void item(ByteBuf b, int type, LocalDateTime t) {
            b.writeByte(type);
            GbFrame.writeTime(b, t != null ? t : time);
        }
    }

    /**
     * 拆除报警 0x06（附录 A）：采集时间 6 | 流水号 WORD | 定位状态 1 | 经度 DWORD | 纬度 DWORD
     */
    public static final class RemovalAlarm {
        public LocalDateTime time;
        public int serial;
        public Location location;

        public static RemovalAlarm decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            RemovalAlarm a = new RemovalAlarm();
            a.time = time(b);
            a.serial = word(b);
            if (b.readableBytes() >= 9) {
                a.location = Location.read(b, false);
            }
            return a;
        }

        public static byte[] encode(LocalDateTime time, int serial, Location location) {
            ByteBuf b = Unpooled.buffer(17);
            GbFrame.writeTime(b, time);
            b.writeShort(serial);
            Location.write(b, location, false);
            return Gb32960.bytes(b);
        }
    }

    /**
     * 激活信息 0x07（表 12）：采集时间 6 | 芯片 ID 16 | 公钥 64 | VIN 17 | 签名。
     * 公钥是 SM2 公钥的 64 个原始字节（X、Y 各 32），以大写十六进制给出。
     * 激活信息应答 0x08（表 13，下行）和 HJ 1322 相同，用 {@link Hj1322.ActivationResult}
     */
    public static final class Activation {
        public LocalDateTime time;
        public String chipId;
        /** 公钥，128 位十六进制 */
        public String publicKey;
        public String vin;
        public byte[] signR;
        public byte[] signS;

        public static Activation decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Activation a = new Activation();
            a.time = time(b);
            a.chipId = ascii(b, 16);
            a.publicKey = hex(b, 64);
            a.vin = ascii(b, 17);
            byte[][] sign = readSignature(b);
            if (sign != null) {
                a.signR = sign[0];
                a.signS = sign[1];
            }
            return a;
        }

        public byte[] encode() {
            ByteBuf b = Unpooled.buffer(128);
            GbFrame.writeTime(b, time);
            Gb32960.writeAscii(b, chipId, 16);
            writeHex(b, publicKey, 64);
            Gb32960.writeAscii(b, vin, 17);
            writeSignature(b, signR, signS);
            return Gb32960.bytes(b);
        }
    }
}
