package io.github.xiaowuiot.protocol.gb28181.cascade;

/**
 * 向一个上级平台注册的状态。
 */
public enum UpstreamState {
    /** 正在连接（TCP 建连） */
    CONNECTING,
    /** 已发 REGISTER，等应答（含 401 后带摘要重发） */
    REGISTERING,
    /** 注册成功，心跳正常 */
    REGISTERED,
    /** 失败（认证没通过、被拒、超时、连不上），等退避时间到了重试 */
    FAILED,
    /** 已移除或客户端已停止 */
    STOPPED
}
