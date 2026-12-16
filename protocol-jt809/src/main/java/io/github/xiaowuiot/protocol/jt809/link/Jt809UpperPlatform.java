package io.github.xiaowuiot.protocol.jt809.link;

import io.github.xiaowuiot.protocol.codec.proxy.RealAddress;

import io.github.xiaowuiot.protocol.codec.util.NettyFutures;
import io.github.xiaowuiot.protocol.jt809.Jt809Config;
import io.github.xiaowuiot.protocol.jt809.Jt809Message;
import io.github.xiaowuiot.protocol.jt809.body.ExgMsg;
import io.github.xiaowuiot.protocol.jt809.body.LinkBodies;
import io.github.xiaowuiot.protocol.jt809.body.PlatformMsg;
import io.github.xiaowuiot.protocol.jt809.body.VehicleBodies;
import io.github.xiaowuiot.protocol.jt809.body.VehicleMsg;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Codecs;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * 809 上级平台（监管平台）的模拟实现，用于测试和演示下级平台的对接。
 * <p>
 * 真实的上级平台是政府部门的系统，对接时只能去他们的测试环境联调，而且排队、时间有限。
 * 自己有一个模拟的上级平台，大部分问题能在联调之前发现。
 * <p>
 * 可以同时接多个下级平台，按数据头里的接入码区分：构造时传入的是第一个（默认）下级平台，其他的用 {@link #addLower} 登记。
 * 每个下级平台有自己的用户名、口令和加密参数；协议版本（2011 / 2019）要和构造时的默认参数一致，登录前要靠它确定数据头长度。
 * 不带接入码的方法（{@link #postQuery(String)} 等）操作默认下级平台。
 * <p>
 * 从链路断开（或连不上）时，通过主链路发 0x9007 通知下级平台，并按 3、6、12……最长 60 秒退避重连，主链路断了就不再重连。
 */
public class Jt809UpperPlatform {

    private static final Logger log = LoggerFactory.getLogger(Jt809UpperPlatform.class);

    /**
     * 一个下级平台的接入信息和链路状态
     */
    public static final class Lower {
        private final long accessCode;
        private final long userId;
        private final String password;
        private final Jt809Config config;
        private final ConcurrentLinkedDeque<Long> receiveTimes = new ConcurrentLinkedDeque<>();
        private volatile Channel mainLink;
        private volatile Channel downLink;
        private volatile boolean downLinkOk;
        private volatile String downIp;
        private volatile int downPort;
        private volatile long verifyCode;
        private volatile int reconnectAttempts;
        private volatile boolean removed;
        /** 从链路正在连接（还没有结果），防止重连任务重复发起 */
        private volatile boolean connecting;

        Lower(long userId, String password, Jt809Config config) {
            this.accessCode = config.getAccessCode();
            this.userId = userId;
            this.password = password;
            this.config = config;
        }

        public long getAccessCode() {
            return accessCode;
        }

        public boolean isMainLinkConnected() {
            Channel ch = mainLink;
            return ch != null && ch.isActive();
        }

        public boolean isDownLinkOk() {
            return downLinkOk;
        }

        @Override
        public String toString() {
            return "Lower{" + accessCode + ", main=" + isMainLinkConnected() + ", down=" + downLinkOk + '}';
        }
    }

    private final int port;
    private final Jt809Config config;
    private final long defaultAccessCode;
    private final Map<Long, Lower> lowers = new ConcurrentHashMap<>();

    private final EventLoopGroup group = new NioEventLoopGroup(2);
    private final AtomicLong serial = new AtomicLong();
    private final AtomicLong infoIdSeq = new AtomicLong(1);
    private final AtomicLong supervisionSeq = new AtomicLong(1001);
    private final List<ExgMsg> locations = new CopyOnWriteArrayList<>();
    private final LongAdder historyPoints = new LongAdder();
    private final LongAdder realtimePoints = new LongAdder();
    private final List<PlatformMsg.PostQuery> answers = new CopyOnWriteArrayList<>();
    private final List<VehicleMsg> received = new CopyOnWriteArrayList<>();
    private final Map<Long, Long> querySentAt = new ConcurrentHashMap<>();
    /**
     * 每个定位点的接收时刻（秒），用于 0x9101 数量通知
     */
    private final ConcurrentLinkedDeque<Long> receiveTimes = new ConcurrentLinkedDeque<>();

    private Channel server;
    private String bindAddress;
    private volatile boolean stopped;
    private volatile int maxFrameLength = Jt809Codecs.MAX_FRAME_LENGTH;
    private volatile long reconnectInitialMillis = 3000;
    private volatile long reconnectMaxMillis = 60_000;

    public Jt809UpperPlatform(int port, long expectedUserId, String expectedPassword, Jt809Config config) {
        this.port = port;
        this.config = config;
        this.defaultAccessCode = config.getAccessCode();
        lowers.put(defaultAccessCode, new Lower(expectedUserId, expectedPassword, config));
    }

    /**
     * 再登记一个下级平台，接入码取 config 里的。已经登记过的接入码会被替换（旧的链路不主动断开）
     */
    public Lower addLower(long userId, String password, Jt809Config lowerConfig) {
        if (lowerConfig.isV2019() != config.isV2019()) {
            throw new IllegalArgumentException("协议版本要和默认下级平台一致：登录之前要靠它确定数据头长度");
        }
        Lower l = new Lower(userId, password, lowerConfig);
        Lower old = lowers.put(l.accessCode, l);
        if (old != null) {
            old.removed = true;
        }
        return l;
    }

    /**
     * 移除一个下级平台并断开它的主从链路
     */
    public void removeLower(long accessCode) {
        Lower l = lowers.remove(accessCode);
        if (l != null) {
            l.removed = true;
            close(l.mainLink);
            close(l.downLink);
        }
    }

    /**
     * 模拟从链路故障：断开这个下级平台的从链路，之后和真实断线一样发 0x9007 并退避重连。联调下级平台的断线处理时用
     */
    public void dropDownLink(long accessCode) {
        close(lower(accessCode).downLink);
    }

    public Lower getLower(long accessCode) {
        return lowers.get(accessCode);
    }

    public List<Lower> lowers() {
        return Collections.unmodifiableList(new ArrayList<>(lowers.values()));
    }

    /**
     * 只监听某个地址（比如 127.0.0.1），start 之前设置
     */
    public void setBindAddress(String bindAddress) {
        this.bindAddress = bindAddress;
    }

    /**
     * 帧长上限（转义后的线路字节数），start 之前设置。默认 {@link Jt809Codecs#MAX_FRAME_LENGTH}
     */
    public void setMaxFrameLength(int maxFrameLength) {
        this.maxFrameLength = maxFrameLength;
    }

    /**
     * 从链路重连的退避时间：第一次等 initialMillis，之后每次翻倍，最长 maxMillis。默认 3 秒、60 秒
     */
    public void setDownLinkReconnect(long initialMillis, long maxMillis) {
        this.reconnectInitialMillis = initialMillis;
        this.reconnectMaxMillis = maxMillis;
    }

    public void start() throws InterruptedException {
        ChannelFuture bind = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        // 登录之前不知道是哪个下级平台：按数据头里的接入码找解密参数，登录成功后连接上记下这个下级平台的参数
                        ch.pipeline().addLast("jt809FrameDecoder", new Jt809Codecs.FrameDecoder(maxFrameLength))
                                .addLast("jt809Decoder", new Jt809Codecs.Decoder(config, code -> {
                                    Lower l = lowers.get(code);
                                    return l == null ? null : l.config;
                                }, true))
                                .addLast("jt809Encoder", new Jt809Codecs.Encoder(config))
                                .addLast(new MainLinkServerHandler());
                    }
                }).bind(bindAddress == null ? new InetSocketAddress(port) : new InetSocketAddress(bindAddress, port));
        NettyFutures.sync(bind);
        server = bind.channel();
        log.info("809 上级平台（模拟）已启动，主链路端口 {}", port);
    }

    public void stop() {
        stopped = true;
        if (server != null) {
            server.close();
        }
        for (Lower l : lowers.values()) {
            close(l.mainLink);
            close(l.downLink);
        }
        group.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }

    private static void close(Channel ch) {
        if (ch != null) {
            ch.close();
        }
    }

    // ==================== 从链路下发 ====================

    /**
     * 通过从链路向默认下级平台发起查岗，返回信息 ID
     */
    public long postQuery(String question) {
        return postQuery(defaultAccessCode, question);
    }

    public long postQuery(long accessCode, String question) {
        long infoId = infoIdSeq.getAndIncrement();
        querySentAt.put(infoId, System.currentTimeMillis());
        sendDown(accessCode, Jt809Message.DOWN_PLATFORM_MSG,
                new PlatformMsg(PlatformMsg.POST_QUERY_REQ, new PlatformMsg.PostQuery(1, "", infoId, question)));
        log.info("向下级平台 {} 查岗 {}：{}", accessCode, infoId, question);
        return infoId;
    }

    /**
     * 下发平台间报文（通知）
     */
    public long sendInfo(String content) {
        return sendInfo(defaultAccessCode, content);
    }

    public long sendInfo(long accessCode, String content) {
        long infoId = infoIdSeq.getAndIncrement();
        sendDown(accessCode, Jt809Message.DOWN_PLATFORM_MSG,
                new PlatformMsg(PlatformMsg.INFO_REQ, new PlatformMsg.PostQuery(1, "", infoId, content)));
        log.info("向下级平台 {} 下发平台间报文 {}：{}", accessCode, infoId, content);
        return infoId;
    }

    /**
     * 报警督办：要求下级平台在 deadlineMinutes 分钟内处理这辆车的报警
     */
    public long urgeTodo(String plate, int color, int warnType, int deadlineMinutes) {
        return urgeTodo(defaultAccessCode, plate, color, warnType, deadlineMinutes);
    }

    public long urgeTodo(long accessCode, String plate, int color, int warnType, int deadlineMinutes) {
        long id = supervisionSeq.getAndIncrement();
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        VehicleBodies.UrgeTodo u = new VehicleBodies.UrgeTodo(3, warnType, nowUtc.minusMinutes(1), id,
                nowUtc.plusMinutes(deadlineMinutes), 0, "李监管", "0755-12345678", "supervise@example.com");
        sendDown(accessCode, Jt809Message.DOWN_WARN_MSG, new VehicleMsg(plate, color, VehicleBodies.URGE_TODO_REQ, u));
        log.info("向下级平台 {} 发起报警督办 {}：{}", accessCode, plate, u);
        return id;
    }

    public void takePhoto(String plate, int color) {
        takePhoto(defaultAccessCode, plate, color);
    }

    public void takePhoto(long accessCode, String plate, int color) {
        sendDown(accessCode, Jt809Message.DOWN_CTRL_MSG, new VehicleMsg(plate, color, VehicleBodies.TAKE_PHOTO_REQ,
                new VehicleBodies.TakePhotoReq(1, 1)));
        log.info("要求下级平台 {} 对 {} 拍照", accessCode, plate);
    }

    public void requestStaticInfo(String plate, int color) {
        requestStaticInfo(defaultAccessCode, plate, color);
    }

    public void requestStaticInfo(long accessCode, String plate, int color) {
        sendDown(accessCode, Jt809Message.DOWN_BASE_MSG, new VehicleMsg(plate, color, VehicleBodies.STATIC_INFO_REQ, null));
        log.info("要求下级平台 {} 补报 {} 的静态信息", accessCode, plate);
    }

    /**
     * 0x9101：告诉默认下级平台过去 seconds 秒收到了多少个定位点（所有下级平台合计，和只接一个下级平台时一致）
     */
    public void notifyTotal(int seconds) {
        notifyTotal(defaultAccessCode, seconds, receiveTimes);
    }

    /**
     * 0x9101：告诉这个下级平台过去 seconds 秒从它那里收到了多少个定位点
     */
    public void notifyTotal(long accessCode, int seconds) {
        notifyTotal(accessCode, seconds, lower(accessCode).receiveTimes);
    }

    private void notifyTotal(long accessCode, int seconds, ConcurrentLinkedDeque<Long> times) {
        long end = System.currentTimeMillis() / 1000;
        long start = end - seconds;
        long n = times.stream().filter(t -> t >= start && t < end).count();
        sendDown(accessCode, Jt809Message.DOWN_TOTAL_RECV_BACK_MSG, new VehicleBodies.TotalRecvBack(n,
                LocalDateTime.ofEpochSecond(start, 0, ZoneOffset.UTC), LocalDateTime.ofEpochSecond(end, 0, ZoneOffset.UTC)));
        log.info("数量通知 {}：过去 {} 秒收到定位 {} 个", accessCode, seconds, n);
    }

    /**
     * 通过从链路给某个下级平台发任意业务消息
     *
     * @throws IllegalStateException 从链路没有建立
     */
    public void sendDown(long accessCode, int msgId, LinkBodies.Body body) {
        Lower l = lower(accessCode);
        Channel ch = l.downLink;
        if (ch == null || !l.downLinkOk) {
            throw new IllegalStateException("下级平台 " + accessCode + " 的从链路没有建立");
        }
        ch.writeAndFlush(new Jt809Message(msgId, serial.incrementAndGet(), body));
    }

    private Lower lower(long accessCode) {
        Lower l = lowers.get(accessCode);
        if (l == null) {
            throw new IllegalArgumentException("没有登记接入码为 " + accessCode + " 的下级平台");
        }
        return l;
    }

    public List<ExgMsg> locations() {
        return locations;
    }

    /**
     * 只保留最近的若干条，模拟平台要长时间运行（演示环境），不能无限增长
     */
    private static <T> void trim(List<T> list, int max) {
        while (list.size() > max) {
            list.remove(0);
        }
    }

    /**
     * 累计收到的实时定位条数（locations() 只保留最近 500 条）
     */
    public long realtimePoints() {
        return realtimePoints.sum();
    }

    public long historyPoints() {
        return historyPoints.sum();
    }

    public List<PlatformMsg.PostQuery> answers() {
        return answers;
    }

    /**
     * 收到的报警、督办应答、拍照应答、静态信息等
     */
    public List<VehicleMsg> received() {
        return received;
    }

    /**
     * 默认下级平台的从链路是否已登录
     */
    public boolean isDownLinkOk() {
        return isDownLinkOk(defaultAccessCode);
    }

    public boolean isDownLinkOk(long accessCode) {
        Lower l = lowers.get(accessCode);
        return l != null && l.downLinkOk;
    }

    class MainLinkServerHandler extends SimpleChannelInboundHandler<Jt809Message> {

        /** 登录成功后才有 */
        private Lower lower;

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Jt809Message msg) {
            if (msg.getMsgId() != Jt809Message.UP_CONNECT_REQ && lower != null && msg.getAccessCode() != lower.accessCode) {
                log.warn("主链路 {} 接入码 {} 和登录时的 {} 不一致，丢弃 {}", RealAddress.of(ctx.channel()),
                        msg.getAccessCode(), lower.accessCode, msg);
                return;
            }
            switch (msg.getMsgId()) {
                case Jt809Message.UP_CONNECT_REQ:
                    onLogin(ctx, msg);
                    break;
                case Jt809Message.UP_LINKTEST_REQ:
                    ctx.writeAndFlush(new Jt809Message(Jt809Message.UP_LINKTEST_RSP, serial.incrementAndGet(), null));
                    break;
                case Jt809Message.UP_DISCONNECT_REQ:
                    log.info("下级平台 {} 注销", msg.getAccessCode());
                    ctx.writeAndFlush(new Jt809Message(Jt809Message.UP_DISCONNECT_RSP, serial.incrementAndGet(), null));
                    break;
                case Jt809Message.UP_EXG_MSG:
                    onExg(msg.getBody());
                    break;
                case Jt809Message.UP_PLATFORM_MSG: {
                    PlatformMsg p = msg.getBody();
                    if (p.getSubType() == PlatformMsg.POST_QUERY_ACK) {
                        PlatformMsg.PostQuery a = p.getData();
                        answers.add(a);
                        trim(answers, 200);
                        Long sentAt = querySentAt.remove(a.infoId);
                        log.info("收到查岗应答 {}：{}，用时 {} 毫秒", a.infoId, a.content,
                                sentAt == null ? -1 : System.currentTimeMillis() - sentAt);
                    } else if (p.getSubType() == PlatformMsg.INFO_ACK) {
                        log.info("下级平台确认收到报文 {}", p.<Long>getData());
                    }
                    break;
                }
                case Jt809Message.UP_WARN_MSG:
                case Jt809Message.UP_CTRL_MSG:
                case Jt809Message.UP_BASE_MSG: {
                    VehicleMsg m = msg.getBody();
                    received.add(m);
                    trim(received, 200);
                    log.info("收到 {}：{}", m.getPlate(), m.<Object>getData());
                    break;
                }
                default:
                    log.info("主链路收到 {}", msg);
            }
        }

        private void onExg(ExgMsg m) {
            long now = System.currentTimeMillis() / 1000;
            int points = 0;
            if (m.getSubType() == ExgMsg.REAL_LOCATION) {
                locations.add(m);
                trim(locations, 500);
                realtimePoints.increment();
                points = 1;
            } else if (m.getSubType() == ExgMsg.HISTORY_LOCATION) {
                VehicleBodies.HistoryLocations h = m.getData();
                historyPoints.add(h.list.size());
                points = h.list.size();
            } else if (m.getSubType() == ExgMsg.REGISTER) {
                log.info("车辆注册信息 {}：{}", m.getPlate(), m.<Object>getData());
            }
            for (int i = 0; i < points; i++) {
                receiveTimes.add(now);
                if (lower != null) {
                    lower.receiveTimes.add(now);
                }
            }
            while (receiveTimes.size() > 100_000) {
                receiveTimes.pollFirst();
            }
            if (lower != null) {
                while (lower.receiveTimes.size() > 100_000) {
                    lower.receiveTimes.pollFirst();
                }
            }
        }

        private void onLogin(ChannelHandlerContext ctx, Jt809Message msg) {
            LinkBodies.ConnectReq req = msg.getBody();
            Lower l = lowers.get(msg.getAccessCode());
            int result;
            if (l == null) {
                result = LinkBodies.ConnectRsp.BAD_ACCESS_CODE;
            } else if (req.userId != l.userId) {
                result = LinkBodies.ConnectRsp.NOT_REGISTERED;
            } else if (!l.password.equals(req.password)) {
                result = LinkBodies.ConnectRsp.BAD_PASSWORD;
            } else {
                result = LinkBodies.ConnectRsp.SUCCESS;
            }
            long verifyCode = ThreadLocalRandom.current().nextLong(1, 0xFFFFFFFFL);
            log.info("下级平台登录 {}，接入码 {}，结果 {}", req, msg.getAccessCode(), result);
            if (result == LinkBodies.ConnectRsp.SUCCESS) {
                // 之后这条连接按这个下级平台的接入码、加密参数编码
                ctx.channel().attr(Jt809Codecs.CONFIG).set(l.config);
                Channel old = l.mainLink;
                if (old != null && old != ctx.channel()) {
                    log.info("下级平台 {} 重新登录，关闭旧的主链路", l.accessCode);
                    old.close();
                }
                lower = l;
                l.mainLink = ctx.channel();
                l.verifyCode = verifyCode;
                l.downIp = req.downLinkIp;
                l.downPort = req.downLinkPort;
                l.reconnectAttempts = 0;
            }
            ctx.writeAndFlush(new Jt809Message(Jt809Message.UP_CONNECT_RSP, serial.incrementAndGet(),
                    new LinkBodies.ConnectRsp(result, result == 0 ? verifyCode : 0)));
            if (result == LinkBodies.ConnectRsp.SUCCESS) {
                Channel down = l.downLink;
                if (down != null) {
                    // 新的校验码，旧的从链路作废。先清掉引用，关闭时就不会当成断线去重连
                    l.downLink = null;
                    l.downLinkOk = false;
                    down.close();
                }
                connectDownLink(l);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (lower != null && lower.mainLink == ctx.channel()) {
                lower.mainLink = null;
                log.warn("下级平台 {} 的主链路断开", lower.accessCode);
            }
            ctx.fireChannelInactive();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }
    }

    /**
     * 主链路登录成功后，上级平台按下级平台给的地址，反过来连从链路
     */
    private void connectDownLink(Lower l) {
        if (stopped || l.removed || !l.isMainLinkConnected()) {
            return;
        }
        String ip = l.downIp;
        int downPort = l.downPort;
        long verifyCode = l.verifyCode;
        l.connecting = true;
        new Bootstrap().group(group).channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        Jt809Codecs.addTo(ch.pipeline(), l.config, maxFrameLength, true);
                        ch.pipeline().addLast(new SimpleChannelInboundHandler<Jt809Message>() {
                            @Override
                            public void channelActive(ChannelHandlerContext ctx) {
                                l.downLink = ctx.channel();
                                ctx.writeAndFlush(new Jt809Message(Jt809Message.DOWN_CONNECT_REQ,
                                        serial.incrementAndGet(), new LinkBodies.DownConnectReq(verifyCode)));
                            }

                            @Override
                            protected void channelRead0(ChannelHandlerContext ctx, Jt809Message msg) {
                                if (msg.getMsgId() == Jt809Message.DOWN_CONNECT_RSP) {
                                    l.downLinkOk = msg.<LinkBodies.DownConnectRsp>getBody().result == 0;
                                    if (l.downLinkOk) {
                                        l.reconnectAttempts = 0;
                                    }
                                    log.info("下级平台 {} 从链路登录{}", l.accessCode, l.downLinkOk ? "成功" : "失败");
                                } else if (msg.getMsgId() == Jt809Message.UP_DISCONNECT_INFORM) {
                                    log.warn("下级平台 {} 通知主链路断开：{}", l.accessCode, msg.<Object>getBody());
                                } else {
                                    log.info("从链路收到 {}", msg);
                                }
                            }

                            @Override
                            public void channelInactive(ChannelHandlerContext ctx) {
                                if (l.downLink == ctx.channel()) {
                                    l.downLink = null;
                                    l.downLinkOk = false;
                                    log.warn("下级平台 {} 的从链路断开", l.accessCode);
                                    onDownLinkLost(l, LinkBodies.LinkInform.DISCONNECTED);
                                }
                                ctx.fireChannelInactive();
                            }

                            @Override
                            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                                ctx.close();
                            }
                        });
                    }
                }).connect(ip, downPort).addListener((ChannelFuture f) -> {
                    l.connecting = false;
                    if (!f.isSuccess()) {
                        log.warn("从链路连接 {}:{} 失败：{}", ip, downPort, f.cause().toString());
                        onDownLinkLost(l, LinkBodies.LinkInform.CANNOT_CONNECT);
                    }
                });
    }

    /**
     * 从链路断了：主链路还在就发 0x9007 告诉下级平台，然后退避重连
     */
    private void onDownLinkLost(Lower l, int code) {
        if (stopped || l.removed) {
            return;
        }
        Channel main = l.mainLink;
        if (main == null || !main.isActive()) {
            // 主链路也断了：等下级平台重新登录时再连
            return;
        }
        main.writeAndFlush(new Jt809Message(Jt809Message.DOWN_DISCONNECT_INFORM, serial.incrementAndGet(),
                new LinkBodies.LinkInform(code)));
        int n = Math.min(l.reconnectAttempts++, 5);
        long delay = Math.min(reconnectMaxMillis, reconnectInitialMillis << n);
        log.info("{} 毫秒后重连下级平台 {} 的从链路", delay, l.accessCode);
        group.schedule(() -> {
            if (l.downLink == null && !l.connecting) {
                connectDownLink(l);
            }
        }, delay, TimeUnit.MILLISECONDS);
    }
}
