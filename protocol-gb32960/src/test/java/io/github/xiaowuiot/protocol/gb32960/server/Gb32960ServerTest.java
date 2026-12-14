package io.github.xiaowuiot.protocol.gb32960.server;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.github.xiaowuiot.protocol.gb32960.GbFrameDecoder;
import io.github.xiaowuiot.protocol.gb32960.GbFrameEncoder;
import io.github.xiaowuiot.protocol.gb32960.Hj1239;
import io.github.xiaowuiot.protocol.gb32960.Hj1322;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Gb32960ServerTest {

    private static final String VIN = "LGXCE6CB1N0000001";
    private static final LocalDateTime T = LocalDateTime.of(2026, 12, 1, 9, 30, 15);
    private static final LocalDateTime PLATFORM_NOW = LocalDateTime.of(2026, 12, 1, 9, 30, 20);
    private static final Clock CLOCK = Clock.fixed(PLATFORM_NOW.toInstant(ZoneOffset.ofHours(8)), ZoneOffset.ofHours(8));

    private final List<GbFrame> received = new ArrayList<>();

    private EmbeddedChannel channel(Gb32960Server server) {
        EmbeddedChannel ch = new EmbeddedChannel();
        server.getTcpServer().initPipeline(ch.pipeline());
        return ch;
    }

    private Gb32960Server.Builder builder() {
        return Gb32960Server.builder().port(0).clock(CLOCK).loginFilter((vin, f) -> vin.startsWith("LGX"))
                .listener((session, frame) -> {
                    received.add(frame);
                    return CompletableFuture.completedFuture(null);
                });
    }

    @Test
    void gb32960LoginRealtimeHeartbeatTimeSyncLogout() {
        Gb32960Server server = builder().build();
        EmbeddedChannel ch = channel(server);

        GbFrame r = send(ch, new GbFrame(Gb32960.LOGIN, GbFrame.CMD, VIN, GbFrame.PLAIN,
                Gb32960.Login.encode(T, 3, "89860000000000000001")));
        assertEquals(GbFrame.OK, r.response);
        assertEquals(T, Gb32960.TimeSync.decode(r.data), "登入应答带回请求里的时间");
        assertNotNull(server.getSessions().get(VIN));

        Gb32960.Realtime rt = new Gb32960.Realtime();
        rt.time = T;
        assertNull(send(ch, new GbFrame(Gb32960.REALTIME, GbFrame.CMD, VIN, GbFrame.PLAIN, rt.encode())), "实时信息不应答");

        assertEquals(GbFrame.OK, send(ch, new GbFrame(Gb32960.HEARTBEAT, GbFrame.CMD, VIN, GbFrame.PLAIN, Gb32960.heartbeat())).response);

        GbFrame sync = send(ch, new GbFrame(Gb32960.TIME_SYNC, GbFrame.CMD, VIN, GbFrame.PLAIN, Gb32960.TimeSync.request()));
        assertEquals(GbFrame.OK, sync.response);
        assertEquals(PLATFORM_NOW, Gb32960.TimeSync.decode(sync.data));

        GbFrame out = send(ch, new GbFrame(Gb32960.LOGOUT, GbFrame.CMD, VIN, GbFrame.PLAIN, Gb32960.Logout.encode(T, 3)));
        assertEquals(GbFrame.OK, out.response);
        assertNull(server.getSessions().get(VIN));
        assertEquals(5, received.size());

        // 登出后再发心跳：要先重新登入
        assertEquals(GbFrame.ERROR, send(ch, new GbFrame(Gb32960.HEARTBEAT, GbFrame.CMD, VIN, GbFrame.PLAIN, new byte[0])).response);
        ch.finishAndReleaseAll();
    }

    @Test
    void rejectedLoginAndDataBeforeLogin() {
        Gb32960Server server = builder().build();
        EmbeddedChannel ch = channel(server);
        assertEquals(GbFrame.ERROR, send(ch, new GbFrame(Gb32960.HEARTBEAT, GbFrame.CMD, VIN, GbFrame.PLAIN, new byte[0])).response);
        GbFrame r = send(ch, new GbFrame(Gb32960.LOGIN, GbFrame.CMD, "XXX00000000000001", GbFrame.PLAIN,
                Gb32960.Login.encode(T, 1, "89860000000000000001")));
        assertEquals(GbFrame.ERROR, r.response);
        assertNull(server.getSessions().get("XXX00000000000001"));
        assertTrue(received.isEmpty());
        ch.finishAndReleaseAll();
    }

    @Test
    void listenerFailureMeansNoReply() {
        CompletableFuture<Void> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("存储不可用"));
        Gb32960Server server = Gb32960Server.builder().port(0).listener((s, f) -> failed).build();
        EmbeddedChannel ch = channel(server);
        assertNull(send(ch, new GbFrame(Gb32960.LOGIN, GbFrame.CMD, VIN, GbFrame.PLAIN,
                Gb32960.Login.encode(T, 1, "89860000000000000001"))));
        assertTrue(ch.isActive());
        ch.finishAndReleaseAll();
    }

    @Test
    void hj1239UsesGb17691HeaderAndRepliesOnlyTimeSync() {
        Gb32960Server server = builder().dialect(Gb32960Server.Dialect.HJ1239).build();
        EmbeddedChannel ch = channel(server);
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1239.LOGIN, VIN, 5, GbFrame.PLAIN, Hj1239.Login.encode(T, 9, "89860000000000000009"))),
                "GB 17691 帧头没有应答标志，登入不应答");
        assertNotNull(server.getSessions().get(VIN));
        assertEquals("hj1239", server.getSessions().get(VIN).getProtocol());
        Hj1239.Login back = Hj1239.Login.decode(received.get(0).data);
        assertEquals(9, back.serial);
        assertEquals("89860000000000000009", back.iccid);

        GbFrame sync = sendGb17691(ch, GbFrame.gb17691(Hj1239.TIME_SYNC, VIN, 5, GbFrame.PLAIN, new byte[0]));
        assertEquals(Hj1239.TIME_SYNC, sync.command);
        assertEquals(VIN, sync.vin);
        assertEquals(5, sync.version, "带回终端的软件版本号");
        assertEquals(PLATFORM_NOW, Gb32960.TimeSync.decode(sync.data));
        // 0x07 是激活信息：交给监听器，不应答
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1239.ACTIVATION, VIN, 5, GbFrame.PLAIN, new byte[0])));
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1239.LOGOUT, VIN, 5, GbFrame.PLAIN, Gb32960.Logout.encode(T, 9))));
        assertNull(server.getSessions().get(VIN), "登出后结束会话");
        assertEquals(4, received.size());
        ch.finishAndReleaseAll();
    }

    @Test
    void hj1322UsesGb17691HeaderAndRepliesOnlyTimeSync() {
        Gb32960Server server = Gb32960Server.builder().port(0).clock(CLOCK).dialect(Gb32960Server.Dialect.HJ1322)
                .loginFilter((mein, f) -> mein.startsWith("MEIN"))
                .listener((session, frame) -> {
                    received.add(frame);
                    return CompletableFuture.completedFuture(null);
                }).build();
        EmbeddedChannel ch = channel(server);
        String mein = "MEIN0000000000001";

        // 被拒的登入也不应答，不建会话
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.LOGIN, "XXXX0000000000001", 1, GbFrame.PLAIN,
                Hj1322.Login.encode(T, 1, "89860000000000000001"))));
        assertNull(server.getSessions().get("XXXX0000000000001"));
        // 没登入发实时数据：丢弃
        Hj1322.Realtime rt = new Hj1322.Realtime();
        rt.time = T;
        rt.position = Hj1322.Position.of(113.9, 22.5);
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.REALTIME, mein, 1, GbFrame.PLAIN, rt.encode())));
        assertTrue(received.isEmpty());

        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.LOGIN, mein, 3, GbFrame.PLAIN, Hj1322.Login.encode(T, 9, "89860000000000000009"))));
        assertNotNull(server.getSessions().get(mein));
        assertEquals("hj1322", server.getSessions().get(mein).getProtocol());
        assertEquals(3, received.get(0).version);
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.REALTIME, mein, 3, GbFrame.PLAIN, rt.encode())));
        GbFrame sync = sendGb17691(ch, GbFrame.gb17691(Hj1322.TIME_SYNC, mein, 3, GbFrame.PLAIN, new byte[0]));
        assertEquals(Hj1322.TIME_SYNC, sync.command);
        assertEquals(PLATFORM_NOW, Gb32960.TimeSync.decode(sync.data), "校时回平台当前时间");
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.LOGOUT, mein, 3, GbFrame.PLAIN, Gb32960.Logout.encode(T, 9))));
        assertNull(server.getSessions().get(mein), "登出后结束会话");
        assertEquals(4, received.size());
        ch.finishAndReleaseAll();
    }

    @Test
    void removalAlarmAndActivationArriveWithoutLogin() {
        List<Session> sessions = new ArrayList<>();
        Gb32960Server server = Gb32960Server.builder().port(0).clock(CLOCK).dialect(Gb32960Server.Dialect.HJ1322)
                .loginFilter((mein, f) -> mein.startsWith("MEIN"))
                .listener((session, frame) -> {
                    received.add(frame);
                    sessions.add(session);
                    return CompletableFuture.completedFuture(null);
                }).build();
        EmbeddedChannel ch = channel(server);
        String mein = "MEIN0000000000001";

        // 没登入：拆除报警、激活信息照样交给监听器（会话为 null），实时信息还是丢弃
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.REMOVAL_ALARM, mein, 1, GbFrame.PLAIN,
                Hj1322.RemovalAlarm.encode(T, 1, Hj1322.Position.of(113.9, 22.5)))));
        Hj1322.Activation act = new Hj1322.Activation();
        act.time = T;
        act.positioningTerminal = true;
        act.mein = mein;
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.ACTIVATION, mein, 1, GbFrame.PLAIN, act.encode())));
        Hj1322.Realtime rt = new Hj1322.Realtime();
        rt.time = T;
        assertNull(sendRaw(ch, GbFrame.gb17691(Hj1322.REALTIME, mein, 1, GbFrame.PLAIN, rt.encode())));

        assertEquals(2, received.size());
        assertEquals(Hj1322.REMOVAL_ALARM, received.get(0).command);
        assertEquals(Hj1322.ACTIVATION, received.get(1).command);
        assertNull(sessions.get(0));
        assertNull(server.getSessions().get(mein), "不建会话");
        ch.finishAndReleaseAll();

        assertTrue(Gb32960Server.Dialect.HJ1239.allowedWithoutLogin(Hj1239.REMOVAL_ALARM));
        assertTrue(Gb32960Server.Dialect.HJ1239.allowedWithoutLogin(Hj1239.ACTIVATION));
        assertFalse(Gb32960Server.Dialect.HJ1239.allowedWithoutLogin(Hj1239.REALTIME));
        assertFalse(Gb32960Server.Dialect.GB32960.allowedWithoutLogin(Gb32960.REALTIME));
    }

    @Test
    void idleTimeoutDefaultsPerStandard() {
        assertEquals(180, Gb32960Server.Dialect.GB32960.defaultIdleSeconds());
        assertEquals(180, Gb32960Server.Dialect.HJ1239.defaultIdleSeconds());
        // HJ 1322 要求至少每 10 分钟传一次
        assertEquals(900, Gb32960Server.Dialect.HJ1322.defaultIdleSeconds());
    }

    @Test
    void encoderAndDataUnits() {
        EmbeddedChannel enc = new EmbeddedChannel(new GbFrameEncoder());
        enc.writeOutbound(new GbFrame(Gb32960.LOGOUT, GbFrame.CMD, VIN, GbFrame.PLAIN, Gb32960.Logout.encode(T, 42)));
        ByteBuf bytes = enc.readOutbound();
        EmbeddedChannel dec = new EmbeddedChannel(new GbFrameDecoder());
        dec.writeInbound(bytes);
        GbFrame f = dec.readInbound();
        Gb32960.Logout l = Gb32960.Logout.decode(f.data);
        assertEquals(T, l.time);
        assertEquals(42, l.serial);

        byte[] login = Gb32960.Login.encode(T, 5, "89860000000000000001", Arrays.asList("BAT001", "BAT002"));
        Gb32960.Login back = Gb32960.Login.decode(login);
        assertEquals(Arrays.asList("BAT001", "BAT002"), back.systemCodes);
        // 不带储能系统编码时和原来的编码一样
        assertArrayEquals(Gb32960.Login.encode(T, 5, "89860000000000000001"),
                Gb32960.Login.encode(T, 5, "89860000000000000001", new ArrayList<String>()));
        assertEquals(0, Gb32960.heartbeat().length);
        enc.finishAndReleaseAll();
        dec.finishAndReleaseAll();
    }

    @Test
    void realPortAndRawRecordingOff() throws Exception {
        Gb32960Server server = builder().bindAddress("127.0.0.1").rawRecording(false).build();
        EmbeddedChannel ch = channel(server);
        assertNull(ch.pipeline().get("rawRecorder"));
        ch.finishAndReleaseAll();
        server.start();
        try {
            assertNotEquals(0, server.getPort());
            try (Socket s = new Socket("127.0.0.1", server.getPort())) {
                assertTrue(s.isConnected());
            }
        } finally {
            server.stop();
        }
    }

    /**
     * GB 17691 帧头：终端发一帧，返回平台的应答（没有应答返回 null）
     */
    private static GbFrame sendGb17691(EmbeddedChannel ch, GbFrame frame) {
        ByteBuf out = sendRaw(ch, frame);
        if (out == null) {
            return null;
        }
        EmbeddedChannel dec = new EmbeddedChannel(new GbFrameDecoder(GbFrame.Header.GB17691));
        dec.writeInbound(out);
        GbFrame reply = dec.readInbound();
        dec.finishAndReleaseAll();
        return reply;
    }

    /**
     * 终端发一帧，返回平台写出的原始字节（没有返回 null）
     */
    private static ByteBuf sendRaw(EmbeddedChannel ch, GbFrame frame) {
        ByteBuf in = Unpooled.buffer();
        frame.encode(in);
        ch.writeInbound(in);
        return ch.readOutbound();
    }

    /**
     * 终端发一帧，返回平台的应答（没有应答返回 null）
     */
    private static GbFrame send(EmbeddedChannel ch, GbFrame frame) {
        ByteBuf in = Unpooled.buffer();
        frame.encode(in);
        ch.writeInbound(in);
        ByteBuf out = ch.readOutbound();
        if (out == null) {
            return null;
        }
        EmbeddedChannel dec = new EmbeddedChannel(new GbFrameDecoder());
        dec.writeInbound(out);
        GbFrame reply = dec.readInbound();
        dec.finishAndReleaseAll();
        return reply;
    }
}
