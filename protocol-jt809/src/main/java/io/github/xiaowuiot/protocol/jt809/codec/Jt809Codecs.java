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
import io.netty.util.AttributeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongFunction;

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
    /**
     * 默认的帧长上限（转义后的线路字节数）：4MB。
     * <p>
     * 以前是 64KB，0x1502 拍照应答把整张照片放在一帧里，720P / 1080P 的 JPEG 一般几百 KB 到 1~2MB，超过上限的帧在收齐之前就被丢了。
     * 照片是随机字节，0x5A / 0x5B / 0x5D / 0x5E 要转义成两字节，最坏情况翻倍，所以按 2MB 照片 × 2 取 4MB。
     * 809 是平台对平台，一条链路只有一两个连接，放宽上限的内存风险很小。
     */
    public static final int MAX_FRAME_LENGTH = 4 * 1024 * 1024;

    /**
     * 连接上的链路参数。设置后编解码器优先用它，一个上级平台接多个下级平台时，每条连接的接入码、加密参数不一样
     */
    public static final AttributeKey<Jt809Config> CONFIG = AttributeKey.valueOf("jt809.config");

    private Jt809Codecs() {
    }

    public static void addTo(ChannelPipeline pipeline, Jt809Config config) {
        addTo(pipeline, config, MAX_FRAME_LENGTH);
    }

    /**
     * @param maxFrameLength 帧长上限（转义后的线路字节数），超过的丢弃
     */
    public static void addTo(ChannelPipeline pipeline, Jt809Config config, int maxFrameLength) {
        addTo(pipeline, config, maxFrameLength, false);
    }

    /**
     * @param maxFrameLength 帧长上限（转义后的线路字节数），超过的丢弃
     * @param extendedBodies 是否解析后来补上的链路通知和从链路动态信息（0x1007 / 0x1008 / 0x9003 / 0x9007 / 0x9008 / 0x9200），
     *                       见 {@link Decoder#decodeBody(int, ByteBuf, boolean)}
     */
    public static void addTo(ChannelPipeline pipeline, Jt809Config config, int maxFrameLength, boolean extendedBodies) {
        pipeline.addLast("jt809FrameDecoder", new FrameDecoder(maxFrameLength))
                .addLast("jt809Decoder", new Decoder(config, null, extendedBodies))
                .addLast("jt809Encoder", new Encoder(config));
    }

    /**
     * 这条连接实际用的链路参数：连接上设置了就用连接上的，否则用默认的
     */
    static Jt809Config configOf(ChannelHandlerContext ctx, Jt809Config fallback) {
        Jt809Config c = ctx.channel().attr(CONFIG).get();
        return c != null ? c : fallback;
    }

    /**
     * 切帧并还原转义，输出"数据头 + 数据体 + CRC"
     */
    public static class FrameDecoder extends AbstractFrameDecoder {

        private final int maxFrameLength;

        public FrameDecoder() {
            this(MAX_FRAME_LENGTH);
        }

        public FrameDecoder(int maxFrameLength) {
            this.maxFrameLength = maxFrameLength;
        }

        public int getMaxFrameLength() {
            return maxFrameLength;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            if (!skipToMarker(ctx, in, new byte[]{HEAD})) {
                return;
            }
            int start = in.readerIndex();
            int end = in.indexOf(start + 1, in.writerIndex(), TAIL);
            if (end < 0) {
                if (in.readableBytes() > maxFrameLength) {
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
        private final LongFunction<Jt809Config> resolver;
        private final boolean extendedBodies;

        public Decoder(Jt809Config config) {
            this(config, null, false);
        }

        /**
         * @param resolver       按数据头里的接入码找这个下级平台的链路参数（解密用），找不到返回 null 时用默认参数。
         *                       上级平台接多个下级平台时用：登录之前还不知道连上来的是哪个下级平台
         * @param extendedBodies 见 {@link #decodeBody(int, ByteBuf, boolean)}
         */
        public Decoder(Jt809Config config, LongFunction<Jt809Config> resolver, boolean extendedBodies) {
            this.config = config;
            this.resolver = resolver;
            this.extendedBodies = extendedBodies;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf frame, List<Object> out) {
            Jt809Config config = configOf(ctx, this.config);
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
                Jt809Config crypto = config;
                if (resolver != null) {
                    Jt809Config r = resolver.apply(accessCode);
                    if (r != null) {
                        crypto = r;
                    }
                }
                Jt809Crypto.apply(body, key, crypto.getM1(), crypto.getIa1(), crypto.getIc1());
            }
            try {
                Jt809Message msg = new Jt809Message(msgId, sn, decodeBody(msgId, Unpooled.wrappedBuffer(body), extendedBodies));
                msg.setAccessCode(accessCode);
                msg.setTimestamp(timestamp);
                out.add(msg);
            } catch (RuntimeException e) {
                CodecStats.increment("jt809.body");
                log.warn("{} 809 数据体解析失败 0x{}：{}", ctx.channel(), Integer.toHexString(msgId), HexUtils.toHex(body), e);
            }
        }

        /**
         * 解析数据体。
         *
         * @param extended 为 true 时另外解析：0x1007 / 0x1008 / 0x9007 / 0x9008 → {@link LinkBodies.LinkInform}，
         *                 0x9003 → {@link LinkBodies.DownDisconnectReq}，0x9200 → {@link ExgMsg#decodeDown}。
         *                 为 false 时和 {@link #decodeBody(int, ByteBuf)} 一样，这些消息是原始字节：
         *                 早期版本不认识它们，已有的使用方按原始字节自己解析，默认不改变
         */
        public static Object decodeBody(int msgId, ByteBuf b, boolean extended) {
            if (extended) {
                switch (msgId) {
                    case Jt809Message.DOWN_DISCONNECT_REQ:
                        return LinkBodies.DownDisconnectReq.decode(b);
                    case Jt809Message.UP_DISCONNECT_INFORM:
                    case Jt809Message.UP_CLOSELINK_INFORM:
                    case Jt809Message.DOWN_DISCONNECT_INFORM:
                    case Jt809Message.DOWN_CLOSELINK_INFORM:
                        return LinkBodies.LinkInform.decode(b);
                    case Jt809Message.DOWN_EXG_MSG:
                        return ExgMsg.decodeDown(b);
                    default:
                        break;
                }
            }
            return decodeBody(msgId, b);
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
            // 一帧可能有几 MB（带照片），整帧打十六进制会刷满日志；只打开头，并且限流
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
            encode(msg, configOf(ctx, config), out);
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
