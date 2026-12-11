package io.github.xiaowuiot.protocol.gb32960.inspect;

import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.github.xiaowuiot.protocol.gb32960.Hj1322;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Hj1322InspectorTest {

    private final Hj1322Inspector hj = new Hj1322Inspector();

    @Test
    void detectByHeaderAndParseLogin() {
        Map<String, String> v = new HashMap<>();
        v.put("mein", "MEIN0000000000001");
        v.put("version", "5");
        v.put("time", "2026-12-11 08:30:00");
        byte[] login = hj.build("0x01", v);
        assertTrue(hj.detect(login) > GbInspector.gb32960().detect(login), "第 3 字节是字符，按 HJ 1322 识别");
        byte[] gbLogin = GbInspector.gb32960().build("0x01", new HashMap<>());
        assertTrue(hj.detect(gbLogin) < GbInspector.gb32960().detect(gbLogin), "第 3 字节是应答标志，按 GB/T 32960 识别");

        Frame f = hj.inspect(login).get(0);
        assertTrue(f.getProblems().isEmpty(), f.getProblems().toString());
        assertEquals("机械登入", f.getMessageName());
        assertEquals("up", f.getDirection());
        assertTrue(f.getFields().get(0).getChildren().get(2).getValue().contains("MEIN0000000000001"));
        assertEquals("5", f.getFields().get(0).getChildren().get(3).getValue());
        assertTrue(f.getFields().get(1).getChildren().get(0).getValue().contains("2026-12-11 08:30"));
    }

    @Test
    void realtimeAndBadBcc() {
        Hj1322.Realtime r = new Hj1322.Realtime();
        r.time = LocalDateTime.of(2026, 12, 11, 8, 30);
        r.position = Hj1322.Position.of(113.9, 22.5);
        r.stream = new Hj1322.Stream();
        r.stream.speed = 8.0;
        ByteBuf out = Unpooled.buffer();
        GbFrame.gb17691(Hj1322.REALTIME, "MEIN0000000000001", 1, GbFrame.PLAIN, r.encode()).encode(out);
        byte[] bytes = ByteBufUtil.getBytes(out);
        List<Frame> frames = hj.inspect(bytes);
        assertEquals(1, frames.size());
        assertTrue(frames.get(0).getProblems().isEmpty(), frames.get(0).getProblems().toString());
        assertEquals("实时信息", frames.get(0).getMessageName());

        byte[] bad = bytes.clone();
        bad[bad.length - 1] ^= 0x01;
        assertFalse(hj.inspect(bad).get(0).getProblems().isEmpty());
        assertEquals(8, hj.messages().size());
    }
}
