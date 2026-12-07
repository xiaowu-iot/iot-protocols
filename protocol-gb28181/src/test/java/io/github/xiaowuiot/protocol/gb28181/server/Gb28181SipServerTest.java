package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.manscdp.Catalog;
import io.github.xiaowuiot.protocol.gb28181.manscdp.DeviceInfo;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Keepalive;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MansMessage;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Manscdp;
import io.github.xiaowuiot.protocol.gb28181.manscdp.ManscdpXml;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MobilePosition;
import io.github.xiaowuiot.protocol.gb28181.manscdp.PtzCmd;
import io.github.xiaowuiot.protocol.gb28181.manscdp.XmlNode;
import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;
import io.github.xiaowuiot.protocol.gb28181.sdp.Sdp;
import io.github.xiaowuiot.protocol.gb28181.sip.DigestAuth;
import io.github.xiaowuiot.protocol.gb28181.sip.SipHeaders;
import io.github.xiaowuiot.protocol.gb28181.sip.SipIds;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Gb28181SipServerTest {

    static final String DEVICE = "34020000001320000001";
    static final String CHANNEL = "34020000001310000001";
    static final String PASSWORD = "12345678";

    final MutableClock clock = new MutableClock();
    final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    final List<SipMessage> tapped = new CopyOnWriteArrayList<>();
    Gb28181SipServer server;
    InetSocketAddress address;

    @BeforeEach
    void start() throws Exception {
        server = Gb28181SipServer.builder()
                .serverId("34020000002000000001")
                .host("127.0.0.1")
                .bindAddress("127.0.0.1")
                .port(0)
                .clock(clock)
                .authenticator((id, req, remote) -> CompletableFuture.completedFuture(
                        id.startsWith("3402") ? Credential.password(PASSWORD, null) : Credential.reject("unknown")))
                .listener(new Gb28181Listener() {
                    @Override
                    public void onRegistered(SipDevice device, boolean first) {
                        events.add("registered " + device.deviceId() + " " + first + " " + device.transport());
                    }

                    @Override
                    public void onUnregistered(SipDevice device, String reason) {
                        events.add("offline " + device.deviceId() + " " + reason);
                    }

                    @Override
                    public void onKeepalive(SipDevice device, Keepalive keepalive) {
                        events.add("keepalive " + device.deviceId());
                    }

                    @Override
                    public void onCatalog(SipDevice device, Catalog catalog) {
                        events.add("catalog " + catalog.items.size());
                    }

                    @Override
                    public void onMobilePosition(SipDevice device, MobilePosition position) {
                        events.add("position " + position.longitude);
                    }

                    @Override
                    public void onBye(SipDevice device, InviteSession session) {
                        events.add("bye " + session.channelId());
                    }
                })
                .tap((inbound, deviceId, transport, remote, message, wire) -> tapped.add(message))
                .build();
        server.start();
        address = new InetSocketAddress("127.0.0.1", server.getPort());
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    /** 401 挑战 → 带摘要重发 → 200 OK（带 Date 校时） */
    private void register(TestDevice d, String algorithm) throws Exception {
        d.send(d.register(null, 1, 3600));
        SipResponse challenge = d.response();
        assertEquals(401, challenge.status());
        Map<String, String> c = DigestAuth.parse(challenge.header(SipHeaders.WWW_AUTHENTICATE));
        assertEquals("3402000000", c.get("realm"));
        String authz = DigestAuth.authorization(algorithm, d.id, c.get("realm"), PASSWORD, c.get("nonce"),
                "REGISTER", "sip:34020000002000000001@3402000000");
        d.send(d.register(authz, 2, 3600));
        SipResponse ok = d.response();
        assertEquals(200, ok.status());
        assertNotNull(ok.header(SipHeaders.DATE));
        assertEquals("3600", ok.header(SipHeaders.EXPIRES));
        assertNotNull(ok.to().tag());
    }

    private String event() throws InterruptedException {
        String e = events.poll(3, TimeUnit.SECONDS);
        assertNotNull(e, "等不到事件");
        return e;
    }

    @Test
    void registerKeepaliveAndUnregister() throws Exception {
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            register(d, null);
            assertEquals("registered " + DEVICE + " true UDP", event());
            SipDevice sd = server.device(DEVICE);
            assertEquals("Test Camera", sd.userAgent());
            assertEquals(GbVersion.UNKNOWN, sd.version());

            String ka = new String(ManscdpXml.encode(Manscdp.notify(Manscdp.KEEPALIVE, 1, DEVICE,
                    XmlNode.text("Status", "OK"))), StandardCharsets.UTF_8);
            String branch = SipIds.branch();
            d.send(d.message(branch, 3, ka));
            assertEquals(200, d.response().status());
            assertEquals("keepalive " + DEVICE, event());
            // 同一个 branch 重发：回上次的应答，不再处理
            d.send(d.message(branch, 3, ka));
            assertEquals(200, d.response().status());
            assertNull(events.poll(300, TimeUnit.MILLISECONDS));

            d.send(d.register(null, 4, 0));
            assertEquals(401, d.response().status());
            assertTrue(tapped.size() >= 8);
        }
    }

    @Test
    void sha256MarksVersion2022AndWrongPasswordIsForbidden() throws Exception {
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            register(d, "SHA-256");
            event();
            assertEquals("SHA-256", server.device(DEVICE).authAlgorithm());
            assertEquals(GbVersion.V2022, server.device(DEVICE).version());
        }
        try (TestDevice d = new TestDevice("34020000001320000002", address, false)) {
            d.send(d.register(null, 1, 3600));
            Map<String, String> c = DigestAuth.parse(d.response().header(SipHeaders.WWW_AUTHENTICATE));
            d.send(d.register(DigestAuth.authorization(null, d.id, c.get("realm"), "bad", c.get("nonce"), "REGISTER",
                    "sip:x"), 2, 3600));
            assertEquals(403, d.response().status());
        }
        try (TestDevice d = new TestDevice("11111111111320000002", address, false)) {
            d.send(d.register(null, 1, 3600));
            assertEquals(403, d.response().status());
        }
    }

    @Test
    void unregisteredDeviceMessageIsForbidden() throws Exception {
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            d.send(d.message(SipIds.branch(), 1, "<Notify><CmdType>Keepalive</CmdType></Notify>"));
            assertEquals(403, d.response().status());
        }
    }

    @Test
    void catalogInTwoPacketsAndDeviceInfo() throws Exception {
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            register(d, null);
            event();
            CompletableFuture<Catalog> f = server.queryCatalog(DEVICE);
            SipRequest q = d.request();
            assertEquals("MESSAGE", q.method());
            MansMessage query = MansMessage.parse(q.body());
            assertTrue(query.is(Manscdp.QUERY, Manscdp.CATALOG));
            d.send(q.createResponse(200));
            long sn = query.sn();
            d.send(d.message(SipIds.branch(), 10, catalog(sn, 3, CHANNEL, "34020000001310000002")));
            assertEquals(200, d.response().status());
            d.send(d.message(SipIds.branch(), 11, catalog(sn, 3, "34020000001310000003")));
            assertEquals(200, d.response().status());
            Catalog c = f.get(3, TimeUnit.SECONDS);
            assertEquals(3, c.items.size());
            assertEquals("catalog 3", event());

            CompletableFuture<DeviceInfo> info = server.queryDeviceInfo(DEVICE);
            SipRequest qi = d.request();
            d.send(qi.createResponse(200));
            long sn2 = MansMessage.parse(qi.body()).sn();
            String resp = new String(ManscdpXml.encode(Manscdp.response(Manscdp.DEVICE_INFO, sn2, DEVICE,
                    XmlNode.text("Result", "OK"), XmlNode.text("Manufacturer", "Test"), XmlNode.text("Channel", 1))),
                    StandardCharsets.UTF_8);
            d.send(d.message(SipIds.branch(), 12, resp));
            assertEquals(200, d.response().status());
            assertEquals("Test", info.get(3, TimeUnit.SECONDS).manufacturer);
        }
    }

    private static String catalog(long sn, int sum, String... ids) {
        XmlNode[] items = new XmlNode[ids.length];
        for (int i = 0; i < ids.length; i++) {
            items[i] = XmlNode.of("Item", XmlNode.text("DeviceID", ids[i]), XmlNode.text("Name", "云台" + i),
                    XmlNode.text("Status", "ON"));
        }
        XmlNode root = Manscdp.response(Manscdp.CATALOG, sn, DEVICE, XmlNode.text("SumNum", sum),
                XmlNode.of("DeviceList", items));
        return new String(ManscdpXml.encode(root, "UTF-8"), StandardCharsets.UTF_8);
    }

    @Test
    void inviteAckByeAndPtz() throws Exception {
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            register(d, null);
            event();
            CompletableFuture<InviteSession> f = server.invite(DEVICE, CHANNEL,
                    new InviteRequest("10.0.0.5", 30000, "0200000001", MediaTransport.UDP));
            SipRequest invite = d.request();
            assertEquals("INVITE", invite.method());
            assertEquals(CHANNEL + ":0200000001,34020000002000000001:0", invite.header(SipHeaders.SUBJECT));
            Sdp offer = Sdp.parse(invite.body());
            assertEquals("10.0.0.5", offer.connectionAddress());
            assertEquals(30000, offer.mediaPort());
            assertEquals("0200000001", offer.ssrc());
            d.send(invite.createResponse(100));
            SipResponse ok = invite.createResponse(200, null, "dev-tag");
            ok.addHeader(SipHeaders.CONTACT, "<sip:" + CHANNEL + "@127.0.0.1:" + d.localPort() + ">");
            ok.body("APPLICATION/SDP", ("v=0\r\no=" + CHANNEL + " 0 0 IN IP4 127.0.0.1\r\ns=Play\r\nc=IN IP4 127.0.0.1\r\n"
                    + "t=0 0\r\nm=video 15060 RTP/AVP 96\r\na=sendonly\r\na=rtpmap:96 PS/90000\r\ny=0200000001\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            d.send(ok);
            SipRequest ack = d.request();
            assertEquals("ACK", ack.method());
            assertEquals("dev-tag", ack.to().tag());
            assertEquals(invite.cseq().seq(), ack.cseq().seq());
            InviteSession s = f.get(3, TimeUnit.SECONDS);
            assertEquals("0200000001", s.answerSsrc());
            assertEquals(1, server.sessions().size());

            CompletableFuture<Void> ptz = server.ptz(DEVICE, CHANNEL, PtzCmd.move(1, 0, 0, 100, 0));
            SipRequest ptzReq = d.request();
            assertEquals(CHANNEL, MansMessage.parse(ptzReq.body()).deviceId());
            d.send(ptzReq.createResponse(200));
            ptz.get(3, TimeUnit.SECONDS);

            CompletableFuture<Void> bye = server.bye(s.callId());
            SipRequest byeReq = d.request();
            assertEquals("BYE", byeReq.method());
            assertEquals("sip:" + CHANNEL + "@127.0.0.1:" + d.localPort(), byeReq.requestUri());
            assertEquals("dev-tag", byeReq.to().tag());
            assertTrue(byeReq.cseq().seq() > invite.cseq().seq());
            d.send(byeReq.createResponse(200));
            bye.get(3, TimeUnit.SECONDS);
            assertEquals(0, server.sessions().size());
        }
    }

    @Test
    void inviteRejectedAndDeviceBye() throws Exception {
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            register(d, null);
            event();
            CompletableFuture<InviteSession> f = server.invite(DEVICE, CHANNEL,
                    new InviteRequest("10.0.0.5", 30000, "0200000002", MediaTransport.TCP_PASSIVE));
            SipRequest invite = d.request();
            d.send(invite.createResponse(486, null, "x"));
            SipRequest ack = d.request();
            assertEquals("ACK", ack.method());
            assertEquals(invite.topVia().branch(), ack.topVia().branch());
            ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(3, TimeUnit.SECONDS));
            Gb28181Exception ge = assertInstanceOf(Gb28181Exception.class, e.getCause());
            assertEquals(Gb28181Exception.Kind.REJECTED, ge.kind());
            assertEquals(486, ge.status());

            // 设备挂断
            CompletableFuture<InviteSession> f2 = server.invite(DEVICE, CHANNEL,
                    new InviteRequest("10.0.0.5", 30000, "0200000003", MediaTransport.UDP));
            SipRequest inv2 = d.request();
            SipResponse ok = inv2.createResponse(200, null, "t2");
            ok.body("APPLICATION/SDP", "v=0\r\nc=IN IP4 127.0.0.1\r\nm=video 1 RTP/AVP 96\r\n".getBytes(StandardCharsets.UTF_8));
            d.send(ok);
            d.request();
            InviteSession s = f2.get(3, TimeUnit.SECONDS);
            SipRequest bye = new SipRequest("BYE", "sip:34020000002000000001@127.0.0.1");
            bye.addHeader(SipHeaders.VIA, d.via(SipIds.branch()));
            bye.addHeader(SipHeaders.FROM, "<sip:" + CHANNEL + "@3402000000>;tag=t2");
            bye.addHeader(SipHeaders.TO, "<sip:34020000002000000001@3402000000>;tag=x");
            bye.addHeader(SipHeaders.CALL_ID, s.callId());
            bye.addHeader(SipHeaders.CSEQ, "5 BYE");
            d.send(bye);
            assertEquals(200, d.response().status());
            assertEquals("bye " + CHANNEL, event());
        }
    }

    @Test
    void offlineErrorsAndKeepaliveTimeout() throws Exception {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> server.queryCatalog(DEVICE).get(1, TimeUnit.SECONDS));
        assertEquals(Gb28181Exception.Kind.OFFLINE, ((Gb28181Exception) e.getCause()).kind());
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            register(d, null);
            event();
            clock.advance(181_000);
            server.sweep();
            assertEquals("offline " + DEVICE + " 心跳超时", event());
            assertNull(server.device(DEVICE));
        }
    }

    @Test
    void mobilePositionSubscribeAndNotify() throws Exception {
        try (TestDevice d = new TestDevice(DEVICE, address, false)) {
            register(d, null);
            event();
            CompletableFuture<Void> f = server.subscribeMobilePosition(DEVICE, 5, 3600);
            SipRequest sub = d.request();
            assertEquals("SUBSCRIBE", sub.method());
            assertEquals("presence", sub.header(SipHeaders.EVENT));
            assertEquals("5", MansMessage.parse(sub.body()).root().childText("Interval"));
            d.send(sub.createResponse(200, null, "s1"));
            f.get(3, TimeUnit.SECONDS);

            String notifyBody = new String(ManscdpXml.encode(Manscdp.notify(Manscdp.MOBILE_POSITION, 2, DEVICE,
                    XmlNode.text("Time", "2024-05-01T08:30:00"), XmlNode.text("Longitude", "116.5"),
                    XmlNode.text("Latitude", "39.9"))), StandardCharsets.UTF_8);
            SipRequest notify = new SipRequest("NOTIFY", "sip:34020000002000000001@127.0.0.1");
            notify.addHeader(SipHeaders.VIA, d.via(SipIds.branch()));
            notify.addHeader(SipHeaders.FROM, "<sip:" + DEVICE + "@3402000000>;tag=s1");
            notify.addHeader(SipHeaders.TO, "<sip:34020000002000000001@3402000000>;tag=x");
            notify.addHeader(SipHeaders.CALL_ID, sub.callId());
            notify.addHeader(SipHeaders.CSEQ, "1 NOTIFY");
            notify.addHeader(SipHeaders.EVENT, "presence");
            notify.body(ManscdpXml.CONTENT_TYPE, notifyBody.getBytes(StandardCharsets.UTF_8));
            d.send(notify);
            assertEquals(200, d.response().status());
            assertEquals("position 116.5", event());
        }
    }

    @Test
    void tcpDeviceRegistersAndGoesOfflineOnClose() throws Exception {
        TestDevice d = new TestDevice(DEVICE, address, true);
        register(d, null);
        assertEquals("registered " + DEVICE + " true TCP", event());
        CompletableFuture<Catalog> f = server.queryCatalog(DEVICE);
        SipRequest q = d.request();
        assertEquals("MESSAGE", q.method());
        assertTrue(q.topVia().transport().equals("TCP"));
        d.send(q.createResponse(200));
        d.close();
        assertEquals("offline " + DEVICE + " 连接断开", event());
        f.cancel(true);
    }
}
