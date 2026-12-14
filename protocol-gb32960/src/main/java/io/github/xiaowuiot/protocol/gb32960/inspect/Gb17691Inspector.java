package io.github.xiaowuiot.protocol.gb32960.inspect;

import io.github.xiaowuiot.protocol.codec.inspect.BuildTemplate;
import io.github.xiaowuiot.protocol.codec.inspect.Field;
import io.github.xiaowuiot.protocol.codec.inspect.FieldReader;
import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import io.github.xiaowuiot.protocol.codec.inspect.MessageInfo;
import io.github.xiaowuiot.protocol.codec.inspect.ObjectFields;
import io.github.xiaowuiot.protocol.codec.inspect.ProtocolInspector;
import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * GB 17691 帧头（HJ 1239、HJ 1322）的报文解析器：切包和 GB/T 32960 一样（## 开头、按长度切包、BCC 校验），
 * 帧头第 3 字节起是 17 位识别码、第 20 字节是终端软件版本号，没有应答标志。两个标准命令字和数据单元不同，由子类给出。
 * <p>
 * 自动识别看第 3 字节：GB/T 32960 帧头那里是应答标志（0xFE、0x01~0x03），GB 17691 帧头是识别码的第一个字符；
 * HJ 1239 和 HJ 1322 之间先看数据单元能不能按该标准完整解析；登入、登出、激活这些两个标准一样的，
 * 再看识别码的 VIN 校验位：对得上按 HJ 1239（VIN），对不上按 HJ 1322（MEIN）。
 */
public abstract class Gb17691Inspector implements ProtocolInspector {

    /** 数据单元解析结果和没解析的字节数 */
    protected static final class Decoded {
        final Object value;
        final int unparsed;

        protected Decoded(Object value, int unparsed) {
            this.value = value;
            this.unparsed = unparsed;
        }
    }

    /** 命令单元 → 名称 */
    protected abstract Map<Integer, String> commands();

    /** 帧头识别码的名称，如「车辆识别号（VIN）」 */
    protected abstract String idLabel();

    /** 构造报文时识别码的输入项名和默认值 */
    protected abstract String idKey();

    protected abstract String defaultId();

    protected abstract int timeSyncCommand();

    protected abstract int removalAlarmCommand();

    protected abstract int activationCommand();

    protected abstract int activationResultCommand();

    protected abstract Decoded decodeRealtime(byte[] d);

    protected abstract Object decodeActivation(byte[] d);

    /** 定位状态位的说明 */
    protected abstract String locationStatus(int v);

    /** 数据单元按本标准能不能完整解析（自动识别用） */
    protected abstract boolean plausible(int cmd, byte[] d);

    /** 识别码是车辆识别代号 VIN（HJ 1239）还是机械环保代码 MEIN（HJ 1322） */
    protected abstract boolean vinIdentifier();

    /**
     * VIN 校验位（GB 16735 / ISO 3779，第 9 位）对得上。登入、登出、激活这几种数据单元两个标准一模一样，
     * 只能看识别码像不像 VIN：对得上按 HJ 1239，对不上按 HJ 1322（MEIN 碰巧对上的概率约 1/11）
     */
    static boolean vinCheckDigitOk(byte[] data, int at) {
        if (data.length < at + 17) {
            return false;
        }
        final int[] weights = {8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2};
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            int v = vinValue((char) (data[at + i] & 0xFF));
            if (v < 0) {
                return false;
            }
            sum += v * weights[i];
        }
        int check = sum % 11;
        char expected = check == 10 ? 'X' : (char) ('0' + check);
        return (char) (data[at + 8] & 0xFF) == expected;
    }

    private static int vinValue(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        String letters = "ABCDEFGHJKLMNPRSTUVWXYZ";
        int[] values = {1, 2, 3, 4, 5, 6, 7, 8, 1, 2, 3, 4, 5, 7, 9, 2, 3, 4, 5, 6, 7, 8, 9};
        int i = letters.indexOf(c);
        return i < 0 ? -1 : values[i];
    }

    /** 实时信息停在了本标准的自定义信息类型上（自定义类型没有长度，后面读不了，但前面都对） */
    protected static boolean stoppedAtCustom(int stopType, int customFrom) {
        return stopType >= customFrom && stopType <= 0xFE;
    }

    @Override
    public int detect(byte[] data) {
        int start = GbInspector.indexOfStart(data, 0);
        if (start < 0) {
            return 0;
        }
        boolean idChar = data.length > start + 3 && alnum(data[start + 3]);
        if (data.length - start >= GbFrame.HEADER_LENGTH + 1) {
            int len = ((data[start + 22] & 0xFF) << 8) | (data[start + 23] & 0xFF);
            int total = GbFrame.HEADER_LENGTH + len + 1;
            if (data.length - start >= total
                    && GbInspector.bcc(data, start + 2, start + total - 1) == (data[start + total - 1] & 0xFF)) {
                if (!idChar) {
                    return 20;
                }
                byte[] body = Arrays.copyOfRange(data, start + GbFrame.HEADER_LENGTH, start + GbFrame.HEADER_LENGTH + len);
                boolean ok;
                try {
                    ok = data[start + 21] != GbFrame.PLAIN || plausible(data[start + 2] & 0xFF, body);
                } catch (RuntimeException e) {
                    ok = false;
                }
                boolean idMatches = vinCheckDigitOk(data, start + 3) == vinIdentifier();
                return 96 + (ok ? 2 : 0) + (idMatches ? 1 : 0);
            }
        }
        return idChar ? 32 : 20;
    }

    static boolean alnum(byte b) {
        return (b >= '0' && b <= '9') || (b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z');
    }

    @Override
    public List<Frame> inspect(byte[] data) {
        List<Frame> out = new ArrayList<>();
        int i = GbInspector.indexOfStart(data, 0);
        while (i >= 0) {
            int total = data.length - i;
            if (total >= GbFrame.HEADER_LENGTH) {
                int len = ((data[i + 22] & 0xFF) << 8) | (data[i + 23] & 0xFF);
                total = Math.min(total, GbFrame.HEADER_LENGTH + len + 1);
            }
            out.add(frame(Arrays.copyOfRange(data, i, i + total)));
            i = GbInspector.indexOfStart(data, i + Math.max(total, 2));
        }
        return out;
    }

    private String name(int cmd) {
        return commands().getOrDefault(cmd, "未知");
    }

    private String direction(int cmd) {
        return cmd == activationResultCommand() ? "down" : "up";
    }

    private Frame frame(byte[] u) {
        String hex = ByteBufUtil.hexDump(u).toUpperCase();
        Frame fr = new Frame().setRawHex(hex).setHex(hex);
        FieldReader r = new FieldReader(u, 0, Math.max(0, u.length - 1));
        try {
            Field head = new Field("数据头", 0, GbFrame.HEADER_LENGTH, r.hex(0, GbFrame.HEADER_LENGTH), "24 字节");
            fr.add(head);
            r.bytes(head, "起始符", 2, b -> "##");
            int cmd = r.peekU8(2);
            r.u8(head, "命令单元", v -> String.format("0x%02X %s", v, name(v)));
            int len0 = u.length >= GbFrame.HEADER_LENGTH ? ((u[22] & 0xFF) << 8) | (u[23] & 0xFF) : -1;
            fr.setMessageId(String.format("0x%02X", cmd)).setMessageName(name(cmd))
                    // 校时：终端发的数据单元为空，平台回的带 6 字节时间
                    .setDirection(cmd == timeSyncCommand() && len0 > 0 ? "down" : direction(cmd));
            r.string(head, idLabel(), 17, StandardCharsets.US_ASCII);
            r.u8(head, "终端软件版本号", null);
            int enc = r.peekU8(21);
            r.u8(head, "数据加密方式", v -> v == 1 ? "0x01 不加密" : v == 2 ? "0x02 RSA" : v == 3 ? "0x03 国密 SM2" : String.format("0x%02X 异常/无效", v));
            int len = r.peekU16();
            Field lf = r.u16(head, "数据单元长度", null);
            int actualLen = u.length - GbFrame.HEADER_LENGTH - 1;
            if (len != actualLen) {
                lf.problem("实际 " + Math.max(0, actualLen) + " 字节");
                fr.problem("数据单元长度写的是 " + len + "，实际 " + Math.max(0, actualLen) + " 字节" + (actualLen < len ? "（报文不完整）" : ""));
                if (actualLen < len) {
                    return fr;
                }
            }
            Field body = new Field("数据单元", GbFrame.HEADER_LENGTH, len, r.hex(GbFrame.HEADER_LENGTH, len), len + " 字节");
            fr.add(body);
            if (enc != GbFrame.PLAIN) {
                body.value(len + " 字节（加密了，解不开）");
            } else if (len > 0) {
                body(r, body, cmd, Arrays.copyOfRange(u, GbFrame.HEADER_LENGTH, GbFrame.HEADER_LENGTH + len), fr);
            }
            r.position(GbFrame.HEADER_LENGTH + len);
            int expected = u[u.length - 1] & 0xFF;
            int actual = GbInspector.bcc(u, 2, u.length - 1);
            Field c = new Field("校验码（BCC）", u.length - 1, 1, String.format("%02X", expected), null);
            if (expected == actual) {
                c.value(String.format("0x%02X（正确）", expected));
            } else {
                c.value(String.format("0x%02X", expected)).problem(String.format("应该是 0x%02X", actual));
                fr.problem(String.format("BCC 不对：报文里是 %02X，计算是 %02X", expected, actual));
            }
            fr.add(c);
        } catch (FieldReader.Truncated e) {
            fr.problem(e.getMessage());
        }
        return fr;
    }

    private void body(FieldReader r, Field body, int cmd, byte[] d, Frame fr) {
        try {
            if (cmd == 0x02 || cmd == 0x03) {
                Decoded rt = decodeRealtime(d);
                GbInspector.time(r, body, "数据发送时间");
                r.u16(body, "信息流水号", null);
                Field tree = ObjectFields.of("数据单元", rt.value);
                Field items = new Field("信息体（解码结果）", -1, 0, "", null);
                tree.getChildren().stream().filter(f -> !"time".equals(f.getName()) && !"flow".equals(f.getName())).forEach(items::add);
                body.add(items);
                if (rt.unparsed > 0) {
                    body.problem("末尾 " + rt.unparsed + " 字节没解析（不认识的信息类型或签名格式不对）");
                }
                return;
            }
            if (cmd == 0x01) {
                GbInspector.time(r, body, "数据采集时间");
                r.u16(body, "登入流水号", null);
                r.string(body, "ICCID", Math.min(20, r.remaining()), StandardCharsets.US_ASCII);
                return;
            }
            if (cmd == 0x04) {
                GbInspector.time(r, body, "登出时间");
                r.u16(body, "登出流水号", null);
                return;
            }
            if (cmd == timeSyncCommand()) {
                GbInspector.time(r, body, "平台时间");
                return;
            }
            if (cmd == removalAlarmCommand()) {
                GbInspector.time(r, body, "数据采集时间");
                r.u16(body, "流水号", null);
                r.u8(body, "定位状态", this::locationStatus);
                r.u32(body, "经度", v -> v == 0xFFFFFFFFL ? "无效" : String.format("%.6f°", v / 1_000_000.0));
                r.u32(body, "纬度", v -> v == 0xFFFFFFFFL ? "无效" : String.format("%.6f°", v / 1_000_000.0));
                return;
            }
            if (cmd == activationCommand()) {
                GbInspector.time(r, body, "数据采集时间");
                body.add(ObjectFields.of("激活信息（解码结果）", decodeActivation(d)));
                return;
            }
            if (cmd == activationResultCommand()) {
                r.u8(body, "状态码", v -> v == 1 ? "0x01 激活成功" : v == 2 ? "0x02 激活失败" : String.format("0x%02X 未知", v));
                r.u8(body, "信息", v -> v == 0 ? "0x00" : v == 1 ? "0x01 芯片已激活" : v == 2 ? "0x02 " + idLabel() + "错误" : String.format("0x%02X 未知", v));
                return;
            }
            body.value(d.length + " 字节");
        } catch (FieldReader.Truncated e) {
            throw e;
        } catch (RuntimeException e) {
            body.problem("解析失败：" + e.getMessage());
            fr.problem("数据单元和标准对不上：" + e);
        }
    }

    @Override
    public List<MessageInfo> messages() {
        List<MessageInfo> list = new ArrayList<>();
        for (Map.Entry<Integer, String> e : commands().entrySet()) {
            int c = e.getKey();
            list.add(new MessageInfo(String.format("0x%02X", c), e.getValue(), direction(c), true,
                    c == 0x01 || c == 0x04 || c == timeSyncCommand()));
        }
        return list;
    }

    @Override
    public List<BuildTemplate> templates() {
        String label = idLabel();
        List<BuildTemplate> list = new ArrayList<>();
        list.add(new BuildTemplate("0x01", name(0x01), "up")
                .input(idKey(), label, "text", defaultId(), "17 位")
                .input("version", "终端软件版本号", "number", "1", "0~255")
                .input("time", "采集时间", "time", "", "空着用当前时间")
                .input("serial", "登入流水号", "number", "1", "")
                .input("iccid", "ICCID", "text", "89860000000000000001", "20 位"));
        list.add(new BuildTemplate("0x04", name(0x04), "up")
                .input(idKey(), label, "text", defaultId(), "17 位")
                .input("version", "终端软件版本号", "number", "1", "0~255")
                .input("time", "登出时间", "time", "", "空着用当前时间")
                .input("serial", "登出流水号", "number", "1", ""));
        list.add(new BuildTemplate(String.format("0x%02X", timeSyncCommand()), name(timeSyncCommand()), "up")
                .input(idKey(), label, "text", defaultId(), "17 位")
                .input("version", "终端软件版本号", "number", "1", "0~255"));
        return list;
    }

    @Override
    public byte[] build(String messageId, Map<String, String> v) {
        int cmd = Integer.decode(messageId);
        String id = v.getOrDefault(idKey(), defaultId());
        int version = Integer.parseInt(v.getOrDefault("version", "1").trim());
        LocalDateTime time = GbInspector.parseTime(v.get("time"));
        int serial = Integer.parseInt(v.getOrDefault("serial", "1").trim());
        byte[] data;
        if (cmd == 0x01) {
            ByteBuf b = Unpooled.buffer();
            GbFrame.writeTime(b, time);
            b.writeShort(serial);
            byte[] iccid = new byte[20];
            byte[] src = v.getOrDefault("iccid", "89860000000000000001").getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(src, 0, iccid, 0, Math.min(20, src.length));
            b.writeBytes(iccid);
            data = ByteBufUtil.getBytes(b);
        } else if (cmd == 0x04) {
            data = Gb32960.Logout.encode(time, serial);
        } else if (cmd == timeSyncCommand()) {
            data = new byte[0];
        } else {
            throw new UnsupportedOperationException(name() + " 不支持构造 " + messageId);
        }
        ByteBuf out = Unpooled.buffer();
        GbFrame.gb17691(cmd, id, version, GbFrame.PLAIN, data).encode(out);
        return ByteBufUtil.getBytes(out);
    }
}
