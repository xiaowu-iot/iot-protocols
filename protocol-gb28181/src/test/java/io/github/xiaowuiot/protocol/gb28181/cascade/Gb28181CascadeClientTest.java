package io.github.xiaowuiot.protocol.gb28181.cascade;

import io.github.xiaowuiot.protocol.gb28181.manscdp.Catalog;
import io.github.xiaowuiot.protocol.gb28181.manscdp.DeviceInfo;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MansMessage;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Manscdp;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MobilePosition;
import io.github.xiaowuiot.protocol.gb28181.manscdp.XmlNode;
import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;
import io.github.xiaowuiot.protocol.gb28181.sdp.Sdp;
import io.github.xiaowuiot.protocol.gb28181.server.Credential;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181Exception;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181Listener;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181SipServer;
import io.github.xiaowuiot.protocol.gb28181.server.InviteRequest;
import io.github.xiaowuiot.protocol.gb28181.server.InviteSession;
import io.github.xiaowuiot.protocol.gb28181.server.SipDevice;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.Transport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 级联客户端对着平台端 {@link Gb28181SipServer}（当上级）跑真报文：注册认证、心跳、目录分包、点播、位置订阅。
 */
class Gb28181CascadeClientTest {

    static final String UPPER = "34010000002000000001";
    static final String LOCAL = "34020000002000000001";
    static final String CHANNEL = "34020000001310000001";
    static final String PASSWORD = "12345678";

    final BlockingQueue<String> upperEvents = new LinkedBlockingQueue<>();
    final BlockingQueue<String> localEvents = new LinkedBlockingQueue<>();
    final List<SipMessage> upperInbound = new CopyOnWriteArrayList<>();
    final List<CatalogEntry> catalog = new CopyOnWriteArrayList<>();
    volatile CompletableFuture<CascadeAnswer> nextAnswer;
    volatile List<PositionEntry> positions = Collections.emptyList();

    Gb28181SipServer upper;
    Gb28181CascadeClient client;
    /** 只有走 TCP 的用例才开上级的 TCP：端口 0 时先绑 UDP 再绑同号 TCP，偶尔会撞上被占的端口 */
    boolean upperTcp;

    void startUpper(String algorithm) throws Exception {
        upper = Gb28181SipServer.builder()
                .serverId(UPPER)
                .host("127.0.0.1")
                .bindAddress("127.0.0.1")
                .port(0)
                .tcp(upperTcp)
                .authenticator((id, req, remote) -> CompletableFuture.completedFuture(
                        LOCAL.equals(id) ? Credential.password(PASSWORD, algorithm) : Credential.reject("unknown")))
                .listener(new Gb28181Listener() {
                    @Override
                    public void onRegistered(SipDevice device, boolean first) {
                        upperEvents.add("registered " + device.deviceId() + " " + first + " " + device.transport()
                                + " " + device.authAlgorithm());
                    }

                    @Override
                    public void onUnregistered(SipDevice device, String reason) {
                        upperEvents.add("offline " + reason);
                    }

                    @Override
                    public void onMobilePosition(SipDevice device, MobilePosition p) {
                        upperEvents.add("position " + p.deviceId + " " + p.longitude + " " + p.latitude);
                    }

                    @Override
                    public void onBye(SipDevice device, InviteSession session) {
                        upperEvents.add("bye " + session.channelId());
                    }
                })
                .tap((inbound, deviceId, transport, remote, message, wire) -> {
                    if (inbound) {
                        upperInbound.add(message);
                    }
                })
                .build();
        upper.start();
    }

    void startClient(int inviteTimeoutSeconds) throws Exception {
        client = Gb28181CascadeClient.builder()
                .host("127.0.0.1")
                .bindAddress("127.0.0.1")
                .port(0)
                .inviteTimeoutSeconds(inviteTimeoutSeconds)
                .minPositionInterval(1)
                .handler(new CascadeHandler() {
                    @Override
                    public CompletionStage<List<CatalogEntry>> catalog(Upstream upstream, String targetId) {
                        localEvents.add("catalog " + targetId);
                        return CompletableFuture.completedFuture(new ArrayList<>(catalog));
                    }

                    @Override
                    public int channelCount(Upstream upstream) {
                        return catalog.size();
                    }

                    @Override
                    public CompletionStage<CascadeAnswer> invite(Upstream upstream, CascadeInvite invite) {
                        localEvents.add("invite " + invite.channelId() + " " + invite.mediaIp() + ":"
                                + invite.mediaPort() + " " + invite.ssrc() + " " + invite.transport());
                        return nextAnswer;
                    }

                    @Override
                    public void onInviteEnded(Upstream upstream, CascadeInvite invite, String reason) {
                        localEvents.add("ended " + invite.channelId() + " " + reason);
                    }

                    @Override
                    public List<PositionEntry> positions(Upstream upstream, String targetId) {
                        return positions;
                    }

                    @Override
                    public void onStateChanged(Upstream upstream, UpstreamStatus status) {
                        localEvents.add("state " + status.state());
                    }
                })
                .build();
        client.start();
    }

    Upstream.Builder upstream(Transport transport) {
        return Upstream.builder("u1")
                .server(UPPER, "127.0.0.1", upper.getPort())
                .transport(transport)
                .local(LOCAL, PASSWORD)
                .keepalive(1, 2)
                .catalogPerPacket(3)
                .deviceInfo("测试平台", "vehicle-hub", "cascade", "1.0");
    }

    @AfterEach
    void stop() {
        if (client != null) {
            client.stop();
        }
        if (upper != null) {
            upper.stop();
        }
    }

    private void registered(Transport transport) throws Exception {
        client.put(upstream(transport).build());
        String e = await(upperEvents, "registered");
        assertTrue(e.startsWith("registered " + LOCAL + " true " + transport), e);
        waitUntil(() -> client.status("u1").state() == UpstreamState.REGISTERED);
    }

    @Test
    void registersWithMd5AndAnswersCatalogInPackets() throws Exception {
        startUpper(null);
        startClient(5);
        for (int i = 1; i <= 7; i++) {
            catalog.add(CatalogEntry.of("3402000000131000000" + i, "通道" + i).field("ParentID", LOCAL)
                    .field("Status", "ON").info("PTZType", 3));
        }
        registered(Transport.UDP);
        assertTrue(client.status("u1").registeredAt() > 0);

        Catalog c = upper.queryCatalog(LOCAL).get(10, TimeUnit.SECONDS);
        assertEquals(7, c.sumNum);
        assertEquals(7, c.items.size());
        assertEquals("通道1", c.items.get(0).name);
        assertEquals(Integer.valueOf(3), c.items.get(0).ptzType);
        assertEquals("catalog " + LOCAL, await(localEvents, "catalog"));

        // 7 条按每包 3 条分成 3 包，每包 SumNum 都是总数、DeviceList 的 Num 是本包条数
        List<MansMessage> packets = new ArrayList<>();
        for (SipMessage m : upperInbound) {
            if (m instanceof SipRequest && ((SipRequest) m).method().equals(SipRequest.MESSAGE) && m.hasBody()) {
                MansMessage mm = MansMessage.parse(m.body());
                if (mm.is(Manscdp.RESPONSE, Manscdp.CATALOG)) {
                    packets.add(mm);
                }
            }
        }
        assertEquals(3, packets.size());
        int total = 0;
        for (MansMessage p : packets) {
            assertEquals(Integer.valueOf(7), p.root().childInt("SumNum"));
            XmlNode list = p.root().child("DeviceList");
            assertEquals(String.valueOf(list.children("Item").size()), list.attribute("Num"));
            total += list.children("Item").size();
        }
        assertEquals(7, total);

        DeviceInfo info = upper.queryDeviceInfo(LOCAL).get(5, TimeUnit.SECONDS);
        assertEquals("测试平台", info.deviceName);
        assertEquals(Integer.valueOf(7), info.channel);
    }

    @Test
    void registersWithSha256OverTcp() throws Exception {
        upperTcp = true;
        startUpper("SHA-256");
        startClient(5);
        client.put(upstream(Transport.TCP).build());
        String e = await(upperEvents, "registered");
        assertTrue(e.contains("TCP") && e.endsWith("SHA-256"), e);
        catalog.add(CatalogEntry.of(CHANNEL, "通道1"));
        Catalog c = upper.queryCatalog(LOCAL).get(10, TimeUnit.SECONDS);
        assertEquals(1, c.items.size());
    }

    @Test
    void wrongPasswordFailsAndRetries() throws Exception {
        startUpper(null);
        startClient(5);
        client.put(upstream(Transport.UDP).local(LOCAL, "wrong").build());
        waitUntil(() -> client.status("u1").state() == UpstreamState.FAILED);
        UpstreamStatus s = client.status("u1");
        assertNotNull(s.reason());
        assertTrue(s.nextRetryAt() > 0);
    }

    @Test
    void keepaliveRejectedReRegisters() throws Exception {
        startUpper(null);
        startClient(5);
        registered(Transport.UDP);
        // 上级把下级踢掉（相当于上级重启）：下一次心跳回 403，下级马上重新注册
        upper.kick(LOCAL, "test");
        await(upperEvents, "offline");
        String e = await(upperEvents, "registered");
        assertTrue(e.startsWith("registered " + LOCAL + " true"), e);
    }

    @Test
    void removeUnregisters() throws Exception {
        startUpper(null);
        startClient(5);
        registered(Transport.UDP);
        assertTrue(client.remove("u1"));
        assertTrue(await(upperEvents, "offline").contains("注销"));
    }

    @Test
    void inviteAnswerAckAndUpperBye() throws Exception {
        startUpper(null);
        startClient(5);
        registered(Transport.UDP);
        nextAnswer = CompletableFuture.completedFuture(new CascadeAnswer("127.0.0.1", 30010, null));
        InviteSession s = upper.invite(LOCAL, CHANNEL,
                new InviteRequest("10.0.0.9", 20000, "0100000001", MediaTransport.UDP)).get(10, TimeUnit.SECONDS);
        assertEquals("invite " + CHANNEL + " 10.0.0.9:20000 0100000001 UDP", await(localEvents, "invite"));
        Sdp answer = s.answer();
        assertEquals("127.0.0.1", answer.connectionAddress());
        assertEquals(30010, answer.mediaPort());
        assertEquals("0100000001", answer.ssrc());
        assertEquals("", answer.attribute("sendonly"));
        assertEquals(1, client.status("u1").invites());

        upper.bye(s.callId()).get(5, TimeUnit.SECONDS);
        assertEquals("ended " + CHANNEL + " 上级挂断", await(localEvents, "ended"));
        waitUntil(() -> client.status("u1").invites() == 0);
    }

    @Test
    void inviteOverTcpPassiveAnswersActiveSetup() throws Exception {
        startUpper(null);
        startClient(5);
        registered(Transport.UDP);
        nextAnswer = CompletableFuture.completedFuture(new CascadeAnswer("127.0.0.1", 30012, "0100000009"));
        InviteSession s = upper.invite(LOCAL, CHANNEL,
                new InviteRequest("10.0.0.9", 20000, "0100000002", MediaTransport.TCP_PASSIVE)).get(10, TimeUnit.SECONDS);
        await(localEvents, "invite");
        assertEquals(MediaTransport.TCP_ACTIVE, s.answer().transport());
        assertEquals("0100000009", s.answer().ssrc());
    }

    @Test
    void localByeReachesUpper() throws Exception {
        startUpper(null);
        startClient(5);
        registered(Transport.UDP);
        nextAnswer = CompletableFuture.completedFuture(new CascadeAnswer("127.0.0.1", 30010, null));
        InviteSession s = upper.invite(LOCAL, CHANNEL,
                new InviteRequest("10.0.0.9", 20000, "0100000001", MediaTransport.UDP)).get(10, TimeUnit.SECONDS);
        assertTrue(client.bye(s.callId(), "推流中断"));
        assertEquals("bye " + CHANNEL, await(upperEvents, "bye"));
        assertEquals("ended " + CHANNEL + " 推流中断", await(localEvents, "ended"));
    }

    @Test
    void inviteRejectedByHandler() throws Exception {
        startUpper(null);
        startClient(5);
        registered(Transport.UDP);
        nextAnswer = new CompletableFuture<>();
        nextAnswer.completeExceptionally(new CascadeRejection(CascadeRejection.NOT_FOUND, "没有这个通道"));
        ExecutionException e = assertThrows(ExecutionException.class, () -> upper.invite(LOCAL, CHANNEL,
                new InviteRequest("10.0.0.9", 20000, "0100000001", MediaTransport.UDP)).get(10, TimeUnit.SECONDS));
        Gb28181Exception ge = assertInstanceOf(Gb28181Exception.class, e.getCause());
        assertEquals(404, ge.status());
        assertEquals(0, client.status("u1").invites());
    }

    @Test
    void inviteTimeoutThenLateAnswerIsReleased() throws Exception {
        startUpper(null);
        startClient(1);
        registered(Transport.UDP);
        CompletableFuture<CascadeAnswer> pending = new CompletableFuture<>();
        nextAnswer = pending;
        ExecutionException e = assertThrows(ExecutionException.class, () -> upper.invite(LOCAL, CHANNEL,
                new InviteRequest("10.0.0.9", 20000, "0100000001", MediaTransport.UDP)).get(10, TimeUnit.SECONDS));
        assertEquals(408, assertInstanceOf(Gb28181Exception.class, e.getCause()).status());
        // 上层晚了才准备好：要收到一次结束通知，好把推流停掉
        pending.complete(new CascadeAnswer("127.0.0.1", 30010, null));
        assertEquals("ended " + CHANNEL + " 应答超时", await(localEvents, "ended"));
    }

    @Test
    void mobilePositionSubscription() throws Exception {
        startUpper(null);
        startClient(5);
        registered(Transport.UDP);
        positions = Collections.singletonList(
                new PositionEntry(CHANNEL, LocalDateTime.of(2026, 12, 8, 10, 0), 113.95, 22.54, 36.5, 90, 10));
        upper.subscribeMobilePosition(LOCAL, 1, 60).get(5, TimeUnit.SECONDS);
        assertEquals("position " + CHANNEL + " 113.95 22.54", await(upperEvents, "position"));
        assertEquals(1, client.status("u1").subscriptions());
        upper.subscribeMobilePosition(LOCAL, 1, 0).get(5, TimeUnit.SECONDS);
        waitUntil(() -> client.status("u1").subscriptions() == 0);
    }

    @Test
    void largeCatalogPacketsOverUdp() throws Exception {
        startUpper(null);
        startClient(5);
        // 每包 20 条、带中文名和一串字段，一个 UDP 包远超 2048 字节
        for (int i = 1; i <= 30; i++) {
            catalog.add(CatalogEntry.of(String.format("340200000013100%05d", i), "粤B1234" + i + " 渣土车车队前方摄像头通道" + i)
                    .field("Manufacturer", "vehicle-hub").field("Model", "JT/T 1078").field("Owner", "Owner")
                    .field("CivilCode", "340200").field("Address", "广东省深圳市南山区科技园测试地址" + i)
                    .field("Parental", 0).field("ParentID", LOCAL).field("Status", "ON").info("PTZType", 3));
        }
        client.put(upstream(Transport.UDP).catalogPerPacket(20).build());
        await(upperEvents, "registered");
        Catalog c = upper.queryCatalog(LOCAL).get(10, TimeUnit.SECONDS);
        assertEquals(30, c.items.size());
        assertTrue(c.items.get(29).name.endsWith("通道30"), c.items.get(29).name);
    }

    // ---------------- 工具 ----------------

    private static String await(BlockingQueue<String> q, String prefix) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < until) {
            String e = q.poll(200, TimeUnit.MILLISECONDS);
            if (e != null && e.startsWith(prefix)) {
                return e;
            }
        }
        throw new AssertionError("等不到事件：" + prefix);
    }

    private static void waitUntil(BooleanSupplier c) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < until) {
            if (c.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("条件没有满足");
    }
}
