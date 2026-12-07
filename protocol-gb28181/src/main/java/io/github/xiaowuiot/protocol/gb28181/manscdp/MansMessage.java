package io.github.xiaowuiot.protocol.gb28181.manscdp;

/**
 * 一条 MANSCDP 消息：根元素（Query / Control / Response / Notify）+ CmdType + SN + DeviceID，其余内容在 {@link #root()} 里。
 * 认识的命令再转成具体类型（{@link Catalog}、{@link DeviceInfo}、{@link MobilePosition}……），不认识的也能按元素取值。
 */
public final class MansMessage {

    private final XmlNode root;
    private final String cmdType;
    private final long sn;
    private final String deviceId;

    private MansMessage(XmlNode root, String cmdType, long sn, String deviceId) {
        this.root = root;
        this.cmdType = cmdType;
        this.sn = sn;
        this.deviceId = deviceId;
    }

    public static MansMessage of(XmlNode root) {
        String cmd = root.childText("CmdType");
        if (cmd == null) {
            throw new ManscdpException("缺少 CmdType：" + root.name());
        }
        long sn = 0;
        String s = root.childText("SN");
        if (s != null) {
            try {
                sn = Long.parseLong(s.trim());
            } catch (NumberFormatException e) {
                // 个别设备 SN 不是数字，按 0 处理，不影响按 CmdType 分发
            }
        }
        return new MansMessage(root, cmd.trim(), sn, root.childText("DeviceID"));
    }

    public static MansMessage parse(byte[] body) {
        return of(ManscdpXml.parse(body));
    }

    public XmlNode root() {
        return root;
    }

    /** Query / Control / Response / Notify */
    public String rootType() {
        return root.name();
    }

    public String cmdType() {
        return cmdType;
    }

    public boolean is(String rootType, String cmdType) {
        return root.name().equalsIgnoreCase(rootType) && this.cmdType.equalsIgnoreCase(cmdType);
    }

    public long sn() {
        return sn;
    }

    /** 消息里的 DeviceID（目录、位置通知里可能是通道编码） */
    public String deviceId() {
        return deviceId;
    }

    /** Response 里的 Result（OK / ERROR），没有返回 null */
    public String result() {
        return root.childText("Result");
    }

    @Override
    public String toString() {
        return root.name() + "/" + cmdType + " SN=" + sn + " " + deviceId;
    }
}
