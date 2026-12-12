package io.github.xiaowuiot.protocol.hj212.server;

import io.github.xiaowuiot.protocol.codec.server.TcpServer;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.Hj212Split;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/**
 * 212 接入服务。
 * <p>
 * 和 808 最大的区别：<b>212 没有注册、鉴权这一步</b>，数采仪连上来直接发数据，每条数据里都带着 MN 和密码 PW。
 * 所以收到第一条合法的数据时创建会话，密码不对的数据直接丢弃。2025 版没激活的数采仪 MN 为空，不建会话，
 * 走 1001 / 1002 联网激活（{@link Hj212ActivationHandler}）。
 * <ul>
 *     <li>自动应答按 {@link Hj212Commands#ackFor}：只看 Flag 的应答位，通知类回 9013、上传和数据响应回 9014</li>
 *     <li>分包默认逐包交给 Listener（{@link Builder#splitMode}），每包单独应答；定时清理超时没收齐的组</li>
 *     <li>平台提取回来的数据按 {@link Hj212CommandSender#onPacket} 的规则归属，标 requested 后同样交给 Listener</li>
 * </ul>
 */
public class Hj212Server {

    public static final String PROTOCOL = "hj212";

    private static final Logger log = LoggerFactory.getLogger(Hj212Server.class);
    private static final RateLimitedLog FAILURE_LOG = new RateLimitedLog(log, 1000);

    private final SessionManager sessions;
    private final TcpServer server;
    private final Hj212CommandSender commandSender;
    private final Handler handler;
    private final long splitSweepMillis;
    private volatile ScheduledExecutorService sweeper;

    private Hj212Server(Builder b) {
        this.sessions = b.sessions != null ? b.sessions : new SessionManager();
        this.commandSender = new Hj212CommandSender(sessions);
        commandSender.setKeys(b.keys);
        if (b.clock != null) {
            commandSender.setClock(b.clock);
        }
        this.splitSweepMillis = b.splitSweepMillis;
        Handler handler = new Handler(sessions, b.passwordChecker, b.listener, commandSender, b.autoTimeSync);
        handler.setLockIdentity(b.lockIdentity);
        handler.setAckPolicy(b.ackPolicy);
        handler.setSplitMode(b.splitMode, b.splitListener, b.splitTimeoutMillis);
        this.handler = handler;
        handler.setUnactivatedPolicy(b.unactivatedPolicy);
        commandSender.setActivationHandler(b.activation);
        this.server = new TcpServer("212 接入服务", PROTOCOL, b.port, b.idleSeconds, b.workerThreads,
                pipeline -> {
                    Hj212Codecs.addTo(pipeline, b.keys, Hj212Codecs.Role.PLATFORM, b.plaintextPolicy, b.oversize);
                    pipeline.addLast("handler", handler);
                },
                () -> sessions.closeAll(PROTOCOL));
        // 212 的原始报文里每帧都带明文访问密码 PW：默认不在内存里留一份，要用的上层显式打开
        server.setRawRecording(b.rawRecording);
    }

    public static Builder builder() {
        return new Builder();
    }

    public void start() throws InterruptedException {
        server.start();
        if (splitSweepMillis > 0) {
            // 组包器只在下一个分包到达时顺带检查超时；设备不再发分包的话，缺包回调就一直等不到，所以定时清理
            ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "hj212-split-sweep");
                t.setDaemon(true);
                return t;
            });
            s.scheduleWithFixedDelay(() -> {
                try {
                    handler.getAssembler().sweep();
                } catch (RuntimeException e) {
                    log.warn("清理超时分包失败", e);
                }
            }, splitSweepMillis, splitSweepMillis, TimeUnit.MILLISECONDS);
            sweeper = s;
        }
    }

    public void stop() {
        ScheduledExecutorService s = sweeper;
        if (s != null) {
            s.shutdownNow();
            sweeper = null;
        }
        server.stop();
    }

    /**
     * 网络层统计、原始报文记录
     */
    public TcpServer getTcpServer() {
        return server;
    }

    public SessionManager getSessions() {
        return sessions;
    }

    public Hj212CommandSender getCommandSender() {
        return commandSender;
    }

    /**
     * 业务数据交给谁处理。和 808 一样：future 完成后才回应答。
     */
    @FunctionalInterface
    public interface Listener {
        Listener NOOP = (session, packet) -> CompletableFuture.completedFuture(null);

        CompletionStage<Void> onPacket(Session session, Hj212Packet packet);
    }

    /**
     * 平台收到现场机的报文后自动回什么应答（9013 / 9014），返回 null 表示不回。
     * 业务层要自己回应答、或者厂家扩展命令也要应答时替换
     */
    @FunctionalInterface
    public interface AckPolicy {
        /** 按标准：{@link Hj212Commands#ackFor(Hj212Packet)} */
        AckPolicy STANDARD = Hj212Commands::ackFor;
        /** 一律不自动回 */
        AckPolicy NONE = p -> null;

        String ackFor(Hj212Packet p);
    }

    /**
     * 没激活的数采仪（MN 为空）发来 1001、心跳以外的报文
     */
    public enum UnactivatedPolicy {
        /** 丢弃，包上记 UNACTIVATED_DATA（默认） */
        DROP,
        /** 交给 Listener（会话是临时的、不进会话表），包上记 UNACTIVATED_DATA */
        DELIVER
    }

    @ChannelHandler.Sharable
    public static class Handler extends SimpleChannelInboundHandler<Hj212Packet> {

        private static final DateTimeFormatter SYSTEM_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

        private final SessionManager sessions;
        private final BiPredicate<String, String> passwordChecker;
        private final Listener listener;
        private final Hj212CommandSender commandSender;
        private volatile Hj212Split.Assembler assembler = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
        private final boolean autoTimeSync;
        private static final io.netty.util.AttributeKey<String> PW_FAILED = io.netty.util.AttributeKey.valueOf("hj212.pwFailed");
        private static final RateLimitedLog SWITCH_LOG = new RateLimitedLog(log, 5000);
        private static final RateLimitedLog PASSWORD_LOG = new RateLimitedLog(log, 5000);
        private volatile boolean lockIdentity = true;
        private volatile AckPolicy ackPolicy = AckPolicy.STANDARD;
        private volatile UnactivatedPolicy unactivatedPolicy = UnactivatedPolicy.DROP;
        private static final RateLimitedLog UNACTIVATED_LOG = new RateLimitedLog(log, 5000);

        public Handler(SessionManager sessions, BiPredicate<String, String> passwordChecker, Listener listener) {
            this(sessions, passwordChecker, listener, new Hj212CommandSender(sessions), false);
        }

        public Handler(SessionManager sessions, BiPredicate<String, String> passwordChecker, Listener listener,
                       Hj212CommandSender commandSender, boolean autoTimeSync) {
            this.sessions = sessions;
            this.passwordChecker = passwordChecker;
            this.listener = listener;
            this.commandSender = commandSender;
            this.autoTimeSync = autoTimeSync;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Hj212Packet received) {
            if (received.getMn().isEmpty()) {
                // 2025 版没激活的数采仪：MN 为空，不能进会话表（以 "" 为键注册的话，两台未激活的数采仪会互相顶掉）
                onUnactivated(ctx, received);
                return;
            }
            String expectedMn = ctx.channel().attr(Hj212CommandSender.EXPECTED_MN).get();
            boolean activating = received.getMn().equals(expectedMn) && SessionManager.get(ctx.channel()) == null;
            // 赋码中的现场机用新 MN 回 9011 / 9012：这条连接上可能已经有会话（之前用旧 MN 上报过、后来被重置又发了 1001，
            // 或者上一次赋码失败留下的），这时允许换成新 MN
            boolean activationReply = received.getMn().equals(expectedMn)
                    && (Hj212Commands.REQUEST_ACK.equals(received.getCn()) || Hj212Commands.EXEC_RESULT.equals(received.getCn()));
            if (!passwordChecker.test(received.getMn(), received.getPw())) {
                // 现场机每条数据都带密码，密码错了每条都会失败：同一条连接上同一个 MN 只记一次；
                // 换着 MN 发的连接每一帧都算"第一次"，日志再按时间限频，不让它把有用的日志挤掉
                if (!java.util.Objects.equals(received.getMn(), ctx.channel().attr(PW_FAILED).getAndSet(received.getMn()))) {
                    PASSWORD_LOG.warn("设备密码错误，丢弃", ctx.channel() + " " + received.getMn(), null);
                    sessions.authResult(PROTOCOL, ctx.channel(), received.getMn(), "密码校验", false, "密码错误");
                }
                return;
            }
            Session session = SessionManager.get(ctx.channel());
            boolean switching = activationReply && session != null && !session.getDeviceId().equals(received.getMn());
            if (lockIdentity && session != null && !session.getDeviceId().equals(received.getMn()) && !switching) {
                // 一条连接只认第一个通过校验的 MN：防止已经连上的设备冒用别的 MN 上报数据（顶掉真设备的会话、写进别人的数据）。
                // 数采仪改了 MN 会重新连接，正常不会在同一条连接上换
                SWITCH_LOG.warn("同一条连接上 MN 变了，丢弃", ctx.channel() + " " + session.getDeviceId() + " -> " + received.getMn(), null);
                return;
            }
            if (session == null || !session.getDeviceId().equals(received.getMn())) {
                // 第一条合法数据到达时上线。没有锁定身份时 MN 变了：旧设备下线，按新设备处理
                if (session != null) {
                    if (switching) {
                        log.info("{} 联网激活换号：{} -> {}", ctx.channel(), session.getDeviceId(), received.getMn());
                    }
                    sessions.unregister(ctx.channel());
                }
                // 激活中的数采仪用新 MN 回 9011：按新 MN 上线。赋码最终没成功的话，这个会话由 CommandSender 撤掉
                boolean forActivation = activating || switching;
                sessions.authResult(PROTOCOL, ctx.channel(), received.getMn(), forActivation ? "激活" : "密码校验", true, null);
                session = sessions.register(received.getMn(), PROTOCOL, ctx.channel());
                if (forActivation) {
                    // 存连接上记的那个字符串对象：撤销时按引用比较（Attribute.compareAndSet）
                    ctx.channel().attr(Hj212CommandSender.ACTIVATION_SESSION).set(expectedMn);
                }
            }
            session.touch();
            // 平台下发命令时要用和设备一样的 ST、PW。不能只从数据包里取：现场机上线后第一条可能是 1013 校时请求，
            // 这时还没有任何数据包，平台用空密码下发 1012，现场机会回"PW 错误"
            if (received.getPw() != null) {
                session.setAttribute(Hj212CommandSender.ATTR_PW, received.getPw());
            }
            session.setAttribute(Hj212CommandSender.ATTR_VERSION, received.version());
            // 2025 版：记下最近一次解开加密报文用的密钥，只供诊断。明文报文（心跳、9011 这些本来就不加密）不能把它清掉，
            // 平台下发 1014 用的密钥从 KeyLookup 取，见 Hj212CommandSender
            if (received.isEncrypted()) {
                session.setAttribute(Hj212CommandSender.ATTR_KEY, received.getCipherKey());
            }
            if (received.getSt() != null && !Hj212Packet.ST_SYSTEM.equals(received.getSt())) {
                session.setAttribute(Hj212CommandSender.ATTR_ST, received.getSt());
            }
            // 应答按命令类型和 Flag 的应答位决定（Hj212Commands.ackFor），和版本无关。
            // 通知应答和业务处理无关，先回；分包每一包单独应答（附录 C.58、2017 C.50），和归组无关，也先回
            String ack = ackPolicy.ackFor(received);
            boolean ackedEarly = ack != null && (Hj212Commands.NOTIFY_ACK.equals(ack) || received.isSplit());
            if (ackedEarly) {
                ctx.writeAndFlush(ackPacket(received, ack));
            }
            // 分包默认逐包交出（PASS_THROUGH），MERGE 时收齐才交出合并后的一包
            for (Hj212Packet p : assembler.offer(received)) {
                deliver(ctx, session, p, ackedEarly ? null : ack);
            }
        }

        /**
         * MN 为空的报文（2025 版没激活的数采仪）：
         * <ul>
         *     <li>1001 上传硬件序号：回 9013，记进待激活表；配了激活处理器就交给它，没配就交给 Listener（会话是临时的、不进会话表）</li>
         *     <li>9015 心跳：回 9013，不建会话</li>
         *     <li>其他命令：默认丢弃并记异常（没激活的数采仪不应该上传数据），{@link UnactivatedPolicy#DELIVER} 时交给 Listener</li>
         * </ul>
         * 不调用 passwordChecker：MN 为空无从校验，PW 由激活处理器判断
         */
        private void onUnactivated(ChannelHandlerContext ctx, Hj212Packet p) {
            String ack = ackPolicy.ackFor(p);
            String cn = p.getCn();
            if (Hj212Commands.HARDWARE_SN.equals(cn)) {
                if (ack != null) {
                    ctx.writeAndFlush(ackPacket(p, ack));
                }
                Hj212Activation activation = new Hj212Activation(p, ctx.channel());
                if (activation.hardwareSn() == null) {
                    log.warn("{} 1001 里没有硬件序号 i23005，不能激活", ctx.channel());
                }
                if (!commandSender.registerActivation(activation)) {
                    // 待激活表满了：多半是有人开很多连接刷 1001，不记、不往上交（交上去也赋不了码）
                    UNACTIVATED_LOG.warn("待激活表已满（" + commandSender.activationCount() + "），1001 不再记录",
                            ctx.channel().toString(), null);
                    return;
                }
                Hj212ActivationHandler h = commandSender.getActivationHandler();
                if (h != null) {
                    try {
                        h.onHardwareInfo(activation);
                    } catch (RuntimeException e) {
                        log.warn("{} 激活处理失败", ctx.channel(), e);
                    }
                } else {
                    listener.onPacket(new Session("", PROTOCOL, ctx.channel()), p);
                }
                return;
            }
            if (Hj212Commands.HEARTBEAT.equals(cn)) {
                if (ack != null) {
                    ctx.writeAndFlush(ackPacket(p, ack));
                }
                return;
            }
            p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.UNACTIVATED_DATA, -1, cn));
            if (unactivatedPolicy == UnactivatedPolicy.DROP) {
                UNACTIVATED_LOG.warn("没激活的数采仪（MN 为空）发来 " + cn + "，丢弃", ctx.channel().toString(), null);
                return;
            }
            boolean early = ack != null && (Hj212Commands.NOTIFY_ACK.equals(ack) || p.isSplit());
            if (early) {
                ctx.writeAndFlush(ackPacket(p, ack));
            }
            String lateAck = early ? null : ack;
            listener.onPacket(new Session("", PROTOCOL, ctx.channel()), p).whenComplete((v, e) -> {
                if (e == null && lateAck != null) {
                    ctx.writeAndFlush(ackPacket(p, lateAck));
                }
            });
        }

        /**
         * MN 为空、1001 和心跳以外的报文怎么办，默认丢弃
         */
        public void setUnactivatedPolicy(UnactivatedPolicy policy) {
            this.unactivatedPolicy = policy;
        }

        /**
         * @param ack 还没回、要在处理之后回的应答，null 表示不用回或者已经回过了
         */
        private void deliver(ChannelHandlerContext ctx, Session session, Hj212Packet p, String ack) {
            if (commandSender.onPacket(p, ctx.channel())) {
                if (!deliveredWhenRequested(p.getCn())) {
                    // 9011 / 9012 / 9013，以及参数命令的返回数据（比如 1011 的现场机时间）：交给等待方就够了。
                    // 要求应答的照样回
                    if (ack != null) {
                        ctx.writeAndFlush(ackPacket(p, ack));
                    }
                    return;
                }
                // 平台提取回来的数据（历史数据、3020 日志和状态、3019 标识、2017 的 3015 留样信息）：标上 requested，
                // 也交给业务处理（补进数据库），实时报警可以按这个标记跳过。Flag 要求应答就回 9014（2025 C.56、2017 C.48）
                p.markRequested();
            }
            if (Hj212Commands.HEARTBEAT.equals(p.getCn())) {
                // 2025 版心跳包（表 C.54）：会话已经刷新过了，9013 也回过了，不往下游送
                return;
            }
            if (Hj212Commands.TIME_CALIBRATION_REQ.equals(p.getCn())) {
                onTimeCalibration(p);
                return;
            }
            Hj212Packet packet = p;
            String lateAck = ack;
            listener.onPacket(session, packet).whenComplete((v, e) -> {
                if (e != null) {
                    FAILURE_LOG.warn("处理失败，不回应答", ctx.channel() + " " + packet.getMn(), e);
                    return;
                }
                // 只有 Flag 要求应答的才回，回多了有的数采仪会当成指令，报错；业务处理成功才回，失败了让现场机重发
                if (lateAck != null) {
                    ctx.writeAndFlush(ackPacket(packet, lateAck));
                }
            });
        }

        /**
         * 提取回来的哪些数据也交给 Listener：监测数据 2xxx 和现场机信息类 3015、3019、3020（现场机也会主动上传，业务要入库）。
         * 参数响应（1011、1061、1063、3017、3018）只进 {@link Hj212CommandSender.Result#data}
         */
        private static boolean deliveredWhenRequested(String cn) {
            return cn.length() == 4 && cn.charAt(0) == '2' || Hj212Commands.OVER_LIMIT_SAMPLE.equals(cn)
                    || Hj212Commands.GET_SN.equals(cn) || Hj212Commands.GET_INFO.equals(cn);
        }

        private static Hj212Packet ackPacket(Hj212Packet p, String ackCn) {
            return Hj212Commands.NOTIFY_ACK.equals(ackCn) ? p.reply(Hj212Commands.NOTIFY_ACK) : p.dataAck();
        }

        /**
         * 平台收到现场机报文后回什么应答，默认按 {@link Hj212Commands#ackFor(Hj212Packet)}
         */
        public void setAckPolicy(AckPolicy ackPolicy) {
            this.ackPolicy = ackPolicy;
        }

        /**
         * 分包交出方式，默认 {@link Hj212Split.SplitMode#PASS_THROUGH} 逐包交出；listener 可以为 null
         */
        public void setSplitMode(Hj212Split.SplitMode mode, Hj212Split.GroupListener listener) {
            setSplitMode(mode, listener, 60_000);
        }

        /**
         * @param timeoutMillis 分包超过多久没收齐算超时
         */
        public void setSplitMode(Hj212Split.SplitMode mode, Hj212Split.GroupListener listener, long timeoutMillis) {
            Hj212Split.Assembler a = new Hj212Split.Assembler(timeoutMillis, mode);
            a.setListener(listener);
            this.assembler = a;
        }

        public Hj212Split.Assembler getAssembler() {
            return assembler;
        }

        /**
         * 现场机请求校时（1013）：9013 已经回过了，再用 1012 把平台的时间设置给它。
         * 现场机的时钟会漂，一个月差几分钟很常见；数据时间不准，小时均值、日均值就会算到错误的时段里
         */
        private void onTimeCalibration(Hj212Packet p) {
            if (!autoTimeSync) {
                return;
            }
            String now = commandSender.now().format(SYSTEM_TIME);
            // 1013 带污染物编码表示请求校对应的仪表，1012 要带同一个 PolId 才是设那台仪表的时间（2025 C.5、C.6，2017 C.3、C.4）
            String polId = p.getParam("PolId");
            if (!Hj212Format.isSafeField(polId)) {
                // 现场机发来的 PolId 带着 = 之类的字符，照抄回去就成了畸形报文：不校时
                UNACTIVATED_LOG.warn("校时请求里的 PolId 不合法，不下发 1012", p.getMn(), null);
                return;
            }
            log.info("{} 现场机请求校时{}，下发平台时间 {}", p.getMn(), polId == null ? "" : "（" + polId + "）", now);
            Hj212Request req = Hj212Request.of(p.getMn(), Hj212Commands.SET_TIME).execTimeoutSeconds(10);
            if (polId != null) {
                req.param("PolId", polId);
            }
            req.param("SystemTime", now);
            commandSender.send(req)
                    .whenComplete((r, e) -> log.info("{} 校时结果：{}", p.getMn(), e == null ? r : e.toString()));
        }

        /**
         * 同一条连接上 MN 变了怎么办：true（默认）丢弃新 MN 的数据；false 旧设备下线、按新设备处理
         * （个别数采仪一条连接上报多个监测点、每个监测点一个 MN，才需要关掉）
         */
        public void setLockIdentity(boolean lockIdentity) {
            this.lockIdentity = lockIdentity;
        }

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            sessions.connected(PROTOCOL, ctx.channel());
            ctx.fireChannelActive();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            sessions.disconnected(PROTOCOL, ctx.channel());
            commandSender.removeActivations(ctx.channel());
            ctx.fireChannelInactive();
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
            if (evt instanceof IdleStateEvent) {
                log.info("{} 长时间没有收到数据，判定离线", ctx.channel());
                SessionManager.closeReason(ctx.channel(), "心跳超时");
                ctx.close();
                return;
            }
            ctx.fireUserEventTriggered(evt);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            log.info("{} 连接异常，关闭：{}", ctx.channel(), cause.toString());
            SessionManager.closeReason(ctx.channel(), "连接异常：" + cause.getMessage());
            ctx.close();
        }
    }

    public static class Builder {
        private int port = 7613;

        /**
         * 212 的分钟数据通常 1~10 分钟一条，空闲超时默认 15 分钟
         */
        private int idleSeconds = 900;
        private int workerThreads = 0;
        private SessionManager sessions;
        private BiPredicate<String, String> passwordChecker = (mn, pw) -> true;
        private Listener listener = Listener.NOOP;
        private boolean autoTimeSync = true;
        private Hj212Codecs.KeyLookup keys;
        private boolean lockIdentity = true;
        private Hj212Codecs.OversizePolicy oversize = Hj212Codecs.OversizePolicy.WARN;
        private AckPolicy ackPolicy = AckPolicy.STANDARD;
        private Hj212Split.SplitMode splitMode = Hj212Split.SplitMode.PASS_THROUGH;
        private Hj212Split.GroupListener splitListener;
        private long splitTimeoutMillis = 60_000;
        private long splitSweepMillis = 10_000;

        /**
         * 分包超过多久没收齐算超时（回调 GroupListener.onTimeout），默认 60 秒
         */
        public Builder splitTimeout(long millis) {
            this.splitTimeoutMillis = millis;
            return this;
        }

        /**
         * 定时清理超时分包的间隔，默认 10 秒；0 表示不定时清理，只在下一个分包到达时顺带检查
         */
        public Builder splitSweepInterval(long millis) {
            this.splitSweepMillis = millis;
            return this;
        }
        private Supplier<LocalDateTime> clock;
        private Hj212ActivationHandler activation;
        private UnactivatedPolicy unactivatedPolicy = UnactivatedPolicy.DROP;

        /**
         * 2025 版联网激活（1001 / 1002）的处理器，见 {@link Hj212ActivationHandler}。不配置时 1001 交给 Listener，
         * 业务层可以自己调用 {@link Hj212CommandSender#activate(String, String)}
         */
        public Builder activation(Hj212ActivationHandler handler) {
            this.activation = handler;
            return this;
        }

        /**
         * 没激活的数采仪（MN 为空）发来 1001、心跳以外的报文：DROP（默认）丢弃，DELIVER 交给 Listener
         */
        public Builder unactivatedData(UnactivatedPolicy policy) {
            this.unactivatedPolicy = policy;
            return this;
        }

        /**
         * 分包交出方式：PASS_THROUGH（默认）每包立即交给 Listener；MERGE 收齐再合并成一包交出（0.1 版的做法）
         */
        public Builder splitMode(Hj212Split.SplitMode mode) {
            this.splitMode = mode;
            return this;
        }

        /**
         * 分包收齐、超时缺包时回调，可以拿来补采
         */
        public Builder splitListener(Hj212Split.GroupListener listener) {
            this.splitListener = listener;
            return this;
        }
        private Hj212Codecs.PlaintextPolicy plaintextPolicy = Hj212Codecs.PlaintextPolicy.REJECT;
        private boolean rawRecording;

        /**
         * 原始报文记录（{@link TcpServer#getRawRecorder()}），默认关闭：212 每帧都带明文访问密码，
         * 上层一般有自己的报文监视，没必要在内存里再存一份。排查时要看再打开
         */
        public Builder rawRecording(boolean on) {
            this.rawRecording = on;
            return this;
        }

        /**
         * 登记为必须加密（{@link Hj212Codecs.KeyLookup.Mode#REQUIRED}）的设备发来应加密却是明文的报文：
         * REJECT（默认）丢弃，ACCEPT_WITH_ANOMALY 收下并记异常
         */
        public Builder plaintextPolicy(Hj212Codecs.PlaintextPolicy policy) {
            this.plaintextPolicy = policy;
            return this;
        }

        /**
         * 自动应答规则，默认按标准（{@link Hj212Commands#ackFor(Hj212Packet)}）；{@link AckPolicy#NONE} 全部由业务层自己回
         */
        public Builder ackPolicy(AckPolicy policy) {
            this.ackPolicy = policy;
            return this;
        }

        public Builder port(int port) {
            this.port = port;
            return this;
        }

        public Builder idleSeconds(int idleSeconds) {
            this.idleSeconds = idleSeconds;
            return this;
        }

        public Builder workerThreads(int workerThreads) {
            this.workerThreads = workerThreads;
            return this;
        }

        public Builder sessions(SessionManager sessions) {
            this.sessions = sessions;
            return this;
        }

        /**
         * 校验 MN 和密码，默认全部放行
         */
        public Builder passwordChecker(BiPredicate<String, String> passwordChecker) {
            this.passwordChecker = passwordChecker;
            return this;
        }

        public Builder listener(Listener listener) {
            this.listener = listener;
            return this;
        }

        /**
         * 现场机请求校时（1013）时，自动下发平台时间（1012），默认开启
         */
        public Builder autoTimeSync(boolean on) {
            this.autoTimeSync = on;
            return this;
        }

        /**
         * 平台时钟，校时下发的时间从这里取，默认东八区系统时间
         */
        public Builder clock(Supplier<LocalDateTime> clock) {
            this.clock = clock;
            return this;
        }

        /**
         * 按 MN 查 2025 版的通信密钥（SM4）：解密上行加密报文，下发 1014 时取当前密钥加密。
         * 不设置的话加密报文 CRC 对不上会被丢弃，1014 也发不出去。设备的加密登记见 {@link Hj212Codecs.KeyLookup#mode(String)}
         */
        public Builder keys(Hj212Codecs.KeyLookup keys) {
            this.keys = keys;
            return this;
        }

        /**
         * 一条连接只认第一个 MN（默认开启），见 {@link Handler#setLockIdentity}
         */
        public Builder lockIdentity(boolean on) {
            this.lockIdentity = on;
            return this;
        }

        /**
         * 平台发出的数据段超过标准上限（1024 字节 / CP 950 字节）时：WARN（默认）照发并记日志，REJECT 不发
         */
        public Builder oversizePolicy(Hj212Codecs.OversizePolicy policy) {
            this.oversize = policy;
            return this;
        }

        public Hj212Server build() {
            return new Hj212Server(this);
        }
    }
}
