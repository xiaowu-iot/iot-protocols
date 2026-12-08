package io.github.xiaowuiot.protocol.gb28181.sip;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DigestAuthTest {

    /** RFC 2617 3.5 的例子 */
    @Test
    void rfc2617Md5WithQop() {
        String r = DigestAuth.response("MD5", "Mufasa", "testrealm@host.com", "Circle Of Life",
                "dcd98b7102dd2f0e8b11d0f600bfb0c093", "GET", "/dir/index.html", "auth", "00000001", "0a4f113b");
        assertEquals("6629fae49393a05397450978507c4ef1", r);
    }

    /** RFC 7616 3.9.1 的例子（MD5 和 SHA-256 两个算法） */
    @Test
    void rfc7616Sha256AndMd5() {
        String nonce = "7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v";
        String cnonce = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ";
        assertEquals("753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1",
                DigestAuth.response("SHA-256", "Mufasa", "http-auth@example.org", "Circle of Life", nonce, "GET",
                        "/dir/index.html", "auth", "00000001", cnonce));
        assertEquals("8ca523f5e9506fed4657c9700eebdbec",
                DigestAuth.response("MD5", "Mufasa", "http-auth@example.org", "Circle of Life", nonce, "GET",
                        "/dir/index.html", "auth", "00000001", cnonce));
    }

    @Test
    void registerWithoutQopRoundTrip() {
        String header = DigestAuth.authorization("MD5", "34020000001320000001", "3402000000", "12345678", "abc123",
                "REGISTER", "sip:34020000002000000001@3402000000");
        Map<String, String> p = DigestAuth.parse(header);
        assertEquals("34020000001320000001", p.get("username"));
        assertEquals("sip:34020000002000000001@3402000000", p.get("uri"));
        assertTrue(DigestAuth.verify("REGISTER", p, "12345678"));
        assertFalse(DigestAuth.verify("REGISTER", p, "wrong"));

        String sha = DigestAuth.authorization("SHA-256", "34020000001320000001", "3402000000", "12345678", "n2",
                "REGISTER", "sip:34020000002000000001@3402000000");
        Map<String, String> ps = DigestAuth.parse(sha);
        assertEquals(64, ps.get("response").length());
        assertTrue(DigestAuth.verify("REGISTER", ps, "12345678"));
    }

    @Test
    void parseQuotedWithCommas() {
        Map<String, String> p = DigestAuth.parse("Digest username=\"a,b\", realm=\"r\",nonce=\"n\", algorithm=MD5");
        assertEquals("a,b", p.get("username"));
        assertEquals("MD5", p.get("algorithm"));
    }

    @Test
    void unknownAlgorithmFailsVerification() {
        Map<String, String> p = DigestAuth.parse(
                "Digest username=\"u\",realm=\"r\",nonce=\"n\",uri=\"sip:x\",response=\"00\",algorithm=SHA-512-256");
        assertFalse(DigestAuth.verify("REGISTER", p, "x"));
    }

    @Test
    void clientAuthorizationFollowsChallenge() {
        Map<String, String> plain = DigestAuth.parse(DigestAuth.challenge("3401000000", "n1", "SHA-256", null, false));
        Map<String, String> a = DigestAuth.parse(DigestAuth.authorization(plain, "34020000002000000001", "pw",
                "REGISTER", "sip:34010000002000000001@3401000000"));
        assertEquals("SHA-256", a.get("algorithm"));
        assertFalse(a.containsKey("qop"));
        assertTrue(DigestAuth.verify("REGISTER", a, "pw"));

        Map<String, String> qop = DigestAuth.parse(
                "Digest realm=\"3401000000\",nonce=\"n2\",qop=\"auth,auth-int\",opaque=\"op\"");
        Map<String, String> b = DigestAuth.parse(DigestAuth.authorization(qop, "u", "pw", "REGISTER", "sip:x"));
        assertEquals("MD5", b.get("algorithm"));
        assertEquals("auth", b.get("qop"));
        assertEquals("00000001", b.get("nc"));
        assertEquals("op", b.get("opaque"));
        assertTrue(DigestAuth.verify("REGISTER", b, "pw"));
        assertFalse(DigestAuth.verify("REGISTER", b, "other"));
    }

    @Test
    void challengeFormat() {
        assertEquals("Digest realm=\"3402000000\",nonce=\"abc\",algorithm=SHA-256",
                DigestAuth.challenge("3402000000", "abc", "SHA-256", null, false));
    }
}
