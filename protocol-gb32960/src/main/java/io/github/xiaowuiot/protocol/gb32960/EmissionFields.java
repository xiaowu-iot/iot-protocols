package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;

/**
 * HJ 1239 / HJ 1322 数据单元共用的字段读写：BYTE 0xFF、WORD 0xFFFF、DWORD 0xFFFFFFFF 表示无效，解出来是 null；
 * 签名是「R 长度 1 | R | S 长度 1 | S」。
 */
final class EmissionFields {

    private EmissionFields() {
    }

    static Double w(ByteBuf b, double res, double off) {
        int v = b.readUnsignedShort();
        return v == 0xFFFF ? null : round(v * res + off);
    }

    static Double u(ByteBuf b, double res, double off) {
        int v = b.readUnsignedByte();
        return v == 0xFF ? null : round(v * res + off);
    }

    static Double dw(ByteBuf b, double res, double off) {
        long v = b.readUnsignedInt();
        return v == 0xFFFFFFFFL ? null : round(v * res + off);
    }

    static Integer ui(ByteBuf b, int off) {
        int v = b.readUnsignedByte();
        return v == 0xFF ? null : v + off;
    }

    static void w(ByteBuf b, Double v, double res, double off) {
        b.writeShort(v == null ? 0xFFFF : (int) Math.round((v - off) / res));
    }

    static void u(ByteBuf b, Double v, double res, double off) {
        b.writeByte(v == null ? 0xFF : (int) Math.round((v - off) / res));
    }

    static void dw(ByteBuf b, Double v, double res, double off) {
        b.writeInt(v == null ? -1 : (int) Math.round((v - off) / res));
    }

    static void ui(ByteBuf b, Integer v, int off) {
        b.writeByte(v == null ? 0xFF : v - off);
    }

    static Integer nullIfFe(int v) {
        return v == 0xFE ? null : v;
    }

    static double round(double v) {
        return Math.round(v * 100_000) / 100_000.0;
    }

    /** 定长 ASCII，去掉补位的 0 和空格；不够长时读剩下的 */
    static String ascii(ByteBuf b, int n) {
        n = Math.min(n, b.readableBytes());
        return b.readCharSequence(n, StandardCharsets.US_ASCII).toString().replace("\0", "").trim();
    }

    /**
     * 剩下的字节刚好是一个签名时读出来（R、S），否则不动读指针、返回 null
     */
    static byte[][] readSignature(ByteBuf b) {
        if (b.readableBytes() < 2) {
            return null;
        }
        int at = b.readerIndex();
        int rl = b.getUnsignedByte(at);
        if (b.readableBytes() < 2 + rl) {
            return null;
        }
        int sl = b.getUnsignedByte(at + 1 + rl);
        if (b.readableBytes() != 2 + rl + sl) {
            return null;
        }
        byte[] r = new byte[rl];
        byte[] s = new byte[sl];
        b.skipBytes(1).readBytes(r).skipBytes(1).readBytes(s);
        return new byte[][]{r, s};
    }

    static void writeSignature(ByteBuf b, byte[] r, byte[] s) {
        if (r != null && s != null) {
            b.writeByte(r.length).writeBytes(r).writeByte(s.length).writeBytes(s);
        }
    }
}
