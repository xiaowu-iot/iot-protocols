package io.github.xiaowuiot.protocol.gb32960;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GbTest {

    private static final String VIN = "LGXCE6CB1N0000001";
    private static final LocalDateTime T = LocalDateTime.of(2026, 10, 20, 9, 30, 15);

    @Test
    void frameRoundTripAndBadChecksumIsDropped() {
        ByteBuf all = Unpooled.buffer();
        new GbFrame(Gb32960.HEARTBEAT, GbFrame.CMD, VIN, GbFrame.PLAIN, new byte[0]).encode(all);
        ByteBuf bad = Unpooled.buffer();
        new GbFrame(Gb32960.HEARTBEAT, GbFrame.CMD, VIN, GbFrame.PLAIN, new byte[]{1, 2}).encode(bad);
        bad.setByte(bad.writerIndex() - 1, bad.getByte(bad.writerIndex() - 1) ^ 0x55);
        all.writeBytes(bad);
        new GbFrame(Gb32960.LOGIN, GbFrame.CMD, VIN, GbFrame.PLAIN, Gb32960.Login.encode(T, 7, "89860000000000000001")).encode(all);
        EmbeddedChannel ch = new EmbeddedChannel(new GbFrameDecoder());
        while (all.isReadable()) {
            ch.writeInbound(all.readRetainedSlice(Math.min(5, all.readableBytes())));
        }
        GbFrame hb = ch.readInbound();
        assertEquals(Gb32960.HEARTBEAT, hb.command);
        assertEquals(VIN, hb.vin);
        GbFrame login = ch.readInbound();
        assertEquals(Gb32960.LOGIN, login.command);
        Gb32960.Login l = Gb32960.Login.decode(login.data);
        assertEquals(T, l.time);
        assertEquals(7, l.serial);
        assertEquals("89860000000000000001", l.iccid);
        assertNull(ch.readInbound());
        all.release();
        bad.release();
    }

    @Test
    void gb32960RealtimeRoundTrip() {
        Gb32960.Realtime r = new Gb32960.Realtime();
        r.time = T;
        r.vehicleStatus = 1;
        r.chargeStatus = 3;
        r.runMode = 1;
        r.speed = 42.5;
        r.mileage = 12345.6;
        r.voltage = 612.3;
        r.current = -25.4;
        r.soc = 76;
        r.insulation = 5000;
        Gb32960.Motor m = new Gb32960.Motor();
        m.seq = 1;
        m.status = 1;
        m.controllerTemp = 45;
        m.rpm = 3200;
        m.torque = 180.5;
        m.temp = 60;
        m.voltage = 610;
        m.current = 80;
        r.motors.add(m);
        r.located = true;
        r.lng = 114.057868;
        r.lat = 22.543099;
        r.maxCellVoltage = 3.412;
        r.minCellVoltage = 3.398;
        r.maxTemp = 35;
        r.minTemp = 28;
        r.alarmLevel = 1;
        r.alarmFlags = 1 << 4;
        r.cellVoltages.add(3.41);
        r.cellVoltages.add(3.40);
        r.probeTemps.add(30);
        Gb32960.Realtime back = Gb32960.Realtime.decode(r.encode());
        assertEquals(T, back.time);
        assertEquals(42.5, back.speed, 1e-9);
        assertEquals(12345.6, back.mileage, 1e-6);
        assertEquals(-25.4, back.current, 1e-6);
        assertEquals(76, back.soc);
        assertEquals(3200, back.motors.get(0).rpm);
        assertEquals(180.5, back.motors.get(0).torque, 1e-6);
        assertEquals(114.057868, back.lng, 1e-9);
        assertEquals(3.398, back.minCellVoltage, 1e-9);
        assertEquals(28, back.minTemp);
        assertTrue(back.alarmNames().contains("SOC 低报警"));
        assertEquals(2, back.cellVoltages.size());
        assertEquals(30, back.probeTemps.get(0));
    }

}
