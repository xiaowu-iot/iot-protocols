package io.github.xiaowuiot.protocol.gb28181.sdp;

/**
 * 媒体流传输方式（站在平台收流端看）。
 */
public enum MediaTransport {
    /** RTP over UDP */
    UDP,
    /** TCP 被动：平台（流媒体服务器）监听，设备主动连上来推流；SDP 里平台写 a=setup:passive */
    TCP_PASSIVE,
    /** TCP 主动：设备监听，平台去连；SDP 里平台写 a=setup:active */
    TCP_ACTIVE;

    public boolean tcp() {
        return this != UDP;
    }
}
