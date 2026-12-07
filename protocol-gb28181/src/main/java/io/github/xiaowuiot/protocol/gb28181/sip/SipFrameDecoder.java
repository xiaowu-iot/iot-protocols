package io.github.xiaowuiot.protocol.gb28181.sip;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.TooLongFrameException;

import java.util.List;

/**
 * TCP 上的 SIP 切包：头部到空行为止，正文按 Content-Length（RFC 3261 18.3，流式传输必须带 Content-Length）。
 * 报文之间的 CRLF 保活直接丢掉。输出 {@link SipMessage}；格式错误的报文丢弃并抛异常给后面的 Handler 记录。
 */
public class SipFrameDecoder extends ByteToMessageDecoder {

    private final int maxMessage;

    public SipFrameDecoder() {
        this(SipCodec.MAX_MESSAGE);
    }

    public SipFrameDecoder(int maxMessage) {
        this.maxMessage = maxMessage;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        while (true) {
            // 跳过保活的空行
            while (in.isReadable() && (in.getByte(in.readerIndex()) == '\r' || in.getByte(in.readerIndex()) == '\n')) {
                in.skipBytes(1);
            }
            if (!in.isReadable()) {
                return;
            }
            int start = in.readerIndex();
            int headerEnd = findHeaderEnd(in, start);
            if (headerEnd < 0) {
                if (in.readableBytes() > maxMessage) {
                    in.skipBytes(in.readableBytes());
                    throw new TooLongFrameException("SIP 头超过 " + maxMessage + " 字节");
                }
                return;
            }
            int contentLength = contentLength(in, start, headerEnd);
            int total = headerEnd - start + contentLength;
            if (total > maxMessage) {
                in.skipBytes(in.readableBytes());
                throw new TooLongFrameException("SIP 报文超过 " + maxMessage + " 字节");
            }
            if (in.readableBytes() < total) {
                return;
            }
            byte[] data = new byte[total];
            in.readBytes(data);
            out.add(SipCodec.parse(data));
        }
    }

    /** 返回正文开始的位置，找不到空行返回 -1。 */
    private static int findHeaderEnd(ByteBuf in, int start) {
        int end = in.writerIndex();
        for (int i = start; i < end - 1; i++) {
            if (in.getByte(i) == '\n') {
                if (in.getByte(i + 1) == '\n') {
                    return i + 2;
                }
                if (i + 2 < end && in.getByte(i + 1) == '\r' && in.getByte(i + 2) == '\n') {
                    return i + 3;
                }
            }
        }
        return -1;
    }

    /** 在头部里找 Content-Length（或紧凑形式 l），没有按 0。 */
    private static int contentLength(ByteBuf in, int start, int headerEnd) {
        int lineStart = start;
        for (int i = start; i < headerEnd; i++) {
            if (in.getByte(i) == '\n') {
                String line = in.toString(lineStart, i - lineStart, java.nio.charset.StandardCharsets.US_ASCII).trim();
                lineStart = i + 1;
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = line.substring(0, colon).trim();
                if (name.equalsIgnoreCase(SipHeaders.CONTENT_LENGTH) || name.equalsIgnoreCase("l")) {
                    try {
                        int n = Integer.parseInt(line.substring(colon + 1).trim());
                        if (n < 0) {
                            throw new SipParseException("Content-Length 不对：" + line);
                        }
                        return n;
                    } catch (NumberFormatException e) {
                        throw new SipParseException("Content-Length 不对：" + line);
                    }
                }
            }
        }
        return 0;
    }
}
