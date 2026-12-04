package io.github.xiaowuiot.protocol.adas;

import io.netty.buffer.ByteBuf;

/**
 * 位置附加信息 0x65：驾驶员状态监测报警（DSM），苏标 47 字节、粤标 70 字节。
 * <pre>
 * 公共头 | 疲劳程度 BYTE（1~10，越大越疲劳） | 预留 BYTE[4] | 公共尾
 * </pre>
 */
public class DsmAlarm extends SafetyAlarm {

    public static final int FATIGUE = 0x01;
    public static final int PHONE_CALL = 0x02;
    public static final int SMOKING = 0x03;
    public static final int DISTRACTION = 0x04;
    public static final int DRIVER_ABNORMAL = 0x05;
    public static final int AUTO_CAPTURE = 0x10;
    public static final int DRIVER_CHANGE = 0x11;

    private int fatigueLevel;

    public static DsmAlarm decode(ByteBuf b) {
        return new DsmAlarm().decodeFrom(b);
    }

    @Override
    protected void decodeDetail(ByteBuf b) {
        fatigueLevel = b.readUnsignedByte();
        b.skipBytes(4);
    }

    @Override
    protected void encodeDetail(ByteBuf out) {
        out.writeByte(fatigueLevel);
        out.writeZero(4);
    }

    public DsmAlarm fatigue(int level) {
        this.fatigueLevel = level;
        return this;
    }

    @Override
    public int peripheralId() {
        return 0x65;
    }

    @Override
    public String typeName() {
        switch (type) {
            case FATIGUE:
                return "疲劳驾驶报警";
            case PHONE_CALL:
                return "接打电话报警";
            case SMOKING:
                return "抽烟报警";
            case DISTRACTION:
                return "分神驾驶报警";
            case DRIVER_ABNORMAL:
                return "驾驶员异常报警";
            case AUTO_CAPTURE:
                return "自动抓拍事件";
            case DRIVER_CHANGE:
                return "驾驶员变更事件";
            default:
                return "DSM 未知类型";
        }
    }

    public int getFatigueLevel() {
        return fatigueLevel;
    }

    @Override
    public String toString() {
        return "DsmAlarm{" + baseString() + ", fatigue=" + fatigueLevel + '}';
    }
}
