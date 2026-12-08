package io.github.xiaowuiot.protocol.gb28181.cascade;

import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;
import io.github.xiaowuiot.protocol.gb28181.sdp.Sdp;

/**
 * 上级发来的点播请求（INVITE）。
 */
public final class CascadeInvite {

    private final String upstreamKey;
    private final String callId;
    private final String channelId;
    private final Sdp offer;
    private final String ssrc;
    private final long receivedAt;

    CascadeInvite(String upstreamKey, String callId, String channelId, Sdp offer, String ssrc, long receivedAt) {
        this.upstreamKey = upstreamKey;
        this.callId = callId;
        this.channelId = channelId;
        this.offer = offer;
        this.ssrc = ssrc;
        this.receivedAt = receivedAt;
    }

    public String upstreamKey() {
        return upstreamKey;
    }

    /** 这次点播的 Call-ID，挂断用 */
    public String callId() {
        return callId;
    }

    /** 点播的通道编码（请求地址里的用户部分） */
    public String channelId() {
        return channelId;
    }

    public Sdp offer() {
        return offer;
    }

    /** Play（实时）/ Playback（回放）/ Download（下载） */
    public String sessionName() {
        String s = offer.sessionName();
        return s == null ? "Play" : s.trim();
    }

    /** 上级的收流地址 */
    public String mediaIp() {
        return offer.connectionAddress();
    }

    /** 上级的收流端口（TCP 且上级主动连时是上级本地端口，没有意义） */
    public int mediaPort() {
        return offer.mediaPort();
    }

    /**
     * 传输方式，站在上级看：UDP；TCP_PASSIVE 上级监听、这边去连；TCP_ACTIVE 上级来连、这边监听。
     */
    public MediaTransport transport() {
        return offer.transport();
    }

    /** y= 行或 Subject 里的 SSRC，都没有为 null */
    public String ssrc() {
        return ssrc;
    }

    public long receivedAt() {
        return receivedAt;
    }

    @Override
    public String toString() {
        return channelId + " → " + mediaIp() + ":" + mediaPort() + "（" + transport() + "，SSRC " + ssrc + "）";
    }
}
