package io.github.xiaowuiot.protocol.jt809.codec;

/**
 * 809 的数据体加密：一个简单的流加密，加密和解密是同一个运算（异或）。
 * <pre>
 * key = 数据头里的"数据加密的密钥"，为 0 时当作 1
 * 对每个字节：key = IA1 × (key mod M1) + IC1；byte ^= (key >> 20) 的低 8 位
 * </pre>
 * M1、IA1、IC1 由上级平台分配，两边必须一致。所有运算都是 32 位无符号整数，Java 里用 long 再截断。
 */
public final class Jt809Crypto {

    private static final long UINT32 = 0xFFFFFFFFL;

    private Jt809Crypto() {
    }

    public static void apply(byte[] data, long key, long m1, long ia1, long ic1) {
        long k = key & UINT32;
        if (k == 0) {
            k = 1;
        }
        // 标准的参考实现：M1 为 0 时按 1 取模（结果每次都是 IC1），不是"不取模"
        long mod = (m1 & UINT32) == 0 ? 1 : m1 & UINT32;
        for (int i = 0; i < data.length; i++) {
            k = (ia1 * (k % mod) + ic1) & UINT32;
            data[i] ^= (byte) ((k >>> 20) & 0xFF);
        }
    }
}
