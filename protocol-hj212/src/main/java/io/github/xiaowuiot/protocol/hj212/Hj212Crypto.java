package io.github.xiaowuiot.protocol.hj212;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/**
 * HJ212-2025 的数据段加密（标准 6.4 和附录 A.2）。
 * <ul>
 *     <li>算法 SM4，密钥 16 字节，ECB 模式，不填充</li>
 *     <li>只加密 {@code CP=&&} 和结尾 {@code &&} 之间的内容；每 16 字节一组，最后不足 16 字节的部分保持明文</li>
 *     <li>先按明文算长度和 CRC、组好包，再把 CP 内容替换成密文。所以密文和明文一样长，长度字段、CRC 都是明文的</li>
 *     <li>接收方先解密，再校验 CRC</li>
 * </ul>
 * 密文是原始字节，直接替换在报文里（附录 A.2 的示例把它写成 {0xE4,0x3E,...} 只是为了印出来看）。
 * 报文里没有"是否加密"的标志位，按 6.4.4 靠命令和方向区分（{@link #mustEncrypt(String, Direction, int)}）：
 * 现场机发的 2000~2999、3020 加密，1014 两个方向都加密，其他命令（包括平台下发的 2xxx 请求、9011~9015）不加密。
 * 接收时不能只靠"明文 CRC 对不上"判断：CRC 只有 256 种取值，约 1/256 的密文报文按明文算 CRC 也对得上，
 * 解码器的判断见 {@code Hj212Codecs.Decoder}。
 * <p>
 * 密钥（NewSK）在报文里是 16 个字符（0~9、a~z、A~Z），按 ASCII 取字节就是 SM4 的 16 字节密钥；
 * 附录 A.2 的示例密钥是 16 个 0x30，也就是字符串 "0000000000000000"。
 */
public final class Hj212Crypto {

    public static final int KEY_LENGTH = 16;

    private static final String KEY_CHARS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] CP_START = Hj212Format.CP_START.getBytes(StandardCharsets.US_ASCII);

    private Hj212Crypto() {
    }

    /**
     * 报文方向
     */
    public enum Direction {
        /** 现场机 → 上位机 */
        UPLINK,
        /** 上位机 → 现场机 */
        DOWNLINK
    }

    /**
     * 只看 CN：2000~2999、1014、3020 都算要加密，不分方向。
     *
     * @deprecated 平台下发的 2xxx、3020 请求按这个方法也会被加密，和 6.4.4 不符，用 {@link #mustEncrypt(String, Direction, int)}
     */
    @Deprecated
    public static boolean mustEncrypt(String cn) {
        return cn != null && (cn.startsWith("2") && cn.length() == 4 || Hj212Commands.SECRET_KEY.equals(cn)
                || Hj212Commands.GET_INFO.equals(cn));
    }

    /**
     * 标准 6.4.4：现场机发送的 2000~2999、3020 加密；1014 两个方向都加密（附录 C.7 现场机获取新密钥、C.8 上位机下发新密钥，
     * 都用旧密钥）；其他命令无须加密（请求应答、执行结果、通知应答、数据应答、心跳都是明文）。2025 之前的版本没有加密。
     *
     * @param version Flag 里的版本号
     */
    public static boolean mustEncrypt(String cn, Direction direction, int version) {
        if (cn == null || version < Hj212Packet.VERSION_2025) {
            return false;
        }
        if (Hj212Commands.SECRET_KEY.equals(cn)) {
            return true;
        }
        return direction == Direction.UPLINK
                && (cn.length() == 4 && cn.charAt(0) == '2' || Hj212Commands.GET_INFO.equals(cn));
    }

    /**
     * 数据段像不像是加密过的：CP 内容的第一组 16 字节里有控制字符、或者不是合法的 UTF-8，就判为密文。
     * 明文的 CP 是 ASCII（日志可以有汉字，也是合法 UTF-8）；随机密文 16 个字节全落在可打印范围的概率不到百万分之一。
     * CP 内容不足 16 字节时按规定不加密，返回 false
     *
     * @param dataSegment 数据段（不含 ##、长度、CRC）
     */
    public static boolean looksLikeCiphertext(byte[] dataSegment) {
        int start = indexOf(dataSegment, CP_START);
        if (start < 0) {
            return false;
        }
        start += CP_START.length;
        int end = start + 16;
        if (end > dataSegment.length - 2) {
            return false;
        }
        int i = start;
        while (i < end) {
            int b = dataSegment[i] & 0xFF;
            if (b < 0x20 || b == 0x7F) {
                return true;
            }
            if (b < 0x80) {
                i++;
                continue;
            }
            int len = b >= 0xC2 && b <= 0xDF ? 2 : b >= 0xE0 && b <= 0xEF ? 3 : b >= 0xF0 && b <= 0xF4 ? 4 : 0;
            if (len == 0) {
                return true;
            }
            for (int k = 1; k < len; k++) {
                if (i + k >= end) {
                    // 汉字被切在组的末尾，剩下的字节在下一组
                    return false;
                }
                int c = dataSegment[i + k] & 0xFF;
                if (c < 0x80 || c > 0xBF) {
                    return true;
                }
            }
            i += len;
        }
        return false;
    }

    /**
     * 报文里的 16 位密钥字符串 → SM4 密钥
     */
    public static byte[] key(String text) {
        if (text == null || text.length() != KEY_LENGTH) {
            throw new IllegalArgumentException("密钥要 16 个字符");
        }
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * 随机生成一个新密钥（标准 6.4.3：随机产生，不能是固定值、顺序值）
     */
    public static String newKey() {
        StringBuilder sb = new StringBuilder(KEY_LENGTH);
        for (int i = 0; i < KEY_LENGTH; i++) {
            sb.append(KEY_CHARS.charAt(RANDOM.nextInt(KEY_CHARS.length())));
        }
        return sb.toString();
    }

    /**
     * 加密数据段（明文字节）。返回新数组，长度不变
     */
    public static byte[] encrypt(byte[] data, byte[] key) {
        return transform(data, key, true);
    }

    /**
     * 解密数据段（报文里收到的字节）。返回新数组，长度不变
     */
    public static byte[] decrypt(byte[] data, byte[] key) {
        return transform(data, key, false);
    }

    private static byte[] transform(byte[] data, byte[] key, boolean encrypt) {
        int start = indexOf(data, CP_START);
        int end = data.length - 2;
        if (start < 0 || end < start + CP_START.length || data[end] != '&' || data[end + 1] != '&') {
            throw new IllegalArgumentException("找不到 CP=&&...&&");
        }
        start += CP_START.length;
        int blocks = (end - start) / 16 * 16;
        byte[] out = data.clone();
        if (blocks > 0) {
            byte[] part = new byte[blocks];
            System.arraycopy(data, start, part, 0, blocks);
            byte[] done = encrypt ? Sm4.encryptEcb(key, part) : Sm4.decryptEcb(key, part);
            System.arraycopy(done, 0, out, start, blocks);
        }
        return out;
    }

    private static int indexOf(byte[] data, byte[] target) {
        outer:
        for (int i = 0; i <= data.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
