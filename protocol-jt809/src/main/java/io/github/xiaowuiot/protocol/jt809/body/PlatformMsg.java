package io.github.xiaowuiot.protocol.jt809.body;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;

/**
 * 平台间信息交互：上级平台下发 0x9300，下级平台上报 0x1300。
 * <pre>子业务类型 UINT16 | 后续数据长度 UINT32 | 子业务数据体</pre>
 * 最常见的子业务是<b>平台查岗</b>：上级平台 0x9301 发一个问题，下级平台要在规定时间内由<b>值班人员</b>用 0x1301 回答。
 * 监管部门用它检查企业平台有没有人值守，答不上来会被通报。
 */
public class PlatformMsg implements LinkBodies.Body {

    public static final int POST_QUERY_REQ = 0x9301;
    public static final int POST_QUERY_ACK = 0x1301;
    /**
     * 下发平台间报文：上级平台给下级平台发通知（比如"明天起某路段管制"），格式和查岗一样
     */
    public static final int INFO_REQ = 0x9302;
    /**
     * 下发平台间报文应答：只有信息 ID UINT32，表示收到了
     */
    public static final int INFO_ACK = 0x1302;

    private final int subType;
    private final Object data;

    public PlatformMsg(int subType, Object data) {
        this.subType = subType;
        this.data = data;
    }

    public static PlatformMsg decode(ByteBuf b) {
        int sub = b.readUnsignedShort();
        int len = (int) b.readUnsignedInt();
        ByteBuf d = b.readSlice(len);
        Object data;
        if (sub == POST_QUERY_REQ || sub == POST_QUERY_ACK || sub == INFO_REQ) {
            data = PostQuery.decode(d);
        } else if (sub == INFO_ACK) {
            data = d.readUnsignedInt();
        } else {
            data = ByteBufUtil.getBytes(d);
        }
        return new PlatformMsg(sub, data);
    }

    @Override
    public void encode(ByteBuf out) {
        out.writeShort(subType);
        int lengthIndex = out.writerIndex();
        out.writeInt(0);
        if (data instanceof PostQuery) {
            ((PostQuery) data).encode(out);
        } else if (data instanceof Long) {
            out.writeInt(((Long) data).intValue());
        } else if (data instanceof byte[]) {
            out.writeBytes((byte[]) data);
        }
        out.setInt(lengthIndex, out.writerIndex() - lengthIndex - 4);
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
        return String.format("PlatformMsg{sub=0x%04X, %s}", subType, data);
    }

    /**
     * 平台查岗请求 0x9301 和应答 0x1301 的格式一样：
     * <pre>查岗对象类型 BYTE | 查岗对象 ID OCTET[12] | 信息 ID UINT32 | 信息长度 UINT32 | 信息内容（GBK）</pre>
     * 应答时信息 ID 原样带回，信息内容是值班人员的回答
     */
    public static final class PostQuery {
        public final int objectType;
        public final String objectId;
        public final long infoId;
        public final String content;

        public PostQuery(int objectType, String objectId, long infoId, String content) {
            this.objectType = objectType;
            this.objectId = objectId;
            this.infoId = infoId;
            this.content = content;
        }

        public static PostQuery decode(ByteBuf b) {
            int type = b.readUnsignedByte();
            String id = ByteBufUtils.readString(b, 12, ByteBufUtils.GBK);
            long infoId = b.readUnsignedInt();
            int len = (int) b.readUnsignedInt();
            return new PostQuery(type, id, infoId, ByteBufUtils.readString(b, len, ByteBufUtils.GBK));
        }

        public void encode(ByteBuf out) {
            out.writeByte(objectType);
            ByteBufUtils.writeString(out, objectId, 12, ByteBufUtils.GBK);
            out.writeInt((int) infoId);
            byte[] bytes = content.getBytes(ByteBufUtils.GBK);
            out.writeInt(bytes.length);
            out.writeBytes(bytes);
        }

        @Override
        public String toString() {
            return "PostQuery{type=" + objectType + ", obj=" + objectId + ", infoId=" + infoId + ", " + content + '}';
        }
    }
}
