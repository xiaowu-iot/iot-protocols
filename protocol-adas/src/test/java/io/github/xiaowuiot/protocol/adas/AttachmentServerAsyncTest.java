package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.adas.AttachmentBodies.AlarmAttachmentInfo;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileChunk;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileInfo;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileItem;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.UploadResult;
import io.github.xiaowuiot.protocol.codec.util.HexUtils;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.timeout.IdleStateHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;

import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.channel;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.encodeHex;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.readMessages;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.writeHex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 附件服务器：异步存储回调、可配置项、自动登记扩展。
 */
class AttachmentServerAsyncTest {

    private static final AlarmMark MARK = new AlarmMark("T138000", LocalDateTime.of(2026, 12, 1, 9, 0, 0), 0, 1);
    private static final String ALARM_NO = "0123456789abcdef0123456789abcdef";
    private static final String NAME = "00_64_6401_0_" + ALARM_NO + ".jpg";

    private int serial;

    @AfterEach
    void tearDown() {
        ActiveSafetyExtension.unregister();
    }

    @Test
    void completeOnlyAfterStored() {
        byte[] file = randomFile(6000);
        List<CompletableFuture<Void>> stores = new ArrayList<>();
        List<byte[]> stored = new ArrayList<>();
        List<String> allDone = new ArrayList<>();
        AttachmentServer server = AttachmentServer.builder().port(0).asyncListener(new AsyncAttachmentListener() {
            @Override
            public CompletableFuture<Void> onFile(AlarmAttachmentInfo info, FileInfo f, byte[] data) {
                stored.add(data);
                CompletableFuture<Void> cf = new CompletableFuture<>();
                stores.add(cf);
                return cf;
            }

            @Override
            public void onAllFiles(AlarmAttachmentInfo info) {
                allDone.add(info.alarmNo);
            }
        }).build();
        EmbeddedChannel ch = upload(server, file);

        FileInfo info = new FileInfo(NAME, AttachmentBodies.FILE_IMAGE, file.length);
        assertNull(sendAndRead(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, info), "存好之前不回 0x9212");
        assertEquals(1, stores.size());
        assertArrayEquals(file, stored.get(0));
        assertTrue(allDone.isEmpty());
        assertTrue(server.inFlightBytes() > 0, "存储完成前内存仍然计在在途字节里");

        // 终端等不及又发一次 0x1212：不重复交给平台
        assertNull(sendAndRead(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, info));
        assertEquals(1, stores.size());

        stores.get(0).complete(null);
        UploadResult r = readOutbound(ch).getBody();
        assertEquals(UploadResult.COMPLETE, r.result);
        assertEquals(Collections.singletonList(ALARM_NO), allDone);
        assertEquals(0, server.inFlightBytes());
        ch.finishAndReleaseAll();
    }

    @Test
    void storeFailureAsksTerminalToResendWholeFile() {
        byte[] file = randomFile(5000);
        List<CompletableFuture<Void>> stores = new ArrayList<>();
        AttachmentServer server = AttachmentServer.builder().port(0).asyncListener((info, f, data) -> {
            CompletableFuture<Void> cf = new CompletableFuture<>();
            stores.add(cf);
            return cf;
        }).build();
        EmbeddedChannel ch = upload(server, file);
        FileInfo info = new FileInfo(NAME, AttachmentBodies.FILE_IMAGE, file.length);
        sendAndRead(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, info);

        stores.get(0).completeExceptionally(new IOException("磁盘满"));
        UploadResult r = readOutbound(ch).getBody();
        assertEquals(UploadResult.RESEND, r.result);
        assertEquals(1, r.missing.size());
        assertEquals(0, r.missing.get(0).offset);
        assertEquals(file.length, r.missing.get(0).length);

        // 终端重传整个文件，再存一次
        sendChunk(ch, file, 0, file.length);
        assertNull(sendAndRead(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, info));
        assertEquals(2, stores.size());
        stores.get(1).complete(null);
        assertEquals(UploadResult.COMPLETE, readOutbound(ch).<UploadResult>getBody().result);
        ch.finishAndReleaseAll();
    }

    @Test
    void listenerThrowingCountsAsFailure() {
        byte[] file = randomFile(100);
        AttachmentServer server = AttachmentServer.builder().port(0).asyncListener((info, f, data) -> {
            throw new IllegalStateException("bug");
        }).build();
        EmbeddedChannel ch = upload(server, file);
        UploadResult r = sendAndRead(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE,
                new FileInfo(NAME, AttachmentBodies.FILE_IMAGE, file.length)).getBody();
        assertEquals(UploadResult.RESEND, r.result);
        assertTrue(ch.isActive());
        ch.finishAndReleaseAll();
    }

    @Test
    void configurableIdleAndThreads() throws Exception {
        AttachmentServer server = AttachmentServer.builder().port(0).bindAddress("127.0.0.1")
                .idleSeconds(120).workerThreads(2).rawRecording(false)
                .listener((info, f, data) -> {
                }).build();
        EmbeddedChannel ch = new EmbeddedChannel();
        server.getTcpServer().initPipeline(ch.pipeline());
        assertEquals(120_000, ((IdleStateHandler) ch.pipeline().get("idle")).getReaderIdleTimeInMillis());
        assertNull(ch.pipeline().get("rawRecorder"));
        ch.finishAndReleaseAll();

        server.start();
        try {
            assertNotEquals(0, server.getPort());
        } finally {
            server.stop();
        }
    }

    @Test
    void serverRegistersExtensionItself() {
        ActiveSafetyExtension.unregister();
        assertFalse(ActiveSafetyExtension.isRegistered());
        new AttachmentServer(0, (info, f, data) -> {
        });
        assertTrue(ActiveSafetyExtension.isRegistered());
    }

    /**
     * 0x1210 → 0x1211 → 整个文件的数据帧，停在 0x1212 之前
     */
    private EmbeddedChannel upload(AttachmentServer server, byte[] file) {
        EmbeddedChannel ch = new EmbeddedChannel();
        server.getTcpServer().initPipeline(ch.pipeline());
        List<FileItem> items = new ArrayList<>();
        items.add(new FileItem(NAME, file.length));
        sendAndRead(ch, ActiveSafetyExtension.ALARM_ATTACHMENT_INFO, new AlarmAttachmentInfo("T138000", MARK, ALARM_NO, 0, items));
        sendAndRead(ch, ActiveSafetyExtension.FILE_INFO, new FileInfo(NAME, AttachmentBodies.FILE_IMAGE, file.length));
        sendChunk(ch, file, 0, file.length);
        return ch;
    }

    private static byte[] randomFile(int size) {
        byte[] b = new byte[size];
        new Random(size).nextBytes(b);
        return b;
    }

    private static void sendChunk(EmbeddedChannel ch, byte[] file, int offset, int length) {
        ByteBuf b = Unpooled.buffer();
        byte[] part = new byte[length];
        System.arraycopy(file, offset, part, 0, length);
        new FileChunk(NAME, offset, part).encode(b);
        ch.writeInbound(b);
    }

    private Jt808Message sendAndRead(EmbeddedChannel ch, int msgId, Object body) {
        Jt808Header h = new Jt808Header();
        h.setMsgId(msgId);
        h.setPhone("013800138000");
        h.setSerialNo(++serial);
        writeHex(ch, encodeHex(new Jt808Message(h, body)));
        return readOutbound(ch);
    }

    private static Jt808Message readOutbound(EmbeddedChannel ch) {
        ByteBuf out = ch.readOutbound();
        if (out == null) {
            return null;
        }
        EmbeddedChannel c = channel();
        writeHex(c, HexUtils.toHex(out));
        out.release();
        Jt808Message m = readMessages(c).get(0);
        c.finishAndReleaseAll();
        return m;
    }
}
