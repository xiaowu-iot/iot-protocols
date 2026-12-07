package io.github.xiaowuiot.protocol.gb28181.sip;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * HTTP 摘要认证（RFC 2617 / RFC 7616 / RFC 8760），SIP 注册鉴权用。
 * <pre>
 * HA1 = H(username:realm:password)                 （-sess：H(H(username:realm:password):nonce:cnonce)）
 * HA2 = H(method:uri)
 * response = H(HA1:nonce:HA2)                       （无 qop）
 * response = H(HA1:nonce:nc:cnonce:qop:HA2)         （qop=auth）
 * </pre>
 * H 按 algorithm 取 MD5 或 SHA-256（结果都是小写十六进制）。algorithm 缺省按 MD5。
 * 两版标准分别要求哪种算法见版本差异清单；这里两种都支持，校验时按设备在 Authorization 里声明的算法计算。
 */
public final class DigestAuth {

    public static final String MD5 = "MD5";
    public static final String SHA_256 = "SHA-256";

    private DigestAuth() {
    }

    /** Authorization / WWW-Authenticate 头里的参数（去掉开头的 Digest），键统一小写。 */
    public static Map<String, String> parse(String header) {
        String h = header.trim();
        if (h.regionMatches(true, 0, "Digest", 0, 6)) {
            h = h.substring(6).trim();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String part : Params.splitOutsideQuotes(h, ',')) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            out.put(p.substring(0, eq).trim().toLowerCase(Locale.ROOT), Params.unquote(p.substring(eq + 1).trim()));
        }
        return out;
    }

    /** 平台发给设备的挑战：{@code Digest realm="...",nonce="...",algorithm=MD5}。qop 为空时不带（不少设备不支持 qop）。 */
    public static String challenge(String realm, String nonce, String algorithm, String qop, boolean stale) {
        StringBuilder sb = new StringBuilder("Digest realm=\"").append(realm).append("\",nonce=\"").append(nonce)
                .append('"');
        if (algorithm != null) {
            sb.append(",algorithm=").append(algorithm);
        }
        if (qop != null && !qop.isEmpty()) {
            sb.append(",qop=\"").append(qop).append('"');
        }
        if (stale) {
            sb.append(",stale=TRUE");
        }
        return sb.toString();
    }

    /**
     * 按 Authorization 里的参数算出应有的 response。
     *
     * @param method   请求方法（REGISTER）
     * @param params   {@link #parse} 的结果
     * @param password 设备密码
     */
    public static String expectedResponse(String method, Map<String, String> params, String password) {
        String algorithm = params.containsKey("algorithm") ? params.get("algorithm") : MD5;
        return response(algorithm, params.get("username"), params.get("realm"), password, params.get("nonce"),
                method, params.get("uri"), params.get("qop"), params.get("nc"), params.get("cnonce"));
    }

    /** 校验 Authorization：用户名、realm、nonce 由调用方另外核对，这里只比对 response（常量时间）。 */
    public static boolean verify(String method, Map<String, String> params, String password) {
        String actual = params.get("response");
        if (actual == null || params.get("nonce") == null || params.get("uri") == null) {
            return false;
        }
        String expected;
        try {
            expected = expectedResponse(method, params, password);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                actual.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * 客户端算 response（模拟设备、测试用）。
     *
     * @param qop 为空表示不用 qop（这时 nc、cnonce 忽略）
     */
    public static String response(String algorithm, String username, String realm, String password, String nonce,
                                  String method, String uri, String qop, String nc, String cnonce) {
        String alg = algorithm == null ? MD5 : algorithm.trim();
        boolean sess = alg.toLowerCase(Locale.ROOT).endsWith("-sess");
        String base = sess ? alg.substring(0, alg.length() - 5) : alg;
        String ha1 = hash(base, username + ":" + realm + ":" + password);
        if (sess) {
            ha1 = hash(base, ha1 + ":" + nonce + ":" + cnonce);
        }
        String ha2 = hash(base, method + ":" + uri);
        if (qop != null && !qop.isEmpty()) {
            return hash(base, ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + ha2);
        }
        return hash(base, ha1 + ":" + nonce + ":" + ha2);
    }

    /** 设备端的 Authorization 头（模拟设备、测试用）。 */
    public static String authorization(String algorithm, String username, String realm, String password,
                                       String nonce, String method, String uri) {
        String resp = response(algorithm, username, realm, password, nonce, method, uri, null, null, null);
        return "Digest username=\"" + username + "\",realm=\"" + realm + "\",nonce=\"" + nonce + "\",uri=\"" + uri
                + "\",response=\"" + resp + "\",algorithm=" + (algorithm == null ? MD5 : algorithm);
    }

    static String hash(String algorithm, String text) {
        String jca;
        if (algorithm.equalsIgnoreCase(MD5)) {
            jca = "MD5";
        } else if (algorithm.equalsIgnoreCase(SHA_256)) {
            jca = "SHA-256";
        } else {
            throw new IllegalArgumentException("不支持的摘要算法：" + algorithm);
        }
        try {
            byte[] d = MessageDigest.getInstance(jca).digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
