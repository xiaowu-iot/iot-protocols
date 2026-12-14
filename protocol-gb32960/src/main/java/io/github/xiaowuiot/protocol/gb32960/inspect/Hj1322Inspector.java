package io.github.xiaowuiot.protocol.gb32960.inspect;

import io.github.xiaowuiot.protocol.gb32960.Hj1322;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HJ 1322 的报文解析器（GB 17691 帧头，见 {@link Gb17691Inspector}）
 */
public class Hj1322Inspector extends Gb17691Inspector {

    private static final Map<Integer, String> CMDS = new LinkedHashMap<>();

    static {
        CMDS.put(Hj1322.LOGIN, "机械登入");
        CMDS.put(Hj1322.REALTIME, "实时信息");
        CMDS.put(Hj1322.REISSUE, "补传信息");
        CMDS.put(Hj1322.LOGOUT, "机械登出");
        CMDS.put(Hj1322.REMOVAL_ALARM, "拆除报警");
        CMDS.put(Hj1322.TIME_SYNC, "终端校时");
        CMDS.put(Hj1322.ACTIVATION, "激活信息");
        CMDS.put(Hj1322.ACTIVATION_RESULT, "激活结果应答");
    }

    @Override
    public String id() {
        return "hj1322";
    }

    @Override
    public String name() {
        return "HJ 1322";
    }

    @Override
    public String standard() {
        return "HJ 1322-2023";
    }

    @Override
    public String description() {
        return "非道路移动机械排放远程监控：排放控制诊断、NOx 浓度、SCR 温度、EGR 阀开度、统计值，TCP 直连，## 开头、按长度切包、BCC 校验，帧头带终端软件版本号、没有应答标志";
    }

    @Override
    protected Map<Integer, String> commands() {
        return CMDS;
    }

    @Override
    protected String idLabel() {
        return "机械环保代码（MEIN）";
    }

    @Override
    protected String idKey() {
        return "mein";
    }

    @Override
    protected String defaultId() {
        return "MDEMO000000000001";
    }

    @Override
    protected int timeSyncCommand() {
        return Hj1322.TIME_SYNC;
    }

    @Override
    protected int removalAlarmCommand() {
        return Hj1322.REMOVAL_ALARM;
    }

    @Override
    protected int activationCommand() {
        return Hj1322.ACTIVATION;
    }

    @Override
    protected int activationResultCommand() {
        return Hj1322.ACTIVATION_RESULT;
    }

    @Override
    protected Decoded decodeRealtime(byte[] d) {
        Hj1322.Realtime r = Hj1322.Realtime.decode(d);
        return new Decoded(r, r.unparsed);
    }

    @Override
    protected Object decodeActivation(byte[] d) {
        return Hj1322.Activation.decode(d);
    }

    @Override
    protected String locationStatus(int v) {
        return ((v & 1) == 0 ? "有效定位" : "无效定位") + ((v & 2) != 0 ? "，西经" : "，东经")
                + ((v & 4) != 0 ? "，南纬" : "，北纬") + ((v & 8) != 0 ? "，终端与机械断开" : "");
    }

    @Override
    protected boolean plausible(int cmd, byte[] d) {
        switch (cmd) {
            case Hj1322.REALTIME:
            case Hj1322.REISSUE: {
                if (d.length < 17) {
                    return false;
                }
                Hj1322.Realtime r = Hj1322.Realtime.decode(d);
                // 自定义信息类型 0x80~0xFE
                return r.unparsed == 0 || stoppedAtCustom(r.stopType, 0x80);
            }
            case Hj1322.REMOVAL_ALARM:
                return d.length == 17;
            case Hj1322.TIME_SYNC:
                return d.length == 0 || d.length == 6;
            case Hj1322.ACTIVATION:
                return d.length == 23 || d.length >= 103;
            case Hj1322.ACTIVATION_RESULT:
                return d.length == 2;
            default:
                return false;
        }
    }

    @Override
    protected boolean vinIdentifier() {
        return false;
    }
}
