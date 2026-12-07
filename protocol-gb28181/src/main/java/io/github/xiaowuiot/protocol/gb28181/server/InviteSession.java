package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sdp.Sdp;

/**
 * 一次点播的 SIP 会话（dialog）：INVITE 成功后建立，BYE 后结束。挂断要用到里面的 Call-ID、两端 tag 和设备的 Contact。
 */
public final class InviteSession {

    private final String deviceId;
    private final String channelId;
    private final String callId;
    private final String localTag;
    private final String remoteTag;
    private final String remoteTarget;
    private final long inviteCseq;
    private final String ssrc;
    private final Sdp offer;
    private final Sdp answer;
    private final long createdAt;

    InviteSession(String deviceId, String channelId, String callId, String localTag, String remoteTag,
                  String remoteTarget, long inviteCseq, String ssrc, Sdp offer, Sdp answer, long createdAt) {
        this.deviceId = deviceId;
        this.channelId = channelId;
        this.callId = callId;
        this.localTag = localTag;
        this.remoteTag = remoteTag;
        this.remoteTarget = remoteTarget;
        this.inviteCseq = inviteCseq;
        this.ssrc = ssrc;
        this.offer = offer;
        this.answer = answer;
        this.createdAt = createdAt;
    }

    public String deviceId() {
        return deviceId;
    }

    public String channelId() {
        return channelId;
    }

    public String callId() {
        return callId;
    }

    String localTag() {
        return localTag;
    }

    String remoteTag() {
        return remoteTag;
    }

    String remoteTarget() {
        return remoteTarget;
    }

    long inviteCseq() {
        return inviteCseq;
    }

    /** 平台要求的 SSRC（INVITE 里的 y=） */
    public String ssrc() {
        return ssrc;
    }

    /** 设备应答里的 SSRC：有的设备不按平台给的来，以它为准，没写时用平台给的 */
    public String answerSsrc() {
        String s = answer == null ? null : answer.ssrc();
        return s == null || s.isEmpty() ? ssrc : s;
    }

    public Sdp offer() {
        return offer;
    }

    public Sdp answer() {
        return answer;
    }

    public long createdAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return deviceId + "/" + channelId + " " + callId;
    }
}
