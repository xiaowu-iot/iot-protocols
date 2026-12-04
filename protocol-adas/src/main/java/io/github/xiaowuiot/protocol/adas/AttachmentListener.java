package io.github.xiaowuiot.protocol.adas;

/**
 * 附件服务器的回调。在 IO 线程上调用，耗时的操作（写文件、上传对象存储）要放到别的线程。
 */
@FunctionalInterface
public interface AttachmentListener {

    /**
     * 一个附件收齐了
     *
     * @param info 这次报警的附件信息（0x1210），里面有报警编号
     * @param file 文件信息
     * @param data 文件内容
     */
    void onFile(AttachmentBodies.AlarmAttachmentInfo info, AttachmentBodies.FileInfo file, byte[] data);

    /**
     * 0x1210 里列出的附件全部收齐
     */
    default void onAllFiles(AttachmentBodies.AlarmAttachmentInfo info) {
    }
}
