package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;

/**
 * 点播参数：设备把流推到哪里。
 */
public final class InviteRequest {

    final String mediaIp;
    final int mediaPort;
    final String ssrc;
    final MediaTransport transport;
    final String sessionName;

    /**
     * @param mediaIp   流媒体服务器对设备可达的地址（NAT 后面填公网地址）
     * @param mediaPort 收流端口
     * @param ssrc      10 位十进制 SSRC（{@link io.github.xiaowuiot.protocol.gb28181.sdp.SsrcAllocator}）
     */
    public InviteRequest(String mediaIp, int mediaPort, String ssrc, MediaTransport transport) {
        this(mediaIp, mediaPort, ssrc, transport, "Play");
    }

    public InviteRequest(String mediaIp, int mediaPort, String ssrc, MediaTransport transport, String sessionName) {
        this.mediaIp = mediaIp;
        this.mediaPort = mediaPort;
        this.ssrc = ssrc;
        this.transport = transport;
        this.sessionName = sessionName;
    }
}
