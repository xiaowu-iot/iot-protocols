package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import static io.github.xiaowuiot.protocol.gb32960.EmissionFields.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * HJ 1322—2023 非道路移动机械排放远程监控技术规范（附录 C 车载终端通信协议）。
 * 帧头是 GB 17691 的排布（{@link GbFrame.Header#GB17691}）：识别码是 17 位机械环保代码 MEIN，后面跟终端软件版本号，没有应答标志。
 * <pre>
 * 命令：0x01 机械登入 0x02 实时信息 0x03 补传信息 0x04 机械登出 0x05 拆除报警 0x06 终端校时 0x07 激活信息 0x08 激活结果应答（下行）
 * 实时信息：发送时间 6 | 信息流水号 WORD | 定位信息 9 | [信息类型 1 | 信息采集时间 6 | 信息体] × m | 签名
 *   0x01 排放控制诊断信息（诊断协议、报警灯、故障码）
 *   0x02 数据流：DPF/SCR（车速、转速、扭矩、NOx、SCR 温度、反应剂余量、DPF 压差、EGR 阀开度）
 *   0x03 数据流：TWC（氧传感器、TWC 下游 NOx、TWC 温度）
 *   0x04 数据项统计值：DPF/SCR（一个传输周期内的平均功率、NOx 平均浓度和质量流量、SCR 平均温度）
 * 车载定位终端的实时信息只有：发送时间 | 流水号 | 定位信息。
 * </pre>
 * 和 HJ 1239 的区别：0x05/0x06 命令互换（这里 0x05 是拆除报警、0x06 是校时）；位置在信息体外面、没有累计里程；
 * 定位状态位 bit1 是东西经、bit2 是南北纬（HJ 1239 反过来）；0x04 是统计值而不是混动数据流。
 * 帧头没有应答标志，平台只对终端校时回平台当前时间（{@code Gb32960Server}），其他命令不应答；激活结果由国家平台下发。
 * 字段的分辨率和偏移量按标准实现，无效值（0xFF / 0xFFFF / 0xFFFFFFFF）解出来是 null。
 */
public final class Hj1322 {

    public static final int LOGIN = 0x01;
    public static final int REALTIME = 0x02;
    public static final int REISSUE = 0x03;
    public static final int LOGOUT = 0x04;
    public static final int REMOVAL_ALARM = 0x05;
    public static final int TIME_SYNC = 0x06;
    public static final int ACTIVATION = 0x07;
    public static final int ACTIVATION_RESULT = 0x08;

    /** 信息类型 */
    public static final int TYPE_DIAG = 0x01;
    public static final int TYPE_STREAM = 0x02;
    public static final int TYPE_TWC = 0x03;
    public static final int TYPE_STATS = 0x04;

    static final int STREAM_LENGTH = 28;
    static final int TWC_LENGTH = 19;
    static final int STATS_LENGTH = 19;

    private Hj1322() {
    }

    /**
     * 机械登入 0x01（表 C.4）：采集时间 6 | 登入流水号 WORD | SIM 卡 ICCID（原文没写长度，GB 17691 是 20）。
     * 表 C.4 把 ICCID 的起始字节印作 10（按前面的字段应为 8）；ICCID 读流水号后面剩下的全部字节、只留字母和数字，
     * 两种排法、19 位或 20 位都能读对。编码按起始字节 8、20 字节。
     * 登出 0x04 的数据单元和 GB/T 32960 一样，用 {@link Gb32960.Logout}；校时 0x06 数据单元为空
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
     * 定位信息（表 C.7、C.8）：状态位 1 | 经度 DWORD | 纬度 DWORD，共 9 字节。经纬度按状态位带符号（西经、南纬为负）
     */
    public static final class Position {
        public int status;
        /** bit0 = 0 有效定位 */
        public boolean located;
        /** bit3 = 1 车载终端与机械断开 */
        public boolean disconnected;
        public Double lng;
        public Double lat;

        public static Position of(double lng, double lat) {
            Position p = new Position();
            p.located = true;
            p.lng = lng;
            p.lat = lat;
            p.status = (lng < 0 ? 0x02 : 0) | (lat < 0 ? 0x04 : 0);
            return p;
        }

        static Position read(ByteBuf b) {
            Position p = new Position();
            p.status = b.readUnsignedByte();
            long lng = b.readUnsignedInt();
            long lat = b.readUnsignedInt();
            p.located = (p.status & 0x01) == 0;
            p.disconnected = (p.status & 0x08) != 0;
            // bit1：1 西经；bit2：1 南纬
            p.lng = lng == 0xFFFFFFFFL ? null : ((p.status & 0x02) != 0 ? -1 : 1) * lng / 1_000_000.0;
            p.lat = lat == 0xFFFFFFFFL ? null : ((p.status & 0x04) != 0 ? -1 : 1) * lat / 1_000_000.0;
            return p;
        }

        void write(ByteBuf b) {
            int st = (status & ~0x0F) | (located ? 0 : 0x01) | (disconnected ? 0x08 : 0)
                    | (lng != null && lng < 0 ? 0x02 : 0) | (lat != null && lat < 0 ? 0x04 : 0);
            b.writeByte(st);
            b.writeInt(lng == null ? -1 : (int) Math.round(Math.abs(lng) * 1_000_000));
            b.writeInt(lat == null ? -1 : (int) Math.round(Math.abs(lat) * 1_000_000));
        }

        static void writeInvalid(ByteBuf b) {
            b.writeByte(0x01).writeInt(-1).writeInt(-1);
        }
    }

    /**
     * 0x01 排放控制诊断信息（表 C.10）。诊断协议、报警灯、故障码总数 0xFE 无效；
     * 故障码总数有效范围 0~253，大于 253 的都当无效，用 {@link #faultCountInvalid} 和 0 个故障区分开
     */
    public static final class Diag {
        public LocalDateTime time;
        /** 0 ISO 15765，1 ISO 27145，2 SAE J1939，3 ISO 15031 */
        public Integer protocol;
        /** 排放控制报警灯：0 未点亮，1 点亮，2 闪烁 */
        public Integer lamp;
        /** 故障码总数是无效值（终端读不到故障码），这时 {@link #faultCodes} 为空 */
        public boolean faultCountInvalid;
        public final List<Long> faultCodes = new ArrayList<>();
    }

    /**
     * 0x02 DPF/SCR 数据流（表 C.11），28 字节。前 24 字节和 HJ 1239 一样，后面是 EGR 阀开度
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
        public Double egrActual;           // 实际 EGR 阀开度 %
        public Double egrTarget;           // 设定 EGR 阀开度 %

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
            // 原文数据类型栏写 BYTE，但数据长度写 2 bytes、起始字节也按 2 排，按 2 字节处理
            s.egrActual = w(b, 0.0025, 0);
            s.egrTarget = w(b, 0.0025, 0);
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
            w(b, egrActual, 0.0025, 0);
            w(b, egrTarget, 0.0025, 0);
        }
    }

    /**
     * 0x03 TWC 数据流（表 C.13），19 字节
     */
    public static final class Twc {
        public LocalDateTime time;
        public Double speed;               // km/h
        public Double pressure;            // 大气压力 kPa
        public Integer netTorque;          // %
        public Integer frictionTorque;     // %
        public Double rpm;                 // r/min
        public Double fuelFlow;            // L/h
        public Double o2Up;                // TWC 上游氧传感器输出（0.0000305/bit）
        public Double o2Down;              // TWC 下游氧传感器输出 V
        public Double noxDown;             // TWC 下游 NOx ppm（没装传感器时无效）
        public Double airFlow;             // kg/h
        public Integer coolantTemp;        // ℃
        public Double twcTemp;             // TWC 温度 ℃

        static Twc read(ByteBuf b) {
            Twc t = new Twc();
            t.speed = w(b, 1 / 256.0, 0);
            t.pressure = u(b, 0.5, 0);
            t.netTorque = ui(b, -125);
            t.frictionTorque = ui(b, -125);
            t.rpm = w(b, 0.125, 0);
            t.fuelFlow = w(b, 0.05, 0);
            t.o2Up = w(b, 0.0000305, 0);
            t.o2Down = u(b, 0.01, 0);
            t.noxDown = w(b, 0.05, -200);
            t.airFlow = w(b, 0.05, 0);
            t.coolantTemp = ui(b, -40);
            t.twcTemp = w(b, 0.03125, -273);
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
            w(b, noxDown, 0.05, -200);
            w(b, airFlow, 0.05, 0);
            ui(b, coolantTemp, -40);
            w(b, twcTemp, 0.03125, -273);
        }
    }

    /**
     * 0x04 DPF/SCR 传输周期内数据项统计值（表 C.12），19 字节。采集时间是统计周期的截止时间
     */
    public static final class Stats {
        public LocalDateTime time;
        public Double refTorque;           // 参考扭矩 Nm
        public Double avgPower;            // 发动机平均功率 kW
        public Double noxUpAvg;            // SCR 上游 NOx 平均浓度 ppm
        public Double noxDownAvg;          // SCR 下游 NOx 平均浓度 ppm
        public Double noxUpMass;           // SCR 上游 NOx 平均质量流量 g/s
        public Double noxDownMass;         // SCR 下游 NOx 平均质量流量 g/s
        public Double scrInTempAvg;        // SCR 入口平均温度 ℃
        public Double scrOutTempAvg;       // SCR 出口平均温度 ℃
        public Double fuelFlowAvg;         // 燃料流量平均值 L/h
        public Double period;              // 统计周期时长 s
        public Integer validRatio;         // 统计周期内有效时间占比 %（原文偏移量 −125%）

        static Stats read(ByteBuf b) {
            Stats s = new Stats();
            s.refTorque = w(b, 0.05, 0);
            s.avgPower = w(b, 0.1, 0);
            s.noxUpAvg = w(b, 0.05, -200);
            s.noxDownAvg = w(b, 0.05, -200);
            s.noxUpMass = u(b, 0.04, 0);
            s.noxDownMass = u(b, 0.04, 0);
            s.scrInTempAvg = w(b, 0.03125, -273);
            s.scrOutTempAvg = w(b, 0.03125, -273);
            s.fuelFlowAvg = w(b, 0.05, 0);
            s.period = w(b, 0.01, 0);
            s.validRatio = ui(b, -125);
            return s;
        }

        void write(ByteBuf b) {
            w(b, refTorque, 0.05, 0);
            w(b, avgPower, 0.1, 0);
            w(b, noxUpAvg, 0.05, -200);
            w(b, noxDownAvg, 0.05, -200);
            u(b, noxUpMass, 0.04, 0);
            u(b, noxDownMass, 0.04, 0);
            w(b, scrInTempAvg, 0.03125, -273);
            w(b, scrOutTempAvg, 0.03125, -273);
            w(b, fuelFlowAvg, 0.05, 0);
            w(b, period, 0.01, 0);
            ui(b, validRatio, -125);
        }
    }

    /**
     * 实时信息 0x02 / 补传信息 0x03（表 C.5、C.6）。
     * 同一种信息类型出现多条时只保留第一条（标准规定按采集时间倒序排，第一条是最新的）；遇到不认识的信息类型（自定义类型没有长度字段）就停止解析。
     */
    public static final class Realtime {
        /** 数据发送时间 */
        public LocalDateTime time;
        public int flow;
        public Position position;
        public Diag diag;
        public Stream stream;
        public Twc twc;
        public Stats stats;
        /** 签名 R、S 值，车载定位终端没有 */
        public byte[] signR;
        public byte[] signS;
        /** 没解析的字节数（不认识的信息类型及之后的内容） */
        public int unparsed;
        /** 解析停在了哪个信息类型上（不认识的或自定义类型：自定义类型没有长度，后面读不了），-1 表示没有 */
        public int stopType = -1;

        public static Realtime decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Realtime r = new Realtime();
            r.time = time(b);
            r.flow = word(b);
            if (b.readableBytes() < 9) {
                r.unparsed = b.readableBytes();
                return r;
            }
            r.position = Position.read(b);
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
                if (type == TYPE_DIAG) {
                    Diag x = new Diag();
                    x.time = t;
                    x.protocol = nullIfFe(b.readUnsignedByte());
                    x.lamp = nullIfFe(b.readUnsignedByte());
                    int n = b.readUnsignedByte();
                    x.faultCountInvalid = !faultCountValid(n);
                    for (int i = 0; i < (x.faultCountInvalid ? 0 : n); i++) {
                        x.faultCodes.add(b.readUnsignedInt());
                    }
                    if (r.diag == null) {
                        r.diag = x;
                    }
                } else if (type == TYPE_STREAM) {
                    Stream x = Stream.read(b);
                    x.time = t;
                    if (r.stream == null) {
                        r.stream = x;
                    }
                } else if (type == TYPE_TWC) {
                    Twc x = Twc.read(b);
                    x.time = t;
                    if (r.twc == null) {
                        r.twc = x;
                    }
                } else {
                    Stats x = Stats.read(b);
                    x.time = t;
                    if (r.stats == null) {
                        r.stats = x;
                    }
                }
                b.readerIndex(end);
            }
            // 签名：R 长度 1 | R | S 长度 1 | S，刚好到数据单元末尾才算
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
                case TYPE_DIAG:
                    if (b.readableBytes() < 7 + 3) {
                        return -1;
                    }
                    int n = b.getUnsignedByte(at + 7 + 2);
                    return 3 + (faultCountValid(n) ? n : 0) * 4;
                case TYPE_STREAM:
                    return STREAM_LENGTH;
                case TYPE_TWC:
                    return TWC_LENGTH;
                case TYPE_STATS:
                    return STATS_LENGTH;
                default:
                    return -1;
            }
        }

        /**
         * 编码（模拟器、测试用）：定位信息 + 有值的信息体（诊断、DPF/SCR、TWC、统计值的顺序）+ 签名（R、S 都有才写）。
         * 信息体的采集时间为空时用发送时间
         */
        public byte[] encode() {
            ByteBuf b = Unpooled.buffer(160);
            GbFrame.writeTime(b, time);
            b.writeShort(flow);
            if (position == null) {
                Position.writeInvalid(b);
            } else {
                position.write(b);
            }
            if (diag != null) {
                b.writeByte(TYPE_DIAG);
                GbFrame.writeTime(b, diag.time != null ? diag.time : time);
                b.writeByte(diag.protocol == null ? 0xFE : diag.protocol).writeByte(diag.lamp == null ? 0xFE : diag.lamp)
                        .writeByte(diag.faultCountInvalid ? 0xFE : diag.faultCodes.size());
                if (!diag.faultCountInvalid) {
                    for (long c : diag.faultCodes) {
                        b.writeInt((int) c);
                    }
                }
            }
            if (stream != null) {
                b.writeByte(TYPE_STREAM);
                GbFrame.writeTime(b, stream.time != null ? stream.time : time);
                stream.write(b);
            }
            if (twc != null) {
                b.writeByte(TYPE_TWC);
                GbFrame.writeTime(b, twc.time != null ? twc.time : time);
                twc.write(b);
            }
            if (stats != null) {
                b.writeByte(TYPE_STATS);
                GbFrame.writeTime(b, stats.time != null ? stats.time : time);
                stats.write(b);
            }
            writeSignature(b, signR, signS);
            return Gb32960.bytes(b);
        }
    }

    /**
     * 拆除报警 0x05（附件 CA）：采集时间 6 | 流水号 WORD | 定位信息 9
     */
    public static final class RemovalAlarm {
        public LocalDateTime time;
        public int serial;
        public Position position;

        public static RemovalAlarm decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            RemovalAlarm a = new RemovalAlarm();
            a.time = time(b);
            a.serial = word(b);
            if (b.readableBytes() >= 9) {
                a.position = Position.read(b);
            }
            return a;
        }

        public static byte[] encode(LocalDateTime time, int serial, Position position) {
            ByteBuf b = Unpooled.buffer(17);
            GbFrame.writeTime(b, time);
            b.writeShort(serial);
            if (position == null) {
                Position.writeInvalid(b);
            } else {
                position.write(b);
            }
            return Gb32960.bytes(b);
        }
    }

    /**
     * 激活信息 0x07（表 C.16、C.17）。车载排放终端：采集时间 6 | 芯片 ID 16 | 公钥 64 | MEIN 17 | 签名；
     * 车载定位终端：采集时间 6 | MEIN 17。公钥是 SM2 公钥的 64 个原始字节（X、Y 各 32），以大写十六进制给出
     */
    public static final class Activation {
        public LocalDateTime time;
        /** 车载定位终端的激活信息（只有时间和 MEIN） */
        public boolean positioningTerminal;
        public String chipId;
        /** 公钥，128 位十六进制 */
        public String publicKey;
        public String mein;
        public byte[] signR;
        public byte[] signS;

        public static Activation decode(byte[] d) {
            ByteBuf b = Unpooled.wrappedBuffer(d);
            Activation a = new Activation();
            a.time = time(b);
            if (b.readableBytes() <= 17) {
                a.positioningTerminal = true;
                a.mein = ascii(b, 17);
                return a;
            }
            a.chipId = ascii(b, 16);
            a.publicKey = hex(b, 64);
            a.mein = ascii(b, 17);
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
            if (!positioningTerminal) {
                Gb32960.writeAscii(b, chipId, 16);
                writeHex(b, publicKey, 64);
            }
            Gb32960.writeAscii(b, mein, 17);
            if (!positioningTerminal) {
                writeSignature(b, signR, signS);
            }
            return Gb32960.bytes(b);
        }
    }

    /**
     * 激活结果应答 0x08（下行，表 C.18）：状态码 1（0x01 成功 0x02 失败）| 信息 1（0x00；失败时 0x01 芯片已激活 0x02 机械环保代码错误）。
     * 由国家平台下发，这里只用于解析
     */
    public static final class ActivationResult {
        public int status;
        public int info;

        public static ActivationResult decode(byte[] d) {
            ActivationResult r = new ActivationResult();
            r.status = d.length > 0 ? d[0] & 0xFF : 0;
            r.info = d.length > 1 ? d[1] & 0xFF : 0;
            return r;
        }

        public static byte[] encode(int status, int info) {
            return new byte[]{(byte) status, (byte) info};
        }
    }
}
