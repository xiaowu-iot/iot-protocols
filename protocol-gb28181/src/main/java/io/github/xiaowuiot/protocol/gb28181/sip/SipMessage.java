package io.github.xiaowuiot.protocol.gb28181.sip;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * SIP 报文（请求或应答）：起始行 + 头 + 正文。
 * <p>
 * 头按出现顺序保存，同名头可以有多个（Via）。头名在解析时已换成规范写法，按名字取值不区分大小写。
 * 正文保存原始字节：MANSCDP 的字符集写在 XML 声明里（GB2312 / GBK / UTF-8 都有），由上层按声明解码。
 * <p>
 * 不是线程安全的：一条报文在一个线程里构造、编码，交出去之后不要再改。
 */
public abstract class SipMessage {

    private static final byte[] EMPTY = new byte[0];

    private final List<String[]> headers = new ArrayList<>();
    private byte[] body = EMPTY;
    private byte[] wire;

    public abstract boolean isRequest();

    /** 起始行，不含换行。 */
    public abstract String startLine();

    // ---------------- 头 ----------------

    /** 第一个同名头的值，没有返回 null。 */
    public String header(String name) {
        String n = SipHeaders.canonical(name);
        for (String[] h : headers) {
            if (h[0].equalsIgnoreCase(n)) {
                return h[1];
            }
        }
        return null;
    }

    /** 所有同名头的值，按出现顺序。 */
    public List<String> headers(String name) {
        String n = SipHeaders.canonical(name);
        List<String> out = new ArrayList<>(2);
        for (String[] h : headers) {
            if (h[0].equalsIgnoreCase(n)) {
                out.add(h[1]);
            }
        }
        return out;
    }

    /** 全部头（名、值），按出现顺序，只读。 */
    public List<String[]> allHeaders() {
        return Collections.unmodifiableList(headers);
    }

    /** 追加一个头（同名的不覆盖）。 */
    public SipMessage addHeader(String name, Object value) {
        headers.add(new String[]{SipHeaders.canonical(name), String.valueOf(value)});
        return this;
    }

    /** 设置头：去掉所有同名头，放在第一个同名头原来的位置（没有就追加）。 */
    public SipMessage setHeader(String name, Object value) {
        String n = SipHeaders.canonical(name);
        int at = -1;
        for (int i = headers.size() - 1; i >= 0; i--) {
            if (headers.get(i)[0].equalsIgnoreCase(n)) {
                headers.remove(i);
                at = i;
            }
        }
        String[] h = {n, String.valueOf(value)};
        if (at < 0) {
            headers.add(h);
        } else {
            headers.add(at, h);
        }
        return this;
    }

    public SipMessage removeHeader(String name) {
        String n = SipHeaders.canonical(name);
        headers.removeIf(h -> h[0].equalsIgnoreCase(n));
        return this;
    }

    // ---------------- 常用头 ----------------

    public String callId() {
        return header(SipHeaders.CALL_ID);
    }

    public CSeq cseq() {
        String v = header(SipHeaders.CSEQ);
        return v == null ? null : CSeq.parse(v);
    }

    public SipAddress from() {
        String v = header(SipHeaders.FROM);
        return v == null ? null : SipAddress.parse(v);
    }

    public SipAddress to() {
        String v = header(SipHeaders.TO);
        return v == null ? null : SipAddress.parse(v);
    }

    /** 最上面的 Via（应答按它原路返回、事务按它的 branch 匹配）。 */
    public Via topVia() {
        String v = header(SipHeaders.VIA);
        if (v == null) {
            return null;
        }
        // 一个 Via 头里可以用逗号写多个，取第一个
        int comma = Via.firstComma(v);
        return Via.parse(comma < 0 ? v : v.substring(0, comma));
    }

    public String contentType() {
        return header(SipHeaders.CONTENT_TYPE);
    }

    /** Expires 头的秒数，没有或写错返回 -1。 */
    public int expires() {
        String v = header(SipHeaders.EXPIRES);
        if (v == null) {
            return -1;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ---------------- 正文 ----------------

    public byte[] body() {
        return body;
    }

    /** 设置正文并更新 Content-Type、Content-Length。 */
    public SipMessage body(String contentType, byte[] body) {
        this.body = body == null ? EMPTY : body;
        if (contentType != null && this.body.length > 0) {
            setHeader(SipHeaders.CONTENT_TYPE, contentType);
        } else {
            removeHeader(SipHeaders.CONTENT_TYPE);
        }
        setHeader(SipHeaders.CONTENT_LENGTH, this.body.length);
        return this;
    }

    /** 解析时用：只放正文，不改头。 */
    void rawBody(byte[] body) {
        this.body = body == null ? EMPTY : body;
    }

    public String bodyText(Charset charset) {
        return new String(body, charset);
    }

    public boolean hasBody() {
        return body.length > 0;
    }

    /** 编码成线路上的字节。 */
    public byte[] encode() {
        return SipCodec.encode(this);
    }

    /** 解析出来的报文：收到时的原始字节（原始报文记录用）；自己构造的报文返回 null。 */
    public byte[] wire() {
        return wire;
    }

    void wire(byte[] wire) {
        this.wire = wire;
    }

    @Override
    public String toString() {
        return new String(encode(), StandardCharsets.UTF_8);
    }
}
