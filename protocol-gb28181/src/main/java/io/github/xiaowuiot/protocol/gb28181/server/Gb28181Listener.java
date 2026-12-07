package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.manscdp.Catalog;
import io.github.xiaowuiot.protocol.gb28181.manscdp.DeviceInfo;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Keepalive;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MansMessage;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MobilePosition;

/**
 * 设备上来的事件。在 IO 线程或服务的定时线程里调用，不能阻塞；写库、发消息交给别的线程。
 * 实现抛的异常只记日志，不影响应答。
 */
public interface Gb28181Listener {

    /**
     * 注册成功（含刷新注册）。
     *
     * @param first 这台设备之前不在线（新上线或掉线后重新注册）；false 是在线期间的刷新
     */
    default void onRegistered(SipDevice device, boolean first) {
    }

    /**
     * 设备下线：注销、注册过期、心跳超时、TCP 连接断开、平台主动踢下线。
     */
    default void onUnregistered(SipDevice device, String reason) {
    }

    default void onKeepalive(SipDevice device, Keepalive keepalive) {
    }

    /** 目录收齐（查询应答汇总完，或设备主动上报 / 订阅通知），超时没收齐时给收到的部分 */
    default void onCatalog(SipDevice device, Catalog catalog) {
    }

    default void onDeviceInfo(SipDevice device, DeviceInfo info) {
    }

    default void onMobilePosition(SipDevice device, MobilePosition position) {
    }

    /** 设备挂断了点播（发来 BYE），平台主动 BYE 的不回调 */
    default void onBye(SipDevice device, InviteSession session) {
    }

    /** 上面没有单独回调的 MANSCDP 消息（报警、录像查询应答……） */
    default void onMessage(SipDevice device, MansMessage message) {
    }
}
