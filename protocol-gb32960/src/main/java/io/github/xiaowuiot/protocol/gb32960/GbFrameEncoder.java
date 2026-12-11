package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;

/**
 * {@link GbFrame} 编码成线路字节（"##" + 头 + 数据单元 + BCC）。两种帧头都能编，GB/T 32960、HJ 1239、HJ 1322 共用，无状态，所有连接共用一个实例。
 */
@ChannelHandler.Sharable
public class GbFrameEncoder extends MessageToByteEncoder<GbFrame> {

    @Override
    protected void encode(ChannelHandlerContext ctx, GbFrame msg, ByteBuf out) {
        msg.encode(out);
    }
}
