package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Activation;
import io.github.xiaowuiot.protocol.hj212.server.Hj212ActivationHandler;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2025 版联网激活：1001 上传硬件序号 → 9013 → 1002 设置 MN → 9011 / 9012（附录 C.2、C.3）
 */
class ActivationTest {

    static final String SN = "6970000000001ABCDEFG1234";
    static final String NEW_MN = "010000A8900016F000169DC0";

    private static List<Row> table(String t) {
        return AppendixFixtures.byTable("2025").get(t);
    }

    /**
     * 记下激活处理器收到的回调
     */
    static final class Recorder implements Hj212ActivationHandler {
        final List<Hj212Activation> info = new ArrayList<>();
        final List<String> activated = new ArrayList<>();
        final List<String> failed = new ArrayList<>();

        @Override
        public void onHardwareInfo(Hj212Activation activation) {
            info.add(activation);
        }

        @Override
        public void onActivated(Session session, Hj212Activation activation) {
            activated.add(session.getDeviceId() + "/" + activation.hardwareSn());
        }

        @Override
        public void onActivationFailed(Hj212Activation activation, Hj212CommandSender.Result result, Throwable error) {
            failed.add(activation.hardwareSn() + "/" + (result != null ? result.toString() : error.getClass().getSimpleName()));
        }
    }

    private static DialogHarness harness(Recorder r) {
        DialogHarness h = new DialogHarness();
        h.sender.setActivationHandler(r);
        h.sender.setQnGenerator(() -> "20240601085857223");
        return h;
    }

    @Test
    void fullFlowLikeAppendixC2C3() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        // 9013 和原文一样，MN 为空
        assertEquals(table("C.2").get(1).norm, h.readData());
        // 没有建会话
        assertEquals(0, h.sessions.size());
        assertEquals(1, r.info.size());
        Hj212Activation a = r.info.get(0);
        assertEquals(SN, a.hardwareSn());
        assertEquals("A800200A8C6D", a.cpuId());
        assertEquals(Arrays.asList("E86A643C7BBC", "A763742C1AE1"), a.macs());
        assertEquals(1, h.sender.pendingActivations().size());

        // 赋码：1002 从原连接发出，和原文一样
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(SN, NEW_MN);
        assertEquals(table("C.3").get(0).norm, h.readData());
        h.inject(table("C.3").get(1));
        assertNotNull(h.sessions.get(NEW_MN));
        h.inject(table("C.3").get(2));
        assertTrue(f.get().isSuccess());
        assertEquals(Arrays.asList(NEW_MN + "/" + SN), r.activated);
        assertTrue(h.sender.pendingActivations().isEmpty());
        assertTrue(h.received.isEmpty());

        // 激活后同一连接换成第三个 MN：照旧拦下
        h.inject("QN=20240601090000000;ST=32;CN=2011;PW=123456;MN=010000A8900016F000169DC9;Flag=8;CP=&&DataTime=20240601090000&&");
        assertTrue(h.received.isEmpty());
        assertNull(h.sessions.get("010000A8900016F000169DC9"));
        // 新 MN 的数据照常
        h.inject("QN=20240601090000001;ST=32;CN=2011;PW=123456;MN=" + NEW_MN + ";Flag=8;CP=&&DataTime=20240601090000&&");
        assertEquals(1, h.received.size());
    }

    /**
     * 两台没激活的数采仪同时在线：以前都以 "" 注册会话，后来的把先来的踢下线
     */
    @Test
    void twoUnactivatedDevicesDoNotKickEachOther() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        EmbeddedChannel second = DialogHarness.channel(h.handler);
        h.inject(table("C.2").get(0));
        String other = table("C.2").get(0).norm.replace(SN, "6970000000001ABCDEFG9999");
        second.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(other), StandardCharsets.UTF_8));
        assertTrue(h.ch.isActive());
        assertTrue(second.isActive());
        assertEquals(0, h.sessions.size());
        assertEquals(2, h.sender.pendingActivations().size());

        assertEquals(Hj212Commands.NOTIFY_ACK, h.read().getCn());
        assertEquals(Hj212Commands.NOTIFY_ACK, read(second).getCn());
        // 1002 只发给第二台
        h.sender.activate("6970000000001ABCDEFG9999", "010000A8900016F000169DC2");
        Hj212Packet set = read(second);
        assertEquals(Hj212Commands.SET_MN, set.getCn());
        assertEquals("010000A8900016F000169DC2", set.getMn());
        assertNull(h.ch.readOutbound());
    }

    private static Hj212Packet read(EmbeddedChannel ch) {
        ByteBuf b = ch.readOutbound();
        if (b == null) {
            return null;
        }
        String frame = b.toString(StandardCharsets.UTF_8);
        b.release();
        return Hj212Format.parse(frame.substring(6, frame.length() - 6));
    }

    @Test
    void repeated1001UpdatesSameRecord() {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        h.inject(table("C.2").get(0));
        assertEquals(table("C.2").get(1).norm, h.readData());
        assertEquals(table("C.2").get(1).norm, h.readData());
        assertEquals(2, r.info.size());
        assertEquals(1, h.sender.pendingActivations().size());
    }

    /**
     * 别的连接用新 MN 冒充回 9011 / 9012（QN 是时间戳，猜得到）：不算激活结果，真设备照常完成激活
     */
    @Test
    void forgedRepliesFromAnotherConnectionAreIgnored() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        h.readData();
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(SN, NEW_MN);
        h.readData();

        EmbeddedChannel other = DialogHarness.channel(h.handler);
        other.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(table("C.3").get(1).norm.replace("QnRtn=1", "QnRtn=2")),
                StandardCharsets.UTF_8));
        other.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(table("C.3").get(2).norm), StandardCharsets.UTF_8));
        assertFalse(f.isDone());
        assertTrue(r.activated.isEmpty());
        assertTrue(r.failed.isEmpty());

        h.inject(table("C.3").get(1));
        h.inject(table("C.3").get(2));
        assertTrue(f.get().isSuccess());
        assertEquals(Arrays.asList(NEW_MN + "/" + SN), r.activated);
        assertTrue(h.sessions.get(NEW_MN).getChannel() == h.ch);
    }

    /**
     * 同一个硬件序号出现在两条连接上：记录带连接标识和远端地址，按指定的那条记录激活，1002 只从那条连接发出
     */
    @Test
    void activateChosenRecord() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        EmbeddedChannel second = DialogHarness.channel(h.handler);
        h.inject(table("C.2").get(0));
        second.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(table("C.2").get(0).norm), StandardCharsets.UTF_8));
        h.readData();
        read(second);
        assertEquals(2, h.sender.pendingActivations().size());
        Hj212Activation chosen = h.sender.pendingActivations().stream()
                .filter(a -> a.connectionId().endsWith("@" + Integer.toHexString(System.identityHashCode(h.ch))))
                .findFirst().orElseThrow(AssertionError::new);
        assertNotNull(chosen.remoteAddress());
        assertEquals(2, h.sender.pendingActivations().stream().map(Hj212Activation::connectionId).distinct().count());

        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(chosen, NEW_MN);
        assertEquals(table("C.3").get(0).norm, h.readData());
        assertNull(second.readOutbound());
        h.inject(table("C.3").get(1));
        h.inject(table("C.3").get(2));
        assertTrue(f.get().isSuccess());
        // 另一条连接上的记录还在
        assertEquals(1, h.sender.pendingActivations().size());

        // 已经激活掉的记录再用一次：不发
        assertThrows(ExecutionException.class, () -> h.sender.activate(chosen, NEW_MN).get());
    }

    /**
     * 一条连接换着硬件序号一直发 1001：待激活表只留最近几条
     */
    @Test
    void pendingActivationsPerConnectionAreCapped() {
        DialogHarness h = harness(new Recorder());
        String last = null;
        for (int i = 0; i < 20; i++) {
            last = String.format("6970000000001ABCDEFG%04d", i);
            h.inject(table("C.2").get(0).norm.replace(SN, last));
            h.readData();
        }
        assertEquals(4, h.sender.pendingActivations().size());
        assertEquals(4, h.sender.activationCount());
        String newest = last;
        assertTrue(h.sender.pendingActivations().stream().anyMatch(a -> newest.equals(a.hardwareSn())));
        // 挤掉的是最老的：最后 4 条都在
        for (int i = 16; i < 20; i++) {
            String sn = String.format("6970000000001ABCDEFG%04d", i);
            assertTrue(h.sender.pendingActivations().stream().anyMatch(a -> sn.equals(a.hardwareSn())), sn);
        }
    }

    /**
     * 很多条连接各发几条 1001：全表有上限，满了新的不记、也不交给激活处理器；已有的照常更新；断开的连接让出名额
     */
    @Test
    void pendingActivationsTotalIsCapped() {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.sender.setMaxActivations(3);
        List<EmbeddedChannel> channels = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            EmbeddedChannel c = DialogHarness.channel(h.handler);
            channels.add(c);
            c.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(table("C.2").get(0).norm
                    .replace(SN, String.format("6970000000001ABCDEFG%04d", i))), StandardCharsets.UTF_8));
        }
        assertEquals(3, h.sender.pendingActivations().size());
        assertEquals(3, h.sender.activationCount());
        assertEquals(3, r.info.size());
        // 已经在表里的同一条连接、同一个硬件序号再发：照常更新、照常交出
        channels.get(0).writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(table("C.2").get(0).norm
                .replace(SN, "6970000000001ABCDEFG0000")), StandardCharsets.UTF_8));
        assertEquals(4, r.info.size());
        assertEquals(3, h.sender.activationCount());
        // 断开一条：让出名额，新的能记进来
        channels.get(1).close();
        assertEquals(2, h.sender.activationCount());
        channels.get(4).writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(table("C.2").get(0).norm
                .replace(SN, "6970000000001ABCDEFG0004")), StandardCharsets.UTF_8));
        assertEquals(3, h.sender.activationCount());
        assertTrue(h.sender.pendingActivations().stream()
                .anyMatch(a -> "6970000000001ABCDEFG0004".equals(a.hardwareSn())));
        channels.forEach(EmbeddedChannel::finishAndReleaseAll);
    }

    @Test
    void rejectedByDevice() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        h.readData();
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(SN, NEW_MN);
        h.readData();
        h.inject(table("C.3").get(1).norm.replace("QnRtn=1", "QnRtn=2"));
        assertFalse(f.get().isSuccess());
        assertEquals(1, r.failed.size());
        // 还在待激活表里，可以再试
        assertEquals(1, h.sender.pendingActivations().size());
    }

    @Test
    void execFailed() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        h.readData();
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(SN, NEW_MN);
        h.readData();
        h.inject(table("C.3").get(1));
        h.inject(table("C.3").get(2).norm.replace("ExeRtn=1", "ExeRtn=2"));
        assertFalse(f.get().isSuccess());
        assertEquals(1, r.failed.size());
        assertTrue(r.activated.isEmpty());
    }

    @Test
    void timeout() {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        h.readData();
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(SN, NEW_MN);
        for (int i = 0; i < 4; i++) {
            h.advance(10_000);
        }
        assertThrows(ExecutionException.class, f::get);
        assertEquals(Arrays.asList(SN + "/TimeoutException"), r.failed);
        // 超时后现场机再用新 MN 发数据，不再当激活放行：这条连接没有会话，按普通上线处理
        assertEquals(1, h.sender.pendingActivations().size());
    }

    /**
     * 连接上已经有会话（之前用旧 MN 上报过，设备被重置后又发了 MN 为空的 1001）：新 MN 回的 9011 / 9012 不被身份锁定拦下，
     * 旧会话下线、按新 MN 上线
     */
    @Test
    void activationOnConnectionWithExistingSession() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        String oldMn = "010000A8900016F000169DC1";
        h.online(oldMn, Hj212Packet.VERSION_2025, "32");
        assertNotNull(h.sessions.get(oldMn));
        h.inject(table("C.2").get(0));
        h.readData();
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(SN, NEW_MN);
        assertEquals(table("C.3").get(0).norm, h.readData());
        h.inject(table("C.3").get(1));
        h.inject(table("C.3").get(2));
        assertTrue(f.get().isSuccess());
        assertEquals(Arrays.asList(NEW_MN + "/" + SN), r.activated);
        assertNull(h.sessions.get(oldMn));
        assertTrue(h.sessions.get(NEW_MN).getChannel() == h.ch);
        // 激活之后照旧锁定身份：旧 MN 的数据不再收
        h.inject("QN=20240601090000000;ST=32;CN=2011;PW=123456;MN=" + oldMn + ";Flag=8;CP=&&DataTime=20240601090000&&");
        assertTrue(h.received.isEmpty());
    }

    /**
     * 没在赋码的连接上，换一个 MN 回 9011 照旧被身份锁定拦下
     */
    @Test
    void replyWithUnexpectedMnStillLocked() {
        DialogHarness h = harness(new Recorder());
        String oldMn = "010000A8900016F000169DC1";
        h.online(oldMn, Hj212Packet.VERSION_2025, "32");
        h.inject(table("C.3").get(1));
        assertNull(h.sessions.get(NEW_MN));
        assertNotNull(h.sessions.get(oldMn));
    }

    /**
     * 第一次赋码被现场机拒绝（已经用那个 MN 回了 9011）：为赋码建的会话撤掉；同一条连接再赋另一个 MN 能成功
     */
    @Test
    void retryWithAnotherMnAfterRejection() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        h.readData();
        String firstMn = "010000A8900016F000169DC7";
        CompletableFuture<Hj212CommandSender.Result> first = h.sender.activate(SN, firstMn);
        h.readData();
        h.inject(table("C.3").get(1).norm.replace(NEW_MN, firstMn).replace("QnRtn=1", "QnRtn=2"));
        assertFalse(first.get().isSuccess());
        assertNull(h.sessions.get(firstMn));
        assertEquals(0, h.sessions.size());

        CompletableFuture<Hj212CommandSender.Result> second = h.sender.activate(SN, NEW_MN);
        assertEquals(table("C.3").get(0).norm, h.readData());
        h.inject(table("C.3").get(1));
        h.inject(table("C.3").get(2));
        assertTrue(second.get().isSuccess());
        assertEquals(Arrays.asList(NEW_MN + "/" + SN), r.activated);
        assertTrue(h.sessions.get(NEW_MN).getChannel() == h.ch);
        assertNull(h.sessions.get(firstMn));
    }

    /**
     * 9011 准备执行、9012 执行失败：为赋码建的会话同样撤掉，之后再赋另一个 MN（会话换号）也能成功
     */
    @Test
    void execFailureRemovesTemporarySession() throws Exception {
        Recorder r = new Recorder();
        DialogHarness h = harness(r);
        h.inject(table("C.2").get(0));
        h.readData();
        String firstMn = "010000A8900016F000169DC7";
        CompletableFuture<Hj212CommandSender.Result> first = h.sender.activate(SN, firstMn);
        h.readData();
        h.inject(table("C.3").get(1).norm.replace(NEW_MN, firstMn));
        assertNotNull(h.sessions.get(firstMn));
        h.inject(table("C.3").get(2).norm.replace(NEW_MN, firstMn).replace("ExeRtn=1", "ExeRtn=2"));
        assertFalse(first.get().isSuccess());
        assertNull(h.sessions.get(firstMn));

        CompletableFuture<Hj212CommandSender.Result> second = h.sender.activate(SN, NEW_MN);
        h.readData();
        h.inject(table("C.3").get(1));
        h.inject(table("C.3").get(2));
        assertTrue(second.get().isSuccess());
        assertNotNull(h.sessions.get(NEW_MN));
    }

    @Test
    void unknownHardwareSn() {
        DialogHarness h = harness(new Recorder());
        assertThrows(ExecutionException.class, () -> h.sender.activate("NO_SUCH", NEW_MN).get());
    }

    /**
     * 没激活就上传数据：默认丢弃并不建会话；配成 DELIVER 时交给业务，记 UNACTIVATED_DATA
     */
    @Test
    void unactivatedData() {
        DialogHarness h = harness(new Recorder());
        String data = table("C.18").get(0).norm.replace("MN=" + NEW_MN, "MN=");
        h.inject(data);
        assertTrue(h.received.isEmpty());
        assertNull(h.ch.readOutbound());
        assertEquals(0, h.sessions.size());

        h.handler.setUnactivatedPolicy(Hj212Server.UnactivatedPolicy.DELIVER);
        h.inject(data);
        assertEquals(1, h.received.size());
        assertTrue(h.received.get(0).hasAnomaly(Hj212Anomaly.Type.UNACTIVATED_DATA));
        assertEquals(Hj212Commands.DATA_ACK, h.read().getCn());
        assertEquals(0, h.sessions.size());
    }

    /**
     * 心跳：回 9013，不建会话
     */
    @Test
    void unactivatedHeartbeat() {
        DialogHarness h = harness(new Recorder());
        h.inject(table("C.54").get(0).norm.replace("MN=" + NEW_MN, "MN="));
        assertEquals(table("C.54").get(1).norm.replace("MN=" + NEW_MN, "MN="), h.readData());
        assertEquals(0, h.sessions.size());
    }

    /**
     * 没配激活处理器：1001 照旧交给业务，会话是临时的（不进会话表），业务层可以自己调用 activate
     */
    @Test
    void withoutHandlerGoesToListener() throws Exception {
        List<Session> sessions = new ArrayList<>();
        DialogHarness h = new DialogHarness();
        Hj212Server.Handler handler = new Hj212Server.Handler(h.sessions, (mn, pw) -> true, (s, p) -> {
            sessions.add(s);
            return CompletableFuture.completedFuture(null);
        }, h.sender, false);
        EmbeddedChannel ch = DialogHarness.channel(handler);
        ch.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(table("C.2").get(0).norm), StandardCharsets.UTF_8));
        assertEquals(1, sessions.size());
        assertEquals("", sessions.get(0).getDeviceId());
        assertEquals(0, h.sessions.size());
        assertNotNull(ch.readOutbound());
        h.sender.setQnGenerator(() -> "20240601085857223");
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.activate(SN, NEW_MN);
        assertFalse(f.isDone());
        assertNotNull(ch.readOutbound());
    }

    /**
     * 已经有 MN 的数采仪每天上传硬件指纹（8.3 a）：当普通通知，回 9013、交给业务，不进待激活表
     */
    @Test
    void activatedDeviceDailyFingerprint() {
        DialogHarness h = harness(new Recorder());
        String data = table("C.2").get(0).norm.replace("MN=;", "MN=" + NEW_MN + ";");
        h.inject(data);
        assertEquals(Hj212Commands.NOTIFY_ACK, h.read().getCn());
        assertEquals(1, h.received.size());
        assertTrue(h.sender.pendingActivations().isEmpty());
        assertNotNull(h.sessions.get(NEW_MN));
    }
}
