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
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.ScheduledFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 809 下级平台（企业平台）这一侧：把车辆数据转发给上级平台（政府监管平台）。
 * <pre>
 *            主链路（我方是客户端）：登录 0x1001、链路保持 0x1005、车辆定位 0x1200、查岗应答 0x1300、
 *                                  督办应答 0x1400、拍照应答 0x1500、静态信息 0x1600
 * 下级平台 ──────────────────────────────────────────────► 上级平台
 *          ◄──────────────────────────────────────────────
 *            从链路（我方是服务端）：从链路登录 0x9001、链路保持 0x9005、数量通知 0x9101、查岗 0x9300、
 *                                  报警督办 0x9400、车辆监管 0x9500、静态信息请求 0x9600
 * </pre>
 * 两条链路缺一不可：主链路断了，数据传不上去；从链路断了，收不到查岗、督办，同样会被通报。
 * <p>
 * 请求从从链路进来，应答从主链路出去。
 */
public class Jt809LowerPlatform {

    private static final Logger log = LoggerFactory.getLogger(Jt809LowerPlatform.class);

    /**
     * 链路断开时最多缓存多少条定位，超过后丢弃最早的
     */
    private static final int MAX_BUFFERED = 10_000;
    /**
     * 恢复后补报的速度：每 200 毫秒最多补报这么多个定位点（5 个点一条 0x1203）
     */
    private static final int RESEND_PER_TICK = 100;

    /**
     * 从链路上的请求由业务代码处理：拍照要转成 808 指令发给终端，静态信息要查车辆档案
     */
    public interface Callbacks {
        /**
         * 上级平台要求拍照。返回的结果完成后，通过主链路回 0x1502
         */
        default CompletableFuture<VehicleBodies.TakePhotoAck> takePhoto(String plate, int color, VehicleBodies.TakePhotoReq req) {
            return CompletableFuture.completedFuture(null);
        }

        /**
         * 上级平台要求补报车辆静态信息，返回 null 表示没有这辆车
         */
        default Map<String, String> staticInfo(String plate, int color) {
            return null;
        }

        /**
         * 收到报警督办，要通知值班人员处理
         */
        default void onUrgeTodo(String plate, int color, VehicleBodies.UrgeTodo urge) {
        }

        /**
         * 收到上级平台下发的平台间报文（通知），要展示给值班人员
         */
        default void onPlatformInfo(PlatformMsg.PostQuery info) {
        }

        /**
         * 收到查岗，要尽快通知值班人员回答（页面提醒、消息推送）
         */
        default void onPostQuery(PlatformMsg.PostQuery query) {
        }

        /**
         * 这个类自己不处理的消息：从链路上不认识的业务和子业务（0x9200 动态信息交换、0x9400 / 0x9500 / 0x9600 下的其他子业务等），
         * 主链路上的链路通知（0x9007 从链路断开通知等）。需要的话用 {@link #sendMain} 回应答。
         * 在 IO 线程上调用，不能阻塞
         *
         * @param msg      完整消息，数据体已经按 {@link Jt809Codecs.Decoder#decodeBody(int, io.netty.buffer.ByteBuf, boolean)} 解析
         * @param downLink 是不是从链路上收到的
         */
        default void onUnhandled(Jt809Message msg, boolean downLink) {
        }
    }

    /**
     * 一条待发送的定位：链路断开期间缓存起来，恢复后补报
     */
    private static final class Pending {
        final String plate;
        final int color;
        final ExgMsg.GnssData gnss;

        Pending(String plate, int color, ExgMsg.GnssData gnss) {
            this.plate = plate;
            this.color = color;
            this.gnss = gnss;
        }
    }

    /**
     * 一条待处理的报警督办
     */
    public static final class Supervision {
        public final String plate;
        public final int color;
        public final VehicleBodies.UrgeTodo urge;

        Supervision(String plate, int color, VehicleBodies.UrgeTodo urge) {
            this.plate = plate;
            this.color = color;
            this.urge = urge;
        }

        @Override
        public String toString() {
            return plate + " " + urge;
        }
    }

    private final String upperHost;
    private final int upperPort;
    private final long userId;
    private final String password;
    private final String downLinkIp;
    private final int downLinkPort;
    private final int linkTestSeconds;
    private final Jt809Config config;

    private final EventLoopGroup group = new NioEventLoopGroup(2);
    private final AtomicLong serial = new AtomicLong();
    private final AtomicLong warnInfoId = new AtomicLong(1);
    private final LongAdder sentLocations = new LongAdder();
    private final LongAdder resentLocations = new LongAdder();
    private final LongAdder droppedLocations = new LongAdder();
    private final List<PlatformMsg.PostQuery> pendingQueries = new CopyOnWriteArrayList<>();
    private final List<Supervision> pendingSupervisions = new CopyOnWriteArrayList<>();
    private final Deque<Pending> buffer = new ArrayDeque<>();
    /**
     * 保护 buffer 和补报任务。用锁而不是 synchronized：sendLocation 可能在虚拟线程上调用，synchronized 会钉住载体线程
     */
    private final ReentrantLock bufferLock = new ReentrantLock();
    private volatile int maxFrameLength = Jt809Codecs.MAX_FRAME_LENGTH;
    /**
     * 每秒发出的定位点数，按秒分桶，用来和上级平台的 0x9101 对账
     */
    private final Map<Long, LongAdder> sentPerSecond = new ConcurrentHashMap<>();
    private volatile String lastReconcile;
    private volatile Callbacks callbacks = new Callbacks() {
    };

    private volatile Channel mainLink;
    private volatile boolean loggedIn;
    private volatile long verifyCode = -1;
    private volatile boolean downLinkConnected;
    private volatile boolean stopped;
    private Channel downLinkServer;
    private String downLinkBind;
    private ScheduledFuture<?> linkTest;
    private ScheduledFuture<?> resendTask;

    public Jt809LowerPlatform(String upperHost, int upperPort, long userId, String password,
                              String downLinkIp, int downLinkPort, int linkTestSeconds, Jt809Config config) {
        this.upperHost = upperHost;
        this.upperPort = upperPort;
        this.userId = userId;
        this.password = password;
        this.downLinkIp = downLinkIp;
        this.downLinkPort = downLinkPort;
        this.linkTestSeconds = linkTestSeconds;
        this.config = config;
    }

    /**
     * 从链路服务端只监听某个地址，start 之前设置。不设置时监听所有网卡（上级平台要能连进来）
     */
    public void setDownLinkBind(String address) {
        this.downLinkBind = address;
    }

    public void setCallbacks(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    /**
     * 帧长上限（转义后的线路字节数），start 之前设置。默认 {@link Jt809Codecs#MAX_FRAME_LENGTH}
     */
    public void setMaxFrameLength(int maxFrameLength) {
        this.maxFrameLength = maxFrameLength;
    }

    public void start() throws InterruptedException {
        ChannelFuture bind = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        Jt809Codecs.addTo(ch.pipeline(), config, maxFrameLength, true);
                        ch.pipeline().addLast(new DownLinkHandler());
                    }
                }).bind(downLinkBind == null ? new InetSocketAddress(downLinkPort) : new InetSocketAddress(downLinkBind, downLinkPort));
        // 不用 sync()：它内部是 Object.wait，在虚拟线程上会钉住载体线程
        NettyFutures.sync(bind);
        downLinkServer = bind.channel();
        log.info("809 从链路服务端已启动，端口 {}", downLinkPort);
        connectMainLink();
    }

    public void stop() {
        stopped = true;
        if (mainLink != null && mainLink.isActive()) {
            // 主动断开前先发注销，上级平台就知道这是正常下线，不是故障
            NettyFutures.awaitUninterruptibly(mainLink.writeAndFlush(new Jt809Message(Jt809Message.UP_DISCONNECT_REQ,
                    serial.incrementAndGet(), new LinkBodies.DisconnectReq(userId, password))), 1, TimeUnit.SECONDS);
            mainLink.close();
        }
        if (downLinkServer != null) {
            downLinkServer.close();
        }
        group.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }

    // ==================== 上报 ====================

    /**
     * 上报一条实时定位。主链路没登录时缓存起来，恢复后用 0x1203 补报
     */
    public boolean sendLocation(String plate, int plateColor, ExgMsg.GnssData gnss) {
        Channel ch = mainLink;
        // 写缓冲积压（上级平台收得慢）时也先进缓存，否则出站数据会在内存里无限堆积
        if (!loggedIn || ch == null || !ch.isActive() || !ch.isWritable()) {
            enqueue(new Pending(plate, plateColor, gnss));
            return false;
        }
        ch.writeAndFlush(new Jt809Message(Jt809Message.UP_EXG_MSG, serial.incrementAndGet(),
                new ExgMsg(plate, plateColor, ExgMsg.REAL_LOCATION, gnss)));
        sentLocations.increment();
        countSent(1);
        return true;
    }

    /**
     * 补报历史定位（终端盲区补传的数据）：不能当实时定位发，进缓存队列，按 5 个一条用 0x1203 补报
     */
    public void sendHistory(String plate, int plateColor, ExgMsg.GnssData gnss) {
        enqueue(new Pending(plate, plateColor, gnss));
        if (loggedIn) {
            startResend();
        }
    }

    /**
     * 上传车辆注册信息 0x1201：车辆第一次转发时报一次，告诉上级平台车上装的是什么终端
     */
    public boolean registerVehicle(String plate, int plateColor, VehicleBodies.VehicleRegister reg) {
        return sendMain(Jt809Message.UP_EXG_MSG, new ExgMsg(plate, plateColor, ExgMsg.REGISTER, reg));
    }

    /**
     * 上报报警信息 0x1402
     *
     * @param beijingTime 报警时间（北京时间），协议里是 UTC，这里负责换算
     */
    public boolean sendWarn(String plate, int plateColor, int warnType, LocalDateTime beijingTime, String content) {
        VehicleBodies.WarnInfo w = new VehicleBodies.WarnInfo(VehicleBodies.WarnInfo.SOURCE_TERMINAL, warnType,
                VehicleBodies.beijingToUtc(beijingTime), warnInfoId.getAndIncrement(), content);
        boolean ok = sendMain(Jt809Message.UP_WARN_MSG, new VehicleMsg(plate, plateColor, VehicleBodies.WARN_INFO, w));
        if (ok) {
            log.info("上报报警 {}：{}", plate, w);
        }
        return ok;
    }

    /**
     * 值班人员回答查岗。信息 ID 必须和查岗请求一致
     */
    public boolean answerPostQuery(long infoId, String answer) {
        PlatformMsg.PostQuery q = null;
        for (PlatformMsg.PostQuery p : pendingQueries) {
            if (p.infoId == infoId) {
                q = p;
            }
        }
        if (q == null || !sendMain(Jt809Message.UP_PLATFORM_MSG, new PlatformMsg(PlatformMsg.POST_QUERY_ACK,
                new PlatformMsg.PostQuery(q.objectType, q.objectId, q.infoId, answer)))) {
            return false;
        }
        pendingQueries.remove(q);
        log.info("已回答查岗 {}：{}", infoId, answer);
        return true;
    }

    /**
     * 回答查岗，不依赖内存里的待办（平台重启后，从数据库里取出来的查岗也能回答）
     */
    public boolean answerPostQuery(int objectType, String objectId, long infoId, String answer) {
        boolean ok = sendMain(Jt809Message.UP_PLATFORM_MSG, new PlatformMsg(PlatformMsg.POST_QUERY_ACK,
                new PlatformMsg.PostQuery(objectType, objectId, infoId, answer)));
        if (ok) {
            pendingQueries.removeIf(p -> p.infoId == infoId);
            log.info("已回答查岗 {}：{}", infoId, answer);
        }
        return ok;
    }

    /**
     * 应答报警督办，不依赖内存里的待办
     */
    public boolean answerSupervision(String plate, int color, long supervisionId, int result) {
        VehicleBodies.UrgeTodoAck ack = new VehicleBodies.UrgeTodoAck(supervisionId, result);
        boolean ok = sendMain(Jt809Message.UP_WARN_MSG, new VehicleMsg(plate, color, VehicleBodies.URGE_TODO_ACK, ack));
        if (ok && result != VehicleBodies.UrgeTodoAck.PROCESSING) {
            pendingSupervisions.removeIf(s -> s.urge.supervisionId == supervisionId);
        }
        return ok;
    }

    /**
     * 值班人员处理报警督办，回 0x1401
     *
     * @param result {@link VehicleBodies.UrgeTodoAck#DONE} 等
     */
    public boolean answerSupervision(long supervisionId, int result) {
        Supervision s = null;
        for (Supervision p : pendingSupervisions) {
            if (p.urge.supervisionId == supervisionId) {
                s = p;
            }
        }
        VehicleBodies.UrgeTodoAck ack = new VehicleBodies.UrgeTodoAck(supervisionId, result);
        if (s == null || !sendMain(Jt809Message.UP_WARN_MSG, new VehicleMsg(s.plate, s.color, VehicleBodies.URGE_TODO_ACK, ack))) {
            return false;
        }
        // "处理中"之后还要再报一次最终结果，所以只有最终结果才从待办里移除
        if (result != VehicleBodies.UrgeTodoAck.PROCESSING) {
            pendingSupervisions.remove(s);
        }
        log.info("已应答报警督办：{}", ack);
        return true;
    }

    public List<PlatformMsg.PostQuery> pendingQueries() {
        return Collections.unmodifiableList(new ArrayList<>(pendingQueries));
    }

    public List<Supervision> pendingSupervisions() {
        return Collections.unmodifiableList(new ArrayList<>(pendingSupervisions));
    }

    public boolean isLoggedIn() {
        return loggedIn;
    }

    public boolean isDownLinkConnected() {
        return downLinkConnected;
    }

    public long sentLocations() {
        return sentLocations.sum();
    }

    public long resentLocations() {
        return resentLocations.sum();
    }

    public long droppedLocations() {
        return droppedLocations.sum();
    }

    public int bufferedLocations() {
        bufferLock.lock();
        try {
            return buffer.size();
        } finally {
            bufferLock.unlock();
        }
    }

    /**
     * 最近一次和上级平台对账的结果
     */
    public String lastReconcile() {
        return lastReconcile;
    }

    /**
     * 通过主链路发送任意业务消息（这个类没有封装的业务，比如 0x1200 下的其他子业务、0x1007 通知）。
     * 主链路没登录或写缓冲积压时返回 false，不缓存
     */
    public boolean sendMain(int msgId, LinkBodies.Body body) {
        return writeMain(msgId, body);
    }

    /**
     * 同 {@link #sendMain(int, LinkBodies.Body)}，数据体是已经编码好的字节（null 表示没有数据体）
     */
    public boolean sendMain(int msgId, byte[] body) {
        return writeMain(msgId, body);
    }

    private boolean writeMain(int msgId, Object body) {
        Channel ch = mainLink;
        if (!loggedIn || ch == null || !ch.isActive() || !ch.isWritable()) {
            return false;
        }
        ch.writeAndFlush(new Jt809Message(msgId, serial.incrementAndGet(), body));
        return true;
    }

    // ==================== 缓存和补报 ====================

    private void enqueue(Pending p) {
        bufferLock.lock();
        try {
            if (buffer.size() >= MAX_BUFFERED) {
                // 缓存满了丢最早的：越早的数据，上级平台越不在乎（考核一般按天算，太久远的补上来也没用）
                buffer.pollFirst();
                droppedLocations.increment();
            }
            buffer.addLast(p);
        } finally {
            bufferLock.unlock();
        }
    }

    private List<Pending> drain(int max) {
        bufferLock.lock();
        try {
            List<Pending> list = new ArrayList<>(Math.min(max, buffer.size()));
            while (list.size() < max && !buffer.isEmpty()) {
                list.add(buffer.pollFirst());
            }
            return list;
        } finally {
            bufferLock.unlock();
        }
    }

    private void startResend() {
        bufferLock.lock();
        try {
            if (resendTask != null && !resendTask.isDone()) {
                return;
            }
            resendTask = group.scheduleAtFixedRate(this::resendTick, 200, 200, TimeUnit.MILLISECONDS);
        } finally {
            bufferLock.unlock();
        }
    }

    /**
     * 补报要限速：链路恢复后如果把积压的几千条一口气发出去，上级平台可能直接把连接断掉
     */
    private void resendTick() {
        if (!loggedIn) {
            return;
        }
        List<Pending> batch = drain(RESEND_PER_TICK);
        if (batch.isEmpty()) {
            bufferLock.lock();
            try {
                if (buffer.isEmpty() && resendTask != null) {
                    resendTask.cancel(false);
                    log.info("补报完成，累计补报 {} 个定位", resentLocations.sum());
                }
            } finally {
                bufferLock.unlock();
            }
            return;
        }
        // 同一辆车的点 5 个一组：0x1203 里的点必须属于同一辆车
        Map<String, List<Pending>> byVehicle = new LinkedHashMap<>();
        for (Pending p : batch) {
            byVehicle.computeIfAbsent(p.plate + "/" + p.color, k -> new ArrayList<>()).add(p);
        }
        List<List<Pending>> vehicles = new ArrayList<>(byVehicle.values());
        for (int v = 0; v < vehicles.size(); v++) {
            List<Pending> list = vehicles.get(v);
            for (int i = 0; i < list.size(); i += VehicleBodies.HistoryLocations.MAX) {
                List<Pending> group = list.subList(i, Math.min(list.size(), i + VehicleBodies.HistoryLocations.MAX));
                List<ExgMsg.GnssData> points = new ArrayList<>(group.size());
                group.forEach(p -> points.add(p.gnss));
                Pending first = group.get(0);
                if (!sendMain(Jt809Message.UP_EXG_MSG, new ExgMsg(first.plate, first.color, ExgMsg.HISTORY_LOCATION,
                        new VehicleBodies.HistoryLocations(points)))) {
                    // 发送途中又断了：这一批里还没发的（这辆车剩下的、后面几辆车的）全部放回队列头部，下次再补
                    List<Pending> rest = new ArrayList<>(list.subList(i, list.size()));
                    for (int w = v + 1; w < vehicles.size(); w++) {
                        rest.addAll(vehicles.get(w));
                    }
                    bufferLock.lock();
                    try {
                        for (int j = rest.size() - 1; j >= 0; j--) {
                            buffer.addFirst(rest.get(j));
                        }
                    } finally {
                        bufferLock.unlock();
                    }
                    return;
                }
                resentLocations.add(points.size());
                countSent(points.size());
            }
        }
    }

    private void countSent(int n) {
        long now = Instant.now().getEpochSecond();
        sentPerSecond.computeIfAbsent(now, k -> new LongAdder()).add(n);
        if (sentPerSecond.size() > 7200) {
            sentPerSecond.keySet().removeIf(t -> t < now - 3600);
        }
    }

    /**
     * 上级平台的数量通知：和自己在同一时间段发出的数量比较。时间段边界上的几条可能对不上（发送时刻和接收时刻不同），
     * 差得多才说明有数据丢了
     */
    private void reconcile(VehicleBodies.TotalRecvBack t) {
        long start = t.startInstant().getEpochSecond();
        long end = t.endInstant().getEpochSecond();
        long ours = 0;
        for (Map.Entry<Long, LongAdder> e : sentPerSecond.entrySet()) {
            if (e.getKey() >= start && e.getKey() < end) {
                ours += e.getValue().sum();
            }
        }
        lastReconcile = String.format("%s ~ %s（北京时间）上级平台收到 %d 条，我方发出 %d 条，差 %d 条",
                VehicleBodies.utcToBeijing(t.startUtc).toLocalTime(), VehicleBodies.utcToBeijing(t.endUtc).toLocalTime(),
                t.count, ours, ours - t.count);
        log.info("数量对账：{}", lastReconcile);
    }

    // ==================== 主链路 ====================

    private void connectMainLink() {
        if (stopped) {
            return;
        }
        new Bootstrap().group(group).channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        // 3 个链路保持周期都没收到任何数据（包括 0x1006），按断线处理：半开连接上写出去的定位会白白丢掉
                        ch.pipeline().addLast(new io.netty.handler.timeout.IdleStateHandler(Math.max(30, linkTestSeconds * 3), 0, 0, TimeUnit.SECONDS));
                        Jt809Codecs.addTo(ch.pipeline(), config, maxFrameLength, true);
                        ch.pipeline().addLast(new MainLinkHandler());
                    }
                }).connect(upperHost, upperPort).addListener((ChannelFuture f) -> {
                    if (!f.isSuccess()) {
                        log.warn("809 主链路连接 {}:{} 失败：{}", upperHost, upperPort, f.cause().toString());
                        reconnectLater();
                    }
                });
    }

    /** 连续重连失败的次数，登录成功后清零 */
    private volatile int reconnectAttempts;

    private void reconnectLater() {
        if (!stopped) {
            // 指数退避：3、6、12、24、48、60 秒……口令错误、上级平台故障时不会每几秒冲一次
            int n = Math.min(reconnectAttempts++, 5);
            long delay = Math.min(60, 3L << n) + ThreadLocalRandom.current().nextLong(0, 3);
            group.schedule(this::connectMainLink, delay, TimeUnit.SECONDS);
        }
    }

    class MainLinkHandler extends SimpleChannelInboundHandler<Jt809Message> {

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            mainLink = ctx.channel();
            log.info("809 主链路已连接，登录中");
            ctx.writeAndFlush(new Jt809Message(Jt809Message.UP_CONNECT_REQ, serial.incrementAndGet(),
                    new LinkBodies.ConnectReq(userId, password, downLinkIp, downLinkPort)));
            // 上级平台不回 0x1002 时不能一直挂着
            ctx.executor().schedule(() -> {
                if (!loggedIn && ctx.channel().isActive()) {
                    log.warn("809 主链路 30 秒没有收到登录应答，断开重连");
                    ctx.close();
                }
            }, 30, TimeUnit.SECONDS);
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
            if (evt instanceof io.netty.handler.timeout.IdleStateEvent) {
                log.warn("809 主链路长时间没有收到数据，判定断线");
                ctx.close();
                return;
            }
            ctx.fireUserEventTriggered(evt);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Jt809Message msg) {
            switch (msg.getMsgId()) {
                case Jt809Message.UP_CONNECT_RSP: {
                    LinkBodies.ConnectRsp r = msg.getBody();
                    if (r.result != LinkBodies.ConnectRsp.SUCCESS) {
                        log.warn("809 主链路登录失败，结果 {}", r.result);
                        ctx.close();
                        return;
                    }
                    verifyCode = r.verifyCode;
                    loggedIn = true;
                    reconnectAttempts = 0;
                    log.info("809 主链路登录成功，校验码 {}", r.verifyCode);
                    if (linkTest != null) {
                        linkTest.cancel(false);
                    }
                    linkTest = ctx.channel().eventLoop().scheduleAtFixedRate(() -> ctx.writeAndFlush(
                                    new Jt809Message(Jt809Message.UP_LINKTEST_REQ, serial.incrementAndGet(), null)),
                            linkTestSeconds, linkTestSeconds, TimeUnit.SECONDS);
                    if (bufferedLocations() > 0) {
                        log.info("链路恢复，开始补报 {} 个缓存的定位", bufferedLocations());
                        startResend();
                    }
                    break;
                }
                case Jt809Message.UP_LINKTEST_RSP:
                    break;
                default:
                    log.info("809 主链路收到 {}", msg);
                    unhandled(msg, false);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            loggedIn = false;
            if (linkTest != null) {
                linkTest.cancel(false);
            }
            log.warn("809 主链路断开，稍后重连");
            reconnectLater();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }
    }

    // ==================== 从链路 ====================

    /** 从链路连接是否通过了 0x9001 校验：从链路端口对外开放，不能谁连上来都能发查岗、督办 */
    private static final AttributeKey<Boolean> DOWN_AUTHED = AttributeKey.valueOf("jt809.downAuthed");
    /** 待回答的查岗、督办最多留多少条，防止被灌爆 */
    private static final int MAX_PENDING = 200;

    @ChannelHandler.Sharable
    class DownLinkHandler extends SimpleChannelInboundHandler<Jt809Message> {

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Jt809Message msg) {
            if (msg.getAccessCode() != config.getAccessCode()) {
                log.warn("809 从链路 {} 接入码 {} 不对，断开", RealAddress.of(ctx.channel()), msg.getAccessCode());
                ctx.close();
                return;
            }
            boolean authed = Boolean.TRUE.equals(ctx.channel().attr(DOWN_AUTHED).get());
            if (msg.getMsgId() != Jt809Message.DOWN_CONNECT_REQ && !authed) {
                log.warn("809 从链路 {} 没有登录就发 {}，断开", RealAddress.of(ctx.channel()), msg);
                ctx.close();
                return;
            }
            switch (msg.getMsgId()) {
                case Jt809Message.DOWN_CONNECT_REQ: {
                    LinkBodies.DownConnectReq r = msg.getBody();
                    // 从链路登录：上级平台带回主链路登录时给的校验码，对不上就拒绝，防止别人冒充上级平台
                    int result = r.verifyCode == verifyCode ? 0 : 1;
                    log.info("809 从链路登录，校验码 {}，结果 {}", r.verifyCode, result);
                    ChannelFuture f = ctx.writeAndFlush(new Jt809Message(Jt809Message.DOWN_CONNECT_RSP, serial.incrementAndGet(),
                            new LinkBodies.DownConnectRsp(result)));
                    if (result == 0) {
                        ctx.channel().attr(DOWN_AUTHED).set(true);
                        downLinkConnected = true;
                    } else {
                        // 校验失败只断开这条连接，不影响已经登录好的从链路
                        f.addListener(ChannelFutureListener.CLOSE);
                    }
                    break;
                }
                case Jt809Message.DOWN_LINKTEST_REQ:
                    ctx.writeAndFlush(new Jt809Message(Jt809Message.DOWN_LINKTEST_RSP, serial.incrementAndGet(), null));
                    break;
                case Jt809Message.DOWN_DISCONNECT_REQ:
                    // 上级平台注销从链路：回应答，连接由上级平台断开
                    log.info("809 上级平台注销从链路 {}", msg.<Object>getBody());
                    ctx.writeAndFlush(new Jt809Message(Jt809Message.DOWN_DISCONNECT_RSP, serial.incrementAndGet(), null));
                    unhandled(msg, true);
                    break;
                case Jt809Message.DOWN_PLATFORM_MSG:
                    onPlatformMsg(msg);
                    break;
                case Jt809Message.DOWN_WARN_MSG:
                    onWarnMsg(msg);
                    break;
                case Jt809Message.DOWN_CTRL_MSG:
                    onCtrlMsg(msg);
                    break;
                case Jt809Message.DOWN_BASE_MSG:
                    onBaseMsg(msg);
                    break;
                case Jt809Message.DOWN_TOTAL_RECV_BACK_MSG:
                    reconcile(msg.getBody());
                    break;
                default:
                    log.info("809 从链路收到 {}", msg);
                    unhandled(msg, true);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (Boolean.TRUE.equals(ctx.channel().attr(DOWN_AUTHED).get())) {
                downLinkConnected = false;
                log.warn("809 从链路断开");
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }
    }

    /**
     * 交给使用方处理；回调抛异常不能影响链路
     */
    private void unhandled(Jt809Message msg, boolean downLink) {
        try {
            callbacks.onUnhandled(msg, downLink);
        } catch (RuntimeException e) {
            log.warn("809 onUnhandled 处理 {} 抛出异常", msg, e);
        }
    }

    private void onPlatformMsg(Jt809Message msg) {
        PlatformMsg p = msg.getBody();
        if (p.getSubType() == PlatformMsg.POST_QUERY_REQ) {
            PlatformMsg.PostQuery q = p.getData();
            if (pendingQueries.size() >= MAX_PENDING) {
                pendingQueries.remove(0);
            }
            pendingQueries.add(q);
            // 查岗必须由值班人员回答，不能自动应答：监管要检查的就是有没有人值守
            log.warn("收到上级平台查岗 {}：{}，请值班人员尽快回答", q.infoId, q.content);
            callbacks.onPostQuery(q);
        } else if (p.getSubType() == PlatformMsg.INFO_REQ) {
            PlatformMsg.PostQuery info = p.getData();
            log.info("收到上级平台报文 {}：{}", info.infoId, info.content);
            callbacks.onPlatformInfo(info);
            // 平台间报文的应答只表示"收到了"，可以自动回；内容要展示给值班人员
            sendMain(Jt809Message.UP_PLATFORM_MSG, new PlatformMsg(PlatformMsg.INFO_ACK, info.infoId));
        } else {
            log.info("809 从链路收到平台消息 {}", p);
            unhandled(msg, true);
        }
    }

    private void onWarnMsg(Jt809Message msg) {
        VehicleMsg m = msg.getBody();
        if (m.getSubType() != VehicleBodies.URGE_TODO_REQ) {
            log.info("809 从链路收到报警消息 {}", m);
            unhandled(msg, true);
            return;
        }
        VehicleBodies.UrgeTodo u = m.getData();
        if (pendingSupervisions.size() >= MAX_PENDING) {
            pendingSupervisions.remove(0);
        }
        pendingSupervisions.add(new Supervision(m.getPlate(), m.getPlateColor(), u));
        log.warn("收到报警督办 {}：{}，请值班人员处理", m.getPlate(), u);
        callbacks.onUrgeTodo(m.getPlate(), m.getPlateColor(), u);
    }

    private void onCtrlMsg(Jt809Message msg) {
        VehicleMsg m = msg.getBody();
        if (m.getSubType() != VehicleBodies.TAKE_PHOTO_REQ) {
            log.info("809 从链路收到车辆监管消息 {}", m);
            unhandled(msg, true);
            return;
        }
        VehicleBodies.TakePhotoReq req = m.getData();
        log.info("上级平台要求 {} 拍照：{}", m.getPlate(), req);
        callbacks.takePhoto(m.getPlate(), m.getPlateColor(), req).whenComplete((ack, e) -> {
            VehicleBodies.TakePhotoAck a = ack;
            if (a == null || e != null) {
                a = new VehicleBodies.TakePhotoAck(e == null ? VehicleBodies.TakePhotoAck.UNSUPPORTED : VehicleBodies.TakePhotoAck.FAILED,
                        emptyGnss(), req.lensId, req.size, VehicleBodies.TakePhotoAck.FORMAT_JPG, new byte[0]);
            }
            sendMain(Jt809Message.UP_CTRL_MSG, new VehicleMsg(m.getPlate(), m.getPlateColor(), VehicleBodies.TAKE_PHOTO_ACK, a));
            log.info("拍照应答 {}：{}", m.getPlate(), a);
        });
    }

    private void onBaseMsg(Jt809Message msg) {
        VehicleMsg m = msg.getBody();
        if (m.getSubType() != VehicleBodies.STATIC_INFO_REQ) {
            log.info("809 从链路收到静态信息消息 {}", m);
            unhandled(msg, true);
            return;
        }
        Map<String, String> info = callbacks.staticInfo(m.getPlate(), m.getPlateColor());
        log.info("上级平台要求补报 {} 的静态信息：{}", m.getPlate(), info == null ? "没有这辆车" : info);
        if (info != null) {
            sendMain(Jt809Message.UP_BASE_MSG, new VehicleMsg(m.getPlate(), m.getPlateColor(), VehicleBodies.STATIC_INFO_ACK,
                    new VehicleBodies.StaticInfo(info)));
        }
    }

    private static ExgMsg.GnssData emptyGnss() {
        return new ExgMsg.GnssData(0, LocalDateTime.now(ZoneOffset.ofHours(8)).withNano(0), 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }
}
