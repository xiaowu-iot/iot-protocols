package io.github.xiaowuiot.protocol.codec.server;

import io.github.xiaowuiot.protocol.codec.util.NettyFutures;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.DefaultPromise;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.concurrent.Promise;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.BindException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcpServerTest {

    @Test
    void portZeroReportsBoundPort() throws Exception {
        TcpServer server = new TcpServer("测试服务", "test", 0, 60, 1, p -> {
        }, null);
        server.setBindAddress("127.0.0.1");
        assertEquals(0, server.getPort());
        server.start();
        try {
            int port = server.getPort();
            assertNotEquals(0, port);
            assertEquals(0, server.getConfiguredPort());
            try (Socket s = new Socket("127.0.0.1", port)) {
                assertTrue(s.isConnected());
            }
        } finally {
            server.stop();
        }
        // 停止后回到配置值
        assertEquals(0, server.getPort());
    }

    @Test
    void portInUseStillThrowsBindException() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            TcpServer server = new TcpServer("测试服务", "test", taken.getLocalPort(), 60, 1, p -> {
            }, null);
            server.setBindAddress("127.0.0.1");
            Exception e = assertThrows(Exception.class, server::start);
            assertTrue(e instanceof BindException || e instanceof IOException, e.toString());
        }
    }

    @Test
    void rawRecordingCanBeTurnedOff() {
        TcpServer on = new TcpServer("测试服务", "test", 0, 60, 1, p -> {
        }, null);
        EmbeddedChannel c1 = new EmbeddedChannel();
        on.initPipeline(c1.pipeline());
        assertTrue(on.isRawRecording());
        assertNotNull(c1.pipeline().get("rawRecorder"));

        TcpServer off = new TcpServer("测试服务", "test", 0, 60, 1, p -> {
        }, null);
        off.setRawRecording(false);
        EmbeddedChannel c2 = new EmbeddedChannel();
        off.initPipeline(c2.pipeline());
        assertNull(c2.pipeline().get("rawRecorder"));
        assertNotNull(c2.pipeline().get("ioStats"));
        assertNotNull(off.getRawRecorder());
        c1.finishAndReleaseAll();
        c2.finishAndReleaseAll();
    }

    @Test
    void nettyFuturesSyncAndAwait() throws Exception {
        Promise<String> ok = new DefaultPromise<>(GlobalEventExecutor.INSTANCE);
        CompletableFuture.runAsync(() -> ok.setSuccess("done"));
        assertEquals("done", NettyFutures.sync(ok));

        Promise<String> failed = new DefaultPromise<>(GlobalEventExecutor.INSTANCE);
        IllegalStateException cause = new IllegalStateException("x");
        failed.setFailure(cause);
        assertSame(cause, assertThrows(IllegalStateException.class, () -> NettyFutures.sync(failed)));

        Promise<String> never = new DefaultPromise<>(GlobalEventExecutor.INSTANCE);
        assertFalse(NettyFutures.awaitUninterruptibly(never, 50, TimeUnit.MILLISECONDS));
        never.setSuccess("late");
        assertTrue(NettyFutures.awaitUninterruptibly(never, 50, TimeUnit.MILLISECONDS));
        assertEquals("late", NettyFutures.toCompletable(never).get());
    }
}
