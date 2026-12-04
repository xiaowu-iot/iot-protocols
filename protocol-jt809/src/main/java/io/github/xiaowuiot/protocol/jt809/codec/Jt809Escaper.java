package io.github.xiaowuiot.protocol.jt809.codec;

import io.netty.buffer.ByteBuf;

/**
 * 809 的转义：和 808 的区别是有<b>两个</b>转义字符，头标识、尾标识各配一个。
 * <pre>
 * 0x5B → 0x5A 0x01      0x5A → 0x5A 0x02
 * 0x5D → 0x5E 0x01      0x5E → 0x5E 0x02
 * </pre>
 * codec-core 的 ByteEscaper 只支持一个转义字符，所以这里单独写。
 */
public final class Jt809Escaper {

    private Jt809Escaper() {
    }

    public static void escape(ByteBuf src, ByteBuf dst) {
        while (src.isReadable()) {
            byte b = src.readByte();
            switch (b) {
                case 0x5B:
                    dst.writeByte(0x5A).writeByte(0x01);
                    break;
                case 0x5A:
                    dst.writeByte(0x5A).writeByte(0x02);
                    break;
                case 0x5D:
                    dst.writeByte(0x5E).writeByte(0x01);
                    break;
                case 0x5E:
                    dst.writeByte(0x5E).writeByte(0x02);
                    break;
                default:
                    dst.writeByte(b);
            }
        }
    }

    /**
     * @return false 表示有非法的转义序列
     */
    public static boolean unescape(ByteBuf src, int index, int length, ByteBuf dst) {
        int end = index + length;
        for (int i = index; i < end; i++) {
            byte b = src.getByte(i);
            if (b != 0x5A && b != 0x5E) {
                dst.writeByte(b);
                continue;
            }
            if (++i >= end) {
                return false;
            }
            byte code = src.getByte(i);
            if (code == 0x01) {
                dst.writeByte(b == 0x5A ? 0x5B : 0x5D);
            } else if (code == 0x02) {
                dst.writeByte(b);
            } else {
                return false;
            }
        }
        return true;
    }
}
