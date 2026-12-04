package io.github.xiaowuiot.protocol.jt809;

/**
 * 一条 809 消息：数据头 + 已解析的数据体。
 * <pre>
 * 头标识 0x5B | 数据头 22 字节（2019 版 30 字节）| 数据体 | CRC 校验码 WORD | 尾标识 0x5D
 * 数据头：数据长度 UINT32（整包长度，含头尾标识）| 报文序列号 UINT32 | 业务数据类型 UINT16
 *        | 下级平台接入码 UINT32 | 协议版本号 BYTES[3] | 报文加密标识 BYTE | 数据加密的密钥 UINT32
 *        | [2019 版] 时间戳 UINT64（UTC 秒数）
 * </pre>
 */
public class Jt809Message {

    // ===== 链路管理：主链路（下级平台连上级平台） =====
    public static final int UP_CONNECT_REQ = 0x1001;
    public static final int UP_CONNECT_RSP = 0x1002;
    public static final int UP_DISCONNECT_REQ = 0x1003;
    public static final int UP_DISCONNECT_RSP = 0x1004;
    public static final int UP_LINKTEST_REQ = 0x1005;
    public static final int UP_LINKTEST_RSP = 0x1006;
    /**
     * 主链路断开通知：主链路断了，下级平台通过从链路告诉上级平台。数据体：错误代码 BYTE（0 主链路断开，1 其他原因）
     */
    public static final int UP_DISCONNECT_INFORM = 0x1007;
    /**
     * 下级平台主动关闭主从链路通知。数据体：原因 BYTE（0 网关重启，1 其他原因）
     */
    public static final int UP_CLOSELINK_INFORM = 0x1008;

    // ===== 链路管理：从链路（上级平台连下级平台） =====
    public static final int DOWN_CONNECT_REQ = 0x9001;
    public static final int DOWN_CONNECT_RSP = 0x9002;
    /**
     * 从链路注销请求。数据体：校验码 UINT32
     */
    public static final int DOWN_DISCONNECT_REQ = 0x9003;
    /**
     * 从链路注销应答，没有数据体
     */
    public static final int DOWN_DISCONNECT_RSP = 0x9004;
    public static final int DOWN_LINKTEST_REQ = 0x9005;
    public static final int DOWN_LINKTEST_RSP = 0x9006;
    /**
     * 从链路断开通知：上级平台连不上（或断开了）从链路，通过主链路告诉下级平台。
     * 数据体：错误代码 BYTE（0 连不上下级平台给的 IP 和端口，1 上级平台客户端与下级平台服务端断开，2 其他原因）
     */
    public static final int DOWN_DISCONNECT_INFORM = 0x9007;
    /**
     * 上级平台主动关闭链路通知。数据体：原因 BYTE（0 网关重启，1 其他原因）
     */
    public static final int DOWN_CLOSELINK_INFORM = 0x9008;

    // ===== 业务 =====
    /**
     * 主链路动态信息交换：车辆定位等，子业务见 {@link io.github.xiaowuiot.protocol.jt809.body.ExgMsg}
     */
    public static final int UP_EXG_MSG = 0x1200;
    /**
     * 从链路动态信息交换：上级平台向下级平台交换车辆定位、静态信息等，信封和 0x1200 一样
     */
    public static final int DOWN_EXG_MSG = 0x9200;
    public static final int UP_PLATFORM_MSG = 0x1300;
    public static final int DOWN_PLATFORM_MSG = 0x9300;
    public static final int UP_WARN_MSG = 0x1400;
    public static final int DOWN_WARN_MSG = 0x9400;
    public static final int UP_CTRL_MSG = 0x1500;
    public static final int DOWN_CTRL_MSG = 0x9500;
    public static final int UP_BASE_MSG = 0x1600;
    public static final int DOWN_BASE_MSG = 0x9600;
    /**
     * 接收车辆定位信息数量通知（从链路）
     */
    public static final int DOWN_TOTAL_RECV_BACK_MSG = 0x9101;

    private final int msgId;
    private long serialNo;
    private long accessCode;
    /** 2019 版数据头里的 UTC 时间戳（秒），2011 版为 0 */
    private long timestamp;
    private final Object body;

    public Jt809Message(int msgId, Object body) {
        this(msgId, 0, body);
    }

    public Jt809Message(int msgId, long serialNo, Object body) {
        this.msgId = msgId;
        this.serialNo = serialNo;
        this.body = body;
    }

    public int getMsgId() {
        return msgId;
    }

    public long getSerialNo() {
        return serialNo;
    }

    public void setSerialNo(long serialNo) {
        this.serialNo = serialNo;
    }

    /**
     * 下级平台接入码，解码时从数据头里取出，上级平台用它核对是哪个下级平台
     */
    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public long getAccessCode() {
        return accessCode;
    }

    public void setAccessCode(long accessCode) {
        this.accessCode = accessCode;
    }

    @SuppressWarnings("unchecked")
    public <T> T getBody() {
        return (T) body;
    }

    @Override
    public String toString() {
        return String.format("Jt809Message{0x%04X, sn=%d, %s}", msgId, serialNo, body);
    }
}
