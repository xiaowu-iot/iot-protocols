package io.github.xiaowuiot.protocol.gb28181.sip;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SipFrameDecoderTest {

    private static String message(String callId, String body) {
        return "MESSAGE sip:34020000002000000001@3402000000 SIP/2.0\r\n"
                + "Via: SIP/2.0/TCP 192.168.1.64:5060;branch=z9hG4bK" + callId + "\r\n"
                + "Call-ID: " + callId + "\r\n"
                + "CSeq: 1 MESSAGE\r\n"
                + "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body;
    }

    @Test
    void stickyAndSplitPackets() {
        EmbeddedChannel ch = new EmbeddedChannel(new SipFrameDecoder());
        String all = "\r\n\r\n" + message("a", "<x>1</x>") + message("b", "<y>中文</y>") + "\r\n" + message("c", "");
        byte[] bytes = all.getBytes(StandardCharsets.UTF_8);
        // 拆成 7 字节一段喂进去
        for (int i = 0; i < bytes.length; i += 7) {
            ch.writeInbound(Unpooled.wrappedBuffer(bytes, i, Math.min(7, bytes.length - i)));
        }
        SipMessage a = ch.readInbound();
        SipMessage b = ch.readInbound();
        SipMessage c = ch.readInbound();
        assertEquals("a", a.callId());
        assertEquals("<x>1</x>", new String(a.body(), StandardCharsets.UTF_8));
        assertEquals("b", b.callId());
        assertEquals("<y>中文</y>", new String(b.body(), StandardCharsets.UTF_8));
        assertEquals("c", c.callId());
        assertEquals(0, c.body().length);
        assertNull(ch.readInbound());
    }
}
