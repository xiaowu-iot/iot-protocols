package io.github.xiaowuiot.protocol.gb28181.sip;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * From / To / Contact 头：{@code "显示名" <sip:...>;tag=xxx}，也可能是不带尖括号的 {@code sip:...;tag=xxx}。
 */
public final class SipAddress {

    private final String display;
    private final SipUri uri;
    private final Map<String, String> params;

    public SipAddress(SipUri uri, String tag) {
        this.display = null;
        this.uri = uri;
        this.params = new LinkedHashMap<>();
        if (tag != null) {
            params.put("tag", tag);
        }
    }

    private SipAddress(String display, SipUri uri, Map<String, String> params) {
        this.display = display;
        this.uri = uri;
        this.params = params;
    }

    public static SipAddress parse(String text) {
        String s = text.trim();
        int lt = s.indexOf('<');
        if (lt >= 0) {
            int gt = s.indexOf('>', lt);
            if (gt < 0) {
                throw new SipParseException("地址缺少 >：" + text);
            }
            String display = s.substring(0, lt).trim();
            display = display.isEmpty() ? null : Params.unquote(display);
            return new SipAddress(display, SipUri.parse(s.substring(lt + 1, gt)), Params.parse(s.substring(gt + 1)));
        }
        // 没有尖括号时，分号后面的参数属于头而不是 URI（RFC 3261 20.10）
        int semi = s.indexOf(';');
        SipUri uri = SipUri.parse(semi < 0 ? s : s.substring(0, semi));
        return new SipAddress(null, uri, semi < 0 ? new LinkedHashMap<String, String>() : Params.parse(s.substring(semi)));
    }

    public SipUri uri() {
        return uri;
    }

    public String display() {
        return display;
    }

    public String tag() {
        return params.get("tag");
    }

    public String param(String name) {
        return params.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    /** URI 里的用户部分，28181 里是 20 位编码。 */
    public String user() {
        return uri.user();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        if (display != null) {
            sb.append('"').append(display).append("\" ");
        }
        sb.append('<').append(uri).append('>').append(Params.format(params));
        return sb.toString();
    }
}
