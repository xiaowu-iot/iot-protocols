package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.Transport;

import java.net.InetSocketAddress;

/**
 * 收发的每一条 SIP 报文，原始报文记录、抓包用。在 IO 线程里调用，不能阻塞。
 */
public interface SipTap {

    SipTap NONE = new SipTap() {
        @Override
        public void onMessage(boolean inbound, String deviceId, Transport transport, InetSocketAddress remote,
                              SipMessage message, byte[] wire) {
        }
    };

    /**
     * @param inbound  true 设备发来，false 平台发出
     * @param deviceId 对端设备编码（按 From / To 判断），不知道时为 null
     * @param wire     线路上的原始字节
     */
    void onMessage(boolean inbound, String deviceId, Transport transport, InetSocketAddress remote,
                   SipMessage message, byte[] wire);

    /** 收到解析不了的数据 */
    default void onMalformed(Transport transport, InetSocketAddress remote, byte[] wire, String problem) {
    }
}
