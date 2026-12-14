package io.github.xiaowuiot.protocol.gb32960.server;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * 车辆登入之后的每一帧（登入、实时、补发、心跳、校时、登出……）交给谁处理。
 * <p>
 * 和 808 的监听器一样，返回值决定什么时候应答：<b>future 成功完成后才回应答</b>（登入、登出、心跳、校时这些需要应答的命令）；
 * 失败就不回，终端会重发。实时、补发信息本来就不应答，返回值只用来记失败日志。
 * <p>
 * 在 IO 线程里调用，不能阻塞。
 * <p>
 * 没登入的连接发来的帧，会话为 null：关了 requireLogin 时的所有帧，以及 HJ 1239 / HJ 1322 的拆除报警、激活信息
 * （这时识别码是终端自报的，没经过登入校验）。
 */
@FunctionalInterface
public interface Gb32960Listener {

    Gb32960Listener NOOP = (session, frame) -> CompletableFuture.completedFuture(null);

    CompletionStage<Void> onFrame(Session session, GbFrame frame);
}
