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
import io.github.xiaowuiot.protocol.gb32960.Hj1322;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HJ 1322 的报文解析器。切包和 GB/T 32960 一样（## 开头、按长度切包、BCC 校验），帧头是 GB 17691 的排布：
 * 第 3 字节起是 17 位机械环保代码、第 20 字节是终端软件版本号，没有应答标志。
 * 自动识别看第 3 字节：GB/T 32960 帧头那里是应答标志（0xFE、0x01~0x03），HJ 1322 是 MEIN 的第一个字符。
 */
public class Hj1322Inspector implements ProtocolInspector {

    private static final Map<Integer, String> CMDS = new LinkedHashMap<>();

    static {
        CMDS.put(Hj1322.LOGIN, "机械登入");
        CMDS.put(Hj1322.REALTIME, "实时信息");
        CMDS.put(Hj1322.REISSUE, "补传信息");
        CMDS.put(Hj1322.LOGOUT, "机械登出");
        CMDS.put(Hj1322.REMOVAL_ALARM, "拆除报警");
        CMDS.put(Hj1322.TIME_SYNC, "终端校时");
        CMDS.put(Hj1322.ACTIVATION, "激活信息");
        CMDS.put(Hj1322.ACTIVATION_RESULT, "激活结果应答");
    }

    @Override
    public String id() {
        return "hj1322";
    }

    @Override
    public String name() {
        return "HJ 1322";
    }

    @Override
    public String standard() {
        return "HJ 1322-2023";
    }

    @Override
    public String description() {
        return "非道路移动机械排放远程监控：排放控制诊断、NOx 浓度、SCR 温度、EGR 阀开度、统计值，TCP 直连，## 开头、按长度切包、BCC 校验，帧头带终端软件版本号、没有应答标志";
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
                return idChar ? 96 : 20;
            }
        }
        return idChar ? 32 : 20;
    }

    private static boolean alnum(byte b) {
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

    private Frame frame(byte[] u) {
        String hex = ByteBufUtil.hexDump(u).toUpperCase();
        Frame fr = new Frame().setRawHex(hex).setHex(hex);
        FieldReader r = new FieldReader(u, 0, Math.max(0, u.length - 1));
        try {
            Field head = new Field("数据头", 0, GbFrame.HEADER_LENGTH, r.hex(0, GbFrame.HEADER_LENGTH), "24 字节");
            fr.add(head);
            r.bytes(head, "起始符", 2, b -> "##");
            int cmd = r.peekU8(2);
            r.u8(head, "命令单元", v -> String.format("0x%02X %s", v, CMDS.getOrDefault(v, "未知")));
            fr.setMessageId(String.format("0x%02X", cmd)).setMessageName(CMDS.getOrDefault(cmd, "未知"))
                    .setDirection(cmd == Hj1322.ACTIVATION_RESULT ? "down" : "up");
            r.string(head, "机械环保代码（MEIN）", 17, StandardCharsets.US_ASCII);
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
            if (cmd == Hj1322.REALTIME || cmd == Hj1322.REISSUE) {
                Hj1322.Realtime rt = Hj1322.Realtime.decode(d);
                GbInspector.time(r, body, "数据发送时间");
                r.u16(body, "信息流水号", null);
                Field tree = ObjectFields.of("数据单元", rt);
                Field items = new Field("信息体（解码结果）", -1, 0, "", null);
                tree.getChildren().stream().filter(f -> !"time".equals(f.getName()) && !"flow".equals(f.getName())).forEach(items::add);
                body.add(items);
                if (rt.unparsed > 0) {
                    body.problem("末尾 " + rt.unparsed + " 字节没解析（不认识的信息类型或签名格式不对）");
                }
                return;
            }
            if (cmd == Hj1322.LOGIN) {
                GbInspector.time(r, body, "数据采集时间");
                r.u16(body, "登入流水号", null);
                r.string(body, "ICCID", Math.min(20, r.remaining()), StandardCharsets.US_ASCII);
                return;
            }
            if (cmd == Hj1322.LOGOUT) {
                GbInspector.time(r, body, "登出时间");
                r.u16(body, "登出流水号", null);
                return;
            }
            if (cmd == Hj1322.REMOVAL_ALARM) {
                GbInspector.time(r, body, "数据采集时间");
                r.u16(body, "流水号", null);
                r.u8(body, "状态位", v -> ((v & 1) == 0 ? "有效定位" : "无效定位") + ((v & 2) != 0 ? "，西经" : "，东经")
                        + ((v & 4) != 0 ? "，南纬" : "，北纬") + ((v & 8) != 0 ? "，终端与机械断开" : ""));
                r.u32(body, "经度", v -> v == 0xFFFFFFFFL ? "无效" : String.format("%.6f°", v / 1_000_000.0));
                r.u32(body, "纬度", v -> v == 0xFFFFFFFFL ? "无效" : String.format("%.6f°", v / 1_000_000.0));
                return;
            }
            if (cmd == Hj1322.ACTIVATION) {
                GbInspector.time(r, body, "数据采集时间");
                body.add(ObjectFields.of("激活信息（解码结果）", Hj1322.Activation.decode(d)));
                return;
            }
            if (cmd == Hj1322.ACTIVATION_RESULT) {
                r.u8(body, "状态码", v -> v == 1 ? "0x01 激活成功" : v == 2 ? "0x02 激活失败" : String.format("0x%02X 未知", v));
                r.u8(body, "信息", v -> v == 0 ? "0x00" : v == 1 ? "0x01 芯片已激活" : v == 2 ? "0x02 机械环保代码错误" : String.format("0x%02X 未知", v));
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
        for (Map.Entry<Integer, String> e : CMDS.entrySet()) {
            int c = e.getKey();
            list.add(new MessageInfo(String.format("0x%02X", c), e.getValue(), c == Hj1322.ACTIVATION_RESULT ? "down" : "up", true,
                    c == Hj1322.LOGIN || c == Hj1322.LOGOUT || c == Hj1322.TIME_SYNC));
        }
        return list;
    }

    @Override
    public List<BuildTemplate> templates() {
        List<BuildTemplate> list = new ArrayList<>();
        list.add(new BuildTemplate("0x01", "机械登入", "up")
                .input("mein", "机械环保代码", "text", "MDEMO000000000001", "17 位")
                .input("version", "终端软件版本号", "number", "1", "0~255")
                .input("time", "采集时间", "time", "", "空着用当前时间")
                .input("serial", "登入流水号", "number", "1", "")
                .input("iccid", "ICCID", "text", "89860000000000000001", "20 位"));
        list.add(new BuildTemplate("0x04", "机械登出", "up")
                .input("mein", "机械环保代码", "text", "MDEMO000000000001", "17 位")
                .input("version", "终端软件版本号", "number", "1", "0~255")
                .input("time", "登出时间", "time", "", "空着用当前时间")
                .input("serial", "登出流水号", "number", "1", ""));
        list.add(new BuildTemplate("0x06", "终端校时", "up")
                .input("mein", "机械环保代码", "text", "MDEMO000000000001", "17 位")
                .input("version", "终端软件版本号", "number", "1", "0~255"));
        return list;
    }

    @Override
    public byte[] build(String messageId, Map<String, String> v) {
        int cmd = Integer.decode(messageId);
        String mein = v.getOrDefault("mein", "MDEMO000000000001");
        int version = Integer.parseInt(v.getOrDefault("version", "1").trim());
        LocalDateTime time = GbInspector.parseTime(v.get("time"));
        int serial = Integer.parseInt(v.getOrDefault("serial", "1").trim());
        byte[] data;
        if (cmd == Hj1322.LOGIN) {
            data = Hj1322.Login.encode(time, serial, v.getOrDefault("iccid", "89860000000000000001"));
        } else if (cmd == Hj1322.LOGOUT) {
            data = Gb32960.Logout.encode(time, serial);
        } else if (cmd == Hj1322.TIME_SYNC) {
            data = new byte[0];
        } else {
            throw new UnsupportedOperationException(name() + " 不支持构造 " + messageId);
        }
        ByteBuf out = Unpooled.buffer();
        GbFrame.gb17691(cmd, mein, version, GbFrame.PLAIN, data).encode(out);
        return ByteBufUtil.getBytes(out);
    }
}
