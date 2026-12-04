package io.github.xiaowuiot.protocol.adas;

import java.util.concurrent.CompletionStage;

/**
 * 附件服务器的异步回调：文件落盘（或上传对象存储）成功之后，才给终端回 0x9212「完成」。
 * <p>
 * 和 {@link AttachmentListener} 的区别：同步回调是先回终端「完成」再交给平台，平台存储失败时终端已经把文件删了，附件就丢了。
 * 这里返回的 stage 成功完成才回「完成」；失败时回 0x9212「补传」，补传范围是整个文件，终端从头再传一遍，
 * 文件内容留在内存里直到再次存储成功或连接断开。
 * <p>
 * 在 IO 线程上调用，方法本身不能阻塞：把数据交给别的线程池存储，存完再完成 stage。
 * stage 在哪个线程完成都可以，后续的应答会切回这条连接的 IO 线程发送。
 */
@FunctionalInterface
public interface AsyncAttachmentListener {

    /**
     * 一个附件收齐了，存储完成后完成返回的 stage
     *
     * @param info 这次报警的附件信息（0x1210），里面有报警编号
     * @param file 文件信息
     * @param data 文件内容。存储完成之前不要修改
     */
    CompletionStage<Void> onFile(AttachmentBodies.AlarmAttachmentInfo info, AttachmentBodies.FileInfo file, byte[] data);

    /**
     * 0x1210 里列出的附件全部存储成功
     */
    default void onAllFiles(AttachmentBodies.AlarmAttachmentInfo info) {
    }
}
