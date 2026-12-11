package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台下发命令的参数不能带分隔符和控制字符：组包不转义，带着 {@code &&\r\n##…} 的值会在按 \r\n 切帧的现场机上
 * 变成另一条命令
 */
class RequestParamCheckTest {

    static final String MN = "88888880000001";

    @Test
    void unsafeKeysAndValuesAreRejected() {
        String injected = "10&&XXXX\r\n##0058QN=20240601085857223;ST=32;CN=1072;PW=123456;MN=" + MN
                + ";Flag=5;CP=&&NewPW=abc&&";
        for (String bad : new String[]{injected, "10;ReCount=1", "1,2", "a=b", "a&b", "a\nb", "a\tb", "a\u007Fb"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Hj212Request.of(MN, "1000").param("OverTime", bad), bad);
            // 消息里不带值（可能是密码）
            assertFalse(e.getMessage().contains(bad));
        }
        for (String badKey : new String[]{"", "Over;Time", "Over=Time", "A&B", "A\r\nB"}) {
            assertThrows(IllegalArgumentException.class, () -> Hj212Request.of(MN, "1000").param(badKey, "10"), badKey);
        }
        Map<String, String> batch = new LinkedHashMap<>();
        batch.put("OverTime", "10");
        batch.put("ReCount", "3;PolId=w01018");
        Hj212Request r = Hj212Request.of(MN, "1000");
        assertThrows(IllegalArgumentException.class, () -> r.params(batch));
        // 有一个不合格就一个也不加
        assertTrue(r.params().isEmpty());
    }

    @Test
    void normalParamsPass() {
        Hj212Request r = Hj212Request.of(MN, "3021").param("PolId", "w01018").param("InfoId", "i13004")
                .param("i13004-Info", "168.0").param("BeginTime", "20240601064500")
                .params(Collections.singletonMap("SystemTime", "20240601085857"));
        assertEquals(5, r.params().size());
        // 值可以为空（组包时跳过），字段名不行
        Hj212Request.of(MN, "1011").param("PolId", null);
        assertTrue(Hj212Format.isSafeField(null));
        assertTrue(Hj212Format.isSafeField("中文日志 OK.-_:/"));
    }

    /**
     * 老的 send(mn, cn, params, timeout) 不抛异常：future 失败，什么也不发
     */
    @Test
    void legacySendFailsTheFuture() throws Exception {
        DialogHarness h = new DialogHarness().online(MN, Hj212Packet.VERSION_2017, "32");
        CompletableFuture<Hj212CommandSender.Result> f = h.sender.send(MN, "1000",
                Collections.singletonMap("OverTime", "10&&\r\n##0010"), 10);
        ExecutionException e = assertThrows(ExecutionException.class, f::get);
        assertInstanceOf(IllegalArgumentException.class, e.getCause());
        assertNull(h.readWire());
    }

    /**
     * 现场机的校时请求里 PolId 带着 = 这类字符：不照抄回 1012
     */
    @Test
    void timeCalibrationWithUnsafePolIdIsSkipped() {
        DialogHarness h = new DialogHarness(true).online(MN, Hj212Packet.VERSION_2017, "32");
        h.inject("QN=20240601085857223;ST=32;CN=1013;PW=123456;MN=" + MN + ";Flag=5;CP=&&PolId=w01018=1&&");
        // 9013 照回，1012 不发
        assertEquals("9013", h.read().getCn());
        assertNull(h.read());
        h.inject("QN=20240601085857224;ST=32;CN=1013;PW=123456;MN=" + MN + ";Flag=5;CP=&&PolId=w01018&&");
        assertEquals("9013", h.read().getCn());
        assertEquals("1012", h.read().getCn());
    }
}
