package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.codec.server.TcpServer;
import io.github.xiaowuiot.protocol.codec.util.NettyFutures;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Catalog;
import io.github.xiaowuiot.protocol.gb28181.manscdp.DeviceInfo;
import io.github.xiaowuiot.protocol.gb28181.manscdp.DeviceStatus;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Keepalive;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MansMessage;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Manscdp;
import io.github.xiaowuiot.protocol.gb28181.manscdp.ManscdpXml;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MobilePosition;
import io.github.xiaowuiot.protocol.gb28181.manscdp.PtzCmd;
import io.github.xiaowuiot.protocol.gb28181.manscdp.XmlNode;
import io.github.xiaowuiot.protocol.gb28181.sdp.Sdp;
import io.github.xiaowuiot.protocol.gb28181.sip.DigestAuth;
import io.github.xiaowuiot.protocol.gb28181.sip.SipAddress;
import io.github.xiaowuiot.protocol.gb28181.sip.SipCodec;
import io.github.xiaowuiot.protocol.gb28181.sip.SipFrameDecoder;
import io.github.xiaowuiot.protocol.gb28181.sip.SipHeaders;
import io.github.xiaowuiot.protocol.gb28181.sip.SipIds;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;
import io.github.xiaowuiot.protocol.gb28181.sip.SipUri;
import io.github.xiaowuiot.protocol.gb28181.sip.Transport;
import io.github.xiaowuiot.protocol.gb28181.sip.Via;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollDatagramChannel;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramPacket;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.net.SocketException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * GB/T 28181 平台端 SIP 服务：设备注册上来，平台查目录、点播、控云台。用法和 808 的 Jt808Server 一样：
 * <pre>
 * Gb28181SipServer server = Gb28181SipServer.builder()
 *         .serverId("34020000002000000001").domain("3402000000").host("192.168.1.10").port(5060)
 *         .authenticator((id, req, remote) -&gt; CompletableFuture.completedFuture(Credential.password("12345678", "MD5")))
 *         .listener(new Gb28181Listener() { ... })
 *         .build();
 * server.start();
 * server.invite(deviceId, channelId, new InviteRequest(mediaIp, mediaPort, ssrc, MediaTransport.UDP));
 * </pre>
 * <ul>
 *   <li>UDP 和 TCP 监听同一个端口，设备用哪种注册，平台就用哪种给它发；</li>
 *   <li>注册：摘要认证（MD5 / SHA-256），成功的 200 OK 带 Date 头给设备校时；Expires 为 0 是注销；</li>
 *   <li>心跳超时（默认 180 秒没有心跳也没有刷新注册）或注册到期判定离线，TCP 连接断开也算离线；</li>
 *   <li>目录分包汇总、查询应答按 SN 对应到请求；UDP 上自己发的请求按 RFC 3261 重传，设备重发的请求回上次的应答。</li>
 * </ul>
 * 只做信令，媒体（PS/RTP 收流）交给流媒体服务器，平台用 {@link #invite} 告诉设备推到哪。
 * 回调在 IO 线程或服务的定时线程里执行，不能阻塞。
 */
public class Gb28181SipServer {

    private static final Logger log = LoggerFactory.getLogger(Gb28181SipServer.class);
    private static final RateLimitedLog BAD_LOG = new RateLimitedLog(log, 1000);

    public static final String PROTOCOL = "gb28181";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");
    private static final long NONCE_TTL_MS = 5 * 60_000L;
    private static final int DEFAULT_EXPIRES = 3600;

    private final String serverId;
    private final String domain;
    private final String configuredHost;
    private final String bindAddress;
    private final int configuredPort;
    private final boolean udpEnabled;
    private final boolean tcpEnabled;
    private final long keepaliveTimeoutMs;
    private final long requestTimeoutMs;
    private final long inviteTimeoutMs;
    private final long catalogTimeoutMs;
    private final int workerThreads;
    private final String userAgent;
    private final String xmlCharset;
    private final Gb28181Authenticator authenticator;
    private final Gb28181Listener listener;
    private final SipTap tap;
    private final Clock clock;

    private final Map<String, SipDevice> devices = new ConcurrentHashMap<>();
    private final Map<String, InviteSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, SipRequest> sessionAcks = new ConcurrentHashMap<>();
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
    private final Map<String, PendingQuery<?>> queries = new ConcurrentHashMap<>();
    private final Map<String, CatalogState> catalogs = new ConcurrentHashMap<>();
    private final Map<String, Nonce> nonces = new ConcurrentHashMap<>();
    /** 平台发出的请求 Call-ID → 设备编码，原始报文记录按设备归类应答用 */
    private final Map<String, CallOwner> calls = new ConcurrentHashMap<>();
    private final AtomicLong sn = new AtomicLong(System.currentTimeMillis() % 100000);
    private final ReentrantLock lifecycle = new ReentrantLock();

    private volatile ScheduledExecutorService timer;
    private volatile ClientTransactions clientTx;
    private final ServerTransactions serverTx = new ServerTransactions();
    private volatile EventLoopGroup udpGroup;
    private volatile Channel udpChannel;
    private volatile TcpServer tcpServer;
    private volatile String host;
    private volatile int port;

    private Gb28181SipServer(Builder b) {
        if (b.serverId == null || b.serverId.length() != 20) {
            throw new IllegalArgumentException("serverId 必须是 20 位国标编码");
        }
        this.serverId = b.serverId;
        this.domain = b.domain != null ? b.domain : b.serverId.substring(0, 10);
        this.configuredHost = b.host;
        this.bindAddress = b.bindAddress;
        this.configuredPort = b.port;
        this.udpEnabled = b.udp;
        this.tcpEnabled = b.tcp;
        if (!udpEnabled && !tcpEnabled) {
            throw new IllegalArgumentException("UDP 和 TCP 至少开一个");
        }
        this.keepaliveTimeoutMs = b.keepaliveTimeoutSeconds * 1000L;
        this.requestTimeoutMs = b.requestTimeoutSeconds * 1000L;
        this.inviteTimeoutMs = b.inviteTimeoutSeconds * 1000L;
        this.catalogTimeoutMs = b.catalogTimeoutSeconds * 1000L;
        this.workerThreads = b.workerThreads;
        this.userAgent = b.userAgent;
        this.xmlCharset = b.xmlCharset;
        if (b.authenticator == null) {
            log.warn("GB/T 28181 SIP 服务没有配置注册鉴权（authenticator），任何设备都能注册，只能用于调试和测试");
            this.authenticator = (id, req, remote) -> CompletableFuture.completedFuture(Credential.noAuth());
        } else {
            this.authenticator = b.authenticator;
        }
        this.listener = b.listener != null ? b.listener : new Gb28181Listener() {
        };
        this.tap = b.tap != null ? b.tap : SipTap.NONE;
        this.clock = b.clock;
    }

    public static Builder builder() {
        return new Builder();
    }

    // ======================= 启停 =======================

    public void start() throws InterruptedException {
        lifecycle.lock();
        try {
            if (timer != null) {
                return;
            }
            host = configuredHost != null && !configuredHost.isEmpty() ? configuredHost : detectHost();
            timer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "gb28181-timer");
                t.setDaemon(true);
                return t;
            });
            clientTx = new ClientTransactions(timer);
            int actual = configuredPort;
            try {
                if (udpEnabled) {
                    actual = startUdp(configuredPort);
                }
                if (tcpEnabled) {
                    actual = startTcp(actual);
                }
            } catch (InterruptedException | RuntimeException e) {
                stopTransports();
                timer.shutdownNow();
                timer = null;
                throw e;
            }
            port = actual;
            timer.scheduleWithFixedDelay(this::safeSweep, 5, 5, TimeUnit.SECONDS);
            log.info("GB/T 28181 SIP 服务已启动，编码 {}，域 {}，{}:{}（{}{}{}），心跳超时 {} 秒", serverId, domain, host, port,
                    udpEnabled ? "UDP" : "", udpEnabled && tcpEnabled ? "+" : "", tcpEnabled ? "TCP" : "",
                    keepaliveTimeoutMs / 1000);
        } finally {
            lifecycle.unlock();
        }
    }

    private int startUdp(int bindPort) throws InterruptedException {
        boolean epoll = Epoll.isAvailable();
        udpGroup = epoll ? new EpollEventLoopGroup(1) : new NioEventLoopGroup(1);
        Bootstrap b = new Bootstrap().group(udpGroup)
                .channel(epoll ? EpollDatagramChannel.class : NioDatagramChannel.class)
                .option(ChannelOption.SO_RCVBUF, 1024 * 1024)
                .option(ChannelOption.SO_SNDBUF, 1024 * 1024)
                // Netty 的 UDP 默认每包只读 2048 字节，目录分包、带中文的 MANSCDP 常超过它，后半截会被截掉
                .option(ChannelOption.RCVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(SipCodec.MAX_MESSAGE))
                .handler(new UdpHandler());
        io.netty.channel.ChannelFuture f = bindAddress == null || bindAddress.isEmpty() ? b.bind(bindPort)
                : b.bind(bindAddress, bindPort);
        try {
            NettyFutures.sync(f);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("GB/T 28181 SIP 服务 UDP 端口 " + bindPort + " 绑定失败：" + e.getMessage(), e);
        }
        udpChannel = f.channel();
        return ((InetSocketAddress) udpChannel.localAddress()).getPort();
    }

    private int startTcp(int bindPort) throws InterruptedException {
        TcpHandler handler = new TcpHandler();
        int idle = (int) Math.max(300, keepaliveTimeoutMs * 2 / 1000);
        TcpServer s = new TcpServer("GB/T 28181 SIP 服务（TCP）", PROTOCOL, bindPort, idle, workerThreads,
                pipeline -> pipeline.addLast("sipDecoder", new SipFrameDecoder()).addLast("sipHandler", handler),
                null);
        s.setBindAddress(bindAddress);
        s.setRawRecording(false);
        try {
            s.start();
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("GB/T 28181 SIP 服务 TCP 端口 " + bindPort + " 绑定失败：" + e.getMessage(), e);
        }
        tcpServer = s;
        return s.getPort();
    }

    public void stop() {
        lifecycle.lock();
        try {
            ScheduledExecutorService t = timer;
            if (t == null) {
                return;
            }
            for (SipDevice d : new ArrayList<>(devices.values())) {
                offline(d, "SIP 服务停止");
            }
            stopTransports();
            clientTx.failAll();
            for (PendingQuery<?> q : new ArrayList<>(queries.values())) {
                q.future.completeExceptionally(new Gb28181Exception(Gb28181Exception.Kind.STOPPED, "SIP 服务已停止"));
            }
            queries.clear();
            catalogs.clear();
            t.shutdownNow();
            timer = null;
            log.info("GB/T 28181 SIP 服务已停止");
        } finally {
            lifecycle.unlock();
        }
    }

    private void stopTransports() {
        Channel u = udpChannel;
        if (u != null) {
            NettyFutures.awaitUninterruptibly(u.close());
            udpChannel = null;
        }
        EventLoopGroup g = udpGroup;
        if (g != null) {
            NettyFutures.awaitUninterruptibly(g.shutdownGracefully(0, 2, TimeUnit.SECONDS));
            udpGroup = null;
        }
        TcpServer s = tcpServer;
        if (s != null) {
            s.stop();
            tcpServer = null;
        }
    }

    // ======================= 查询 =======================

    public String serverId() {
        return serverId;
    }

    public String domain() {
        return domain;
    }

    /** Via、Contact 里写的平台地址 */
    public String host() {
        return host != null ? host : configuredHost;
    }

    /** 启动后返回实际监听的端口（配置成 0 时由系统分配） */
    public int getPort() {
        return port != 0 ? port : configuredPort;
    }

    public SipDevice device(String deviceId) {
        return devices.get(deviceId);
    }

    public Collection<SipDevice> devices() {
        return Collections.unmodifiableCollection(devices.values());
    }

    public Collection<InviteSession> sessions() {
        return Collections.unmodifiableCollection(sessions.values());
    }

    /** TCP 部分的网络统计（只开 UDP 时为 null） */
    public TcpServer getTcpServer() {
        return tcpServer;
    }

    /**
     * 平台主动让设备下线（档案删除、停用）：只清理平台这边的状态，TCP 设备顺带断开连接。设备之后再注册会被重新鉴权。
     */
    public boolean kick(String deviceId, String reason) {
        SipDevice d = devices.get(deviceId);
        if (d == null) {
            return false;
        }
        offline(d, reason == null ? "平台主动断开" : reason);
        if (d.transport() == Transport.TCP && d.channel() != null) {
            d.channel().close();
        }
        return true;
    }

    // ======================= 平台发起的请求 =======================

    /** 目录查询：分包汇总后完成；超时只收到一部分时用收到的部分完成，一包都没收到以超时失败。 */
    public CompletableFuture<Catalog> queryCatalog(String deviceId) {
        SipDevice d = devices.get(deviceId);
        if (d == null) {
            return offline(deviceId);
        }
        long n = nextSn();
        PendingQuery<Catalog> q = register(deviceId, Manscdp.CATALOG, n, catalogTimeoutMs, () -> {
            CatalogState c = catalogs.remove(catalogKey(deviceId, n));
            if (c != null && c.collector.received() > 0) {
                Catalog partial = c.collector.result();
                safe(() -> listener.onCatalog(d, partial));
                return partial;
            }
            return null;
        });
        catalogs.putIfAbsent(catalogKey(deviceId, n), new CatalogState(new Catalog.Collector(deviceId, n), now()));
        sendManscdp(d, deviceId, Manscdp.catalogQuery(n, deviceId)).whenComplete((r, e) -> {
            if (e != null) {
                catalogs.remove(catalogKey(deviceId, n));
                fail(q, e);
            }
        });
        return q.future;
    }

    public CompletableFuture<DeviceInfo> queryDeviceInfo(String deviceId) {
        return query(deviceId, Manscdp.DEVICE_INFO, Manscdp::deviceInfoQuery);
    }

    public CompletableFuture<DeviceStatus> queryDeviceStatus(String deviceId) {
        return query(deviceId, Manscdp.DEVICE_STATUS, Manscdp::deviceStatusQuery);
    }

    private interface QueryBody {
        XmlNode build(long sn, String deviceId);
    }

    private <T> CompletableFuture<T> query(String deviceId, String cmdType, QueryBody body) {
        SipDevice d = devices.get(deviceId);
        if (d == null) {
            return offline(deviceId);
        }
        long n = nextSn();
        PendingQuery<T> q = register(deviceId, cmdType, n, requestTimeoutMs, null);
        sendManscdp(d, deviceId, body.build(n, deviceId)).whenComplete((r, e) -> {
            if (e != null) {
                fail(q, e);
            }
        });
        return q.future;
    }

    /**
     * 云台控制：设备回 200 OK 即完成（多数设备不回 DeviceControl 应答）。
     *
     * @param channelId 通道编码（设备本身就是摄像机时和设备编码相同）
     */
    public CompletableFuture<Void> ptz(String deviceId, String channelId, PtzCmd cmd) {
        SipDevice d = devices.get(deviceId);
        if (d == null) {
            return offline(deviceId);
        }
        return sendManscdp(d, channelId, Manscdp.ptzControl(nextSn(), channelId, cmd)).thenApply(r -> null);
    }

    /**
     * 订阅移动设备位置：设备按间隔用 NOTIFY 上报 MobilePosition。到期前自动续订；设备下线后订阅作废，重新上线要再订。
     *
     * @param interval 上报间隔，秒
     * @param expires  订阅有效期，秒；0 表示取消订阅
     */
    public CompletableFuture<Void> subscribeMobilePosition(String deviceId, int interval, int expires) {
        SipDevice d = devices.get(deviceId);
        if (d == null) {
            return offline(deviceId);
        }
        Subscription old = subscriptions.remove(deviceId);
        if (old != null) {
            old.cancelRefresh();
        }
        if (expires <= 0) {
            return old == null ? CompletableFuture.<Void>completedFuture(null) : sendSubscribe(d, old.renew(old.interval, 0));
        }
        Subscription s = old != null ? old.renew(interval, expires)
                : new Subscription(deviceId, SipIds.callId(host()), SipIds.tag(), interval, expires);
        return sendSubscribe(d, s);
    }

    private CompletableFuture<Void> sendSubscribe(SipDevice d, Subscription s) {
        SipRequest r = newRequest(SipRequest.SUBSCRIBE, d, d.deviceId(), s.callId, s.fromTag, s.toTag, d.nextCseq(),
                s.remoteTarget);
        r.addHeader(SipHeaders.CONTACT, contact());
        r.addHeader(SipHeaders.EVENT, "presence");
        r.addHeader(SipHeaders.EXPIRES, s.expires);
        r.body(ManscdpXml.CONTENT_TYPE, ManscdpXml.encode(
                Manscdp.mobilePositionSubscribe(nextSn(), d.deviceId(), s.interval), xmlCharset));
        return request(d, r, requestTimeoutMs).thenApply(resp -> {
            if (!resp.isSuccess()) {
                throw new Gb28181Exception(Gb28181Exception.Kind.REJECTED, resp.status(),
                        "订阅移动位置被拒绝：" + resp.status() + " " + resp.reason());
            }
            if (s.expires > 0) {
                SipAddress to = resp.to();
                s.toTag = to == null ? null : to.tag();
                String c = resp.header(SipHeaders.CONTACT);
                if (c != null && s.remoteTarget == null) {
                    s.remoteTarget = SipAddress.parse(c).uri().toString();
                }
                subscriptions.put(d.deviceId(), s);
                long refresh = Math.max(30, (long) (s.expires * 0.8));
                s.refresh = timer.schedule(() -> refresh(s), refresh, TimeUnit.SECONDS);
            }
            return null;
        });
    }

    private void refresh(Subscription s) {
        SipDevice d = devices.get(s.deviceId);
        if (d == null || subscriptions.get(s.deviceId) != s) {
            return;
        }
        sendSubscribe(d, s.renew(s.interval, s.expires)).whenComplete((v, e) -> {
            if (e != null) {
                subscriptions.remove(s.deviceId, s);
                log.info("设备 {} 续订移动位置失败：{}", s.deviceId, e.getMessage());
            }
        });
    }

    /**
     * 实时点播：发 INVITE，设备 200 OK 后自动回 ACK，返回会话（挂断用 {@link #bye}）。
     * 设备拒绝以 {@link Gb28181Exception.Kind#REJECTED} 失败，超时以 {@link Gb28181Exception.Kind#TIMEOUT} 失败。
     */
    public CompletableFuture<InviteSession> invite(String deviceId, String channelId, InviteRequest req) {
        SipDevice d = devices.get(deviceId);
        if (d == null) {
            return offline(deviceId);
        }
        String callId = SipIds.callId(host());
        String fromTag = SipIds.tag();
        long cseq = d.nextCseq();
        Sdp offer = Sdp.offer(req.sessionName, serverId, req.mediaIp, req.mediaPort, req.ssrc, req.transport);
        SipRequest invite = newRequest(SipRequest.INVITE, d, channelId, callId, fromTag, null, cseq, null);
        invite.addHeader(SipHeaders.CONTACT, contact());
        invite.addHeader(SipHeaders.SUBJECT, channelId + ":" + req.ssrc + "," + serverId + ":0");
        invite.body("APPLICATION/SDP", offer.encode());
        return request(d, invite, inviteTimeoutMs).thenApply(resp -> {
            if (!resp.isSuccess()) {
                sendDirect(d, ackForFailure(invite, resp));
                throw new Gb28181Exception(Gb28181Exception.Kind.REJECTED, resp.status(),
                        "设备拒绝点播：" + resp.status() + " " + resp.reason());
            }
            SipAddress to = resp.to();
            String remoteTag = to == null ? null : to.tag();
            String contact = resp.header(SipHeaders.CONTACT);
            String target = contact != null ? SipAddress.parse(contact).uri().toString() : invite.requestUri();
            SipRequest ack = newRequest(SipRequest.ACK, d, channelId, callId, fromTag, remoteTag, cseq, target);
            sendDirect(d, ack);
            Sdp answer;
            try {
                answer = resp.hasBody() ? Sdp.parse(resp.body()) : null;
            } catch (IllegalArgumentException e) {
                answer = null;
            }
            InviteSession s = new InviteSession(deviceId, channelId, callId, fromTag, remoteTag, target, cseq,
                    req.ssrc, offer, answer, now());
            if (answer == null) {
                // 200 OK 不带 SDP 不知道设备往哪推，按失败处理，顺手挂断
                sendBye(d, s);
                throw new Gb28181Exception(Gb28181Exception.Kind.BAD_RESPONSE, "设备的点播应答没有 SDP");
            }
            sessions.put(callId, s);
            sessionAcks.put(callId, ack);
            return s;
        });
    }

    /** 挂断点播。会话不存在（已经挂断、设备已离线）时直接完成。 */
    public CompletableFuture<Void> bye(String callId) {
        InviteSession s = sessions.remove(callId);
        sessionAcks.remove(callId);
        if (s == null) {
            return CompletableFuture.completedFuture(null);
        }
        SipDevice d = devices.get(s.deviceId());
        if (d == null) {
            return CompletableFuture.completedFuture(null);
        }
        return sendBye(d, s);
    }

    private CompletableFuture<Void> sendBye(SipDevice d, InviteSession s) {
        SipRequest bye = newRequest(SipRequest.BYE, d, s.channelId(), s.callId(), s.localTag(), s.remoteTag(),
                d.nextCseq(), s.remoteTarget());
        return request(d, bye, requestTimeoutMs).handle((r, e) -> null);
    }

    // ======================= 收到报文 =======================

    /** 一条解析好的报文进来（UDP、TCP 共用）。在 IO 线程里调用。 */
    void receive(SipMessage msg, InetSocketAddress remote, Channel channel, Transport transport) {
        byte[] wire = msg.wire() != null ? msg.wire() : msg.encode();
        try {
            tap.onMessage(true, deviceIdOf(msg, true), transport, remote, msg, wire);
        } catch (RuntimeException e) {
            BAD_LOG.warn("原始报文记录失败", String.valueOf(remote), e);
        }
        if (msg instanceof SipResponse) {
            onResponse((SipResponse) msg);
            return;
        }
        SipRequest req = (SipRequest) msg;
        Inbound in = new Inbound(req, remote, channel, transport);
        if (req.method().equals(SipRequest.ACK)) {
            return;
        }
        SipResponse cached = serverTx.begin(req, now());
        if (cached != null) {
            if (cached != ServerTransactions.IN_PROGRESS) {
                write(in, cached);
            }
            return;
        }
        try {
            switch (req.method()) {
                case SipRequest.REGISTER:
                    onRegister(in);
                    break;
                case SipRequest.MESSAGE:
                case SipRequest.NOTIFY:
                    onManscdp(in);
                    break;
                case SipRequest.BYE:
                    onBye(in);
                    break;
                case SipRequest.CANCEL:
                case SipRequest.OPTIONS:
                case SipRequest.INFO:
                    respond(in, req.createResponse(SipResponse.OK));
                    break;
                default:
                    respond(in, req.createResponse(501, "Not Implemented", null));
            }
        } catch (RuntimeException e) {
            BAD_LOG.warn("处理 SIP 请求出错", req.method() + " " + remote, e);
            respond(in, req.createResponse(SipResponse.SERVER_ERROR));
        }
    }

    private void onResponse(SipResponse resp) {
        if (clientTx.onResponse(resp)) {
            return;
        }
        // 设备没收到 ACK 会重发 INVITE 的 200 OK，补发 ACK
        io.github.xiaowuiot.protocol.gb28181.sip.CSeq cseq = resp.cseq();
        if (resp.isSuccess() && cseq != null && SipRequest.INVITE.equals(cseq.method())) {
            SipRequest ack = sessionAcks.get(resp.callId());
            InviteSession s = sessions.get(resp.callId());
            SipDevice d = s == null ? null : devices.get(s.deviceId());
            if (ack != null && d != null) {
                sendDirect(d, ack);
            }
        }
    }

    private void onRegister(Inbound in) {
        SipRequest req = in.request;
        SipAddress from = req.from();
        String deviceId = from == null ? null : from.user();
        if (deviceId == null || deviceId.isEmpty()) {
            respond(in, req.createResponse(SipResponse.BAD_REQUEST));
            return;
        }
        CompletableFuture<Credential> lookup;
        try {
            lookup = authenticator.lookup(deviceId, req, in.remote).toCompletableFuture();
        } catch (RuntimeException e) {
            lookup = new CompletableFuture<>();
            lookup.completeExceptionally(e);
        }
        lookup.whenComplete((cred, e) -> {
            try {
                if (e != null || cred == null) {
                    // 查不到凭据（数据库抖动）：不回应答，设备过一会儿重发
                    BAD_LOG.warn("查设备注册凭据失败，暂不应答", deviceId, e);
                    serverTx.abandon(req);
                    return;
                }
                authenticate(in, deviceId, cred);
            } catch (RuntimeException ex) {
                BAD_LOG.warn("处理注册出错", deviceId, ex);
                respond(in, req.createResponse(SipResponse.SERVER_ERROR));
            }
        });
    }

    private void authenticate(Inbound in, String deviceId, Credential cred) {
        SipRequest req = in.request;
        if (!cred.allowed()) {
            log.info("设备 {}（{}）注册被拒绝：{}", deviceId, in.remote, cred.reason());
            respond(in, req.createResponse(SipResponse.FORBIDDEN, "Forbidden", SipIds.tag()));
            return;
        }
        String algorithm = null;
        if (cred.password() != null) {
            String authz = req.header(SipHeaders.AUTHORIZATION);
            String challengeAlg = cred.algorithm() != null ? cred.algorithm() : DigestAuth.MD5;
            if (authz == null) {
                challenge(in, deviceId, challengeAlg, false);
                return;
            }
            Map<String, String> params = DigestAuth.parse(authz);
            Nonce nonce = nonces.get(deviceId);
            if (nonce == null || !nonce.value.equals(params.get("nonce")) || now() - nonce.issuedAt > NONCE_TTL_MS) {
                challenge(in, deviceId, challengeAlg, nonce != null);
                return;
            }
            if (!DigestAuth.verify(req.method(), params, cred.password())) {
                log.info("设备 {}（{}）注册密码不对", deviceId, in.remote);
                respond(in, req.createResponse(SipResponse.FORBIDDEN, "Forbidden", SipIds.tag()));
                return;
            }
            algorithm = params.containsKey("algorithm") ? params.get("algorithm") : DigestAuth.MD5;
        }
        int expires = req.expires();
        String contact = req.header(SipHeaders.CONTACT);
        if (expires < 0 && contact != null) {
            String e = SipAddress.parse(contact).param("expires");
            expires = e == null ? -1 : parseInt(e, -1);
        }
        if (expires < 0) {
            expires = DEFAULT_EXPIRES;
        }
        SipResponse ok = req.createResponse(SipResponse.OK, "OK", SipIds.tag());
        if (contact != null) {
            ok.addHeader(SipHeaders.CONTACT, contact);
        }
        ok.addHeader(SipHeaders.EXPIRES, expires);
        ok.addHeader(SipHeaders.DATE, LocalDateTime.now(clock).format(DATE));
        if (expires == 0) {
            respond(in, ok);
            SipDevice d = devices.get(deviceId);
            if (d != null) {
                log.info("设备注销 {}", d);
                offline(d, "设备注销");
            }
            return;
        }
        long now = now();
        SipDevice device;
        boolean first;
        synchronized (devices) {
            SipDevice existing = devices.get(deviceId);
            first = existing == null;
            device = existing != null ? existing : new SipDevice(deviceId, in.transport, in.remote, in.channel, now);
            if (existing != null && existing.channel() != in.channel && existing.transport() == Transport.TCP
                    && existing.channel() != null) {
                // 设备换了一条 TCP 连接重新注册：旧连接作废
                Channel oldChannel = existing.channel();
                existing.refresh(in.transport, in.remote, in.channel, now + expires * 1000L, now);
                oldChannel.close();
            } else {
                device.refresh(in.transport, in.remote, in.channel, now + expires * 1000L, now);
            }
            device.info(req.header(SipHeaders.USER_AGENT), algorithm, req.header(SipHeaders.X_GB_VER));
            devices.put(deviceId, device);
        }
        respond(in, ok);
        if (first) {
            log.info("设备注册 {}，有效期 {} 秒，{}", device, expires, device.userAgent() == null ? "" : device.userAgent());
        }
        final SipDevice registered = device;
        final boolean isFirst = first;
        safe(() -> listener.onRegistered(registered, isFirst));
    }

    private void challenge(Inbound in, String deviceId, String algorithm, boolean stale) {
        String value = SipIds.nonce();
        nonces.put(deviceId, new Nonce(value, now()));
        SipResponse r = in.request.createResponse(SipResponse.UNAUTHORIZED, "Unauthorized", SipIds.tag());
        r.addHeader(SipHeaders.WWW_AUTHENTICATE, DigestAuth.challenge(domain, value, algorithm, null, stale));
        respond(in, r);
    }

    private void onManscdp(Inbound in) {
        SipRequest req = in.request;
        SipAddress from = req.from();
        String deviceId = from == null ? null : from.user();
        SipDevice d = deviceId == null ? null : devices.get(deviceId);
        if (d == null) {
            // 没注册的设备（比如平台重启后设备还在发心跳）：回 403，设备心跳失败后会重新注册
            respond(in, req.createResponse(SipResponse.FORBIDDEN, "Not Registered", SipIds.tag()));
            return;
        }
        respond(in, req.createResponse(SipResponse.OK, "OK", SipIds.tag()));
        if (!req.hasBody()) {
            return;
        }
        MansMessage m;
        try {
            m = MansMessage.parse(req.body());
        } catch (RuntimeException e) {
            BAD_LOG.warn("MANSCDP 正文解析失败", d + " " + e.getMessage(), null);
            return;
        }
        dispatch(d, m);
    }

    private void dispatch(SipDevice d, MansMessage m) {
        String cmd = m.cmdType();
        if (cmd.equalsIgnoreCase(Manscdp.KEEPALIVE)) {
            d.keepalive(now());
            Keepalive k = Keepalive.of(m);
            safe(() -> listener.onKeepalive(d, k));
        } else if (cmd.equalsIgnoreCase(Manscdp.CATALOG) && !m.rootType().equalsIgnoreCase(Manscdp.QUERY)) {
            onCatalogPart(d, Catalog.of(m));
        } else if (cmd.equalsIgnoreCase(Manscdp.DEVICE_INFO) && m.rootType().equalsIgnoreCase(Manscdp.RESPONSE)) {
            DeviceInfo info = DeviceInfo.of(m);
            complete(d.deviceId(), Manscdp.DEVICE_INFO, m.sn(), info);
            safe(() -> listener.onDeviceInfo(d, info));
        } else if (cmd.equalsIgnoreCase(Manscdp.DEVICE_STATUS) && m.rootType().equalsIgnoreCase(Manscdp.RESPONSE)) {
            complete(d.deviceId(), Manscdp.DEVICE_STATUS, m.sn(), DeviceStatus.of(m));
            safe(() -> listener.onMessage(d, m));
        } else if (cmd.equalsIgnoreCase(Manscdp.MOBILE_POSITION) && m.rootType().equalsIgnoreCase(Manscdp.NOTIFY)) {
            MobilePosition p;
            try {
                p = MobilePosition.of(m);
            } catch (RuntimeException e) {
                BAD_LOG.warn("位置通知解析失败", d + " " + e.getMessage(), null);
                return;
            }
            safe(() -> listener.onMobilePosition(d, p));
        } else {
            safe(() -> listener.onMessage(d, m));
        }
    }

    private void onCatalogPart(SipDevice d, Catalog part) {
        String key = catalogKey(d.deviceId(), part.sn);
        CatalogState state = catalogs.computeIfAbsent(key,
                k -> new CatalogState(new Catalog.Collector(d.deviceId(), part.sn), now()));
        Catalog result = null;
        synchronized (state) {
            if (state.collector.add(part) && catalogs.remove(key, state)) {
                result = state.collector.result();
            }
        }
        if (result != null) {
            complete(d.deviceId(), Manscdp.CATALOG, part.sn, result);
            final Catalog full = result;
            safe(() -> listener.onCatalog(d, full));
        }
    }

    private void onBye(Inbound in) {
        InviteSession s = sessions.remove(in.request.callId());
        sessionAcks.remove(in.request.callId());
        if (s == null) {
            respond(in, in.request.createResponse(SipResponse.CALL_DOES_NOT_EXIST));
            return;
        }
        respond(in, in.request.createResponse(SipResponse.OK));
        SipDevice d = devices.get(s.deviceId());
        log.info("设备挂断点播 {}", s);
        if (d != null) {
            safe(() -> listener.onBye(d, s));
        }
    }

    void onTcpClosed(Channel channel) {
        for (SipDevice d : new ArrayList<>(devices.values())) {
            if (d.transport() == Transport.TCP && d.channel() == channel) {
                offline(d, "连接断开");
            }
        }
    }

    // ======================= 离线、巡检 =======================

    private void offline(SipDevice d, String reason) {
        if (!devices.remove(d.deviceId(), d)) {
            return;
        }
        Subscription s = subscriptions.remove(d.deviceId());
        if (s != null) {
            s.cancelRefresh();
        }
        // 设备下线后点播会话一并作废（流媒体那边由上层清理）
        for (Iterator<Map.Entry<String, InviteSession>> it = sessions.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, InviteSession> e = it.next();
            if (e.getValue().deviceId().equals(d.deviceId())) {
                it.remove();
                sessionAcks.remove(e.getKey());
            }
        }
        log.info("设备离线 {}：{}", d, reason);
        safe(() -> listener.onUnregistered(d, reason));
    }

    void sweep() {
        long now = now();
        for (SipDevice d : new ArrayList<>(devices.values())) {
            if (now - d.lastKeepaliveAt() > keepaliveTimeoutMs) {
                offline(d, "心跳超时");
            } else if (d.expiresAt() > 0 && now > d.expiresAt() + 10_000) {
                offline(d, "注册过期");
            }
        }
        serverTx.expire(now);
        nonces.values().removeIf(n -> now - n.issuedAt > NONCE_TTL_MS);
        calls.values().removeIf(c -> now - c.at > 120_000);
        for (Map.Entry<String, CatalogState> e : new ArrayList<>(catalogs.entrySet())) {
            // 有请求等着的由请求的超时处理；设备主动上报的目录超时没收齐也交出去
            CatalogState c = e.getValue();
            if (now - c.createdAt > catalogTimeoutMs + 5000 && catalogs.remove(e.getKey(), c)) {
                SipDevice d = devices.get(c.collector.deviceId());
                if (d != null && c.collector.received() > 0) {
                    Catalog partial = c.collector.result();
                    safe(() -> listener.onCatalog(d, partial));
                }
            }
        }
    }

    private void safeSweep() {
        try {
            sweep();
        } catch (RuntimeException e) {
            log.error("GB/T 28181 巡检出错", e);
        }
    }

    // ======================= 发送 =======================

    private SipRequest newRequest(String method, SipDevice d, String target, String callId, String fromTag,
                                  String toTag, long cseq, String requestUri) {
        InetSocketAddress r = d.remote();
        String uri = requestUri != null ? requestUri : "sip:" + target + "@" + hostPort(r);
        SipRequest req = new SipRequest(method, uri);
        req.addHeader(SipHeaders.VIA, Via.format(d.transport().name(), host(), getPort(), SipIds.branch()));
        req.addHeader(SipHeaders.FROM, "<sip:" + serverId + "@" + domain + ">;tag=" + fromTag);
        req.addHeader(SipHeaders.TO, "<sip:" + target + "@" + hostPort(r) + ">" + (toTag != null ? ";tag=" + toTag : ""));
        req.addHeader(SipHeaders.CALL_ID, callId);
        req.addHeader(SipHeaders.CSEQ, cseq + " " + method);
        req.addHeader(SipHeaders.MAX_FORWARDS, 70);
        req.addHeader(SipHeaders.USER_AGENT, userAgent);
        return req;
    }

    private CompletableFuture<SipResponse> sendManscdp(SipDevice d, String target, XmlNode body) {
        SipRequest r = newRequest(SipRequest.MESSAGE, d, target, SipIds.callId(host()), SipIds.tag(), null,
                d.nextCseq(), null);
        r.body(ManscdpXml.CONTENT_TYPE, ManscdpXml.encode(body, xmlCharset));
        return request(d, r, requestTimeoutMs).thenApply(resp -> {
            if (!resp.isSuccess()) {
                throw new Gb28181Exception(Gb28181Exception.Kind.REJECTED, resp.status(),
                        "设备拒绝：" + resp.status() + " " + resp.reason());
            }
            return resp;
        });
    }

    private CompletableFuture<SipResponse> request(SipDevice d, SipRequest r, long timeoutMs) {
        ClientTransactions tx = clientTx;
        if (tx == null) {
            CompletableFuture<SipResponse> f = new CompletableFuture<>();
            f.completeExceptionally(new Gb28181Exception(Gb28181Exception.Kind.STOPPED, "SIP 服务没有启动"));
            return f;
        }
        calls.put(r.callId(), new CallOwner(d.deviceId(), now()));
        return tx.send(r, d.transport(), timeoutMs, req -> sendDirect(d, req));
    }

    /** 不进事务直接发（ACK、重传） */
    private void sendDirect(SipDevice d, SipRequest r) {
        write(d.transport(), d.channel(), d.remote(), d.deviceId(), r);
    }

    private void respond(Inbound in, SipResponse r) {
        if (r.header(SipHeaders.USER_AGENT) == null) {
            r.addHeader(SipHeaders.USER_AGENT, userAgent);
        }
        serverTx.complete(in.request, r);
        write(in, r);
    }

    private void write(Inbound in, SipResponse r) {
        SipAddress from = in.request.from();
        write(in.transport, in.channel, in.remote, from == null ? null : from.user(), r);
    }

    private void write(Transport transport, Channel channel, InetSocketAddress remote, String deviceId, SipMessage msg) {
        byte[] wire = msg.encode();
        try {
            tap.onMessage(false, deviceId, transport, remote, msg, wire);
        } catch (RuntimeException e) {
            BAD_LOG.warn("原始报文记录失败", String.valueOf(remote), e);
        }
        ByteBuf buf = Unpooled.wrappedBuffer(wire);
        if (transport == Transport.TCP) {
            if (channel == null || !channel.isActive()) {
                throw new Gb28181Exception(Gb28181Exception.Kind.OFFLINE, "TCP 连接已断开：" + deviceId);
            }
            channel.writeAndFlush(buf);
        } else {
            Channel u = udpChannel;
            if (u == null) {
                throw new Gb28181Exception(Gb28181Exception.Kind.STOPPED, "SIP 服务没有启动");
            }
            u.writeAndFlush(new DatagramPacket(buf, remote));
        }
    }

    private SipRequest ackForFailure(SipRequest invite, SipResponse resp) {
        // RFC 3261 17.1.1.3：非 2xx 的 ACK 和 INVITE 同一个 branch，To 用应答里的
        SipRequest ack = new SipRequest(SipRequest.ACK, invite.requestUri());
        ack.addHeader(SipHeaders.VIA, invite.header(SipHeaders.VIA));
        ack.addHeader(SipHeaders.FROM, invite.header(SipHeaders.FROM));
        ack.addHeader(SipHeaders.TO, resp.header(SipHeaders.TO));
        ack.addHeader(SipHeaders.CALL_ID, invite.callId());
        ack.addHeader(SipHeaders.CSEQ, invite.cseq().seq() + " " + SipRequest.ACK);
        ack.addHeader(SipHeaders.MAX_FORWARDS, 70);
        return ack;
    }

    private String contact() {
        return "<sip:" + serverId + "@" + host() + ":" + getPort() + ">";
    }

    // ======================= 工具 =======================

    private String deviceIdOf(SipMessage msg, boolean inbound) {
        SipAddress a = msg.isRequest() == inbound ? msg.from() : msg.to();
        String user = a == null ? null : a.user();
        if (user != null && devices.containsKey(user)) {
            return user;
        }
        String callId = msg.callId();
        if (callId != null) {
            CallOwner c = calls.get(callId);
            if (c != null) {
                return c.deviceId;
            }
            InviteSession s = sessions.get(callId);
            if (s != null) {
                return s.deviceId();
            }
        }
        return user;
    }

    private <T> PendingQuery<T> register(String deviceId, String cmdType, long n, long timeoutMs,
                                         java.util.concurrent.Callable<T> onTimeout) {
        String key = queryKey(deviceId, cmdType, n);
        PendingQuery<T> q = new PendingQuery<>();
        queries.put(key, q);
        q.timeout = timer.schedule(() -> {
            if (!queries.remove(key, q)) {
                return;
            }
            T partial = null;
            if (onTimeout != null) {
                try {
                    partial = onTimeout.call();
                } catch (Exception e) {
                    // 当作没有部分结果
                }
            }
            if (partial != null) {
                q.future.complete(partial);
            } else {
                q.future.completeExceptionally(new Gb28181Exception(Gb28181Exception.Kind.TIMEOUT,
                        cmdType + " 查询超时没有应答"));
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);
        return q;
    }

    @SuppressWarnings("unchecked")
    private <T> void complete(String deviceId, String cmdType, long n, T value) {
        PendingQuery<T> q = (PendingQuery<T>) queries.remove(queryKey(deviceId, cmdType, n));
        if (q != null) {
            q.cancelTimeout();
            q.future.complete(value);
        }
    }

    private void fail(PendingQuery<?> q, Throwable e) {
        queries.values().remove(q);
        q.cancelTimeout();
        Throwable cause = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
        q.future.completeExceptionally(cause);
    }

    private <T> CompletableFuture<T> offline(String deviceId) {
        CompletableFuture<T> f = new CompletableFuture<>();
        f.completeExceptionally(new Gb28181Exception(Gb28181Exception.Kind.OFFLINE, "设备不在线：" + deviceId));
        return f;
    }

    private long nextSn() {
        return sn.incrementAndGet() % 1_000_000_000L;
    }

    private long now() {
        return clock.millis();
    }

    private static String queryKey(String deviceId, String cmdType, long n) {
        return deviceId + "|" + cmdType.toLowerCase(java.util.Locale.ROOT) + "|" + n;
    }

    private static String catalogKey(String deviceId, long n) {
        return deviceId + "|" + n;
    }

    private static String hostPort(InetSocketAddress a) {
        String h = a.getAddress() != null ? a.getAddress().getHostAddress() : a.getHostString();
        if (h.contains(":")) {
            h = "[" + h + "]";
        }
        return h + ":" + a.getPort();
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private void safe(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            BAD_LOG.warn("回调处理出错", "", e);
        }
    }

    /** 第一个非回环的 IPv4 地址，找不到用 127.0.0.1 */
    static String detectHost() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (SocketException e) {
            // 落到默认值
        }
        return "127.0.0.1";
    }

    // ======================= 内部类型 =======================

    private static final class Inbound {
        final SipRequest request;
        final InetSocketAddress remote;
        final Channel channel;
        final Transport transport;

        Inbound(SipRequest request, InetSocketAddress remote, Channel channel, Transport transport) {
            this.request = request;
            this.remote = remote;
            this.channel = channel;
            this.transport = transport;
        }
    }

    private static final class Nonce {
        final String value;
        final long issuedAt;

        Nonce(String value, long issuedAt) {
            this.value = value;
            this.issuedAt = issuedAt;
        }
    }

    private static final class CallOwner {
        final String deviceId;
        final long at;

        CallOwner(String deviceId, long at) {
            this.deviceId = deviceId;
            this.at = at;
        }
    }

    private static final class CatalogState {
        final Catalog.Collector collector;
        final long createdAt;

        CatalogState(Catalog.Collector collector, long createdAt) {
            this.collector = collector;
            this.createdAt = createdAt;
        }
    }

    private static final class PendingQuery<T> {
        final CompletableFuture<T> future = new CompletableFuture<>();
        volatile ScheduledFuture<?> timeout;

        void cancelTimeout() {
            ScheduledFuture<?> t = timeout;
            if (t != null) {
                t.cancel(false);
            }
        }
    }

    private static final class Subscription {
        final String deviceId;
        final String callId;
        final String fromTag;
        final int interval;
        final int expires;
        volatile String toTag;
        volatile String remoteTarget;
        volatile ScheduledFuture<?> refresh;

        Subscription(String deviceId, String callId, String fromTag, int interval, int expires) {
            this.deviceId = deviceId;
            this.callId = callId;
            this.fromTag = fromTag;
            this.interval = interval;
            this.expires = expires;
        }

        /** 同一个订阅对话里续订或改参数 */
        Subscription renew(int interval, int expires) {
            Subscription s = new Subscription(deviceId, callId, fromTag, interval, expires);
            s.toTag = toTag;
            s.remoteTarget = remoteTarget;
            return s;
        }

        void cancelRefresh() {
            ScheduledFuture<?> r = refresh;
            if (r != null) {
                r.cancel(false);
            }
        }
    }

    // ======================= Netty Handler =======================

    @ChannelHandler.Sharable
    private final class UdpHandler extends SimpleChannelInboundHandler<DatagramPacket> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket packet) {
            byte[] data = ByteBufUtil.getBytes(packet.content());
            InetSocketAddress sender = packet.sender();
            if (isKeepaliveOnly(data)) {
                return;
            }
            SipMessage msg;
            try {
                msg = SipCodec.parse(data);
            } catch (RuntimeException e) {
                BAD_LOG.warn("收到解析不了的 UDP 数据", sender + " " + e.getMessage(), null);
                tap.onMalformed(Transport.UDP, sender, data, e.getMessage());
                return;
            }
            receive(msg, sender, ctx.channel(), Transport.UDP);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            // UDP 通道是所有设备共用的，出错只记日志，不能关
            BAD_LOG.warn("UDP 通道异常", "", cause);
        }
    }

    private static boolean isKeepaliveOnly(byte[] data) {
        for (byte b : data) {
            if (b != '\r' && b != '\n' && b != 0) {
                return false;
            }
        }
        return true;
    }

    @ChannelHandler.Sharable
    private final class TcpHandler extends SimpleChannelInboundHandler<SipMessage> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, SipMessage msg) {
            SocketAddress a = ctx.channel().remoteAddress();
            receive(msg, (InetSocketAddress) a, ctx.channel(), Transport.TCP);
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            onTcpClosed(ctx.channel());
            ctx.fireChannelInactive();
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
            if (evt instanceof IdleStateEvent) {
                ctx.close();
                return;
            }
            ctx.fireUserEventTriggered(evt);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            InetSocketAddress remote = (InetSocketAddress) ctx.channel().remoteAddress();
            if (cause instanceof io.netty.handler.codec.DecoderException) {
                // 一条报文写坏了不断开，丢掉继续收
                BAD_LOG.warn("TCP 上收到解析不了的数据", remote + " " + cause.getMessage(), null);
                tap.onMalformed(Transport.TCP, remote, new byte[0], String.valueOf(cause.getMessage()));
                return;
            }
            log.info("{} SIP 连接异常，关闭：{}", remote, cause.toString());
            ctx.close();
        }
    }

    // ======================= 配置 =======================

    public static class Builder {
        private String serverId;
        private String domain;
        private String host;
        private String bindAddress;
        private int port = 5060;
        private boolean udp = true;
        private boolean tcp = true;
        private int keepaliveTimeoutSeconds = 180;
        private int requestTimeoutSeconds = 10;
        private int inviteTimeoutSeconds = 10;
        private int catalogTimeoutSeconds = 60;
        private int workerThreads;
        private String userAgent = "iot-protocols-gb28181";
        private String xmlCharset = "GB2312";
        private Gb28181Authenticator authenticator;
        private Gb28181Listener listener;
        private SipTap tap;
        private Clock clock = Clock.systemDefaultZone();

        /** 平台的 20 位 SIP 服务编码 */
        public Builder serverId(String serverId) {
            this.serverId = serverId;
            return this;
        }

        /** SIP 域（10 位），默认取服务编码前 10 位；也是摘要认证的 realm */
        public Builder domain(String domain) {
            this.domain = domain;
            return this;
        }

        /** Via、Contact 里写的平台地址（设备能访问到的地址，NAT 后面填公网地址）。不设置时取本机第一个 IPv4 地址 */
        public Builder host(String host) {
            this.host = host;
            return this;
        }

        /** 只监听某个地址，不设置时监听所有网卡 */
        public Builder bindAddress(String bindAddress) {
            this.bindAddress = bindAddress;
            return this;
        }

        /** UDP 和 TCP 共用的端口，默认 5060；0 表示系统分配 */
        public Builder port(int port) {
            this.port = port;
            return this;
        }

        public Builder udp(boolean udp) {
            this.udp = udp;
            return this;
        }

        public Builder tcp(boolean tcp) {
            this.tcp = tcp;
            return this;
        }

        /** 多久没收到心跳（也没刷新注册）算离线，默认 180 秒（心跳间隔 60 秒 × 3 次） */
        public Builder keepaliveTimeoutSeconds(int seconds) {
            this.keepaliveTimeoutSeconds = seconds;
            return this;
        }

        /** MESSAGE、SUBSCRIBE、BYE 等待应答的超时，默认 10 秒 */
        public Builder requestTimeoutSeconds(int seconds) {
            this.requestTimeoutSeconds = seconds;
            return this;
        }

        /** INVITE 等待最终应答的超时，默认 10 秒 */
        public Builder inviteTimeoutSeconds(int seconds) {
            this.inviteTimeoutSeconds = seconds;
            return this;
        }

        /** 目录分包收齐的超时，默认 60 秒（几千个通道的 NVR 要分几百包） */
        public Builder catalogTimeoutSeconds(int seconds) {
            this.catalogTimeoutSeconds = seconds;
            return this;
        }

        /** TCP 的 IO 线程数，0 表示 Netty 默认值 */
        public Builder workerThreads(int workerThreads) {
            this.workerThreads = workerThreads;
            return this;
        }

        public Builder userAgent(String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        /** 平台下发的 MANSCDP 声明的字符集，默认 GB2312 */
        public Builder xmlCharset(String xmlCharset) {
            this.xmlCharset = xmlCharset;
            return this;
        }

        public Builder authenticator(Gb28181Authenticator authenticator) {
            this.authenticator = authenticator;
            return this;
        }

        public Builder listener(Gb28181Listener listener) {
            this.listener = listener;
            return this;
        }

        /** 原始报文记录 */
        public Builder tap(SipTap tap) {
            this.tap = tap;
            return this;
        }

        /** 注册应答 Date 头（设备校时）用的时钟，默认系统时区 */
        public Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        public Gb28181SipServer build() {
            return new Gb28181SipServer(this);
        }
    }
}
