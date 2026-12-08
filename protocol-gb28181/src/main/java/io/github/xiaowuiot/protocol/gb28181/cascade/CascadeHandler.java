package io.github.xiaowuiot.protocol.gb28181.cascade;

import io.github.xiaowuiot.protocol.gb28181.manscdp.MansMessage;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * 级联客户端向上层要内容、报事件的接口。回调在 IO 线程或客户端的定时线程里执行：
 * 返回 {@link CompletionStage} 的可以慢慢做（查库、等终端推流），其余的不能阻塞。
 */
public interface CascadeHandler {

    /**
     * 上级查目录：返回要报给上级的全部目录项，客户端负责分包发送。
     *
     * @param targetId 查询里的 DeviceID（一般是本平台编码）
     */
    default CompletionStage<List<CatalogEntry>> catalog(Upstream upstream, String targetId) {
        return CompletableFuture.completedFuture(Collections.<CatalogEntry>emptyList());
    }

    /** 设备信息应答里的通道数，不知道返回 -1（不写这个字段）。不能阻塞。 */
    default int channelCount(Upstream upstream) {
        return -1;
    }

    /**
     * 上级点播：准备好推流后以 {@link CascadeAnswer} 完成；拒绝时以 {@link CascadeRejection} 失败（其他异常回 500）。
     * 客户端已经先回了 100 Trying。超过客户端的点播等待时间还没完成的回 408。
     * <p>
     * 只要 future 成功完成，之后一定会收到一次 {@link #onInviteEnded}（哪怕上级已经取消、已经超时），上层在那里停推。
     */
    default CompletionStage<CascadeAnswer> invite(Upstream upstream, CascadeInvite invite) {
        CompletableFuture<CascadeAnswer> f = new CompletableFuture<>();
        f.completeExceptionally(new CascadeRejection(CascadeRejection.NOT_FOUND, "不支持点播"));
        return f;
    }

    /**
     * 点播结束（上级 BYE、取消、应答超时、本平台挂断、上级配置移除、注册失效）。每个成功应答过的点播恰好一次。
     *
     * @param reason 结束原因（展示、日志用）
     */
    default void onInviteEnded(Upstream upstream, CascadeInvite invite, String reason) {
    }

    /**
     * 到了位置订阅的上报时间：返回这次要发的位置，每条一个 NOTIFY。不能阻塞（从内存里取）。
     *
     * @param targetId 订阅里的 DeviceID（本平台编码表示全部，也可能是某个目录节点或通道）
     */
    default List<PositionEntry> positions(Upstream upstream, String targetId) {
        return Collections.emptyList();
    }

    /** 注册状态变化 */
    default void onStateChanged(Upstream upstream, UpstreamStatus status) {
    }

    /** 客户端不处理的 MANSCDP 消息（云台控制、报警订阅……），已回过 200 */
    default void onMessage(Upstream upstream, MansMessage message) {
    }
}
