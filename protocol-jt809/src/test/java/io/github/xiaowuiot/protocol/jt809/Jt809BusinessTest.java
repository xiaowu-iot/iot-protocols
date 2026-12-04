package io.github.xiaowuiot.protocol.jt809;

import io.github.xiaowuiot.protocol.codec.util.HexUtils;
import io.github.xiaowuiot.protocol.jt809.body.ExgMsg;
import io.github.xiaowuiot.protocol.jt809.body.PlatformMsg;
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
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Jt809BusinessTest {

    private static final Jt809Config PLAIN = new Jt809Config(10001, false, 0, 0, 0);

    @Test
    void urgeTodoRoundTripWithUtcTime() {
        LocalDateTime utc = LocalDateTime.of(2026, 10, 18, 0, 30, 0);
        VehicleBodies.UrgeTodo u = new VehicleBodies.UrgeTodo(3, VehicleBodies.WARN_OVERSPEED, utc, 1001,
                utc.plusMinutes(30), 0, "李监管", "0755-12345678", "supervise@example.com");
        String hex = encode(new Jt809Message(Jt809Message.DOWN_WARN_MSG, 5, new VehicleMsg("粤B12345", 2, VehicleBodies.URGE_TODO_REQ, u)));
        System.out.println("0x9400/0x9401 报警督办：" + hex);
        VehicleMsg m = decode(hex).getBody();
        VehicleBodies.UrgeTodo back = m.getData();
        assertEquals(1001, back.supervisionId);
        assertEquals(utc, back.warnTimeUtc);
        assertEquals("李监管", back.supervisor);
        // UTC 00:30 是北京时间 08:30
        assertEquals(LocalDateTime.of(2026, 10, 18, 8, 30), VehicleBodies.utcToBeijing(back.warnTimeUtc));
        // UTC 时间是从 1970 年开始的秒数，8 字节
        assertTrue(hex.contains(String.format("%016X", utc.toEpochSecond(ZoneOffset.UTC))));
    }

    @Test
    void historyLocationsAtMostFive() {
        List<ExgMsg.GnssData> five = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            five.add(gnss(i));
        }
        String hex = encode(new Jt809Message(Jt809Message.UP_EXG_MSG, 6,
                new ExgMsg("粤B12345", 2, ExgMsg.HISTORY_LOCATION, new VehicleBodies.HistoryLocations(five))));
        ExgMsg m = decode(hex).getBody();
        VehicleBodies.HistoryLocations h = m.getData();
        assertEquals(5, h.list.size());
        assertEquals(gnss(4).time, h.list.get(4).time);
        five.add(gnss(5));
        try {
            new VehicleBodies.HistoryLocations(five);
            throw new AssertionError("6 个点应该报错");
        } catch (IllegalArgumentException expected) {
            // 一条 0x1203 最多 5 个点
        }
    }

    @Test
    void staticInfoKeyValueText() {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("VIN", "粤B12345");
        f.put("VEHICLE_COLOR", "2");
        f.put("OWERS_NAME", "某某物流有限公司");
        String hex = encode(new Jt809Message(Jt809Message.UP_BASE_MSG, 7,
                new VehicleMsg("粤B12345", 2, VehicleBodies.STATIC_INFO_ACK, new VehicleBodies.StaticInfo(f))));
        VehicleBodies.StaticInfo back = decode(hex).<VehicleMsg>getBody().getData();
        assertEquals(f, back.getFields());
    }

    /**
     * 不认识的子业务：有"后续数据长度"，原样保留字节，不影响解析
     */
    @Test
    void unknownSubTypeKeptAsBytes() {
        String hex = encode(new Jt809Message(Jt809Message.UP_CTRL_MSG, 8,
                new VehicleMsg("粤B12345", 2, 0x1505, new byte[]{1, 2, 3})));
        VehicleMsg m = decode(hex).getBody();
        assertEquals(0x1505, m.getSubType());
        assertEquals("010203", HexUtils.toHex(m.<byte[]>getData()));
    }

    /**
     * 上级平台没启动时发的定位先缓存，上级平台起来、登录成功后用 0x1203 补报，一个不少
     */
    @Test
    void bufferedLocationsResentAfterLogin() throws Exception {
        int mainPort = freePort();
        Jt809LowerPlatform lower = new Jt809LowerPlatform("127.0.0.1", mainPort, 66, "pass1234", "127.0.0.1", freePort(), 60, PLAIN);
        lower.start();
        Jt809UpperPlatform upper = new Jt809UpperPlatform(mainPort, 66, "pass1234", PLAIN);
        try {
            for (int i = 0; i < 23; i++) {
                lower.sendLocation(i % 2 == 0 ? "粤B12345" : "粤B67890", 2, gnss(i));
            }
            assertEquals(23, lower.bufferedLocations());
            upper.start();
            waitFor(() -> upper.historyPoints() == 23, 200);
            assertEquals(0, lower.bufferedLocations());
            assertEquals(23, lower.resentLocations());
            assertEquals(0, upper.locations().size());
        } finally {
            lower.stop();
            upper.stop();
        }
    }

    @Test
    void supervisionPhotoStaticInfoAndReconcile() throws Exception {
        int mainPort = freePort();
        Jt809UpperPlatform upper = new Jt809UpperPlatform(mainPort, 66, "pass1234", PLAIN);
        Jt809LowerPlatform lower = new Jt809LowerPlatform("127.0.0.1", mainPort, 66, "pass1234", "127.0.0.1", freePort(), 60, PLAIN);
        lower.setCallbacks(new Jt809LowerPlatform.Callbacks() {
            @Override
            public CompletableFuture<VehicleBodies.TakePhotoAck> takePhoto(String plate, int color, VehicleBodies.TakePhotoReq req) {
                return CompletableFuture.completedFuture(new VehicleBodies.TakePhotoAck(VehicleBodies.TakePhotoAck.DONE,
                        gnss(0), req.lensId, req.size, VehicleBodies.TakePhotoAck.FORMAT_JPG, new byte[2048]));
            }

            @Override
            public Map<String, String> staticInfo(String plate, int color) {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("VIN", plate);
                m.put("VEHICLE_COLOR", String.valueOf(color));
                return m;
            }
        });
        upper.start();
        lower.start();
        try {
            waitFor(upper::isDownLinkOk, 100);
            for (int i = 0; i < 7; i++) {
                lower.sendLocation("粤B12345", 2, gnss(i));
            }
            upper.urgeTodo("粤B12345", 2, VehicleBodies.WARN_OVERSPEED, 30);
            waitFor(() -> lower.pendingSupervisions().size() == 1, 100);
            assertTrue(lower.answerSupervision(1001, VehicleBodies.UrgeTodoAck.DONE));
            upper.takePhoto("粤B12345", 2);
            upper.requestStaticInfo("粤B12345", 2);
            upper.sendInfo("明日 8:00 起某路段交通管制");
            waitFor(() -> upper.received().size() == 3, 100);
            VehicleBodies.UrgeTodoAck ack = upper.received().get(0).getData();
            assertEquals(1001, ack.supervisionId);
            assertEquals(VehicleBodies.UrgeTodoAck.DONE, ack.result);
            VehicleBodies.TakePhotoAck photo = upper.received().get(1).getData();
            assertEquals(2048, photo.photo.length);
            VehicleBodies.StaticInfo info = upper.received().get(2).getData();
            assertEquals("粤B12345", info.fields.get("VIN"));
            assertTrue(lower.pendingSupervisions().isEmpty());

            Thread.sleep(1100);
            upper.notifyTotal(60);
            waitFor(() -> lower.lastReconcile() != null, 100);
            assertTrue(lower.lastReconcile().contains("上级平台收到 7 条，我方发出 7 条，差 0 条"), lower.lastReconcile());
        } finally {
            lower.stop();
            upper.stop();
        }
    }

    private static ExgMsg.GnssData gnss(int i) {
        return new ExgMsg.GnssData(0, LocalDateTime.of(2026, 10, 17, 8, 30, 5).plusSeconds(i * 10L), 114.057865, 22.543096,
                60, 60, 1234, 90, 30, 3, 0);
    }

    private static String encode(Jt809Message msg) {
        ByteBuf out = Unpooled.buffer();
        Jt809Codecs.Encoder.encode(msg, PLAIN, out);
        return HexUtils.toHex(out);
    }

    private static Jt809Message decode(String hex) {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Jt809Codecs.addTo(c.pipeline(), PLAIN);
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

    private static void waitFor(BooleanSupplier condition, int tries) throws InterruptedException {
        for (int i = 0; i < tries && !condition.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(condition.getAsBoolean(), "等待超时");
    }
}
