package io.github.xiaowuiot.protocol.jt809.inspect;

import io.github.xiaowuiot.protocol.codec.inspect.Field;
import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import io.github.xiaowuiot.protocol.jt809.Jt809Config;
import io.github.xiaowuiot.protocol.jt809.Jt809Message;
import io.github.xiaowuiot.protocol.jt809.body.LinkBodies;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Codecs;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Jt809InspectorTest {

    private final Jt809Inspector inspector = new Jt809Inspector();

    private static byte[] encode(Jt809Message m, Jt809Config c) {
        ByteBuf out = Unpooled.buffer();
        Jt809Codecs.Encoder.encode(m, c, out);
        return ByteBufUtil.getBytes(out);
    }

    @Test
    void connectReq2011() {
        byte[] data = encode(new Jt809Message(0x1001, 7, new LinkBodies.ConnectReq(10001, "pwd", "127.0.0.1", 9001)),
                new Jt809Config(10001, false, 0, 0, 0));
        assertTrue(inspector.detect(data) >= 90);
        List<Frame> frames = inspector.inspect(data);
        assertEquals(1, frames.size());
        Frame f = frames.get(0);
        assertEquals("0x1001", f.getMessageId());
        assertEquals("up", f.getDirection());
        assertTrue(f.getProblems().isEmpty(), f.getProblems().toString());
        assertTrue(f.getFields().get(0).getValue().contains("2011"));
        Field body = f.getFields().get(1);
        assertFalse(body.getChildren().isEmpty(), "数据体应该展开成字段");
        assertTrue(f.getFields().get(2).getValue().contains("正确"));
    }

    @Test
    void v2019Header() {
        byte[] data = encode(new Jt809Message(0x1005, 1, null), new Jt809Config(10001, false, 0, 0, 0).v2019(true));
        Frame f = inspector.inspect(data).get(0);
        assertTrue(f.getProblems().isEmpty(), f.getProblems().toString());
        assertTrue(f.getFields().get(0).getValue().contains("2019"));
        assertEquals(30, f.getFields().get(0).getLength());
    }

    @Test
    void encryptedAndBadCrc() {
        byte[] data = encode(new Jt809Message(0x1001, 1, new LinkBodies.ConnectReq(10001, "pwd", "127.0.0.1", 9001)),
                new Jt809Config(10001, true, 30000000, 20000000, 10000000));
        Frame f = inspector.inspect(data).get(0);
        assertTrue(f.getFields().get(1).getValue().contains("加密"));

        byte[] bad = encode(new Jt809Message(0x1005, 1, null), new Jt809Config(10001, false, 0, 0, 0));
        bad[bad.length - 2] ^= 0x01;
        assertFalse(inspector.inspect(bad).get(0).getProblems().isEmpty());
    }
}
