package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.stats.CodecStats;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import static io.github.xiaowuiot.protocol.codec.util.ByteBufUtils.GBK;

/**
 * 附件服务器上的切帧：同一条 TCP 连接里，808 帧和文件数据帧混在一起。
 * <pre>
 * 7E …… 7E                                808 帧：原样交给后面的 808 切帧 / 转义还原
 * 30 31 63 64 | 文件名[50] | 偏移 | 长度 | 数据    文件数据帧：按长度切，输出 {@link AttachmentBodies.FileChunk}
 * </pre>
 * 文件数据帧不转义，数据里出现 7E 是正常的，所以不能先按 7E 切帧，必须先看开头是哪一种。
 * 放在流水线的 808 切帧之前。
 */
public class AttachmentFrameSplitter extends ByteToMessageDecoder {

    private static final Logger log = LoggerFactory.getLogger(AttachmentFrameSplitter.class);

    private final int maxChunkLength;

    /**
     * @param maxChunkLength 一个数据帧最多带多少字节。终端一般 64KB 一帧，超过这个值说明数据错位了
     */
    public AttachmentFrameSplitter(int maxChunkLength) {
        this.maxChunkLength = maxChunkLength;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        while (in.isReadable()) {
            int start = in.readerIndex();
            byte first = in.getByte(start);
            if (first == Jt808Codecs.DELIMITER) {
                int end = in.indexOf(start + 1, in.writerIndex(), Jt808Codecs.DELIMITER);
                if (end < 0) {
                    if (in.readableBytes() > Jt808Codecs.MAX_FRAME_LENGTH) {
                        skip(ctx, in, in.readableBytes(), "808 帧过长");
                    }
                    return;
                }
                if (end == start + 1) {
                    in.skipBytes(1);
                    continue;
                }
                out.add(in.readRetainedSlice(end - start + 1));
            } else if (first == 0x30) {
                if (in.readableBytes() < 4) {
                    return;
                }
                if (in.getInt(start) != AttachmentBodies.FileChunk.MAGIC) {
                    skip(ctx, in, 1, "未知数据");
                    continue;
                }
                if (in.readableBytes() < AttachmentBodies.FileChunk.HEADER_LENGTH) {
                    return;
                }
                long length = in.getUnsignedInt(start + 58);
                if (length > maxChunkLength) {
                    // 长度字段不可信，只跳过帧头标识，从后面重新找
                    skip(ctx, in, 4, "数据帧长度 " + length + " 超过上限");
                    continue;
                }
                if (in.readableBytes() < AttachmentBodies.FileChunk.HEADER_LENGTH + length) {
                    return;
                }
                in.skipBytes(4);
                String name = in.toString(in.readerIndex(), 50, GBK).replace("\0", "");
                in.skipBytes(50);
                long offset = in.readUnsignedInt();
                in.skipBytes(4);
                byte[] data = new byte[(int) length];
                in.readBytes(data);
                out.add(new AttachmentBodies.FileChunk(name, offset, data));
            } else {
                skip(ctx, in, 1, "未知数据");
            }
        }
    }

    private static void skip(ChannelHandlerContext ctx, ByteBuf in, int n, String reason) {
        CodecStats.increment("jt808.attachment.discard");
        log.debug("{} 丢弃 {} 字节：{}", ctx.channel(), n, reason);
        in.skipBytes(n);
    }
}
