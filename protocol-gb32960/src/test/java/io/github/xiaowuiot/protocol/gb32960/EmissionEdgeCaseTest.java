package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HJ 1239 / HJ 1322 按原文的无效值、补位、长度和不规范终端的处理
 */
class EmissionEdgeCaseTest {

    private static final LocalDateTime T = LocalDateTime.of(2026, 12, 14, 10, 0, 0);

    private static byte[] login(int serial, byte[] tail) {
        ByteBuf b = Unpooled.buffer();
        GbFrame.writeTime(b, T);
        b.writeShort(serial);
        b.writeBytes(tail);
        byte[] out = new byte[b.readableBytes()];
        b.readBytes(out);
        return out;
    }

    @Test
    void iccidReadsWhateverFollowsTheSerial() {
        String twenty = "89860123456789012345";
        String nineteen = "8986012345678901234";
        // 20 位
        assertEquals(twenty, Hj1239.Login.decode(login(1, twenty.getBytes(StandardCharsets.US_ASCII))).iccid);
        // 19 位，后面补 0 终结符（原文 STRING 的补法）
        byte[] padded = Arrays.copyOf(nineteen.getBytes(StandardCharsets.US_ASCII), 20);
        assertEquals(nineteen, Hj1322.Login.decode(login(2, padded)).iccid);
        // 19 位，不补
        assertEquals(nineteen, Hj1322.Login.decode(login(3, nineteen.getBytes(StandardCharsets.US_ASCII))).iccid);
        // 照 HJ 1322 表 C.4「起始字节 10」做的：流水号后空两个字节再放 20 位
        byte[] at10 = new byte[22];
        System.arraycopy(twenty.getBytes(StandardCharsets.US_ASCII), 0, at10, 2, 20);
        Hj1322.Login l = Hj1322.Login.decode(login(4, at10));
        assertEquals(twenty, l.iccid);
        assertEquals(4, l.serial);
        assertEquals(T, l.time);
    }

    @Test
    void hj1239FaultCountFfIsInvalidAndTheRestStillParses() {
        Hj1239.Realtime r = new Hj1239.Realtime();
        r.time = T;
        r.obd = new Hj1239.Obd();
        r.obd.faultCountInvalid = true;
        r.stream = new Hj1239.Stream();
        r.stream.speed = 50.0;
        byte[] d = r.encode();
        // 发送时间 6 + 流水号 2 + 类型 1 + 采集时间 6 + OBD 固定 96，最后一个字节是故障码总数
        assertEquals(0xFF, d[8 + 7 + Hj1239.OBD_FIXED_LENGTH - 1] & 0xFF, "原文：0xFF 表示无效");

        Hj1239.Realtime back = Hj1239.Realtime.decode(d);
        assertTrue(back.obd.faultCountInvalid);
        assertTrue(back.obd.faultCodes.isEmpty());
        assertNotNull(back.stream, "故障码总数无效时后面的信息体照常解析");
        assertEquals(50.0, back.stream.speed);
        assertEquals(0, back.unparsed);

        // 0xFE（照 HJ 1322 的写法发来的）也当无效，不会当成 254 个故障码
        d[8 + 7 + Hj1239.OBD_FIXED_LENGTH - 1] = (byte) 0xFE;
        Hj1239.Realtime fe = Hj1239.Realtime.decode(d);
        assertTrue(fe.obd.faultCountInvalid);
        assertNotNull(fe.stream);

        // 0 个故障和无效分得开
        r.obd.faultCountInvalid = false;
        Hj1239.Realtime zero = Hj1239.Realtime.decode(r.encode());
        assertFalse(zero.obd.faultCountInvalid);
        assertTrue(zero.obd.faultCodes.isEmpty());
    }

    @Test
    void hj1239ObdInvalidStringsAndZeroPadding() {
        Hj1239.Realtime r = new Hj1239.Realtime();
        r.time = T;
        r.obd = new Hj1239.Obd();
        r.obd.calId = null;
        r.obd.cvn = "CVN12";
        r.obd.diagSupport = 0xFFFF;
        byte[] d = r.encode();
        int calAt = 8 + 7 + 1 + 1 + 2 + 2 + 17;
        for (int i = 0; i < 18; i++) {
            assertEquals(0xFF, d[calAt + i] & 0xFF, "软件标定识别号无效：整段 0xFF");
        }
        assertEquals("CVN12" + "0000000000000", new String(d, calAt + 18, 18, StandardCharsets.US_ASCII),
                "不足 18 位在后面补字符「0」");
        for (int i = 0; i < 36; i++) {
            assertEquals(0xFF, d[calAt + 36 + i] & 0xFF, "IUPR 没有值：整段 0xFF");
        }

        Hj1239.Obd back = Hj1239.Realtime.decode(d).obd;
        assertNull(back.calId);
        assertNull(back.vin, "VIN 没有值：整段 0xFF，读出来为空，不是乱码");
        assertEquals("CVN120000000000000", back.cvn);
        assertNull(back.iupr);
        assertEquals(0xFFFF, back.diagSupport, "原文没给诊断支持状态的无效值，按原值给出");
    }

    @Test
    void hj1322DiagFaultCountInvalid() {
        Hj1322.Realtime r = new Hj1322.Realtime();
        r.time = T;
        r.position = Hj1322.Position.of(113.9, 22.5);
        r.diag = new Hj1322.Diag();
        r.diag.faultCountInvalid = true;
        r.stats = new Hj1322.Stats();
        byte[] d = r.encode();
        assertEquals(0xFE, d[8 + 9 + 7 + 2] & 0xFF, "原文：0xFE 表示无效");

        Hj1322.Realtime back = Hj1322.Realtime.decode(d);
        assertTrue(back.diag.faultCountInvalid);
        assertTrue(back.diag.faultCodes.isEmpty());
        assertNotNull(back.stats);
        assertEquals(0, back.unparsed);

        d[8 + 9 + 7 + 2] = (byte) 0xFF;
        Hj1322.Realtime ff = Hj1322.Realtime.decode(d);
        assertTrue(ff.diag.faultCountInvalid, "大于 253 的都当无效");
        assertNotNull(ff.stats);
    }

    @Test
    void activationPublicKeyIsBinary() {
        byte[] key = new byte[64];
        for (int i = 0; i < 64; i++) {
            key[i] = (byte) (0x80 + i);
        }
        String hex = io.netty.buffer.ByteBufUtil.hexDump(key).toUpperCase();

        Hj1322.Activation a = new Hj1322.Activation();
        a.time = T;
        a.chipId = "ABCD000000000001";
        a.publicKey = hex;
        a.mein = "MEIN0000000000001";
        a.signR = new byte[32];
        a.signS = new byte[32];
        byte[] d = a.encode();
        assertArrayEquals(key, Arrays.copyOfRange(d, 6 + 16, 6 + 16 + 64), "公钥按 64 个原始字节写");
        Hj1322.Activation back = Hj1322.Activation.decode(d);
        assertEquals(hex, back.publicKey);
        assertEquals("MEIN0000000000001", back.mein);
        assertNotNull(back.signR);

        Hj1239.Activation v = new Hj1239.Activation();
        v.time = T;
        v.chipId = "ABCD000000000001";
        v.publicKey = hex;
        v.vin = "LGXCE6CB1N0000001";
        assertEquals(hex, Hj1239.Activation.decode(v.encode()).publicKey);
    }

    @Test
    void shortDataUnitsDoNotThrow() {
        byte[][] samples = {new byte[0], new byte[3], new byte[7]};
        for (byte[] d : samples) {
            assertDoesNotThrow(() -> Hj1322.RemovalAlarm.decode(d));
            assertDoesNotThrow(() -> Hj1239.RemovalAlarm.decode(d));
            assertDoesNotThrow(() -> Hj1322.Login.decode(d));
            assertDoesNotThrow(() -> Hj1239.Login.decode(d));
            assertDoesNotThrow(() -> Hj1322.Realtime.decode(d));
            assertDoesNotThrow(() -> Hj1239.Realtime.decode(d));
            assertDoesNotThrow(() -> Hj1322.Activation.decode(d));
            assertDoesNotThrow(() -> Hj1239.Activation.decode(d));
        }
        // 另一份标准的校时（空数据单元）发到了这边，当拆除报警解：不抛异常，字段为空
        Hj1322.RemovalAlarm a = Hj1322.RemovalAlarm.decode(new byte[0]);
        assertNull(a.time);
        assertNull(a.position);
    }

    @Test
    void realtimeRecordsWhereItStopped() {
        Hj1322.Realtime r = new Hj1322.Realtime();
        r.time = T;
        r.position = Hj1322.Position.of(113.9, 22.5);
        r.stream = new Hj1322.Stream();
        byte[] std = r.encode();
        byte[] custom = Arrays.copyOf(std, std.length + 4);
        custom[std.length] = (byte) 0x90;
        Hj1322.Realtime back = Hj1322.Realtime.decode(custom);
        assertNotNull(back.stream);
        assertEquals(0x90, back.stopType);
        assertEquals(4, back.unparsed);
        assertEquals(-1, Hj1322.Realtime.decode(std).stopType);
    }

    @Test
    void decoderSkipsFakeHeaderWithHugeLength() {
        ByteBuf in = Unpooled.buffer();
        // 数据里碰巧出现 "##"，后面读出的长度是 0xFFFF（超过标准上限 65531）
        in.writeBytes(new byte[]{'#', '#', 0x02});
        in.writeBytes(new byte[19]);
        in.writeShort(0xFFFF);
        GbFrame.gb17691(Hj1322.TIME_SYNC, "MEIN0000000000001", 1, GbFrame.PLAIN, new byte[0]).encode(in);

        EmbeddedChannel ch = new EmbeddedChannel(new GbFrameDecoder(GbFrame.Header.GB17691));
        ch.writeInbound(in);
        GbFrame f = ch.readInbound();
        assertNotNull(f, "跳过假包头，后面的真包照常切出来");
        assertEquals("MEIN0000000000001", f.vin);
        ch.finishAndReleaseAll();

        // 上限可以调小
        ByteBuf in2 = Unpooled.buffer();
        in2.writeBytes(new byte[]{'#', '#', 0x02});
        in2.writeBytes(new byte[19]);
        in2.writeShort(5000);
        GbFrame.gb17691(Hj1322.TIME_SYNC, "MEIN0000000000002", 1, GbFrame.PLAIN, new byte[0]).encode(in2);
        EmbeddedChannel ch2 = new EmbeddedChannel(new GbFrameDecoder(GbFrame.Header.GB17691, 4096));
        ch2.writeInbound(in2);
        GbFrame f2 = ch2.readInbound();
        assertNotNull(f2);
        assertEquals("MEIN0000000000002", f2.vin);
        ch2.finishAndReleaseAll();
    }
}
