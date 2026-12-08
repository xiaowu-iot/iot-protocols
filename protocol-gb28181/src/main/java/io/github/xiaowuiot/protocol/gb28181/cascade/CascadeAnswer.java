package io.github.xiaowuiot.protocol.gb28181.cascade;

/**
 * 上层准备好推流后给点播的应答：写进 200 OK 的 SDP。
 */
public final class CascadeAnswer {

    public final String ip;
    public final int port;
    public final String ssrc;

    /**
     * @param ip   发流地址（流媒体服务器对上级可达的地址）
     * @param port 发流端口；TCP 由上级来连时是这边监听的端口
     * @param ssrc 实际用的 SSRC，为 null 时用上级给的
     */
    public CascadeAnswer(String ip, int port, String ssrc) {
        if (ip == null || ip.isEmpty()) {
            throw new IllegalArgumentException("ip");
        }
        this.ip = ip;
        this.port = port;
        this.ssrc = ssrc;
    }
}
