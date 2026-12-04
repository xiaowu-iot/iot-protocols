package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.server.TcpServer;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;

/**
 * 主动安全附件服务器。终端收到 0x9208 后连到这里上传报警附件，传完就断开。
 * <pre>
 * AttachmentServer s = new AttachmentServer(7612, (info, file, data) -> 保存文件);
 * s.start();
 * </pre>
 * 和 808 接入服务分开部署、分开端口：附件是大流量（一次报警几 MB 视频），不能和定位、心跳挤在同一条连接上。
 * 这条连接上没有注册鉴权，终端直接发 0x1210，靠报警编号对应到平台下发过的指令。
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
        this.server = new TcpServer("主动安全附件服务", PROTOCOL, port, 60, 0,
                pipeline -> {
                    pipeline.addLast("attachmentSplitter", new AttachmentFrameSplitter(maxChunkLength));
                    Jt808Codecs.addTo(pipeline);
                    pipeline.addLast("attachmentHandler", new AttachmentServerHandler(listener, maxFileSize, inFlight, Math.max(maxFileSize * 4, 256L * 1024 * 1024)));
                },
                () -> {
                });
    }

    public void start() throws InterruptedException {
        server.start();
    }

    public void stop() {
        server.stop();
    }

    public int getPort() {
        return server.getPort();
    }

    public TcpServer getTcpServer() {
        return server;
    }
}
