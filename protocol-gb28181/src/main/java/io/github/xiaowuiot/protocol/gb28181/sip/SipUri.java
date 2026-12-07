package io.github.xiaowuiot.protocol.gb28181.sip;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SIP URI：{@code sip:user@host:port;params}。28181 里 user 是 20 位编码，host 是 IP 或 10 位域编码。
 */
public final class SipUri {

    private final String scheme;
    private final String user;
    private final String host;
    private final int port;
    private final Map<String, String> params;

    public SipUri(String user, String host, int port) {
        this("sip", user, host, port, new LinkedHashMap<String, String>());
    }

    private SipUri(String scheme, String user, String host, int port, Map<String, String> params) {
        this.scheme = scheme;
        this.user = user;
        this.host = host;
        this.port = port;
        this.params = params;
    }

    public static SipUri parse(String text) {
        String s = text.trim();
        if (s.startsWith("<") && s.endsWith(">")) {
            s = s.substring(1, s.length() - 1);
        }
        int colon = s.indexOf(':');
        if (colon < 0) {
            throw new SipParseException("不是 SIP URI：" + text);
        }
        String scheme = s.substring(0, colon);
        String rest = s.substring(colon + 1);
        // 去掉 ?headers
        int q = rest.indexOf('?');
        if (q >= 0) {
            rest = rest.substring(0, q);
        }
        Map<String, String> params = new LinkedHashMap<>();
        int semi = rest.indexOf(';');
        if (semi >= 0) {
            params = Params.parse(rest.substring(semi));
            rest = rest.substring(0, semi);
        }
        String user = null;
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            user = rest.substring(0, at);
            // user:password 只取 user
            int uc = user.indexOf(':');
            if (uc >= 0) {
                user = user.substring(0, uc);
            }
            rest = rest.substring(at + 1);
        }
        String host = rest;
        int port = -1;
        if (rest.startsWith("[")) {
            int end = rest.indexOf(']');
            host = rest.substring(0, end + 1);
            if (end + 1 < rest.length() && rest.charAt(end + 1) == ':') {
                port = parsePort(rest.substring(end + 2), text);
            }
        } else {
            int pc = rest.lastIndexOf(':');
            if (pc >= 0) {
                host = rest.substring(0, pc);
                port = parsePort(rest.substring(pc + 1), text);
            }
        }
        return new SipUri(scheme, user, host, port, params);
    }

    private static int parsePort(String s, String text) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new SipParseException("SIP URI 端口不对：" + text);
        }
    }

    public String scheme() {
        return scheme;
    }

    public String user() {
        return user;
    }

    public String host() {
        return host;
    }

    /** 没写端口返回 -1。 */
    public int port() {
        return port;
    }

    public String param(String name) {
        return params.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    public SipUri withParam(String name, String value) {
        Map<String, String> p = new LinkedHashMap<>(params);
        p.put(name, value);
        return new SipUri(scheme, user, host, port, p);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(scheme).append(':');
        if (user != null) {
            sb.append(user).append('@');
        }
        sb.append(host);
        if (port > 0) {
            sb.append(':').append(port);
        }
        sb.append(Params.format(params));
        return sb.toString();
    }
}
