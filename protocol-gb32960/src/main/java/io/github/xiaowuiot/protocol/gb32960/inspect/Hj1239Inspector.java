package io.github.xiaowuiot.protocol.gb32960.inspect;

import io.github.xiaowuiot.protocol.gb32960.Hj1239;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HJ 1239 的报文解析器（GB 17691 帧头，见 {@link Gb17691Inspector}）
 */
public class Hj1239Inspector extends Gb17691Inspector {

    private static final Map<Integer, String> CMDS = new LinkedHashMap<>();

    static {
        CMDS.put(Hj1239.LOGIN, "车辆登入");
        CMDS.put(Hj1239.REALTIME, "实时信息");
        CMDS.put(Hj1239.REISSUE, "补传信息");
        CMDS.put(Hj1239.LOGOUT, "车辆登出");
        CMDS.put(Hj1239.TIME_SYNC, "终端校时");
        CMDS.put(Hj1239.REMOVAL_ALARM, "拆除报警");
        CMDS.put(Hj1239.ACTIVATION, "激活信息");
        CMDS.put(Hj1239.ACTIVATION_RESULT, "激活信息应答");
    }

    @Override
    public String id() {
        return "hj1239";
    }

    @Override
    public String name() {
        return "HJ 1239";
    }

    @Override
    public String standard() {
        return "HJ 1239-2021";
    }

    @Override
    public String description() {
        return "重型车排放远程监控：OBD 故障、NOx 浓度、SCR 温度、尿素余量，TCP 直连，## 开头、按长度切包、BCC 校验，帧头按 GB 17691（带终端软件版本号、没有应答标志）";
    }

    @Override
    protected Map<Integer, String> commands() {
        return CMDS;
    }

    @Override
    protected String idLabel() {
        return "车辆识别号（VIN）";
    }

    @Override
    protected String idKey() {
        return "vin";
    }

    @Override
    protected String defaultId() {
        // 校验位要对：登入、登出这些两个标准一样的报文靠 VIN 校验位认 HJ 1239
        return "LDEMA000900000001";
    }

    @Override
    protected int timeSyncCommand() {
        return Hj1239.TIME_SYNC;
    }

    @Override
    protected int removalAlarmCommand() {
        return Hj1239.REMOVAL_ALARM;
    }

    @Override
    protected int activationCommand() {
        return Hj1239.ACTIVATION;
    }

    @Override
    protected int activationResultCommand() {
        return Hj1239.ACTIVATION_RESULT;
    }

    @Override
    protected Decoded decodeRealtime(byte[] d) {
        Hj1239.Realtime r = Hj1239.Realtime.decode(d);
        return new Decoded(r, r.unparsed);
    }

    @Override
    protected Object decodeActivation(byte[] d) {
        return Hj1239.Activation.decode(d);
    }

    @Override
    protected String locationStatus(int v) {
        return ((v & 1) == 0 ? "有效定位" : "无效定位") + ((v & 2) != 0 ? "，南纬" : "，北纬") + ((v & 4) != 0 ? "，西经" : "，东经");
    }

    @Override
    protected boolean plausible(int cmd, byte[] d) {
        switch (cmd) {
            case Hj1239.REALTIME:
            case Hj1239.REISSUE: {
                if (d.length < 8) {
                    return false;
                }
                Hj1239.Realtime r = Hj1239.Realtime.decode(d);
                // 自定义信息类型 0x81~0xFE（0x80 是补充数据流）
                return r.unparsed == 0 || stoppedAtCustom(r.stopType, 0x81);
            }
            case Hj1239.TIME_SYNC:
                return d.length == 0 || d.length == 6;
            case Hj1239.REMOVAL_ALARM:
                return d.length == 17;
            case Hj1239.ACTIVATION:
                return d.length >= 103;
            case Hj1239.ACTIVATION_RESULT:
                return d.length == 2;
            default:
                return false;
        }
    }

    @Override
    protected boolean vinIdentifier() {
        return true;
    }
}
