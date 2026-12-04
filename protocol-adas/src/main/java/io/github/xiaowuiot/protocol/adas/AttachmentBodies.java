package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.body.Jt808Body;
import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static io.github.xiaowuiot.protocol.codec.util.ByteBufUtils.GBK;

/**
 * 报警附件上传流程里的几条消息。
 * <pre>
 * 平台 ──0x9208 报警附件上传指令──▶ 终端          （808 主连接）
 * 终端 ──连接附件服务器──────────▶ 附件服务器
 * 终端 ──0x1210 报警附件信息─────▶ 附件服务器      这次报警有哪些文件、多大
 * 终端 ──0x1211 文件信息上传─────▶                开始传某个文件
 * 终端 ──文件数据（30 31 63 64）─▶                不是 808 帧，不转义
 * 终端 ──0x1212 文件上传完成─────▶
 * 终端 ◀─0x9212 文件上传完成应答──                 收齐了，或者告诉终端哪几段要补传
 * </pre>
 */
public final class AttachmentBodies {

    public static final int FILE_IMAGE = 0;
    public static final int FILE_AUDIO = 1;
    public static final int FILE_VIDEO = 2;
    public static final int FILE_TEXT = 3;
    public static final int FILE_OTHER = 4;

    private AttachmentBodies() {
    }

    /**
     * 0x9208 报警附件上传指令（平台 → 终端）
     * <pre>
     * 服务器 IP 长度 BYTE | 服务器 IP STRING | TCP 端口 WORD | UDP 端口 WORD |
     * 报警标识号 BYTE[16 或 39] | 报警编号 BYTE[32] | 预留 BYTE[16]
     * </pre>
     * 报警编号由平台分配，全局唯一，后面附件上传的每一步都靠它关联到这次报警。
     * 报警标识号的长度跟着终端上报的报警走（{@link AlarmMark#getDialect()}）。
     */
    public static final class UploadCommand implements Jt808Body {
        public final String host;
        public final int tcpPort;
        public final int udpPort;
        public final AlarmMark mark;
        public final String alarmNo;

        public UploadCommand(String host, int tcpPort, int udpPort, AlarmMark mark, String alarmNo) {
            this.host = host;
            this.tcpPort = tcpPort;
            this.udpPort = udpPort;
            this.mark = mark;
            this.alarmNo = alarmNo;
        }

        public static UploadCommand decode(ByteBuf b, Jt808Header h) {
            String host = ByteBufUtils.readByteLengthString(b, StandardCharsets.US_ASCII);
            int tcp = b.readUnsignedShort();
            int udp = b.readUnsignedShort();
            Dialect d = Dialect.ofMarkLength(b.readableBytes() - 32 - 16);
            AlarmMark mark = AlarmMark.decode(b, d != null ? d : Dialect.JIANGSU);
            String no = ByteBufUtils.readString(b, 32, StandardCharsets.US_ASCII);
            return new UploadCommand(host, tcp, udp, mark, no);
        }

        @Override
        public void encode(ByteBuf out, Jt808Header h) {
            ByteBufUtils.writeByteLengthString(out, host, StandardCharsets.US_ASCII);
            out.writeShort(tcpPort);
            out.writeShort(udpPort);
            mark.encode(out);
            ByteBufUtils.writeString(out, alarmNo, 32, StandardCharsets.US_ASCII);
            out.writeZero(16);
        }

        @Override
        public String toString() {
            return "UploadCommand{" + host + ":" + tcpPort + ", mark=" + mark + ", alarmNo=" + alarmNo + '}';
        }
    }

    /**
     * 附件列表里的一项：文件名 + 大小
     */
    public static final class FileItem {
        public final String name;
        public final long size;

        public FileItem(String name, long size) {
            this.name = name;
            this.size = size;
        }

        @Override
        public String toString() {
            return name + "(" + size + ")";
        }
    }

    /**
     * 0x1210 报警附件信息（终端 → 附件服务器）
     * <pre>
     * 终端 ID BYTE[7 或 30] | 报警标识号 BYTE[16 或 39] | 报警编号 BYTE[32] | 信息类型 BYTE（0 正常，1 补传） |
     * 附件数量 BYTE | [文件名长度 BYTE | 文件名 STRING | 文件大小 DWORD] × 附件数量
     * </pre>
     * 后面是变长的文件列表，没法直接按总长度认标准：按每种标准试着走一遍文件列表，刚好走到末尾的就是。
     */
    public static final class AlarmAttachmentInfo implements Jt808Body {
        public final String terminalId;
        public final AlarmMark mark;
        public final String alarmNo;
        public final int infoType;
        public final List<FileItem> files;

        public AlarmAttachmentInfo(String terminalId, AlarmMark mark, String alarmNo, int infoType, List<FileItem> files) {
            this.terminalId = terminalId;
            this.mark = mark;
            this.alarmNo = alarmNo;
            this.infoType = infoType;
            this.files = files;
        }

        static Dialect detect(ByteBuf b) {
            for (Dialect d : Dialect.values()) {
                int i = b.readerIndex() + d.terminalIdLength() + d.markLength() + 32 + 1;
                int end = b.writerIndex();
                if (i >= end) {
                    continue;
                }
                int n = b.getUnsignedByte(i++);
                for (int k = 0; k < n && i < end; k++) {
                    i += 1 + b.getUnsignedByte(i) + 4;
                }
                if (i == end) {
                    return d;
                }
            }
            return Dialect.JIANGSU;
        }

        public static AlarmAttachmentInfo decode(ByteBuf b, Jt808Header h) {
            Dialect d = detect(b);
            String id = ByteBufUtils.readString(b, d.terminalIdLength(), StandardCharsets.US_ASCII);
            AlarmMark mark = AlarmMark.decode(b, d);
            String no = ByteBufUtils.readString(b, 32, StandardCharsets.US_ASCII);
            int infoType = b.readUnsignedByte();
            int n = b.readUnsignedByte();
            List<FileItem> files = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                String name = ByteBufUtils.readByteLengthString(b, GBK);
                files.add(new FileItem(name, b.readUnsignedInt()));
            }
            return new AlarmAttachmentInfo(id, mark, no, infoType, files);
        }

        @Override
        public void encode(ByteBuf out, Jt808Header h) {
            ByteBufUtils.writeString(out, terminalId, mark.getDialect().terminalIdLength(), StandardCharsets.US_ASCII);
            mark.encode(out);
            ByteBufUtils.writeString(out, alarmNo, 32, StandardCharsets.US_ASCII);
            out.writeByte(infoType);
            out.writeByte(files.size());
            for (FileItem f : files) {
                ByteBufUtils.writeByteLengthString(out, f.name, GBK);
                out.writeInt((int) f.size);
            }
        }

        @Override
        public String toString() {
            return "AlarmAttachmentInfo{" + terminalId + ", alarmNo=" + alarmNo + ", files=" + files + '}';
        }
    }

    /**
     * 0x1211 文件信息上传 / 0x1212 文件上传完成，两条消息格式一样
     * <pre>文件名长度 BYTE | 文件名 STRING | 文件类型 BYTE | 文件大小 DWORD</pre>
     */
    public static final class FileInfo implements Jt808Body {
        public final String name;
        public final int type;
        public final long size;

        public FileInfo(String name, int type, long size) {
            this.name = name;
            this.type = type;
            this.size = size;
        }

        public static FileInfo decode(ByteBuf b, Jt808Header h) {
            String name = ByteBufUtils.readByteLengthString(b, GBK);
            int type = b.readUnsignedByte();
            return new FileInfo(name, type, b.readUnsignedInt());
        }

        @Override
        public void encode(ByteBuf out, Jt808Header h) {
            ByteBufUtils.writeByteLengthString(out, name, GBK);
            out.writeByte(type);
            out.writeInt((int) size);
        }

        @Override
        public String toString() {
            return "FileInfo{" + name + ", type=" + type + ", size=" + size + '}';
        }
    }

    /**
     * 一段要补传的数据
     */
    public static final class Range {
        public final long offset;
        public final long length;

        public Range(long offset, long length) {
            this.offset = offset;
            this.length = length;
        }

        @Override
        public String toString() {
            return "[" + offset + "+" + length + "]";
        }
    }

    /**
     * 0x9212 文件上传完成应答（附件服务器 → 终端）
     * <pre>
     * 文件名长度 BYTE | 文件名 STRING | 文件类型 BYTE | 上传结果 BYTE（0 完成，1 需要补传） |
     * 补传数据包数量 BYTE | [数据偏移量 DWORD | 数据长度 DWORD] × 补传数据包数量
     * </pre>
     */
    public static final class UploadResult implements Jt808Body {
        public static final int COMPLETE = 0;
        public static final int RESEND = 1;

        public final String name;
        public final int type;
        public final int result;
        public final List<Range> missing;

        public UploadResult(String name, int type, int result, List<Range> missing) {
            this.name = name;
            this.type = type;
            this.result = result;
            this.missing = missing;
        }

        public static UploadResult decode(ByteBuf b, Jt808Header h) {
            String name = ByteBufUtils.readByteLengthString(b, GBK);
            int type = b.readUnsignedByte();
            int result = b.readUnsignedByte();
            int n = b.readUnsignedByte();
            List<Range> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                list.add(new Range(b.readUnsignedInt(), b.readUnsignedInt()));
            }
            return new UploadResult(name, type, result, list);
        }

        @Override
        public void encode(ByteBuf out, Jt808Header h) {
            ByteBufUtils.writeByteLengthString(out, name, GBK);
            out.writeByte(type);
            out.writeByte(result);
            out.writeByte(missing.size());
            for (Range r : missing) {
                out.writeInt((int) r.offset);
                out.writeInt((int) r.length);
            }
        }

        public List<Range> getMissing() {
            return Collections.unmodifiableList(missing);
        }

        @Override
        public String toString() {
            return "UploadResult{" + name + ", result=" + result + ", missing=" + missing + '}';
        }
    }

    /**
     * 文件数据帧。<b>不是 808 帧</b>：没有 7E、不转义、没有校验。
     * <pre>帧头 0x30 0x31 0x63 0x64 | 文件名 BYTE[50] | 数据偏移量 DWORD | 数据长度 DWORD | 数据体</pre>
     */
    public static final class FileChunk {
        public static final int MAGIC = 0x30316364;
        public static final int HEADER_LENGTH = 4 + 50 + 4 + 4;

        public final String name;
        public final long offset;
        public final byte[] data;

        public FileChunk(String name, long offset, byte[] data) {
            this.name = name;
            this.offset = offset;
            this.data = data;
        }

        public void encode(ByteBuf out) {
            out.writeInt(MAGIC);
            ByteBufUtils.writeString(out, name, 50, GBK);
            out.writeInt((int) offset);
            out.writeInt(data.length);
            out.writeBytes(data);
        }

        @Override
        public String toString() {
            return "FileChunk{" + name + ", offset=" + offset + ", length=" + data.length + '}';
        }
    }
}
