package io.github.xiaowuiot.protocol.gb28181.sip;

import java.security.SecureRandom;

/**
 * branch、tag、Call-ID、nonce 生成。用 SecureRandom：nonce 要不可预测，其他的顺带也是。
 */
public final class SipIds {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private SipIds() {
    }

    public static String branch() {
        return Via.MAGIC + hex(8);
    }

    public static String tag() {
        // 不少设备只认数字 tag，用 9 位数字
        return String.valueOf(100000000 + RANDOM.nextInt(900000000));
    }

    public static String callId(String host) {
        return hex(12) + "@" + host;
    }

    /** 摘要认证的 nonce：16 字节随机数的十六进制 */
    public static String nonce() {
        return hex(16);
    }

    public static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        char[] out = new char[bytes * 2];
        for (int i = 0; i < bytes; i++) {
            out[i * 2] = HEX[(b[i] >> 4) & 0xF];
            out[i * 2 + 1] = HEX[b[i] & 0xF];
        }
        return new String(out);
    }

    static int nextInt(int bound) {
        return RANDOM.nextInt(bound);
    }
}
