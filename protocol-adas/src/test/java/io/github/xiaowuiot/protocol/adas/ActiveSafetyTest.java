package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.util.HexUtils;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.AlarmAttachmentInfo;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileChunk;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileInfo;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileItem;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.UploadCommand;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.UploadResult;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.channel;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.encodeHex;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.readMessages;
import static io.github.xiaowuiot.protocol.jt808.Jt808TestSupport.writeHex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActiveSafetyTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 10, 17, 9, 15, 30);
    private static final AlarmMark MARK = new AlarmMark("T138000", T0, 0, 2);
    private static final String ALARM_NO = "8f3c1b2a4d5e6f708192a3b4c5d6e7f8";

    @BeforeEach
    void setUp() {
        ActiveSafetyExtension.register();
    }

    @AfterEach
    void tearDown() {
        ActiveSafetyExtension.unregister();
    }

    @Test
    void adasAlarmInLocation() {
        AdasAlarm adas = new AdasAlarm().front(45, 12)
                .base(7, SafetyAlarm.FLAG_NONE, AdasAlarm.FORWARD_COLLISION, 2, 52, 22.543099, 114.057868, T0, MARK);
        Location l = location().putExtra(ActiveSafetyExtension.EXTRA_ADAS, adas);
        String hex = encodeHex(new Jt808Message(header(MessageId.LOCATION, 3), l));
        System.out.println("0x0200 带 0x64 ADAS 报警：" + hex);
        // 附加信息 ID 64，长度 2F = 47 字节
        assertTrue(hex.contains("642F00000007"));

        Location back = decode(hex).getBody();
        AdasAlarm a = (AdasAlarm) back.getExtras().get(ActiveSafetyExtension.EXTRA_ADAS);
        assertEquals("前向碰撞报警", a.typeName());
        assertEquals(2, a.getLevel());
        assertEquals(45, a.getFrontSpeed());
        assertEquals(12, a.getFrontDistance());
        assertEquals(T0, a.getTime());
        assertEquals("T138000", a.getMark().getTerminalId());
        assertEquals(2, a.getMark().getAttachmentCount());
        assertEquals(hex, encodeHex(decode(hex)));
    }

    @Test
    void dsmAlarmInLocation() {
        DsmAlarm dsm = new DsmAlarm().fatigue(8)
                .base(8, SafetyAlarm.FLAG_START, DsmAlarm.FATIGUE, 1, 60, 22.5, 114.0, T0, MARK);
        String hex = encodeHex(new Jt808Message(header(MessageId.LOCATION, 4),
                location().putExtra(ActiveSafetyExtension.EXTRA_DSM, dsm)));
        assertTrue(hex.contains("652F00000008"));
        DsmAlarm d = (DsmAlarm) ((Location) decode(hex).getBody()).getExtras().get(ActiveSafetyExtension.EXTRA_DSM);
        assertEquals("疲劳驾驶报警", d.typeName());
        assertEquals(8, d.getFatigueLevel());
        assertEquals(SafetyAlarm.FLAG_START, d.getFlag());
    }

    @Test
    void uploadCommandRoundTrip() {
        String hex = encodeHex(new Jt808Message(header(ActiveSafetyExtension.UPLOAD_COMMAND, 9),
                new UploadCommand("10.0.0.8", 7612, 0, MARK, ALARM_NO)));
        System.out.println("0x9208 报警附件上传指令：" + hex);
        UploadCommand c = decode(hex).getBody();
        assertEquals("10.0.0.8", c.host);
        assertEquals(7612, c.tcpPort);
        assertEquals(ALARM_NO, c.alarmNo);
        assertEquals(T0, c.mark.getTime());
    }

    @Test
    void tpmsAndBsdInLocation() {
        TpmsAlarm tpms = new TpmsAlarm().tire(new TpmsAlarm.Tire(0, 0b100, 520, 41, 90))
                .tire(new TpmsAlarm.Tire(3, 0b1000, 860, 88, 75))
                .base(9, SafetyAlarm.FLAG_NONE, 0, 0, 50, 22.5, 114.0, T0, MARK);
        BsdAlarm bsd = new BsdAlarm().base(10, SafetyAlarm.FLAG_NONE, BsdAlarm.LEFT_REAR, 0, 30, 22.5, 114.0, T0, MARK);
        String hex = encodeHex(new Jt808Message(header(MessageId.LOCATION, 5), location()
                .putExtra(ActiveSafetyExtension.EXTRA_TPMS, tpms).putExtra(ActiveSafetyExtension.EXTRA_BSD, bsd)));
        Location back = decode(hex).getBody();
        TpmsAlarm t = (TpmsAlarm) back.getExtras().get(ActiveSafetyExtension.EXTRA_TPMS);
        assertEquals(2, t.getTires().size());
        assertEquals("胎压过低", t.getTires().get(0).getTypeNames());
        assertEquals(860, t.getTires().get(1).kpa);
        assertEquals("胎压报警：胎压过低", t.typeName());
        BsdAlarm b = (BsdAlarm) back.getExtras().get(ActiveSafetyExtension.EXTRA_BSD);
        assertEquals("左侧后方接近报警", b.typeName());
        assertEquals(T0, b.getTime());
        assertEquals(hex, encodeHex(decode(hex)));
    }

    /**
     * 粤标：终端 ID 30 字节，报警标识号 39 字节，解码时按长度自动认出来
     */
    @Test
    void guangdongDialect() {
        AlarmMark gd = new AlarmMark(Dialect.GUANGDONG, "GD0000000000000000000000000001", T0, 1, 3);
        DsmAlarm dsm = new DsmAlarm().fatigue(5).base(11, SafetyAlarm.FLAG_NONE, DsmAlarm.PHONE_CALL, 2, 40, 23.1, 113.3, T0, gd);
        TpmsAlarm tpms = new TpmsAlarm().tire(new TpmsAlarm.Tire(1, 0b10, 990, 50, 80))
                .base(12, SafetyAlarm.FLAG_NONE, 0, 0, 40, 23.1, 113.3, T0, gd);
        String hex = encodeHex(new Jt808Message(header(MessageId.LOCATION, 6), location()
                .putExtra(ActiveSafetyExtension.EXTRA_DSM, dsm).putExtra(ActiveSafetyExtension.EXTRA_TPMS, tpms)));
        // 47 - 16 + 39 = 70 = 0x46
        assertTrue(hex.contains("654600"));
        Location back = decode(hex).getBody();
        DsmAlarm d = (DsmAlarm) back.getExtras().get(ActiveSafetyExtension.EXTRA_DSM);
        assertEquals(Dialect.GUANGDONG, d.getMark().getDialect());
        assertEquals("GD0000000000000000000000000001", d.getMark().getTerminalId());
        assertEquals(3, d.getMark().getAttachmentCount());
        TpmsAlarm t = (TpmsAlarm) back.getExtras().get(ActiveSafetyExtension.EXTRA_TPMS);
        assertEquals(Dialect.GUANGDONG, t.getMark().getDialect());
        assertEquals(990, t.getTires().get(0).kpa);

        UploadCommand c = decode(encodeHex(new Jt808Message(header(ActiveSafetyExtension.UPLOAD_COMMAND, 7),
                new UploadCommand("10.0.0.8", 7612, 0, gd, ALARM_NO)))).getBody();
        assertEquals(Dialect.GUANGDONG, c.mark.getDialect());
        assertEquals(ALARM_NO, c.alarmNo);

        List<FileItem> items = new ArrayList<>();
        items.add(new FileItem("00_65_6502_0_" + ALARM_NO + ".jpg", 1234));
        AlarmAttachmentInfo info = decode(encodeHex(new Jt808Message(header(ActiveSafetyExtension.ALARM_ATTACHMENT_INFO, 8),
                new AlarmAttachmentInfo(gd.getTerminalId(), gd, ALARM_NO, 0, items)))).getBody();
        assertEquals(gd.getTerminalId(), info.terminalId);
        assertEquals(Dialect.GUANGDONG, info.mark.getDialect());
        assertEquals(1234, info.files.get(0).size);
    }

    /**
     * 808 帧和数据帧混在一起，一个字节一个字节地到达；数据帧的内容里故意放了 7E
     */
    @Test
    void splitterHandlesMixedStreamByteByByte() {
        byte[] data = new byte[300];
        Arrays.fill(data, (byte) 0x7E);
        ByteBuf all = Unpooled.buffer();
        all.writeBytes(HexUtils.fromHex(encodeHex(new Jt808Message(header(ActiveSafetyExtension.FILE_INFO, 1),
                new FileInfo("a.jpg", AttachmentBodies.FILE_IMAGE, 300)))));
        new FileChunk("a.jpg", 0, data).encode(all);
        all.writeBytes(HexUtils.fromHex(encodeHex(new Jt808Message(header(ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, 2),
                new FileInfo("a.jpg", AttachmentBodies.FILE_IMAGE, 300)))));

        EmbeddedChannel ch = new EmbeddedChannel();
        ch.pipeline().addLast(new AttachmentFrameSplitter(64 * 1024));
        Jt808Codecs.addTo(ch.pipeline());
        while (all.isReadable()) {
            ch.writeInbound(all.readRetainedSlice(1));
        }
        all.release();

        Jt808Message first = ch.readInbound();
        FileChunk chunk = ch.readInbound();
        Jt808Message last = ch.readInbound();
        assertEquals(ActiveSafetyExtension.FILE_INFO, first.getMsgId());
        assertEquals("a.jpg", chunk.name);
        assertArrayEquals(data, chunk.data);
        assertEquals(ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, last.getMsgId());
        assertNull(ch.readInbound());
        ch.finishAndReleaseAll();
    }

    /**
     * 完整流程：0x1210 → 0x1211 → 数据帧（故意漏掉一帧）→ 0x1212 → 0x9212 要求补传 → 补传 → 0x1212 → 0x9212 完成
     */
    @Test
    void uploadWithResend() {
        byte[] jpeg = new byte[10_000];
        new Random(1).nextBytes(jpeg);
        String name = ActiveSafetyExtension.fileName(AttachmentBodies.FILE_IMAGE,
                new AdasAlarm().base(7, 0, AdasAlarm.FORWARD_COLLISION, 2, 52, 0, 0, T0, MARK), 0, ALARM_NO, "jpg");
        assertEquals("00_64_6401_0_" + ALARM_NO + ".jpg", name);

        List<byte[]> received = new ArrayList<>();
        List<String> allDone = new ArrayList<>();
        AttachmentServer server = new AttachmentServer(0, new AttachmentListener() {
            @Override
            public void onFile(AlarmAttachmentInfo info, FileInfo file, byte[] data) {
                received.add(data);
            }

            @Override
            public void onAllFiles(AlarmAttachmentInfo info) {
                allDone.add(info.alarmNo);
            }
        });
        EmbeddedChannel ch = new EmbeddedChannel();
        server.getTcpServer().initPipeline(ch.pipeline());

        List<FileItem> items = new ArrayList<>();
        items.add(new FileItem(name, jpeg.length));
        GeneralResponse r = send(ch, ActiveSafetyExtension.ALARM_ATTACHMENT_INFO,
                new AlarmAttachmentInfo("T138000", MARK, ALARM_NO, 0, items)).getBody();
        assertEquals(GeneralResponse.SUCCESS, r.getResult());
        FileInfo info = new FileInfo(name, AttachmentBodies.FILE_IMAGE, jpeg.length);
        r = send(ch, ActiveSafetyExtension.FILE_INFO, info).getBody();
        assertEquals(GeneralResponse.SUCCESS, r.getResult());

        // 4KB 一帧，共 3 帧，漏掉中间那帧
        sendChunk(ch, name, jpeg, 0, 4096);
        sendChunk(ch, name, jpeg, 8192, jpeg.length - 8192);
        UploadResult result = send(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, info).getBody();
        assertEquals(UploadResult.RESEND, result.result);
        assertEquals(1, result.missing.size());
        assertEquals(4096, result.missing.get(0).offset);
        assertEquals(4096, result.missing.get(0).length);
        assertTrue(received.isEmpty());

        sendChunk(ch, name, jpeg, 4096, 4096);
        result = send(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, info).getBody();
        assertEquals(UploadResult.COMPLETE, result.result);
        assertEquals(1, received.size());
        assertArrayEquals(jpeg, received.get(0));
        assertEquals(ALARM_NO, allDone.get(0));
        ch.finishAndReleaseAll();
    }

    /**
     * 重复的数据帧让收到的字节总数凑够了文件大小，但中间还是缺一段
     */
    @Test
    void duplicateChunksDoNotHideGap() {
        byte[] file = new byte[8192];
        AttachmentServer server = new AttachmentServer(0, (info, f, data) -> {
        });
        EmbeddedChannel ch = new EmbeddedChannel();
        server.getTcpServer().initPipeline(ch.pipeline());
        List<FileItem> items = new ArrayList<>();
        items.add(new FileItem("b.jpg", file.length));
        send(ch, ActiveSafetyExtension.ALARM_ATTACHMENT_INFO, new AlarmAttachmentInfo("T138000", MARK, ALARM_NO, 0, items));
        FileInfo info = new FileInfo("b.jpg", AttachmentBodies.FILE_IMAGE, file.length);
        send(ch, ActiveSafetyExtension.FILE_INFO, info);
        sendChunk(ch, "b.jpg", file, 0, 4096);
        sendChunk(ch, "b.jpg", file, 0, 4096);
        UploadResult result = send(ch, ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, info).getBody();
        assertEquals(UploadResult.RESEND, result.result);
        assertEquals(4096, result.missing.get(0).offset);
        ch.finishAndReleaseAll();
    }

    private static void sendChunk(EmbeddedChannel ch, String name, byte[] file, int offset, int length) {
        ByteBuf b = Unpooled.buffer();
        new FileChunk(name, offset, Arrays.copyOfRange(file, offset, offset + length)).encode(b);
        ch.writeInbound(b);
    }

    private static int serial;

    private static Jt808Message send(EmbeddedChannel ch, int msgId, Object body) {
        writeHex(ch, encodeHex(new Jt808Message(header(msgId, ++serial), body)));
        ByteBuf out = ch.readOutbound();
        Jt808Message m = decode(HexUtils.toHex(out));
        out.release();
        return m;
    }

    private static Jt808Message decode(String hex) {
        EmbeddedChannel c = channel();
        writeHex(c, hex);
        Jt808Message m = readMessages(c).get(0);
        c.finishAndReleaseAll();
        assertInstanceOf(Jt808Message.class, m);
        return m;
    }

    private static Location location() {
        return new Location().setStatus(3).setLatitude(22.543099).setLongitude(114.057868)
                .setSpeed(52).setDirection(90).setTime(T0.plusSeconds(2));
    }

    private static Jt808Header header(int msgId, int serial) {
        Jt808Header h = new Jt808Header();
        h.setMsgId(msgId);
        h.setPhone("013800138000");
        h.setSerialNo(serial);
        return h;
    }
}
