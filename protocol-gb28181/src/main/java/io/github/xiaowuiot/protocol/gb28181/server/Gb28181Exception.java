package io.github.xiaowuiot.protocol.gb28181.server;

/**
 * 平台向设备发请求失败的原因。
 */
public class Gb28181Exception extends RuntimeException {

    public enum Kind {
        /** 设备没注册 / 已离线 */
        OFFLINE,
        /** 设备没有在超时时间内应答 */
        TIMEOUT,
        /** 设备回了失败应答（看 {@link #status()}） */
        REJECTED,
        /** 应答内容不对（比如 INVITE 的 200 OK 没有 SDP） */
        BAD_RESPONSE,
        /** 服务没启动或已停止 */
        STOPPED
    }

    private final Kind kind;
    private final int status;

    public Gb28181Exception(Kind kind, String message) {
        this(kind, 0, message);
    }

    public Gb28181Exception(Kind kind, int status, String message) {
        super(message);
        this.kind = kind;
        this.status = status;
    }

    public Kind kind() {
        return kind;
    }

    /** 设备回的 SIP 状态码，不是 {@link Kind#REJECTED} 时为 0 */
    public int status() {
        return status;
    }
}
