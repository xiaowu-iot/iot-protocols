package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sip.Transport;
import io.netty.channel.Channel;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一台注册上来的国标设备（NVR、IPC、车载云台……）。
 * <p>
 * UDP 设备没有自己的连接，平台按注册时的来源地址给它发；TCP 设备用它自己的那条连接发。
 * 每次注册（含刷新）都会更新来源地址，设备换了网络、NAT 映射变了也能找到。
 */
public final class SipDevice {

    private final String deviceId;
    private volatile Transport transport;
    private volatile InetSocketAddress remote;
    private volatile Channel channel;
    private final long registeredAt;
    private volatile long expiresAt;
    private volatile long lastKeepaliveAt;
    private volatile String userAgent;
    private volatile String authAlgorithm;
    private volatile String versionHeader;
    private final AtomicLong cseq = new AtomicLong(1);
    private final Map<String, Object> attributes = new ConcurrentHashMap<>();

    SipDevice(String deviceId, Transport transport, InetSocketAddress remote, Channel channel, long now) {
        this.deviceId = deviceId;
        this.transport = transport;
        this.remote = remote;
        this.channel = channel;
        this.registeredAt = now;
        this.lastKeepaliveAt = now;
    }

    void refresh(Transport transport, InetSocketAddress remote, Channel channel, long expiresAt, long now) {
        this.transport = transport;
        this.remote = remote;
        this.channel = channel;
        this.expiresAt = expiresAt;
        this.lastKeepaliveAt = now;
    }

    void keepalive(long now) {
        this.lastKeepaliveAt = now;
    }

    void info(String userAgent, String authAlgorithm, String versionHeader) {
        this.userAgent = userAgent;
        this.authAlgorithm = authAlgorithm;
        this.versionHeader = versionHeader;
    }

    long nextCseq() {
        return cseq.getAndIncrement();
    }

    public String deviceId() {
        return deviceId;
    }

    public Transport transport() {
        return transport;
    }

    /** 注册时的来源地址（经过 NAT 时是公网映射地址） */
    public InetSocketAddress remote() {
        return remote;
    }

    /** TCP 设备是它自己的连接，UDP 设备是平台共用的 UDP 通道 */
    public Channel channel() {
        return channel;
    }

    public long registeredAt() {
        return registeredAt;
    }

    /** 注册到期时间（毫秒时间戳），到期没刷新就算离线 */
    public long expiresAt() {
        return expiresAt;
    }

    public long lastKeepaliveAt() {
        return lastKeepaliveAt;
    }

    public String userAgent() {
        return userAgent;
    }

    /** 注册鉴权用的摘要算法（MD5 / SHA-256），没鉴权的为 null */
    public String authAlgorithm() {
        return authAlgorithm;
    }

    /** 注册请求里 X-GB-Ver 头的原值，没带为 null */
    public String versionHeader() {
        return versionHeader;
    }

    /**
     * 按注册时的信息判断设备遵循的标准版本，判断依据见 {@link GbVersion#detect}。
     */
    public GbVersion version() {
        return GbVersion.detect(versionHeader, authAlgorithm);
    }

    @SuppressWarnings("unchecked")
    public <T> T getAttribute(String name) {
        return (T) attributes.get(name);
    }

    public void setAttribute(String name, Object value) {
        if (value == null) {
            attributes.remove(name);
        } else {
            attributes.put(name, value);
        }
    }

    @Override
    public String toString() {
        return deviceId + "(" + transport + " " + remote + ")";
    }
}
