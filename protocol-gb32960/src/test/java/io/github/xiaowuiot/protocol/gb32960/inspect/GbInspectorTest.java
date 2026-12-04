package io.github.xiaowuiot.protocol.gb32960.inspect;

import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GbInspectorTest {

    private final GbInspector gb = GbInspector.gb32960();

    @Test
    void loginAndHeartbeat() {
        Map<String, String> v = new HashMap<>();
        v.put("vin", "LDEMO000000000001");
        v.put("time", "2026-10-21 08:30:00");
        v.put("iccid", "89860000000000000001");
        byte[] login = gb.build("0x01", v);
        byte[] heart = gb.build("0x07", v);
        byte[] both = new byte[login.length + heart.length];
        System.arraycopy(login, 0, both, 0, login.length);
        System.arraycopy(heart, 0, both, login.length, heart.length);
        assertTrue(gb.detect(both) > GbInspector.hj1239().detect(both));

        List<Frame> frames = gb.inspect(both);
        assertEquals(2, frames.size());
        Frame f = frames.get(0);
        assertTrue(f.getProblems().isEmpty(), f.getProblems().toString());
        assertEquals("车辆登入", f.getMessageName());
        assertTrue(f.getFields().get(1).getChildren().get(0).getValue().contains("2026-10-21 08:30"));
        assertEquals("心跳", frames.get(1).getMessageName());
        assertTrue(frames.get(1).getProblems().isEmpty(), frames.get(1).getProblems().toString());
    }

    @Test
    void badBccAndTruncated() {
        byte[] login = gb.build("0x01", new HashMap<>());
        byte[] bad = login.clone();
        bad[bad.length - 1] ^= 0x01;
        assertFalse(gb.inspect(bad).get(0).getProblems().isEmpty());
        byte[] half = Arrays.copyOf(login, 30);
        assertFalse(gb.inspect(half).get(0).getProblems().isEmpty());
    }
}
