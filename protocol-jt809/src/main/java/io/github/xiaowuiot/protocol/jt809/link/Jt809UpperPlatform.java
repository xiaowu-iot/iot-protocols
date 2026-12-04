package io.github.xiaowuiot.protocol.jt809.link;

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
 */
public class Jt809UpperPlatform {

    private static final Logger log = LoggerFactory.getLogger(Jt809UpperPlatform.class);

    private final int port;
    private final long expectedUserId;
    private final String expectedPassword;
    private final Jt809Config config;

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
    private volatile Channel downLink;
    private volatile boolean downLinkOk;

    public Jt809UpperPlatform(int port, long expectedUserId, String expectedPassword, Jt809Config config) {
        this.port = port;
        this.expectedUserId = expectedUserId;
        this.expectedPassword = expectedPassword;
        this.config = config;
    }

    /**
     * 只监听某个地址（比如 127.0.0.1），start 之前设置
     */
    public void setBindAddress(String bindAddress) {
        this.bindAddress = bindAddress;
    }

    public void start() throws InterruptedException {
        server = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        Jt809Codecs.addTo(ch.pipeline(), config);
                        ch.pipeline().addLast(new MainLinkServerHandler());
                    }
                }).bind(bindAddress == null ? new InetSocketAddress(port) : new InetSocketAddress(bindAddress, port)).sync().channel();
        log.info("809 上级平台（模拟）已启动，主链路端口 {}", port);
    }

    public void stop() {
        if (server != null) {
            server.close();
        }
        group.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }

    // ==================== 从链路下发 ====================

    /**
     * 通过从链路向下级平台发起查岗，返回信息 ID
     */
    public long postQuery(String question) {
        long infoId = infoIdSeq.getAndIncrement();
        querySentAt.put(infoId, System.currentTimeMillis());
        sendDown(Jt809Message.DOWN_PLATFORM_MSG,
                new PlatformMsg(PlatformMsg.POST_QUERY_REQ, new PlatformMsg.PostQuery(1, "", infoId, question)));
        log.info("向下级平台查岗 {}：{}", infoId, question);
        return infoId;
    }

    /**
     * 下发平台间报文（通知）
     */
    public long sendInfo(String content) {
        long infoId = infoIdSeq.getAndIncrement();
        sendDown(Jt809Message.DOWN_PLATFORM_MSG,
                new PlatformMsg(PlatformMsg.INFO_REQ, new PlatformMsg.PostQuery(1, "", infoId, content)));
        log.info("下发平台间报文 {}：{}", infoId, content);
        return infoId;
    }

    /**
     * 报警督办：要求下级平台在 deadlineMinutes 分钟内处理这辆车的报警
     */
    public long urgeTodo(String plate, int color, int warnType, int deadlineMinutes) {
        long id = supervisionSeq.getAndIncrement();
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        VehicleBodies.UrgeTodo u = new VehicleBodies.UrgeTodo(3, warnType, nowUtc.minusMinutes(1), id,
                nowUtc.plusMinutes(deadlineMinutes), 0, "李监管", "0755-12345678", "supervise@example.com");
        sendDown(Jt809Message.DOWN_WARN_MSG, new VehicleMsg(plate, color, VehicleBodies.URGE_TODO_REQ, u));
        log.info("向下级平台发起报警督办 {}：{}", plate, u);
        return id;
    }

    public void takePhoto(String plate, int color) {
        sendDown(Jt809Message.DOWN_CTRL_MSG, new VehicleMsg(plate, color, VehicleBodies.TAKE_PHOTO_REQ,
                new VehicleBodies.TakePhotoReq(1, 1)));
        log.info("要求下级平台对 {} 拍照", plate);
    }

    public void requestStaticInfo(String plate, int color) {
        sendDown(Jt809Message.DOWN_BASE_MSG, new VehicleMsg(plate, color, VehicleBodies.STATIC_INFO_REQ, null));
        log.info("要求下级平台补报 {} 的静态信息", plate);
    }

    /**
     * 0x9101：告诉下级平台过去 seconds 秒收到了多少个定位点
     */
    public void notifyTotal(int seconds) {
        long end = System.currentTimeMillis() / 1000;
        long start = end - seconds;
        long n = receiveTimes.stream().filter(t -> t >= start && t < end).count();
        sendDown(Jt809Message.DOWN_TOTAL_RECV_BACK_MSG, new VehicleBodies.TotalRecvBack(n,
                LocalDateTime.ofEpochSecond(start, 0, ZoneOffset.UTC), LocalDateTime.ofEpochSecond(end, 0, ZoneOffset.UTC)));
        log.info("数量通知：过去 {} 秒收到定位 {} 个", seconds, n);
    }

    private void sendDown(int msgId, LinkBodies.Body body) {
        Channel ch = downLink;
        if (ch == null || !downLinkOk) {
            throw new IllegalStateException("从链路没有建立");
        }
        ch.writeAndFlush(new Jt809Message(msgId, serial.incrementAndGet(), body));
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

    public boolean isDownLinkOk() {
        return downLinkOk;
    }

    class MainLinkServerHandler extends SimpleChannelInboundHandler<Jt809Message> {

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Jt809Message msg) {
            switch (msg.getMsgId()) {
                case Jt809Message.UP_CONNECT_REQ:
                    onLogin(ctx, msg);
                    break;
                case Jt809Message.UP_LINKTEST_REQ:
                    ctx.writeAndFlush(new Jt809Message(Jt809Message.UP_LINKTEST_RSP, serial.incrementAndGet(), null));
                    break;
                case Jt809Message.UP_DISCONNECT_REQ:
                    log.info("下级平台注销");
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
            if (m.getSubType() == ExgMsg.REAL_LOCATION) {
                locations.add(m);
                trim(locations, 500);
                realtimePoints.increment();
                receiveTimes.add(now);
            } else if (m.getSubType() == ExgMsg.HISTORY_LOCATION) {
                VehicleBodies.HistoryLocations h = m.getData();
                historyPoints.add(h.list.size());
                h.list.forEach(g -> receiveTimes.add(now));
            } else if (m.getSubType() == ExgMsg.REGISTER) {
                log.info("车辆注册信息 {}：{}", m.getPlate(), m.<Object>getData());
            }
            while (receiveTimes.size() > 100_000) {
                receiveTimes.pollFirst();
            }
        }

        private void onLogin(ChannelHandlerContext ctx, Jt809Message msg) {
            LinkBodies.ConnectReq req = msg.getBody();
            int result;
            if (msg.getAccessCode() != config.getAccessCode()) {
                result = LinkBodies.ConnectRsp.BAD_ACCESS_CODE;
            } else if (req.userId != expectedUserId) {
                result = LinkBodies.ConnectRsp.NOT_REGISTERED;
            } else if (!expectedPassword.equals(req.password)) {
                result = LinkBodies.ConnectRsp.BAD_PASSWORD;
            } else {
                result = LinkBodies.ConnectRsp.SUCCESS;
            }
            long verifyCode = ThreadLocalRandom.current().nextLong(1, 0xFFFFFFFFL);
            log.info("下级平台登录 {}，接入码 {}，结果 {}", req, msg.getAccessCode(), result);
            ctx.writeAndFlush(new Jt809Message(Jt809Message.UP_CONNECT_RSP, serial.incrementAndGet(),
                    new LinkBodies.ConnectRsp(result, result == 0 ? verifyCode : 0)));
            if (result == LinkBodies.ConnectRsp.SUCCESS) {
                connectDownLink(req.downLinkIp, req.downLinkPort, verifyCode);
            }
        }
    }

    /**
     * 主链路登录成功后，上级平台按下级平台给的地址，反过来连从链路
     */
    private void connectDownLink(String ip, int port, long verifyCode) {
        new Bootstrap().group(group).channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        Jt809Codecs.addTo(ch.pipeline(), config);
                        ch.pipeline().addLast(new SimpleChannelInboundHandler<Jt809Message>() {
                            @Override
                            public void channelActive(ChannelHandlerContext ctx) {
                                downLink = ctx.channel();
                                ctx.writeAndFlush(new Jt809Message(Jt809Message.DOWN_CONNECT_REQ,
                                        serial.incrementAndGet(), new LinkBodies.DownConnectReq(verifyCode)));
                            }

                            @Override
                            protected void channelRead0(ChannelHandlerContext ctx, Jt809Message msg) {
                                if (msg.getMsgId() == Jt809Message.DOWN_CONNECT_RSP) {
                                    downLinkOk = msg.<LinkBodies.DownConnectRsp>getBody().result == 0;
                                    log.info("从链路登录{}", downLinkOk ? "成功" : "失败");
                                }
                            }
                        });
                    }
                }).connect(ip, port).addListener((ChannelFuture f) -> {
                    if (!f.isSuccess()) {
                        log.warn("从链路连接 {}:{} 失败：{}", ip, port, f.cause().toString());
                    }
                });
    }
}
