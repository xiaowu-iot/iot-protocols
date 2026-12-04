package io.github.xiaowuiot.protocol.adas;

import io.netty.buffer.ByteBuf;

/**
 * 位置附加信息 0x64：高级驾驶辅助报警（ADAS），苏标 47 字节、粤标 70 字节。
 * <pre>
 * 公共头 | 前车车速 BYTE | 前车/行人距离 BYTE（100ms） | 偏离类型 BYTE | 道路标志识别类型 BYTE | 道路标志识别数据 BYTE | 公共尾
 * </pre>
 */
public class AdasAlarm extends SafetyAlarm {

    public static final int FORWARD_COLLISION = 0x01;
    public static final int LANE_DEPARTURE = 0x02;
    public static final int HEADWAY = 0x03;
    public static final int PEDESTRIAN_COLLISION = 0x04;
    public static final int FREQUENT_LANE_CHANGE = 0x05;
    public static final int ROAD_SIGN_OVERRUN = 0x06;
    public static final int OBSTACLE = 0x07;
    public static final int ROAD_SIGN_EVENT = 0x10;
    public static final int ACTIVE_CAPTURE = 0x11;

    private int frontSpeed;
    private int frontDistance;
    private int departureType;
    private int roadSignType;
    private int roadSignData;

    public static AdasAlarm decode(ByteBuf b) {
        return new AdasAlarm().decodeFrom(b);
    }

    @Override
    protected void decodeDetail(ByteBuf b) {
        frontSpeed = b.readUnsignedByte();
        frontDistance = b.readUnsignedByte();
        departureType = b.readUnsignedByte();
        roadSignType = b.readUnsignedByte();
        roadSignData = b.readUnsignedByte();
    }

    @Override
    protected void encodeDetail(ByteBuf out) {
        out.writeByte(frontSpeed);
        out.writeByte(frontDistance);
        out.writeByte(departureType);
        out.writeByte(roadSignType);
        out.writeByte(roadSignData);
    }

    public AdasAlarm front(int speed, int distance) {
        this.frontSpeed = speed;
        this.frontDistance = distance;
        return this;
    }

    @Override
    public int peripheralId() {
        return 0x64;
    }

    @Override
    public String typeName() {
        switch (type) {
            case FORWARD_COLLISION:
                return "前向碰撞报警";
            case LANE_DEPARTURE:
                return "车道偏离报警";
            case HEADWAY:
                return "车距过近报警";
            case PEDESTRIAN_COLLISION:
                return "行人碰撞报警";
            case FREQUENT_LANE_CHANGE:
                return "频繁变道报警";
            case ROAD_SIGN_OVERRUN:
                return "道路标识超限报警";
            case OBSTACLE:
                return "障碍物报警";
            case ROAD_SIGN_EVENT:
                return "道路标志识别事件";
            case ACTIVE_CAPTURE:
                return "主动抓拍事件";
            default:
                return "ADAS 未知类型";
        }
    }

    public int getFrontSpeed() {
        return frontSpeed;
    }

    public int getFrontDistance() {
        return frontDistance;
    }

    public int getDepartureType() {
        return departureType;
    }

    public int getRoadSignType() {
        return roadSignType;
    }

    public int getRoadSignData() {
        return roadSignData;
    }

    @Override
    public String toString() {
        return "AdasAlarm{" + baseString() + ", frontSpeed=" + frontSpeed + ", frontDistance=" + frontDistance + '}';
    }
}
