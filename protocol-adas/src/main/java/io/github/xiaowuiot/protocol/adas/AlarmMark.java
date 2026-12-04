package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.util.BcdUtils;
import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

/**
 * 报警标识号。终端用它唯一标识一次报警，平台下发附件上传指令、终端上传附件时都要带上。
 * <pre>终端 ID BYTE[7 或 30] | 时间 BCD[6] | 序号 BYTE | 附件数量 BYTE | 预留 BYTE</pre>
 * 终端 ID 的长度是各地标准最常见的差异：苏标 7 字节（和 808-2013 的终端 ID 一样），
 * 粤标按 808-2019 改成了 30 字节。整个报警标识号因此是 16 或 39 字节，见 {@link Dialect}。
 * <p>
 * 序号：同一时间点（精确到秒）发生多个报警时区分用，从 0 开始。
 * 附件数量：这次报警会产生几个附件（图片、视频），为 0 说明没有附件，平台不用下发 0x9208。
 */
public final class AlarmMark {

    /** 苏标的长度 */
    public static final int LENGTH = 16;

    private final Dialect dialect;
    private final String terminalId;
    private final LocalDateTime time;
    private final int seq;
    private final int attachmentCount;

    public AlarmMark(String terminalId, LocalDateTime time, int seq, int attachmentCount) {
        this(Dialect.JIANGSU, terminalId, time, seq, attachmentCount);
    }

    public AlarmMark(Dialect dialect, String terminalId, LocalDateTime time, int seq, int attachmentCount) {
        this.dialect = dialect;
        this.terminalId = terminalId;
        this.time = time;
        this.seq = seq;
        this.attachmentCount = attachmentCount;
    }

    public static AlarmMark decode(ByteBuf b) {
        return decode(b, Dialect.JIANGSU);
    }

    public static AlarmMark decode(ByteBuf b, Dialect dialect) {
        String id = ByteBufUtils.readString(b, dialect.terminalIdLength(), StandardCharsets.US_ASCII);
        LocalDateTime t = BcdUtils.readBcdTime(b);
        int seq = b.readUnsignedByte();
        int count = b.readUnsignedByte();
        b.skipBytes(1);
        return new AlarmMark(dialect, id, t, seq, count);
    }

    public void encode(ByteBuf out) {
        ByteBufUtils.writeString(out, terminalId, dialect.terminalIdLength(), StandardCharsets.US_ASCII);
        BcdUtils.writeBcdTime(out, time);
        out.writeByte(seq);
        out.writeByte(attachmentCount);
        out.writeByte(0);
    }

    /**
     * 同一个报警的唯一键：终端 ID + 时间 + 序号
     */
    public String key() {
        return terminalId + "/" + time + "/" + seq;
    }

    public Dialect getDialect() {
        return dialect;
    }

    public String getTerminalId() {
        return terminalId;
    }

    public LocalDateTime getTime() {
        return time;
    }

    public int getSeq() {
        return seq;
    }

    public int getAttachmentCount() {
        return attachmentCount;
    }

    @Override
    public String toString() {
        return terminalId + "/" + time + "/" + seq + "/附件" + attachmentCount + "/" + dialect.label();
    }
}
