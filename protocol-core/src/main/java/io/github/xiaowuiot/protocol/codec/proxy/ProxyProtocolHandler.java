package io.github.xiaowuiot.protocol.codec.proxy;

import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.haproxy.HAProxyCommand;
import io.netty.handler.codec.haproxy.HAProxyMessage;
import io.netty.handler.codec.haproxy.HAProxyProxiedProtocol;
import io.netty.util.NetUtil;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.TimeUnit;

/**
 * 跟在 {@code HAProxyMessageDecoder} 后面：决定这条连接要不要 PROXY 头，拿到后记下真实地址，再把 channelActive 放给后面。
 * 每条连接一个实例。规则见 {@link ProxyProtocol}。
 */
final class ProxyProtocolHandler extends ChannelInboundHandlerAdapter {

    private static final Logger log = LoggerFactory.getLogger(ProxyProtocolHandler.class);
    private static final RateLimitedLog REJECT_LOG = new RateLimitedLog(log, 5000);

    private final ProxyProtocol config;
    /** 在等 PROXY 头，channelActive 还没往后传 */
    private boolean waiting;
    private ScheduledFuture<?> timeout;

    ProxyProtocolHandler(ProxyProtocol config) {
        this.config = config;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        SocketAddress peer = ctx.channel().remoteAddress();
        InetAddress ip = peer instanceof InetSocketAddress ? ((InetSocketAddress) peer).getAddress() : null;
        if (ip != null && config.trusts(ip)) {
            waiting = true;
            timeout = ctx.executor().schedule(() -> {
                if (waiting) {
                    REJECT_LOG.warn("负载均衡的连接没有按时发 PROXY 头，断开", peer, null);
                    waiting = false;
                    ctx.close();
                }
            }, config.headerTimeoutMillis(), TimeUnit.MILLISECONDS);
            return;
        }
        if (config.allowDirect()) {
            // 直连：不解析 PROXY 头，就算发了也当普通数据，交给协议解码器当垃圾丢掉
            ctx.pipeline().remove(ProxyProtocol.SNIFF);
            ctx.pipeline().remove(ProxyProtocol.DECODER);
            ctx.pipeline().remove(this);
            ctx.fireChannelActive();
            return;
        }
        REJECT_LOG.warn("不是可信的负载均衡地址，拒绝直连", peer, null);
        ctx.close();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof HAProxyMessage)) {
            if (waiting) {
                // PROXY 头还没解析完不该有别的数据，丢掉
                ReferenceCountUtil.release(msg);
                return;
            }
            ctx.fireChannelRead(msg);
            return;
        }
        HAProxyMessage m = (HAProxyMessage) msg;
        try {
            onHeader(ctx, m);
        } finally {
            m.release();
        }
    }

    private void onHeader(ChannelHandlerContext ctx, HAProxyMessage m) {
        if (!waiting) {
            return;
        }
        waiting = false;
        cancelTimeout();
        if (m.command() == HAProxyCommand.LOCAL) {
            // 负载均衡自己的健康检查，不是设备
            log.debug("{} PROXY LOCAL（健康检查），关闭", ctx.channel().remoteAddress());
            ctx.close();
            return;
        }
        InetSocketAddress source = source(m);
        if (source != null) {
            ctx.channel().attr(RealAddress.KEY).set(source);
        } else {
            log.debug("{} PROXY 头没有源地址（{}），按负载均衡地址处理", ctx.channel().remoteAddress(), m.proxiedProtocol());
        }
        ctx.pipeline().remove(this);
        ctx.fireChannelActive();
    }

    /** TCP4 / TCP6 的源地址，其他（UNKNOWN、UDP、UNIX）返回 null。只接受数字地址，不做域名解析 */
    private static InetSocketAddress source(HAProxyMessage m) {
        HAProxyProxiedProtocol p = m.proxiedProtocol();
        if ((p != HAProxyProxiedProtocol.TCP4 && p != HAProxyProxiedProtocol.TCP6) || m.sourceAddress() == null) {
            return null;
        }
        byte[] raw = NetUtil.createByteArrayFromIpAddressString(m.sourceAddress());
        if (raw == null) {
            return null;
        }
        try {
            return new InetSocketAddress(InetAddress.getByAddress(raw), m.sourcePort());
        } catch (java.net.UnknownHostException e) {
            return null;
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (waiting) {
            // 负载均衡发来的不是 PROXY 头（没开 PROXY 协议，或者版本不对）
            REJECT_LOG.warn("PROXY 头解析失败，断开", ctx.channel().remoteAddress() + "：" + cause.getMessage(), null);
            waiting = false;
            cancelTimeout();
            ctx.close();
            return;
        }
        ctx.fireExceptionCaught(cause);
    }

    /**
     * 能收到说明 channelActive 还没往后传过（传过之后这个 Handler 就从流水线上移走了）：在等 PROXY 头或被拒绝的连接。
     * 断开也不往后传，后面的统计、连接数、会话不会看到这条连接
     */
    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        cancelTimeout();
        waiting = false;
    }

    private void cancelTimeout() {
        if (timeout != null) {
            timeout.cancel(false);
            timeout = null;
        }
    }

    /**
     * 看第一个字节：PROXY 头只能以「P」（v1）或 0x0D（v2 签名）开头。不是的话（负载均衡没开 PROXY 协议，直接转来了设备数据）
     * 马上断开，不用等解码器凑够字节或超时。看完就从流水线上移走
     */
    static final class FirstByte extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof io.netty.buffer.ByteBuf) {
                io.netty.buffer.ByteBuf b = (io.netty.buffer.ByteBuf) msg;
                if (!b.isReadable()) {
                    ctx.fireChannelRead(msg);
                    return;
                }
                byte first = b.getByte(b.readerIndex());
                if (first != 'P' && first != 0x0D) {
                    REJECT_LOG.warn("负载均衡转来的数据不是 PROXY 头（负载均衡没开 PROXY 协议？），断开",
                            ctx.channel().remoteAddress(), null);
                    ReferenceCountUtil.release(msg);
                    ctx.close();
                    return;
                }
            }
            ctx.pipeline().remove(this);
            ctx.fireChannelRead(msg);
        }
    }
}
