package io.github.xiaowuiot.protocol.gb28181.sdp;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SdpTest {

    @Test
    void offerUdp() {
        String s = Sdp.offer("Play", "34020000002000000001", "192.168.1.10", 30000, "0200000001",
                MediaTransport.UDP).toString();
        assertTrue(s.startsWith("v=0\r\no=34020000002000000001 0 0 IN IP4 192.168.1.10\r\ns=Play\r\n"
                + "c=IN IP4 192.168.1.10\r\nt=0 0\r\nm=video 30000 RTP/AVP 96 98 97 99\r\na=recvonly\r\n"
                + "a=rtpmap:96 PS/90000\r\n"));
        assertTrue(s.endsWith("y=0200000001\r\n"));
        assertTrue(!s.contains("setup"));
    }

    @Test
    void offerTcpPassive() {
        Sdp sdp = Sdp.offer("Play", "34020000002000000001", "10.0.0.1", 10000, "0200000002",
                MediaTransport.TCP_PASSIVE);
        assertTrue(sdp.toString().contains("m=video 10000 TCP/RTP/AVP 96 98 97 99\r\n"));
        assertEquals("passive", sdp.attribute("setup"));
        assertEquals("", sdp.attribute("recvonly"));
        assertEquals(MediaTransport.TCP_PASSIVE, sdp.transport());
    }

    /** 设备的应答 SDP（TCP 主动推流） */
    @Test
    void parseDeviceAnswer() {
        String answer = "v=0\r\no=34020000001320000001 0 0 IN IP4 192.168.1.64\r\ns=Play\r\n"
                + "c=IN IP4 192.168.1.64\r\nt=0 0\r\nm=video 15060 TCP/RTP/AVP 96\r\na=sendonly\r\n"
                + "a=rtpmap:96 PS/90000\r\na=setup:active\r\na=connection:new\r\ny=0200000002\r\nf=\r\n";
        Sdp sdp = Sdp.parse(answer);
        assertEquals("192.168.1.64", sdp.connectionAddress());
        assertEquals(15060, sdp.mediaPort());
        assertEquals(MediaTransport.TCP_ACTIVE, sdp.transport());
        assertEquals("0200000002", sdp.ssrc());
        assertEquals("Play", sdp.sessionName());
    }

    @Test
    void ssrcAllocator() {
        SsrcAllocator a = new SsrcAllocator("3402000000");
        String first = a.allocate(false);
        assertEquals("0200000001", first);
        assertEquals("1200000002", a.allocate(true));
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            assertTrue(seen.add(a.allocate(false)));
        }
        a.release(first);
        assertEquals(101, a.inUse());
    }

    @Test
    void answerForUdpAndTcp() {
        Sdp udp = Sdp.parse(Sdp.answer("Play", "34020000001310000001", "10.0.0.5", 30000, "0100000001",
                MediaTransport.UDP).encode());
        assertEquals("10.0.0.5", udp.connectionAddress());
        assertEquals(30000, udp.mediaPort());
        assertEquals(MediaTransport.UDP, udp.transport());
        assertEquals("0100000001", udp.ssrc());
        assertEquals("", udp.attribute("sendonly"));
        assertEquals("PS/90000", udp.attribute("rtpmap").substring(3));

        // 点播方被动监听 → 这边主动去连；点播方主动来连 → 这边被动监听
        Sdp active = Sdp.answer("Play", "c", "10.0.0.5", 30000, null, MediaTransport.TCP_PASSIVE);
        assertEquals(MediaTransport.TCP_ACTIVE, active.transport());
        assertEquals(null, active.ssrc());
        Sdp passive = Sdp.answer("Play", "c", "10.0.0.5", 30000, "1", MediaTransport.TCP_ACTIVE);
        assertEquals(MediaTransport.TCP_PASSIVE, passive.transport());
    }
}
