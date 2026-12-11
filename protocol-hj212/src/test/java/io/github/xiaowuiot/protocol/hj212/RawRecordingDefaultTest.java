package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 212 的原始报文每帧都带明文 PW：原始报文记录默认关，要用的显式打开
 */
class RawRecordingDefaultTest {

    @Test
    void offByDefaultAndCanBeTurnedOn() {
        Hj212Server off = Hj212Server.builder().port(0).build();
        assertFalse(off.getTcpServer().isRawRecording());
        assertNotNull(off.getTcpServer().getRawRecorder());
        Hj212Server on = Hj212Server.builder().port(0).rawRecording(true).build();
        assertTrue(on.getTcpServer().isRawRecording());
    }
}
