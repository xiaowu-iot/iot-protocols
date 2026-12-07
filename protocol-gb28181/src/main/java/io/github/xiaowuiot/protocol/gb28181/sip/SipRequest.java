package io.github.xiaowuiot.protocol.gb28181.sip;

/**
 * SIP 请求。28181 用到的方法：REGISTER、MESSAGE、INVITE、ACK、BYE、CANCEL、SUBSCRIBE、NOTIFY、INFO、OPTIONS。
 */
public class SipRequest extends SipMessage {

    public static final String REGISTER = "REGISTER";
    public static final String MESSAGE = "MESSAGE";
    public static final String INVITE = "INVITE";
    public static final String ACK = "ACK";
    public static final String BYE = "BYE";
    public static final String CANCEL = "CANCEL";
    public static final String SUBSCRIBE = "SUBSCRIBE";
    public static final String NOTIFY = "NOTIFY";
    public static final String INFO = "INFO";
    public static final String OPTIONS = "OPTIONS";

    private final String method;
    private final String requestUri;

    public SipRequest(String method, String requestUri) {
        this.method = method;
        this.requestUri = requestUri;
    }

    public String method() {
        return method;
    }

    public String requestUri() {
        return requestUri;
    }

    @Override
    public boolean isRequest() {
        return true;
    }

    @Override
    public String startLine() {
        return method + " " + requestUri + " " + SipCodec.VERSION;
    }

    /**
     * 按 RFC 3261 8.2.6 给这条请求构造应答：复制 Via、From、To、Call-ID、CSeq，To 没有 tag 时可以带上 {@code toTag}。
     */
    public SipResponse createResponse(int status, String reason, String toTag) {
        SipResponse r = new SipResponse(status, reason == null ? SipResponse.reasonOf(status) : reason);
        for (String v : headers(SipHeaders.VIA)) {
            r.addHeader(SipHeaders.VIA, v);
        }
        r.addHeader(SipHeaders.FROM, header(SipHeaders.FROM));
        String to = header(SipHeaders.TO);
        if (to != null && toTag != null && SipAddress.parse(to).tag() == null) {
            to = to + ";tag=" + toTag;
        }
        r.addHeader(SipHeaders.TO, to);
        r.addHeader(SipHeaders.CALL_ID, callId());
        r.addHeader(SipHeaders.CSEQ, header(SipHeaders.CSEQ));
        return r;
    }

    public SipResponse createResponse(int status) {
        return createResponse(status, null, null);
    }
}
