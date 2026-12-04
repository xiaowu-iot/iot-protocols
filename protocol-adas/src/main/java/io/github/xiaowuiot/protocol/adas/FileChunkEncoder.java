package io.github.xiaowuiot.protocol.adas;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;

/**
 * 终端一侧：把文件数据帧编码成字节。
 * <p>
 * 要放在 808 帧编码器<b>之前</b>（更靠近流水线头部）：出站从尾部往头部走，
 * 如果放在后面，编码出来的字节会再经过 808 帧编码器，被转义并加上 7E，附件服务器就认不出来了。
 */
@ChannelHandler.Sharable
public class FileChunkEncoder extends MessageToByteEncoder<AttachmentBodies.FileChunk> {

    @Override
    protected void encode(ChannelHandlerContext ctx, AttachmentBodies.FileChunk msg, ByteBuf out) {
        msg.encode(out);
    }
}
