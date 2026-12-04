package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

/**
 * GB/T 32960 和 HJ 1239 共用的数据包结构（两个标准的帧格式一样，命令和数据单元不同）。
 * <pre>
 * 起始符 "##" 2 | 命令标识 1 | 应答标志 1 | 唯一识别码 VIN 17 | 数据单元加密方式 1 | 数据单元长度 WORD | 数据单元 | 校验码 BCC 1
 * </pre>
 * 校验码是从命令标识到数据单元最后一个字节的异或。和 808 不同：没有转义，靠长度切包；时间是 6 字节二进制（年取后两位），不是 BCD。
 */
public final class GbFrame {

    public static final int HEADER_LENGTH = 24;

    /** 应答标志：0xFE 命令（请求），0x01 成功，0x02 错误，0x03 VIN 重复 */
    public static final int CMD = 0xFE;
    public static final int OK = 0x01;
    public static final int ERROR = 0x02;
    public static final int VIN_DUPLICATE = 0x03;

    /** 加密方式：0x01 不加密，0x02 RSA，0x03 AES128，0xFE 异常，0xFF 无效 */
    public static final int PLAIN = 0x01;

    public final int command;
    public final int response;
    public final String vin;
    public final int encryption;
    public final byte[] data;

    public GbFrame(int command, int response, String vin, int encryption, byte[] data) {
        this.command = command;
        this.response = response;
        this.vin = vin;
        this.encryption = encryption;
        this.data = data;
    }

    public boolean isRequest() {
        return response == CMD;
    }

    /**
     * 平台给这条请求的应答：命令不变，应答标志改成成功，数据单元带回请求里的时间（6 字节）
     */
    public GbFrame reply(int result) {
        byte[] d = new byte[Math.min(6, data.length)];
        System.arraycopy(data, 0, d, 0, d.length);
        return new GbFrame(command, result, vin, PLAIN, d);
    }

    public void encode(ByteBuf out) {
        int start = out.writerIndex();
        out.writeByte('#').writeByte('#');
        out.writeByte(command).writeByte(response);
        byte[] v = new byte[17];
        byte[] src = vin.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(src, 0, v, 0, Math.min(17, src.length));
        out.writeBytes(v);
        out.writeByte(encryption);
        out.writeShort(data.length);
        out.writeBytes(data);
        int bcc = 0;
        for (int i = start + 2; i < out.writerIndex(); i++) {
            bcc ^= out.getByte(i);
        }
        out.writeByte(bcc);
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
        return "GbFrame{cmd=0x" + Integer.toHexString(command) + ", resp=0x" + Integer.toHexString(response) + ", vin=" + vin
                + ", len=" + data.length + '}';
    }
}
