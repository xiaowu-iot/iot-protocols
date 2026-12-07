package io.github.xiaowuiot.protocol.gb28181.sip;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * SIP 文本报文编解码（RFC 3261 第 7 章）。
 * <ul>
 *   <li>起始行和头按 UTF-8 解码；头名换成规范写法，紧凑形式展开；以空白开头的行接到上一个头后面（折行）。</li>
 *   <li>头和正文之间按 CRLF CRLF 分隔，也容忍只用 LF 的设备。</li>
 *   <li>正文长度以 Content-Length 为准；UDP 包没有 Content-Length 时剩下的都是正文，写多了按实际长度截。</li>
 * </ul>
 * TCP 上的拆包粘包由 {@link SipFrameDecoder} 处理，这里拿到的总是一条完整报文。
 */
public final class SipCodec {

    public static final String VERSION = "SIP/2.0";

    /** 单条报文上限：目录分包每包一般几 KB，留足余量 */
    public static final int MAX_MESSAGE = 64 * 1024;

    private SipCodec() {
    }

    public static SipMessage parse(byte[] data) {
        return parse(data, 0, data.length);
    }

    public static SipMessage parse(byte[] data, int offset, int length) {
        int end = offset + length;
        // 跳过开头的空行（TCP 保活用的 CRLF）
        int start = offset;
        while (start < end && (data[start] == '\r' || data[start] == '\n')) {
            start++;
        }
        int[] sep = headerEnd(data, start, end);
        if (sep == null) {
            throw new SipParseException("找不到头部结束的空行");
        }
        String head = new String(data, start, sep[0] - start, StandardCharsets.UTF_8);
        String[] lines = head.split("\r?\n");
        SipMessage msg = startLine(lines[0]);
        String name = null;
        StringBuilder value = null;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) {
                continue;
            }
            if ((line.charAt(0) == ' ' || line.charAt(0) == '\t') && value != null) {
                value.append(' ').append(line.trim());
                continue;
            }
            if (name != null) {
                msg.addHeader(name, value.toString());
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new SipParseException("头格式不对：" + line);
            }
            name = line.substring(0, colon).trim();
            value = new StringBuilder(line.substring(colon + 1).trim());
        }
        if (name != null) {
            msg.addHeader(name, value.toString());
        }
        int bodyStart = sep[1];
        int available = end - bodyStart;
        int bodyLength = available;
        String cl = msg.header(SipHeaders.CONTENT_LENGTH);
        if (cl != null) {
            try {
                bodyLength = Math.min(Integer.parseInt(cl.trim()), available);
            } catch (NumberFormatException e) {
                throw new SipParseException("Content-Length 不对：" + cl);
            }
            if (bodyLength < 0) {
                throw new SipParseException("Content-Length 不对：" + cl);
            }
        }
        msg.rawBody(Arrays.copyOfRange(data, bodyStart, bodyStart + bodyLength));
        msg.wire(Arrays.copyOfRange(data, offset, end));
        return msg;
    }

    private static SipMessage startLine(String line) {
        String l = line.trim();
        if (l.startsWith(VERSION)) {
            String[] p = l.split(" ", 3);
            if (p.length < 2) {
                throw new SipParseException("状态行不对：" + line);
            }
            try {
                return new SipResponse(Integer.parseInt(p[1]), p.length > 2 ? p[2] : null);
            } catch (NumberFormatException e) {
                throw new SipParseException("状态码不对：" + line);
            }
        }
        String[] p = l.split(" ");
        if (p.length != 3 || !p[2].equals(VERSION)) {
            throw new SipParseException("请求行不对：" + line);
        }
        return new SipRequest(p[0], p[1]);
    }

    /**
     * 头部结束位置：返回 {头部末尾, 正文开头}，找不到返回 null。
     */
    static int[] headerEnd(byte[] data, int from, int end) {
        for (int i = from; i < end - 1; i++) {
            if (data[i] == '\n') {
                if (data[i + 1] == '\n') {
                    return new int[]{i, i + 2};
                }
                if (i + 2 < end && data[i + 1] == '\r' && data[i + 2] == '\n') {
                    return new int[]{i - (i > from && data[i - 1] == '\r' ? 1 : 0), i + 3};
                }
            }
        }
        return null;
    }

    public static byte[] encode(SipMessage msg) {
        StringBuilder sb = new StringBuilder(512);
        sb.append(msg.startLine()).append("\r\n");
        boolean hasLength = false;
        for (String[] h : msg.allHeaders()) {
            if (h[0].equals(SipHeaders.CONTENT_LENGTH)) {
                hasLength = true;
                sb.append(h[0]).append(": ").append(msg.body().length).append("\r\n");
            } else {
                sb.append(h[0]).append(": ").append(h[1]).append("\r\n");
            }
        }
        if (!hasLength) {
            sb.append(SipHeaders.CONTENT_LENGTH).append(": ").append(msg.body().length).append("\r\n");
        }
        sb.append("\r\n");
        byte[] head = sb.toString().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(head.length + msg.body().length);
        out.write(head, 0, head.length);
        out.write(msg.body(), 0, msg.body().length);
        return out.toByteArray();
    }
}
