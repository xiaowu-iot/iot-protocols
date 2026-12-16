package io.github.xiaowuiot.protocol.codec.server;

import io.github.xiaowuiot.protocol.codec.proxy.ProxyProtocol;
import io.github.xiaowuiot.protocol.codec.stats.IoStats;
import io.github.xiaowuiot.protocol.codec.stats.RawMessageRecorder;
import io.github.xiaowuiot.protocol.codec.util.NettyFutures;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.epoll.EpollServerSocketChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.timeout.IdleStateHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * 所有 TCP 接入服务共用的部分：线程模型、TCP 参数、空闲检测、启停顺序。
 * <p>
 * 每个协议只需要提供"往流水线上加哪些 Handler"，其他的都一样。接第二个协议时，你会发现真正和协议相关的代码，
 * 只有编解码器和业务 Handler 两块。
 */
public class TcpServer {

    private static final Logger log = LoggerFactory.getLogger(TcpServer.class);

    private final String name;
    private final String protocol;
    private final int port;
    private volatile String bindAddress;
    private final int idleSeconds;
    private final int workerThreads;
    private final Consumer<ChannelPipeline> pipelineConfigurer;
    private final Runnable beforeStop;
    private final IoStats ioStats = new IoStats();
    private final RawMessageRecorder rawRecorder;
    private volatile ConnectionLimiter limiter;
    private volatile boolean rawRecording = true;
    private volatile ProxyProtocol proxyProtocol;

    /**
     * 启停用锁而不是 synchronized：启停时要等端口绑定、线程池关闭，在虚拟线程上调用时 synchronized 会钉住载体线程
     */
    private final ReentrantLock lifecycle = new ReentrantLock();
    private EventLoopGroup boss;
    private EventLoopGroup worker;
    private volatile Channel serverChannel;

    /**
     * @param name               日志里显示的名字，比如"808 接入服务"
     * @param protocol           协议名，和会话里的协议名一致，比如 jt808
     * @param idleSeconds        读空闲超时，建议设为心跳间隔的 3 倍
     * @param workerThreads      IO 线程数，0 表示 Netty 默认值（CPU 核数 × 2）
     * @param pipelineConfigurer 往流水线上加协议相关的 Handler，空闲检测已经加好了
     * @param beforeStop         停止接收新连接之后、关闭线程池之前执行，一般用来关闭已有连接
     */
    public TcpServer(String name, String protocol, int port, int idleSeconds, int workerThreads,
                     Consumer<ChannelPipeline> pipelineConfigurer, Runnable beforeStop) {
        this.name = name;
        this.protocol = protocol;
        this.rawRecorder = new RawMessageRecorder(protocol, 20, 20000);
        this.port = port;
        this.idleSeconds = idleSeconds;
        this.workerThreads = workerThreads;
        this.pipelineConfigurer = pipelineConfigurer;
        this.beforeStop = beforeStop;
    }

    /**
     * 给一条连接装配流水线。单元测试里用它装到 EmbeddedChannel 上，不需要真的监听端口
     */
    public void initPipeline(ChannelPipeline pipeline) {
        ConnectionLimiter l = limiter;
        if (l != null) {
            pipeline.addLast("limiter", l);
        }
        pipeline.addLast("idle", new IdleStateHandler(idleSeconds, 0, 0, TimeUnit.SECONDS))
                // 统计和原始报文记录放在最前面，看到的是未经任何处理的字节
                .addLast("ioStats", ioStats);
        if (rawRecording) {
            pipeline.addLast("rawRecorder", rawRecorder);
        }
        pipelineConfigurer.accept(pipeline);
        ProxyProtocol proxy = proxyProtocol;
        if (proxy != null) {
            // 放在最前面：PROXY 头解析完才放行 channelActive，连接数限制、统计、会话看到的都是设备真实地址
            proxy.install(pipeline);
        }
    }

    public void start() throws InterruptedException {
        lifecycle.lock();
        try {
            doStart();
        } finally {
            lifecycle.unlock();
        }
    }

    private void doStart() throws InterruptedException {
        // Linux 上用 epoll 原生传输：比 JDK 的 NIO 少一层封装，大量连接时 CPU 和 GC 压力都更小
        boolean epoll = Epoll.isAvailable();
        boss = epoll ? new EpollEventLoopGroup(1) : new NioEventLoopGroup(1);
        worker = epoll ? new EpollEventLoopGroup(workerThreads) : new NioEventLoopGroup(workerThreads);
        ServerBootstrap bootstrap = new ServerBootstrap()
                .group(boss, worker)
                .channel(epoll ? EpollServerSocketChannel.class : NioServerSocketChannel.class)
                .option(ChannelOption.SO_BACKLOG, 1024)
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childOption(ChannelOption.SO_KEEPALIVE, true)
                // 发送缓冲区堆积超过 64 KB 时 isWritable() 变成 false，下发大量数据（比如升级包）时要检查它
                .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK, new WriteBufferWaterMark(32 * 1024, 64 * 1024))
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        initPipeline(ch.pipeline());
                    }
                });
        try {
            ChannelFuture bind = bindAddress == null || bindAddress.isEmpty() ? bootstrap.bind(port)
                    : bootstrap.bind(bindAddress, port);
            // 不用 bind().sync()：它内部是 Object.wait，在虚拟线程上会钉住载体线程
            NettyFutures.sync(bind);
            serverChannel = bind.channel();
        } catch (Throwable e) {
            // 端口被占用的 BindException 是受检异常，和 Netty 的 sync() 一样原样抛出
            worker.shutdownGracefully();
            boss.shutdownGracefully();
            throw e;
        }
        ProxyProtocol proxy = proxyProtocol;
        log.info("{}已启动，{}:{}，空闲超时 {} 秒，{}{}", name, bindAddress == null ? "*" : bindAddress, getPort(), idleSeconds,
                epoll ? "epoll" : "nio", proxy == null ? "" : "，" + proxy.describe());
    }

    public void stop() {
        lifecycle.lock();
        try {
            Channel ch = serverChannel;
            if (ch == null) {
                return;
            }
            // 先停止接收新连接，再关闭已有连接，最后关闭线程池
            NettyFutures.awaitUninterruptibly(ch.close());
            if (beforeStop != null) {
                beforeStop.run();
            }
            NettyFutures.awaitUninterruptibly(worker.shutdownGracefully(0, 5, TimeUnit.SECONDS));
            NettyFutures.awaitUninterruptibly(boss.shutdownGracefully(0, 5, TimeUnit.SECONDS));
            serverChannel = null;
            log.info("{}已停止", name);
        } finally {
            lifecycle.unlock();
        }
    }

    /**
     * 连接数上限，要在 {@link #start()} 之前设置。0 表示不限
     *
     * @param maxConnections 总连接数
     * @param maxPerIp       单个 IP 的连接数（终端走运营商专网时很多车共用出口 IP，谨慎设置）
     */
    public void setConnectionLimits(int maxConnections, int maxPerIp) {
        this.limiter = maxConnections > 0 || maxPerIp > 0 ? new ConnectionLimiter(name, maxConnections, maxPerIp) : null;
    }

    public ConnectionLimiter getLimiter() {
        return limiter;
    }

    /**
     * 前面有 HAProxy / 云负载均衡时打开 PROXY 协议，拿设备真实地址（见 {@link ProxyProtocol}）。
     * 要在 {@link #start()} 之前设置；null 表示关闭（默认），行为和以前完全一样
     */
    public void setProxyProtocol(ProxyProtocol proxyProtocol) {
        this.proxyProtocol = proxyProtocol;
    }

    public ProxyProtocol getProxyProtocol() {
        return proxyProtocol;
    }

    /**
     * 只监听某个地址，比如 127.0.0.1。要在 {@link #start()} 之前设置，不设置时监听所有网卡
     */
    public void setBindAddress(String bindAddress) {
        this.bindAddress = bindAddress;
    }

    /**
     * 原始报文记录开关，默认打开。上层自己记录原始报文时关掉，避免同一份数据在内存里存两遍。
     * 要在 {@link #start()} 之前设置（只影响之后建立的连接）；关掉后 {@link #getRawRecorder()} 仍可调用，只是查不到数据
     */
    public void setRawRecording(boolean rawRecording) {
        this.rawRecording = rawRecording;
    }

    public boolean isRawRecording() {
        return rawRecording;
    }

    /**
     * 监听端口。启动后返回实际绑定的端口（配置成 0 时由系统分配），没启动时返回配置值
     */
    public int getPort() {
        Channel ch = serverChannel;
        if (ch != null) {
            SocketAddress a = ch.localAddress();
            if (a instanceof InetSocketAddress) {
                return ((InetSocketAddress) a).getPort();
            }
        }
        return port;
    }

    /**
     * 配置的端口（可能是 0）
     */
    public int getConfiguredPort() {
        return port;
    }

    public String getProtocol() {
        return protocol;
    }

    public IoStats getIoStats() {
        return ioStats;
    }

    public RawMessageRecorder getRawRecorder() {
        return rawRecorder;
    }
}
