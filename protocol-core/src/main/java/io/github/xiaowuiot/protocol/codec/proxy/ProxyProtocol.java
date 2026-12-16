package io.github.xiaowuiot.protocol.codec.proxy;

import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.haproxy.HAProxyMessageDecoder;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * PROXY 协议（HAProxy 定义的 v1 文本、v2 二进制）。设备走 TLS 时一般在 HAProxy / 云负载均衡上卸载 TLS，
 * 再把明文转给平台，这时平台看到的对端是负载均衡；负载均衡在每条连接最前面加一个 PROXY 头，带上设备的真实地址。
 * <p>
 * 规则：
 * <ul>
 *   <li>来自可信负载均衡地址（{@code trustedProxies}，为空表示任何来源都可信）的连接，必须先发 PROXY 头，
 *       没有、格式不对或超时没发完就断开；解析出的源地址记在 {@link RealAddress} 上</li>
 *   <li>其他来源的连接：{@code allowDirect} 为 true 时按直连处理（不解析 PROXY 头，就算发了也当普通数据，交给协议解码器丢掉），
 *       为 false 时直接断开</li>
 *   <li>v2 的 LOCAL 命令（负载均衡自己的健康检查）：不当设备连接，直接关掉</li>
 * </ul>
 * PROXY 头解析完之前，后面的 Handler 收不到 channelActive，所以连接数限制、会话、原始报文记录看到的都是设备真实地址，
 * 也不会把 PROXY 头当成设备数据。
 */
public final class ProxyProtocol {

    /** 流水线上的名字 */
    public static final String SNIFF = "proxySniff";
    public static final String DECODER = "proxyDecoder";
    public static final String CHECK = "proxyCheck";

    private final List<Cidr> trustedProxies;
    private final boolean allowDirect;
    private final long headerTimeoutMillis;

    private ProxyProtocol(List<Cidr> trustedProxies, boolean allowDirect, long headerTimeoutMillis) {
        this.trustedProxies = trustedProxies;
        this.allowDirect = allowDirect;
        this.headerTimeoutMillis = headerTimeoutMillis;
    }

    /**
     * @param trustedProxies      可信负载均衡的地址或 IP 段（如 10.0.0.0/8），为空表示任何来源都可信（只在端口不对公网开放时这样用）
     * @param allowDirect         不在可信地址里的连接是否允许直连
     * @param headerTimeoutMillis 连上之后多久没发完 PROXY 头就断开，0 或负数用默认 5000
     * @throws IllegalArgumentException 地址格式不对
     */
    public static ProxyProtocol of(Collection<String> trustedProxies, boolean allowDirect, long headerTimeoutMillis) {
        List<Cidr> list = new ArrayList<>();
        if (trustedProxies != null) {
            for (String s : trustedProxies) {
                if (s != null && !s.trim().isEmpty()) {
                    list.add(Cidr.parse(s));
                }
            }
        }
        return new ProxyProtocol(Collections.unmodifiableList(list), allowDirect,
                headerTimeoutMillis > 0 ? headerTimeoutMillis : 5000);
    }

    /** 来源是不是可信的负载均衡（没配置可信地址时都算） */
    public boolean trusts(InetAddress address) {
        if (trustedProxies.isEmpty()) {
            return true;
        }
        for (Cidr c : trustedProxies) {
            if (c.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 装到流水线最前面。每条连接调用一次（Handler 有连接自己的状态）。自己写 ServerBootstrap 的服务在 initChannel 里最后调用
     */
    public void install(ChannelPipeline pipeline) {
        // 顺序：首字节检查 → 解码器 → 检查（addFirst 倒着加）
        pipeline.addFirst(CHECK, new ProxyProtocolHandler(this));
        pipeline.addFirst(DECODER, new HAProxyMessageDecoder(true));
        pipeline.addFirst(SNIFF, new ProxyProtocolHandler.FirstByte());
    }

    public List<Cidr> trustedProxies() {
        return trustedProxies;
    }

    public boolean allowDirect() {
        return allowDirect;
    }

    public long headerTimeoutMillis() {
        return headerTimeoutMillis;
    }

    /** 启动日志用 */
    public String describe() {
        return "PROXY 协议，可信来源 " + (trustedProxies.isEmpty() ? "不限" : trustedProxies.toString())
                + (allowDirect ? "，其他来源允许直连" : "，其他来源拒绝");
    }

    @Override
    public String toString() {
        return describe();
    }
}
