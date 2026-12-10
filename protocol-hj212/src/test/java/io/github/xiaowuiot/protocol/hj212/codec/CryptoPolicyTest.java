package io.github.xiaowuiot.protocol.hj212.codec;

import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs.KeyLookup;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto.Direction;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 加密按方向（6.4.4）和设备登记判断
 */
class CryptoPolicyTest {

    static final String MN = "010000A8900016F000169DC0";
    static final byte[] KEY = Hj212Crypto.key("0000000000000000");
    static final byte[] OLD_KEY = Hj212Crypto.key("9999999999999999");

    static final String DATA_2011 = "QN=20240601085857223;ST=32;CN=2011;PW=123456;MN=" + MN + ";Flag=8;"
            + "CP=&&DataTime=20240601085857;w01018-Rtd=40.1,w01018-Flag=N;w21003-Rtd=1.25,w21003-Flag=N&&";

    @ParameterizedTest(name = "CN={0} {1} 版本={2} → {3}")
    @CsvSource({
            "2011, UPLINK, 2, true", "2011, DOWNLINK, 2, false",
            "2051, UPLINK, 2, true", "2061, DOWNLINK, 2, false",
            "2999, UPLINK, 2, true",
            "3020, UPLINK, 2, true", "3020, DOWNLINK, 2, false",
            "1014, UPLINK, 2, true", "1014, DOWNLINK, 2, true",
            "9011, UPLINK, 2, false", "9012, UPLINK, 2, false", "9013, DOWNLINK, 2, false", "9014, DOWNLINK, 2, false",
            "9015, UPLINK, 2, false", "1001, UPLINK, 2, false", "1002, DOWNLINK, 2, false", "1011, UPLINK, 2, false",
            "1013, UPLINK, 2, false", "3015, UPLINK, 2, false", "3019, UPLINK, 2, false", "3021, DOWNLINK, 2, false",
            "2011, UPLINK, 1, false", "1014, DOWNLINK, 1, false", "2011, UPLINK, 0, false",
            "2011, UPLINK, 3, true"
    })
    void directionMatrix(String cn, Direction dir, int version, boolean expected) {
        assertEquals(expected, Hj212Crypto.mustEncrypt(cn, dir, version));
    }

    @Test
    @SuppressWarnings("deprecation")
    void legacyMustEncryptKeepsOldMeaning() {
        assertTrue(Hj212Crypto.mustEncrypt("2061"));
        assertTrue(Hj212Crypto.mustEncrypt("3020"));
        assertFalse(Hj212Crypto.mustEncrypt("9011"));
    }

    // ===== 解码：按设备登记 =====

    @Test
    void requiredAcceptsCiphertextOnly() {
        KeyLookup keys = lookup(KeyLookup.Mode.REQUIRED, KEY);
        Hj212Packet p = decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, frameEncrypted(DATA_2011, KEY));
        assertTrue(p.isEncrypted());
        assertEquals("40.1", p.getFactors().get("w01018").get("Rtd"));
        // 应加密的 2011 发成明文：默认丢弃
        assertNull(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, framePlain(DATA_2011)));
        // 也可以收下记异常
        Hj212Packet accepted = decode(keys, Hj212Codecs.PlaintextPolicy.ACCEPT_WITH_ANOMALY, framePlain(DATA_2011));
        assertFalse(accepted.isEncrypted());
        assertTrue(accepted.hasAnomaly(Hj212Anomaly.Type.PLAINTEXT_BUT_ENCRYPTION_REQUIRED));
        // 9011、心跳本来就是明文，照收
        assertNotNull(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT,
                framePlain("QN=20240601085857223;ST=91;CN=9011;PW=123456;MN=" + MN + ";Flag=8;CP=&&QnRtn=1&&")));
        assertNotNull(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT,
                framePlain("QN=20240601085857223;ST=32;CN=9015;PW=123456;MN=" + MN + ";Flag=9;CP=&&&&")));
        // 密钥不对：丢弃
        assertNull(decode(lookup(KeyLookup.Mode.REQUIRED, OLD_KEY), Hj212Codecs.PlaintextPolicy.REJECT, frameEncrypted(DATA_2011, KEY)));
    }

    /**
     * 密钥不对、CP 末尾不满 16 字节的部分是明文：附录 A 的 CRC 主要由末尾几个字节决定，错密钥解出来的乱码 CRC 也能对上。
     * 解出来的内容像密文（控制字符、非法 UTF-8）就算这把密钥不对，不能把乱码当数据交出去
     */
    @Test
    void wrongKeyWithPlaintextTailIsNotAccepted() {
        String data = "QN=20240601085857223;ST=31;CN=2011;PW=123456;MN=" + MN + ";Flag=9;CP=&&DataTime=20240601085857;"
                + "a21026-Rtd=27.80,a21026-Flag=N;a19001-Rtd=9.72,a19001-Flag=N&&";
        byte[] right = Hj212Crypto.key("1234567890abcdef");
        byte[] stale = Hj212Crypto.key("abcdefghijklmnop");
        byte[] plain = data.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] wrong = Hj212Crypto.decrypt(Hj212Crypto.encrypt(plain, right), stale);
        // 前提：这一对密钥下，错密钥解出来的乱码 CRC 和明文一样（CRC 每一步只带着上一步的高 8 位往下走，末尾相同的几个字节很容易让两条链合拢）
        assertEquals(io.github.xiaowuiot.protocol.codec.util.Checksums.crc16Hj212(plain),
                io.github.xiaowuiot.protocol.codec.util.Checksums.crc16Hj212(wrong));
        assertNull(decode(lookup(KeyLookup.Mode.REQUIRED, stale), Hj212Codecs.PlaintextPolicy.REJECT,
                frameEncrypted(data, right)));
        assertNull(decode(lookup(KeyLookup.Mode.OPTIONAL, stale), Hj212Codecs.PlaintextPolicy.REJECT,
                frameEncrypted(data, right)));
        // 过渡期新旧两把：错的那把排在前面也不误用，用对的那把解开
        Hj212Packet p = decode(lookup(KeyLookup.Mode.REQUIRED, stale, right), Hj212Codecs.PlaintextPolicy.REJECT,
                frameEncrypted(data, right));
        assertNotNull(p);
        assertEquals("27.80", p.getFactors().get("a21026").get("Rtd"));
    }

    @Test
    void optionalAcceptsBoth() {
        KeyLookup keys = lookup(KeyLookup.Mode.OPTIONAL, KEY);
        assertFalse(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, framePlain(DATA_2011)).isEncrypted());
        assertTrue(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, frameEncrypted(DATA_2011, KEY)).isEncrypted());
    }

    @Test
    void noneAcceptsPlaintextOnly() {
        KeyLookup keys = lookup(KeyLookup.Mode.NONE, KEY);
        assertNotNull(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, framePlain(DATA_2011)));
        assertNull(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, frameEncrypted(DATA_2011, KEY)));
    }

    /**
     * 不需要加密的报文 CRC 错了直接丢，不去试密钥（以前 9011 这类 CRC 错也去试解密，日志里混成解密失败）
     */
    @Test
    void noDecryptAttemptForPlainCommands() {
        AtomicInteger asked = new AtomicInteger();
        KeyLookup keys = mn -> {
            asked.incrementAndGet();
            return Collections.singletonList(KEY);
        };
        String ack = "QN=20240601085857223;ST=91;CN=9011;PW=123456;MN=" + MN + ";Flag=8;CP=&&QnRtn=1&&";
        byte[] bad = framePlain(ack);
        bad[bad.length - 3] = '0';
        bad[bad.length - 4] = '0';
        bad[bad.length - 5] = '0';
        bad[bad.length - 6] = '0';
        assertNull(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, bad));
        // 2017 版没有加密
        byte[] v2017 = frameEncrypted(DATA_2011.replace("Flag=8", "Flag=4"), KEY);
        assertNull(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, v2017));
        assertEquals(0, asked.get());
    }

    /**
     * 密钥更新过渡期：新旧两把，设备还在用旧钥时回调报出命中第 2 把
     */
    @Test
    void transitionKeys() {
        List<Integer> hits = new ArrayList<>();
        KeyLookup keys = new KeyLookup() {
            @Override
            public List<byte[]> keys(String mn) {
                return Arrays.asList(KEY, OLD_KEY);
            }

            @Override
            public Mode mode(String mn) {
                return Mode.REQUIRED;
            }

            @Override
            public void onDecrypted(String mn, int keyIndex) {
                hits.add(keyIndex);
            }
        };
        assertTrue(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, frameEncrypted(DATA_2011, OLD_KEY)).isEncrypted());
        assertTrue(decode(keys, Hj212Codecs.PlaintextPolicy.REJECT, frameEncrypted(DATA_2011, KEY)).isEncrypted());
        assertEquals(Arrays.asList(1, 0), hits);
        assertArrayEquals(KEY, keys.currentKey(MN));
    }

    /**
     * 现场机这一端（模拟器）：下行只有 1014 要解密
     */
    @Test
    void deviceRoleDecryptsDownlink1014() {
        KeyLookup keys = lookup(KeyLookup.Mode.REQUIRED, KEY);
        String set = "QN=20240601085857223;ST=32;CN=1014;PW=123456;MN=" + MN + ";Flag=9;"
                + "CP=&&SKCreateTime=20240601085857223;NewSK=1111111111111111&&";
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline(), keys, Hj212Codecs.Role.DEVICE, Hj212Codecs.PlaintextPolicy.REJECT);
            }
        });
        ch.writeInbound(Unpooled.wrappedBuffer(frameEncrypted(set, KEY)));
        Hj212Packet p = ch.readInbound();
        assertTrue(p.isEncrypted());
        assertEquals("1111111111111111", p.getParam("NewSK"));
        // 下行的 2061 请求是明文
        ch.writeInbound(Unpooled.wrappedBuffer(framePlain(DATA_2011.replace("CN=2011", "CN=2061"))));
        assertFalse(((Hj212Packet) ch.readInbound()).isEncrypted());
    }

    // ===== 下发 =====

    @Test
    void downlink1014UsesCurrentKeyAndFailsWithoutKey() throws Exception {
        Fixture f = new Fixture(lookup(KeyLookup.Mode.REQUIRED, KEY));
        f.up(frameEncrypted(DATA_2011, KEY));
        Map<String, String> sk = new LinkedHashMap<>();
        sk.put("SKCreateTime", "20240601085857223");
        sk.put("NewSK", "1111111111111111");
        f.sender.send(MN, Hj212Commands.SECRET_KEY, sk, 10);
        byte[] down = f.down();
        assertFalse(new String(down, StandardCharsets.ISO_8859_1).contains("NewSK"));
        assertTrue(decodeDevice(down, KEY).isEncrypted());

        // 没登记密钥：1014 不发，直接失败
        Fixture noKey = new Fixture(mn -> Collections.emptyList());
        noKey.up(framePlain(DATA_2011));
        CompletableFuture<Hj212CommandSender.Result> r = noKey.sender.send(MN, Hj212Commands.SECRET_KEY, sk, 10);
        ExecutionException e = assertThrows(ExecutionException.class, () -> r.get(1, TimeUnit.SECONDS));
        assertTrue(e.getCause() instanceof IllegalStateException);
        assertNull(noKey.ch.readOutbound());
    }

    /**
     * 以前每条报文都把会话里的密钥改成这条用的：心跳、9011 是明文，一来就把密钥清空，之后 1014 会明文发出新密钥
     */
    @Test
    void plaintextHeartbeatDoesNotClearKey() {
        Fixture f = new Fixture(lookup(KeyLookup.Mode.REQUIRED, KEY));
        f.up(frameEncrypted(DATA_2011, KEY));
        f.up(framePlain("QN=20240601085900000;ST=32;CN=9015;PW=123456;MN=" + MN + ";Flag=9;CP=&&&&"));
        assertNotNull(f.ch.readOutbound());
        f.up(framePlain("QN=20240601085900001;ST=91;CN=9011;PW=123456;MN=" + MN + ";Flag=8;CP=&&QnRtn=1&&"));
        Map<String, String> sk = new LinkedHashMap<>();
        sk.put("SKCreateTime", "20240601085857223");
        sk.put("NewSK", "1111111111111111");
        f.sender.send(MN, Hj212Commands.SECRET_KEY, sk, 10);
        byte[] down = f.down();
        assertFalse(new String(down, StandardCharsets.ISO_8859_1).contains("1111111111111111"));
    }

    @Test
    void keyChangedEventAfterExecSuccess() {
        Fixture f = new Fixture(lookup(KeyLookup.Mode.REQUIRED, KEY));
        List<String> changed = new ArrayList<>();
        f.sender.setKeyEvents((mn, newKey, time) -> changed.add(mn + "/" + newKey + "/" + time));
        f.up(frameEncrypted(DATA_2011, KEY));
        Map<String, String> sk = new LinkedHashMap<>();
        sk.put("SKCreateTime", "20240601085857223");
        sk.put("NewSK", "1111111111111111");
        f.sender.send(MN, Hj212Commands.SECRET_KEY, sk, 10);
        Hj212Packet req = decodeDevice(f.down(), KEY);
        f.up(framePlain(Hj212Format.format(req.reply(Hj212Commands.REQUEST_ACK).putParam("QnRtn", "1"))));
        assertTrue(changed.isEmpty());
        f.up(framePlain(Hj212Format.format(req.reply(Hj212Commands.EXEC_RESULT).putParam("ExeRtn", "1"))));
        assertEquals(Collections.singletonList(MN + "/1111111111111111/20240601085857223"), changed);
    }

    // ===== 统计：10 万条随机加密报文 =====

    /**
     * 旧做法"明文 CRC 对上就当明文"约 1/256 误判；REQUIRED 不看明文 CRC，OPTIONAL 加了密文特征检查，都应为 0
     */
    @Test
    void randomCiphertextIsNotMistakenForPlaintext() {
        Random random = new Random(20250601);
        KeyLookup required = lookup(KeyLookup.Mode.REQUIRED, KEY);
        KeyLookup optional = lookup(KeyLookup.Mode.OPTIONAL, KEY);
        int legacyWrong = 0;
        int requiredWrong = 0;
        int optionalWrong = 0;
        for (int n = 0; n < 100_000; n++) {
            String data = "QN=2024060108" + String.format("%07d", n) + ";ST=32;CN=2011;PW=123456;MN=" + MN + ";Flag=8;CP=&&DataTime=2024060108"
                    + String.format("%04d", random.nextInt(10000)) + ";w01018-Rtd=" + random.nextInt(100000) / 100.0
                    + ",w01018-Flag=N;w21003-Rtd=" + random.nextInt(10000) / 1000.0 + ",w21003-Flag=N&&";
            byte[] plain = data.getBytes(StandardCharsets.US_ASCII);
            int crc = Checksums.crc16Hj212(plain);
            byte[] cipher = Hj212Crypto.encrypt(plain, KEY);
            if (Checksums.crc16Hj212(cipher) == crc) {
                legacyWrong++;
            }
            if (!Arrays.equals(plain, Hj212Codecs.Decoder.resolve(cipher, crc, required, Hj212Codecs.Role.PLATFORM,
                    Hj212Codecs.PlaintextPolicy.REJECT).data)) {
                requiredWrong++;
            }
            if (!Arrays.equals(plain, Hj212Codecs.Decoder.resolve(cipher, crc, optional, Hj212Codecs.Role.PLATFORM,
                    Hj212Codecs.PlaintextPolicy.REJECT).data)) {
                optionalWrong++;
            }
        }
        assertEquals(0, requiredWrong);
        assertEquals(0, optionalWrong);
        assertTrue(legacyWrong > 250 && legacyWrong < 550, "旧做法误判 " + legacyWrong + " 条");
    }

    @Test
    void ciphertextLooksLikeCiphertext() {
        assertFalse(Hj212Crypto.looksLikeCiphertext(plain(DATA_2011)));
        assertTrue(Hj212Crypto.looksLikeCiphertext(encrypted(DATA_2011, KEY)));
        // 汉字日志是合法 UTF-8，不算密文，汉字切在第一组末尾也一样
        for (String prefix : new String[]{"", "a", "ab", "abc", "abcd"}) {
            String log = "QN=1;ST=32;CN=3020;PW=1;MN=M;Flag=8;CP=&&i11001-Info=//" + prefix + "清洗管路，更换试剂//&&";
            assertFalse(Hj212Crypto.looksLikeCiphertext(log.getBytes(StandardCharsets.UTF_8)), prefix);
        }
        // CP 不足 16 字节不加密
        assertFalse(Hj212Crypto.looksLikeCiphertext("QN=1;ST=91;CN=9011;PW=1;MN=M;Flag=8;CP=&&QnRtn=1&&".getBytes(StandardCharsets.US_ASCII)));
    }

    // ===== 工具 =====

    /**
     * 一个平台端：会话、命令下发、解码器都接好
     */
    static final class Fixture {
        final SessionManager sessions = new SessionManager();
        final Hj212CommandSender sender = new Hj212CommandSender(sessions);
        final EmbeddedChannel ch;

        Fixture(KeyLookup keys) {
            sender.setKeys(keys);
            Hj212Server.Handler handler = new Hj212Server.Handler(sessions, (mn, pw) -> true,
                    (s, p) -> CompletableFuture.completedFuture(null), sender, false);
            ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
                @Override
                protected void initChannel(EmbeddedChannel c) {
                    Hj212Codecs.addTo(c.pipeline(), keys);
                    c.pipeline().addLast(handler);
                }
            });
        }

        void up(byte[] data) {
            ch.writeInbound(Unpooled.wrappedBuffer(data));
        }

        byte[] down() {
            ByteBuf b = ch.readOutbound();
            byte[] bytes = ByteBufUtil.getBytes(b);
            b.release();
            return bytes;
        }
    }

    static KeyLookup lookup(KeyLookup.Mode mode, byte[]... keyList) {
        return new KeyLookup() {
            @Override
            public List<byte[]> keys(String mn) {
                return MN.equals(mn) ? Arrays.asList(keyList) : Collections.emptyList();
            }

            @Override
            public Mode mode(String mn) {
                return mode;
            }
        };
    }

    static byte[] plain(String data) {
        return data.getBytes(StandardCharsets.UTF_8);
    }

    static byte[] encrypted(String data, byte[] key) {
        return Hj212Crypto.encrypt(plain(data), key);
    }

    /**
     * 整帧：长度、CRC 按明文算，key 不为空时加密 CP（附录 A.2）
     */
    static byte[] framePlain(String data) {
        return Hj212Format.frameBytes(data, null);
    }

    static byte[] frameEncrypted(String data, byte[] key) {
        return Hj212Format.frameBytes(data, key);
    }

    static Hj212Packet decode(KeyLookup keys, Hj212Codecs.PlaintextPolicy policy, byte[] data) {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline(), keys, Hj212Codecs.Role.PLATFORM, policy);
            }
        });
        ch.writeInbound(Unpooled.wrappedBuffer(data));
        return ch.readInbound();
    }

    static Hj212Packet decodeDevice(byte[] frameBytes, byte[] key) {
        EmbeddedChannel ch = new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline(), lookup(KeyLookup.Mode.REQUIRED, key), Hj212Codecs.Role.DEVICE,
                        Hj212Codecs.PlaintextPolicy.REJECT);
            }
        });
        ch.writeInbound(Unpooled.wrappedBuffer(frameBytes));
        return ch.readInbound();
    }
}
