package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.codec.session.SessionListener;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 密码错误的日志不随帧数增长：同一条连接同一个 MN 只记一次，换着 MN 刷的再按时间限频
 */
class PasswordFailureLogTest {

    private static String data(String mn) {
        return "QN=20240601085857223;ST=32;CN=2011;PW=wrong;MN=" + mn + ";Flag=4;CP=&&DataTime=20240601085800&&";
    }

    @Test
    void wrongPasswordFloodLogsOnlyAFewLines() throws Exception {
        SessionManager sessions = new SessionManager();
        AtomicInteger authFailures = new AtomicInteger();
        sessions.addListener(new SessionListener() {
            @Override
            public void onAuth(String protocol, Channel channel, String deviceId, String action, boolean success,
                               String detail) {
                if (!success) {
                    authFailures.incrementAndGet();
                }
            }
        });
        Hj212Server.Handler handler = new Hj212Server.Handler(sessions, (mn, pw) -> false,
                (s, p) -> CompletableFuture.completedFuture(null));
        EmbeddedChannel ch = DialogHarness.channel(handler);
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, "UTF-8"));
        try {
            for (int i = 0; i < 500; i++) {
                ch.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(data("88888880000001")), StandardCharsets.UTF_8));
            }
            for (int i = 0; i < 500; i++) {
                String mn = i % 2 == 0 ? "88888880000002" : "88888880000003";
                ch.writeInbound(Unpooled.copiedBuffer(Hj212Format.frame(data(mn)), StandardCharsets.UTF_8));
            }
        } finally {
            System.setErr(original);
        }
        String log = new String(captured.toByteArray(), StandardCharsets.UTF_8);
        int lines = log.split("密码错误", -1).length - 1;
        // 1000 帧密码错误：同一 MN 的 500 帧只记一次，交替的两个 MN 按时间限频，测试几百毫秒内跑完最多一两行
        // （限频是全局的，前面的测试刚打过的话这里一行也没有）
        assertTrue(lines <= 2, "日志行数 " + lines);
        // 认证失败的回调：同一 MN 连续的只报一次，交替的每次都报（由上层自己去重）
        assertEquals(1 + 500, authFailures.get());
        ch.finishAndReleaseAll();
    }
}
