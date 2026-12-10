package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 附录 A.1 的 CRC：原文印出的整帧，库和照 C 代码翻写的实现两边都要对得上
 */
class AppendixACrcTest {

    private static final Map<String, String> A = AppendixFixtures.appendixA();

    @Test
    void appendixA1Frame2025() {
        assertFrame(A.get("A1_2025"));
    }

    @Test
    void appendixA2PlainExamples2025() {
        assertFrame(A.get("A2_EX1"));
        assertFrame(A.get("A2_EX3"));
    }

    /**
     * 2017 附录 A：帧里印的是 1C80，说明文字里写成了 1C08，是原文笔误
     */
    @Test
    void appendixA2017() {
        String frame = A.get("A_2017");
        assertFrame(frame);
        String data = frame.substring(6, frame.length() - 4);
        assertNotEquals(0x1C08, AppendixFixtures.crcA1(data.getBytes(StandardCharsets.US_ASCII)));
    }

    /**
     * 算法每处理一个字节都先右移 8 位再异或，最后结果只由最后一个字节和前一状态的高字节决定：
     * 最多 256 种取值，低字节只能是 00/01/40/41/80/81/C0/C1。所以 CRC 对上了不能说明报文是明文
     */
    @Test
    void crcHasAtMost256Values() {
        Random random = new Random(212);
        Set<Integer> values = new HashSet<>();
        for (int n = 0; n < 100_000; n++) {
            byte[] b = new byte[1 + random.nextInt(64)];
            random.nextBytes(b);
            int crc = Checksums.crc16Hj212(b);
            assertEquals(AppendixFixtures.crcA1(b), crc);
            values.add(crc);
            int low = crc & 0xFF;
            assertTrue(low == 0x00 || low == 0x01 || low == 0x40 || low == 0x41 || low == 0x80 || low == 0x81
                    || low == 0xC0 || low == 0xC1, Integer.toHexString(crc));
        }
        assertTrue(values.size() <= 256, "取值 " + values.size() + " 种");
    }

    /**
     * 有的数采仪把 CRC 写成小写十六进制，按数值比较照样收
     */
    @Test
    void lowercaseCrcAccepted() {
        String frame = A.get("A2_EX3").replace("B541", "b541") + "\r\n";
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline());
            }
        });
        ch.writeInbound(Unpooled.copiedBuffer(frame, StandardCharsets.US_ASCII));
        Hj212Packet p = ch.readInbound();
        assertNotNull(p);
        assertEquals("2051", p.getCn());
    }

    private static void assertFrame(String frame) {
        String data = frame.substring(6, frame.length() - 4);
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        assertEquals(Integer.parseInt(frame.substring(2, 6)), bytes.length);
        int printed = Integer.parseInt(frame.substring(frame.length() - 4), 16);
        assertEquals(printed, AppendixFixtures.crcA1(bytes));
        assertEquals(frame + "\r\n", Hj212Format.frame(data));
    }
}
