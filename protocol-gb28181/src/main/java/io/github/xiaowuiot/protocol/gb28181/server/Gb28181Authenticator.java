package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletionStage;

/**
 * 查设备的注册凭据。可能要查库，所以是异步的：在 IO 线程里调用，实现不能阻塞，把查询放到别的线程上。
 */
@FunctionalInterface
public interface Gb28181Authenticator {

    /**
     * @param deviceId 注册请求里的设备编码（From 的用户部分）
     * @param register 注册请求
     * @param remote   来源地址
     */
    CompletionStage<Credential> lookup(String deviceId, SipRequest register, InetSocketAddress remote);
}
