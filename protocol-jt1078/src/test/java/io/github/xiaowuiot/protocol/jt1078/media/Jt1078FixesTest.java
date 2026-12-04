package io.github.xiaowuiot.protocol.jt1078.media;

import io.github.xiaowuiot.protocol.jt1078.FrameAssembler;
import io.github.xiaowuiot.protocol.jt1078.Jt1078Packet;
import io.github.xiaowuiot.protocol.jt1078.Jt1078PacketDecoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.Socket;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * μ 律 / IMA ADPCM 编码、FLV 头补发、StreamHub 时钟注入、MediaServer 不起 HTTP 和自定义流标识、SIM 卡号长度尽早识别。
 */
class Jt1078FixesTest {

    private static final byte[] SPS = {0, 0, 0, 1, 0x67, 0x42, (byte) 0xC0, 0x1E, 1, 2};
    private static final byte[] PPS = {0, 0, 0, 1, 0x68, (byte) 0xCE, 0x3C, (byte) 0x80};
    private static final byte[] IDR = {0, 0, 0, 1, 0x65, (byte) 0x88, 1, 2, 3};

    private static short[] sine(int n) {
        short[] pcm = new short[n];
        for (int i = 0; i < n; i++) {
            pcm[i] = (short) (8000 * Math.sin(2 * Math.PI * 440 * i / 8000.0) + 100);
        }
        return pcm;
    }

    private static byte[] le(short[] pcm) {
        byte[] b = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            b[2 * i] = (byte) pcm[i];
            b[2 * i + 1] = (byte) (pcm[i] >> 8);
        }
        return b;
    }

    private static short sample(byte[] le, int i) {
        return (short) ((le[2 * i] & 0xFF) | (le[2 * i + 1] << 8));
    }

    @Test
    void ulawRoundTrip() {
        short[] pcm = sine(320);
        byte[] u = AudioCodec.pcmToUlaw(le(pcm));
        assertEquals(320, u.length);
        byte[] back = AudioCodec.toPcm(Jt1078Packet.PT_G711U, u);
        for (int i = 0; i < pcm.length; i++) {
            // μ 律量化误差和幅度成正比，8000 左右的幅度误差在几百以内
            assertTrue(Math.abs(pcm[i] - sample(back, i)) <= Math.abs(pcm[i]) / 16 + 8, "第 " + i + " 个采样");
        }
        assertEquals(AudioCodec.pcmToUlaw(pcm)[10], u[10]);
    }

    @Test
    void imaAdpcmRoundTrip() {
        short[] pcm = sine(320);
        byte[] adpcm = AudioCodec.pcmToImaAdpcm(le(pcm));
        assertEquals(4 + 160, adpcm.length);
        byte[] back = AudioCodec.toPcm(Jt1078Packet.PT_ADPCMA, adpcm);
        assertEquals(320 * 2, back.length);
        // 步长从最小开始自适应，前几十个采样误差大；之后应当跟得上
        for (int i = 80; i < pcm.length; i++) {
            assertTrue(Math.abs(pcm[i] - sample(back, i)) < 1200, "第 " + i + " 个采样");
        }
    }

    /** 第一次写（FLV 文件头）写不进去的观看者：之后先补文件头，再序列头，再关键帧 */
    @Test
    void flvHeaderResentBeforeAnyTag() {
        MediaStream s = new MediaStream("k");
        List<byte[]> chunks = new ArrayList<>();
        int[] writes = {0};
        MediaStream.Subscriber sub = new MediaStream.Subscriber() {
            @Override
            public boolean write(ByteBuf data) {
                boolean ok = writes[0]++ > 0;
                if (ok) {
                    byte[] b = new byte[data.readableBytes()];
                    data.readBytes(b);
                    chunks.add(b);
                }
                data.release();
                return ok;
            }

            @Override
            public void close() {
            }

            @Override
            public String id() {
                return "slow";
            }
        };
        s.addSubscriber(sub);
        FrameAssembler a = new FrameAssembler();
        s.onFrame(a.add(new Jt1078Packet(Jt1078Packet.PT_H264, true, 0, "013800138000", 1, Jt1078Packet.TYPE_I,
                Jt1078Packet.ATOMIC, 1000, 0, 0, concat(SPS, PPS, IDR))));
        assertTrue(chunks.size() >= 3);
        assertEquals('F', chunks.get(0)[0]);
        assertEquals('L', chunks.get(0)[1]);
        assertEquals('V', chunks.get(0)[2]);
        // 序列头：视频 tag，AVCPacketType 0
        assertEquals(9, chunks.get(1)[0]);
        assertEquals(0, chunks.get(1)[12]);
        assertEquals(1, chunks.get(2)[12]);
        s.close();
    }

    @Test
    void streamHubClockInjected() {
        long[] now = {1_000_000};
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(now[0]);
            }
        };
        StreamHub hub = new StreamHub(30, 20, clock);
        List<String> idle = new CopyOnWriteArrayList<>();
        hub.setListener(idle::add);
        hub.subscribe("13800138000_1", new MediaStream.Subscriber() {
            @Override
            public boolean write(ByteBuf data) {
                data.release();
                return true;
            }

            @Override
            public void close() {
            }

            @Override
            public String id() {
                return "viewer";
            }
        });
        now[0] += 10_000;
        hub.checkTimeouts();
        assertTrue(idle.isEmpty());
        now[0] += 15_000;
        hub.checkTimeouts();
        assertEquals(1, idle.size());
        hub.shutdown();
    }

    @Test
    void mediaServerWithoutHttpAndCustomStreamKey() throws Exception {
        StreamHub hub = new StreamHub(30, 20);
        hub.setAuthorizer(new StreamHub.Authorizer() {
            @Override
            public boolean allowPublish(String key) {
                return key.startsWith("t1-");
            }

            @Override
            public boolean allowPlay(String key, String token) {
                return false;
            }
        });
        MediaServer server = new MediaServer(hub, "127.0.0.1", 0, -1, MediaServer.NO_HTTP, 0);
        server.setStreamKeyFunction((p, playback) -> "t1-" + p.streamKey());
        server.start();
        try {
            assertEquals(-1, server.httpPort());
            assertNotEquals(-1, server.livePort());
            ByteBuf buf = Unpooled.buffer();
            new Jt1078Packet(Jt1078Packet.PT_H264, true, 0, "013800138000", 1, Jt1078Packet.TYPE_I,
                    Jt1078Packet.ATOMIC, 1000, 0, 0, concat(SPS, PPS, IDR)).encode(buf, 6);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            try (Socket socket = new Socket("127.0.0.1", server.livePort())) {
                OutputStream out = socket.getOutputStream();
                out.write(bytes);
                out.flush();
                for (int i = 0; i < 50 && hub.get("t1-13800138000_1") == null; i++) {
                    Thread.sleep(100);
                }
                MediaStream s = hub.get("t1-13800138000_1");
                assertNotNull(s, "第一个包单独到达也能尽早识别 SIM 长度并推流");
                assertTrue(s.isPublishing());
            }
        } finally {
            server.stop();
        }
    }

    /** 只来了一个完整的包，后面没有下一个帧头：不再干等，6 字节和 10 字节都能马上解出来 */
    @Test
    void simLengthDetectedFromSinglePacket() {
        for (int simLength : new int[]{6, 10}) {
            for (int type : new int[]{Jt1078Packet.TYPE_I, Jt1078Packet.TYPE_AUDIO}) {
                ByteBuf buf = Unpooled.buffer();
                new Jt1078Packet(type == Jt1078Packet.TYPE_AUDIO ? Jt1078Packet.PT_G711A : Jt1078Packet.PT_H264, true, 0,
                        "013800138000", 3, type, Jt1078Packet.ATOMIC, 1000, 0, 0,
                        type == Jt1078Packet.TYPE_AUDIO ? new byte[]{(byte) 0xD5, 0x55, 0x12, 0x34} : concat(SPS, PPS, IDR))
                        .encode(buf, simLength);
                Jt1078PacketDecoder decoder = new Jt1078PacketDecoder(0);
                EmbeddedChannel ch = new EmbeddedChannel(decoder);
                ch.writeInbound(buf);
                Jt1078Packet p = ch.readInbound();
                assertNotNull(p, "SIM " + simLength + " 字节，类型 " + type);
                assertEquals("13800138000_3", p.streamKey());
                assertEquals(simLength, decoder.getSimLength());
                assertNull(ch.readInbound());
                ch.finishAndReleaseAll();
            }
        }
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) {
            n += p.length;
        }
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, o, p.length);
            o += p.length;
        }
        return out;
    }
}
