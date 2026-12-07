package io.github.xiaowuiot.protocol.gb28181.manscdp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PtzCmdTest {

    @Test
    void stop() {
        assertEquals("A50F0100000000B5", PtzCmd.stop().hex());
    }

    @Test
    void directions() {
        // 右，水平速度 0x80：校验 = A5+0F+01+01+80 = 0x136 → 0x36
        assertEquals("A50F010180000036", PtzCmd.move(1, 0, 0, 0x80, 0).hex());
        // 左上：指令 0x0A，水平垂直速度都是 0x40
        assertEquals("A50F010A4040003F", PtzCmd.move(-1, 1, 0, 0x40, 0).hex());
        // 下
        assertEquals("A50F0104004000F9", PtzCmd.move(0, -1, 0, 0x40, 0).hex());
        // 放大，变倍速度 5 放在字节7 高 4 位：校验 = A5+0F+01+10+50 = 0x115 → 0x15
        assertEquals("A50F011000005015", PtzCmd.move(0, 0, 1, 0, 5).hex());
        assertEquals(0x20, PtzCmd.move(0, 0, -1, 0, 5).code());
    }

    @Test
    void focusIris() {
        assertEquals(0x41, PtzCmd.focusIris(1, 0, 0x30).code());
        assertEquals(0x42, PtzCmd.focusIris(-1, 0, 0x30).code());
        assertEquals(0x44, PtzCmd.focusIris(0, 1, 0x30).code());
        assertEquals(0x48, PtzCmd.focusIris(0, -1, 0x30).code());
        assertEquals(0x30, PtzCmd.focusIris(0, -1, 0x30).data2());
    }

    @Test
    void presetAndParse() {
        PtzCmd p = PtzCmd.preset(PtzCmd.PRESET_CALL, 3);
        assertEquals(0x82, p.code());
        assertEquals(3, p.data2());
        assertEquals(p.hex(), PtzCmd.parse(p.hex()).hex());
        assertEquals(5, PtzCmd.parse("A50F011000005015").data3());
    }
}
