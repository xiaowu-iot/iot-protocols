package io.github.xiaowuiot.protocol.jt808.server;

import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.Auth;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.body.LocationQueryResponse;
import io.github.xiaowuiot.protocol.jt808.body.Register;
import io.github.xiaowuiot.protocol.jt808.body.RegisterResponse;
import io.github.xiaowuiot.protocol.jt808.body.TerminalParams;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.channel;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.encodeHex;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.writeHex;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Jt808Server 的扩展选项：应答通知监听器、流水线扩展、关闭原始报文记录、端口 0。
 */
class Jt808ServerOptionsTest {

    private final SessionManager sessions = new SessionManager();
    private final Jt808CommandSender sender = new Jt808CommandSender(sessions);
    private final List<Jt808Message> received = new ArrayList<>();
    private EmbeddedChannel ch;
    private int terminalSerial;

    private void setUp(boolean notifyResponses) {
        Jt808ServerHandler handler = new Jt808ServerHandler(sessions, new InMemoryAuthService(), sender,
                (session, msg) -> {
                    received.add(msg);
                    return CompletableFuture.completedFuture(null);
                });
        handler.setNotifyResponses(notifyResponses);
        ch = channel(handler);
        RegisterResponse rr = send(MessageId.REGISTER, new Register().setMakerId("TEST1").setModel("M1")
                .setTerminalId("T000001").setPlate("粤B12345")).getBody();
        send(MessageId.AUTH, new Auth(rr.getAuthCode()));
    }

    @Test
    void responsesNotNotifiedByDefault() throws Exception {
        setUp(false);
        CompletableFuture<Jt808Message> f = sender.send("13800138000", MessageId.QUERY_PARAMS, null, 3, TimeUnit.SECONDS);
        Jt808Message cmd = readOutbound();
        send(MessageId.QUERY_PARAMS_RESPONSE, new TerminalParams(cmd.getHeader().getSerialNo(),
                Collections.<Long, Object>singletonMap(TerminalParams.HEARTBEAT_INTERVAL, 60L)));
        assertNotNull(f.get(1, TimeUnit.SECONDS));
        assertTrue(received.isEmpty());
    }

    @Test
    void responsesNotifiedAfterMatching() throws Exception {
        setUp(true);
        // 0x0104 参数应答
        CompletableFuture<Jt808Message> f = sender.send("13800138000", MessageId.QUERY_PARAMS, null, 3, TimeUnit.SECONDS);
        Jt808Message cmd = readOutbound();
        assertNull(send(MessageId.QUERY_PARAMS_RESPONSE, new TerminalParams(cmd.getHeader().getSerialNo(),
                Collections.<Long, Object>singletonMap(TerminalParams.HEARTBEAT_INTERVAL, 60L))), "应答类消息不回应答");
        assertTrue(f.isDone(), "先交给指令发送器");
        assertEquals(1, received.size());
        assertEquals(MessageId.QUERY_PARAMS_RESPONSE, received.get(0).getMsgId());

        // 0x0201 位置查询应答
        CompletableFuture<Jt808Message> f2 = sender.send("13800138000", MessageId.LOCATION_QUERY, null, 3, TimeUnit.SECONDS);
        Jt808Message cmd2 = readOutbound();
        send(MessageId.LOCATION_QUERY_RESPONSE, new LocationQueryResponse(cmd2.getHeader().getSerialNo(),
                new Location().setLatitude(22.5).setLongitude(114.0).setTime(LocalDateTime.of(2026, 12, 1, 8, 0))));
        assertTrue(f2.isDone());
        assertEquals(MessageId.LOCATION_QUERY_RESPONSE, received.get(1).getMsgId());

        // 0x0001 通用应答，没有人在等的也通知
        send(MessageId.TERMINAL_GENERAL_RESPONSE, new GeneralResponse(999, MessageId.TEXT_MESSAGE, GeneralResponse.SUCCESS));
        assertEquals(3, received.size());
        assertEquals(MessageId.TERMINAL_GENERAL_RESPONSE, received.get(2).getMsgId());
    }

    @Test
    void pipelineCustomizerAndRawRecordingOff() {
        List<Integer> frames = new ArrayList<>();
        ChannelHandler tap = new FrameTap(frames);
        Jt808Server server = Jt808Server.builder().port(0).authService(new InMemoryAuthService())
                .rawRecording(false)
                .pipelineCustomizer(p -> p.addAfter("jt808FrameDecoder", "frameTap", tap))
                .build();
        EmbeddedChannel c = new EmbeddedChannel();
        server.getTcpServer().initPipeline(c.pipeline());
        assertNull(c.pipeline().get("rawRecorder"));
        assertNotNull(c.pipeline().get("frameTap"));
        List<String> names = c.pipeline().names();
        assertEquals(names.indexOf("jt808FrameDecoder") + 1, names.indexOf("frameTap"));

        Jt808Header h = new Jt808Header();
        h.setMsgId(MessageId.HEARTBEAT);
        h.setPhone("013800138000");
        writeHex(c, encodeHex(new Jt808Message(h, null)));
        assertEquals(1, frames.size(), "旁路看到一帧");
        c.finishAndReleaseAll();
    }

    @Test
    void rawRecordingOnByDefault() {
        Jt808Server server = Jt808Server.builder().port(0).authService(new InMemoryAuthService()).build();
        EmbeddedChannel c = new EmbeddedChannel();
        server.getTcpServer().initPipeline(c.pipeline());
        assertNotNull(c.pipeline().get("rawRecorder"));
        c.finishAndReleaseAll();
    }

    @Test
    void portZeroReturnsBoundPort() throws Exception {
        Jt808Server server = Jt808Server.builder().port(0).bindAddress("127.0.0.1")
                .authService(new InMemoryAuthService()).build();
        assertEquals(0, server.getPort());
        server.start();
        try {
            int port = server.getPort();
            assertNotEquals(0, port);
            try (Socket s = new Socket("127.0.0.1", port)) {
                assertTrue(s.isConnected());
            }
        } finally {
            server.stop();
        }
    }

    @ChannelHandler.Sharable
    private static final class FrameTap extends ChannelInboundHandlerAdapter {
        private final List<Integer> frames;

        FrameTap(List<Integer> frames) {
            this.frames = frames;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof ByteBuf) {
                frames.add(((ByteBuf) msg).readableBytes());
            }
            ctx.fireChannelRead(msg);
        }
    }

    private Jt808Message send(int msgId, Object body) {
        Jt808Header h = new Jt808Header();
        h.setMsgId(msgId);
        h.setPhone("013800138000");
        h.setSerialNo(terminalSerial++);
        writeHex(ch, encodeHex(new Jt808Message(h, body)));
        return readOutbound();
    }

    private Jt808Message readOutbound() {
        ByteBuf buf = ch.readOutbound();
        if (buf == null) {
            return null;
        }
        EmbeddedChannel terminal = channel();
        terminal.writeInbound(buf);
        Jt808Message msg = terminal.readInbound();
        terminal.finishAndReleaseAll();
        return msg;
    }
}
