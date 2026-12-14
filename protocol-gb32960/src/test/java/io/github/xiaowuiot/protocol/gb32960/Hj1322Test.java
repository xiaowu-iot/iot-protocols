package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Hj1322Test {

    private static final String MEIN = "MEIN0000000000001";
    private static final LocalDateTime T = LocalDateTime.of(2026, 12, 11, 9, 30, 15);

    @Test
    void gb17691HeaderLayout() {
        ByteBuf out = Unpooled.buffer();
        GbFrame.gb17691(Hj1322.LOGIN, MEIN, 7, GbFrame.PLAIN, Hj1322.Login.encode(T, 1, "89860000000000000001")).encode(out);
        // HJ 1322 表 C.2：命令单元在 2，MEIN 在 3~19，软件版本号在 20，加密方式在 21，长度在 22
        assertEquals(Hj1322.LOGIN, out.getUnsignedByte(2));
        assertEquals('M', out.getUnsignedByte(3));
        assertEquals('1', out.getUnsignedByte(19));
        assertEquals(7, out.getUnsignedByte(20));
        assertEquals(GbFrame.PLAIN, out.getUnsignedByte(21));
        assertEquals(28, out.getUnsignedShort(22));

        EmbeddedChannel ch = new EmbeddedChannel(new GbFrameDecoder(GbFrame.Header.GB17691));
        ch.writeInbound(out.copy());
        GbFrame f = ch.readInbound();
        assertEquals(GbFrame.Header.GB17691, f.header);
        assertEquals(MEIN, f.vin);
        assertEquals(7, f.version);
        assertEquals(GbFrame.NO_RESPONSE, f.response);
        assertFalse(f.isRequest());
        assertThrows(IllegalStateException.class, () -> f.reply(GbFrame.OK));
        Hj1322.Login l = Hj1322.Login.decode(f.data);
        assertEquals(T, l.time);
        assertEquals("89860000000000000001", l.iccid);

        // 用 GB/T 32960 帧头解析会错位：第一个字符被当成应答标志
        EmbeddedChannel gb = new EmbeddedChannel(new GbFrameDecoder());
        gb.writeInbound(out);
        GbFrame wrong = gb.readInbound();
        assertEquals('M', wrong.response);
        assertTrue(!MEIN.equals(wrong.vin));
        ch.finishAndReleaseAll();
        gb.finishAndReleaseAll();
    }

    @Test
    void realtimeRoundTrip() {
        Hj1322.Realtime r = new Hj1322.Realtime();
        r.time = T;
        r.flow = 12;
        r.position = Hj1322.Position.of(113.943512, 22.541234);
        r.diag = new Hj1322.Diag();
        r.diag.protocol = 2;
        r.diag.lamp = 1;
        r.diag.faultCodes.add(0x00A1B2C3L);
        r.stream = new Hj1322.Stream();
        r.stream.time = T.minusSeconds(1);
        r.stream.speed = 12.5;
        r.stream.pressure = 101.0;
        r.stream.netTorque = 35;
        r.stream.frictionTorque = null;
        r.stream.rpm = 1500.0;
        r.stream.fuelFlow = 12.35;
        r.stream.noxUp = 520.0;
        r.stream.noxDown = 45.5;
        r.stream.urea = 60.0;
        r.stream.airFlow = 800.0;
        r.stream.scrInTemp = 280.5;
        r.stream.scrOutTemp = 265.0;
        r.stream.dpfDiff = 3.2;
        r.stream.coolantTemp = 85;
        r.stream.fuelLevel = 70.0;
        r.stream.egrActual = 12.5;
        r.stream.egrTarget = 15.0;
        r.twc = new Hj1322.Twc();
        r.twc.o2Down = 0.45;
        r.twc.twcTemp = 520.0;
        r.stats = new Hj1322.Stats();
        r.stats.avgPower = 85.3;
        r.stats.noxDownMass = 0.12;
        r.stats.period = 30.0;
        r.stats.validRatio = 95;
        r.signR = new byte[32];
        r.signS = new byte[32];
        Arrays.fill(r.signR, (byte) 0x11);
        Arrays.fill(r.signS, (byte) 0x22);

        byte[] data = r.encode();
        // 6 + 2 + 9 + (7+7) + (7+28) + (7+19) + (7+19) + 1+32+1+32
        assertEquals(6 + 2 + 9 + 14 + 35 + 26 + 26 + 66, data.length);
        Hj1322.Realtime back = Hj1322.Realtime.decode(data);
        assertEquals(T, back.time);
        assertEquals(12, back.flow);
        assertTrue(back.position.located);
        assertEquals(113.943512, back.position.lng, 1e-9);
        assertEquals(22.541234, back.position.lat, 1e-9);
        assertEquals(2, back.diag.protocol);
        assertEquals(1, back.diag.lamp);
        assertEquals(0x00A1B2C3L, back.diag.faultCodes.get(0));
        assertEquals(T.minusSeconds(1), back.stream.time);
        assertEquals(12.5, back.stream.speed);
        assertEquals(35, back.stream.netTorque);
        assertNull(back.stream.frictionTorque, "0xFF 无效值解出来是 null");
        assertEquals(1500.0, back.stream.rpm);
        assertEquals(12.35, back.stream.fuelFlow);
        assertEquals(520.0, back.stream.noxUp);
        assertEquals(45.5, back.stream.noxDown);
        assertEquals(280.5, back.stream.scrInTemp);
        assertEquals(85, back.stream.coolantTemp);
        assertEquals(12.5, back.stream.egrActual);
        assertEquals(15.0, back.stream.egrTarget);
        assertEquals(T, back.twc.time, "采集时间为空时用发送时间");
        assertEquals(0.45, back.twc.o2Down);
        assertEquals(520.0, back.twc.twcTemp);
        assertNull(back.twc.speed);
        assertEquals(85.3, back.stats.avgPower);
        assertEquals(0.12, back.stats.noxDownMass);
        assertEquals(30.0, back.stats.period);
        assertEquals(95, back.stats.validRatio);
        assertArrayEquals(r.signR, back.signR);
        assertArrayEquals(r.signS, back.signS);
        assertEquals(0, back.unparsed);
    }

    @Test
    void positioningTerminalAndHemisphereBits() {
        Hj1322.Realtime r = new Hj1322.Realtime();
        r.time = T;
        r.flow = 1;
        r.position = Hj1322.Position.of(-70.5, -33.25);
        r.position.disconnected = true;
        byte[] data = r.encode();
        assertEquals(17, data.length, "车载定位终端只有时间、流水号、定位信息");
        // bit1 西经、bit2 南纬、bit3 与机械断开
        assertEquals(0x02 | 0x04 | 0x08, data[8] & 0xFF);
        Hj1322.Realtime back = Hj1322.Realtime.decode(data);
        assertEquals(-70.5, back.position.lng);
        assertEquals(-33.25, back.position.lat);
        assertTrue(back.position.disconnected);
        assertNull(back.stream);
        assertNull(back.signR);

        Hj1322.Realtime empty = new Hj1322.Realtime();
        empty.time = T;
        Hj1322.Realtime invalid = Hj1322.Realtime.decode(empty.encode());
        assertFalse(invalid.position.located);
        assertNull(invalid.position.lng);
    }

    @Test
    void latestItemWinsAndUnknownTypeStops() {
        Hj1322.Realtime r = new Hj1322.Realtime();
        r.time = T;
        r.stream = new Hj1322.Stream();
        r.stream.speed = 20.0;
        byte[] one = r.encode();
        // 再接一条更早的数据流和一个自定义类型 0x80（没有长度字段，解析到这里停止）
        ByteBuf b = Unpooled.buffer();
        b.writeBytes(one);
        b.writeByte(Hj1322.TYPE_STREAM);
        GbFrame.writeTime(b, T.minusSeconds(10));
        b.writeShort(10 * 256).writeZero(26);
        b.writeByte(0x80).writeZero(10);
        byte[] data = new byte[b.readableBytes()];
        b.readBytes(data);
        Hj1322.Realtime back = Hj1322.Realtime.decode(data);
        assertEquals(20.0, back.stream.speed, "按时间倒序，保留第一条（最新）");
        assertEquals(11, back.unparsed);
        assertNull(back.signR);
    }

    @Test
    void removalAlarmActivationAndResult() {
        Hj1322.RemovalAlarm a = Hj1322.RemovalAlarm.decode(
                Hj1322.RemovalAlarm.encode(T, 3, Hj1322.Position.of(113.9, 22.5)));
        assertEquals(T, a.time);
        assertEquals(3, a.serial);
        assertEquals(113.9, a.position.lng);
        assertEquals(17, Hj1322.RemovalAlarm.encode(T, 3, null).length);

        Hj1322.Activation act = new Hj1322.Activation();
        act.time = T;
        act.chipId = "CHIP000000000001";
        act.publicKey = "0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF"; // SM2 公钥 64 字节，十六进制 128 位
        act.mein = MEIN;
        act.signR = new byte[]{1, 2, 3};
        act.signS = new byte[]{4, 5};
        Hj1322.Activation back = Hj1322.Activation.decode(act.encode());
        assertFalse(back.positioningTerminal);
        assertEquals(act.chipId, back.chipId);
        assertEquals(act.publicKey, back.publicKey);
        assertEquals(MEIN, back.mein);
        assertArrayEquals(act.signS, back.signS);

        Hj1322.Activation pos = new Hj1322.Activation();
        pos.time = T;
        pos.positioningTerminal = true;
        pos.mein = MEIN;
        byte[] posData = pos.encode();
        assertEquals(23, posData.length);
        Hj1322.Activation posBack = Hj1322.Activation.decode(posData);
        assertTrue(posBack.positioningTerminal);
        assertEquals(MEIN, posBack.mein);
        assertNull(posBack.chipId);

        Hj1322.ActivationResult res = Hj1322.ActivationResult.decode(Hj1322.ActivationResult.encode(0x02, 0x02));
        assertEquals(2, res.status);
        assertEquals(2, res.info);
        assertNotNull(res);
    }
}
