package io.github.xiaowuiot.protocol.gb32960;

import io.github.xiaowuiot.protocol.codec.frame.AbstractFrameDecoder;
import io.github.xiaowuiot.protocol.codec.frame.DiscardReason;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;

import java.util.List;

/**
 * 按 "##" + 长度切包，校验 BCC。校验不对的整包丢弃，从下一个 "##" 继续找。
 * 两种帧头（{@link GbFrame.Header}）切包方式一样，只是头里的字段排布不同。
 */
public class GbFrameDecoder extends AbstractFrameDecoder {

    private static final byte[] START = {'#', '#'};

    private final GbFrame.Header header;

    /**
     * GB/T 32960 帧头
     */
    public GbFrameDecoder() {
        this(GbFrame.Header.GB32960);
    }

    public GbFrameDecoder(GbFrame.Header header) {
        this.header = header;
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
