package io.github.xiaowuiot.protocol.jt809;

import io.github.xiaowuiot.protocol.codec.util.HexUtils;
import io.github.xiaowuiot.protocol.jt809.body.ExgMsg;
import io.github.xiaowuiot.protocol.jt809.body.LinkBodies;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Codecs;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Crypto;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Escaper;
import io.github.xiaowuiot.protocol.jt809.link.Jt809LowerPlatform;
import io.github.xiaowuiot.protocol.jt809.link.Jt809UpperPlatform;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.LocalDateTime;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Jt809Test {

    private static final Jt809Config PLAIN = new Jt809Config(10001, false, 0, 0, 0);
    private static final Jt809Config ENCRYPTED = new Jt809Config(10001, true, 30000000, 20000000, 10000000);

    static ExgMsg.GnssData gnss() {
        return new ExgMsg.GnssData(0, LocalDateTime.of(2026, 10, 17, 8, 30, 5), 114.057865, 22.543096,
                60, 60, 1234, 90, 30, 3, 0);
    }

    @Test
    void escaper() {
        ByteBuf src = Unpooled.wrappedBuffer(HexUtils.fromHex("01 5B 5A 5D 5E 02"));
        ByteBuf escaped = Unpooled.buffer();
        Jt809Escaper.escape(src, escaped);
        assertEquals("015A015A025E015E0202", HexUtils.toHex(escaped));
        ByteBuf back = Unpooled.buffer();
        assertTrue(Jt809Escaper.unescape(escaped, 0, escaped.readableBytes(), back));
        assertEquals("015B5A5D5E02", HexUtils.toHex(back));
        assertFalse(Jt809Escaper.unescape(Unpooled.wrappedBuffer(HexUtils.fromHex("5A 03")), 0, 2, Unpooled.buffer()));
    }

    @Test
    void cryptoIsSymmetric() {
        byte[] plain = "车辆定位数据".getBytes(io.github.xiaowuiot.protocol.codec.util.ByteBufUtils.GBK);
        byte[] data = plain.clone();
        Jt809Crypto.apply(data, 123456789L, 30000000, 20000000, 10000000);
        assertFalse(java.util.Arrays.equals(plain, data));
        Jt809Crypto.apply(data, 123456789L, 30000000, 20000000, 10000000);
        assertArrayEquals(plain, data);
    }

    @Test
    void realLocationRoundTrip() {
        Jt809Message msg = new Jt809Message(Jt809Message.UP_EXG_MSG, 1,
                new ExgMsg("粤B12345", 2, ExgMsg.REAL_LOCATION, gnss()));
        String hex = encode(msg, PLAIN);
        System.out.println("0x1200 实时定位：" + hex);
        Jt809Message got = decode(hex, PLAIN);
        ExgMsg exg = got.getBody();
        assertEquals("粤B12345", exg.getPlate());
        assertEquals(2, exg.getPlateColor());
        ExgMsg.GnssData g = exg.getData();
        assertEquals(LocalDateTime.of(2026, 10, 17, 8, 30, 5), g.time);
        assertEquals(114.057865, g.lng, 1e-9);
        assertEquals(1234, g.mileageKm);
        assertEquals(10001, got.getAccessCode());
    }

    @Test
    void header2019HasUtcTimestamp() {
        Jt809Config v2019 = new Jt809Config(10001, true, 30000000, 20000000, 10000000).v2019(true);
        Jt809Message msg = new Jt809Message(Jt809Message.UP_EXG_MSG, 7, new ExgMsg("粤B12345", 2, ExgMsg.REAL_LOCATION, gnss()));
        String hex = encode(msg, v2019);
        // 2019 版比 2011 版多 8 字节时间戳
        assertEquals(encode(msg, PLAIN).length() / 2 + 8, HexUtils.fromHex(hex).length, 6);
        Jt809Message got = decode(hex, v2019);
        assertEquals(7, got.getSerialNo());
        assertTrue(Math.abs(got.getTimestamp() - System.currentTimeMillis() / 1000) < 5);
        assertEquals("粤B12345", got.<ExgMsg>getBody().getPlate());
    }

    @Test
    void encryptedRoundTripManyTimes() {
        // 加密后的数据是随机的，必然会出现 5B 5A 5D 5E，顺便验证转义
        for (int i = 0; i < 200; i++) {
            Jt809Message got = decode(encode(new Jt809Message(Jt809Message.UP_CONNECT_REQ, i,
                    new LinkBodies.ConnectReq(66, "pass1234", "127.0.0.1", 17691)), ENCRYPTED), ENCRYPTED);
            LinkBodies.ConnectReq r = got.getBody();
            assertEquals("pass1234", r.password);
            assertEquals(17691, r.downLinkPort);
        }
    }

    @Test
    void wrongKeyParamsCannotDecode() {
        String hex = encode(new Jt809Message(Jt809Message.UP_EXG_MSG, 1,
                new ExgMsg("粤B12345", 2, ExgMsg.REAL_LOCATION, gnss())), ENCRYPTED);
        Jt809Config wrong = new Jt809Config(10001, true, 1, 2, 3);
        // 加密参数不一致：CRC 是对密文算的，能通过，但解密出来是乱码，解析失败被丢弃
        assertNull(decode(hex, wrong));
    }

    @Test
    void badCrcDropped() {
        String hex = encode(new Jt809Message(Jt809Message.UP_LINKTEST_REQ, 1, null), PLAIN);
        String bad = hex.substring(0, hex.length() - 6) + "0000" + "5D";
        assertNull(decode(bad, PLAIN));
    }

    @Test
    void lowerAndUpperPlatform() throws Exception {
        int mainPort = freePort();
        int downPort = freePort();
        Jt809UpperPlatform upper = new Jt809UpperPlatform(mainPort, 66, "pass1234", ENCRYPTED);
        Jt809LowerPlatform lower = new Jt809LowerPlatform("127.0.0.1", mainPort, 66, "pass1234",
                "127.0.0.1", downPort, 60, ENCRYPTED);
        upper.start();
        lower.start();
        try {
            waitFor(lower::isLoggedIn);
            waitFor(upper::isDownLinkOk);
            assertTrue(lower.isDownLinkConnected());

            assertTrue(lower.sendLocation("粤B12345", 2, gnss()));
            waitFor(() -> upper.locations().size() == 1);
            assertEquals("粤B12345", upper.locations().get(0).getPlate());

            long infoId = upper.postQuery("请回答：今天值班人员姓名");
            waitFor(() -> lower.pendingQueries().size() == 1);
            assertTrue(lower.answerPostQuery(infoId, "张三"));
            waitFor(() -> upper.answers().size() == 1);
            assertEquals("张三", upper.answers().get(0).content);
        } finally {
            lower.stop();
            upper.stop();
        }
    }

    @Test
    void wrongPasswordRejected() throws Exception {
        int mainPort = freePort();
        Jt809UpperPlatform upper = new Jt809UpperPlatform(mainPort, 66, "pass1234", PLAIN);
        Jt809LowerPlatform lower = new Jt809LowerPlatform("127.0.0.1", mainPort, 66, "wrong",
                "127.0.0.1", freePort(), 60, PLAIN);
        upper.start();
        lower.start();
        try {
            Thread.sleep(1000);
            assertFalse(lower.isLoggedIn());
            assertFalse(lower.sendLocation("粤B12345", 2, gnss()));
            // 没登录上的定位先缓存，等登录成功后补报，不是直接丢弃
            assertEquals(1, lower.bufferedLocations());
            assertEquals(0, lower.droppedLocations());
        } finally {
            lower.stop();
            upper.stop();
        }
    }

    private static String encode(Jt809Message msg, Jt809Config config) {
        ByteBuf out = Unpooled.buffer();
        Jt809Codecs.Encoder.encode(msg, config, out);
        return HexUtils.toHex(out);
    }

    private static Jt809Message decode(String hex, Jt809Config config) {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Jt809Codecs.addTo(c.pipeline(), config);
            }
        });
        ch.writeInbound(Unpooled.wrappedBuffer(HexUtils.fromHex(hex)));
        return ch.readInbound();
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertTrue(condition.getAsBoolean(), "等待超时");
    }
}
