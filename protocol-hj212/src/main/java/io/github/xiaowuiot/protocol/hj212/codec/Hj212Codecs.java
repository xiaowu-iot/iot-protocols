package io.github.xiaowuiot.protocol.hj212.codec;

import io.github.xiaowuiot.protocol.codec.frame.AsciiLengthFrameDecoder;
import io.github.xiaowuiot.protocol.codec.stats.CodecStats;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.codec.util.HexUtils;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.MessageToByteEncoder;
import io.netty.handler.codec.MessageToMessageDecoder;
import io.netty.util.AttributeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 212 的 Netty 编解码器。
 * <p>
 * 和 808 对比一下就能看出"多协议"的规律：切帧用 codec-core 的通用帧解码器（换个参数），
 * 协议相关的只有"一帧 → 对象"这一步。
 */
public final class Hj212Codecs {

    private static final Logger log = LoggerFactory.getLogger(Hj212Codecs.class);

    /**
     * 长度字段只有 4 位十进制，数据段最多 9999 字节
     */
    public static final int MAX_DATA_LENGTH = 9999;

    /**
     * ## + 4 位长度
     */
    private static final int HEADER_LENGTH = 6;

    /**
     * 4 位 CRC + \r\n
     */
    private static final int TRAILER_LENGTH = 6;

    private static final Encoder ENCODER = new Encoder();
    private static final Decoder DECODER = new Decoder(null);

    private Hj212Codecs() {
    }

    public static void addTo(ChannelPipeline pipeline) {
        addTo(pipeline, null);
    }

    /**
     * @param keys 按 MN 查 2025 版的通信密钥，用来解密加密报文；null 表示不支持加密报文
     */
    public static void addTo(ChannelPipeline pipeline, KeyLookup keys) {
        addTo(pipeline, keys, Role.PLATFORM, PlaintextPolicy.REJECT, OversizePolicy.WARN);
    }

    /**
     * @param oversize 发出的数据段超过标准上限（1024 字节、CP 950 字节）时怎么办
     */
    public static void addTo(ChannelPipeline pipeline, KeyLookup keys, OversizePolicy oversize) {
        addTo(pipeline, keys, Role.PLATFORM, PlaintextPolicy.REJECT, oversize);
    }

    /**
     * @param role   这一端是平台还是现场机：平台收到的是上行报文，现场机收到的是下行报文，要解密的命令不同
     * @param policy 登记为必须加密的设备发来明文时怎么办
     */
    public static void addTo(ChannelPipeline pipeline, KeyLookup keys, Role role, PlaintextPolicy policy) {
        addTo(pipeline, keys, role, policy, OversizePolicy.WARN);
    }

    public static void addTo(ChannelPipeline pipeline, KeyLookup keys, Role role, PlaintextPolicy policy,
                             OversizePolicy oversize) {
        boolean defaultDecoder = keys == null && role == Role.PLATFORM;
        pipeline.addLast("hj212FrameDecoder", new AsciiLengthFrameDecoder("##", 4, 4, "\r\n", MAX_DATA_LENGTH))
                .addLast("hj212Decoder", defaultDecoder ? DECODER : new Decoder(keys, role, policy))
                .addLast("hj212Encoder", oversize == OversizePolicy.WARN ? ENCODER : new Encoder(oversize));
    }

    /**
     * 发出的数据段超过标准上限（表 2 数据段 1024 字节、表 3 CP 950 字节）时的处理。
     * 接收一直容忍到 9999 字节（长度字段 4 位），只在包上记 {@code OVERSIZE_DATA} / {@code OVERSIZE_CP}
     */
    public enum OversizePolicy {
        /** 照发，打日志、计数 hj212.oversize（默认） */
        WARN,
        /** 不发，写出的 future 以异常结束。转发到上级平台前应先用 Hj212Split 分包 */
        REJECT
    }

    /**
     * 这一端的角色
     */
    public enum Role {
        /** 上位机：收到的是现场机发来的上行报文 */
        PLATFORM,
        /** 现场机（模拟器、网关作为下级）：收到的是上位机发来的下行报文 */
        DEVICE
    }

    /**
     * 登记为必须加密（{@link KeyLookup.Mode#REQUIRED}）的设备发来了应加密却是明文的报文
     */
    public enum PlaintextPolicy {
        /** 丢弃（默认） */
        REJECT,
        /** 收下，包上记 {@code PLAINTEXT_BUT_ENCRYPTION_REQUIRED} */
        ACCEPT_WITH_ANOMALY
    }

    /**
     * 按 MN 查通信密钥（2025 版，16 字节）。可以返回多个，新的在前：密钥更新的过渡期，设备可能还在用旧密钥。没有返回空列表。
     * <p>
     * 只实现 {@link #keys(String)} 的旧写法照样能用，这时每台设备都按 {@link Mode#OPTIONAL} 处理
     */
    @FunctionalInterface
    public interface KeyLookup {
        KeyLookup NONE = mn -> Collections.emptyList();

        /**
         * 设备的加密登记
         */
        enum Mode {
            /** 这台设备不加密：只认明文，CRC 错直接丢 */
            NONE,
            /** 可能加密（没登记、过渡期）：明文 CRC 对上且不像密文时按明文，否则逐把解密 */
            OPTIONAL,
            /** 必须加密：应加密的命令只认密文，明文按 {@link PlaintextPolicy} 处理 */
            REQUIRED
        }

        List<byte[]> keys(String mn);

        default Mode mode(String mn) {
            return Mode.OPTIONAL;
        }

        /**
         * 平台下发 1014 等要加密的命令时用的密钥，默认取 {@link #keys(String)} 的第一把
         */
        default byte[] currentKey(String mn) {
            List<byte[]> k = keys(mn);
            return k == null || k.isEmpty() ? null : k.get(0);
        }

        /**
         * 解密成功时回调，keyIndex 是命中第几把（从 0 开始）：大于 0 说明设备还在用旧密钥
         */
        default void onDecrypted(String mn, int keyIndex) {
        }
    }

    /**
     * 解码的判断结果
     */
    static final class Resolved {
        final byte[] data;
        final byte[] key;
        final Hj212Anomaly anomaly;
        final String dropReason;

        private Resolved(byte[] data, byte[] key, Hj212Anomaly anomaly, String dropReason) {
            this.data = data;
            this.key = key;
            this.anomaly = anomaly;
            this.dropReason = dropReason;
        }

        boolean encrypted() {
            return key != null;
        }

        static Resolved plain(byte[] data) {
            return new Resolved(data, null, null, null);
        }

        static Resolved drop(String reason) {
            return new Resolved(null, null, null, reason);
        }
    }

    /**
     * 一帧 → {@link Hj212Packet}：校验 CRC、解析数据段。
     * <p>
     * 2025 版加密传输时 CRC 是按明文算的，报文里也没有"是否加密"的标志。CRC 只有 256 种取值，密文按明文算 CRC
     * 也有约 1/256 的概率对上，所以不能拿"明文 CRC 对上了"当判据。先解 CP 之前的明文包头，按命令、方向和设备登记决定：
     * <ol>
     *     <li>2025 之前的版本、或这条命令不需要加密（{@link Hj212Crypto#mustEncrypt(String, Hj212Crypto.Direction, int)}）：
     *     只按明文校验 CRC，错了丢弃，不试解密</li>
     *     <li>{@link KeyLookup.Mode#REQUIRED}：按密钥新到旧逐把解密再校验，命中就是密文；都不中但明文 CRC 对上，
     *     按 {@link PlaintextPolicy} 处理</li>
     *     <li>{@link KeyLookup.Mode#OPTIONAL}：明文 CRC 对上、且 CP 第一组不像密文（{@link Hj212Crypto#looksLikeCiphertext}）
     *     就按明文，否则逐把解密</li>
     *     <li>{@link KeyLookup.Mode#NONE}：只认明文</li>
     * </ol>
     */
    @ChannelHandler.Sharable
    public static class Decoder extends MessageToMessageDecoder<ByteBuf> {

        private final KeyLookup keys;
        private final Role role;
        private final PlaintextPolicy policy;

        public Decoder(KeyLookup keys) {
            this(keys, Role.PLATFORM, PlaintextPolicy.REJECT);
        }

        public Decoder(KeyLookup keys, Role role, PlaintextPolicy policy) {
            this.keys = keys;
            this.role = role;
            this.policy = policy;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf frame, List<Object> out) {
            int start = frame.readerIndex();
            int dataLength = frame.readableBytes() - HEADER_LENGTH - TRAILER_LENGTH;
            int expected;
            String crcText = frame.toString(start + HEADER_LENGTH + dataLength, 4, StandardCharsets.US_ASCII);
            try {
                expected = Integer.parseInt(crcText, 16);
            } catch (NumberFormatException e) {
                drop(ctx, frame, "CRC 不是十六进制");
                return;
            }
            byte[] data = ByteBufUtil.getBytes(frame, start + HEADER_LENGTH, dataLength);
            Resolved r = resolve(data, expected, keys, role, policy);
            if (r.dropReason != null) {
                drop(ctx, frame, r.dropReason);
                return;
            }
            try {
                Hj212Packet p = Hj212Format.parse(new String(r.data, StandardCharsets.UTF_8));
                if (!crcText.equals(crcText.toUpperCase())) {
                    p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.LOWERCASE_CRC, -1, crcText));
                }
                if (r.anomaly != null) {
                    p.addAnomaly(r.anomaly);
                }
                out.add(r.encrypted() ? p.markEncrypted(r.key) : p);
            } catch (IllegalArgumentException e) {
                drop(ctx, frame, e.getMessage());
            }
        }

        /**
         * 判断这一帧是明文还是密文，是密文就解开
         */
        static Resolved resolve(byte[] data, int expectedCrc, KeyLookup keys, Role role, PlaintextPolicy policy) {
            int actual = Checksums.crc16Hj212(data);
            boolean crcOk = actual == expectedCrc;
            String crcFail = String.format("CRC 校验失败，报文中是 %04X，计算结果是 %04X", expectedCrc, actual);
            if (keys == null) {
                return crcOk ? Resolved.plain(data) : Resolved.drop(crcFail);
            }
            Hj212Packet head;
            try {
                head = Hj212Format.parseHeader(data);
            } catch (IllegalArgumentException e) {
                return crcOk ? Resolved.plain(data) : Resolved.drop(crcFail);
            }
            Hj212Crypto.Direction dir = role == Role.PLATFORM ? Hj212Crypto.Direction.UPLINK : Hj212Crypto.Direction.DOWNLINK;
            String mn = head.getMn();
            if (!Hj212Crypto.mustEncrypt(head.getCn(), dir, head.version()) || mn.isEmpty()) {
                return crcOk ? Resolved.plain(data) : Resolved.drop(crcFail);
            }
            KeyLookup.Mode mode = keys.mode(mn);
            if (mode == null) {
                mode = KeyLookup.Mode.OPTIONAL;
            }
            switch (mode) {
                case NONE:
                    return crcOk ? Resolved.plain(data) : Resolved.drop(crcFail);
                case REQUIRED: {
                    Resolved d = tryKeys(data, expectedCrc, keys, mn);
                    if (d != null) {
                        return d;
                    }
                    if (!crcOk) {
                        return Resolved.drop("解密失败：这台设备的密钥都解不开，明文 CRC 也不对");
                    }
                    if (policy == PlaintextPolicy.ACCEPT_WITH_ANOMALY) {
                        return new Resolved(data, null, new Hj212Anomaly(
                                Hj212Anomaly.Type.PLAINTEXT_BUT_ENCRYPTION_REQUIRED, -1, head.getCn()), null);
                    }
                    return Resolved.drop("这台设备登记为必须加密，" + head.getCn() + " 却是明文");
                }
                default: {
                    if (crcOk && !Hj212Crypto.looksLikeCiphertext(data)) {
                        return Resolved.plain(data);
                    }
                    Resolved d = tryKeys(data, expectedCrc, keys, mn);
                    if (d != null) {
                        return d;
                    }
                    if (crcOk && !Hj212Crypto.looksLikeCiphertext(data)) {
                        return Resolved.plain(data);
                    }
                    // 像密文、哪把密钥都解不开：明文 CRC 碰巧对上也不能当明文收（CRC 主要由末尾几个字节决定）
                    return Resolved.drop(crcOk ? "像密文，用这台设备的密钥都解不开" : crcFail + "，用这台设备的密钥也解不开");
                }
            }
        }

        /**
         * 用这台设备的密钥新到旧逐个试，解密后 CRC 对得上才算
         */
        private static Resolved tryKeys(byte[] data, int expectedCrc, KeyLookup keys, String mn) {
            List<byte[]> list = keys.keys(mn);
            if (list == null) {
                return null;
            }
            for (int i = 0; i < list.size(); i++) {
                byte[] key = list.get(i);
                try {
                    byte[] plain = Hj212Crypto.decrypt(data, key);
                    // CRC 主要由末尾几个字节决定，CP 末尾不满一组的明文没被加密，错密钥解出的乱码 CRC 也可能对上：
                    // 解出来的还像密文，就是这把密钥不对
                    if (Checksums.crc16Hj212(plain) == expectedCrc && !Hj212Crypto.looksLikeCiphertext(plain)) {
                        keys.onDecrypted(mn, i);
                        return new Resolved(plain, key, null, null);
                    }
                } catch (RuntimeException ignored) {
                    // 这把密钥不对，试下一把
                }
            }
            return null;
        }

        private static void drop(ChannelHandlerContext ctx, ByteBuf frame, String reason) {
            CodecStats.increment("hj212.drop");
            // 坏帧可以被一直刷：每条连接每分钟只逐条记前几帧，其余下一分钟汇总一条
            DropLog dl = ctx.channel().attr(DROP_LOG).get();
            if (dl == null) {
                DropLog created = new DropLog();
                dl = ctx.channel().attr(DROP_LOG).setIfAbsent(created);
                if (dl == null) {
                    dl = created;
                }
            }
            long previouslySuppressed = dl.next(System.currentTimeMillis());
            if (previouslySuppressed < 0) {
                return;
            }
            if (previouslySuppressed > 0) {
                log.warn("{} 上一分钟另有 {} 帧被丢弃，没有逐条记录（计数见 hj212.drop）", ctx.channel(), previouslySuppressed);
            }
            // 212 是文本协议，日志里直接打印文本比十六进制好读；访问密码、密钥先打码，日志常被转存到别处
            String text = maskSecrets(frame.toString(StandardCharsets.UTF_8).trim());
            log.warn("{} 丢弃一帧：{}，内容：{}", ctx.channel(), reason,
                    text.length() > 512 ? text.substring(0, 512) + "..." : text);
            if (log.isDebugEnabled()) {
                log.debug("十六进制：{}", HexUtils.toHex(text.getBytes(StandardCharsets.UTF_8)));
            }
        }
    }

    /**
     * {@link Hj212Packet} → 一帧。设置了 {@link Hj212Packet#encryptWith(byte[])} 的按 2025 版加密 CP
     */
    @ChannelHandler.Sharable
    public static class Encoder extends MessageToByteEncoder<Hj212Packet> {

        private final OversizePolicy oversize;

        public Encoder() {
            this(OversizePolicy.WARN);
        }

        public Encoder(OversizePolicy oversize) {
            this.oversize = oversize;
        }

        @Override
        protected void encode(ChannelHandlerContext ctx, Hj212Packet msg, ByteBuf out) {
            String data = Hj212Format.format(msg);
            if (Hj212Format.exceedsStandard(data)) {
                if (oversize == OversizePolicy.REJECT) {
                    throw new IllegalArgumentException("数据段超过标准上限（1024 字节 / CP 950 字节），需要分包：" + msg);
                }
                CodecStats.increment("hj212.oversize");
                OVERSIZE_LOG.warn("发出的数据段超过标准上限（1024 字节 / CP 950 字节）",
                        ctx.channel() + " " + msg.getMn() + " " + msg.getCn(), null);
            }
            out.writeBytes(Hj212Format.frameBytes(data, msg.getCipherKey()));
        }
    }

    private static final RateLimitedLog OVERSIZE_LOG = new RateLimitedLog(log, 5000);

    private static final AttributeKey<DropLog> DROP_LOG = AttributeKey.valueOf("hj212.dropLog");

    /**
     * 一条连接上丢帧日志的限频：每个时间窗只逐条记前 {@link #MAX_PER_WINDOW} 帧，其余只计数，
     * 下一个窗口第一次丢帧时把上个窗口没记的数目报出来
     */
    static final class DropLog {
        static final long WINDOW_MILLIS = 60_000;
        static final int MAX_PER_WINDOW = 5;

        private boolean started;
        private long windowStart;
        private int logged;
        private long suppressed;

        /**
         * @return -1 表示这一帧不记日志；否则可以记，返回值是上个窗口没记的帧数（0 表示没有）
         */
        synchronized long next(long now) {
            if (!started || now - windowStart >= WINDOW_MILLIS) {
                long previous = suppressed;
                started = true;
                windowStart = now;
                logged = 1;
                suppressed = 0;
                return previous;
            }
            if (logged < MAX_PER_WINDOW) {
                logged++;
                return 0;
            }
            suppressed++;
            return -1;
        }
    }

    private static final Pattern SECRET_FIELDS = Pattern.compile("(^|[;&,])(PW|NewPW|NewSK)=[^;&,\r\n]*");

    /**
     * 把报文文本里的访问密码（PW）、新密码（NewPW）、新密钥（NewSK）换成 {@code ******}，用于写日志。
     * 其余内容原样保留，方便排查。
     */
    static String maskSecrets(String text) {
        return text == null ? null : SECRET_FIELDS.matcher(text).replaceAll("$1$2=******");
    }
}
