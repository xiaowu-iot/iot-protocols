package io.github.xiaowuiot.protocol.gb28181.cascade;

import io.github.xiaowuiot.protocol.gb28181.manscdp.GbCode;
import io.github.xiaowuiot.protocol.gb28181.sip.Transport;

/**
 * 一个上级平台的连接参数（不可变）。本平台以下级平台的身份向它注册。
 * <pre>
 * Upstream u = Upstream.builder("city")
 *         .server("34010000002000000001", "192.168.1.20", 5060).transport(Transport.UDP)
 *         .local("34020000002000000001", "12345678")
 *         .build();
 * </pre>
 */
public final class Upstream {

    private final String key;
    private final String serverId;
    private final String serverDomain;
    private final String serverHost;
    private final int serverPort;
    private final Transport transport;
    private final String localId;
    private final String username;
    private final String password;
    private final int expires;
    private final int keepaliveInterval;
    private final int keepaliveMaxMisses;
    private final int catalogPerPacket;
    private final String deviceName;
    private final String manufacturer;
    private final String model;
    private final String firmware;

    private Upstream(Builder b) {
        if (b.key == null || b.key.isEmpty()) {
            throw new IllegalArgumentException("key");
        }
        if (!GbCode.valid(b.serverId)) {
            throw new IllegalArgumentException("上级 SIP 服务编码必须是 20 位数字：" + b.serverId);
        }
        if (!GbCode.valid(b.localId)) {
            throw new IllegalArgumentException("本平台编码必须是 20 位数字：" + b.localId);
        }
        if (b.serverHost == null || b.serverHost.trim().isEmpty()) {
            throw new IllegalArgumentException("上级地址不能为空");
        }
        if (b.serverPort <= 0 || b.serverPort > 65535) {
            throw new IllegalArgumentException("上级端口不对：" + b.serverPort);
        }
        this.key = b.key;
        this.serverId = b.serverId;
        this.serverDomain = b.serverDomain != null && !b.serverDomain.isEmpty() ? b.serverDomain
                : GbCode.domainOf(b.serverId);
        this.serverHost = b.serverHost.trim();
        this.serverPort = b.serverPort;
        this.transport = b.transport == null ? Transport.UDP : b.transport;
        this.localId = b.localId;
        this.username = b.username != null && !b.username.isEmpty() ? b.username : b.localId;
        this.password = b.password == null ? "" : b.password;
        this.expires = Math.max(60, b.expires);
        this.keepaliveInterval = Math.max(1, b.keepaliveInterval);
        this.keepaliveMaxMisses = Math.max(1, b.keepaliveMaxMisses);
        this.catalogPerPacket = Math.max(1, b.catalogPerPacket);
        this.deviceName = b.deviceName;
        this.manufacturer = b.manufacturer;
        this.model = b.model;
        this.firmware = b.firmware;
    }

    public static Builder builder(String key) {
        return new Builder(key);
    }

    /** 上层给这个上级的标识（配置 ID），回调、状态都按它区分 */
    public String key() {
        return key;
    }

    public String serverId() {
        return serverId;
    }

    /** 上级的 SIP 域，也是注册请求地址里的主机部分 */
    public String serverDomain() {
        return serverDomain;
    }

    public String serverHost() {
        return serverHost;
    }

    public int serverPort() {
        return serverPort;
    }

    public Transport transport() {
        return transport;
    }

    /** 本平台在上级那里的 20 位编码 */
    public String localId() {
        return localId;
    }

    /** 摘要认证的用户名，默认等于本平台编码 */
    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    /** 注册有效期，秒（至少 60） */
    public int expires() {
        return expires;
    }

    /** 心跳间隔，秒 */
    public int keepaliveInterval() {
        return keepaliveInterval;
    }

    /** 心跳连续失败几次重新注册 */
    public int keepaliveMaxMisses() {
        return keepaliveMaxMisses;
    }

    /** 目录应答每包几条 */
    public int catalogPerPacket() {
        return catalogPerPacket;
    }

    public String deviceName() {
        return deviceName;
    }

    public String manufacturer() {
        return manufacturer;
    }

    public String model() {
        return model;
    }

    public String firmware() {
        return firmware;
    }

    /** 和另一份参数比，改了要重新注册的部分（上级地址、编码、密码、有效期、传输方式）是否相同 */
    public boolean sameConnection(Upstream o) {
        return o != null && serverId.equals(o.serverId) && serverDomain.equals(o.serverDomain)
                && serverHost.equals(o.serverHost) && serverPort == o.serverPort && transport == o.transport
                && localId.equals(o.localId) && username.equals(o.username) && password.equals(o.password)
                && expires == o.expires;
    }

    @Override
    public String toString() {
        return key + "(" + serverId + "@" + serverHost + ":" + serverPort + "/" + transport + ")";
    }

    public static final class Builder {
        private final String key;
        private String serverId;
        private String serverDomain;
        private String serverHost;
        private int serverPort = 5060;
        private Transport transport = Transport.UDP;
        private String localId;
        private String username;
        private String password;
        private int expires = 3600;
        private int keepaliveInterval = 60;
        private int keepaliveMaxMisses = 3;
        private int catalogPerPacket = 8;
        private String deviceName;
        private String manufacturer;
        private String model;
        private String firmware;

        private Builder(String key) {
            this.key = key;
        }

        public Builder server(String serverId, String host, int port) {
            this.serverId = serverId;
            this.serverHost = host;
            this.serverPort = port;
            return this;
        }

        /** 上级的 SIP 域，默认取上级编码前 10 位 */
        public Builder serverDomain(String serverDomain) {
            this.serverDomain = serverDomain;
            return this;
        }

        public Builder transport(Transport transport) {
            this.transport = transport;
            return this;
        }

        public Builder local(String localId, String password) {
            this.localId = localId;
            this.password = password;
            return this;
        }

        public Builder username(String username) {
            this.username = username;
            return this;
        }

        public Builder expires(int seconds) {
            this.expires = seconds;
            return this;
        }

        public Builder keepalive(int intervalSeconds, int maxMisses) {
            this.keepaliveInterval = intervalSeconds;
            this.keepaliveMaxMisses = maxMisses;
            return this;
        }

        public Builder catalogPerPacket(int n) {
            this.catalogPerPacket = n;
            return this;
        }

        /** 设备信息查询的应答内容 */
        public Builder deviceInfo(String name, String manufacturer, String model, String firmware) {
            this.deviceName = name;
            this.manufacturer = manufacturer;
            this.model = model;
            this.firmware = firmware;
            return this;
        }

        public Upstream build() {
            return new Upstream(this);
        }
    }
}
