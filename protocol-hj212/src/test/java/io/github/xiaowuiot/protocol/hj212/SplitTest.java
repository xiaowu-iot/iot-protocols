package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分包：按 MN + CN + PNUM + DataTime 归组（原文示例每包新 QN），默认逐包交出
 */
class SplitTest {

    private static List<Hj212Packet> parts(String version, String table, int... seqs) {
        List<Hj212Packet> out = new ArrayList<>();
        for (int s : seqs) {
            out.add(Hj212Format.parse(LenientParseTest.row(version, table, s).norm));
        }
        return out;
    }

    /**
     * 两版附录 C 的分包示例：QN 不同，按 DataTime 归到同一组，逐包交出，收齐后回调
     */
    @Test
    void appendixSplitExamplesGroupByDataTime() {
        Object[][] cases = {{"2017", "C.49", new int[]{3, 4}}, {"2017", "C.50", new int[]{3, 5}},
                {"2025", "C.57", new int[]{3, 4}}, {"2025", "C.58", new int[]{3, 5}}};
        for (Object[] c : cases) {
            List<Hj212Packet> ps = parts((String) c[0], (String) c[1], (int[]) c[2]);
            assertNotEquals(ps.get(0).getQn(), ps.get(1).getQn());
            Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
            List<String> complete = new ArrayList<>();
            a.setListener(new Hj212Split.GroupListener() {
                @Override
                public void onComplete(String key, List<Hj212Packet> parts) {
                    complete.add(key + "#" + parts.size());
                }
            });
            assertSame(ps.get(0), a.offer(ps.get(0)).get(0));
            assertEquals(1, a.pending());
            assertSame(ps.get(1), a.offer(ps.get(1)).get(0));
            assertEquals(0, a.pending());
            String key = ps.get(0).getMn() + "/2061/2/" + (c[0].equals("2017") ? "20160801080000" : "20240601080000");
            assertEquals(Collections.singletonList(key + "#2"), complete);
            assertEquals(key, ps.get(1).getSplitGroup().key());
            assertEquals(Integer.valueOf(2), ps.get(1).getSplitGroup().pno());
        }
    }

    /**
     * 合并方式：2017 C.49 两包 QN 不同也能合并（以前按 QN 归组永远凑不齐）
     */
    @Test
    void mergeMode() {
        List<Hj212Packet> ps = parts("2017", "C.49", 3, 4);
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000);
        assertNull(a.add(ps.get(0)));
        Hj212Packet merged = a.add(ps.get(1));
        assertEquals(new HashSet<>(Arrays.asList("w00000", "w01001", "w01018")), merged.getFactors().keySet());
        assertFalse(merged.isSplit());
        assertEquals("20160801080000", merged.getParam("DataTime"));
        // 0.1 版接口：2025 版的分包原样返回
        Hj212Packet p2025 = parts("2025", "C.57", 3).get(0);
        assertSame(p2025, new Hj212Split.Assembler(60_000).add(p2025));
        // offer 的 MERGE 对 2025 版也合并
        Hj212Split.Assembler m = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.MERGE);
        List<Hj212Packet> ps25 = parts("2025", "C.58", 3, 5);
        assertTrue(m.offer(ps25.get(0)).isEmpty());
        assertEquals(3, m.offer(ps25.get(1)).get(0).getFactors().size());
    }

    @Test
    void timeoutReportsMissingParts() {
        AtomicLong now = new AtomicLong(1_000);
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
        a.setClock(now::get);
        List<String> timeouts = new ArrayList<>();
        a.setListener(new Hj212Split.GroupListener() {
            @Override
            public void onTimeout(String key, int pnum, Set<Integer> missingPnos) {
                timeouts.add(pnum + ":" + missingPnos);
            }
        });
        Hj212Packet p1 = parts("2025", "C.58", 3).get(0).setPnum(3);
        a.offer(p1);
        now.addAndGet(30_000);
        a.sweep();
        assertTrue(timeouts.isEmpty());
        now.addAndGet(31_000);
        a.sweep();
        assertEquals(Collections.singletonList("3:[2, 3]"), timeouts);
        assertEquals(0, a.pending());
    }

    /**
     * 现场机没收到 9014 会重发同一包：同一个 PNO 只算一次，不会提前判收齐
     */
    @Test
    void duplicatePnoCountedOnce() {
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.MERGE);
        Hj212Packet p1 = parts("2025", "C.58", 3).get(0).setPnum(3);
        Hj212Packet p1again = parts("2025", "C.58", 3).get(0).setPnum(3);
        assertTrue(a.offer(p1).isEmpty());
        assertTrue(a.offer(p1again).isEmpty());
        assertEquals(1, a.pending());
    }

    @Test
    void withoutDataTimeFallsBackToQn() {
        Hj212Packet p = new Hj212Packet().setQn("1").setSt("32").setCn("3020").setPw("1").setMn("M").setFlag(11)
                .setPnum(2).setPno(1).putFactor("i13004", "Info", "168.0");
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
        a.offer(p);
        assertEquals("M/3020/2/QN:1", p.getSplitGroup().key());
        assertTrue(p.hasAnomaly(Hj212Anomaly.Type.SPLIT_WITHOUT_DATATIME));
    }

    private static Hj212Packet part(String mn, String dataTime, int pnum, int pno, int padding) {
        StringBuilder v = new StringBuilder();
        for (int i = 0; i < padding; i++) {
            v.append('9');
        }
        return new Hj212Packet().setQn("20240601080000" + String.format("%03d", pno)).setSt("32").setCn("2061")
                .setPw("1").setMn(mn).setFlag(11).setPnum(pnum).setPno(pno).putParam("DataTime", dataTime)
                .putFactor("w0" + pno, "Avg", v.toString());
    }

    /**
     * 逐包交出、监听器只要"收齐没有"：组包器只记包号，不留报文
     */
    @Test
    void passThroughKeepsOnlyPartNumbers() {
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
        List<String> completed = new ArrayList<>();
        a.setListener(new Hj212Split.GroupListener() {
            @Override
            public void onCompleted(String key, int pnum) {
                completed.add(key + "#" + pnum);
            }
        });
        for (int g = 0; g < 100; g++) {
            a.offer(part("MN" + g, "20240601080000", 3, 1, 5000));
            a.offer(part("MN" + g, "20240601080000", 3, 2, 5000));
        }
        assertEquals(100, a.pending());
        assertEquals(0, a.bytes());
        a.offer(part("MN0", "20240601080000", 3, 2, 5000));
        assertTrue(completed.isEmpty());
        a.offer(part("MN0", "20240601080000", 3, 3, 5000));
        assertEquals(Collections.singletonList("MN0/2061/3/20240601080000#3"), completed);
        assertEquals(99, a.pending());
    }

    /**
     * 监听器要各包（覆盖了旧回调）时照旧留报文、收齐交出，两个回调都有
     */
    @Test
    void passThroughKeepsPartsWhenListenerWantsThem() {
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
        List<String> events = new ArrayList<>();
        a.setListener(new Hj212Split.GroupListener() {
            @Override
            public void onComplete(String key, List<Hj212Packet> parts) {
                events.add("parts:" + parts.size());
            }

            @Override
            public void onCompleted(String key, int pnum) {
                events.add("done:" + pnum);
            }
        });
        a.offer(part("M", "20240601080000", 2, 1, 10));
        assertTrue(a.bytes() > 0);
        a.offer(part("M", "20240601080000", 2, 2, 10));
        assertEquals(Arrays.asList("parts:2", "done:2"), events);
        assertEquals(0, a.bytes());
    }

    /**
     * 留在内存里的报文超过字节上限：最老的组按超时处理（缺的包号报出来），计数
     */
    @Test
    void byteLimitEvictsOldestGroup() {
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.MERGE);
        List<String> timeouts = new ArrayList<>();
        a.setListener(new Hj212Split.GroupListener() {
            @Override
            public void onTimeout(String key, int pnum, Set<Integer> missingPnos) {
                timeouts.add(key + ":" + missingPnos);
            }
        });
        long one = Hj212Split.Assembler.sizeOf(part("A", "20240601080000", 3, 1, 4000));
        a.setMaxBytes(one * 3 + one / 2);
        a.offer(part("A", "20240601080000", 3, 1, 4000));
        a.offer(part("B", "20240601080000", 3, 1, 4000));
        a.offer(part("C", "20240601080000", 3, 1, 4000));
        assertTrue(timeouts.isEmpty());
        a.offer(part("C", "20240601080000", 3, 2, 4000));
        assertEquals(Collections.singletonList("A/2061/3/20240601080000:[2, 3]"), timeouts);
        assertEquals(1, a.evicted());
        assertEquals(2, a.pending());
        assertTrue(a.bytes() <= one * 3 + one / 2);
    }

    /**
     * 一台设备最多同时拼 8 组：第 9 组挤掉它自己最老的一组，别的设备不受影响
     */
    @Test
    void perDeviceGroupLimit() {
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
        List<String> timeouts = new ArrayList<>();
        a.setListener(new Hj212Split.GroupListener() {
            @Override
            public void onTimeout(String key, int pnum, Set<Integer> missingPnos) {
                timeouts.add(key);
            }
        });
        a.offer(part("OTHER", "20240601075900", 2, 1, 1));
        for (int i = 0; i < 9; i++) {
            a.offer(part("M", "202406010800" + String.format("%02d", i), 2, 1, 1));
        }
        assertEquals(Collections.singletonList("M/2061/2/20240601080000"), timeouts);
        assertEquals(9, a.pending());
        assertEquals(1, a.evicted());
    }

    /**
     * 超时清理按创建先后从队头看，遇到没超时的就停；先超时的先回调
     */
    @Test
    void sweepStopsAtFirstFreshGroup() {
        AtomicLong now = new AtomicLong(0);
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.PASS_THROUGH);
        a.setClock(now::get);
        List<String> timeouts = new ArrayList<>();
        a.setListener(new Hj212Split.GroupListener() {
            @Override
            public void onTimeout(String key, int pnum, Set<Integer> missingPnos) {
                timeouts.add(key.split("/")[0]);
            }
        });
        a.offer(part("A", "20240601080000", 2, 1, 1));
        now.set(20_000);
        a.offer(part("B", "20240601080000", 2, 1, 1));
        now.set(40_000);
        a.offer(part("C", "20240601080000", 2, 1, 1));
        now.set(70_000);
        a.sweep();
        assertEquals(Collections.singletonList("A"), timeouts);
        now.set(90_001);
        a.sweep();
        assertEquals(Arrays.asList("A", "B"), timeouts);
        assertEquals(1, a.pending());
        assertEquals(0, a.evicted());
    }

    /**
     * 平台默认逐包交给业务处理，每包单独回 9014（2017 C.50 以前要凑齐才交）
     */
    @Test
    void serverPassesPartsThrough() {
        List<Hj212Packet> received = new ArrayList<>();
        SessionManager sessions = new SessionManager();
        Hj212Server.Handler handler = new Hj212Server.Handler(sessions, (mn, pw) -> true, (s, p) -> {
            received.add(p);
            return CompletableFuture.completedFuture(null);
        }, new Hj212CommandSender(sessions), false);
        EmbeddedChannel ch = AckMatrixTest.channel(handler);
        List<Row> c50 = AppendixFixtures.byTable("2017").get("C.50");
        ch.writeInbound(AckMatrixTest.frame(c50.get(2).norm));
        assertEquals(1, received.size());
        assertEquals("20160801085857534", AckMatrixTest.read(ch).getQn());
        ch.writeInbound(AckMatrixTest.frame(c50.get(4).norm));
        assertEquals(2, received.size());
        assertEquals("20160801085857535", AckMatrixTest.read(ch).getQn());
        assertNull(ch.readOutbound());

        // 合并方式：收齐才交出一包，9014 照样逐包回
        received.clear();
        handler.setSplitMode(Hj212Split.SplitMode.MERGE, null);
        ch.writeInbound(AckMatrixTest.frame(c50.get(2).norm));
        assertTrue(received.isEmpty());
        ch.writeInbound(AckMatrixTest.frame(c50.get(4).norm));
        assertEquals(1, received.size());
        assertEquals(3, received.get(0).getFactors().size());
        assertEquals("20160801085857534", AckMatrixTest.read(ch).getQn());
        assertEquals("20160801085857535", AckMatrixTest.read(ch).getQn());
    }

    /**
     * 服务端定时清理：缺包之后设备不再发分包，也能按时收到超时回调
     */
    @Test
    void serverSweepsTimedOutGroups() throws Exception {
        int port;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            port = s.getLocalPort();
        }
        java.util.concurrent.CountDownLatch timedOut = new java.util.concurrent.CountDownLatch(1);
        List<String> missing = new java.util.concurrent.CopyOnWriteArrayList<>();
        Hj212Server server = Hj212Server.builder().port(port).splitTimeout(200).splitSweepInterval(50)
                .splitListener(new Hj212Split.GroupListener() {
                    @Override
                    public void onTimeout(String key, int pnum, Set<Integer> missingPnos) {
                        missing.add(pnum + ":" + missingPnos);
                        timedOut.countDown();
                    }
                }).build();
        server.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", port)) {
            String part = LenientParseTest.row("2025", "C.57", 3).norm;
            socket.getOutputStream().write(Hj212Format.frame(part).getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            assertTrue(timedOut.await(5, java.util.concurrent.TimeUnit.SECONDS), "没有收到超时回调");
            assertEquals(Collections.singletonList("2:[2]"), missing);
        } finally {
            server.stop();
        }
    }

    // ===== 发送侧分包 =====

    private static Hj212Packet big(int factors, String value) {
        Hj212Packet p = new Hj212Packet().setQn("20240601085857223").setSt("31").setCn("2061").setPw("123456")
                .setMn("010000A8900016F000169DC0").setFlag(9).putParam("DataTime", "20240601080000");
        for (int i = 0; i < factors; i++) {
            String code = String.format("a99%03d", i);
            p.putFactor(code, "Min", value).putFactor(code, "Avg", value).putFactor(code, "Max", value).putFactor(code, "Flag", "N");
        }
        return p;
    }

    @Test
    void splitWithNewQnPerPart() {
        Hj212Packet p = big(40, "12.345");
        AtomicLong qn = new AtomicLong(20240601085857534L);
        List<Hj212Packet> parts = Hj212Split.split(p, Hj212Split.SplitOptions.standard()
                .qnSupplier(() -> String.valueOf(qn.getAndIncrement())));
        assertTrue(parts.size() > 1);
        Set<String> qns = new HashSet<>();
        int factors = 0;
        for (Hj212Packet part : parts) {
            String data = Hj212Format.format(part);
            assertTrue(data.getBytes(StandardCharsets.UTF_8).length <= 1024);
            assertTrue(data.substring(data.indexOf("CP=&&")).getBytes(StandardCharsets.UTF_8).length <= 950);
            assertTrue(part.isSplit());
            assertEquals("20240601080000", part.getParam("DataTime"));
            assertTrue(Hj212Format.parse(data).getAnomalies().isEmpty());
            qns.add(part.getQn());
            factors += part.getFactors().size();
        }
        assertEquals(parts.size(), qns.size());
        assertEquals(40, factors);
        assertEquals("20240601085857534", parts.get(0).getQn());

        // 第一包沿用原 QN
        List<Hj212Packet> keep = Hj212Split.split(p, Hj212Split.SplitOptions.standard().firstPartKeepsQn(true)
                .qnSupplier(() -> String.valueOf(qn.getAndIncrement())));
        assertEquals("20240601085857223", keep.get(0).getQn());
        assertNotEquals("20240601085857223", keep.get(1).getQn());

        // 收的一方照样能按 DataTime 拼回来
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000, Hj212Split.SplitMode.MERGE);
        Hj212Packet merged = null;
        for (Hj212Packet part : parts) {
            List<Hj212Packet> r = a.offer(Hj212Format.parse(Hj212Format.format(part)));
            merged = r.isEmpty() ? null : r.get(0);
        }
        assertEquals(p.getFactors(), merged.getFactors());
    }

    @Test
    void smallPacketNotSplit() {
        Hj212Packet p = big(3, "1.0");
        List<Hj212Packet> parts = Hj212Split.split(p, Hj212Split.SplitOptions.standard());
        assertEquals(1, parts.size());
        assertSame(p, parts.get(0));
        assertFalse(p.isSplit());
    }

    /**
     * 包数到两位数时 PNUM、PNO 按两位估长
     */
    @Test
    void twoDigitPartNumbers() {
        Hj212Packet p = big(60, "12.345");
        List<Hj212Packet> parts = Hj212Split.split(p, Hj212Split.SplitOptions.standard().maxDataLength(400));
        assertTrue(parts.size() >= 10, "分了 " + parts.size() + " 包");
        for (Hj212Packet part : parts) {
            assertTrue(Hj212Format.format(part).getBytes(StandardCharsets.UTF_8).length <= 400);
            assertEquals(Integer.valueOf(parts.size()), part.getPnum());
        }
        assertEquals(Integer.valueOf(parts.size()), parts.get(parts.size() - 1).getPno());
    }

    @Test
    void cpLimitAppliesSeparately() {
        Hj212Packet p = big(30, "12.345");
        List<Hj212Packet> parts = Hj212Split.split(p, Hj212Split.SplitOptions.standard().maxDataLength(9999).maxCpLength(300));
        assertTrue(parts.size() > 1);
        for (Hj212Packet part : parts) {
            String data = Hj212Format.format(part);
            assertTrue(data.substring(data.indexOf("CP=&&")).length() <= 300);
        }
    }

    @Test
    void singleGroupTooBigThrows() {
        Hj212Packet p = big(1, "1.0");
        StringBuilder v = new StringBuilder();
        for (int i = 0; i < 1100; i++) {
            v.append('9');
        }
        p.putFactor("a99999", "Avg", v.toString());
        assertThrows(IllegalArgumentException.class, () -> Hj212Split.split(p, Hj212Split.SplitOptions.standard()));
        // 旧方法照样放行超长的包
        List<Hj212Packet> legacy = legacySplit(p, 1024);
        assertTrue(legacy.size() > 1);
    }

    @Test
    void refillOnEveryPart() {
        Hj212Packet p = big(40, "12.345").setRefill(true);
        for (Hj212Packet part : Hj212Split.split(p, Hj212Split.SplitOptions.standard())) {
            assertTrue(part.isRefill());
            assertTrue(Hj212Format.format(part).contains(";RF=1;CP=&&"));
        }
    }

    /**
     * 长度按 UTF-8 字节：汉字一个算 3 字节
     */
    @Test
    void chineseCountedInBytes() {
        Hj212Packet p = new Hj212Packet().setQn("20240601085857223").setSt("32").setCn("3020").setPw("123456")
                .setMn("010000A8900016F000169DC0").setFlag(9).putParam("DataTime", "20240601080000").putParam("PolId", "w01018");
        for (int i = 0; i < 30; i++) {
            p.putFactor(String.format("i11%03d", i), "Info", "//清洗管路完成，更换试剂//");
        }
        String all = Hj212Format.format(p);
        assertTrue(all.length() < 1024 && all.getBytes(StandardCharsets.UTF_8).length > 1024);
        List<Hj212Packet> parts = Hj212Split.split(p, Hj212Split.SplitOptions.standard());
        assertTrue(parts.size() > 1);
        for (Hj212Packet part : parts) {
            assertTrue(Hj212Format.format(part).getBytes(StandardCharsets.UTF_8).length <= 1024);
        }
    }

    /**
     * 旧方法：各包共用原 QN
     */
    @Test
    void legacySplitSharesQn() {
        List<Hj212Packet> parts = legacySplit(big(40, "12.345"), 1024);
        assertTrue(parts.size() > 1);
        for (Hj212Packet part : parts) {
            assertEquals("20240601085857223", part.getQn());
        }
    }

    @SuppressWarnings("deprecation")
    private static List<Hj212Packet> legacySplit(Hj212Packet p, int max) {
        return Hj212Split.split(p, max);
    }
}
