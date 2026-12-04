package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.server.TcpServer;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;

/**
 * 主动安全附件服务器。终端收到 0x9208 后连到这里上传报警附件，传完就断开。
 * <pre>
 * AttachmentServer s = new AttachmentServer(7612, (info, file, data) -> 保存文件);
 * s.start();
 *
 * // 先存储、后回「完成」，空闲超时、线程数可配
 * AttachmentServer s = AttachmentServer.builder().port(7612).idleSeconds(120).workerThreads(4)
 *         .asyncListener((info, file, data) -> storage.saveAsync(...)).build();
 * </pre>
 * 和 808 接入服务分开部署、分开端口：附件是大流量（一次报警几 MB 视频），不能和定位、心跳挤在同一条连接上。
 * 这条连接上没有注册鉴权，终端直接发 0x1210，靠报警编号对应到平台下发过的指令。
 * <p>
 * 创建时自动调用 {@link ActiveSafetyExtension#register()}：附件端口上的 0x1210 / 0x1211 / 0x1212 不登记就解不出来，
 * 服务根本没法工作，没有"不登记"的使用场景。808 接入服务上的 0x64~0x67 报警附加信息则仍然要显式登记，
 * 因为登记会改变 0x0200 附加信息的解析结果（从原始字节变成报警对象），由使用方决定。
 */
public class AttachmentServer {

    public static final String PROTOCOL = "jt808-attachment";

    private final TcpServer server;
    /** 所有连接正在拼装的文件一共占多少字节：附件端口不鉴权，必须有总量上限 */
    private final java.util.concurrent.atomic.AtomicLong inFlight = new java.util.concurrent.atomic.AtomicLong();

    public AttachmentServer(int port, AttachmentListener listener) {
        this(port, listener, 64 * 1024 * 1024, 1024 * 1024);
    }

    /**
     * @param maxFileSize    单个附件最大字节数，文件在内存里拼装，超过的拒绝
     * @param maxChunkLength 一个数据帧最多带多少字节
     */
    public AttachmentServer(int port, AttachmentListener listener, long maxFileSize, int maxChunkLength) {
        this(builder().port(port).listener(listener).maxFileSize(maxFileSize).maxChunkLength(maxChunkLength));
    }

    private AttachmentServer(Builder b) {
        ActiveSafetyExtension.register();
        long maxFileSize = b.maxFileSize;
        int maxChunkLength = b.maxChunkLength;
        long maxInFlight = b.maxInFlightBytes > 0 ? b.maxInFlightBytes : Math.max(maxFileSize * 4, 256L * 1024 * 1024);
        AttachmentListener listener = b.listener;
        AsyncAttachmentListener asyncListener = b.asyncListener;
        this.server = new TcpServer("主动安全附件服务", PROTOCOL, b.port, b.idleSeconds, b.workerThreads,
                pipeline -> {
                    pipeline.addLast("attachmentSplitter", new AttachmentFrameSplitter(maxChunkLength));
                    Jt808Codecs.addTo(pipeline);
                    pipeline.addLast("attachmentHandler", new AttachmentServerHandler(listener, asyncListener,
                            maxFileSize, inFlight, maxInFlight));
                },
                () -> {
                });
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

    public TcpServer getTcpServer() {
        return server;
    }

    /**
     * 所有连接正在拼装（或等待存储）的文件一共占多少字节
     */
    public long inFlightBytes() {
        return inFlight.get();
    }

    public static class Builder {
        private int port = 7612;
        private String bindAddress;
        private int idleSeconds = 60;
        private int workerThreads;
        private long maxFileSize = 64 * 1024 * 1024;
        private int maxChunkLength = 1024 * 1024;
        private long maxInFlightBytes;
        private int maxConnections;
        private int maxConnectionsPerIp;
        private boolean rawRecording = true;
        private AttachmentListener listener;
        private AsyncAttachmentListener asyncListener;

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
         * 读空闲超时，默认 60 秒。终端网络差、大文件传得慢时调大
         */
        public Builder idleSeconds(int idleSeconds) {
            this.idleSeconds = idleSeconds;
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
         * 单个附件最大字节数，默认 64MB。文件在内存里拼装，超过的拒绝
         */
        public Builder maxFileSize(long maxFileSize) {
            this.maxFileSize = maxFileSize;
            return this;
        }

        /**
         * 一个数据帧最多带多少字节，默认 1MB
         */
        public Builder maxChunkLength(int maxChunkLength) {
            this.maxChunkLength = maxChunkLength;
            return this;
        }

        /**
         * 所有连接正在拼装的文件加起来最多占多少字节，默认 max(单文件上限 × 4, 256MB)
         */
        public Builder maxInFlightBytes(long maxInFlightBytes) {
            this.maxInFlightBytes = maxInFlightBytes;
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
         * 同步回调：先回终端「完成」再回调。和 {@link #asyncListener} 二选一
         */
        public Builder listener(AttachmentListener listener) {
            this.listener = listener;
            this.asyncListener = null;
            return this;
        }

        /**
         * 异步回调：存储成功后才回终端「完成」，失败让终端重传。和 {@link #listener} 二选一
         */
        public Builder asyncListener(AsyncAttachmentListener asyncListener) {
            this.asyncListener = asyncListener;
            this.listener = null;
            return this;
        }

        public AttachmentServer build() {
            return new AttachmentServer(this);
        }
    }
}
