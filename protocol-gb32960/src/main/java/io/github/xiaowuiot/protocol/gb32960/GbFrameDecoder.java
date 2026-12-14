package io.github.xiaowuiot.protocol.gb32960;

import io.github.xiaowuiot.protocol.codec.frame.AbstractFrameDecoder;
import io.github.xiaowuiot.protocol.codec.frame.DiscardReason;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;

import java.util.List;

/**
 * 按 "##" + 长度切包，校验 BCC。长度超过上限或校验不对时，跳过这个 "##"、从后面继续找下一个
 * （数据里碰巧出现 "##" 的假包头也能这样跳过去，不会把后面的真包吃掉）。
 * 两种帧头（{@link GbFrame.Header}）切包方式一样，只是头里的字段排布不同。
 */
public class GbFrameDecoder extends AbstractFrameDecoder {

    private static final byte[] START = {'#', '#'};

    /** 数据单元长度上限：三份标准都写的有效范围 0~65531 */
    public static final int MAX_DATA_LENGTH = 65531;

    private final GbFrame.Header header;
    private final int maxDataLength;

    /**
     * GB/T 32960 帧头
     */
    public GbFrameDecoder() {
        this(GbFrame.Header.GB32960);
    }

    public GbFrameDecoder(GbFrame.Header header) {
        this(header, MAX_DATA_LENGTH);
    }

    /**
     * @param maxDataLength 数据单元长度上限，超过的当假包头跳过。终端的包一般不过几 KB，调小可以更快跳过数据里的假 "##"
     */
    public GbFrameDecoder(GbFrame.Header header, int maxDataLength) {
        this.header = header;
        this.maxDataLength = Math.min(maxDataLength, MAX_DATA_LENGTH);
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        while (true) {
            if (!skipToMarker(ctx, in, START)) {
                return;
            }
            if (in.readableBytes() < GbFrame.HEADER_LENGTH + 1) {
                return;
            }
            int start = in.readerIndex();
            int len = in.getUnsignedShort(start + 22);
            if (len > maxDataLength) {
                discard(ctx, in, 2, DiscardReason.BAD_LENGTH);
                continue;
            }
            int total = GbFrame.HEADER_LENGTH + len + 1;
            if (in.readableBytes() < total) {
                return;
            }
            int bcc = 0;
            for (int i = start + 2; i < start + total - 1; i++) {
                bcc ^= in.getByte(i);
            }
            if ((bcc & 0xFF) != in.getUnsignedByte(start + total - 1)) {
                discard(ctx, in, 2, DiscardReason.BAD_CHECKSUM);
                continue;
            }
            out.add(GbFrame.read(header, in));
        }
    }
}
