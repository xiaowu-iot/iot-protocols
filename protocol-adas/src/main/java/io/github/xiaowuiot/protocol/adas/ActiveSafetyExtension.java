package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.codec.BodyDecoders;

/**
 * 主动安全扩展：地方标准（苏标、粤标……）在 808 上加了哪些东西。
 * <pre>
 * 扩展点               ID            内容
 * 位置附加信息          0x64          ADAS 报警（前向碰撞、车道偏离、车距过近……）
 * 位置附加信息          0x65          DSM 报警（疲劳、打电话、抽烟、分神……）
 * 位置附加信息          0x66          胎压监测报警
 * 位置附加信息          0x67          盲区监测报警
 * 下行消息             0x9208        报警附件上传指令
 * 上行消息             0x1210        报警附件信息
 * 上行消息             0x1211        文件信息上传
 * 上行消息             0x1212        文件上传完成
 * 下行消息             0x9212        文件上传完成应答
 * 附件服务器上的数据帧    30 31 63 64   文件数据，不是 808 帧
 * </pre>
 * 各地标准（苏标、粤标、浙标、川标……）在消息 ID 上大体一致，附加信息的字段、文件命名、
 * 附件服务器的细节各有差异，对接时以平台或终端厂家给的文档为准。
 * 终端 ID 7/30 字节的差异见 {@link Dialect}，解码时自动识别。
 */
public final class ActiveSafetyExtension {

    public static final int EXTRA_ADAS = 0x64;
    public static final int EXTRA_DSM = 0x65;
    public static final int EXTRA_TPMS = 0x66;
    public static final int EXTRA_BSD = 0x67;

    public static final int UPLOAD_COMMAND = 0x9208;
    public static final int ALARM_ATTACHMENT_INFO = 0x1210;
    public static final int FILE_INFO = 0x1211;
    public static final int FILE_UPLOAD_COMPLETE = 0x1212;
    public static final int FILE_UPLOAD_RESULT = 0x9212;

    private static volatile boolean registered;

    private ActiveSafetyExtension() {
    }

    /**
     * 登记主动安全的附加信息解析和消息解码，进程里调一次就行，重复调用没有副作用。
     * <p>
     * 808 接入服务要在启动前显式调用（登记后 0x0200 的 0x64~0x67 附加信息解析成报警对象，不登记是原始字节）；
     * {@link AttachmentServer} 创建时会自动调用，不需要再调。
     */
    public static synchronized void register() {
        if (registered) {
            return;
        }
        // 不登记的话会被当成未知附加信息，原样保留成字节
        Location.registerExtra(EXTRA_ADAS, AdasAlarm::decode);
        Location.registerExtra(EXTRA_DSM, DsmAlarm::decode);
        Location.registerExtra(EXTRA_TPMS, TpmsAlarm::decode);
        Location.registerExtra(EXTRA_BSD, BsdAlarm::decode);
        MessageId.registerName(UPLOAD_COMMAND, "报警附件上传指令");
        MessageId.registerName(ALARM_ATTACHMENT_INFO, "报警附件信息");
        MessageId.registerName(FILE_INFO, "文件信息上传");
        MessageId.registerName(FILE_UPLOAD_COMPLETE, "文件上传完成");
        MessageId.registerName(FILE_UPLOAD_RESULT, "文件上传完成应答");
        BodyDecoders.register(UPLOAD_COMMAND, AttachmentBodies.UploadCommand::decode);
        BodyDecoders.register(ALARM_ATTACHMENT_INFO, AttachmentBodies.AlarmAttachmentInfo::decode);
        BodyDecoders.register(FILE_INFO, AttachmentBodies.FileInfo::decode);
        BodyDecoders.register(FILE_UPLOAD_COMPLETE, AttachmentBodies.FileInfo::decode);
        BodyDecoders.register(FILE_UPLOAD_RESULT, AttachmentBodies.UploadResult::decode);
        registered = true;
    }

    public static boolean isRegistered() {
        return registered;
    }

    public static synchronized void unregister() {
        Location.unregisterExtra(EXTRA_ADAS);
        Location.unregisterExtra(EXTRA_DSM);
        Location.unregisterExtra(EXTRA_TPMS);
        Location.unregisterExtra(EXTRA_BSD);
        BodyDecoders.unregister(UPLOAD_COMMAND);
        BodyDecoders.unregister(ALARM_ATTACHMENT_INFO);
        BodyDecoders.unregister(FILE_INFO);
        BodyDecoders.unregister(FILE_UPLOAD_COMPLETE);
        BodyDecoders.unregister(FILE_UPLOAD_RESULT);
        registered = false;
    }

    /**
     * 附件文件名：文件类型_通道号_报警类型_序号_报警编号.后缀
     * <pre>00_64_6401_0_8f3c…（32 位报警编号）.jpg</pre>
     * 通道号对 ADAS 是 0x64、DSM 是 0x65、胎压 0x66、盲区 0x67（十六进制写成字符串）；报警类型是"外设 ID + 报警类型"。
     */
    public static String fileName(int fileType, SafetyAlarm alarm, int seq, String alarmNo, String suffix) {
        return String.format("%02d_%02x_%02x%02x_%d_%s.%s", fileType, alarm.peripheralId(),
                alarm.peripheralId(), alarm.getType(), seq, alarmNo, suffix);
    }
}
