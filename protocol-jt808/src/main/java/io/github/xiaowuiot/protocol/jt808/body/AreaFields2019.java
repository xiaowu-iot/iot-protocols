package io.github.xiaowuiot.protocol.jt808.body;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.netty.buffer.ByteBuf;

/**
 * 2019 版区域、路线消息（0x8600 / 0x8602 / 0x8604 / 0x8606）新增的字段：
 * <pre>
 * 夜间最高速度 WORD（区域属性 / 路段属性 bit1 为 1 才有）
 * 名称长度 WORD | 名称 STRING（GBK）
 * </pre>
 * 2013 版终端没有这些字段，按 2019 格式发给它会被当成下一个区域项的开头，所以只在消息头是 2019 版时读写。
 * 字段位置和条件以标准原文（JT/T 808-2019 表 52~60）为准。
 */
final class AreaFields2019 {

    private AreaFields2019() {
    }

    static boolean applies(Jt808Header h) {
        return h != null && h.isV2019();
    }

    static String readName(ByteBuf b) {
        int len = b.readUnsignedShort();
        if (len > b.readableBytes()) {
            throw new IndexOutOfBoundsException("名称长度 " + len + " 超过剩余字节 " + b.readableBytes());
        }
        return ByteBufUtils.readString(b, len, ByteBufUtils.GBK);
    }

    static void writeName(ByteBuf out, String name) {
        byte[] bytes = name == null ? new byte[0] : name.getBytes(ByteBufUtils.GBK);
        if (bytes.length > 0xFFFF) {
            throw new IllegalArgumentException("名称太长: " + bytes.length + " 字节");
        }
        out.writeShort(bytes.length);
        out.writeBytes(bytes);
    }
}
