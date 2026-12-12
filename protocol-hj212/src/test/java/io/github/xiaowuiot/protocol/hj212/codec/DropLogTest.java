package io.github.xiaowuiot.protocol.hj212.codec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 丢帧日志限频：每条连接每分钟逐条记前 5 帧，其余下一分钟汇总
 */
class DropLogTest {

    @Test
    void firstFivePerWindowThenSummary() {
        Hj212Codecs.DropLog d = new Hj212Codecs.DropLog();
        long t = 1_000_000L;
        for (int i = 0; i < Hj212Codecs.DropLog.MAX_PER_WINDOW; i++) {
            assertEquals(0, d.next(t + i));
        }
        for (int i = 0; i < 100; i++) {
            assertEquals(-1, d.next(t + 10 + i));
        }
        // 下一分钟第一帧：照记，并报出上一分钟没记的 100 帧
        assertEquals(100, d.next(t + Hj212Codecs.DropLog.WINDOW_MILLIS));
        assertEquals(0, d.next(t + Hj212Codecs.DropLog.WINDOW_MILLIS + 1));
    }
}
