package io.github.xiaowuiot.protocol.gb28181.sip;

/**
 * SIP 应答。
 */
public class SipResponse extends SipMessage {

    public static final int TRYING = 100;
    public static final int OK = 200;
    public static final int BAD_REQUEST = 400;
    public static final int UNAUTHORIZED = 401;
    public static final int FORBIDDEN = 403;
    public static final int NOT_FOUND = 404;
    public static final int REQUEST_TIMEOUT = 408;
    public static final int CALL_DOES_NOT_EXIST = 481;
    public static final int BUSY_HERE = 486;
    public static final int REQUEST_TERMINATED = 487;
    public static final int SERVER_ERROR = 500;

    private final int status;
    private final String reason;

    public SipResponse(int status, String reason) {
        this.status = status;
        this.reason = reason == null ? reasonOf(status) : reason;
    }

    public int status() {
        return status;
    }

    public String reason() {
        return reason;
    }

    public boolean isProvisional() {
        return status < 200;
    }

    public boolean isSuccess() {
        return status >= 200 && status < 300;
    }

    @Override
    public boolean isRequest() {
        return false;
    }

    @Override
    public String startLine() {
        return SipCodec.VERSION + " " + status + " " + reason;
    }

    static String reasonOf(int status) {
        switch (status) {
            case 100:
                return "Trying";
            case 180:
                return "Ringing";
            case 200:
                return "OK";
            case 400:
                return "Bad Request";
            case 401:
                return "Unauthorized";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 408:
                return "Request Timeout";
            case 481:
                return "Call/Transaction Does Not Exist";
            case 486:
                return "Busy Here";
            case 487:
                return "Request Terminated";
            case 488:
                return "Not Acceptable Here";
            case 500:
                return "Server Internal Error";
            case 501:
                return "Not Implemented";
            case 503:
                return "Service Unavailable";
            default:
                return status < 200 ? "Provisional" : status < 300 ? "OK" : "Error";
        }
    }
}
