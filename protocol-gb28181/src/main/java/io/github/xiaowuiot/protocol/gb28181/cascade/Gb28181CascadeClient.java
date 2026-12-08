package io.github.xiaowuiot.protocol.gb28181.cascade;

import io.github.xiaowuiot.protocol.codec.util.NettyFutures;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.gb28181.server.ClientTransactions;
import io.github.xiaowuiot.protocol.gb28181.server.ServerTransactions;
import io.github.xiaowuiot.protocol.gb28181.server.SipTap;
import io.github.xiaowuiot.protocol.gb28181.sip.SipCodec;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;
import io.github.xiaowuiot.protocol.gb28181.sip.Transport;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramPacket;
import io.netty.channel.socket.nio.NioDatagramChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * GB/T 28181 下级平台端（级联）：本平台以下级平台的身份注册到一个或多个上级平台，应答上级的目录查询、点播、
 * 移动位置订阅。用法：
 * <pre>
 * Gb28181CascadeClient client = Gb28181CascadeClient.builder()
 *         .host("192.168.1.10").port(5061)
 *         .handler(new CascadeHandler() { ... })
 *         .build();
 * client.start();
 * client.put(Upstream.builder("city").server("34010000002000000001", "192.168.1.20", 5060)
 *         .local("34020000002000000001", "12345678").build());
 * </pre>
 * <ul>
 *   <li>一个本地 UDP 端口（默认 5061）给所有走 UDP 的上级共用；走 TCP 的上级由本平台主动连过去，信令都在这条连接上；</li>
 *   <li>注册：401 摘要认证（算法按上级的挑战，MD5 / SHA-256，支持 qop=auth），有效期过 2/3 刷新；
 *       心跳超时连续 N 次、心跳被拒（上级重启后回 403）时重新注册；失败按 2、4、8……最长 60 秒退避重试；</li>
 *   <li>目录：上级查询时向上层要全部目录项，按每包条数分包，一包收到 200 再发下一包；</li>
 *   <li>点播：先回 100 Trying，上层准备好推流后回 200 OK（SDP），UDP 上重发 200 直到收到 ACK；处理上级的 CANCEL、BYE；</li>
 *   <li>移动位置：上级 SUBSCRIBE 后按间隔向上层要位置、逐条发 NOTIFY，到期或 Expires 0 结束。</li>
 * </ul>
 * 只做信令，推流由上层交给流媒体服务器。
 */
public class Gb28181CascadeClient {

    static final Logger log = LoggerFactory.getLogger(Gb28181CascadeClient.class);
    static final RateLimitedLog BAD_LOG = new RateLimitedLog(log, 1000);

    final String configuredHost;
    final String bindAddress;
    final int configuredPort;
    final String userAgent;
    final String xmlCharset;
    final CascadeHandler handler;
    final SipTap tap;
    final Clock clock;
    final long requestTimeoutMs;
    final long inviteTimeoutMs;
    final int minPositionInterval;

    final Map<String, UpstreamLink> links = new ConcurrentHashMap<>();
    /** 自己发出的请求 Call-ID → 上级 key，原始报文记录给应答归类用 */
    final Map<String, CallOwner> calls = new ConcurrentHashMap<>();
    final ServerTransactions serverTx = new ServerTransactions();
    final AtomicLong sn = new AtomicLong(System.currentTimeMillis() % 100000);
    private final ReentrantLock lifecycle = new ReentrantLock();

    volatile ScheduledExecutorService timer;
    volatile ClientTransactions clientTx;
    volatile EventLoopGroup group;
    volatile Channel udpChannel;
    private volatile String host;
    private volatile int port;

    private Gb28181CascadeClient(Builder b) {
        this.configuredHost = b.host;
        this.bindAddress = b.bindAddress;
        this.configuredPort = b.port;
        this.userAgent = b.userAgent;
        this.xmlCharset = b.xmlCharset;
        this.handler = b.handler != null ? b.handler : new CascadeHandler() {
        };
        this.tap = b.tap != null ? b.tap : SipTap.NONE;
        this.clock = b.clock;
        this.requestTimeoutMs = b.requestTimeoutSeconds * 1000L;
        this.inviteTimeoutMs = b.inviteTimeoutSeconds * 1000L;
        this.minPositionInterval = Math.max(1, b.minPositionInterval);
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
                Thread t = new Thread(r, "gb28181-cascade");
                t.setDaemon(true);
                return t;
            });
            clientTx = new ClientTransactions(timer);
            group = new NioEventLoopGroup(2);
            Bootstrap b = new Bootstrap().group(group).channel(NioDatagramChannel.class)
                    .option(ChannelOption.SO_RCVBUF, 1024 * 1024)
                    .option(ChannelOption.SO_SNDBUF, 1024 * 1024)
                    // Netty 的 UDP 默认每包只读 2048 字节，上级发来的长报文会被截掉
                    .option(ChannelOption.RCVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(SipCodec.MAX_MESSAGE))
                    .handler(new UdpHandler());
            io.netty.channel.ChannelFuture f = bindAddress == null || bindAddress.isEmpty() ? b.bind(configuredPort)
                    : b.bind(bindAddress, configuredPort);
            try {
                NettyFutures.sync(f);
            } catch (InterruptedException e) {
                shutdownResources();
                throw e;
            } catch (Exception e) {
                shutdownResources();
                throw new IllegalStateException("GB/T 28181 级联 UDP 端口 " + configuredPort + " 绑定失败：" + e.getMessage(), e);
            }
            udpChannel = f.channel();
            port = ((InetSocketAddress) udpChannel.localAddress()).getPort();
            timer.scheduleWithFixedDelay(this::safeTick, 500, 500, TimeUnit.MILLISECONDS);
            log.info("GB/T 28181 级联已启动，{}:{}", host, port);
        } finally {
            lifecycle.unlock();
        }
    }

    /** 停止：挂断点播、注销所有上级（最多等 1 秒注销应答），关闭端口。 */
    public void stop() {
        lifecycle.lock();
        try {
            if (timer == null) {
                return;
            }
            boolean anyRegistered = false;
            for (UpstreamLink l : new ArrayList<>(links.values())) {
                anyRegistered |= l.status().state() == UpstreamState.REGISTERED;
                l.stop("级联已停止");
            }
            links.clear();
            if (anyRegistered) {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            clientTx.failAll();
            shutdownResources();
            log.info("GB/T 28181 级联已停止");
        } finally {
            lifecycle.unlock();
        }
    }

    private void shutdownResources() {
        Channel u = udpChannel;
        if (u != null) {
            NettyFutures.awaitUninterruptibly(u.close());
            udpChannel = null;
        }
        EventLoopGroup g = group;
        if (g != null) {
            NettyFutures.awaitUninterruptibly(g.shutdownGracefully(0, 2, TimeUnit.SECONDS));
            group = null;
        }
        ScheduledExecutorService t = timer;
        if (t != null) {
            t.shutdownNow();
            timer = null;
        }
    }

    public boolean running() {
        return timer != null;
    }

    // ======================= 上级 =======================

    /**
     * 新增或更新一个上级。连接参数（地址、编码、密码、有效期、传输方式）变了的先注销再按新参数注册；
     * 只改了目录、设备信息之类的参数直接生效，不重新注册。
     */
    public void put(Upstream upstream) {
        if (timer == null) {
            throw new IllegalStateException("级联客户端没有启动");
        }
        synchronized (links) {
            UpstreamLink old = links.get(upstream.key());
            if (old != null && old.config().sameConnection(upstream)) {
                old.update(upstream);
                return;
            }
            if (old != null) {
                old.stop("上级配置已修改");
            }
            UpstreamLink l = new UpstreamLink(this, upstream);
            links.put(upstream.key(), l);
            timer.execute(l::begin);
        }
    }

    /** 移除一个上级：挂断它的点播、注销。 */
    public boolean remove(String key) {
        UpstreamLink l;
        synchronized (links) {
            l = links.remove(key);
        }
        if (l == null) {
            return false;
        }
        l.stop("上级已移除");
        return true;
    }

    public UpstreamStatus status(String key) {
        UpstreamLink l = links.get(key);
        return l == null ? null : l.status();
    }

    public List<UpstreamStatus> statuses() {
        List<UpstreamStatus> out = new ArrayList<>();
        for (UpstreamLink l : links.values()) {
            out.add(l.status());
        }
        return out;
    }

    /** 本平台挂断一个点播（推流断了），会话不存在时返回 false。 */
    public boolean bye(String callId, String reason) {
        for (UpstreamLink l : links.values()) {
            if (l.bye(callId, reason == null ? "本平台挂断" : reason)) {
                return true;
            }
        }
        return false;
    }

    /** Via、Contact 里写的本平台地址 */
    public String host() {
        return host != null ? host : configuredHost;
    }

    /** 启动后返回实际的本地端口（配置成 0 时由系统分配） */
    public int getPort() {
        return port != 0 ? port : configuredPort;
    }

    // ======================= 收发 =======================

    void receive(SipMessage msg, InetSocketAddress remote, UpstreamLink tcpLink) {
        if (msg instanceof SipResponse) {
            SipResponse resp = (SipResponse) msg;
            CallOwner owner = resp.callId() == null ? null : calls.get(resp.callId());
            tap(true, owner != null ? owner.key : tcpLink != null ? tcpLink.key() : null,
                    tcpLink != null ? Transport.TCP : Transport.UDP, remote, msg);
            ClientTransactions tx = clientTx;
            if (tx != null) {
                tx.onResponse(resp);
            }
            return;
        }
        SipRequest req = (SipRequest) msg;
        UpstreamLink link = tcpLink != null ? tcpLink : findLink(req, remote);
        tap(true, link == null ? null : link.key(), tcpLink != null ? Transport.TCP : Transport.UDP, remote, msg);
        if (link == null) {
            if (!req.method().equals(SipRequest.ACK)) {
                SipResponse r = req.createResponse(SipResponse.FORBIDDEN, "Forbidden", null);
                r.addHeader("User-Agent", userAgent);
                writeUdp(remote, r, null);
            }
            return;
        }
        try {
            link.onRequest(req, remote);
        } catch (RuntimeException e) {
            BAD_LOG.warn("处理上级请求出错", req.method() + " " + remote, e);
            if (!req.method().equals(SipRequest.ACK)) {
                link.respond(req, remote, req.createResponse(SipResponse.SERVER_ERROR));
            }
        }
    }

    /** UDP 上的请求：按 From 里的上级编码找，同一个编码配了多个的再按来源地址挑。 */
    private UpstreamLink findLink(SipRequest req, InetSocketAddress remote) {
        String from = null;
        try {
            from = req.from() == null ? null : req.from().user();
        } catch (RuntimeException e) {
            // 解析不了的 From 当作不认识
        }
        if (from == null) {
            return null;
        }
        UpstreamLink first = null;
        for (UpstreamLink l : links.values()) {
            Upstream u = l.config();
            if (u.transport() != Transport.UDP || !u.serverId().equals(from)) {
                continue;
            }
            if (first == null) {
                first = l;
            }
            InetSocketAddress r = l.remote();
            if (r != null && r.getAddress() != null && remote.getAddress() != null
                    && r.getAddress().equals(remote.getAddress())) {
                return l;
            }
        }
        return first;
    }

    void writeUdp(InetSocketAddress remote, SipMessage msg, String key) {
        Channel u = udpChannel;
        if (u == null || remote == null) {
            return;
        }
        byte[] wire = msg.encode();
        tap(false, key, Transport.UDP, remote, msg, wire);
        u.writeAndFlush(new DatagramPacket(io.netty.buffer.Unpooled.wrappedBuffer(wire), remote));
    }

    void writeTcp(Channel ch, InetSocketAddress remote, SipMessage msg, String key) {
        byte[] wire = msg.encode();
        tap(false, key, Transport.TCP, remote, msg, wire);
        if (ch != null && ch.isActive()) {
            ch.writeAndFlush(io.netty.buffer.Unpooled.wrappedBuffer(wire));
        }
    }

    private void tap(boolean inbound, String key, Transport transport, InetSocketAddress remote, SipMessage msg) {
        tap(inbound, key, transport, remote, msg, msg.wire() != null ? msg.wire() : msg.encode());
    }

    private void tap(boolean inbound, String key, Transport transport, InetSocketAddress remote, SipMessage msg,
                     byte[] wire) {
        try {
            tap.onMessage(inbound, key, transport, remote, msg, wire);
        } catch (RuntimeException e) {
            BAD_LOG.warn("原始报文记录失败", String.valueOf(remote), e);
        }
    }

    long nextSn() {
        return sn.incrementAndGet() % 1_000_000_000L;
    }

    long now() {
        return clock.millis();
    }

    /** 上层回调放到定时线程里执行：不在锁里调用上层，回调出错也不影响信令 */
    void post(Runnable r) {
        ScheduledExecutorService t = timer;
        if (t == null) {
            safe(r);
            return;
        }
        try {
            t.execute(() -> safe(r));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            safe(r);
        }
    }

    static void safe(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            BAD_LOG.warn("级联回调处理出错", "", e);
        }
    }

    private void safeTick() {
        try {
            long now = now();
            for (UpstreamLink l : new ArrayList<>(links.values())) {
                l.tick(now);
            }
            serverTx.expire(now);
            calls.values().removeIf(c -> now - c.at > 120_000);
        } catch (RuntimeException e) {
            log.error("GB/T 28181 级联巡检出错", e);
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

    static final class CallOwner {
        final String key;
        final long at;

        CallOwner(String key, long at) {
            this.key = key;
            this.at = at;
        }
    }

    @ChannelHandler.Sharable
    private final class UdpHandler extends SimpleChannelInboundHandler<DatagramPacket> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket packet) {
            byte[] data = ByteBufUtil.getBytes(packet.content());
            InetSocketAddress sender = packet.sender();
            if (blank(data)) {
                return;
            }
            SipMessage msg;
            try {
                msg = SipCodec.parse(data);
            } catch (RuntimeException e) {
                BAD_LOG.warn("级联收到解析不了的 UDP 数据", sender + " " + e.getMessage(), null);
                tap.onMalformed(Transport.UDP, sender, data, e.getMessage());
                return;
            }
            receive(msg, sender, null);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            BAD_LOG.warn("级联 UDP 通道异常", "", cause);
        }
    }

    static boolean blank(byte[] data) {
        for (byte b : data) {
            if (b != '\r' && b != '\n' && b != 0) {
                return false;
            }
        }
        return true;
    }

    // ======================= 配置 =======================

    public static class Builder {
        private String host;
        private String bindAddress;
        private int port = 5061;
        private String userAgent = "iot-protocols-gb28181";
        private String xmlCharset = "GB2312";
        private CascadeHandler handler;
        private SipTap tap;
        private Clock clock = Clock.systemDefaultZone();
        private int requestTimeoutSeconds = 10;
        private int inviteTimeoutSeconds = 9;
        private int minPositionInterval = 5;

        /** Via、Contact 里写的本平台地址（上级能访问到的地址，NAT 后面填公网地址）。不设置时取本机第一个 IPv4 地址 */
        public Builder host(String host) {
            this.host = host;
            return this;
        }

        /** 只监听某个地址，不设置时监听所有网卡 */
        public Builder bindAddress(String bindAddress) {
            this.bindAddress = bindAddress;
            return this;
        }

        /** 本地 UDP 端口，默认 5061；0 表示系统分配 */
        public Builder port(int port) {
            this.port = port;
            return this;
        }

        public Builder userAgent(String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        /** 发给上级的 MANSCDP 声明的字符集，默认 GB2312（目录里的中文名按 GB18030 编码） */
        public Builder xmlCharset(String xmlCharset) {
            this.xmlCharset = xmlCharset;
            return this;
        }

        public Builder handler(CascadeHandler handler) {
            this.handler = handler;
            return this;
        }

        /** 原始报文记录：deviceId 参数传的是上级的 key */
        public Builder tap(SipTap tap) {
            this.tap = tap;
            return this;
        }

        public Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        /** REGISTER、MESSAGE、NOTIFY、BYE 等待应答的超时，默认 10 秒 */
        public Builder requestTimeoutSeconds(int seconds) {
            this.requestTimeoutSeconds = seconds;
            return this;
        }

        /** 收到 INVITE 后最多等上层准备推流多久，超时回 408，默认 9 秒 */
        public Builder inviteTimeoutSeconds(int seconds) {
            this.inviteTimeoutSeconds = seconds;
            return this;
        }

        /** 位置订阅的最小上报间隔，秒，默认 5（上级要求更短的按这个发） */
        public Builder minPositionInterval(int seconds) {
            this.minPositionInterval = seconds;
            return this;
        }

        public Gb28181CascadeClient build() {
            return new Gb28181CascadeClient(this);
        }
    }
}
