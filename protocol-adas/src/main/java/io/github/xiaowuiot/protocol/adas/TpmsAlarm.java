package io.github.xiaowuiot.protocol.adas;

import io.netty.buffer.ByteBuf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 位置附加信息 0x66：胎压监测报警（TPMS）。报警类型不在头部，在后面每个轮胎里，一条报警可以带多个轮胎。
 * <pre>
 * 报警 ID DWORD | 标志状态 BYTE | 公共尾（车速……报警标识号）| 报警/事件列表总数 BYTE |
 * 每个轮胎：位置 BYTE（从左前轮开始编号）| 报警/事件类型 WORD（按位）| 胎压 WORD（kPa）| 胎温 WORD（℃）| 电池电量 WORD（%）
 * </pre>
 * 报警类型位：bit0 胎压（定时上报）、bit1 胎压过高、bit2 胎压过低、bit3 胎温过高、bit4 传感器异常、
 * bit5 胎压不平衡、bit6 慢漏气、bit7 电池电量低。
 */
public class TpmsAlarm extends SafetyAlarm {

    private static final String[] BITS = {"胎压上报", "胎压过高", "胎压过低", "胎温过高", "传感器异常", "胎压不平衡", "慢漏气", "电池电量低"};

    private final List<Tire> tires = new ArrayList<>();

    public static final class Tire {
        public final int position;
        public final int types;
        public final int kpa;
        public final int celsius;
        public final int battery;

        public Tire(int position, int types, int kpa, int celsius, int battery) {
            this.position = position;
            this.types = types;
            this.kpa = kpa;
            this.celsius = celsius;
            this.battery = battery;
        }

        public String getTypeNames() {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < BITS.length; i++) {
                if ((types >> i & 1) == 1) {
                    sb.append(sb.length() == 0 ? "" : "、").append(BITS[i]);
                }
            }
            return sb.length() == 0 ? BITS[0] : sb.toString();
        }

        @Override
        public String toString() {
            return position + "号 " + getTypeNames() + " " + kpa + "kPa " + celsius + "℃";
        }
    }

    public static TpmsAlarm decode(ByteBuf b) {
        return new TpmsAlarm().decodeFrom(b);
    }

    public TpmsAlarm tire(Tire t) {
        tires.add(t);
        return this;
    }

    @Override
    protected boolean hasType() {
        return false;
    }

    @Override
    protected boolean hasLevel() {
        return false;
    }

    @Override
    protected void decodeDetail(ByteBuf b) {
    }

    @Override
    protected void encodeDetail(ByteBuf out) {
    }

    /**
     * 报警标识号后面还有轮胎列表，不能只看剩余长度：先按苏标试，长度对不上再按粤标
     */
    @Override
    protected Dialect detectDialect(ByteBuf b) {
        int rest = b.readableBytes();
        for (Dialect d : Dialect.values()) {
            int markLen = d.markLength();
            if (rest > markLen) {
                int n = b.getUnsignedByte(b.readerIndex() + markLen);
                if (markLen + 1 + n * 9 == rest) {
                    return d;
                }
            }
        }
        return Dialect.JIANGSU;
    }

    @Override
    protected void decodeTail(ByteBuf b) {
        int n = b.readUnsignedByte();
        for (int i = 0; i < n; i++) {
            tires.add(new Tire(b.readUnsignedByte(), b.readUnsignedShort(), b.readUnsignedShort(), b.readUnsignedShort(),
                    b.readUnsignedShort()));
        }
    }

    @Override
    protected void encodeTail(ByteBuf out) {
        out.writeByte(tires.size());
        for (Tire t : tires) {
            out.writeByte(t.position).writeShort(t.types).writeShort(t.kpa).writeShort(t.celsius).writeShort(t.battery);
        }
    }

    public List<Tire> getTires() {
        return Collections.unmodifiableList(tires);
    }

    @Override
    public int peripheralId() {
        return 0x66;
    }

    @Override
    public String typeName() {
        for (Tire t : tires) {
            if ((t.types & 0xFE) != 0) {
                return "胎压报警：" + t.getTypeNames();
            }
        }
        return "胎压定时上报";
    }

    @Override
    public String toString() {
        return "TpmsAlarm{" + baseString() + ", tires=" + tires + '}';
    }
}
