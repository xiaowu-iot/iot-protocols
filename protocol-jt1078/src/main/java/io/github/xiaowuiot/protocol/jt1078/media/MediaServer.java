package io.github.xiaowuiot.protocol.jt1078.media;

import io.github.xiaowuiot.protocol.codec.proxy.RealAddress;

import io.github.xiaowuiot.protocol.codec.util.NettyFutures;
import io.github.xiaowuiot.protocol.jt1078.FrameAssembler;
import io.github.xiaowuiot.protocol.jt1078.Jt1078Packet;
import io.github.xiaowuiot.protocol.jt1078.Jt1078PacketDecoder;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1078 媒体服务：收终端推的流（TCP），按 HTTP-FLV 分发给浏览器。
 * <pre>
 * 终端 ──TCP 1078 码流──▶ 实时流端口 ─┐                         ┌─▶ 浏览器 GET /live/13800138000_1.flv?token=…
 * 终端 ──TCP 1078 码流──▶ 回放流端口 ─┴─▶ 帧重组 ─▶ FLV ─▶ 流 ─┤
 *                                                           └─▶ 浏览器 GET /live/13800138000_1_pb.flv?token=…
 * </pre>
 * 声音单独一路：GET /live/{流}.audio?token=…（格式见 {@link MediaStream} 的音频说明），页面点了“声音”才拉。
 * <p>
 * 实时和回放分两个端口：同一个通道可能一边看实时、一边看回放，码流里分不出是哪一路。
 * <p>
 * 和 808 信令服务分开：信令只是几条小消息，视频是持续的大流量，两者分开部署、各自扩容。
 */
public class MediaServer {

    private static final Logger log = LoggerFactory.getLogger(MediaServer.class);
    // 流标识允许字母、数字、下划线和连字符（自定义流标识时可能带连字符）
    private static final Pattern PATH = Pattern.compile(".*/live/([0-9A-Za-z_\\-]+)\\.(flv|audio)$");
    private static final Pattern TALK = Pattern.compile(".*/talk/([0-9A-Za-z_\\-]+)$");

    /**
     * 收到的码流归到哪一路流。默认是"手机号去前导 0 + _ + 通道号"，回放再加 "_pb"
     */
    @FunctionalInterface
    public interface StreamKeyFunction {
        String key(Jt1078Packet packet, boolean playback);
    }

    /**
     * 构造时 httpPort 传它表示不起 HTTP 端口。0 仍然表示由系统分配端口，和以前一样
     */
    public static final int NO_HTTP = -1;

    public static final StreamKeyFunction DEFAULT_STREAM_KEY = (p, playback) -> p.streamKey() + (playback ? "_pb" : "");

    private final StreamHub hub;
    private final String bindAddress;
    private final int livePort;
    private final int playbackPort;
    private final int httpPort;
    private final int simLength;
    private final EventLoopGroup boss = new NioEventLoopGroup(1);
    private final EventLoopGroup worker = new NioEventLoopGroup();
    private final AtomicLong packets = new AtomicLong();
    private final AtomicLong bytesOut = new AtomicLong();
    private Channel liveChannel;
    private Channel playbackChannel;
    private Channel httpChannel;
    /** 每路流的终端推流连接：对讲时平台的声音从这条连接发回给终端 */
    private final Map<String, Uplink> uplinks = new ConcurrentHashMap<>();
    private volatile boolean talkHisiHeader = true;
    private volatile StreamKeyFunction streamKeyFunction = DEFAULT_STREAM_KEY;

    private static final class Uplink {
        final Channel channel;
        final String sim;
        final int simLength;
        final int logicalChannel;
        final AtomicInteger seq = new AtomicInteger();

        Uplink(Channel channel, String sim, int simLength, int logicalChannel) {
            this.channel = channel;
            this.sim = sim;
            this.simLength = simLength;
            this.logicalChannel = logicalChannel;
        }
    }

    /**
     * @param httpPort  HTTP-FLV / 对讲端口；{@link #NO_HTTP}（负数）表示不起 HTTP 端口，使用方自己的 Web 服务通过 {@link #hub()} 订阅流
     * @param simLength SIM 卡号字节数：6、10，0 表示自动识别
     */
    public MediaServer(StreamHub hub, String bindAddress, int livePort, int playbackPort, int httpPort, int simLength) {
        this.hub = hub;
        this.bindAddress = bindAddress;
        this.livePort = livePort;
        this.playbackPort = playbackPort;
        this.httpPort = httpPort;
        this.simLength = simLength;
    }

    /**
     * 自定义流标识（比如带上租户、车辆 ID），start 之前设置。HTTP 地址里的流标识只能有字母、数字、下划线和连字符
     */
    public void setStreamKeyFunction(StreamKeyFunction streamKeyFunction) {
        this.streamKeyFunction = streamKeyFunction == null ? DEFAULT_STREAM_KEY : streamKeyFunction;
    }

    public void start() throws InterruptedException {
        liveChannel = ingest(livePort, false);
        if (playbackPort > 0) {
            playbackChannel = ingest(playbackPort, true);
        }
        if (httpPort >= 0) {
            // 不用 bind().sync()：它内部是 Object.wait，在虚拟线程上会钉住载体线程
            httpChannel = bind(new ServerBootstrap().group(boss, worker).channel(NioServerSocketChannel.class)
                    .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK, new WriteBufferWaterMark(256 * 1024, 2 * 1024 * 1024))
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            ch.pipeline().addLast(new HttpServerCodec(), new HttpObjectAggregator(8192), new HttpFlvHandler());
                        }
                    }), httpPort);
        }
        log.info("1078 媒体服务已启动：实时流 {}，回放流 {}，HTTP-FLV {}，监听 {}", livePort, playbackPort,
                httpPort >= 0 ? String.valueOf(httpPort()) : "不启用", bindAddress == null ? "*" : bindAddress);
    }

    private Channel ingest(int port, boolean playback) throws InterruptedException {
        return bind(new ServerBootstrap().group(boss, worker).channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.SO_RCVBUF, 256 * 1024)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(new IdleStateHandler(30, 0, 0, TimeUnit.SECONDS))
                                .addLast(new Jt1078PacketDecoder(simLength))
                                .addLast(new IngestHandler(playback));
                    }
                }), port);
    }

    private Channel bind(ServerBootstrap b, int port) throws InterruptedException {
        ChannelFuture f = b.bind(address(port));
        NettyFutures.sync(f);
        return f.channel();
    }

    /**
     * 实际监听的端口（配置成 0 时由系统分配）。没启动或没启用时返回 -1
     */
    public int livePort() {
        return boundPort(liveChannel);
    }

    public int playbackPort() {
        return boundPort(playbackChannel);
    }

    public int httpPort() {
        return boundPort(httpChannel);
    }

    private static int boundPort(Channel c) {
        return c != null && c.localAddress() instanceof InetSocketAddress ? ((InetSocketAddress) c.localAddress()).getPort() : -1;
    }

    private InetSocketAddress address(int port) {
        return bindAddress == null || bindAddress.isEmpty() ? new InetSocketAddress(port) : new InetSocketAddress(bindAddress, port);
    }

    public void stop() {
        for (Channel c : new Channel[]{liveChannel, playbackChannel, httpChannel}) {
            if (c != null) {
                c.close();
            }
        }
        hub.shutdown();
        worker.shutdownGracefully(0, 2, TimeUnit.SECONDS);
        boss.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }

    public StreamHub hub() {
        return hub;
    }

    public long packets() {
        return packets.get();
    }

    public long bytesOut() {
        return bytesOut.get();
    }

    /**
     * 对讲下行：平台的声音发给终端（G.711A，一帧 40 毫秒）。终端还没连上来时返回 false
     */
    public boolean sendAudio(String key, byte[] g711a) {
        return sendAudio(key, Jt1078Packet.PT_G711A, g711a);
    }

    /**
     * 对讲下行，指定负载类型（比如 {@link Jt1078Packet#PT_G711U}、{@link Jt1078Packet#PT_ADPCMA}），
     * 数据用 {@link AudioCodec#pcmToUlaw} / {@link AudioCodec#pcmToImaAdpcm} 编好。终端还没连上来时返回 false
     */
    public boolean sendAudio(String key, int payloadType, byte[] data) {
        Uplink u = uplinks.get(key);
        if (u == null || !u.channel.isActive() || !u.channel.isWritable()) {
            return false;
        }
        byte[] body = data;
        if (talkHisiHeader) {
            // 海思头：00 01 长度/2 00，多数终端（海思方案）要求带
            body = new byte[4 + data.length];
            body[1] = 1;
            body[2] = (byte) (data.length / 2);
            System.arraycopy(data, 0, body, 4, data.length);
        }
        int seq = u.seq.getAndIncrement() & 0xFFFF;
        Jt1078Packet p = new Jt1078Packet(payloadType, true, seq, u.sim, u.logicalChannel, Jt1078Packet.TYPE_AUDIO,
                Jt1078Packet.ATOMIC, System.currentTimeMillis(), 0, 0, body);
        ByteBuf buf = u.channel.alloc().buffer(30 + body.length);
        p.encode(buf, u.simLength);
        bytesOut.addAndGet(buf.readableBytes());
        u.channel.writeAndFlush(buf, u.channel.voidPromise());
        return true;
    }

    /**
     * 对讲下行的声音带不带海思头（默认带）。终端播放出来是杂音时，试试关掉
     */
    public void setTalkHisiHeader(boolean on) {
        this.talkHisiHeader = on;
    }

    // ==================== 收流 ====================

    /**
     * 一条推流连接。一条连接上可能有多个通道（有的终端一条连接推所有通道），按通道分别重组
     */
    private final class IngestHandler extends SimpleChannelInboundHandler<Jt1078Packet> {
        private final boolean playback;
        private final Map<String, FrameAssembler> assemblers = new HashMap<>();
        private final Map<String, MediaStream> streams = new HashMap<>();
        private final java.util.Set<String> rejected = new java.util.HashSet<>();

        IngestHandler(boolean playback) {
            this.playback = playback;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Jt1078Packet p) {
            packets.incrementAndGet();
            String key = streamKeyFunction.key(p, playback);
            MediaStream s = streams.get(key);
            if (s == null) {
                if (rejected.contains(key)) {
                    return;
                }
                if (!hub.authorizer().allowPublish(key)) {
                    if (streams.isEmpty()) {
                        log.warn("{} 推流 {} 没有经过平台请求，断开", RealAddress.of(ctx.channel()), key);
                        ctx.close();
                    } else {
                        // 同一条连接上别的通道是平台请求过的：只丢这个通道的数据，不影响正在看的通道
                        log.warn("{} 推流 {} 没有经过平台请求，丢弃这个通道的数据", RealAddress.of(ctx.channel()), key);
                        rejected.add(key);
                    }
                    return;
                }
                Channel ch = ctx.channel();
                s = hub.publish(key, ch, ch::close);
                streams.put(key, s);
                uplinks.put(key, new Uplink(ch, p.sim, p.sim.length() / 2, p.channel));
                assemblers.put(key, new FrameAssembler());
                log.info("{} 推流 {}（{}）", RealAddress.of(ctx.channel()), key, Jt1078Packet.payloadName(p.payloadType));
            } else if (s.isClosed()) {
                // 没人看了、平台已经下发 0x9102，终端还在推：断开连接，终端就停了
                log.info("{} 流 {} 已关闭，断开推流连接", RealAddress.of(ctx.channel()), key);
                ctx.close();
                return;
            }
            FrameAssembler.Frame f = assemblers.get(key).add(p);
            if (f != null) {
                s.onFrame(f);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            Channel ch = ctx.channel();
            streams.keySet().forEach(k -> hub.unpublish(k, ch));
            uplinks.values().removeIf(u -> u.channel == ch);
            streams.clear();
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
            if (evt instanceof IdleStateEvent) {
                log.info("{} 推流连接 30 秒没有数据，断开", RealAddress.of(ctx.channel()));
                ctx.close();
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            log.warn("{} 推流连接异常：{}", RealAddress.of(ctx.channel()), cause.toString());
            ctx.close();
        }
    }

    // ==================== HTTP-FLV ====================

    private final class HttpFlvHandler extends SimpleChannelInboundHandler<FullHttpRequest> implements MediaStream.Subscriber {
        private String key;
        private Channel channel;
        private boolean audio;

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest req) {
            channel = ctx.channel();
            QueryStringDecoder qs = new QueryStringDecoder(req.uri());
            Matcher tm = TALK.matcher(qs.path());
            if (tm.matches()) {
                talk(ctx, req, qs, tm.group(1));
                return;
            }
            Matcher m = PATH.matcher(qs.path());
            if (!m.matches()) {
                respond(ctx, HttpResponseStatus.NOT_FOUND, "not found");
                return;
            }
            String k = m.group(1);
            boolean wantAudio = "audio".equals(m.group(2));
            List<String> token = qs.parameters().get("token");
            if (!hub.authorizer().allowPlay(k, token == null || token.isEmpty() ? "" : token.get(0))) {
                respond(ctx, HttpResponseStatus.FORBIDDEN, "forbidden");
                return;
            }
            HttpResponse resp = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
            resp.headers().set(HttpHeaderNames.CONTENT_TYPE, wantAudio ? "application/octet-stream" : "video/x-flv");
            resp.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
            resp.headers().set(HttpHeaderNames.ACCESS_CONTROL_ALLOW_ORIGIN, "*");
            resp.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
            HttpUtil.setTransferEncodingChunked(resp, true);
            ctx.writeAndFlush(resp);
            key = k;
            audio = wantAudio;
            if (wantAudio) {
                hub.subscribeAudio(k, this);
            } else {
                hub.subscribe(k, this);
            }
        }

        /**
         * 对讲：校验令牌后升级成 WebSocket，后面交给 {@link TalkSession}
         */
        private void talk(ChannelHandlerContext ctx, FullHttpRequest req, QueryStringDecoder qs, String k) {
            List<String> token = qs.parameters().get("token");
            if (!hub.authorizer().allowTalk(k, token == null || token.isEmpty() ? "" : token.get(0))) {
                respond(ctx, HttpResponseStatus.FORBIDDEN, "forbidden");
                return;
            }
            String url = "ws://" + req.headers().get(HttpHeaderNames.HOST, "localhost") + req.uri();
            WebSocketServerHandshaker hs = new WebSocketServerHandshakerFactory(url, null, true, 64 * 1024).newHandshaker(req);
            if (hs == null) {
                WebSocketServerHandshakerFactory.sendUnsupportedVersionResponse(ctx.channel());
                return;
            }
            TalkSession session = new TalkSession(k, hub, MediaServer.this);
            ctx.pipeline().replace(this, "talk", session);
            hs.handshake(ctx.channel(), req).addListener(f -> {
                if (f.isSuccess()) {
                    session.start(ctx.channel());
                } else {
                    ctx.close();
                }
            });
        }

        private void respond(ChannelHandlerContext ctx, HttpResponseStatus status, String text) {
            DefaultFullHttpResponse r = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status,
                    ctx.alloc().buffer().writeBytes(text.getBytes(StandardCharsets.UTF_8)));
            r.headers().set(HttpHeaderNames.CONTENT_LENGTH, r.content().readableBytes());
            r.headers().set(HttpHeaderNames.ACCESS_CONTROL_ALLOW_ORIGIN, "*");
            ctx.writeAndFlush(r).addListener(ChannelFutureListener.CLOSE);
        }

        @Override
        public boolean write(ByteBuf data) {
            Channel c = channel;
            if (c == null || !c.isActive()) {
                data.release();
                return false;
            }
            if (!c.isWritable()) {
                // 写缓冲超过高水位：这个观看者网络跟不上，丢掉这一帧，等下一个关键帧
                data.release();
                return false;
            }
            bytesOut.addAndGet(data.readableBytes());
            c.writeAndFlush(new DefaultHttpContent(data), c.voidPromise());
            return true;
        }

        @Override
        public void close() {
            Channel c = channel;
            if (c != null) {
                c.close();
            }
        }

        @Override
        public String id() {
            return String.valueOf(channel == null ? "?" : RealAddress.of(channel));
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (key != null && audio) {
                hub.unsubscribeAudio(key, this);
            } else if (key != null) {
                hub.unsubscribe(key, this);
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }
    }
}
