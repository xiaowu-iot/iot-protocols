package io.github.xiaowuiot.protocol.jt809.body;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * 809 里"和某辆车有关"的业务消息共用一个信封：
 * <pre>车牌号 OCTET[21]（GBK）| 车牌颜色 BYTE | 子业务类型 UINT16 | 后续数据长度 UINT32 | 子业务数据体</pre>
 * 用这个信封的业务类有：0x1200 / 0x9200 动态信息交换、0x1400 / 0x9400 报警信息交互、
 * 0x1500 / 0x9500 车辆监管、0x1600 / 0x9600 静态信息交换。
 * <p>
 * 每类业务下面再按子业务类型区分，子业务的数据体格式登记在 {@link #SUB_DECODERS} 里；没登记的保留原始字节。
 * 因为有"后续数据长度"，不认识的子业务可以整段跳过，不影响后面的解析。
 */
public class VehicleMsg implements LinkBodies.Body {

    private static final Map<Integer, Function<ByteBuf, Object>> SUB_DECODERS = new HashMap<>();

    static {
        SUB_DECODERS.put(ExgMsg.REGISTER, VehicleBodies.VehicleRegister::decode);
        SUB_DECODERS.put(ExgMsg.REAL_LOCATION, ExgMsg.GnssData::decode);
        SUB_DECODERS.put(ExgMsg.HISTORY_LOCATION, VehicleBodies.HistoryLocations::decode);
        SUB_DECODERS.put(VehicleBodies.URGE_TODO_REQ, VehicleBodies.UrgeTodo::decode);
        SUB_DECODERS.put(VehicleBodies.URGE_TODO_ACK, VehicleBodies.UrgeTodoAck::decode);
        SUB_DECODERS.put(VehicleBodies.WARN_INFO, VehicleBodies.WarnInfo::decode);
        SUB_DECODERS.put(VehicleBodies.TAKE_PHOTO_REQ, VehicleBodies.TakePhotoReq::decode);
        SUB_DECODERS.put(VehicleBodies.TAKE_PHOTO_ACK, VehicleBodies.TakePhotoAck::decode);
        SUB_DECODERS.put(VehicleBodies.STATIC_INFO_REQ, b -> null);
        SUB_DECODERS.put(VehicleBodies.STATIC_INFO_ACK, VehicleBodies.StaticInfo::decode);
    }

    /**
     * 子业务数据体
     */
    public interface Data {
        void encode(ByteBuf out);
    }

    protected final String plate;
    protected final int plateColor;
    protected final int subType;
    protected final Object data;

    public VehicleMsg(String plate, int plateColor, int subType, Object data) {
        this.plate = plate;
        this.plateColor = plateColor;
        this.subType = subType;
        this.data = data;
    }

    public static VehicleMsg decode(ByteBuf b) {
        String plate = ByteBufUtils.readString(b, 21, ByteBufUtils.GBK);
        int color = b.readUnsignedByte();
        int sub = b.readUnsignedShort();
        return new VehicleMsg(plate, color, sub, decodeData(sub, b));
    }

    protected static Object decodeData(int sub, ByteBuf b) {
        int len = (int) b.readUnsignedInt();
        ByteBuf d = b.readSlice(len);
        Function<ByteBuf, Object> decoder = SUB_DECODERS.get(sub);
        return decoder != null ? decoder.apply(d) : ByteBufUtil.getBytes(d);
    }

    @Override
    public void encode(ByteBuf out) {
        ByteBufUtils.writeString(out, plate, 21, ByteBufUtils.GBK);
        out.writeByte(plateColor);
        out.writeShort(subType);
        int lengthIndex = out.writerIndex();
        out.writeInt(0);
        if (data instanceof ExgMsg.GnssData) {
            ((ExgMsg.GnssData) data).encode(out);
        } else if (data instanceof Data) {
            ((Data) data).encode(out);
        } else if (data instanceof byte[]) {
            out.writeBytes((byte[]) data);
        }
        out.setInt(lengthIndex, out.writerIndex() - lengthIndex - 4);
    }

    public String getPlate() {
        return plate;
    }

    public int getPlateColor() {
        return plateColor;
    }

    public int getSubType() {
        return subType;
    }

    @SuppressWarnings("unchecked")
    public <T> T getData() {
        return (T) data;
    }

    @Override
    public String toString() {
        return String.format("%s{%s(%d), sub=0x%04X, %s}", getClass().getSimpleName(), plate, plateColor, subType, data);
    }
}
