package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 下发 1014：指定连接、NewSK 格式校验、日志里不出现 NewSK
 */
class SecretKeyCommandTest {

    static final String MN = "010000A8900016F000169DC0";
    static final String OTHER_MN = "010000A8900016F000169DC9";
    static final byte[] KEY = Hj212Crypto.key("0000000000000000");
    static final Hj212Codecs.KeyLookup KEYS = mn -> MN.equals(mn) ? Collections.singletonList(KEY)
            : Collections.<byte[]>emptyList();

    private static void online(EmbeddedChannel ch, String mn) {
        String data = "QN=20000101000000000;ST=32;CN=2011;PW=123456;MN=" + mn + ";Flag=8;CP=&&DataTime=20000101000000&&";
        ch.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(data), StandardCharsets.UTF_8));
    }

    private static Hj212Request setKey(String newSk) {
        return Hj212Request.of(MN, Hj212Commands.SECRET_KEY).param("SKCreateTime", "20240601085857223").param("NewSK", newSk);
    }

    @Test
    void sendsOnSpecifiedConnectionOnly() {
        DialogHarness h = new DialogHarness(false, KEYS);
        h.online(MN, Hj212Packet.VERSION_2025, "32");
        EmbeddedChannel other = DialogHarness.channel(h.handler, KEYS);
        online(other, OTHER_MN);

        CompletableFuture<Hj212CommandSender.Result> ok = h.sender.send(setKey("1111111111111111").channel(h.ch));
        assertFalse(ok.isDone());
        assertNotNull(h.readWire());

        // 指定的连接上不是这个 MN：不发
        CompletableFuture<Hj212CommandSender.Result> wrong = h.sender.send(setKey("1111111111111111").channel(other));
        ExecutionException e = assertThrows(ExecutionException.class, wrong::get);
        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertNull(other.readOutbound());
    }

    @Test
    void invalidNewSkIsNotSent() {
        DialogHarness h = new DialogHarness(false, KEYS);
        h.online(MN, Hj212Packet.VERSION_2025, "32");
        for (String bad : new String[]{"short", "11111111111111111", "111111111111111!", "１111111111111111"}) {
            ExecutionException e = assertThrows(ExecutionException.class, () -> h.sender.send(setKey(bad)).get());
            assertInstanceOf(IllegalArgumentException.class, e.getCause());
            assertNull(h.readWire());
        }
        assertFalse(h.sender.send(setKey("aZ09aZ09aZ09aZ09")).isCompletedExceptionally());
        assertNotNull(h.readWire());
    }

    @Test
    void newSkIsMaskedInToString() {
        String key = "SecretKey1234567";
        Hj212Packet p = new Hj212Packet().setCn(Hj212Commands.SECRET_KEY).setMn(MN).putParam("NewSK", key)
                .putParam("SKCreateTime", "20240601085857223");
        assertFalse(p.toString().contains(key));
        assertTrue(p.toString().contains("SKCreateTime=20240601085857223"));
        assertFalse(setKey(key).toString().contains(key));
        // 只是打日志时打码，报文本身不变
        assertTrue(Hj212Format.format(p).contains("NewSK=" + key));
    }
}
