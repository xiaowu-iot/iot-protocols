package io.github.xiaowuiot.protocol.gb28181.cascade;

/**
 * 一个上级平台的运行状态快照。时间都是毫秒时间戳，没有为 0。
 */
public final class UpstreamStatus {

    private final String key;
    private final UpstreamState state;
    private final String reason;
    private final long registeredAt;
    private final long expiresAt;
    private final long lastKeepaliveAt;
    private final int keepaliveMisses;
    private final int invites;
    private final int subscriptions;
    private final long nextRetryAt;

    UpstreamStatus(String key, UpstreamState state, String reason, long registeredAt, long expiresAt,
                   long lastKeepaliveAt, int keepaliveMisses, int invites, int subscriptions, long nextRetryAt) {
        this.key = key;
        this.state = state;
        this.reason = reason;
        this.registeredAt = registeredAt;
        this.expiresAt = expiresAt;
        this.lastKeepaliveAt = lastKeepaliveAt;
        this.keepaliveMisses = keepaliveMisses;
        this.invites = invites;
        this.subscriptions = subscriptions;
        this.nextRetryAt = nextRetryAt;
    }

    public String key() {
        return key;
    }

    public UpstreamState state() {
        return state;
    }

    /** 最近一次失败的原因，正常时为 null */
    public String reason() {
        return reason;
    }

    /** 这次注册成功的时间（刷新不改） */
    public long registeredAt() {
        return registeredAt;
    }

    public long expiresAt() {
        return expiresAt;
    }

    public long lastKeepaliveAt() {
        return lastKeepaliveAt;
    }

    public int keepaliveMisses() {
        return keepaliveMisses;
    }

    /** 当前点播会话数（含还没应答的） */
    public int invites() {
        return invites;
    }

    /** 当前移动位置订阅数 */
    public int subscriptions() {
        return subscriptions;
    }

    /** 失败后下次重试的时间 */
    public long nextRetryAt() {
        return nextRetryAt;
    }

    @Override
    public String toString() {
        return key + " " + state + (reason == null ? "" : "（" + reason + "）");
    }
}
