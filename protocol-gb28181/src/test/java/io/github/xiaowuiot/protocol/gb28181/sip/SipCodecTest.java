package io.github.xiaowuiot.protocol.gb28181.sip;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SipCodecTest {

    /** 设备首次注册（不带 Authorization），28181 常见写法 */
    static final String REGISTER = "REGISTER sip:34020000002000000001@3402000000 SIP/2.0\r\n"
            + "Via: SIP/2.0/UDP 192.168.1.64:5060;rport;branch=z9hG4bK1371463273\r\n"
            + "From: <sip:34020000001320000001@3402000000>;tag=2043466181\r\n"
            + "To: <sip:34020000001320000001@3402000000>\r\n"
            + "Call-ID: 1011047669\r\n"
            + "CSeq: 1 REGISTER\r\n"
            + "Contact: <sip:34020000001320000001@192.168.1.64:5060>\r\n"
            + "Max-Forwards: 70\r\n"
            + "User-Agent: IP Camera\r\n"
            + "Expires: 3600\r\n"
            + "Content-Length: 0\r\n\r\n";

    static final String KEEPALIVE_BODY = "<?xml version=\"1.0\" encoding=\"GB2312\"?>\r\n"
            + "<Notify>\r\n<CmdType>Keepalive</CmdType>\r\n<SN>43</SN>\r\n"
            + "<DeviceID>34020000001320000001</DeviceID>\r\n<Status>OK</Status>\r\n</Notify>\r\n";

    @Test
    void parseRegister() {
        SipMessage m = SipCodec.parse(REGISTER.getBytes(StandardCharsets.UTF_8));
        assertTrue(m.isRequest());
        SipRequest r = (SipRequest) m;
        assertEquals("REGISTER", r.method());
        assertEquals("sip:34020000002000000001@3402000000", r.requestUri());
        assertEquals("34020000001320000001", r.from().user());
        assertEquals("2043466181", r.from().tag());
        assertNull(r.to().tag());
        assertEquals("1011047669", r.callId());
        assertEquals(1, r.cseq().seq());
        assertEquals("REGISTER", r.cseq().method());
        assertEquals(3600, r.expires());
        Via via = r.topVia();
        assertEquals("UDP", via.transport());
        assertEquals("192.168.1.64", via.host());
        assertEquals(5060, via.port());
        assertEquals("z9hG4bK1371463273", via.branch());
        assertEquals("", via.rport());
        assertEquals(0, r.body().length);
        assertArrayEquals(REGISTER.getBytes(StandardCharsets.UTF_8), r.wire());
    }

    @Test
    void parseMessageWithBodyCompactHeadersAndFolding() {
        byte[] body = KEEPALIVE_BODY.getBytes(StandardCharsets.UTF_8);
        String text = "MESSAGE sip:34020000002000000001@3402000000 SIP/2.0\r\n"
                + "v: SIP/2.0/UDP 192.168.1.64:5060;rport;branch=z9hG4bK1\r\n"
                + "f: <sip:34020000001320000001@3402000000>;tag=1\r\n"
                + "t: <sip:34020000002000000001@3402000000>\r\n"
                + "i: 99\r\n"
                + "CSeq: 20 MESSAGE\r\n"
                + "c: Application/MANSCDP+xml\r\n"
                + "User-Agent: Some\r\n Camera\r\n"
                + "l: " + body.length + "\r\n\r\n" + KEEPALIVE_BODY;
        SipMessage m = SipCodec.parse(text.getBytes(StandardCharsets.UTF_8));
        assertEquals("99", m.callId());
        assertEquals("Application/MANSCDP+xml", m.contentType());
        assertEquals("Some Camera", m.header("user-agent"));
        assertArrayEquals(body, m.body());
    }

    @Test
    void contentLengthLimitsBodyAndToleratesLf() {
        String text = "SIP/2.0 200 OK\n"
                + "Via: SIP/2.0/UDP 10.0.0.1:5060;branch=z9hG4bKabc\n"
                + "CSeq: 2 MESSAGE\n"
                + "Content-Length: 3\n\nabcdef";
        SipResponse r = (SipResponse) SipCodec.parse(text.getBytes(StandardCharsets.UTF_8));
        assertEquals(200, r.status());
        assertEquals("OK", r.reason());
        assertEquals("abc", new String(r.body(), StandardCharsets.UTF_8));
    }

    @Test
    void encodeRoundTripAndResponse() {
        SipRequest r = (SipRequest) SipCodec.parse(REGISTER.getBytes(StandardCharsets.UTF_8));
        SipResponse resp = r.createResponse(401, null, "77");
        resp.addHeader(SipHeaders.WWW_AUTHENTICATE, "Digest realm=\"3402000000\",nonce=\"n\"");
        SipResponse back = (SipResponse) SipCodec.parse(resp.encode());
        assertEquals(401, back.status());
        assertEquals("Unauthorized", back.reason());
        assertEquals("77", back.to().tag());
        assertEquals("z9hG4bK1371463273", back.topVia().branch());
        assertEquals("1 REGISTER", back.header("CSeq"));
        assertEquals("0", back.header(SipHeaders.CONTENT_LENGTH));
    }

    @Test
    void bodySetsLength() {
        SipRequest r = new SipRequest("MESSAGE", "sip:a@b");
        r.body("Application/MANSCDP+xml", "<x/>".getBytes(StandardCharsets.UTF_8));
        String text = r.toString();
        assertTrue(text.contains("Content-Length: 4\r\n"));
        assertTrue(text.endsWith("\r\n\r\n<x/>"));
    }

    @Test
    void addresses() {
        SipAddress a = SipAddress.parse("\"Camera 1\" <sip:34020000001320000001@192.168.1.64:5060;transport=udp>;tag=abc");
        assertEquals("Camera 1", a.display());
        assertEquals("34020000001320000001", a.user());
        assertEquals("192.168.1.64", a.uri().host());
        assertEquals(5060, a.uri().port());
        assertEquals("udp", a.uri().param("transport"));
        assertEquals("abc", a.tag());
        SipAddress b = SipAddress.parse("sip:34020000001320000001@3402000000;tag=9");
        assertEquals("9", b.tag());
        assertEquals("3402000000", b.uri().host());
        assertEquals(-1, b.uri().port());
    }

    @Test
    void multipleViaInOneHeader() {
        SipMessage m = new SipResponse(200, null).addHeader("Via",
                "SIP/2.0/UDP a:1;branch=z9hG4bKfirst, SIP/2.0/UDP b:2;branch=z9hG4bKsecond");
        assertEquals("z9hG4bKfirst", m.topVia().branch());
    }

    @Test
    void rejectsGarbage() {
        assertThrows(SipParseException.class, () -> SipCodec.parse("hello".getBytes(StandardCharsets.UTF_8)));
        assertThrows(SipParseException.class,
                () -> SipCodec.parse("FOO bar\r\n\r\n".getBytes(StandardCharsets.UTF_8)));
    }
}
