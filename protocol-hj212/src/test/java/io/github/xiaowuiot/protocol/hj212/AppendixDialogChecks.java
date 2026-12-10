package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs.KeyLookup;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 附录 C 对话回放（修订设计 6.3）：每张表单独起一个平台会话，上位机一行由平台产生、和原文比对，现场机一行注入。
 * <p>
 * 附录 C 各表示例的 QN 几乎都是 …223，不同表的报文不能放进同一个会话，否则会按 QN 撞上别的请求
 */
final class AppendixDialogChecks {

    static final byte[] KEY = Hj212Crypto.key("0000000000000000");
    static final String SN = "6970000000001ABCDEFG1234";

    /**
     * 原文 Flag 要求应答、表里却没印 9014 的回包：平台照 Flag 回 9014
     */
    static final Set<String> ACK_NOT_PRINTED = new HashSet<>(Arrays.asList("2017 C.22#3", "2017 C.34#3"));

    /**
     * 回包 DataTime 不在请求时段内（2025 C.60）：默认不归属
     */
    static final Set<String> NOT_ATTRIBUTED = new HashSet<>(Collections.singletonList("2025 C.60#3"));

    /**
     * 2025 加密变体覆盖的表：C.7、C.8、C.18~C.40、C.47~C.52、C.55~C.60
     */
    static List<String> encryptedTables2025() {
        List<String> out = new ArrayList<>(Arrays.asList("C.7", "C.8"));
        for (int i = 18; i <= 40; i++) {
            out.add("C." + i);
        }
        for (int i = 47; i <= 52; i++) {
            out.add("C." + i);
        }
        for (int i = 55; i <= 60; i++) {
            out.add("C." + i);
        }
        return out;
    }

    static List<String> tables(String version, int count) {
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            out.add("C." + i);
        }
        return out;
    }

    static KeyLookup keys(KeyLookup.Mode mode) {
        return new KeyLookup() {
            @Override
            public List<byte[]> keys(String mn) {
                return Collections.singletonList(KEY);
            }

            @Override
            public Mode mode(String mn) {
                return mode;
            }
        };
    }

    /**
     * 回放一张表。C.3 设置 MN 要接在 C.2 上传硬件序号后面（同一条连接），一起回放
     *
     * @param encrypted 现场机发来的应加密报文按密文注入，平台按 REQUIRED 登记
     */
    static void replay(String version, String table, boolean encrypted) {
        List<Row> rows = new ArrayList<>();
        if ("2025".equals(version) && "C.3".equals(table)) {
            rows.addAll(AppendixFixtures.byTable(version).get("C.2"));
        }
        rows.addAll(AppendixFixtures.byTable(version).get(table));
        DialogHarness h = new DialogHarness(false, keys(encrypted ? KeyLookup.Mode.REQUIRED : KeyLookup.Mode.OPTIONAL));
        EmbeddedChannel device = deviceDecoder();

        CompletableFuture<Hj212CommandSender.Result> f = null;
        boolean online = false;
        List<Row> requested = new ArrayList<>();
        List<Row> uploads = new ArrayList<>();
        for (Row r : rows) {
            String key = r.version + " " + r.table + "#" + r.seq;
            Hj212Packet p = Hj212Format.parse(r.norm);
            String cn = p.getCn();
            if (r.fromDevice()) {
                online = true;
                boolean enc = encrypted && Hj212Crypto.mustEncrypt(cn, Hj212Crypto.Direction.UPLINK, p.version());
                byte[] frame = Hj212Format.frameBytes(r.norm, enc ? KEY : null);
                if (enc) {
                    assertFalse(new String(frame, StandardCharsets.ISO_8859_1).contains(r.norm.substring(r.norm.indexOf("CP=&&"))),
                            "注入的应该是密文");
                }
                h.inject(frame);
                if (!cn.startsWith("90")) {
                    (f != null ? requested : uploads).add(r);
                }
                if (ACK_NOT_PRINTED.contains(key)) {
                    Hj212Packet ack = decode(device, h.readWire());
                    assertEquals(Hj212Commands.DATA_ACK, ack.getCn(), key);
                    assertEquals(p.getQn(), ack.getQn(), key);
                }
                continue;
            }
            if (!Hj212Commands.NOTIFY_ACK.equals(cn) && !Hj212Commands.DATA_ACK.equals(cn)) {
                // 上位机主动发的命令：照原文的 CN、ST、QN、参数下发
                if (!online) {
                    h.inject("QN=20000101000000000;ST=" + p.getSt() + ";CN=9015;PW=" + p.getPw() + ";MN=" + p.getMn()
                            + ";Flag=" + (p.version() << 2) + ";CP=&&&&");
                    online = true;
                }
                h.sender.setQnGenerator(p::getQn);
                if (Hj212Commands.SET_MN.equals(cn)) {
                    f = h.sender.activate(SN, p.getMn());
                } else {
                    Hj212Request req = Hj212Request.of(p.getMn(), cn).st(p.getSt()).needAck(p.needAck()).execTimeoutSeconds(60);
                    for (Hj212Packet.Item i : p.getItems()) {
                        req.param(i.key(), i.value());
                    }
                    f = h.sender.send(req);
                }
            }
            byte[] wire = h.readWire();
            assertNotNull(wire, key + " 平台应该发出：" + r.norm);
            Hj212Packet out = decode(device, wire);
            assertNotNull(out, key);
            // 线路上：平台下发的命令只有 1014 是密文，应答、2xxx / 3020 请求都是明文
            assertEquals(Hj212Crypto.mustEncrypt(cn, Hj212Crypto.Direction.DOWNLINK, p.version()), out.isEncrypted(), key);
            assertEquals(canonical(r.norm), Hj212Format.format(out, Hj212Format.FormatStyle.ORDERED), key);
            if (r.anomalies.isEmpty() || r.anomalies.equals(Collections.singleton("MN_EMPTY"))) {
                assertEquals(r.norm, Hj212Format.format(out), key);
            }
        }
        assertNull(h.ch.readOutbound(), "平台多发了报文");

        if (f != null) {
            assertResult(rows, f, requested);
        }
        assertListener(h, uploads, requested);
    }

    private static void assertResult(List<Row> rows, CompletableFuture<Hj212CommandSender.Result> f, List<Row> requested) {
        assertTrue(f.isDone(), "请求没有结束");
        Hj212CommandSender.Result result = f.join();
        Row reqAck = find(rows, Hj212Commands.REQUEST_ACK);
        Row exec = find(rows, Hj212Commands.EXEC_RESULT);
        String key = rows.get(rows.size() - 1).version + " " + rows.get(rows.size() - 1).table;
        if (exec != null) {
            assertEquals(Integer.valueOf(Hj212Format.parse(exec.norm).getParam("ExeRtn")), result.exeRtn, key);
            if ("2017 C.43".equals(key)) {
                // 原文 9011 的 QN 印错了（20101110010101001），归不上，没收到请求应答，结果不算成功
                assertEquals(0, result.qnRtn);
                assertFalse(result.isSuccess());
            } else {
                assertEquals(Integer.parseInt(Hj212Format.parse(reqAck.norm).getParam("QnRtn")), result.qnRtn, key);
                assertTrue(result.isSuccess(), key);
            }
        } else {
            assertTrue(result.notified, key + " 通知命令应该收到 9013");
        }
        int attributed = 0;
        for (Row r : requested) {
            if (!NOT_ATTRIBUTED.contains(r.version + " " + r.table + "#" + r.seq)) {
                attributed++;
            }
        }
        assertEquals(attributed, result.data.size(), key + " 归到请求上的数据条数");
    }

    /**
     * Listener 收到的：主动上传的全部收到（心跳、校时请求除外）；提取回来的只收监测数据和现场机信息，标 requested
     */
    private static void assertListener(DialogHarness h, List<Row> uploads, List<Row> requested) {
        List<Hj212Packet> got = new ArrayList<>();
        for (Hj212Packet p : h.received) {
            if (!p.getCn().startsWith("90")) {
                got.add(p);
            }
        }
        List<String> expected = new ArrayList<>();
        for (Row r : uploads) {
            String cn = r.header("CN");
            if (!Hj212Commands.TIME_CALIBRATION_REQ.equals(cn)) {
                expected.add(r.header("QN") + "/" + cn + "/false");
            }
        }
        for (Row r : requested) {
            String cn = r.header("CN");
            boolean data = cn.charAt(0) == '2' || "3015".equals(cn) || "3019".equals(cn) || "3020".equals(cn);
            if (data) {
                boolean attributed = !NOT_ATTRIBUTED.contains(r.version + " " + r.table + "#" + r.seq);
                expected.add(r.header("QN") + "/" + cn + "/" + attributed);
            }
        }
        List<String> actual = new ArrayList<>();
        for (Hj212Packet p : got) {
            actual.add(p.getQn() + "/" + p.getCn() + "/" + p.isRequested());
        }
        assertEquals(expected, actual);
    }

    private static Row find(List<Row> rows, String cn) {
        for (Row r : rows) {
            if (cn.equals(r.header("CN"))) {
                return r;
            }
        }
        return null;
    }

    /**
     * 规范写法：原文的毛病（逗号、空格）按 ORDERED 组包抹平后再比较
     */
    static String canonical(String data) {
        return Hj212Format.format(Hj212Format.parse(data), Hj212Format.FormatStyle.ORDERED);
    }

    /**
     * 现场机一端的解码器：下行只有 1014 解密
     */
    static EmbeddedChannel deviceDecoder() {
        return new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline(), keys(KeyLookup.Mode.REQUIRED), Hj212Codecs.Role.DEVICE,
                        Hj212Codecs.PlaintextPolicy.REJECT);
            }
        });
    }

    static Hj212Packet decode(EmbeddedChannel device, byte[] wire) {
        assertNotNull(wire);
        device.writeInbound(Unpooled.wrappedBuffer(wire));
        return device.readInbound();
    }
}
