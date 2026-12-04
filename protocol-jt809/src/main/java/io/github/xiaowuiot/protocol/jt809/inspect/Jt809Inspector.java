package io.github.xiaowuiot.protocol.jt809.inspect;

import io.github.xiaowuiot.protocol.codec.inspect.Field;
import io.github.xiaowuiot.protocol.codec.inspect.FieldReader;
import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import io.github.xiaowuiot.protocol.codec.inspect.MessageInfo;
import io.github.xiaowuiot.protocol.codec.inspect.ObjectFields;
import io.github.xiaowuiot.protocol.codec.inspect.ProtocolInspector;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Codecs;
import io.github.xiaowuiot.protocol.jt809.codec.Jt809Escaper;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JT/T 809 报文解析器：按 5B…5D 切帧、反转义、CRC16 校验，数据头逐字节标注，数据体用平台的解码器展开。
 * 2011 版数据头 22 字节，2019 版多 8 字节 UTC 时间戳：看密钥后面 8 个字节像不像一个合理的时间来判断。
 */
public class Jt809Inspector implements ProtocolInspector {

    static final Map<Integer, String> NAMES = new LinkedHashMap<>();
    /** 平台能解析数据体的消息（加上没有数据体的链路保持） */
    static final List<Integer> IMPLEMENTED = Arrays.asList(0x1001, 0x1002, 0x1003, 0x1004, 0x1005, 0x1006, 0x9001, 0x9002, 0x9005, 0x9006,
            0x9101, 0x1200, 0x1300, 0x9300, 0x1400, 0x9400, 0x1500, 0x9500, 0x1600, 0x9600);

    static {
        String[][] n = {{"1001", "主链路登录请求"}, {"1002", "主链路登录应答"}, {"1003", "主链路注销请求"}, {"1004", "主链路注销应答"},
                {"1005", "主链路连接保持请求"}, {"1006", "主链路连接保持应答"}, {"1007", "主链路断开通知"}, {"1008", "下级平台主动关闭链路通知"},
                {"9001", "从链路连接请求"}, {"9002", "从链路连接应答"}, {"9003", "从链路注销请求"}, {"9004", "从链路注销应答"},
                {"9005", "从链路连接保持请求"}, {"9006", "从链路连接保持应答"}, {"9007", "从链路断开通知"}, {"9008", "上级平台主动关闭链路通知"},
                {"9101", "接收定位信息数量通知"}, {"1200", "主链路动态信息交换"}, {"9200", "从链路动态信息交换"},
                {"1300", "主链路平台间信息交互"}, {"9300", "从链路平台间信息交互"}, {"1400", "主链路报警信息交互"}, {"9400", "从链路报警信息交互"},
                {"1500", "主链路车辆监管"}, {"9500", "从链路车辆监管"}, {"1600", "主链路静态信息交换"}, {"9600", "从链路静态信息交换"}};
        for (String[] x : n) {
            NAMES.put(Integer.parseInt(x[0], 16), x[1]);
        }
    }

    @Override
    public String id() {
        return "jt809";
    }

    @Override
    public String name() {
        return "JT/T 809";
    }

    @Override
    public String standard() {
        return "JT/T 809-2011 / 2019";
    }

    @Override
    public String description() {
        return "道路运输车辆卫星定位系统平台数据交换：下级平台向上级平台（省市监管平台）转发定位、报警，接收查岗督办，主从双链路 TCP，帧以 0x5B 开头、0x5D 结尾";
    }

    @Override
    public int detect(byte[] data) {
        for (byte[] f : split(data)) {
            byte[] u = unescape(f);
            if (u.length >= 24 && Checksums.crc16CcittFalse(Unpooled.wrappedBuffer(u), 0, u.length - 2)
                    == (((u[u.length - 2] & 0xFF) << 8) | (u[u.length - 1] & 0xFF))) {
                return 95;
            }
        }
        return data.length > 0 && (data[0] & 0xFF) == 0x5B ? 40 : 0;
    }

    static List<byte[]> split(byte[] data) {
        List<byte[]> list = new ArrayList<>();
        int start = -1;
        for (int i = 0; i < data.length; i++) {
            int b = data[i] & 0xFF;
            if (b == 0x5B) {
                start = i;
            } else if (b == 0x5D && start >= 0) {
                list.add(Arrays.copyOfRange(data, start + 1, i));
                start = -1;
            }
        }
        return list;
    }

    static byte[] unescape(byte[] f) {
        ByteBuf out = Unpooled.buffer(f.length);
        Jt809Escaper.unescape(Unpooled.wrappedBuffer(f), 0, f.length, out);
        return ByteBufUtil.getBytes(out);
    }

    @Override
    public List<Frame> inspect(byte[] data) {
        List<Frame> out = new ArrayList<>();
        for (byte[] raw : split(data)) {
            out.add(frame(raw));
        }
        return out;
    }

    private Frame frame(byte[] raw) {
        byte[] u = unescape(raw);
        Frame fr = new Frame().setRawHex("5B" + ByteBufUtil.hexDump(raw).toUpperCase() + "5D").setHex(ByteBufUtil.hexDump(u).toUpperCase());
        if (raw.length != u.length) {
            fr.note("有 " + (raw.length - u.length) + " 处转义（0x5A / 0x5E 开头），字节位置按反转义之后算");
        }
        FieldReader r = new FieldReader(u, 0, Math.max(0, u.length - 2));
        try {
            Field head = new Field("数据头", 0, 0, "", "");
            fr.add(head);
            long len = r.peekU32();
            Field lf = r.u32(head, "数据长度（整包，含头尾标识）", null);
            if (len != u.length + 2) {
                lf.problem("实际整包 " + (u.length + 2) + " 字节");
                fr.problem("数据长度写的是 " + len + "，实际整包 " + (u.length + 2) + " 字节");
            }
            r.u32(head, "报文序列号", null);
            int msgId = r.peekU16();
            r.u16(head, "业务数据类型", v -> String.format("0x%04X %s", v, NAMES.getOrDefault(v, "未知")));
            fr.setMessageId(String.format("0x%04X", msgId)).setMessageName(NAMES.getOrDefault(msgId, "未知"))
                    .setDirection(msgId >= 0x9000 ? "down" : "up");
            r.u32(head, "下级平台接入码", null);
            r.bytes(head, "协议版本号", 3, b -> (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF));
            int enc = r.peekU8(r.position());
            r.u8(head, "加密标识", v -> v == 1 ? "1：加密" : "0：不加密");
            r.u32(head, "加密密钥", null);
            boolean v2019 = false;
            if (r.remaining() >= 8) {
                int p = r.position();
                long sec = 0;
                for (int i = 0; i < 8; i++) {
                    sec = sec << 8 | (u[p + i] & 0xFF);
                }
                // 2015~2040 年之间的秒数，认为是 2019 版的时间戳
                v2019 = sec > 1_420_000_000L && sec < 2_210_000_000L;
                if (v2019) {
                    long s = sec;
                    r.bytes(head, "时间戳（2019 版，UTC 秒）", 8, b -> Instant.ofEpochSecond(s).atZone(ZoneId.of("Asia/Shanghai")).toLocalDateTime().toString().replace('T', ' '));
                }
            }
            int headLen = r.position();
            Field h = new Field("数据头", 0, headLen, r.hex(0, headLen), headLen + " 字节，" + (v2019 ? "2019 版" : "2011 版"));
            head.getChildren().forEach(h::add);
            fr.getFields().set(0, h);

            int bodyLen = Math.max(0, u.length - 2 - headLen);
            Field body = new Field("数据体", headLen, bodyLen, r.hex(headLen, bodyLen), bodyLen + " 字节");
            fr.add(body);
            if (enc == 1) {
                body.value(bodyLen + " 字节（加密了，要有 M1 / IA1 / IC1 才能解开）");
            } else if (bodyLen > 0) {
                try {
                    Object obj = Jt809Codecs.Decoder.decodeBody(msgId, Unpooled.wrappedBuffer(u, headLen, bodyLen));
                    Field tree = ObjectFields.of("数据体", obj);
                    tree.getChildren().forEach(body::add);
                    if (body.getChildren().isEmpty() && tree.getValue() != null) {
                        body.value(tree.getValue());
                    }
                } catch (RuntimeException e) {
                    body.problem("解析失败：" + e.getMessage());
                    fr.problem("数据体和标准对不上：" + e);
                }
            }
            int expected = ((u[u.length - 2] & 0xFF) << 8) | (u[u.length - 1] & 0xFF);
            int actual = Checksums.crc16CcittFalse(Unpooled.wrappedBuffer(u), 0, u.length - 2);
            Field crc = new Field("CRC 校验码", u.length - 2, 2, String.format("%04X", expected), String.format("0x%04X", expected));
            if (expected != actual) {
                crc.problem("应该是 " + String.format("0x%04X", actual));
                fr.problem("CRC 不对：报文里是 " + String.format("%04X", expected) + "，计算是 " + String.format("%04X", actual));
            } else {
                crc.value(String.format("0x%04X（正确）", expected));
            }
            fr.add(crc);
        } catch (FieldReader.Truncated e) {
            fr.problem(e.getMessage());
        }
        return fr;
    }

    @Override
    public List<MessageInfo> messages() {
        List<MessageInfo> list = new ArrayList<>();
        for (Map.Entry<Integer, String> e : NAMES.entrySet()) {
            list.add(new MessageInfo(String.format("0x%04X", e.getKey()), e.getValue(), e.getKey() >= 0x9000 ? "down" : "up",
                    IMPLEMENTED.contains(e.getKey()), false));
        }
        return list;
    }
}
