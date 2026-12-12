package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs.KeyLookup;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HJ 212—2025 附录 C 逐张对话回放（C.1~C.63），C.7、C.8、C.18~C.40、C.47~C.52、C.55~C.60 再按加密传输回放一遍
 * （密钥 16 个 0x30，平台按 REQUIRED 登记）。原文自身的问题：
 * <ul>
 *     <li>C.60 回包的 DataTime（20240214120000）不在请求时段内，默认不归属，数据照样交给业务</li>
 *     <li>C.37、C.38 的数值含义问题不影响报文，回放照常</li>
 * </ul>
 */
class Appendix2025DialogTest {

    static List<String> tables() {
        return AppendixDialogChecks.tables("2025", 63);
    }

    static List<String> encryptedTables() {
        return AppendixDialogChecks.encryptedTables2025();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tables")
    void replay(String table) {
        AppendixDialogChecks.replay("2025", table, false);
    }

    @ParameterizedTest(name = "加密 {0}")
    @MethodSource("encryptedTables")
    void replayEncrypted(String table) {
        AppendixDialogChecks.replay("2025", table, true);
    }

    /**
     * C.7 → C.8 连起来：现场机用旧密钥加密 1014 获取新密钥，平台回明文 9013；平台用旧密钥加密 1014 下发新密钥，
     * 现场机回明文 9011、9012。线路上 1014 两个方向都是密文
     */
    @Test
    void keyExchangeC7ThenC8() {
        List<Row> c7 = AppendixFixtures.byTable("2025").get("C.7");
        List<Row> c8 = AppendixFixtures.byTable("2025").get("C.8");
        DialogHarness h = new DialogHarness(false, AppendixDialogChecks.keys(KeyLookup.Mode.REQUIRED));
        EmbeddedChannel device = AppendixDialogChecks.deviceDecoder();
        byte[] up = Hj212Format.frameBytes(c7.get(0).norm, AppendixDialogChecks.KEY);
        assertFalse(new String(up, StandardCharsets.ISO_8859_1).contains("SKCreateTime"));
        h.inject(up);
        byte[] ack = h.readWire();
        assertEquals(c7.get(1).norm, new String(ack, 6, ack.length - 12, StandardCharsets.US_ASCII));
        assertEquals(1, h.received.size());
        assertTrue(h.received.get(0).isEncrypted());

        Hj212Packet req = Hj212Format.parse(c8.get(0).norm);
        h.sender.setQnGenerator(req::getQn);
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.send(Hj212Request.of(req.getMn(), req.getCn())
                .param("SKCreateTime", req.getParam("SKCreateTime")).param("NewSK", req.getParam("NewSK")));
        byte[] down = h.readWire();
        assertFalse(new String(down, StandardCharsets.ISO_8859_1).contains("NewSK"));
        Hj212Packet decoded = AppendixDialogChecks.decode(device, down);
        assertTrue(decoded.isEncrypted());
        assertEquals(AppendixDialogChecks.canonical(c8.get(0).norm), Hj212Format.format(decoded, Hj212Format.FormatStyle.ORDERED));
        h.inject(c8.get(1));
        h.inject(c8.get(2));
        assertTrue(f.join().isSuccess());
    }

    /**
     * 协议本身的歧义（C.39）：提取用电历史用的也是 2011，现场机这时如果照常实时上传、DataTime 又正好落在请求时段里
     * （C.37 的 084500 就是 C.39 时段的终点），同 MN、同 CN、同 ST，平台无从区分，会被当成提取回来的数据；
     * DataTime 是当前时间的实时上传不会被吸走
     */
    @Test
    void ambiguityOfRealtimeDuringHistoryExtractionC39() {
        List<Row> c39 = AppendixFixtures.byTable("2025").get("C.39");
        String realtime = AppendixFixtures.byTable("2025").get("C.37").get(0).norm
                .replace("QN=20240601085857223", "QN=20240601085900001");
        DialogHarness h = new DialogHarness();
        h.online(c39.get(0));
        CompletableFuture<Hj212CommandSender.Result> f = h.request(c39.get(0), 60);
        h.read();
        h.inject(c39.get(1));
        // DataTime=20240601084500，在 064500~084500 内：归到请求上（歧义，协议层没法区分）
        h.inject(realtime);
        // DataTime 是当前时间：不归属，照常当实时数据
        h.inject(realtime.replace("QN=20240601085900001", "QN=20240601085900002")
                .replace("DataTime=20240601084500", "DataTime=20240601085900"));
        h.inject(c39.get(2));
        h.inject(c39.get(3));
        assertEquals(2, f.join().data.size());
        assertEquals(3, h.received.size());
        assertTrue(h.received.get(0).isRequested());
        assertFalse(h.received.get(1).isRequested());
        assertTrue(h.received.get(2).isRequested());
    }
}
