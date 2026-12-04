package io.github.xiaowuiot.protocol.jt809.body;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.github.xiaowuiot.protocol.codec.util.ByteBufUtils.GBK;

/**
 * {@link VehicleMsg} 信封里的子业务数据体。
 * <p>
 * 809 里的时间有两种：车辆定位（GNSS_DATA）里是"日月年时分秒"的二进制，报警、督办里是 8 字节的 UTC 时间
 * （从 1970-01-01 00:00:00 UTC 开始的秒数）。同一个协议里两种时间格式并存，对接时要分清楚。
 */
public final class VehicleBodies {

    // 0x1400 / 0x9400 报警信息交互
    public static final int URGE_TODO_REQ = 0x9401;
    public static final int URGE_TODO_ACK = 0x1401;
    public static final int WARN_INFO = 0x1402;
    // 0x1500 / 0x9500 车辆监管
    public static final int TAKE_PHOTO_REQ = 0x9502;
    public static final int TAKE_PHOTO_ACK = 0x1502;
    // 0x1600 / 0x9600 静态信息交换
    public static final int STATIC_INFO_REQ = 0x9601;
    public static final int STATIC_INFO_ACK = 0x1601;

    // 报警类型（WARN_TYPE），常用的几个
    public static final int WARN_OVERSPEED = 0x0001;
    public static final int WARN_FATIGUE = 0x0002;
    public static final int WARN_EMERGENCY = 0x0003;
    public static final int WARN_ENTER_AREA = 0x0004;
    public static final int WARN_EXIT_AREA = 0x0005;
    public static final int WARN_DEVIATE = 0x000B;

    private VehicleBodies() {
    }

    static LocalDateTime readUtc(ByteBuf b) {
        return LocalDateTime.ofEpochSecond(b.readLong(), 0, ZoneOffset.UTC);
    }

    static void writeUtc(ByteBuf out, LocalDateTime utc) {
        out.writeLong(utc.toEpochSecond(ZoneOffset.UTC));
    }

    /**
     * 北京时间 → UTC。808 终端报的时间是北京时间，809 的 UTC 时间字段要减 8 小时
     */
    public static LocalDateTime beijingToUtc(LocalDateTime beijing) {
        return beijing.minusHours(8);
    }

    public static LocalDateTime utcToBeijing(LocalDateTime utc) {
        return utc.plusHours(8);
    }

    public static String warnTypeName(int type) {
        switch (type) {
            case WARN_OVERSPEED:
                return "超速报警";
            case WARN_FATIGUE:
                return "疲劳驾驶报警";
            case WARN_EMERGENCY:
                return "紧急报警";
            case WARN_ENTER_AREA:
                return "进入指定区域报警";
            case WARN_EXIT_AREA:
                return "离开指定区域报警";
            case WARN_DEVIATE:
                return "偏离路线报警";
            default:
                return String.format("报警类型 0x%04X", type);
        }
    }

    /**
     * 0x1201 上传车辆注册信息：车辆第一次接入时上报车上装的是什么终端。
     * <pre>平台唯一编码 OCTET[11] | 终端厂商编号 OCTET[11] | 终端型号 OCTET[8] | 终端编号 OCTET[7] | 终端 SIM 卡号 OCTET[12]</pre>
     */
    public static final class VehicleRegister implements VehicleMsg.Data {
        public final String platformId;
        public final String producerId;
        public final String terminalModel;
        public final String terminalId;
        public final String simCode;

        public VehicleRegister(String platformId, String producerId, String terminalModel, String terminalId, String simCode) {
            this.platformId = platformId;
            this.producerId = producerId;
            this.terminalModel = terminalModel;
            this.terminalId = terminalId;
            this.simCode = simCode;
        }

        public static VehicleRegister decode(ByteBuf b) {
            return new VehicleRegister(ByteBufUtils.readString(b, 11, StandardCharsets.US_ASCII),
                    ByteBufUtils.readString(b, 11, StandardCharsets.US_ASCII),
                    ByteBufUtils.readString(b, 8, StandardCharsets.US_ASCII),
                    ByteBufUtils.readString(b, 7, StandardCharsets.US_ASCII),
                    ByteBufUtils.readString(b, 12, StandardCharsets.US_ASCII));
        }

        @Override
        public void encode(ByteBuf out) {
            ByteBufUtils.writeString(out, platformId, 11, StandardCharsets.US_ASCII);
            ByteBufUtils.writeString(out, producerId, 11, StandardCharsets.US_ASCII);
            ByteBufUtils.writeString(out, terminalModel, 8, StandardCharsets.US_ASCII);
            ByteBufUtils.writeString(out, terminalId, 7, StandardCharsets.US_ASCII);
            ByteBufUtils.writeString(out, simCode, 12, StandardCharsets.US_ASCII);
        }

        @Override
        public String toString() {
            return "VehicleRegister{" + producerId + "/" + terminalModel + "/" + terminalId + ", sim=" + simCode + '}';
        }
    }

    /**
     * 0x1203 车辆定位信息自动补报：卫星定位数据个数 BYTE（1~5） | GNSS_DATA × 个数。
     * 一条最多 5 个点，链路断开期间积压的数据要拆成很多条发
     */
    public static final class HistoryLocations implements VehicleMsg.Data {
        public static final int MAX = 5;

        public final List<ExgMsg.GnssData> list;

        public HistoryLocations(List<ExgMsg.GnssData> list) {
            if (list.isEmpty() || list.size() > MAX) {
                throw new IllegalArgumentException("一条补报 1~5 个定位，实际 " + list.size());
            }
            this.list = list;
        }

        public static HistoryLocations decode(ByteBuf b) {
            int n = b.readUnsignedByte();
            List<ExgMsg.GnssData> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                list.add(ExgMsg.GnssData.decode(b));
            }
            return new HistoryLocations(list);
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeByte(list.size());
            for (ExgMsg.GnssData g : list) {
                g.encode(out);
            }
        }

        @Override
        public String toString() {
            return "HistoryLocations" + list.size() + "{" + list.get(0).time + " ~ " + list.get(list.size() - 1).time + "}";
        }
    }

    /**
     * 0x9401 报警督办请求：上级平台发现某辆车有报警（自己判断的，或者别的平台报上来的），要求下级平台处理。
     * <pre>
     * 报警信息来源 BYTE（1 车载终端 2 企业监控平台 3 政府监管平台 9 其他） | 报警类型 UINT16 | 报警时间 UTC TIME |
     * 报警督办 ID UINT32 | 督办截止时间 UTC TIME | 督办级别 BYTE（0 紧急 1 一般） |
     * 督办人 OCTET[16] | 督办联系电话 OCTET[20] | 督办联系电子邮件 OCTET[32]
     * </pre>
     */
    public static final class UrgeTodo implements VehicleMsg.Data {
        public final int warnSource;
        public final int warnType;
        public final LocalDateTime warnTimeUtc;
        public final long supervisionId;
        public final LocalDateTime deadlineUtc;
        public final int level;
        public final String supervisor;
        public final String tel;
        public final String email;

        public UrgeTodo(int warnSource, int warnType, LocalDateTime warnTimeUtc, long supervisionId, LocalDateTime deadlineUtc,
                        int level, String supervisor, String tel, String email) {
            this.warnSource = warnSource;
            this.warnType = warnType;
            this.warnTimeUtc = warnTimeUtc;
            this.supervisionId = supervisionId;
            this.deadlineUtc = deadlineUtc;
            this.level = level;
            this.supervisor = supervisor;
            this.tel = tel;
            this.email = email;
        }

        public static UrgeTodo decode(ByteBuf b) {
            int src = b.readUnsignedByte();
            int type = b.readUnsignedShort();
            LocalDateTime t = readUtc(b);
            long id = b.readUnsignedInt();
            LocalDateTime deadline = readUtc(b);
            int level = b.readUnsignedByte();
            return new UrgeTodo(src, type, t, id, deadline, level, ByteBufUtils.readString(b, 16, GBK),
                    ByteBufUtils.readString(b, 20, GBK), ByteBufUtils.readString(b, 32, GBK));
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeByte(warnSource);
            out.writeShort(warnType);
            writeUtc(out, warnTimeUtc);
            out.writeInt((int) supervisionId);
            writeUtc(out, deadlineUtc);
            out.writeByte(level);
            ByteBufUtils.writeString(out, supervisor, 16, GBK);
            ByteBufUtils.writeString(out, tel, 20, GBK);
            ByteBufUtils.writeString(out, email, 32, GBK);
        }

        @Override
        public String toString() {
            return "UrgeTodo{督办 " + supervisionId + ", " + warnTypeName(warnType) + ", 报警时间(北京) "
                    + utcToBeijing(warnTimeUtc) + ", 截止(北京) " + utcToBeijing(deadlineUtc) + ", " + (level == 0 ? "紧急" : "一般")
                    + ", 督办人 " + supervisor + '}';
        }
    }

    /**
     * 0x1401 报警督办应答：报警督办 ID UINT32 | 处理结果 BYTE（0 处理中 1 已处理完毕 2 不作处理 3 将来处理）
     */
    public static final class UrgeTodoAck implements VehicleMsg.Data {
        public static final int PROCESSING = 0;
        public static final int DONE = 1;
        public static final int IGNORED = 2;
        public static final int LATER = 3;

        public final long supervisionId;
        public final int result;

        public UrgeTodoAck(long supervisionId, int result) {
            this.supervisionId = supervisionId;
            this.result = result;
        }

        public static UrgeTodoAck decode(ByteBuf b) {
            return new UrgeTodoAck(b.readUnsignedInt(), b.readUnsignedByte());
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeInt((int) supervisionId);
            out.writeByte(result);
        }

        @Override
        public String toString() {
            String[] names = {"处理中", "已处理完毕", "不作处理", "将来处理"};
            return "UrgeTodoAck{督办 " + supervisionId + ", " + (result < names.length ? names[result] : result) + '}';
        }
    }

    /**
     * 0x1402 上报报警信息：下级平台主动把车辆报警报给上级平台。
     * <pre>报警信息来源 BYTE | 报警类型 UINT16 | 报警时间 UTC TIME | 信息 ID UINT32 | 报警信息长度 UINT32 | 报警信息内容</pre>
     */
    public static final class WarnInfo implements VehicleMsg.Data {
        public static final int SOURCE_TERMINAL = 1;
        public static final int SOURCE_PLATFORM = 2;

        public final int warnSource;
        public final int warnType;
        public final LocalDateTime warnTimeUtc;
        public final long infoId;
        public final String content;

        public WarnInfo(int warnSource, int warnType, LocalDateTime warnTimeUtc, long infoId, String content) {
            this.warnSource = warnSource;
            this.warnType = warnType;
            this.warnTimeUtc = warnTimeUtc;
            this.infoId = infoId;
            this.content = content;
        }

        public static WarnInfo decode(ByteBuf b) {
            int src = b.readUnsignedByte();
            int type = b.readUnsignedShort();
            LocalDateTime t = readUtc(b);
            long id = b.readUnsignedInt();
            int len = (int) b.readUnsignedInt();
            return new WarnInfo(src, type, t, id, ByteBufUtils.readString(b, len, GBK));
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeByte(warnSource);
            out.writeShort(warnType);
            writeUtc(out, warnTimeUtc);
            out.writeInt((int) infoId);
            byte[] bytes = content.getBytes(GBK);
            out.writeInt(bytes.length);
            out.writeBytes(bytes);
        }

        @Override
        public String toString() {
            return "WarnInfo{" + warnTypeName(warnType) + ", 时间(北京) " + utcToBeijing(warnTimeUtc) + ", " + content + '}';
        }
    }

    /**
     * 0x9502 车辆拍照请求：镜头 ID BYTE | 图片大小 BYTE（1 320×240 2 640×480 3 800×600 4 1024×768……和 808 一样）
     */
    public static final class TakePhotoReq implements VehicleMsg.Data {
        public final int lensId;
        public final int size;

        public TakePhotoReq(int lensId, int size) {
            this.lensId = lensId;
            this.size = size;
        }

        public static TakePhotoReq decode(ByteBuf b) {
            return new TakePhotoReq(b.readUnsignedByte(), b.readUnsignedByte());
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeByte(lensId);
            out.writeByte(size);
        }

        @Override
        public String toString() {
            return "TakePhotoReq{镜头 " + lensId + ", 大小 " + size + '}';
        }
    }

    /**
     * 0x1502 车辆拍照应答。
     * <pre>
     * 拍照应答标识 BYTE（0 不支持 1 完成拍照 2 完成拍照、照片稍后传送 3 未拍照：不在线 4 未拍照：镜头不可用 5 未拍照：其他原因 9 车牌错误）|
     * 拍照位置 GNSS_DATA | 镜头 ID BYTE | 图片长度 UINT32 | 图片大小 BYTE | 图像格式 BYTE | 图片内容
     * </pre>
     */
    public static final class TakePhotoAck implements VehicleMsg.Data {
        public static final int UNSUPPORTED = 0;
        public static final int DONE = 1;
        /** 完成拍照，照片稍后传送 */
        public static final int DONE_LATER = 2;
        public static final int OFFLINE = 3;
        /** 未拍照：镜头不可用 */
        public static final int LENS_UNAVAILABLE = 4;
        public static final int FAILED = 5;
        /** 车牌错误 */
        public static final int PLATE_ERROR = 9;
        public static final int FORMAT_JPG = 1;

        public final int flag;
        public final ExgMsg.GnssData gnss;
        public final int lensId;
        public final int size;
        public final int format;
        public final byte[] photo;

        public TakePhotoAck(int flag, ExgMsg.GnssData gnss, int lensId, int size, int format, byte[] photo) {
            this.flag = flag;
            this.gnss = gnss;
            this.lensId = lensId;
            this.size = size;
            this.format = format;
            this.photo = photo;
        }

        public static TakePhotoAck decode(ByteBuf b) {
            int flag = b.readUnsignedByte();
            ExgMsg.GnssData g = ExgMsg.GnssData.decode(b);
            int lens = b.readUnsignedByte();
            int len = (int) b.readUnsignedInt();
            int size = b.readUnsignedByte();
            int format = b.readUnsignedByte();
            byte[] photo = ByteBufUtil.getBytes(b.readSlice(len));
            return new TakePhotoAck(flag, g, lens, size, format, photo);
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeByte(flag);
            gnss.encode(out);
            out.writeByte(lensId);
            out.writeInt(photo.length);
            out.writeByte(size);
            out.writeByte(format);
            out.writeBytes(photo);
        }

        @Override
        public String toString() {
            return "TakePhotoAck{flag=" + flag + ", 镜头 " + lensId + ", " + photo.length + " 字节, 位置 " + gnss + '}';
        }
    }

    /**
     * 0x1601 补报车辆静态信息应答：车辆静态信息是一个"键:=值;"格式的字符串，比如
     * <pre>VIN:=粤B12345;VEHICLE_COLOR:=2;VEHICLE_TYPE:=40;TRANS_TYPE:=011;VEHICLE_NATIONALITY:=440300;OWERS_NAME:=某某物流有限公司;</pre>
     * 二进制协议里夹着一段文本格式，键名按标准写，拼写（比如 OWERS）也要照抄，否则上级平台不认
     */
    public static final class StaticInfo implements VehicleMsg.Data {
        public final Map<String, String> fields;

        public StaticInfo(Map<String, String> fields) {
            this.fields = fields;
        }

        public static StaticInfo decode(ByteBuf b) {
            Map<String, String> m = new LinkedHashMap<>();
            for (String kv : ByteBufUtils.readString(b, b.readableBytes(), GBK).split(";")) {
                int i = kv.indexOf(":=");
                if (i > 0) {
                    m.put(kv.substring(0, i), kv.substring(i + 2));
                }
            }
            return new StaticInfo(m);
        }

        @Override
        public void encode(ByteBuf out) {
            StringBuilder sb = new StringBuilder();
            fields.forEach((k, v) -> sb.append(k).append(":=").append(v).append(';'));
            out.writeBytes(sb.toString().getBytes(GBK));
        }

        public Map<String, String> getFields() {
            return Collections.unmodifiableMap(fields);
        }

        @Override
        public String toString() {
            return "StaticInfo" + fields;
        }
    }

    /**
     * 0x9101 接收车辆定位信息数量通知（从链路，不用车辆信封）：
     * <pre>车辆定位信息数量 UINT32 | 开始时间 UTC TIME | 结束时间 UTC TIME</pre>
     * 上级平台告诉下级平台"这段时间我收到了你多少条定位"，下级平台和自己发出的数量对账
     */
    public static final class TotalRecvBack implements LinkBodies.Body {
        public final long count;
        public final LocalDateTime startUtc;
        public final LocalDateTime endUtc;

        public TotalRecvBack(long count, LocalDateTime startUtc, LocalDateTime endUtc) {
            this.count = count;
            this.startUtc = startUtc;
            this.endUtc = endUtc;
        }

        public static TotalRecvBack decode(ByteBuf b) {
            return new TotalRecvBack(b.readUnsignedInt(), readUtc(b), readUtc(b));
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeInt((int) count);
            writeUtc(out, startUtc);
            writeUtc(out, endUtc);
        }

        public Instant startInstant() {
            return startUtc.toInstant(ZoneOffset.UTC);
        }

        public Instant endInstant() {
            return endUtc.toInstant(ZoneOffset.UTC);
        }

        @Override
        public String toString() {
            return "TotalRecvBack{" + count + " 条, " + startUtc + "Z ~ " + endUtc + "Z}";
        }
    }
}
