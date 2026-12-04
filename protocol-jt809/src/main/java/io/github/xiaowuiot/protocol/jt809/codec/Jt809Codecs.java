package io.github.xiaowuiot.protocol.jt809.codec;

import io.github.xiaowuiot.protocol.codec.frame.AbstractFrameDecoder;
import io.github.xiaowuiot.protocol.codec.frame.DiscardReason;
import io.github.xiaowuiot.protocol.codec.stats.CodecStats;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.codec.util.HexUtils;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.jt809.Jt809Config;
import io.github.xiaowuiot.protocol.jt809.Jt809Message;
import io.github.xiaowuiot.protocol.jt809.body.ExgMsg;
import io.github.xiaowuiot.protocol.jt809.body.LinkBodies;
import io.github.xiaowuiot.protocol.jt809.body.PlatformMsg;
import io.github.xiaowuiot.protocol.jt809.body.VehicleBodies;
import io.github.xiaowuiot.protocol.jt809.body.VehicleMsg;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.MessageToByteEncoder;
import io.netty.handler.codec.MessageToMessageDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 809 编解码。
 * <pre>
 * 线路上：5B | 转义后的（数据头 22 字节 + 数据体 + CRC 2 字节）| 5D
 * </pre>
 * 和 808 的对比：同样是首尾标识 + 转义，但数据头里有<b>整包长度</b>，校验是 <b>CRC-16/CCITT</b> 而不是 BCC，
 * 而且数据体可以<b>加密</b>。解码顺序：切帧 → 还原转义 → 核对长度和 CRC → 解密数据体 → 解析。
 */
public final class Jt809Codecs {

    private static final Logger log = LoggerFactory.getLogger(Jt809Codecs.class);
    private static final RateLimitedLog DROP_LOG = new RateLimitedLog(log, 1000);

    public static final byte HEAD = 0x5B;
    public static final byte TAIL = 0x5D;
    /** 2011 版的数据头长度，2019 版见 Jt809Config.headerLength() */
    public static final int HEADER_LENGTH = 22;
    public static final int MAX_FRAME_LENGTH = 64 * 1024;

    private Jt809Codecs() {
    }

    public static void addTo(ChannelPipeline pipeline, Jt809Config config) {
        pipeline.addLast("jt809FrameDecoder", new FrameDecoder())
                .addLast("jt809Decoder", new Decoder(config))
                .addLast("jt809Encoder", new Encoder(config));
    }

    /**
     * 切帧并还原转义，输出"数据头 + 数据体 + CRC"
     */
    public static class FrameDecoder extends AbstractFrameDecoder {

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            if (!skipToMarker(ctx, in, new byte[]{HEAD})) {
                return;
            }
            int start = in.readerIndex();
            int end = in.indexOf(start + 1, in.writerIndex(), TAIL);
            if (end < 0) {
                if (in.readableBytes() > MAX_FRAME_LENGTH) {
                    discard(ctx, in, in.readableBytes(), DiscardReason.TOO_LONG);
                }
                return;
            }
            ByteBuf frame = ctx.alloc().buffer(end - start);
            if (!Jt809Escaper.unescape(in, start + 1, end - start - 1, frame)) {
                frame.release();
                discard(ctx, in, end - start + 1, DiscardReason.BAD_ESCAPE);
                return;
            }
            in.readerIndex(end + 1);
            out.add(frame);
        }
    }

    public static class Decoder extends MessageToMessageDecoder<ByteBuf> {
        private final Jt809Config config;

        public Decoder(Jt809Config config) {
            this.config = config;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf frame, List<Object> out) {
            int start = frame.readerIndex();
            int n = frame.readableBytes();
            int headerLength = config.headerLength();
            if (n < headerLength + 2) {
                drop(ctx, frame, "长度不足");
                return;
            }
            int expectedCrc = frame.getUnsignedShort(start + n - 2);
            int actualCrc = Checksums.crc16CcittFalse(frame, start, n - 2);
            if (expectedCrc != actualCrc) {
                drop(ctx, frame, String.format("CRC 不对，报文中 %04X，计算 %04X", expectedCrc, actualCrc));
                return;
            }
            long length = frame.readUnsignedInt();
            // 数据长度是整包长度：头标识 1 + 数据头 + 数据体 + CRC 2 + 尾标识 1，按转义还原后的字节算
            if (length != n + 2) {
                drop(ctx, frame, "数据长度不符，头里是 " + length + "，实际 " + (n + 2));
                return;
            }
            long sn = frame.readUnsignedInt();
            int msgId = frame.readUnsignedShort();
            long accessCode = frame.readUnsignedInt();
            frame.skipBytes(3);
            int encryptFlag = frame.readUnsignedByte();
            long key = frame.readUnsignedInt();
            long timestamp = config.isV2019() ? frame.readLong() : 0;
            byte[] body = ByteBufUtil.getBytes(frame, frame.readerIndex(), n - headerLength - 2);
            if (encryptFlag == 1) {
                Jt809Crypto.apply(body, key, config.getM1(), config.getIa1(), config.getIc1());
            }
            try {
                Jt809Message msg = new Jt809Message(msgId, sn, decodeBody(msgId, Unpooled.wrappedBuffer(body)));
                msg.setAccessCode(accessCode);
                msg.setTimestamp(timestamp);
                out.add(msg);
            } catch (RuntimeException e) {
                CodecStats.increment("jt809.body");
                log.warn("{} 809 数据体解析失败 0x{}：{}", ctx.channel(), Integer.toHexString(msgId), HexUtils.toHex(body), e);
            }
        }

        public static Object decodeBody(int msgId, ByteBuf b) {
            switch (msgId) {
                case Jt809Message.UP_CONNECT_REQ:
                    return LinkBodies.ConnectReq.decode(b);
                case Jt809Message.UP_CONNECT_RSP:
                    return LinkBodies.ConnectRsp.decode(b);
                case Jt809Message.UP_DISCONNECT_REQ:
                    return LinkBodies.DisconnectReq.decode(b);
                case Jt809Message.DOWN_CONNECT_REQ:
                    return LinkBodies.DownConnectReq.decode(b);
                case Jt809Message.DOWN_CONNECT_RSP:
                    return LinkBodies.DownConnectRsp.decode(b);
                case Jt809Message.UP_EXG_MSG:
                    return ExgMsg.decode(b);
                case Jt809Message.UP_PLATFORM_MSG:
                case Jt809Message.DOWN_PLATFORM_MSG:
                    return PlatformMsg.decode(b);
                case Jt809Message.UP_WARN_MSG:
                case Jt809Message.DOWN_WARN_MSG:
                case Jt809Message.UP_CTRL_MSG:
                case Jt809Message.DOWN_CTRL_MSG:
                case Jt809Message.UP_BASE_MSG:
                case Jt809Message.DOWN_BASE_MSG:
                    return VehicleMsg.decode(b);
                case Jt809Message.DOWN_TOTAL_RECV_BACK_MSG:
                    return VehicleBodies.TotalRecvBack.decode(b);
                default:
                    // 链路保持等没有数据体的消息，以及还不认识的业务
                    return b.isReadable() ? ByteBufUtil.getBytes(b) : null;
            }
        }

        private static void drop(ChannelHandlerContext ctx, ByteBuf frame, String reason) {
            CodecStats.increment("jt809.drop");
            // 一帧最长 64K，整帧打十六进制会刷满日志；只打开头，并且限流
            int n = Math.min(frame.readableBytes(), 256);
            DROP_LOG.warn("丢弃一帧 809", ctx.channel() + " " + reason + "，开头 " + n + " 字节："
                    + HexUtils.toHex(frame.slice(frame.readerIndex(), n)), null);
        }
    }

    public static class Encoder extends MessageToByteEncoder<Jt809Message> {
        private final Jt809Config config;

        public Encoder(Jt809Config config) {
            this.config = config;
        }

        @Override
        protected void encode(ChannelHandlerContext ctx, Jt809Message msg, ByteBuf out) {
            encode(msg, config, out);
        }

        public static void encode(Jt809Message msg, Jt809Config config, ByteBuf out) {
            ByteBuf body = Unpooled.buffer();
            Object b = msg.getBody();
            if (b instanceof LinkBodies.Body) {
                ((LinkBodies.Body) b).encode(body);
            } else if (b instanceof byte[]) {
                body.writeBytes((byte[]) b);
            }
            byte[] bodyBytes = ByteBufUtil.getBytes(body);
            body.release();
            long key = 0;
            if (config.isEncrypt()) {
                key = ThreadLocalRandom.current().nextLong(1, 0xFFFFFFFFL);
                Jt809Crypto.apply(bodyBytes, key, config.getM1(), config.getIa1(), config.getIc1());
            }
            int headerLength = config.headerLength();
            ByteBuf raw = Unpooled.buffer(headerLength + bodyBytes.length + 2);
            raw.writeInt(1 + headerLength + bodyBytes.length + 2 + 1);
            raw.writeInt((int) msg.getSerialNo());
            raw.writeShort(msg.getMsgId());
            raw.writeInt((int) config.getAccessCode());
            raw.writeBytes(config.getVersion());
            raw.writeByte(config.isEncrypt() ? 1 : 0);
            raw.writeInt((int) key);
            if (config.isV2019()) {
                raw.writeLong(System.currentTimeMillis() / 1000);
            }
            raw.writeBytes(bodyBytes);
            raw.writeShort(Checksums.crc16CcittFalse(raw, 0, raw.writerIndex()));
            out.writeByte(HEAD);
            Jt809Escaper.escape(raw, out);
            out.writeByte(TAIL);
            raw.release();
        }
    }
}
