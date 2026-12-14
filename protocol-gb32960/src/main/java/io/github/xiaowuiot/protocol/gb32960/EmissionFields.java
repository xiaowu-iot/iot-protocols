package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;

/**
 * HJ 1239 / HJ 1322 数据单元共用的字段读写：BYTE 0xFF、WORD 0xFFFF、DWORD 0xFFFFFFFF 表示无效，解出来是 null；
 * 签名是「R 长度 1 | R | S 长度 1 | S」。数据单元比原文短时不抛异常，读不到的字段为空。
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

    /** 故障码总数有效范围 0~253（两份原文一样）；更大的值当无效（HJ 1239 原文无效值是 0xFF，HJ 1322 是 0xFE） */
    static final int MAX_FAULT_CODES = 253;

    static boolean faultCountValid(int n) {
        return n <= MAX_FAULT_CODES;
    }

    /** 6 字节时间，不够 6 字节时返回 null、不动读指针 */
    static java.time.LocalDateTime time(ByteBuf b) {
        return b.readableBytes() >= 6 ? GbFrame.readTime(b) : null;
    }

    /** WORD，不够 2 字节时返回 0 */
    static int word(ByteBuf b) {
        return b.readableBytes() >= 2 ? b.readUnsignedShort() : 0;
    }

    /**
     * 登入里的 SIM 卡 ICCID：流水号后面剩下的全部字节，只留字母和数字。原文没给长度（GB 17691 表 Q.4 是 20），
     * 这样 19 位、20 位、补 0 或空格的，以及照 HJ 1322 表 C.4「起始字节 10」中间空两个字节的终端都能读对
     */
    static String iccid(ByteBuf b) {
        StringBuilder s = new StringBuilder();
        while (b.isReadable()) {
            char c = (char) b.readUnsignedByte();
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                s.append(c);
            }
        }
        return s.toString();
    }

    /** 定长字段整段都是 0xFF 时是无效值 */
    static boolean allFf(ByteBuf b, int n) {
        if (b.readableBytes() < n) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (b.getUnsignedByte(b.readerIndex() + i) != 0xFF) {
                return false;
            }
        }
        return true;
    }

    /** 定长 ASCII，整段 0xFF 表示无效（返回 null）；否则去掉 0 终结符和空格 */
    static String asciiOrNull(ByteBuf b, int n) {
        if (allFf(b, n)) {
            b.skipBytes(n);
            return null;
        }
        return ascii(b, n);
    }

    /** 定长 ASCII，不足的在后面补字符「0」（HJ 1239 表 9 软件标定识别号、CVN），为空时整段写 0xFF（无效） */
    static void writeZeroPadded(ByteBuf b, String s, int n) {
        if (s == null) {
            writeFf(b, n);
            return;
        }
        byte[] src = s.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < n; i++) {
            b.writeByte(i < src.length ? src[i] : '0');
        }
    }

    static void writeFf(ByteBuf b, int n) {
        for (int i = 0; i < n; i++) {
            b.writeByte(0xFF);
        }
    }

    /** 定长二进制，转成大写十六进制（激活信息里的公钥是 SM2 公钥的 64 个原始字节，不是可读字符） */
    static String hex(ByteBuf b, int n) {
        n = Math.min(n, b.readableBytes());
        byte[] raw = new byte[n];
        b.readBytes(raw);
        return io.netty.buffer.ByteBufUtil.hexDump(raw).toUpperCase();
    }

    /** 十六进制写成定长二进制，不足的补 0x00；为空时写全 0 */
    static void writeHex(ByteBuf b, String hex, int n) {
        byte[] raw = new byte[n];
        if (hex != null && !hex.isEmpty()) {
            byte[] src = io.netty.buffer.ByteBufUtil.decodeHexDump(hex);
            System.arraycopy(src, 0, raw, 0, Math.min(n, src.length));
        }
        b.writeBytes(raw);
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
