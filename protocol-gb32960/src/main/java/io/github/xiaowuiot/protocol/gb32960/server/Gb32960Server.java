package io.github.xiaowuiot.protocol.gb32960.server;

import io.github.xiaowuiot.protocol.codec.server.TcpServer;
import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.github.xiaowuiot.protocol.gb32960.GbFrameDecoder;
import io.github.xiaowuiot.protocol.gb32960.GbFrameEncoder;
import io.github.xiaowuiot.protocol.gb32960.Hj1239;
import io.github.xiaowuiot.protocol.gb32960.Hj1322;
import io.netty.channel.ChannelPipeline;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/**
 * GB/T 32960 / HJ 1239 / HJ 1322 接入服务，用法和 808 的 Jt808Server 一样：
 * <pre>
 * Gb32960Server server = Gb32960Server.builder().port(32960).listener((session, frame) -&gt; ...).build();
 * Gb32960Server hj = Gb32960Server.builder().dialect(Gb32960Server.Dialect.HJ1239).port(1239).listener(...).build();
 * Gb32960Server mach = Gb32960Server.builder().dialect(Gb32960Server.Dialect.HJ1322).port(1322).listener(...).build();
 * </pre>
 * 流水线：读空闲检测 → "##" + 长度切包、BCC 校验 → 业务处理。登入（0x01）建会话，会话按 VIN（HJ 1322 是 MEIN）区分；
 * GB/T 32960：登入、登出、心跳、校时在监听器处理成功后回应答（校时带平台当前北京时间），实时、补发信息不应答。
 * HJ 1239 / HJ 1322 用 GB 17691 帧头，没有应答标志：只有校时回平台当前时间，其他命令不应答，登出在监听器处理成功后结束会话。
 * 下发命令用 {@code session.write(new GbFrame(...))}，流水线上有 {@link GbFrameEncoder}。
 */
public class Gb32960Server {

    /**
     * 三个标准切包方式相同，帧头排布和命令字不同
     */
    public enum Dialect {
        GB32960("gb32960", "GB/T 32960 接入服务", GbFrame.Header.GB32960, Gb32960.LOGIN, Gb32960.LOGOUT, Gb32960.HEARTBEAT,
                Gb32960.TIME_SYNC, 180),
        /** HJ 1239 重型车：GB 17691 帧头（没有应答标志），没有单独的心跳命令。拆除报警、激活信息不用先登入 */
        HJ1239("hj1239", "HJ 1239 接入服务", GbFrame.Header.GB17691, Hj1239.LOGIN, Hj1239.LOGOUT, -1, Hj1239.TIME_SYNC, 180,
                Hj1239.REMOVAL_ALARM, Hj1239.ACTIVATION),
        /**
         * HJ 1322 非道路移动机械：GB 17691 帧头（没有应答标志），会话按机械环保代码 MEIN 区分。
         * 原文要求至少每 10 分钟传一次，读空闲默认 900 秒。拆除报警、激活信息不用先登入
         */
        HJ1322("hj1322", "HJ 1322 接入服务", GbFrame.Header.GB17691, Hj1322.LOGIN, Hj1322.LOGOUT, -1, Hj1322.TIME_SYNC, 900,
                Hj1322.REMOVAL_ALARM, Hj1322.ACTIVATION);

        final String protocol;
        final String serverName;
        final GbFrame.Header header;
        final int login;
        final int logout;
        final int heartbeat;
        final int timeSync;
        final int defaultIdleSeconds;
        /** 没登入也处理的命令（交给监听器时会话为 null） */
        final int[] withoutLogin;

        Dialect(String protocol, String serverName, GbFrame.Header header, int login, int logout, int heartbeat, int timeSync,
                int defaultIdleSeconds, int... withoutLogin) {
            this.protocol = protocol;
            this.serverName = serverName;
            this.header = header;
            this.login = login;
            this.logout = logout;
            this.heartbeat = heartbeat;
            this.timeSync = timeSync;
            this.defaultIdleSeconds = defaultIdleSeconds;
            this.withoutLogin = withoutLogin;
        }

        /** 读空闲超时默认值（秒）：GB/T 32960、HJ 1239 180 秒，HJ 1322 900 秒 */
        public int defaultIdleSeconds() {
            return defaultIdleSeconds;
        }

        /** 没登入也处理的命令：HJ 1239 / HJ 1322 的拆除报警、激活信息（终端可能在登入前或没登入时发） */
        public boolean allowedWithoutLogin(int command) {
            for (int c : withoutLogin) {
                if (c == command) {
                    return true;
                }
            }
            return false;
        }

        /** 会话里的协议名 */
        public String protocol() {
            return protocol;
        }

        /** 帧头排布 */
        public GbFrame.Header header() {
            return header;
        }

        /** 帧头有没有应答标志（GB/T 32960 有；GB 17691 没有，平台只回校时） */
        public boolean hasResponseFlag() {
            return header == GbFrame.Header.GB32960;
        }
    }

    private static final GbFrameEncoder ENCODER = new GbFrameEncoder();

    private final Dialect dialect;
    private final SessionManager sessions;
    private final TcpServer server;

    private Gb32960Server(Builder b) {
        this.dialect = b.dialect;
        this.sessions = b.sessions != null ? b.sessions : new SessionManager();
        BiPredicate<String, GbFrame> filter = b.loginFilter;
        if (filter == null) {
            org.slf4j.LoggerFactory.getLogger(Gb32960Server.class).warn("{} 没有配置登入校验（loginFilter），任何 VIN 都能接入，只能用于调试和测试",
                    dialect.serverName);
            filter = (vin, frame) -> true;
        }
        Gb32960ServerHandler handler = new Gb32960ServerHandler(dialect, sessions,
                b.listener != null ? b.listener : Gb32960Listener.NOOP, filter, b.requireLogin, b.clock);
        Consumer<ChannelPipeline> customizer = b.pipelineCustomizer;
        int idleSeconds = b.idleSeconds > 0 ? b.idleSeconds : dialect.defaultIdleSeconds;
        int maxDataLength = b.maxDataLength;
        this.server = new TcpServer(dialect.serverName, dialect.protocol, b.port, idleSeconds, b.workerThreads,
                pipeline -> {
                    pipeline.addLast("gbFrameDecoder", new GbFrameDecoder(dialect.header, maxDataLength))
                            .addLast("gbFrameEncoder", ENCODER)
                            .addLast("handler", handler);
                    if (customizer != null) {
                        customizer.accept(pipeline);
                    }
                },
                () -> sessions.closeAll(dialect.protocol));
        this.server.setBindAddress(b.bindAddress);
        this.server.setConnectionLimits(b.maxConnections, b.maxConnectionsPerIp);
        this.server.setRawRecording(b.rawRecording);
    }

    public static Builder builder() {
        return new Builder();
    }

    public void start() throws InterruptedException {
        server.start();
    }

    public void stop() {
        server.stop();
    }

    /**
     * 启动后返回实际监听的端口（配置成 0 时由系统分配）
     */
    public int getPort() {
        return server.getPort();
    }

    public Dialect getDialect() {
        return dialect;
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

    public static class Builder {
        private Dialect dialect = Dialect.GB32960;
        private int port = 32960;
        private String bindAddress;
        private int idleSeconds;
        private int maxDataLength = GbFrameDecoder.MAX_DATA_LENGTH;
        private int workerThreads;
        private SessionManager sessions;
        private Gb32960Listener listener;
        private BiPredicate<String, GbFrame> loginFilter;
        private boolean requireLogin = true;
        private int maxConnections;
        private int maxConnectionsPerIp;
        private boolean rawRecording = true;
        private Clock clock = Clock.system(ZoneOffset.ofHours(8));
        private Consumer<ChannelPipeline> pipelineCustomizer;

        /**
         * GB/T 32960（默认）、HJ 1239 或 HJ 1322
         */
        public Builder dialect(Dialect dialect) {
            this.dialect = dialect;
            return this;
        }

        public Builder port(int port) {
            this.port = port;
            return this;
        }

        /**
         * 只监听某个地址，不设置时监听所有网卡
         */
        public Builder bindAddress(String bindAddress) {
            this.bindAddress = bindAddress;
            return this;
        }

        /**
         * 读空闲超时，不设置（0）时按标准：GB/T 32960、HJ 1239 180 秒，HJ 1322 900 秒（原文要求至少每 10 分钟传一次）
         */
        public Builder idleSeconds(int idleSeconds) {
            this.idleSeconds = idleSeconds;
            return this;
        }

        /**
         * 数据单元长度上限，默认 65531（标准规定的最大值）。超过的当假包头跳过
         */
        public Builder maxDataLength(int maxDataLength) {
            this.maxDataLength = maxDataLength;
            return this;
        }

        /**
         * IO 线程数，0 表示 Netty 默认值（CPU 核数 × 2）
         */
        public Builder workerThreads(int workerThreads) {
            this.workerThreads = workerThreads;
            return this;
        }

        /**
         * 多个协议共用一个会话管理器时传进来，否则各自新建
         */
        public Builder sessions(SessionManager sessions) {
            this.sessions = sessions;
            return this;
        }

        public Builder listener(Gb32960Listener listener) {
            this.listener = listener;
            return this;
        }

        /**
         * 登入校验（VIN、登入数据单元），返回 false 回"错误"应答、不建会话。不设置时任何 VIN 都放行，只适合调试
         */
        public Builder loginFilter(BiPredicate<String, GbFrame> loginFilter) {
            this.loginFilter = loginFilter;
            return this;
        }

        /**
         * 没登入的连接发来的数据是否拒绝，默认 true。HJ 1239 / HJ 1322 的拆除报警、激活信息不受这个限制，
         * 没登入时也交给监听器（会话为 null，识别码是终端自报的，没经过登入校验）
         */
        public Builder requireLogin(boolean requireLogin) {
            this.requireLogin = requireLogin;
            return this;
        }

        /**
         * 连接数上限，0 表示不限
         */
        public Builder connectionLimits(int maxConnections, int maxPerIp) {
            this.maxConnections = maxConnections;
            this.maxConnectionsPerIp = maxPerIp;
            return this;
        }

        /**
         * 内置的原始报文记录，默认打开
         */
        public Builder rawRecording(boolean rawRecording) {
            this.rawRecording = rawRecording;
            return this;
        }

        /**
         * 校时应答用的时钟，默认北京时间（标准规定用北京时间）
         */
        public Builder clock(Clock clock) {
            this.clock = clock;
            return this;
        }

        /**
         * 流水线装配好之后再调用，用来插入自己的 Handler。已有的名字：
         * limiter（配了连接上限才有）| idle | ioStats | rawRecorder（没关才有）| gbFrameDecoder | gbFrameEncoder | handler
         */
        public Builder pipelineCustomizer(Consumer<ChannelPipeline> pipelineCustomizer) {
            this.pipelineCustomizer = pipelineCustomizer;
            return this;
        }

        public Gb32960Server build() {
            return new Gb32960Server(this);
        }
    }
}
