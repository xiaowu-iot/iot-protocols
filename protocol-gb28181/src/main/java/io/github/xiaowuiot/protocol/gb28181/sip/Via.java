package io.github.xiaowuiot.protocol.gb28181.sip;

import java.util.Locale;
import java.util.Map;

/**
 * Via 头：{@code SIP/2.0/UDP host:port;rport;branch=z9hG4bK...;received=...}。
 */
public final class Via {

    /** RFC 3261 事务 branch 的固定前缀 */
    public static final String MAGIC = "z9hG4bK";

    private final String transport;
    private final String host;
    private final int port;
    private final Map<String, String> params;

    private Via(String transport, String host, int port, Map<String, String> params) {
        this.transport = transport;
        this.host = host;
        this.port = port;
        this.params = params;
    }

    public static Via parse(String text) {
        String s = text.trim();
        int sp = indexOfWhitespace(s);
        if (sp < 0) {
            throw new SipParseException("Via 格式不对：" + text);
        }
        String protocol = s.substring(0, sp);
        int slash = protocol.lastIndexOf('/');
        String transport = (slash < 0 ? protocol : protocol.substring(slash + 1)).toUpperCase(Locale.ROOT);
        String rest = s.substring(sp).trim();
        int semi = rest.indexOf(';');
        String sentBy = (semi < 0 ? rest : rest.substring(0, semi)).trim();
        Map<String, String> params = Params.parse(semi < 0 ? null : rest.substring(semi));
        String host = sentBy;
        int port = -1;
        int colon = sentBy.lastIndexOf(':');
        if (colon > 0 && sentBy.indexOf(']') < colon) {
            host = sentBy.substring(0, colon);
            try {
                port = Integer.parseInt(sentBy.substring(colon + 1).trim());
            } catch (NumberFormatException e) {
                throw new SipParseException("Via 端口不对：" + text);
            }
        }
        return new Via(transport, host, port, params);
    }

    /** 新建一个 Via，带 rport（让对方按实际来源端口回应答，穿 NAT 用）。 */
    public static String format(String transport, String host, int port, String branch) {
        return "SIP/2.0/" + transport + " " + host + ":" + port + ";rport;branch=" + branch;
    }

    static int firstComma(String v) {
        java.util.List<String> parts = Params.splitOutsideQuotes(v, ',');
        return parts.size() <= 1 ? -1 : parts.get(0).length();
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    public String transport() {
        return transport;
    }

    public String host() {
        return host;
    }

    /** 没写端口返回 -1。 */
    public int port() {
        return port;
    }

    public String branch() {
        return params.get("branch");
    }

    public String received() {
        return params.get("received");
    }

    /** rport 参数：没有返回 null，有但没值返回空串。 */
    public String rport() {
        return params.get("rport");
    }

    public String param(String name) {
        return params.get(name.toLowerCase(Locale.ROOT));
    }
}
