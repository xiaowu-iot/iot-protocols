package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 两版附录 C 报文测试共用的断言
 */
final class AppendixMessageChecks {

    private AppendixMessageChecks() {
    }

    /**
     * 每张表都有报文，总条数和原文一致
     */
    static void tablesComplete(String version, int tables, int messages) {
        Map<String, List<Row>> byTable = AppendixFixtures.byTable(version);
        assertEquals(tables, byTable.size());
        for (int i = 1; i <= tables; i++) {
            List<Row> rows = byTable.get("C." + i);
            assertTrue(rows != null && !rows.isEmpty(), "表 C." + i + " 没有报文");
            for (int s = 0; s < rows.size(); s++) {
                assertEquals(s + 1, rows.get(s).seq, "表 C." + i + " 序号不连续");
            }
        }
        assertEquals(messages, AppendixFixtures.appendixC(version).size());
    }

    /**
     * norm 组包：长度、CRC 和夹具一致，库和独立实现两边对得上
     */
    static void frameMatches(Row r) {
        byte[] bytes = r.norm.getBytes(StandardCharsets.UTF_8);
        assertEquals(r.length, bytes.length);
        assertEquals(r.crc, AppendixFixtures.crcA1(bytes));
        String frame = Hj212Format.frame(r.norm);
        assertEquals(String.format("##%04d", r.length), frame.substring(0, 6));
        assertEquals(String.format("%04X\r\n", r.crc), frame.substring(frame.length() - 6));
    }

    /**
     * raw、norm 都能解析，包头字段和原文一致；方向和命令对得上
     */
    static void parsesWithHeader(Row r) {
        for (String data : new String[]{r.raw, r.norm}) {
            Hj212Packet p = Hj212Format.parse(data);
            assertEquals(r.header("QN"), p.getQn());
            assertEquals(r.header("ST"), p.getSt());
            assertEquals(r.header("CN"), p.getCn());
            assertEquals(r.header("PW"), p.getPw());
            assertEquals(r.header("MN"), p.getMn());
            assertEquals(Integer.parseInt(r.header("Flag")), p.getFlag());
            String pnum = r.header("PNUM");
            assertEquals(pnum == null ? null : Integer.valueOf(pnum), p.getPnum());
            String pno = r.header("PNO");
            assertEquals(pno == null ? null : Integer.valueOf(pno), p.getPno());
            assertEquals(cpItemCount(data), p.getItems().size());
        }
        String cn = r.header("CN");
        if ("9011".equals(cn) || "9012".equals(cn)) {
            assertTrue(r.fromDevice());
        }
        if ("9014".equals(cn)) {
            assertTrue(!r.fromDevice());
        }
    }

    /**
     * 解析 raw 记下的异常和夹具一致；norm 只少了省略号那一类
     */
    static void anomaliesMatch(Row r) {
        assertEquals(r.anomalies, types(Hj212Format.parse(r.raw)), r.raw);
        Set<String> normExpected = new TreeSet<>(r.anomalies);
        normExpected.remove("ITEM_WITHOUT_EQUALS");
        assertEquals(normExpected, types(Hj212Format.parse(r.norm)), r.norm);
    }

    /**
     * ORDERED 组包：没有毛病的报文逐字符还原成 norm；有毛病的按规范写法输出，再解析得到同样的内容、不再有异常
     */
    static void orderedRoundTrip(Row r) {
        Hj212Packet p = Hj212Format.parse(r.norm);
        String out = Hj212Format.format(p, Hj212Format.FormatStyle.ORDERED);
        Set<String> clean = new TreeSet<>(r.anomalies);
        clean.remove("ITEM_WITHOUT_EQUALS");
        clean.remove("MN_EMPTY");
        if (clean.isEmpty()) {
            assertEquals(r.norm, out);
        }
        Hj212Packet again = Hj212Format.parse(out);
        Set<String> left = types(again);
        left.remove("MN_EMPTY");
        left.remove("DUPLICATE_FIELD");
        left.remove("SUSPICIOUS_CODE");
        assertEquals(new TreeSet<String>(), left, out);
        assertEquals(p.getItems().toString(), again.getItems().toString());
        assertEquals(p.getQn(), again.getQn());
        assertEquals(p.getSt(), again.getSt());
        assertEquals(p.getFlag(), again.getFlag());
    }

    /**
     * 严格模式：有毛病的报文报错，没毛病的照常解析
     */
    static void strictMode(Row r) {
        Set<String> real = new TreeSet<>(r.anomalies);
        real.remove("MN_EMPTY");
        if (real.isEmpty()) {
            Hj212Format.parse(r.raw, Hj212Format.ParseOptions.strict());
        } else {
            assertThrows(IllegalArgumentException.class, () -> Hj212Format.parse(r.raw, Hj212Format.ParseOptions.strict()));
        }
    }

    static Set<String> types(Hj212Packet p) {
        Set<String> s = new TreeSet<>();
        for (Hj212Anomaly a : p.getAnomalies()) {
            s.add(a.type().name());
        }
        return s;
    }

    /**
     * 不经过解析器数 CP 里带等号的项（附录 C 的日志里没有分隔符，直接切）
     */
    private static int cpItemCount(String data) {
        String cp = data.substring(data.indexOf("CP=&&") + 5, data.length() - 2);
        int n = 0;
        for (String s : cp.split("[;,]")) {
            if (s.indexOf('=') > 0) {
                n++;
            }
        }
        return n;
    }
}
