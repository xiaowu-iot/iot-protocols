package io.github.xiaowuiot.protocol.jt809;

import io.github.xiaowuiot.protocol.jt809.body.ExgMsg;
import io.github.xiaowuiot.protocol.jt809.body.LinkBodies;
import io.github.xiaowuiot.protocol.jt809.body.VehicleBodies;
import io.github.xiaowuiot.protocol.jt809.body.VehicleMsg;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Codecs;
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
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 补上的链路通知和从链路动态信息、拍照应答标识、帧长上限、下级平台的扩展入口、上级平台多下级和从链路重连。
 */
class Jt809ExtendedTest {

    private static final Jt809Config PLAIN = new Jt809Config(10001, false, 0, 0, 0);
    private static final Jt809Config SECOND = new Jt809Config(20002, true, 30000000, 20000000, 10000000);

    @Test
    void linkInformsAndDownExgDecodedWhenExtended() {
        assertEquals(0, this.<LinkBodies.LinkInform>extended(new Jt809Message(Jt809Message.UP_DISCONNECT_INFORM, 1,
                new LinkBodies.LinkInform(LinkBodies.LinkInform.MAIN_LINK_BROKEN))).code);
        assertEquals(1, this.<LinkBodies.LinkInform>extended(new Jt809Message(Jt809Message.UP_CLOSELINK_INFORM, 2,
                new LinkBodies.LinkInform(LinkBodies.LinkInform.OTHER))).code);
        assertEquals(2, this.<LinkBodies.LinkInform>extended(new Jt809Message(Jt809Message.DOWN_DISCONNECT_INFORM, 3,
                new LinkBodies.LinkInform(2))).code);
        assertEquals(0, this.<LinkBodies.LinkInform>extended(new Jt809Message(Jt809Message.DOWN_CLOSELINK_INFORM, 4,
                new LinkBodies.LinkInform(LinkBodies.LinkInform.GATEWAY_RESTART))).code);
        assertEquals(123456L, this.<LinkBodies.DownDisconnectReq>extended(new Jt809Message(Jt809Message.DOWN_DISCONNECT_REQ, 5,
                new LinkBodies.DownDisconnectReq(123456))).verifyCode);
        assertNull(extended(new Jt809Message(Jt809Message.DOWN_DISCONNECT_RSP, 6, null)));

        ExgMsg down = extended(new Jt809Message(Jt809Message.DOWN_EXG_MSG, 7,
                new ExgMsg("粤B12345", 2, ExgMsg.DOWN_CAR_LOCATION, Jt809Test.gnss())));
        assertEquals("粤B12345", down.getPlate());
        ExgMsg.GnssData g = down.getData();
        assertEquals(114.057865, g.lng, 1e-6);

        VehicleBodies.HistoryLocations h = this.<ExgMsg>extended(new Jt809Message(Jt809Message.DOWN_EXG_MSG, 8,
                new ExgMsg("粤B12345", 2, ExgMsg.DOWN_HISTORY_LOCATION,
                        new VehicleBodies.HistoryLocations(java.util.Arrays.asList(Jt809Test.gnss(), Jt809Test.gnss()))))).getData();
        assertEquals(2, h.list.size());
    }

    /**
     * 默认解码器保持原来的行为：这些消息是原始字节，已有的使用方自己解析
     */
    @Test
    void defaultDecoderKeepsRawBytes() {
        Jt809Message m = decode(encode(new Jt809Message(Jt809Message.UP_DISCONNECT_INFORM, 1, new LinkBodies.LinkInform(1)), PLAIN),
                PLAIN, Jt809Codecs.MAX_FRAME_LENGTH, false);
        assertArrayEquals(new byte[]{1}, m.<byte[]>getBody());
        Jt809Message exg = decode(encode(new Jt809Message(Jt809Message.DOWN_EXG_MSG, 2,
                new ExgMsg("粤B12345", 2, ExgMsg.DOWN_CAR_LOCATION, Jt809Test.gnss())), PLAIN), PLAIN, Jt809Codecs.MAX_FRAME_LENGTH, false);
        assertInstanceOf(byte[].class, exg.getBody());
    }

    @Test
    void takePhotoAckFlags() {
        assertEquals(2, VehicleBodies.TakePhotoAck.DONE_LATER);
        assertEquals(4, VehicleBodies.TakePhotoAck.LENS_UNAVAILABLE);
        assertEquals(9, VehicleBodies.TakePhotoAck.PLATE_ERROR);
        VehicleMsg m = decode(encode(new Jt809Message(Jt809Message.UP_CTRL_MSG, 1, new VehicleMsg("粤B12345", 2,
                VehicleBodies.TAKE_PHOTO_ACK, new VehicleBodies.TakePhotoAck(VehicleBodies.TakePhotoAck.PLATE_ERROR,
                Jt809Test.gnss(), 1, 1, VehicleBodies.TakePhotoAck.FORMAT_JPG, new byte[0]))), PLAIN),
                PLAIN, Jt809Codecs.MAX_FRAME_LENGTH, false).getBody();
        assertEquals(VehicleBodies.TakePhotoAck.PLATE_ERROR, m.<VehicleBodies.TakePhotoAck>getData().flag);
    }

    /**
     * 300KB 的照片分很多次到达：默认上限能收下，配成 64KB 时收齐之前就被丢掉
     */
    @Test
    void largePhotoFrameWithinDefaultLimit() {
        byte[] photo = new byte[300 * 1024];
        new Random(7).nextBytes(photo);
        String hex = encode(new Jt809Message(Jt809Message.UP_CTRL_MSG, 1, new VehicleMsg("粤B12345", 2,
                VehicleBodies.TAKE_PHOTO_ACK, new VehicleBodies.TakePhotoAck(VehicleBodies.TakePhotoAck.DONE,
                Jt809Test.gnss(), 1, 1, VehicleBodies.TakePhotoAck.FORMAT_JPG, photo))), PLAIN);

        Jt809Message m = decodeInChunks(hex, Jt809Codecs.MAX_FRAME_LENGTH);
        VehicleBodies.TakePhotoAck ack = m.<VehicleMsg>getBody().getData();
        assertArrayEquals(photo, ack.photo);

        assertNull(decodeInChunks(hex, 64 * 1024));
    }

    @Test
    void lowerUnhandledCallbackAndPublicSend() throws Exception {
        int mainPort = freePort();
        Jt809UpperPlatform upper = new Jt809UpperPlatform(mainPort, 66, "pass1234", PLAIN);
        Jt809LowerPlatform lower = new Jt809LowerPlatform("127.0.0.1", mainPort, 66, "pass1234", "127.0.0.1", freePort(), 60, PLAIN);
        List<Jt809Message> unhandled = new CopyOnWriteArrayList<>();
        lower.setCallbacks(new Jt809LowerPlatform.Callbacks() {
            @Override
            public void onUnhandled(Jt809Message msg, boolean downLink) {
                unhandled.add(msg);
            }
        });
        upper.start();
        lower.start();
        try {
            waitFor(() -> lower.isLoggedIn() && upper.isDownLinkOk());
            // 0x9200 交换车辆定位、0x9500 下不认识的子业务，都交给回调
            upper.sendDown(PLAIN.getAccessCode(), Jt809Message.DOWN_EXG_MSG,
                    new ExgMsg("粤B12345", 2, ExgMsg.DOWN_CAR_LOCATION, Jt809Test.gnss()));
            upper.sendDown(PLAIN.getAccessCode(), Jt809Message.DOWN_CTRL_MSG,
                    new VehicleMsg("粤B12345", 2, 0x9505, new byte[]{1, 2}));
            waitFor(() -> unhandled.size() == 2);
            assertEquals(Jt809Message.DOWN_EXG_MSG, unhandled.get(0).getMsgId());
            assertInstanceOf(ExgMsg.GnssData.class, unhandled.get(0).<ExgMsg>getBody().getData());
            assertEquals(0x9505, unhandled.get(1).<VehicleMsg>getBody().getSubType());

            // 主链路发任意业务消息
            assertTrue(lower.sendMain(Jt809Message.UP_EXG_MSG, new ExgMsg("粤B12345", 2, ExgMsg.REAL_LOCATION, Jt809Test.gnss())));
            waitFor(() -> upper.realtimePoints() == 1);
        } finally {
            lower.stop();
            upper.stop();
        }
    }

    /**
     * 一个上级平台接两个下级平台（接入码、加密参数不同），查岗只发给指定的那个；从链路断了发 0x9007 并自动重连
     */
    @Test
    void upperWithTwoLowersAndDownLinkReconnect() throws Exception {
        int mainPort = freePort();
        Jt809UpperPlatform upper = new Jt809UpperPlatform(mainPort, 66, "pass1234", PLAIN);
        upper.addLower(77, "pass5678", SECOND);
        upper.setDownLinkReconnect(100, 500);
        Jt809LowerPlatform a = new Jt809LowerPlatform("127.0.0.1", mainPort, 66, "pass1234", "127.0.0.1", freePort(), 60, PLAIN);
        Jt809LowerPlatform b = new Jt809LowerPlatform("127.0.0.1", mainPort, 77, "pass5678", "127.0.0.1", freePort(), 60, SECOND);
        List<Jt809Message> bNotices = new CopyOnWriteArrayList<>();
        b.setCallbacks(new Jt809LowerPlatform.Callbacks() {
            @Override
            public void onUnhandled(Jt809Message msg, boolean downLink) {
                bNotices.add(msg);
            }
        });
        upper.start();
        a.start();
        b.start();
        try {
            waitFor(() -> upper.isDownLinkOk(PLAIN.getAccessCode()) && upper.isDownLinkOk(SECOND.getAccessCode()));
            assertEquals(2, upper.lowers().size());

            long infoId = upper.postQuery(SECOND.getAccessCode(), "B 平台有人吗");
            waitFor(() -> b.pendingQueries().size() == 1);
            assertEquals(infoId, b.pendingQueries().get(0).infoId);
            assertTrue(a.pendingQueries().isEmpty());

            // 加密的下级平台：主链路数据也能正确解开
            assertTrue(b.sendLocation("粤B67890", 2, Jt809Test.gnss()));
            waitFor(() -> upper.realtimePoints() == 1);

            upper.dropDownLink(SECOND.getAccessCode());
            waitFor(() -> bNotices.stream().anyMatch(m -> m.getMsgId() == Jt809Message.DOWN_DISCONNECT_INFORM));
            LinkBodies.LinkInform inform = bNotices.stream().filter(m -> m.getMsgId() == Jt809Message.DOWN_DISCONNECT_INFORM)
                    .findFirst().get().getBody();
            assertEquals(LinkBodies.LinkInform.DISCONNECTED, inform.code);
            waitFor(() -> upper.isDownLinkOk(SECOND.getAccessCode()) && b.isDownLinkConnected());
            upper.postQuery(SECOND.getAccessCode(), "重连后还在吗");
            waitFor(() -> b.pendingQueries().size() == 2);
        } finally {
            a.stop();
            b.stop();
            upper.stop();
        }
    }

    private <T> T extended(Jt809Message msg) {
        return decode(encode(msg, PLAIN), PLAIN, Jt809Codecs.MAX_FRAME_LENGTH, true).getBody();
    }

    private static String encode(Jt809Message msg, Jt809Config config) {
        ByteBuf out = Unpooled.buffer();
        Jt809Codecs.Encoder.encode(msg, config, out);
        return io.github.xiaowuiot.protocol.codec.util.HexUtils.toHex(out);
    }

    private static Jt809Message decode(String hex, Jt809Config config, int maxFrameLength, boolean extended) {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Jt809Codecs.addTo(c.pipeline(), config, maxFrameLength, extended);
            }
        });
        ch.writeInbound(Unpooled.wrappedBuffer(io.github.xiaowuiot.protocol.codec.util.HexUtils.fromHex(hex)));
        Jt809Message m = ch.readInbound();
        ch.finishAndReleaseAll();
        return m;
    }

    private static Jt809Message decodeInChunks(String hex, int maxFrameLength) {
        byte[] bytes = io.github.xiaowuiot.protocol.codec.util.HexUtils.fromHex(hex);
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Jt809Codecs.addTo(c.pipeline(), PLAIN, maxFrameLength, false);
            }
        });
        for (int i = 0; i < bytes.length; i += 8192) {
            ch.writeInbound(Unpooled.wrappedBuffer(bytes, i, Math.min(8192, bytes.length - i)));
        }
        Jt809Message m = ch.readInbound();
        ch.finishAndReleaseAll();
        return m;
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(condition.getAsBoolean(), "等待超时");
    }
}
