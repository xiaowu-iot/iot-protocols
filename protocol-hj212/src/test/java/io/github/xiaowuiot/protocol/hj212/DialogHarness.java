package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 平台一端的测试装置：EmbeddedChannel + Handler + CommandSender，按附录 C 的报文注入、读出
 */
final class DialogHarness {

    final SessionManager sessions = new SessionManager();
    final Hj212CommandSender sender = new Hj212CommandSender(sessions);
    final List<Hj212Packet> received = new ArrayList<>();
    final Hj212Server.Handler handler;
    final EmbeddedChannel ch;
    private String nextQn;

    DialogHarness() {
        this(false);
    }

    DialogHarness(boolean autoTimeSync) {
        this(autoTimeSync, null);
    }

    /**
     * @param keys 平台的密钥登记，null 表示不支持加密
     */
    DialogHarness(boolean autoTimeSync, Hj212Codecs.KeyLookup keys) {
        sender.setKeys(keys);
        sender.setQnGenerator(() -> {
            String q = nextQn;
            nextQn = null;
            return q != null ? q : String.valueOf(System.nanoTime());
        });
        sender.setClock(() -> LocalDateTime.of(2024, 6, 1, 8, 58, 57));
        handler = new Hj212Server.Handler(sessions, (mn, pw) -> true, (s, p) -> {
            received.add(p);
            return CompletableFuture.completedFuture(null);
        }, sender, autoTimeSync);
        ch = channel(handler, keys);
        ch.freezeTime();
    }

    static EmbeddedChannel channel(Hj212Server.Handler handler) {
        return channel(handler, null);
    }

    static EmbeddedChannel channel(Hj212Server.Handler handler, Hj212Codecs.KeyLookup keys) {
        return new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline(), keys);
                c.pipeline().addLast(handler);
            }
        });
    }

    /**
     * 设备先上来一条不要求应答的数据，平台才有会话、知道版本和 ST
     */
    DialogHarness online(String mn, int version, String st) {
        inject("QN=20000101000000000;ST=" + st + ";CN=2011;PW=123456;MN=" + mn + ";Flag=" + (version << 2)
                + ";CP=&&DataTime=20000101000000&&");
        received.clear();
        return this;
    }

    DialogHarness online(Row anyRow) {
        Hj212Packet p = Hj212Format.parse(anyRow.norm);
        return online(p.getMn(), p.version(), "32");
    }

    /**
     * 按原文的请求行下发：QN、ST、参数照抄，平台发出的报文应该和原文逐字符相同
     */
    CompletableFuture<Hj212CommandSender.Result> request(Row row, int execTimeoutSeconds) {
        Hj212Packet r = Hj212Format.parse(row.norm);
        Hj212Request req = Hj212Request.of(r.getMn(), r.getCn()).st(r.getSt()).execTimeoutSeconds(execTimeoutSeconds);
        for (Hj212Packet.Item i : r.getItems()) {
            req.param(i.key(), i.value());
        }
        nextQn = r.getQn();
        return sender.send(req);
    }

    void inject(byte[] frame) {
        ch.writeInbound(Unpooled.wrappedBuffer(frame));
    }

    /**
     * 平台发出的下一帧，原样字节；没有返回 null
     */
    byte[] readWire() {
        ByteBuf buf = ch.readOutbound();
        if (buf == null) {
            return null;
        }
        byte[] b = io.netty.buffer.ByteBufUtil.getBytes(buf);
        buf.release();
        return b;
    }

    void inject(String data) {
        ch.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(data), StandardCharsets.UTF_8));
    }

    void inject(Row row) {
        inject(row.norm);
    }

    Hj212Packet read() {
        ByteBuf buf = ch.readOutbound();
        if (buf == null) {
            return null;
        }
        String frame = buf.toString(StandardCharsets.UTF_8);
        buf.release();
        return Hj212Format.parse(frame.substring(6, frame.length() - 6));
    }

    String readData() {
        Hj212Packet p = read();
        return p == null ? null : Hj212Format.format(p, Hj212Format.FormatStyle.ORDERED);
    }

    void advance(long millis) {
        ch.advanceTimeBy(millis, TimeUnit.MILLISECONDS);
        ch.runScheduledPendingTasks();
    }
}
