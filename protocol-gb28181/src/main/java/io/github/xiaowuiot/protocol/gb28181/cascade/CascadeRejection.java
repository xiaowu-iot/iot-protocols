package io.github.xiaowuiot.protocol.gb28181.cascade;

/**
 * 上层拒绝点播时让 future 以它失败，客户端按 {@link #status()} 回失败应答（其他异常一律回 500）。
 */
public class CascadeRejection extends RuntimeException {

    public static final int NOT_FOUND = 404;
    public static final int REQUEST_TIMEOUT = 408;
    public static final int TEMPORARILY_UNAVAILABLE = 480;
    public static final int BUSY_HERE = 486;
    public static final int NOT_ACCEPTABLE_HERE = 488;
    public static final int SERVER_ERROR = 500;

    private final int status;
    private final String reason;

    /**
     * @param status SIP 状态码（4xx / 5xx / 6xx）
     * @param reason 应答起始行里的原因短语，为 null 时按状态码取默认值
     */
    public CascadeRejection(int status, String reason, String message) {
        super(message);
        this.status = status < 400 ? SERVER_ERROR : status;
        this.reason = reason;
    }

    public CascadeRejection(int status, String message) {
        this(status, null, message);
    }

    public int status() {
        return status;
    }

    public String reason() {
        if (reason != null) {
            return reason;
        }
        switch (status) {
            case 480:
                return "Temporarily Unavailable";
            case 488:
                return "Not Acceptable Here";
            default:
                return null;
        }
    }
}
