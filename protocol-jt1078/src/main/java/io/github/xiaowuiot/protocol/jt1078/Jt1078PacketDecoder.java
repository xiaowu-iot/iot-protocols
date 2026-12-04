package io.github.xiaowuiot.protocol.jt1078;

import io.github.xiaowuiot.protocol.codec.frame.AbstractFrameDecoder;
import io.github.xiaowuiot.protocol.codec.frame.DiscardReason;
import io.github.xiaowuiot.protocol.codec.util.BcdUtils;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;

import java.util.List;

/**
 * 1078 码流切包：找帧头 30 31 63 64，按数据类型算出头部长度，再按"数据体长度"取完整的包。
 * <p>
 * SIM 卡号的长度：2016 版是 6 字节；部分按 808-2019 做的终端是 10 字节。simLength 传 0 表示自动识别：
 * 两种长度各算一遍，看哪种的"数据类型、分包标记、数据体长度"合理，并且包尾正好接着下一个帧头。
 * <p>
 * 下一个帧头还没到（第一个包单独到达，或者终端发得慢）时不干等：一种长度的包已经完整、各字段都说得通，
 * 另一种长度已经能确定不对，就直接用前一种。"说得通"指：SIM 卡号每个半字节都是 0~9（BCD）、
 * 逻辑通道号在 1~37 之间（JT/T 1078 表 2）、包尾后面已到的字节是帧头 30 31 63 64 的开头。
 * 长度猜错时卡号、通道号、数据类型都会错开 4 个字节，随机数据同时满足这几条的概率很低；两种都说得通时仍然等下一个帧头。
 */
public class Jt1078PacketDecoder extends AbstractFrameDecoder {

    private static final byte[] MAGIC = {0x30, 0x31, 0x63, 0x64};

    private int simLength;

    public Jt1078PacketDecoder(int simLength) {
        this.simLength = simLength;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        while (true) {
            if (!skipToMarker(ctx, in, MAGIC)) {
                return;
            }
            int start = in.readerIndex();
            if (in.readableBytes() < 30) {
                return;
            }
            int sl = simLength > 0 ? simLength : detect(in, start);
            if (sl < 0) {
                // 还判断不出来，等更多数据
                return;
            }
            if (sl == 0) {
                discard(ctx, in, 4, DiscardReason.BAD_LENGTH);
                continue;
            }
            simLength = sl;
            int typeByte = in.getUnsignedByte(start + 8 + sl + 1);
            int dataType = typeByte >> 4;
            int headerLength = Jt1078Packet.headerLength(sl, dataType);
            if (in.readableBytes() < headerLength) {
                return;
            }
            int bodyLength = in.getUnsignedShort(start + headerLength - 2);
            if (dataType > Jt1078Packet.TYPE_PASSTHROUGH || bodyLength > 4096) {
                discard(ctx, in, 4, DiscardReason.BAD_LENGTH);
                continue;
            }
            if (in.readableBytes() < headerLength + bodyLength) {
                return;
            }
            in.skipBytes(4);
            in.skipBytes(1);
            int mpt = in.readUnsignedByte();
            int seq = in.readUnsignedShort();
            String sim = BcdUtils.readBcd(in, sl);
            int channel = in.readUnsignedByte();
            in.skipBytes(1);
            long ts = dataType != Jt1078Packet.TYPE_PASSTHROUGH ? in.readLong() : 0;
            int lastI = 0;
            int last = 0;
            if (dataType <= Jt1078Packet.TYPE_B) {
                lastI = in.readUnsignedShort();
                last = in.readUnsignedShort();
            }
            in.skipBytes(2);
            byte[] body = new byte[bodyLength];
            in.readBytes(body);
            out.add(new Jt1078Packet(mpt & 0x7F, (mpt & 0x80) != 0, seq, sim, channel, dataType, typeByte & 0x0F, ts,
                    lastI, last, body));
        }
    }

    /**
     * @return 6 或 10；0 表示两种都不对；-1 表示数据不够，还判断不了
     */
    static int detect(ByteBuf in, int start) {
        boolean need = false;
        // 每种长度的判断结果：REJECT 确定不对，UNLIKELY 数据不够但字段说不通，WAIT 数据不够，PLAUSIBLE 包完整且字段都说得通（还没看到下一个帧头）
        int[] state = new int[2];
        int[] lengths = {6, 10};
        for (int i = 0; i < 2; i++) {
            int sl = lengths[i];
            state[i] = REJECT;
            int typeIndex = start + 8 + sl + 1;
            if (typeIndex >= in.writerIndex()) {
                need = true;
                state[i] = WAIT;
                continue;
            }
            int typeByte = in.getUnsignedByte(typeIndex);
            int dataType = typeByte >> 4;
            int sub = typeByte & 0x0F;
            if (dataType > Jt1078Packet.TYPE_PASSTHROUGH || sub > Jt1078Packet.MIDDLE) {
                continue;
            }
            int headerLength = Jt1078Packet.headerLength(sl, dataType);
            if (start + headerLength > in.writerIndex()) {
                need = true;
                state[i] = plausible(in, start, sl) ? WAIT : UNLIKELY;
                continue;
            }
            int bodyLength = in.getUnsignedShort(start + headerLength - 2);
            int end = start + headerLength + bodyLength;
            if (bodyLength > 4096) {
                continue;
            }
            if (end + 4 <= in.writerIndex()) {
                if (in.getInt(end) == Jt1078Packet.MAGIC) {
                    return sl;
                }
                continue;
            }
            need = true;
            boolean fields = plausible(in, start, sl);
            state[i] = !fields ? UNLIKELY : end <= in.writerIndex() && magicPrefix(in, end) ? PLAUSIBLE : WAIT;
        }
        // 下一个帧头还没到：只有一种长度说得通、另一种已经确定不对时，不再等
        if (state[0] == PLAUSIBLE && state[1] != WAIT && state[1] != PLAUSIBLE) {
            return 6;
        }
        if (state[1] == PLAUSIBLE && state[0] != WAIT && state[0] != PLAUSIBLE) {
            return 10;
        }
        return need ? -1 : 0;
    }

    private static final int REJECT = 0;
    private static final int WAIT = 1;
    private static final int PLAUSIBLE = 2;
    /** 数据还不够，但已到的卡号、通道号说不通：只用来给另一种长度让路，本身不算确定不对 */
    private static final int UNLIKELY = 3;

    /** 包尾后面已经到了的几个字节（不到 4 个）是不是帧头的开头 */
    private static boolean magicPrefix(ByteBuf in, int end) {
        for (int i = end; i < in.writerIndex(); i++) {
            if (in.getByte(i) != MAGIC[i - end]) {
                return false;
            }
        }
        return true;
    }

    /** SIM 卡号是 BCD，逻辑通道号 1~37 */
    private static boolean plausible(ByteBuf in, int start, int sl) {
        for (int i = start + 8; i < start + 8 + sl; i++) {
            int b = in.getUnsignedByte(i);
            if ((b >> 4) > 9 || (b & 0x0F) > 9) {
                return false;
            }
        }
        int channel = in.getUnsignedByte(start + 8 + sl);
        return channel >= 1 && channel <= 37;
    }

    public int getSimLength() {
        return simLength;
    }
}
