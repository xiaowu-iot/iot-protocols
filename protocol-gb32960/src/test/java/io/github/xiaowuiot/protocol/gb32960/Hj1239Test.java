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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HJ 1239.3—2021：GB 17691 帧头、每条信息带采集时间、末尾签名、定位状态位 bit1 南纬 bit2 西经
 */
class Hj1239Test {

    private static final String VIN = "LGXCE6CB1N0000001";
    private static final LocalDateTime T = LocalDateTime.of(2026, 12, 11, 9, 30, 15);

    @Test
    void headerIsGb17691() {
        ByteBuf out = Unpooled.buffer();
        GbFrame.gb17691(Hj1239.LOGIN, VIN, 9, GbFrame.PLAIN, Hj1239.Login.encode(T, 1, "89860000000000000001")).encode(out);
        // GB 17691 表 Q.2：VIN 在 3~19，终端软件版本号在 20
        assertEquals('L', out.getUnsignedByte(3));
        assertEquals(9, out.getUnsignedByte(20));
        EmbeddedChannel ch = new EmbeddedChannel(new GbFrameDecoder(GbFrame.Header.GB17691));
        ch.writeInbound(out);
        GbFrame f = ch.readInbound();
        assertEquals(VIN, f.vin);
        assertEquals(9, f.version);
        assertEquals("89860000000000000001", Hj1239.Login.decode(f.data).iccid);
        ch.finishAndReleaseAll();
    }

    @Test
    void realtimeRoundTripWithCollectTimeAndSignature() {
        Hj1239.Realtime r = new Hj1239.Realtime();
        r.time = T;
        r.flow = 99;
        r.obd = new Hj1239.Obd();
        r.obd.time = T.minusSeconds(2);
        r.obd.protocol = 2;
        r.obd.mil = 1;
        r.obd.diagSupport = 0x1234;
        r.obd.readiness = 0x0F0F;
        r.obd.vin = VIN;
        r.obd.calId = "CAL0001";
        r.obd.cvn = "CVN0001";
        r.obd.faultCodes.add(0x00C0FE01L);
        r.stream = new Hj1239.Stream();
        r.stream.speed = 56.25;
        r.stream.pressure = 101.5;
        r.stream.netTorque = 45;
        r.stream.rpm = 1450.5;
        r.stream.fuelFlow = 18.4;
        r.stream.noxUp = 850.2;
        r.stream.noxDown = 120.4;
        r.stream.urea = 64.4;
        r.stream.scrInTemp = 312.5;
        r.stream.scrOutTemp = 298.0;
        r.stream.dpfDiff = 3.2;
        r.stream.coolantTemp = 86;
        r.stream.fuelLevel = 52.0;
        r.stream.location = Hj1239.Location.of(113.9, 22.6, 230567.8);
        r.hybrid = new Hj1239.Hybrid();
        r.hybrid.batteryCurrent = -120.5;
        r.hybrid.soc = 76;
        r.supplement = new Hj1239.Supplement();
        r.supplement.totalFuel = 12345.5;
        r.supplement.ureaTankTemp = 25;
        r.signR = new byte[32];
        r.signS = new byte[32];
        Arrays.fill(r.signS, (byte) 0x5A);

        byte[] data = r.encode();
        // 6 + 2 + (7 + 96 + 4) + (7 + 37) + (7 + 8) + (7 + 17) + 66
        assertEquals(8 + 107 + 44 + 15 + 24 + 66, data.length);
        assertEquals(Hj1239.TYPE_OBD, data[8], "流水号后面是信息类型");
        Hj1239.Realtime back = Hj1239.Realtime.decode(data);
        assertEquals(T, back.time);
        assertEquals(99, back.flow);
        assertEquals(T.minusSeconds(2), back.obd.time, "每条信息带自己的采集时间");
        assertEquals(1, back.obd.mil);
        assertEquals(0x1234, back.obd.diagSupport);
        assertEquals(VIN, back.obd.vin);
        // 原文规定不足 18 位在后面补字符「0」，补的 0 原样读出
        assertEquals("CAL000100000000000", back.obd.calId);
        assertEquals("CVN000100000000000", back.obd.cvn);
        assertEquals(0x00C0FE01L, back.obd.faultCodes.get(0));
        assertEquals(T, back.stream.time);
        assertEquals(56.25, back.stream.speed);
        assertEquals(1450.5, back.stream.rpm);
        assertEquals(120.4, back.stream.noxDown);
        assertEquals(312.5, back.stream.scrInTemp);
        assertEquals(86, back.stream.coolantTemp);
        assertNull(back.stream.frictionTorque);
        assertEquals(230567.8, back.location().mileage, 1e-6);
        assertEquals(22.6, back.location().lat);
        assertEquals(-120.5, back.hybrid.batteryCurrent);
        assertEquals(76, back.hybrid.soc);
        assertEquals(12345.5, back.supplement.totalFuel);
        assertEquals(25, back.supplement.ureaTankTemp);
        assertArrayEquals(r.signS, back.signS);
        assertEquals(0, back.unparsed);
    }

    @Test
    void twcWithAndWithoutNoxAndHemisphereBits() {
        for (boolean nox : new boolean[]{false, true}) {
            Hj1239.Realtime r = new Hj1239.Realtime();
            r.time = T;
            r.twc = new Hj1239.Twc();
            r.twc.withNox = nox;
            r.twc.o2Up = 0.45;
            r.twc.o2Down = 0.72;
            r.twc.noxDown = nox ? 35.5 : null;
            r.twc.twcTemp = 610.0;
            r.twc.location = Hj1239.Location.of(-70.5, -33.25, null);
            byte[] data = r.encode();
            assertEquals(8 + 7 + (nox ? 32 : 30), data.length);
            // 定位状态在信息体的第 17 / 19 字节：bit1 南纬、bit2 西经
            assertEquals(0x02 | 0x04, data[8 + 7 + (nox ? 19 : 17)] & 0xFF);
            Hj1239.Realtime back = Hj1239.Realtime.decode(data);
            assertEquals(nox, back.twc.withNox);
            assertEquals(0.72, back.twc.o2Down);
            assertEquals(nox ? 35.5 : null, back.twc.noxDown);
            assertEquals(610.0, back.twc.twcTemp);
            assertEquals(-70.5, back.location().lng);
            assertEquals(-33.25, back.location().lat);
            assertNull(back.location().mileage);
            assertNull(back.signR);
        }
    }

    @Test
    void removalAlarmAndActivation() {
        Hj1239.RemovalAlarm a = Hj1239.RemovalAlarm.decode(
                Hj1239.RemovalAlarm.encode(T, 2, Hj1239.Location.of(113.9, 22.5, null)));
        assertEquals(2, a.serial);
        assertEquals(113.9, a.location.lng);
        assertTrue(a.location.located);
        assertEquals(17, Hj1239.RemovalAlarm.encode(T, 2, null).length);
        assertFalse(Hj1239.RemovalAlarm.decode(Hj1239.RemovalAlarm.encode(T, 2, null)).location.located);

        Hj1239.Activation act = new Hj1239.Activation();
        act.time = T;
        act.chipId = "CHIP000000000001";
        act.publicKey = "0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF"; // SM2 公钥 64 字节，十六进制 128 位
        act.vin = VIN;
        act.signR = new byte[]{1};
        act.signS = new byte[]{2, 3};
        Hj1239.Activation back = Hj1239.Activation.decode(act.encode());
        assertEquals(VIN, back.vin);
        assertEquals(act.publicKey, back.publicKey);
        assertArrayEquals(act.signS, back.signS);
    }
}
