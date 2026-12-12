package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly.Type;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原文示例自身的毛病：照样能解析，并且每一处都有异常记录
 */
class LenientParseTest {

    private static Hj212Packet parse(String version, String table, int seq) {
        return Hj212Format.parse(row(version, table, seq).raw);
    }

    static Row row(String version, String table, int seq) {
        List<Row> rows = AppendixFixtures.byTable(version).get(table);
        return rows.get(seq - 1);
    }

    private static Hj212Packet.Item item(Hj212Packet p, String key) {
        for (Hj212Packet.Item i : p.getItems()) {
            if (i.key().equals(key)) {
                return i;
            }
        }
        return null;
    }

    // ===== 逗号把两个参数连在一起（#1~#6） =====

    @Test
    void comma2025C8() {
        Hj212Packet p = parse("2025", "C.8", 1);
        assertEquals("20240601085857223", p.getParam("SKCreateTime"));
        assertEquals("0000000000000000", p.getParam("NewSK"));
        assertTrue(p.hasAnomaly(Type.COMMA_BETWEEN_ITEMS));
    }

    @Test
    void comma2025C29() {
        assertBeginEnd(parse("2025", "C.29", 1), "20240601000000", "20240601000000");
    }

    @Test
    void comma2025C41() {
        Hj212Packet p = parse("2025", "C.41", 1);
        assertEquals("w01018", p.getParam("PolId"));
        assertEquals("0", p.getParam("CalibrationType"));
        assertTrue(p.hasAnomaly(Type.COMMA_BETWEEN_ITEMS));
    }

    @Test
    void comma2025C48() {
        assertBeginEnd(parse("2025", "C.48", 1), "20240601010522", "20240601085857");
    }

    @Test
    void comma2017C23() {
        assertBeginEnd(parse("2017", "C.23", 1), "20160801000000", "20160801000000");
    }

    @Test
    void comma2017C41() {
        assertBeginEnd(parse("2017", "C.41", 1), "20160801010522", "20160801085857");
    }

    private static void assertBeginEnd(Hj212Packet p, String begin, String end) {
        assertEquals(begin, p.getParam("BeginTime"));
        assertEquals(end, p.getParam("EndTime"));
        assertTrue(p.hasAnomaly(Type.COMMA_BETWEEN_ITEMS));
    }

    // ===== 字段名前后的空格（#7~#9、#13、#14） =====

    @Test
    void keySpace2025C31() {
        Hj212Packet p = parse("2025", "C.31", 1);
        assertEquals("868", p.getFactors().get("a01901").get("Avg"));
        assertTrue(p.hasAnomaly(Type.KEY_WHITESPACE));
    }

    @Test
    void keySpace2017C25() {
        Hj212Packet p = parse("2017", "C.25", 1);
        assertEquals("50.1", p.getFactors().get("LA").get("Rtd"));
        assertTrue(p.hasAnomaly(Type.KEY_WHITESPACE));
    }

    @Test
    void keySpace2017C28() {
        Hj212Packet p = parse("2017", "C.28", 1);
        assertEquals("42.0", p.getFactors().get("LMn").get("NightData"));
        assertTrue(p.hasAnomaly(Type.KEY_WHITESPACE));
    }

    @Test
    void keySpace2017C42() {
        Hj212Packet p = parse("2017", "C.42", 1);
        assertEquals("0", p.getFactors().get("i12003").get("Info"));
        assertTrue(p.hasAnomaly(Type.KEY_WHITESPACE));
    }

    @Test
    void keySpace2017C44() {
        Hj212Packet p = parse("2017", "C.44", 1);
        assertEquals("40", p.getFactors().get("i13005").get("Info"));
        assertEquals("168.0", p.getFactors().get("i13004").get("Info"));
    }

    // ===== CP=&& 后面的空格、空项（#10~#12） =====

    @Test
    void spaceAfterCp2017C2() {
        Hj212Packet p = parse("2017", "C.2", 3);
        assertEquals("w01018", p.getParam("PolId"));
        assertEquals("20160801085857", p.getParam("SystemTime"));
    }

    @Test
    void spaceAfterCp2017C4() {
        Hj212Packet req = parse("2017", "C.4", 1);
        assertEquals("w01018", req.getParam("PolId"));
        Hj212Packet ack = parse("2017", "C.4", 2);
        assertTrue(ack.getParams().isEmpty());
        assertTrue(ack.hasAnomaly(Type.EMPTY_CP_ITEM));
    }

    @Test
    void emptyItem2017C13() {
        Hj212Packet p = parse("2017", "C.13", 2);
        assertTrue(p.getParams().isEmpty());
        assertTrue(p.getFactors().isEmpty());
        assertTrue(p.hasAnomaly(Type.EMPTY_CP_ITEM));
    }

    // ===== 包头（#15、#18、#19、#20） =====

    @Test
    void headerSpace2017C43() {
        Hj212Packet p = parse("2017", "C.43", 1);
        assertEquals(5, p.getFlag());
        assertTrue(p.hasAnomaly(Type.KEY_WHITESPACE));
    }

    @Test
    void missingSemicolon2017C19() {
        Hj212Packet p = parse("2017", "C.19", 1);
        assertEquals(5, p.getFlag());
        assertEquals("1.1", p.getFactors().get("SB1").get("RT"));
        assertTrue(p.hasAnomaly(Type.MISSING_SEMICOLON_BEFORE_CP));
    }

    @Test
    void headerComma2017C22() {
        Hj212Packet p = parse("2017", "C.22", 3);
        assertEquals("20160801085857534", p.getQn());
        assertEquals("32", p.getSt());
        assertTrue(p.hasAnomaly(Type.HEADER_COMMA));
    }

    @Test
    void headerComma2017C48() {
        Hj212Packet p = parse("2017", "C.48", 3);
        assertEquals("20160801085857534", p.getQn());
        assertEquals("32", p.getSt());
        assertTrue(p.needAck());
        // 平台回的 9014 用这一包的 QN
        assertEquals("20160801085857534", p.dataAck().getQn());
        assertTrue(p.hasAnomaly(Type.HEADER_COMMA));
    }

    // ===== 值后面的空格（#16、#17） =====

    @Test
    void valueSpace2017C34() {
        Hj212Packet p = parse("2017", "C.34", 3);
        assertEquals("1", p.getParam("VaseNo"));
        assertEquals("20160801085857", p.getParam("DataTime"));
        assertTrue(p.hasAnomaly(Type.VALUE_WHITESPACE));
    }

    @Test
    void valueSpace2017C45() {
        Hj212Packet p = parse("2017", "C.45", 3);
        assertEquals("168.0", p.getFactors().get("i13004").get("Info"));
        assertTrue(p.hasAnomaly(Type.VALUE_WHITESPACE));
    }

    // ===== 重复字段、可疑编码（#21、#22） =====

    @Test
    void duplicate2017C29() {
        Hj212Packet p = parse("2017", "C.29", 1);
        assertEquals("2.2…", p.getFactors().get("e01001").get("Rtd"));
        int n = 0;
        for (Hj212Packet.Item i : p.getItems()) {
            if ("e01001-Rtd".equals(i.key())) {
                n++;
            }
        }
        assertEquals(2, n);
        assertTrue(p.hasAnomaly(Type.DUPLICATE_FIELD));
        Hj212Packet norm = Hj212Format.parse(row("2017", "C.29", 1).norm);
        assertEquals("2.2", norm.getFactors().get("e01001").get("Rtd"));
    }

    @Test
    void suspiciousCode2017C14() {
        Hj212Packet p = parse("2017", "C.14", 1);
        assertEquals("2.2", p.getFactors().get("01018").get("Rtd"));
        assertNull(p.getFactors().get("w01018").get("Rtd"));
        assertEquals("N", p.getFactors().get("w01018").get("Flag"));
        assertTrue(p.hasAnomaly(Type.SUSPICIOUS_CODE));
    }

    // ===== 省略号（#23） =====

    @Test
    void ellipsis() {
        Hj212Packet p = parse("2025", "C.18", 1);
        assertTrue(p.hasAnomaly(Type.ITEM_WITHOUT_EQUALS));
        assertFalse(p.getParams().containsKey("…"));
        // 值后面跟着的省略号原样留着，不报错
        assertEquals("0…", parse("2025", "C.19", 1).getFactors().get("SB2").get("RS"));
        assertEquals("2.1…", parse("2017", "C.23", 3).getFactors().get("SB2").get("RT"));
        assertEquals("N......", parse("2025", "C.37", 1).getFactors().get("d20705").get("Flag"));
        // 旧的解析方式：省略号当成值为空的参数
        Hj212Packet legacy = Hj212Format.parse(row("2025", "C.18", 1).raw, Hj212Format.ParseOptions.legacy());
        assertEquals("", legacy.getParam("…"));
    }

    // ===== MN 为空、字符集外的硬件序号（#24、#25） =====

    @Test
    void emptyMn2025C2() {
        Hj212Packet p = parse("2025", "C.2", 1);
        assertEquals("", p.getMn());
        assertTrue(p.hasAnomaly(Type.MN_EMPTY));
        // i23005 里的 G 超出了十六进制字符集，不校验，照收
        assertEquals("6970000000001ABCDEFG1234", p.getFactors().get("i23005").get("Info"));
        // 严格模式不把 MN 为空当毛病
        Hj212Format.parse(row("2025", "C.2", 1).raw, Hj212Format.ParseOptions.strict());
    }

    // ===== 日志（#26） =====

    @Test
    void chineseLogs() {
        Row r = row("2025", "C.47", 1);
        Hj212Packet p = Hj212Format.parse(r.raw);
        assertEquals("//清洗管路//", p.getFactors().get("i11001").get("Info"));
        assertEquals(r.length, r.norm.getBytes(StandardCharsets.UTF_8).length);
        assertTrue(r.length > r.norm.length());
        assertEquals("//时间校准//", parse("2025", "C.48", 4).getFactors().get("i11001").get("Info"));
        assertEquals("//清洗管路//", parse("2017", "C.40", 1).getFactors().get("i11001").get("Info"));
        // 日志里的分号逗号不切
        Hj212Packet withSeparators = Hj212Format.parse(r.raw.replace("//清洗管路//", "//清洗管路;更换试剂,完成//"));
        assertEquals("//清洗管路;更换试剂,完成//", withSeparators.getFactors().get("i11001").get("Info"));
        assertTrue(withSeparators.getAnomalies().isEmpty());
    }

    // ===== 附录 A 的 1C08（#28），#27 见 AttributionTest =====

    @Test
    void appendixA2017Crc() {
        String frame = AppendixFixtures.appendixA().get("A_2017") + "\r\n";
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline());
            }
        });
        ch.writeInbound(Unpooled.copiedBuffer(frame, StandardCharsets.US_ASCII));
        Hj212Packet p = ch.readInbound();
        assertEquals("30", p.getParam("RtdInterval"));
    }

    // ===== 其他宽进 =====

    @Test
    void rfNotOne() {
        Hj212Packet p = Hj212Format.parse("QN=1;ST=32;CN=2061;PW=1;MN=M;Flag=9;RF=0;CP=&&DataTime=20240601080000&&");
        assertFalse(p.isRefill());
        assertEquals("0", p.getRfRaw());
        assertTrue(p.hasAnomaly(Type.RF_NOT_1));
        Hj212Packet rf = Hj212Format.parse("QN=1;ST=32;CN=2061;PW=1;MN=M;Flag=9;RF=1;CP=&&DataTime=20240601080000&&");
        assertTrue(rf.isRefill());
        assertTrue(rf.getAnomalies().isEmpty());
    }

    @Test
    void oversizeRecordedButAccepted() {
        StringBuilder cp = new StringBuilder("DataTime=20240601080000");
        for (int i = 0; i < 40; i++) {
            cp.append(String.format(";a99%03d-Avg=12.345,a99%03d-Flag=N", i, i));
        }
        String data = "QN=20240601085857223;ST=31;CN=2051;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&" + cp + "&&";
        assertTrue(data.length() > Hj212Format.STANDARD_MAX_DATA_LENGTH);
        Hj212Packet p = Hj212Format.parse(data);
        assertTrue(p.hasAnomaly(Type.OVERSIZE_DATA));
        assertTrue(p.hasAnomaly(Type.OVERSIZE_CP));
        assertEquals(40, p.getFactors().size());
    }

    @Test
    void cpLimitIsSeparateFromDataLimit() {
        // 数据段不到 1024，但 CP 超过 950
        StringBuilder cp = new StringBuilder("DataTime=20240601080000");
        while (cp.length() < 960) {
            cp.append(";a99001-Avg=1");
        }
        String data = "QN=1;ST=31;CN=2051;PW=1;MN=M;Flag=9;CP=&&" + cp + "&&";
        assertTrue(data.length() < Hj212Format.STANDARD_MAX_DATA_LENGTH);
        Hj212Packet p = Hj212Format.parse(data);
        assertFalse(p.hasAnomaly(Type.OVERSIZE_DATA));
        assertTrue(p.hasAnomaly(Type.OVERSIZE_CP));
    }

    @Test
    void encoderOversizePolicy() {
        Hj212Packet big = new Hj212Packet().setQn("20240601085857223").setSt("31").setCn("2051").setPw("123456")
                .setMn("010000A8900016F000169DC0").setFlag(9).putParam("DataTime", "20240601080000");
        for (int i = 0; i < 60; i++) {
            big.putFactor(String.format("a99%03d", i), "Avg", "12.345");
        }
        EmbeddedChannel warn = new EmbeddedChannel(new Hj212Codecs.Encoder());
        assertTrue(warn.writeOutbound(big));
        io.netty.buffer.ByteBuf out = warn.readOutbound();
        assertTrue(out.readableBytes() > Hj212Format.STANDARD_MAX_DATA_LENGTH);
        out.release();
        EmbeddedChannel reject = new EmbeddedChannel(new Hj212Codecs.Encoder(Hj212Codecs.OversizePolicy.REJECT));
        assertFalse(reject.writeOneOutbound(big).isSuccess());
        assertNull(reject.readOutbound());
    }

    @Test
    void framingWithStandardLimit() {
        String ok = row("2025", "C.20", 1).norm;
        assertEquals(Hj212Format.frame(ok), Hj212Format.frame(ok, Hj212Format.STANDARD_MAX_DATA_LENGTH));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Hj212Format.frame(ok, 100));
    }
}
