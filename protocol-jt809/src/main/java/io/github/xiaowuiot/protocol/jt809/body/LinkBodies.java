package io.github.xiaowuiot.protocol.jt809.body;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;

/**
 * 链路管理类消息的数据体。
 */
public final class LinkBodies {

    private LinkBodies() {
    }

    public interface Body {
        void encode(ByteBuf out);
    }

    /**
     * 主链路登录请求 0x1001。
     * <pre>用户名 UINT32 | 密码 OCTET[8] | 下级平台从链路服务端 IP OCTET[32] | 从链路端口 UINT16</pre>
     * 下级平台在登录时告诉上级平台"我的从链路在哪"，上级平台登录成功后会主动连过来
     */
    public static final class ConnectReq implements Body {
        public final long userId;
        public final String password;
        public final String downLinkIp;
        public final int downLinkPort;

        public ConnectReq(long userId, String password, String downLinkIp, int downLinkPort) {
            this.userId = userId;
            this.password = password;
            this.downLinkIp = downLinkIp;
            this.downLinkPort = downLinkPort;
        }

        public static ConnectReq decode(ByteBuf b) {
            long user = b.readUnsignedInt();
            String pwd = ByteBufUtils.readString(b, 8, StandardCharsets.US_ASCII);
            String ip = ByteBufUtils.readString(b, 32, StandardCharsets.US_ASCII);
            return new ConnectReq(user, pwd, ip, b.readUnsignedShort());
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeInt((int) userId);
            ByteBufUtils.writeString(out, password, 8, StandardCharsets.US_ASCII);
            ByteBufUtils.writeString(out, downLinkIp, 32, StandardCharsets.US_ASCII);
            out.writeShort(downLinkPort);
        }

        @Override
        public String toString() {
            return "ConnectReq{user=" + userId + ", downLink=" + downLinkIp + ":" + downLinkPort + '}';
        }
    }

    /**
     * 主链路注销请求 0x1003：用户名 UINT32 | 密码 OCTET[8]。主动下线前发，上级平台就知道这是正常下线
     */
    public static final class DisconnectReq implements Body {
        public final long userId;
        public final String password;

        public DisconnectReq(long userId, String password) {
            this.userId = userId;
            this.password = password;
        }

        public static DisconnectReq decode(ByteBuf b) {
            return new DisconnectReq(b.readUnsignedInt(), ByteBufUtils.readString(b, 8, StandardCharsets.US_ASCII));
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeInt((int) userId);
            ByteBufUtils.writeString(out, password, 8, StandardCharsets.US_ASCII);
        }
    }

    /**
     * 主链路登录应答 0x1002：结果 BYTE | 校验码 UINT32。
     * 结果：0 成功，1 IP 地址不正确，2 接入码不正确，3 用户没有注册，4 密码错误，5 资源紧张，9 其他。
     * 校验码用于从链路：上级平台连从链路时带上它，下级平台核对
     */
    public static final class ConnectRsp implements Body {
        public static final int SUCCESS = 0;
        public static final int BAD_IP = 1;
        public static final int BAD_ACCESS_CODE = 2;
        public static final int NOT_REGISTERED = 3;
        public static final int BAD_PASSWORD = 4;

        public final int result;
        public final long verifyCode;

        public ConnectRsp(int result, long verifyCode) {
            this.result = result;
            this.verifyCode = verifyCode;
        }

        public static ConnectRsp decode(ByteBuf b) {
            return new ConnectRsp(b.readUnsignedByte(), b.readUnsignedInt());
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeByte(result).writeInt((int) verifyCode);
        }

        @Override
        public String toString() {
            return "ConnectRsp{result=" + result + ", verifyCode=" + verifyCode + '}';
        }
    }

    /**
     * 从链路连接请求 0x9001：校验码 UINT32（就是 0x1002 里的那个）
     */
    public static final class DownConnectReq implements Body {
        public final long verifyCode;

        public DownConnectReq(long verifyCode) {
            this.verifyCode = verifyCode;
        }

        public static DownConnectReq decode(ByteBuf b) {
            return new DownConnectReq(b.readUnsignedInt());
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeInt((int) verifyCode);
        }

        @Override
        public String toString() {
            return "DownConnectReq{verifyCode=" + verifyCode + '}';
        }
    }

    /**
     * 从链路连接应答 0x9002：结果 BYTE（0 成功，1 校验码错误，2 资源紧张，3 其他）
     */
    public static final class DownConnectRsp implements Body {
        public final int result;

        public DownConnectRsp(int result) {
            this.result = result;
        }

        public static DownConnectRsp decode(ByteBuf b) {
            return new DownConnectRsp(b.readUnsignedByte());
        }

        @Override
        public void encode(ByteBuf out) {
            out.writeByte(result);
        }

        @Override
        public String toString() {
            return "DownConnectRsp{result=" + result + '}';
        }
    }
}
