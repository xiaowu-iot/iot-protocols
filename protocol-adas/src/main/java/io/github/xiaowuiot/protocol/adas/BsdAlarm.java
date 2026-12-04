package io.github.xiaowuiot.protocol.adas;

import io.netty.buffer.ByteBuf;

/**
 * 位置附加信息 0x67：盲区监测报警（BSD）。没有报警级别，也没有 ADAS 那几个专用字段。
 * <pre>
 * 报警 ID DWORD | 标志状态 BYTE | 报警类型 BYTE（1 后方接近，2 左侧后方接近，3 右侧后方接近） | 公共尾
 * </pre>
 */
public class BsdAlarm extends SafetyAlarm {

    public static final int REAR = 0x01;
    public static final int LEFT_REAR = 0x02;
    public static final int RIGHT_REAR = 0x03;

    public static BsdAlarm decode(ByteBuf b) {
        return new BsdAlarm().decodeFrom(b);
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

    @Override
    public int peripheralId() {
        return 0x67;
    }

    @Override
    public String typeName() {
        switch (type) {
            case REAR:
                return "后方接近报警";
            case LEFT_REAR:
                return "左侧后方接近报警";
            case RIGHT_REAR:
                return "右侧后方接近报警";
            default:
                return "盲区未知类型";
        }
    }

    @Override
    public String toString() {
        return "BsdAlarm{" + baseString() + '}';
    }
}
