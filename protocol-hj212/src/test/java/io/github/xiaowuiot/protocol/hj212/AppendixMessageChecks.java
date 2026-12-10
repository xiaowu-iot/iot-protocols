package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
     * raw、norm 都能解析，CN、MN 和原文一致；方向和命令对得上
     */
    static void parsesWithHeader(Row r) {
        for (String data : new String[]{r.raw, r.norm}) {
            Hj212Packet p = Hj212Format.parse(data);
            assertEquals(r.header("CN"), p.getCn());
            assertEquals(r.header("MN"), p.getMn());
        }
        String cn = r.header("CN");
        if ("9011".equals(cn) || "9012".equals(cn)) {
            assertTrue(r.fromDevice());
        }
        if ("9014".equals(cn)) {
            assertTrue(!r.fromDevice());
        }
    }
}
