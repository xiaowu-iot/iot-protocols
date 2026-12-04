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
import io.github.xiaowuiot.protocol.gb32960.Hj1239;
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
 * GB/T 32960 和 HJ 1239 的报文解析器：两个标准帧格式一样（## 开头、按长度切包、BCC 校验），命令和数据单元不同，
 * 所以同一个类按标准各建一个实例。光看帧分不出是哪个标准，自动识别时 32960 优先，HJ 1239 的报文需要手动选协议。
 */
public class GbInspector implements ProtocolInspector {

    private static final Map<Integer, String> GB_CMDS = new LinkedHashMap<>();
    private static final Map<Integer, String> HJ_CMDS = new LinkedHashMap<>();
    private static final Map<Integer, String> RESPONSES = new LinkedHashMap<>();

    static {
        GB_CMDS.put(Gb32960.LOGIN, "车辆登入");
        GB_CMDS.put(Gb32960.REALTIME, "实时信息上报");
        GB_CMDS.put(Gb32960.REISSUE, "补发信息上报");
        GB_CMDS.put(Gb32960.LOGOUT, "车辆登出");
        GB_CMDS.put(Gb32960.PLATFORM_LOGIN, "平台登入");
        GB_CMDS.put(Gb32960.PLATFORM_LOGOUT, "平台登出");
        GB_CMDS.put(Gb32960.HEARTBEAT, "心跳");
        GB_CMDS.put(Gb32960.TIME_SYNC, "终端校时");
        HJ_CMDS.put(Hj1239.LOGIN, "车辆登入");
        HJ_CMDS.put(Hj1239.REALTIME, "实时信息上报");
        HJ_CMDS.put(Hj1239.REISSUE, "补发信息上报");
        HJ_CMDS.put(Hj1239.LOGOUT, "车辆登出");
        HJ_CMDS.put(Hj1239.TIME_SYNC, "终端校时");
        RESPONSES.put(GbFrame.CMD, "命令（请求）");
        RESPONSES.put(GbFrame.OK, "成功");
        RESPONSES.put(GbFrame.ERROR, "错误");
        RESPONSES.put(GbFrame.VIN_DUPLICATE, "VIN 重复");
    }

    private final boolean hj;

    /** GB/T 32960 */
    public GbInspector() {
        this(false);
    }

    protected GbInspector(boolean hj) {
        this.hj = hj;
    }

    public static GbInspector gb32960() {
        return new GbInspector(false);
    }

    public static GbInspector hj1239() {
        return new Hj1239Inspector();
    }

    private Map<Integer, String> cmds() {
        return hj ? HJ_CMDS : GB_CMDS;
    }

    @Override
    public String id() {
        return hj ? "hj1239" : "gb32960";
    }

    @Override
    public String name() {
        return hj ? "HJ 1239" : "GB/T 32960";
    }

    @Override
    public String standard() {
        return hj ? "HJ 1239-2021" : "GB/T 32960.3-2016";
    }

    @Override
    public String description() {
        return hj ? "重型柴油车排放远程监控：OBD 故障、NOx 浓度、SCR 温度、尿素余量，TCP 直连，帧格式和 GB/T 32960 相同"
                : "电动汽车远程服务与管理：整车、驱动电机、电池单体电压和温度、报警，TCP 直连，## 开头、按长度切包、BCC 校验";
    }

    @Override
    public int detect(byte[] data) {
        int start = indexOfStart(data, 0);
        if (start < 0) {
            return 0;
        }
        if (data.length - start >= GbFrame.HEADER_LENGTH + 1) {
            int len = ((data[start + 22] & 0xFF) << 8) | (data[start + 23] & 0xFF);
            int total = GbFrame.HEADER_LENGTH + len + 1;
            if (data.length - start >= total && bcc(data, start + 2, start + total - 1) == (data[start + total - 1] & 0xFF)) {
                return hj ? 90 : 95;
            }
        }
        return hj ? 30 : 35;
    }

    private static int indexOfStart(byte[] d, int from) {
        for (int i = from; i + 1 < d.length; i++) {
            if (d[i] == '#' && d[i + 1] == '#') {
                return i;
            }
        }
        return -1;
    }

    private static int bcc(byte[] d, int from, int to) {
        int x = 0;
        for (int i = from; i < to; i++) {
            x ^= d[i];
        }
        return x & 0xFF;
    }

    @Override
    public List<Frame> inspect(byte[] data) {
        List<Frame> out = new ArrayList<>();
        int i = indexOfStart(data, 0);
        while (i >= 0) {
            int total = data.length - i;
            if (total >= GbFrame.HEADER_LENGTH) {
                int len = ((data[i + 22] & 0xFF) << 8) | (data[i + 23] & 0xFF);
                total = Math.min(total, GbFrame.HEADER_LENGTH + len + 1);
            }
            out.add(frame(Arrays.copyOfRange(data, i, i + total)));
            i = indexOfStart(data, i + Math.max(total, 2));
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
            r.u8(head, "命令标识", v -> String.format("0x%02X %s", v, cmds().getOrDefault(v, "未知")));
            int resp = r.peekU8(3);
            r.u8(head, "应答标志", v -> String.format("0x%02X %s", v, RESPONSES.getOrDefault(v, "未知")));
            fr.setMessageId(String.format("0x%02X", cmd)).setMessageName(cmds().getOrDefault(cmd, "未知") + (resp == GbFrame.CMD ? "" : " 应答"))
                    .setDirection(resp == GbFrame.CMD && cmd != Gb32960.TIME_SYNC ? "up" : "down");
            r.string(head, "唯一识别码（VIN）", 17, StandardCharsets.US_ASCII);
            int enc = r.peekU8(21);
            r.u8(head, "数据单元加密方式", v -> v == 1 ? "0x01 不加密" : v == 2 ? "0x02 RSA" : v == 3 ? "0x03 AES128" : String.format("0x%02X 异常/无效", v));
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
                body(r, body, cmd, resp, Arrays.copyOfRange(u, GbFrame.HEADER_LENGTH, GbFrame.HEADER_LENGTH + len), fr);
            }
            r.position(GbFrame.HEADER_LENGTH + len);
            int expected = u[u.length - 1] & 0xFF;
            int actual = bcc(u, 2, u.length - 1);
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

    private void body(FieldReader r, Field body, int cmd, int resp, byte[] d, Frame fr) {
        try {
            if (resp != GbFrame.CMD) {
                // 应答只带回请求里的时间
                if (d.length >= 6) {
                    time(r, body, "数据采集时间");
                }
                return;
            }
            boolean realtime = cmd == 0x02 || cmd == 0x03;
            if (realtime) {
                Object obj = hj ? Hj1239.Realtime.decode(d) : Gb32960.Realtime.decode(d);
                time(r, body, "数据采集时间");
                Field tree = ObjectFields.of("数据单元", obj);
                Field items = new Field("信息体（解码结果）", -1, 0, "", null);
                tree.getChildren().stream().filter(f -> !"time".equals(f.getName())).forEach(items::add);
                body.add(items);
                return;
            }
            if (cmd == 0x01) {
                time(r, body, "数据采集时间");
                r.u16(body, "登入流水号", null);
                r.string(body, "ICCID", 20, StandardCharsets.US_ASCII);
                if (!hj && r.remaining() >= 2) {
                    int n = r.peekU8(r.position());
                    r.u8(body, "可充电储能子系统数", null);
                    int m = r.peekU8(r.position());
                    r.u8(body, "系统编码长度", null);
                    for (int i = 0; i < n && r.remaining() >= m; i++) {
                        r.string(body, "系统编码 " + (i + 1), m, StandardCharsets.US_ASCII);
                    }
                }
                return;
            }
            if (cmd == 0x04) {
                time(r, body, "登出时间");
                r.u16(body, "登出流水号", null);
                return;
            }
            if (!hj && (cmd == Gb32960.PLATFORM_LOGIN || cmd == Gb32960.PLATFORM_LOGOUT)) {
                time(r, body, "时间");
                r.u16(body, "流水号", null);
                if (cmd == Gb32960.PLATFORM_LOGIN) {
                    r.string(body, "平台用户名", 12, StandardCharsets.US_ASCII);
                    r.bytes(body, "平台密码", 20, b -> "（不显示）");
                    r.u8(body, "加密规则", null);
                }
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

    private static void time(FieldReader r, Field parent, String name) {
        r.bytes(parent, name, 6, b -> {
            try {
                return LocalDateTime.of(2000 + (b[0] & 0xFF), b[1], b[2], b[3], b[4], b[5]).toString().replace('T', ' ');
            } catch (RuntimeException e) {
                return "时间不合法";
            }
        });
    }

    @Override
    public List<MessageInfo> messages() {
        List<MessageInfo> list = new ArrayList<>();
        for (Map.Entry<Integer, String> e : cmds().entrySet()) {
            int c = e.getKey();
            boolean down = hj ? c == Hj1239.TIME_SYNC : c == Gb32960.TIME_SYNC;
            list.add(new MessageInfo(String.format("0x%02X", c), e.getValue(), down ? "down" : "up", true,
                    c == 0x01 || c == 0x04 || (!hj && c == Gb32960.HEARTBEAT)));
        }
        return list;
    }

    @Override
    public List<BuildTemplate> templates() {
        List<BuildTemplate> list = new ArrayList<>();
        list.add(new BuildTemplate("0x01", "车辆登入", "up")
                .input("vin", "VIN", "text", "LDEMO000000000001", "17 位")
                .input("time", "采集时间", "time", "", "空着用当前时间")
                .input("serial", "登入流水号", "number", "1", "")
                .input("iccid", "ICCID", "text", "89860000000000000001", "20 位"));
        list.add(new BuildTemplate("0x04", "车辆登出", "up")
                .input("vin", "VIN", "text", "LDEMO000000000001", "17 位")
                .input("time", "登出时间", "time", "", "空着用当前时间")
                .input("serial", "登出流水号", "number", "1", ""));
        if (!hj) {
            list.add(new BuildTemplate("0x07", "心跳", "up")
                    .input("vin", "VIN", "text", "LDEMO000000000001", "17 位"));
        }
        return list;
    }

    @Override
    public byte[] build(String messageId, Map<String, String> v) {
        int cmd = Integer.decode(messageId);
        String vin = v.getOrDefault("vin", "LDEMO000000000001");
        LocalDateTime time = parseTime(v.get("time"));
        int serial = Integer.parseInt(v.getOrDefault("serial", "1").trim());
        byte[] data;
        if (cmd == 0x01) {
            data = Gb32960.Login.encode(time, serial, v.getOrDefault("iccid", "89860000000000000001"));
        } else if (cmd == 0x04) {
            ByteBuf b = Unpooled.buffer();
            GbFrame.writeTime(b, time);
            b.writeShort(serial);
            data = ByteBufUtil.getBytes(b);
        } else if (cmd == Gb32960.HEARTBEAT && !hj) {
            data = new byte[0];
        } else {
            throw new UnsupportedOperationException(name() + " 不支持构造 " + messageId);
        }
        ByteBuf out = Unpooled.buffer();
        new GbFrame(cmd, GbFrame.CMD, vin, GbFrame.PLAIN, data).encode(out);
        return ByteBufUtil.getBytes(out);
    }

    private static LocalDateTime parseTime(String s) {
        if (s == null || s.trim().isEmpty()) {
            return LocalDateTime.now().withNano(0);
        }
        return LocalDateTime.parse(s.trim().replace(' ', 'T'));
    }
}
