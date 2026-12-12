package io.github.xiaowuiot.protocol.hj212;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 附录 A.2 的数据段加密：原文印出的密文逐字节核对
 */
class AppendixASm4Test {

    private static final Map<String, String> A = AppendixFixtures.appendixA();
    private static final byte[] KEY = Hj212Crypto.key("0000000000000000");

    @Test
    void sm4StandardVector() {
        // GB/T 32907 附录 A 示例 1
        byte[] key = AppendixFixtures.hexBytes("01 23 45 67 89 ab cd ef fe dc ba 98 76 54 32 10");
        byte[] cipher = Sm4.encryptEcb(key, key);
        assertArrayEquals(AppendixFixtures.hexBytes("68 1e df 34 d2 06 96 5e 86 b3 e9 4f 53 6e 42 46"), cipher);
        assertArrayEquals(key, Sm4.decryptEcb(key, cipher));
    }

    /**
     * 示例 2：CP 内容 208 字节，正好 13 组，全部是密文
     */
    @Test
    void example2AllThirteenBlocks() {
        byte[] plain = data("A2_EX1");
        byte[] cipher = Hj212Crypto.encrypt(plain, KEY);
        int cp = cpStart(plain);
        assertEquals(208, plain.length - 2 - cp);
        byte[] printed = AppendixFixtures.hexBytes(A.get("A2_EX2_CIPHER"));
        assertEquals(13 * 16, printed.length);
        assertArrayEquals(printed, Arrays.copyOfRange(cipher, cp, cp + printed.length));
        assertEquals("&&", new String(cipher, cipher.length - 2, 2, StandardCharsets.US_ASCII));
    }

    /**
     * 示例 4：CP 内容 147 字节，9 组密文，最后 3 字节 g=N 不足一组，保持明文
     */
    @Test
    void example4NineBlocksAndPlainTail() {
        byte[] plain = data("A2_EX3");
        byte[] cipher = Hj212Crypto.encrypt(plain, KEY);
        int cp = cpStart(plain);
        assertEquals(147, plain.length - 2 - cp);
        byte[] printed = AppendixFixtures.hexBytes(A.get("A2_EX4_CIPHER"));
        assertEquals(9 * 16, printed.length);
        assertArrayEquals(printed, Arrays.copyOfRange(cipher, cp, cp + printed.length));
        assertEquals(A.get("A2_EX4_TAIL") + "&&",
                new String(cipher, cp + printed.length, cipher.length - cp - printed.length, StandardCharsets.US_ASCII));
    }

    /**
     * 两个示例前 80 字节明文一样，前 5 组密文也一样（ECB 模式的特点）
     */
    @Test
    void examples2And4ShareFirstFiveBlocks() {
        byte[] ex2 = AppendixFixtures.hexBytes(A.get("A2_EX2_CIPHER"));
        byte[] ex4 = AppendixFixtures.hexBytes(A.get("A2_EX4_CIPHER"));
        assertArrayEquals(Arrays.copyOf(ex2, 80), Arrays.copyOf(ex4, 80));
    }

    @Test
    void decryptRestoresPlain() {
        for (String name : new String[]{"A2_EX1", "A2_EX3"}) {
            byte[] plain = data(name);
            assertArrayEquals(plain, Hj212Crypto.decrypt(Hj212Crypto.encrypt(plain, KEY), KEY));
        }
    }

    /**
     * 含汉字的日志：按 UTF-8 字节分组，汉字可能被切在两组之间，解密后照样还原
     */
    @Test
    void chineseLogRoundTripByUtf8Bytes() {
        String data = "QN=20240601085857223;ST=32;CN=3020;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&DataTime=20240601085857;PolId=w01018;i11001-Info=//清洗管路，更换试剂；校准完成//&&";
        byte[] plain = data.getBytes(StandardCharsets.UTF_8);
        byte[] cipher = Hj212Crypto.encrypt(plain, KEY);
        assertEquals(plain.length, cipher.length);
        byte[] back = Hj212Crypto.decrypt(cipher, KEY);
        assertEquals(data, new String(back, StandardCharsets.UTF_8));
    }

    private static byte[] data(String name) {
        String frame = A.get(name);
        return frame.substring(6, frame.length() - 4).getBytes(StandardCharsets.UTF_8);
    }

    private static int cpStart(byte[] data) {
        return new String(data, StandardCharsets.US_ASCII).indexOf("CP=&&") + 5;
    }
}
