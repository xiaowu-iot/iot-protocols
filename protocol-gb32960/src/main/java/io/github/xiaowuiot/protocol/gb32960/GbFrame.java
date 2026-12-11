package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

/**
 * GB/T 32960、HJ 1239、HJ 1322 共用的数据包结构：都是 "##" 开头、24 字节头、按长度切包、BCC 校验，头里的字段排布有两种（见 {@link Header}）。
 * <pre>
 * GB/T 32960：起始符 "##" 2 | 命令标识 1 | 应答标志 1 | 唯一识别码 VIN 17 | 数据单元加密方式 1 | 数据单元长度 WORD | 数据单元 | 校验码 BCC 1
 * GB 17691 ：起始符 "##" 2 | 命令单元 1 | 识别码 17 | 终端软件版本号 1 | 数据加密方式 1 | 数据单元长度 WORD | 数据单元 | 校验码 BCC 1
 * </pre>
 * 校验码是从命令到数据单元最后一个字节的异或。和 808 不同：没有转义，靠长度切包；时间是 6 字节二进制（年取后两位），不是 BCD。
 */
public final class GbFrame {

    public static final int HEADER_LENGTH = 24;

    /**
     * 帧头字段排布。两种头的总长、长度字段位置、BCC 范围都一样，切包和校验通用
     */
    public enum Header {
        /** GB/T 32960（HJ 1239 也按这个解析）：第 3 字节是应答标志，VIN 在 4~20 */
        GB32960,
        /** GB 17691—2018 附录 Q 表 Q.2（HJ 1322 表 C.2 相同）：识别码在 3~19，第 20 字节是终端软件版本号，没有应答标志 */
        GB17691
    }

    /** 应答标志：0xFE 命令（请求），0x01 成功，0x02 错误，0x03 VIN 重复 */
    public static final int CMD = 0xFE;
    public static final int OK = 0x01;
    public static final int ERROR = 0x02;
    public static final int VIN_DUPLICATE = 0x03;
    /** GB 17691 帧头没有应答标志，{@link #response} 是这个值 */
    public static final int NO_RESPONSE = -1;

    /** 加密方式：0x01 不加密，0x02 RSA，0x03 AES128（GB 17691 帧头是国密 SM2），0xFE 异常，0xFF 无效 */
    public static final int PLAIN = 0x01;

    public final Header header;
    public final int command;
    /** 应答标志，GB 17691 帧头没有这个字段，是 {@link #NO_RESPONSE} */
    public final int response;
    /** 唯一识别码：车辆是 VIN，非道路移动机械（HJ 1322）是机械环保代码 MEIN */
    public final String vin;
    /** 终端软件版本号，只有 GB 17691 帧头有，GB/T 32960 帧头是 -1 */
    public final int version;
    public final int encryption;
    public final byte[] data;

    /**
     * GB/T 32960 帧头
     */
    public GbFrame(int command, int response, String vin, int encryption, byte[] data) {
        this(Header.GB32960, command, response, vin, -1, encryption, data);
    }

    private GbFrame(Header header, int command, int response, String vin, int version, int encryption, byte[] data) {
        this.header = header;
        this.command = command;
        this.response = response;
        this.vin = vin;
        this.version = version;
        this.encryption = encryption;
        this.data = data;
    }

    /**
     * GB 17691 帧头（HJ 1322）：命令 | 识别码 | 终端软件版本号 | 加密方式
     */
    public static GbFrame gb17691(int command, String id, int version, int encryption, byte[] data) {
        return new GbFrame(Header.GB17691, command, NO_RESPONSE, id, version, encryption, data);
    }

    public boolean isRequest() {
        return response == CMD;
    }

    /**
     * 平台给这条请求的应答：命令不变，应答标志改成成功，数据单元带回请求里的时间（6 字节）。GB 17691 帧头没有应答标志，不能用
     */
    public GbFrame reply(int result) {
        if (header != Header.GB32960) {
            throw new IllegalStateException("GB 17691 帧头没有应答标志，平台不应答");
        }
        byte[] d = new byte[Math.min(6, data.length)];
        System.arraycopy(data, 0, d, 0, d.length);
        return new GbFrame(command, result, vin, PLAIN, d);
    }

    public void encode(ByteBuf out) {
        int start = out.writerIndex();
        out.writeByte('#').writeByte('#');
        out.writeByte(command);
        if (header == Header.GB32960) {
            out.writeByte(response);
            writeId(out, vin);
        } else {
            writeId(out, vin);
            out.writeByte(version);
        }
        out.writeByte(encryption);
        out.writeShort(data.length);
        out.writeBytes(data);
        int bcc = 0;
        for (int i = start + 2; i < out.writerIndex(); i++) {
            bcc ^= out.getByte(i);
        }
        out.writeByte(bcc);
    }

    private static void writeId(ByteBuf out, String id) {
        byte[] v = new byte[17];
        byte[] src = id.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(src, 0, v, 0, Math.min(17, src.length));
        out.writeBytes(v);
    }

    /**
     * 从读指针处读一个完整帧（调用前已确认长度和 BCC），读完指针在帧尾之后
     */
    static GbFrame read(Header header, ByteBuf in) {
        in.skipBytes(2);
        int cmd = in.readUnsignedByte();
        int resp = NO_RESPONSE;
        int version = -1;
        String id;
        if (header == Header.GB32960) {
            resp = in.readUnsignedByte();
            id = in.readCharSequence(17, StandardCharsets.US_ASCII).toString().trim();
        } else {
            id = in.readCharSequence(17, StandardCharsets.US_ASCII).toString().trim();
            version = in.readUnsignedByte();
        }
        int enc = in.readUnsignedByte();
        int len = in.readUnsignedShort();
        byte[] data = new byte[len];
        in.readBytes(data);
        in.skipBytes(1);
        return new GbFrame(header, cmd, resp, id, version, enc, data);
    }

    public static LocalDateTime readTime(ByteBuf b) {
        int y = b.readUnsignedByte();
        int mo = b.readUnsignedByte();
        int d = b.readUnsignedByte();
        int h = b.readUnsignedByte();
        int mi = b.readUnsignedByte();
        int s = b.readUnsignedByte();
        try {
            return LocalDateTime.of(2000 + y, mo, d, h, mi, s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static void writeTime(ByteBuf out, LocalDateTime t) {
        out.writeByte(t.getYear() % 100).writeByte(t.getMonthValue()).writeByte(t.getDayOfMonth())
                .writeByte(t.getHour()).writeByte(t.getMinute()).writeByte(t.getSecond());
    }

    @Override
    public String toString() {
        return "GbFrame{cmd=0x" + Integer.toHexString(command)
                + (header == Header.GB32960 ? ", resp=0x" + Integer.toHexString(response) : ", ver=" + version)
                + ", vin=" + vin + ", len=" + data.length + '}';
    }
}
