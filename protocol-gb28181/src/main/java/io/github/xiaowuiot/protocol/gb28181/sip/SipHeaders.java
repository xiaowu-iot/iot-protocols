package io.github.xiaowuiot.protocol.gb28181.sip;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * SIP 头名：常量、紧凑形式（RFC 3261 7.3.3）和规范大小写。
 * <p>
 * 解析时头名统一换成规范写法（{@code call-id}、{@code i} 都变成 {@code Call-ID}），后面按名字取值时不用再管大小写和缩写。
 */
public final class SipHeaders {

    public static final String VIA = "Via";
    public static final String FROM = "From";
    public static final String TO = "To";
    public static final String CALL_ID = "Call-ID";
    public static final String CSEQ = "CSeq";
    public static final String CONTACT = "Contact";
    public static final String MAX_FORWARDS = "Max-Forwards";
    public static final String EXPIRES = "Expires";
    public static final String CONTENT_TYPE = "Content-Type";
    public static final String CONTENT_LENGTH = "Content-Length";
    public static final String USER_AGENT = "User-Agent";
    public static final String SERVER = "Server";
    public static final String DATE = "Date";
    public static final String AUTHORIZATION = "Authorization";
    public static final String WWW_AUTHENTICATE = "WWW-Authenticate";
    public static final String SUBJECT = "Subject";
    public static final String EVENT = "Event";
    public static final String SUBSCRIPTION_STATE = "Subscription-State";
    public static final String ALLOW = "Allow";
    public static final String SUPPORTED = "Supported";
    public static final String ROUTE = "Route";
    public static final String RECORD_ROUTE = "Record-Route";
    /** 标准版本标识，见版本差异清单 */
    public static final String X_GB_VER = "X-GB-Ver";

    private static final Map<String, String> CANONICAL = new HashMap<>();

    static {
        for (String h : new String[]{VIA, FROM, TO, CALL_ID, CSEQ, CONTACT, MAX_FORWARDS, EXPIRES, CONTENT_TYPE,
                CONTENT_LENGTH, USER_AGENT, SERVER, DATE, AUTHORIZATION, WWW_AUTHENTICATE, SUBJECT, EVENT,
                SUBSCRIPTION_STATE, ALLOW, SUPPORTED, ROUTE, RECORD_ROUTE, X_GB_VER, "Content-Encoding",
                "Proxy-Authenticate", "Proxy-Authorization", "Require", "Unsupported", "Reason", "Warning",
                "Accept", "Min-Expires", "Retry-After"}) {
            CANONICAL.put(h.toLowerCase(Locale.ROOT), h);
        }
        CANONICAL.put("v", VIA);
        CANONICAL.put("f", FROM);
        CANONICAL.put("t", TO);
        CANONICAL.put("i", CALL_ID);
        CANONICAL.put("m", CONTACT);
        CANONICAL.put("c", CONTENT_TYPE);
        CANONICAL.put("l", CONTENT_LENGTH);
        CANONICAL.put("s", SUBJECT);
        CANONICAL.put("e", "Content-Encoding");
        CANONICAL.put("k", SUPPORTED);
        CANONICAL.put("o", EVENT);
    }

    private SipHeaders() {
    }

    /** 规范写法；不认识的头名原样返回。 */
    public static String canonical(String name) {
        String c = CANONICAL.get(name.toLowerCase(Locale.ROOT));
        return c != null ? c : name;
    }
}
