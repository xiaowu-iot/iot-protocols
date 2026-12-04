package io.github.xiaowuiot.protocol.gb19056;

import io.github.xiaowuiot.protocol.codec.util.BcdUtils;
import io.github.xiaowuiot.protocol.codec.util.HexUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Gb19056Test {

    @Test
    void frameAndParse() {
        // 采集实时时间的下行包：AA 75 02 00 00 00 + 校验 AA^75^02 = DD
        assertEquals("AA75020000 00DD".replace(" ", ""), HexUtils.toHex(Gb19056.frame(false, Gb19056.CMD_TIME, new byte[0])).replace(" ", ""));

        byte[] time = new byte[]{0x26, 0x10, 0x20, 0x08, 0x30, 0x00};
        Gb19056.Packet p = Gb19056.parse(Gb19056.frame(true, Gb19056.CMD_TIME, time));
        assertTrue(p.isUp());
        assertEquals(Gb19056.CMD_TIME, p.getCmd());
        assertArrayEquals(time, p.getData());
        assertEquals("2026-10-20 08:30", ((Map<?, ?>) Gb19056Blocks.parse(p.getCmd(), p.getData())).get("time"));
    }

    @Test
    void badChecksumAndErrorResponse() {
        byte[] f = Gb19056.frame(true, Gb19056.CMD_TIME, new byte[6]);
        f[f.length - 1] ^= 1;
        assertThrows(Gb19056Exception.class, () -> Gb19056.parse(f));
        // 记录仪采集出错：55 7A FA 00 + 校验
        Gb19056Exception e = assertThrows(Gb19056Exception.class, () -> Gb19056.parse(HexUtils.fromHex("55 7A FA 00 D5")));
        assertTrue(e.getMessage().contains("采集数据出错"));
    }

    @Test
    void mileageIsBcd() {
        ByteBuf b = Unpooled.buffer();
        BcdUtils.writeBcdTime(b, LocalDateTime.of(2026, 10, 20, 8, 0));
        BcdUtils.writeBcdTime(b, LocalDateTime.of(2025, 3, 1, 9, 0));
        BcdUtils.writeBcd(b, "00000000", 4);
        BcdUtils.writeBcd(b, "01234567", 4);
        Map<?, ?> m = (Map<?, ?>) Gb19056Blocks.parse(Gb19056.CMD_MILEAGE, ByteBufUtil.getBytes(b));
        assertEquals(123456.7, (Double) m.get("totalKm"), 1e-9);
        assertEquals("2025-03-01 09:00", m.get("installTime"));
    }

    @Test
    void speedAndPositionRecords() {
        int[] speeds = new int[60];
        for (int i = 0; i < 60; i++) {
            speeds[i] = 40 + i % 5;
        }
        LocalDateTime start = LocalDateTime.of(2026, 10, 20, 9, 15);
        byte[] two = concat(Gb19056Blocks.speedRecord(start, speeds, 1), Gb19056Blocks.speedRecord(start.plusMinutes(1), speeds, 1));
        List<?> list = (List<?>) Gb19056Blocks.parse(Gb19056.CMD_SPEED_RECORDS, two);
        assertEquals(2, list.size());
        Map<?, ?> first = (Map<?, ?>) list.get(0);
        assertEquals("2026-10-20 09:15", first.get("start"));
        assertEquals(44, ((int[]) first.get("speeds"))[4]);

        double[][] pts = {{22.543096, 114.057865}};
        byte[] pos = Gb19056Blocks.positionRecord(start, pts, new int[]{36});
        assertEquals(666, pos.length);
        Map<?, ?> rec = (Map<?, ?>) ((List<?>) Gb19056Blocks.parse(Gb19056.CMD_POSITION_RECORDS, pos)).get(0);
        Map<?, ?> p0 = (Map<?, ?>) ((List<?>) rec.get("points")).get(0);
        // 单位是 0.0001 分，换算回度误差在 0.0000002 度以内
        assertEquals(22.543096, (Double) p0.get("lat"), 2e-6);
        assertEquals(114.057865, (Double) p0.get("lng"), 2e-6);
        assertEquals(36, p0.get("speed"));
        Map<?, ?> p1 = (Map<?, ?>) ((List<?>) rec.get("points")).get(1);
        assertFalse((Boolean) p1.get("valid"));
    }

    @Test
    void driverAndPowerRecords() {
        LocalDateTime t = LocalDateTime.of(2026, 10, 20, 7, 30);
        List<?> drivers = (List<?>) Gb19056Blocks.parse(Gb19056.CMD_DRIVER_RECORDS,
                Gb19056Blocks.driverRecord(t, "440300199001011234", true));
        assertEquals("登录", ((Map<?, ?>) drivers.get(0)).get("event"));
        List<?> power = (List<?>) Gb19056Blocks.parse(Gb19056.CMD_POWER_RECORDS, Gb19056Blocks.powerRecord(t, false));
        assertEquals("断电", ((Map<?, ?>) power.get(0)).get("event"));
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }
}
