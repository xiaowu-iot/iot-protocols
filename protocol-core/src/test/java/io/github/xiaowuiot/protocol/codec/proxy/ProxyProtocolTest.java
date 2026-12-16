package io.github.xiaowuiot.protocol.codec.proxy;

import io.github.xiaowuiot.protocol.codec.server.TcpServer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.haproxy.HAProxyCommand;
import io.netty.handler.codec.haproxy.HAProxyMessage;
import io.netty.handler.codec.haproxy.HAProxyMessageEncoder;
import io.netty.handler.codec.haproxy.HAProxyProtocolVersion;
import io.netty.handler.codec.haproxy.HAProxyProxiedProtocol;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProxyProtocolTest {

    private static final InetSocketAddress LB = new InetSocketAddress(ip("10.0.0.5"), 40000);
    private static final InetSocketAddress OUTSIDER = new InetSocketAddress(ip("203.0.113.9"), 50000);
    private static final byte[] JT808 = {0x7e, 0x00, 0x02, 0x00, 0x00, 0x7e};

    /** 能指定对端地址的 EmbeddedChannel：先装好流水线，再 register 触发 channelActive */
    static final class Peer extends EmbeddedChannel {
        private final InetSocketAddress remote;

        Peer(InetSocketAddress remote) {
            super(false, false);
            this.remote = remote;
        }

        @Override
        protected SocketAddress remoteAddress0() {
            return remote;
        }
    }

    /** 记录后面的 Handler 看到了什么 */
    static final class Downstream extends ChannelInboundHandlerAdapter {
        int active;
        int inactive;
        SocketAddress addressAtActive;
        final ByteBuf data = Unpooled.buffer();

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            active++;
            addressAtActive = RealAddress.of(ctx.channel());
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            inactive++;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            ByteBuf b = (ByteBuf) msg;
            data.writeBytes(b);
            b.release();
        }

        byte[] bytes() {
            return ByteBufUtil.getBytes(data);
        }
    }

    private static InetAddress ip(String s) {
        try {
            return InetAddress.getByName(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Peer connect(InetSocketAddress from, ProxyProtocol proxy, Downstream down) throws Exception {
        Peer ch = new Peer(from);
        ch.pipeline().addLast("down", down);
        proxy.install(ch.pipeline());
        ch.register();
        return ch;
    }

    private static ByteBuf v1(String line) {
        return Unpooled.copiedBuffer(line, StandardCharsets.US_ASCII);
    }

    private static ByteBuf v2(HAProxyCommand command, HAProxyProxiedProtocol proto, String src, String dst, int sp, int dp) {
        EmbeddedChannel enc = new EmbeddedChannel(HAProxyMessageEncoder.INSTANCE);
        enc.writeOutbound(new HAProxyMessage(HAProxyProtocolVersion.V2, command, proto, src, dst, sp, dp));
        ByteBuf out = enc.readOutbound();
        enc.finishAndReleaseAll();
        return out;
    }

    private static ProxyProtocol trustLb(boolean allowDirect) {
        return ProxyProtocol.of(Collections.singletonList("10.0.0.0/24"), allowDirect, 3000);
    }

    @Test
    void v1HeaderGivesRealAddressAndIsStripped() throws Exception {
        Downstream down = new Downstream();
        Peer ch = connect(LB, trustLb(false), down);
        assertEquals(0, down.active, "PROXY 头解析完之前，后面收不到 channelActive");

        ByteBuf in = v1("PROXY TCP4 198.51.100.7 10.0.0.1 51234 7808\r\n");
        in.writeBytes(JT808);
        ch.writeInbound(in);

        assertEquals(1, down.active);
        assertEquals(new InetSocketAddress(ip("198.51.100.7"), 51234), down.addressAtActive);
        assertEquals(new InetSocketAddress(ip("198.51.100.7"), 51234), RealAddress.of(ch));
        assertTrue(RealAddress.proxied(ch));
        assertEquals("198.51.100.7", RealAddress.ip(ch));
        assertArrayEquals(JT808, down.bytes(), "PROXY 头去掉，后面只看到设备数据");
        assertNull(ch.pipeline().get(ProxyProtocol.DECODER), "解析完从流水线上移走");
        assertNull(ch.pipeline().get(ProxyProtocol.CHECK));
        ch.finishAndReleaseAll();
    }

    @Test
    void v2HeaderSplitAcrossReadsAndIpv6() throws Exception {
        Downstream down = new Downstream();
        Peer ch = connect(LB, trustLb(false), down);
        ByteBuf header = v2(HAProxyCommand.PROXY, HAProxyProxiedProtocol.TCP6, "2001:db8::7", "2001:db8::1", 40001, 7808);
        byte[] all = ByteBufUtil.getBytes(header);
        header.release();

        // 头分三次到
        ch.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(all, 0, 5)));
        assertEquals(0, down.active);
        ch.writeInbound(Unpooled.wrappedBuffer(Arrays.copyOfRange(all, 5, 20)));
        assertEquals(0, down.active);
        ByteBuf rest = Unpooled.wrappedBuffer(Arrays.copyOfRange(all, 20, all.length));
        ch.writeInbound(Unpooled.wrappedBuffer(rest, Unpooled.wrappedBuffer(JT808)));

        assertEquals(1, down.active);
        assertEquals(new InetSocketAddress(ip("2001:db8::7"), 40001), RealAddress.of(ch));
        assertArrayEquals(JT808, down.bytes());
        ch.finishAndReleaseAll();
    }

    @Test
    void trustedSourceWithoutHeaderIsClosed() throws Exception {
        Downstream down = new Downstream();
        Peer ch = connect(LB, trustLb(true), down);
        ch.writeInbound(Unpooled.wrappedBuffer(JT808));

        assertFalse(ch.isOpen(), "负载均衡没开 PROXY 协议：断开，不把数据当设备数据");
        assertEquals(0, down.active);
        assertEquals(0, down.inactive, "没放行过 channelActive，断开也不往后传");
        assertEquals(0, down.bytes().length);
    }

    @Test
    void headerTimeoutClosesConnection() throws Exception {
        Downstream down = new Downstream();
        Peer ch = connect(LB, trustLb(false), down);
        ch.writeInbound(v1("PROXY TCP4 198.51.100.7"));
        ch.advanceTimeBy(4, TimeUnit.SECONDS);
        ch.runScheduledPendingTasks();

        assertFalse(ch.isOpen());
        assertEquals(0, down.active);
        ch.finishAndReleaseAll();
    }

    @Test
    void outsiderIsRejectedUnlessDirectAllowed() throws Exception {
        Downstream rejected = new Downstream();
        Peer ch = connect(OUTSIDER, trustLb(false), rejected);
        assertFalse(ch.isOpen(), "不在可信地址里、不允许直连：断开");
        assertEquals(0, rejected.active);

        Downstream direct = new Downstream();
        Peer d = connect(OUTSIDER, trustLb(true), direct);
        assertTrue(d.isOpen());
        assertEquals(1, direct.active, "允许直连：马上放行");
        // 直连发来的 PROXY 头不认（防止冒充别的 IP），原样交给后面当普通数据
        ByteBuf spoof = v1("PROXY TCP4 1.1.1.1 10.0.0.1 1 7808\r\n");
        byte[] spoofBytes = ByteBufUtil.getBytes(spoof);
        d.writeInbound(spoof);
        assertArrayEquals(spoofBytes, direct.bytes());
        assertEquals(OUTSIDER, RealAddress.of(d));
        assertFalse(RealAddress.proxied(d));
        d.finishAndReleaseAll();
    }

    @Test
    void localCommandIsHealthCheck() throws Exception {
        Downstream down = new Downstream();
        Peer ch = connect(LB, trustLb(false), down);
        ch.writeInbound(v2(HAProxyCommand.LOCAL, HAProxyProxiedProtocol.UNKNOWN, null, null, 0, 0));

        assertFalse(ch.isOpen(), "负载均衡的健康检查：直接关掉");
        assertEquals(0, down.active);
    }

    @Test
    void unknownProtocolKeepsBalancerAddress() throws Exception {
        Downstream down = new Downstream();
        Peer ch = connect(LB, trustLb(false), down);
        ch.writeInbound(v1("PROXY UNKNOWN\r\n"));

        assertEquals(1, down.active);
        assertEquals(LB, RealAddress.of(ch));
        assertFalse(RealAddress.proxied(ch));
        ch.finishAndReleaseAll();
    }

    @Test
    void emptyTrustListTrustsEverySource() throws Exception {
        ProxyProtocol any = ProxyProtocol.of(null, false, 0);
        assertTrue(any.trusts(ip("203.0.113.9")));
        assertEquals(5000, any.headerTimeoutMillis());
        Downstream down = new Downstream();
        Peer ch = connect(OUTSIDER, any, down);
        ch.writeInbound(v1("PROXY TCP4 198.51.100.8 10.0.0.1 1000 7808\r\n"));
        assertEquals("198.51.100.8", RealAddress.ip(ch));
        ch.finishAndReleaseAll();
    }

    @Test
    void cidrMatching() {
        assertTrue(Cidr.parse("10.0.0.0/8").contains(ip("10.200.1.2")));
        assertFalse(Cidr.parse("10.0.0.0/8").contains(ip("11.0.0.1")));
        assertTrue(Cidr.parse("192.168.1.10").contains(ip("192.168.1.10")));
        assertFalse(Cidr.parse("192.168.1.10").contains(ip("192.168.1.11")));
        assertTrue(Cidr.parse("2001:db8::/32").contains(ip("2001:db8:1::5")));
        assertFalse(Cidr.parse("2001:db8::/32").contains(ip("10.0.0.1")));
        assertTrue(Cidr.parse("10.0.0.0/8").contains(ip("::ffff:10.1.2.3")), "IPv4 映射的 IPv6 地址按 IPv4 比");
        assertTrue(Cidr.parse("0.0.0.0/0").contains(ip("8.8.8.8")));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("lb.example.com"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse(" "));
        assertThrows(IllegalArgumentException.class, () -> ProxyProtocol.of(Collections.singletonList("10.0.0/8"), false, 0));
    }

    @Test
    void tcpServerInstallsItFirstAndLimitsByRealIp() throws Exception {
        List<Downstream> seen = new ArrayList<>();
        TcpServer server = new TcpServer("测试", "test", 0, 60, 1, p -> {
            Downstream d = new Downstream();
            seen.add(d);
            p.addLast("biz", d);
        }, null);

        // 不开：流水线和以前一样
        Peer plain = new Peer(LB);
        server.initPipeline(plain.pipeline());
        assertNull(plain.pipeline().get(ProxyProtocol.DECODER));
        plain.register();
        assertEquals(1, seen.get(0).active);
        plain.finishAndReleaseAll();

        server.setProxyProtocol(trustLb(false));
        server.setConnectionLimits(0, 1);
        assertEquals(ProxyProtocol.SNIFF, firstName(server));

        // 两台设备经同一个负载均衡进来：按真实 IP 计数，都能连
        Peer a = connectVia(server, "PROXY TCP4 198.51.100.1 10.0.0.1 1000 7808\r\n");
        Peer b = connectVia(server, "PROXY TCP4 198.51.100.2 10.0.0.1 1000 7808\r\n");
        assertTrue(a.isOpen());
        assertTrue(b.isOpen());
        // 同一台设备的 IP 再连一条：超过单 IP 上限
        Peer c = connectVia(server, "PROXY TCP4 198.51.100.1 10.0.0.1 1001 7808\r\n");
        assertFalse(c.isOpen());
        assertEquals(1, server.getLimiter().rejected());
        a.finishAndReleaseAll();
        b.finishAndReleaseAll();
    }

    private static String firstName(TcpServer server) throws Exception {
        Peer probe = new Peer(LB);
        server.initPipeline(probe.pipeline());
        String first = probe.pipeline().names().get(0);
        probe.register();
        probe.finishAndReleaseAll();
        return first;
    }

    private static Peer connectVia(TcpServer server, String header) throws Exception {
        Peer ch = new Peer(LB);
        server.initPipeline(ch.pipeline());
        ch.register();
        ch.writeInbound(v1(header));
        return ch;
    }
}
