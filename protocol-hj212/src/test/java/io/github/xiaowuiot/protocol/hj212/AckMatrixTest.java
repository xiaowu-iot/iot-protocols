package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台收到现场机报文后自动回的应答（9013 / 9014）：只看命令和 Flag 的应答位，不看版本
 */
class AckMatrixTest {

    /**
     * 修订设计 4.4 的应答矩阵：CN → 应答位为 1 时回什么
     */
    static List<Arguments> matrix() {
        String[][] table = {
                {"1001", "9013"}, {"1013", "9013"}, {"1014", "9013"}, {"9015", "9013"},
                {"2011", "9014"}, {"2013", "9014"}, {"2021", "9014"}, {"2031", "9014"}, {"2041", "9014"},
                {"2051", "9014"}, {"2052", "9014"}, {"2061", "9014"}, {"2062", "9014"}, {"2081", "9014"},
                {"2111", "9014"},
                {"3015", "9014"}, {"3019", "9014"}, {"3020", "9014"},
                {"1011", "9014"}, {"1061", "9014"}, {"1063", "9014"}, {"3017", "9014"}, {"3018", "9014"},
                {"9011", null}, {"9012", null}, {"9013", null}, {"9014", null},
                {"8001", null}, {"3021", null},
        };
        List<Arguments> out = new ArrayList<>();
        for (String[] row : table) {
            for (int version : new int[]{Hj212Packet.VERSION_2017, Hj212Packet.VERSION_2025}) {
                for (boolean d : new boolean[]{false, true}) {
                    out.add(Arguments.of(row[0], version, d, d ? row[1] : null));
                }
            }
        }
        return out;
    }

    @ParameterizedTest(name = "CN={0} 版本={1} 应答位={2} → {3}")
    @MethodSource("matrix")
    void ackFor(String cn, int version, boolean needAck, String expected) {
        Hj212Packet p = new Hj212Packet().setQn("20240601085857223").setSt("32").setCn(cn).setPw("123456")
                .setMn("010000A8900016F000169DC0").setFlag(version << 2 | (needAck ? 1 : 0));
        assertEquals(expected, Hj212Commands.ackFor(p));
    }

    /**
     * 原文里 Flag 要求应答、但表里没印出应答的：仍按 Flag 回 9014，单独断言
     */
    private static final Set<String> ACK_NOT_PRINTED = new HashSet<>(Arrays.asList(
            // 2017 C.22 提取日数据的回包 Flag=5（C.48 同样的回包印了 9014）
            "2017 C.22#3",
            // 2017 C.34 超标留样响应 Flag=5
            "2017 C.34#3"));

    static List<Row> deviceRows() {
        List<Row> rows = new ArrayList<>();
        for (String v : new String[]{"2025", "2017"}) {
            for (List<Row> table : AppendixFixtures.byTable(v).values()) {
                for (Row r : table) {
                    String cn = r.header("CN");
                    if (r.fromDevice() && !cn.equals("9011") && !cn.equals("9012") && !cn.equals("9013")) {
                        rows.add(r);
                    }
                }
            }
        }
        return rows;
    }

    /**
     * 附录 C 里现场机发来的每一条：平台回的应答和原文下一行逐字符相同；原文没有应答的，平台不回
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("deviceRows")
    void serverRepliesLikeAppendixC(Row r) {
        List<Row> table = AppendixFixtures.byTable(r.version).get(r.table);
        Row next = r.seq < table.size() ? table.get(r.seq) : null;
        String expected = next != null && !next.fromDevice() && next.header("QN").equals(r.header("QN")) ? next.norm : null;
        String key = r.version + " " + r.table + "#" + r.seq;
        EmbeddedChannel ch = server();
        ch.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(r.norm), StandardCharsets.UTF_8));
        Hj212Packet reply = read(ch);
        if (ACK_NOT_PRINTED.contains(key)) {
            assertNull(expected);
            assertNotNull(reply);
            assertEquals(Hj212Commands.DATA_ACK, reply.getCn());
            assertEquals(r.header("QN"), reply.getQn());
        } else if (expected == null) {
            assertNull(reply, "不该回应答：" + (reply == null ? "" : Hj212Format.format(reply)));
        } else {
            assertNotNull(reply, "应该回：" + expected);
            // 2017 C.4 的 9013 印成 CP=&& &&，按规范写法比较
            assertEquals(Hj212Format.format(Hj212Format.parse(expected), Hj212Format.FormatStyle.ORDERED),
                    Hj212Format.format(reply));
        }
        assertNull(ch.readOutbound());
    }

    /**
     * 2017 版提取回来的历史数据 Flag=5：以前只给 2025 版回 9014，现在按 Flag 回（2017 C.48）
     */
    @Test
    void requested2017DataAckedByFlag() throws Exception {
        SessionManager sessions = new SessionManager();
        Hj212CommandSender sender = new Hj212CommandSender(sessions);
        List<Hj212Packet> received = new ArrayList<>();
        EmbeddedChannel ch = server(sessions, sender, received);
        List<Row> c48 = AppendixFixtures.byTable("2017").get("C.48");
        // 先上来一条数据，平台才知道这台设备
        ch.writeInbound(frame(AppendixFixtures.byTable("2017").get("C.17").get(0).norm.replace("Flag=5", "Flag=4")));
        assertNull(ch.readOutbound());
        java.util.Map<String, String> range = new java.util.LinkedHashMap<>();
        range.put("BeginTime", "20160801080000");
        range.put("EndTime", "20160801080000");
        CompletableFuture<Hj212CommandSender.Result> f = sender.send(c48.get(0).header("MN"), "2061", range, 10);
        Hj212Packet req = read(ch);
        String qn = req.getQn();
        ch.writeInbound(frame(c48.get(1).norm.replace(c48.get(1).header("QN"), qn)));
        ch.writeInbound(frame(c48.get(2).norm));
        assertEquals(c48.get(3).norm, Hj212Format.format(read(ch)));
        ch.writeInbound(frame(c48.get(4).norm.replace(c48.get(4).header("QN"), qn)));
        assertTrue(f.get().isSuccess());
        assertEquals(2, received.size());
        // 2017 版提取回来的新 QN 数据也归到请求上（以前只认 2025 版）
        assertTrue(received.get(1).isRequested());
        assertEquals(1, f.get().data.size());
    }

    @Test
    void ackPolicyNoneSendsNothing() {
        SessionManager sessions = new SessionManager();
        Hj212Server.Handler handler = new Hj212Server.Handler(sessions, (mn, pw) -> true,
                (s, p) -> CompletableFuture.completedFuture(null), new Hj212CommandSender(sessions), false);
        handler.setAckPolicy(Hj212Server.AckPolicy.NONE);
        EmbeddedChannel ch = channel(handler);
        ch.writeInbound(frame(AppendixFixtures.byTable("2025").get("C.54").get(0).norm));
        ch.writeInbound(frame(AppendixFixtures.byTable("2025").get("C.18").get(0).norm));
        assertNull(ch.readOutbound());
    }

    /**
     * 业务处理失败不回 9014，让现场机重发
     */
    @Test
    void noAckWhenListenerFails() {
        SessionManager sessions = new SessionManager();
        CompletableFuture<Void> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("数据库挂了"));
        Hj212Server.Handler handler = new Hj212Server.Handler(sessions, (mn, pw) -> true, (s, p) -> failed,
                new Hj212CommandSender(sessions), false);
        EmbeddedChannel ch = channel(handler);
        ch.writeInbound(frame(AppendixFixtures.byTable("2025").get("C.18").get(0).norm));
        assertNull(ch.readOutbound());
    }

    private static EmbeddedChannel server() {
        SessionManager sessions = new SessionManager();
        return server(sessions, new Hj212CommandSender(sessions), new ArrayList<>());
    }

    private static EmbeddedChannel server(SessionManager sessions, Hj212CommandSender sender, List<Hj212Packet> received) {
        return channel(new Hj212Server.Handler(sessions, (mn, pw) -> true, (s, p) -> {
            received.add(p);
            return CompletableFuture.completedFuture(null);
        }, sender, false));
    }

    static EmbeddedChannel channel(Hj212Server.Handler handler) {
        return new EmbeddedChannel(new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel c) {
                Hj212Codecs.addTo(c.pipeline());
                c.pipeline().addLast(handler);
            }
        });
    }

    static ByteBuf frame(String data) {
        return Unpooled.copiedBuffer(Hj212Format.frame(data), StandardCharsets.UTF_8);
    }

    static Hj212Packet read(EmbeddedChannel ch) {
        ByteBuf buf = ch.readOutbound();
        if (buf == null) {
            return null;
        }
        String frame = buf.toString(StandardCharsets.UTF_8);
        buf.release();
        return Hj212Format.parse(frame.substring(6, frame.length() - 6));
    }
}
