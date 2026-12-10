package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 0.1 版的公开接口：签名不变，标了过时的方法保留旧语义；合规报文的解析、组包、成帧结果不变
 */
@SuppressWarnings("deprecation")
class LegacyApiTest {

    /**
     * 原有测试用到的合规报文：解析再组包（GROUPED）逐字符还原，成帧结果和 frameBytes 一致，没有异常记录
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "QN=20160801085857223;ST=32;CN=1062;PW=100000;MN=010000A8900016F000169DC0;Flag=5;CP=&&RtdInterval=30&&",
            "QN=20261017083000123;ST=32;CN=2011;PW=123456;MN=88888880000001;Flag=5;CP=&&DataTime=20261017083000;"
                    + "w01018-Rtd=101.5,w01018-Flag=N;w21003-Rtd=1.25,w21003-Flag=N;w01001-Rtd=7.2,w01001-Flag=N&&",
            "QN=20261018080000000;ST=32;CN=2011;PW=123456;MN=88888880000002;Flag=1;"
                    + "CP=&&DataTime=20261018080000;011-Rtd=48.6,011-Flag=N;060-Rtd=1.32,060-Flag=N;001-Rtd=7.21,001-Flag=N&&",
            "QN=20240601085857223;ST=32;CN=1011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&&&",
            "QN=20240520210700000;ST=31;CN=2051;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&DataTime=20240520210600;"
                    + "a01011-Min=1.35,a01011-Avg=1.35,a01011-Max=1.35,a01011-Flag=N;a01014-Min=3.20,a01014-Avg=3.20,a01014-Max=3.20,a01014-Flag=N&&",
            "QN=20240601085857223;ST=32;CN=2061;PW=123456;MN=010000A8900016F000169DC0;Flag=9;RF=1;CP=&&DataTime=20240601080000;w01018-Avg=40.1&&",
            "QN=20240601085857223;ST=32;CN=3020;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                    + "CP=&&DataTime=20240601085857;PolId=w01018;i11001-Info=//清洗管路;更换试剂,完成//&&",
    })
    void cleanMessagesUnchanged(String data) {
        Hj212Packet p = Hj212Format.parse(data);
        assertTrue(p.getAnomalies().isEmpty(), p.getAnomalies().toString());
        assertEquals(data, Hj212Format.format(p));
        assertEquals(data, Hj212Format.format(p, Hj212Format.FormatStyle.GROUPED));
        assertArrayEquals(Hj212Format.frame(data).getBytes(StandardCharsets.UTF_8), Hj212Format.frameBytes(data, null));
        // legacy 选项对合规报文结果一样
        assertEquals(data, Hj212Format.format(Hj212Format.parse(data, Hj212Format.ParseOptions.legacy())));
    }

    @Test
    void frameLimitStill9999() {
        StringBuilder sb = new StringBuilder("QN=1;ST=31;CN=2051;PW=1;MN=M;Flag=9;CP=&&DataTime=20240601080000");
        while (sb.length() < 5000) {
            sb.append(";a99001-Avg=1");
        }
        String data = sb.append("&&").toString();
        assertTrue(Hj212Format.frame(data).startsWith("##"));
    }

    /**
     * ParseOptions.legacy() 和 0.1 版的解析结果一致：包头只按分号切、值不去空格、省略号当成空值参数
     */
    @Test
    void legacyParseOptions() {
        String c22 = LenientParseTest.row("2017", "C.22", 3).raw;
        Hj212Packet p = Hj212Format.parse(c22, Hj212Format.ParseOptions.legacy());
        assertEquals("20160801085857534,ST=32", p.getQn());
        assertNull(p.getSt());
        assertEquals("", p.getParam("…"));
        Hj212Packet c34 = Hj212Format.parse(LenientParseTest.row("2017", "C.34", 3).raw, Hj212Format.ParseOptions.legacy());
        assertEquals("1 ", c34.getParam("VaseNo"));
    }

    @Test
    void legacyMustEncrypt() {
        assertTrue(Hj212Crypto.mustEncrypt("2061"));
        assertTrue(Hj212Crypto.mustEncrypt("1014"));
        assertTrue(Hj212Crypto.mustEncrypt("3020"));
        assertFalse(Hj212Crypto.mustEncrypt("9014"));
        assertFalse(Hj212Crypto.mustEncrypt(null));
    }

    @Test
    void legacyIsData() {
        assertTrue(Hj212Commands.isData("2011"));
        assertFalse(Hj212Commands.isData("3020"));
        assertFalse(Hj212Commands.isData(null));
    }

    @Test
    void legacyFlags() {
        for (String f : Arrays.asList(null, "N", "T", "S", "Sr")) {
            assertTrue(Hj212Commands.isValidFlag(f), String.valueOf(f));
        }
        for (String f : Arrays.asList("F", "M", "D", "C", "B", "Td", "St", "Sd")) {
            assertFalse(Hj212Commands.isValidFlag(f), f);
        }
        assertEquals("超限", Hj212Commands.flagName("T"));
        assertEquals("停运", Hj212Commands.flagName("F"));
        assertEquals("未标记", Hj212Commands.flagName(null));
    }

    /**
     * 旧的分包方法：各包共用原 QN，只看数据段长度
     */
    @Test
    void legacySplit() {
        Hj212Packet big = new Hj212Packet().setQn("20261018080000000").setSt("27").setCn("2051").setPw("123456")
                .setMn("88888880000001").setFlag(5).putParam("DataTime", "20261018080000");
        for (int i = 1; i <= 40; i++) {
            String code = String.format("a99%03d", i);
            big.putFactor(code, "Min", "0.12").putFactor(code, "Avg", "0.15").putFactor(code, "Max", "0.19").putFactor(code, "Flag", "N");
        }
        List<Hj212Packet> parts = Hj212Split.split(big, Hj212Split.MAX_DATA_LENGTH);
        assertTrue(parts.size() > 1);
        for (Hj212Packet part : parts) {
            assertEquals("20261018080000000", part.getQn());
        }
        // 旧的组包器：收齐合并；2025 版原样返回
        Hj212Split.Assembler a = new Hj212Split.Assembler(60_000);
        Hj212Packet merged = null;
        for (Hj212Packet part : parts) {
            merged = a.add(Hj212Format.parse(Hj212Format.format(part)));
        }
        assertEquals(big.getFactors(), merged.getFactors());
        Hj212Packet p2025 = Hj212Format.parse(LenientParseTest.row("2025", "C.58", 3).norm);
        assertSame(p2025, new Hj212Split.Assembler(60_000).add(p2025));
    }

    /**
     * 只实现 keys(mn) 的旧 KeyLookup 照样能解开加密报文（按 OPTIONAL 处理）
     */
    @Test
    void legacyKeyLookupLambda() {
        byte[] key = Hj212Crypto.key("0000000000000000");
        Hj212Codecs.KeyLookup keys = mn -> Collections.singletonList(key);
        assertEquals(Hj212Codecs.KeyLookup.Mode.OPTIONAL, keys.mode("M"));
        assertArrayEquals(key, keys.currentKey("M"));
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline(), keys);
            }
        });
        String data = LenientParseTest.row("2025", "C.20", 1).norm;
        ch.writeInbound(Unpooled.wrappedBuffer(Hj212Format.frameBytes(data, key)));
        Hj212Packet p = ch.readInbound();
        assertNotNull(p);
        assertTrue(p.isEncrypted());
    }

    /**
     * 原有的 Handler 构造方法照样能用；三参数构造不自动校时
     */
    @Test
    void legacyHandlerConstructors() {
        SessionManager sessions = new SessionManager();
        Hj212Server.Handler h = new Hj212Server.Handler(sessions, (mn, pw) -> true, (s, p) -> CompletableFuture.completedFuture(null));
        EmbeddedChannel ch = AckMatrixTest.channel(h);
        ch.writeInbound(AckMatrixTest.frame(LenientParseTest.row("2025", "C.6", 1).norm));
        assertEquals(Hj212Commands.NOTIFY_ACK, AckMatrixTest.read(ch).getCn());
        assertNull(ch.readOutbound());
    }
}
