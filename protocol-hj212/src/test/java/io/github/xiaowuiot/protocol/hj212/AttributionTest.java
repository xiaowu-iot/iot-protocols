package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回包归属：新 QN 的回包按设备、命令和时间段归到请求上，全版本适用
 */
class AttributionTest {

    static final String MN = "010000A8900016F000169DC0";

    private static List<Row> table(String version, String table) {
        return AppendixFixtures.byTable(version).get(table);
    }

    /**
     * 附录 C 里平台提取数据、现场机用新 QN 回包的表
     */
    static List<String> extractionTables() {
        List<String> out = new ArrayList<>();
        for (String t : new String[]{"C.24", "C.25", "C.26", "C.27", "C.29", "C.39", "C.40", "C.48", "C.50",
                "C.55", "C.56", "C.57", "C.58"}) {
            out.add("2025 " + t);
        }
        for (String t : new String[]{"C.20", "C.21", "C.22", "C.23", "C.41", "C.47", "C.48", "C.49", "C.50"}) {
            out.add("2017 " + t);
        }
        return out;
    }

    /**
     * 原文对话照着走一遍：每一条数据都归到请求上、标成 requested，平台发出的请求和原文一致，最后执行成功
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("extractionTables")
    void newQnRepliesInRangeAreAttributed(String name) throws Exception {
        String[] vt = name.split(" ");
        List<Row> rows = table(vt[0], vt[1]);
        DialogHarness h = new DialogHarness().online(rows.get(0));
        CompletableFuture<Hj212CommandSender.Result> f = h.request(rows.get(0), 60);
        Hj212Packet sent = h.read();
        assertEquals(rows.get(0).header("QN"), sent.getQn());
        if (!rows.get(0).anomalies.contains("COMMA_BETWEEN_ITEMS")) {
            assertEquals(rows.get(0).norm, Hj212Format.format(sent, Hj212Format.FormatStyle.ORDERED));
        }
        int data = 0;
        for (Row r : rows.subList(1, rows.size())) {
            if (!r.fromDevice()) {
                continue;
            }
            h.inject(r);
            String cn = r.header("CN");
            if (!cn.startsWith("90")) {
                data++;
            }
            while (h.read() != null) {
                // 9014 由 AckMatrixTest 核对，这里只关心归属
            }
        }
        Hj212CommandSender.Result result = f.get();
        assertTrue(result.isSuccess(), result.toString());
        assertEquals(data, result.data.size());
        assertEquals(data, h.received.size());
        for (Hj212Packet p : h.received) {
            assertTrue(p.isRequested());
        }
    }

    /**
     * 同 QN 的单条响应（2025 C.4 提取现场机时间）：进 Result，不交给业务处理
     */
    @Test
    void sameQnParameterResponse() throws Exception {
        List<Row> rows = table("2025", "C.4");
        DialogHarness h = new DialogHarness().online(rows.get(0));
        CompletableFuture<Hj212CommandSender.Result> f = h.request(rows.get(0), 10);
        assertEquals(rows.get(0).norm, h.readData());
        for (Row r : rows.subList(1, rows.size())) {
            h.inject(r);
        }
        Hj212CommandSender.Result result = f.get();
        assertTrue(result.isSuccess());
        assertEquals("20240601085857", result.data.get(0).getParam("SystemTime"));
        assertTrue(h.received.isEmpty());
    }

    /**
     * 3020：2025 C.52 同 QN 的参数、2017 C.45 同 QN
     */
    @Test
    void infoSameQn() throws Exception {
        for (String[] t : new String[][]{{"2025", "C.52"}, {"2017", "C.45"}}) {
            List<Row> rows = table(t[0], t[1]);
            DialogHarness h = new DialogHarness().online(rows.get(0));
            CompletableFuture<Hj212CommandSender.Result> f = h.request(rows.get(0), 10);
            h.read();
            for (Row r : rows.subList(1, rows.size())) {
                h.inject(r);
            }
            assertEquals(1, f.get().data.size());
            assertEquals("168.0", f.get().data.get(0).getFactors().get("i13004").get("Info"));
            assertTrue(h.received.get(0).isRequested());
        }
    }

    /**
     * 2025 C.39：提取用电历史期间，同一个 CN 的实时上传（DataTime 是当前时间）不能被当成提取的数据，否则不触发报警
     */
    @Test
    void realtimeUploadDuringHistoryExtractionNotAttributed() throws Exception {
        List<Row> rows = table("2025", "C.39");
        DialogHarness h = new DialogHarness().online(rows.get(0));
        CompletableFuture<Hj212CommandSender.Result> f = h.request(rows.get(0), 60);
        assertEquals(rows.get(0).norm, h.readData());
        h.inject(rows.get(1));
        h.inject(rows.get(2));
        // 现场机照常上传一条当前的实时数据（2025 C.37 的用电实时数据，换成自己的 QN、当前时间）
        h.inject(table("2025", "C.37").get(0).norm.replace("QN=20240601085857223", "QN=20240601085900001")
                .replace("DataTime=20240601084500", "DataTime=20240601085900"));
        h.inject(rows.get(3));
        assertTrue(f.get().isSuccess());
        assertEquals(1, f.get().data.size());
        assertEquals(2, h.received.size());
        assertTrue(h.received.get(0).isRequested());
        assertFalse(h.received.get(1).isRequested());
    }

    /**
     * 2025 C.14：取实时数据（不带时间段）回 9011 之后、9012 之前的实时上传，不归到请求上
     */
    @Test
    void realtimeAfterStartRequestNotAttributed() throws Exception {
        List<Row> rows = table("2025", "C.14");
        DialogHarness h = new DialogHarness().online(rows.get(0));
        CompletableFuture<Hj212CommandSender.Result> f = h.request(rows.get(0), 60);
        assertEquals(rows.get(0).norm, h.readData());
        h.inject(rows.get(1));
        // 附录 C 的示例 QN 都一样，实时上传换成自己的 QN
        h.inject(table("2025", "C.18").get(0).norm.replace("QN=20240601085857223", "QN=20240601085900001"));
        h.inject(rows.get(2));
        assertTrue(f.get().isSuccess());
        assertTrue(f.get().data.isEmpty());
        assertEquals(1, h.received.size());
        assertFalse(h.received.get(0).isRequested());
    }

    /**
     * 2025 C.60：回包的 DataTime（20240214120000）不在请求时段内。默认不归属，数据照样交给业务；宽松方式归属并记异常
     */
    @Test
    void dataTimeOutOfRange() throws Exception {
        List<Row> rows = table("2025", "C.60");
        DialogHarness strict = new DialogHarness().online(rows.get(0));
        CompletableFuture<Hj212CommandSender.Result> f = strict.request(rows.get(0), 60);
        strict.read();
        for (Row r : rows.subList(1, rows.size())) {
            if (r.fromDevice()) {
                strict.inject(r);
            }
        }
        assertTrue(f.get().isSuccess());
        assertTrue(f.get().data.isEmpty());
        assertEquals(1, strict.received.size());
        assertFalse(strict.received.get(0).isRequested());

        DialogHarness lenient = new DialogHarness().online(rows.get(0));
        lenient.sender.setAttributionPolicy(Hj212CommandSender.AttributionPolicy.LENIENT);
        f = lenient.request(rows.get(0), 60);
        lenient.read();
        for (Row r : rows.subList(1, rows.size())) {
            if (r.fromDevice()) {
                lenient.inject(r);
            }
        }
        assertEquals(1, f.get().data.size());
        assertTrue(lenient.received.get(0).isRequested());
        assertTrue(lenient.received.get(0).hasAnomaly(Hj212Anomaly.Type.DATATIME_OUT_OF_RANGE));
    }

    /**
     * 2017 C.43：原文 9011 的 QN 印成了 20101110010101001（笔误），归不到请求上；
     * 后面同 QN 的数据和 9012 照常归属，但没有收到 9011，结果不算成功。只有错 QN 的 9011 时，请求按重发次数用完超时
     */
    @Test
    void wrongQnRequestAck2017C43() throws Exception {
        List<Row> rows = table("2017", "C.43");
        DialogHarness h = new DialogHarness().online(rows.get(0));
        CompletableFuture<Hj212CommandSender.Result> f = h.request(rows.get(0), 60);
        h.read();
        Hj212Packet wrongAck = Hj212Format.parse(rows.get(1).norm);
        assertFalse(h.sender.onPacket(wrongAck));
        for (Row r : rows.subList(2, rows.size())) {
            h.inject(r);
        }
        Hj212CommandSender.Result r = f.get();
        assertFalse(r.isSuccess());
        assertEquals(0, r.qnRtn);
        assertEquals(1, r.data.size());

        DialogHarness only = new DialogHarness().online(rows.get(0));
        only.sender.setRetry(10, 3);
        CompletableFuture<Hj212CommandSender.Result> g = only.request(rows.get(0), 60);
        only.inject(rows.get(1));
        for (int i = 0; i < 4; i++) {
            only.advance(10_000);
        }
        ExecutionException e = assertThrows(ExecutionException.class, g::get);
        assertTrue(e.getCause() instanceof TimeoutException);
        assertEquals(4, g.isDone() ? countSent(only) : -1);
    }

    private static int countSent(DialogHarness h) {
        int n = 0;
        while (h.read() != null) {
            n++;
        }
        return n;
    }

    /**
     * 同一台设备同时有两个提取请求：按 DataTime 落在哪个时段归属，都包含时取 QN 最新的
     */
    @Test
    void concurrentRequestsPickedByRange() throws Exception {
        DialogHarness h = new DialogHarness().online(MN, Hj212Packet.VERSION_2025, "32");
        CompletableFuture<Hj212CommandSender.Result> morning = h.sender.send(Hj212Request.of(MN, "2061").qn("20240601085857100")
                .param("BeginTime", "20240601060000").param("EndTime", "20240601080000"));
        CompletableFuture<Hj212CommandSender.Result> evening = h.sender.send(Hj212Request.of(MN, "2061").qn("20240601085857200")
                .param("BeginTime", "20240601070000").param("EndTime", "20240601200000"));
        h.inject("QN=20240601085857100;ST=91;CN=9011;PW=123456;MN=" + MN + ";Flag=8;CP=&&QnRtn=1&&");
        h.inject("QN=20240601085857200;ST=91;CN=9011;PW=123456;MN=" + MN + ";Flag=8;CP=&&QnRtn=1&&");
        h.inject(hour("20240601085857301", "20240601060000"));
        h.inject(hour("20240601085857302", "20240601073000"));
        h.inject(hour("20240601085857303", "20240601150000"));
        h.inject("QN=20240601085857100;ST=91;CN=9012;PW=123456;MN=" + MN + ";Flag=8;CP=&&ExeRtn=1&&");
        h.inject("QN=20240601085857200;ST=91;CN=9012;PW=123456;MN=" + MN + ";Flag=8;CP=&&ExeRtn=1&&");
        assertEquals(1, morning.get().data.size());
        assertEquals("20240601060000", morning.get().data.get(0).getParam("DataTime"));
        assertEquals(2, evening.get().data.size());
    }

    private static String hour(String qn, String dataTime) {
        return "QN=" + qn + ";ST=32;CN=2061;PW=123456;MN=" + MN + ";Flag=8;CP=&&DataTime=" + dataTime
                + ";w01018-Avg=40.1,w01018-Flag=N&&";
    }

    /**
     * 执行超时从最近一次收到回包起算：数据源源不断地来，就一直等下去
     */
    @Test
    void execTimeoutExtendedByData() throws Exception {
        DialogHarness h = new DialogHarness().online(MN, Hj212Packet.VERSION_2025, "32");
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.send(Hj212Request.of(MN, "2051").qn("20240601085857223")
                .param("BeginTime", "20240601000000").param("EndTime", "20240601235900").execTimeoutSeconds(5));
        h.inject("QN=20240601085857223;ST=91;CN=9011;PW=123456;MN=" + MN + ";Flag=8;CP=&&QnRtn=1&&");
        for (int m = 0; m < 10; m++) {
            h.advance(4_000);
            assertFalse(f.isDone(), "第 " + m + " 包之前超时了");
            h.inject("QN=2024060108585730" + m + ";ST=32;CN=2051;PW=123456;MN=" + MN + ";Flag=8;CP=&&DataTime=202406010"
                    + m + "0000;w01018-Avg=40.1&&");
        }
        h.advance(4_000);
        assertFalse(f.isDone());
        h.advance(1_500);
        ExecutionException e = assertThrows(ExecutionException.class, f::get);
        assertTrue(e.getCause() instanceof TimeoutException);
        assertEquals(10, h.received.size());
    }

    /**
     * 默认按表 1 的 10 秒、3 次重发；1000 设置成功后，这台设备按新值
     */
    @Test
    void retryDefaultsAndPerDevice() throws Exception {
        DialogHarness h = new DialogHarness().online(MN, Hj212Packet.VERSION_2025, "32");
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.send(Hj212Request.of(MN, "1011").qn("20240601085857001"));
        assertTrue(h.read() != null);
        h.advance(9_000);
        assertNull(h.read());
        h.advance(1_000);
        assertTrue(h.read() != null);
        h.advance(10_000);
        h.advance(10_000);
        h.advance(10_000);
        assertTrue(f.isCompletedExceptionally());
        assertEquals(2, countSent(h));

        // 下发 1000 设置 30 秒 5 次（NB-IoT），成功后这台设备按新值重发
        List<Row> c1 = table("2025", "C.1");
        CompletableFuture<Hj212CommandSender.Result> set = h.sender.send(Hj212Request.of(MN, "1000").qn(c1.get(0).header("QN"))
                .param("OverTime", "30").param("ReCount", "5"));
        h.read();
        h.inject(c1.get(1));
        h.inject(c1.get(2));
        assertTrue(set.get().isSuccess());
        CompletableFuture<Hj212CommandSender.Result> g = h.sender.send(Hj212Request.of(MN, "1011").qn("20240601085857002"));
        h.read();
        h.advance(10_000);
        assertNull(h.read());
        h.advance(20_000);
        assertTrue(h.read() != null);
        assertFalse(g.isDone());
    }

    /**
     * 2025 C.6 → C.5：仪表请求校时（带 PolId），平台下发的 1012 也带同一个 PolId，和原文逐字符相同
     */
    @Test
    void timeCalibrationKeepsPolId() {
        DialogHarness h = new DialogHarness(true);
        h.online(MN, Hj212Packet.VERSION_2025, "32");
        h.sender.setQnGenerator(() -> "20240601085857223");
        h.inject(table("2025", "C.6").get(0));
        assertEquals(table("2025", "C.6").get(1).norm, h.readData());
        assertEquals(table("2025", "C.5").get(0).norm, h.readData());
    }

    /**
     * 指定 ST（2025 C.39 用电历史用 ST=44），不跟着最近一次上报的 ST 走
     */
    @Test
    void requestWithExplicitSt() {
        DialogHarness h = new DialogHarness().online(MN, Hj212Packet.VERSION_2025, "45");
        h.sender.send(Hj212Request.of(MN, "2011").st("44").qn("20240601085857223")
                .param("BeginTime", "20240601064500").param("EndTime", "20240601084500"));
        assertEquals(table("2025", "C.39").get(0).norm, h.readData());
        h.sender.send(Hj212Request.of(MN, "2011").qn("20240601085857224"));
        assertEquals("45", h.read().getSt());
    }

    @Test
    void requestWithoutAck() throws Exception {
        DialogHarness h = new DialogHarness().online(MN, Hj212Packet.VERSION_2025, "32");
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.send(Hj212Request.of(MN, "2012").needAck(false));
        assertEquals(8, h.read().getFlag());
        assertTrue(f.isDone());
        h.advance(60_000);
        assertNull(h.read());
    }
}
