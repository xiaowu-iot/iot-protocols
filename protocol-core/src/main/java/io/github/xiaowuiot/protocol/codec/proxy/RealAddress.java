package io.github.xiaowuiot.protocol.codec.proxy;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * 连接对端的真实地址。前面有负载均衡并开了 PROXY 协议时，{@link Channel#remoteAddress()} 是负载均衡的地址，
 * 设备的真实地址在 PROXY 头里，解析后记在连接属性上；没开时就是 {@link Channel#remoteAddress()}。
 * <p>
 * 日志、会话、连接数限制、IP 白名单、归属地这些要用设备地址的地方都用 {@link #of(Channel)}。
 */
public final class RealAddress {

    /** PROXY 头里的源地址 */
    public static final AttributeKey<InetSocketAddress> KEY = AttributeKey.valueOf("iot.proxy.source");

    private RealAddress() {
    }

    public static SocketAddress of(Channel channel) {
        if (channel == null) {
            return null;
        }
        InetSocketAddress real = channel.attr(KEY).get();
        return real != null ? real : channel.remoteAddress();
    }

    /** 连接是不是经过负载均衡转进来的（解析到了 PROXY 头里的源地址） */
    public static boolean proxied(Channel channel) {
        return channel != null && channel.attr(KEY).get() != null;
    }

    /** IP 部分（没有端口），拿不到时返回地址的字符串形式 */
    public static String ip(Channel channel) {
        SocketAddress a = of(channel);
        if (a instanceof InetSocketAddress) {
            InetSocketAddress i = (InetSocketAddress) a;
            return i.getAddress() != null ? i.getAddress().getHostAddress() : i.getHostString();
        }
        return String.valueOf(a);
    }
}
