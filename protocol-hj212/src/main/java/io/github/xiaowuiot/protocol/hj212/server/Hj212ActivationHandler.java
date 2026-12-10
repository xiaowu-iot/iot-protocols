package io.github.xiaowuiot.protocol.hj212.server;

import io.github.xiaowuiot.protocol.codec.session.Session;

/**
 * 数采仪联网激活（2025 版 1001 / 1002）。流程：
 * <ol>
 *     <li>没激活的数采仪（MN 为空）发 1001，平台自动回 9013，不建会话，记进待激活表，回调 {@link #onHardwareInfo}</li>
 *     <li>业务层核对 CPUID、MAC 后赋码：调用 {@link Hj212CommandSender#activate(String, String)}，从原连接发 1002</li>
 *     <li>现场机用新 MN 回 9011、9012：平台按新 MN 建会话，回调 {@link #onActivated}</li>
 * </ol>
 */
public interface Hj212ActivationHandler {

    /**
     * 收到硬件序号，9013 已经回过了。要赋码就调用 {@link Hj212CommandSender#activate(String, String)}，可以异步
     */
    void onHardwareInfo(Hj212Activation activation);

    /**
     * 1002 执行成功，会话已经按新 MN 建好
     */
    default void onActivated(Session session, Hj212Activation activation) {
    }

    /**
     * 1002 被拒绝（QnRtn 不是 1）、执行失败（ExeRtn 不是 1）或者超时。数采仪还在待激活表里，可以重新发 1001
     *
     * @param result 有回包时是结果，超时等异常时为 null
     * @param error  异常，没有时为 null
     */
    default void onActivationFailed(Hj212Activation activation, Hj212CommandSender.Result result, Throwable error) {
    }
}
