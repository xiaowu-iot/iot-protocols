package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sip.CSeq;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;
import io.github.xiaowuiot.protocol.gb28181.sip.Transport;
import io.github.xiaowuiot.protocol.gb28181.sip.Via;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 平台发出的请求（客户端事务，RFC 3261 17.1），按 Via 的 branch + CSeq 方法匹配应答。
 * <ul>
 *   <li>UDP 上按 Timer A / E 重传：500 ms 起，每次翻倍；非 INVITE 最多 4 秒一次，INVITE 收到临时应答后停止重传；</li>
 *   <li>TCP 不重传；</li>
 *   <li>超时没收到最终应答，future 以 {@link Gb28181Exception.Kind#TIMEOUT} 失败。</li>
 * </ul>
 * 临时应答（1xx）只用来停止 INVITE 的重传，最终应答完成 future。
 * <p>
 * 平台端 {@link Gb28181SipServer} 和下级平台端（级联）共用。
 */
public final class ClientTransactions {

    private static final long T1 = 500;
    private static final long T2 = 4000;

    private static final class Pending {
        final SipRequest request;
        final Transport transport;
        final Consumer<SipRequest> sender;
        final CompletableFuture<SipResponse> future = new CompletableFuture<>();
        volatile ScheduledFuture<?> retransmit;
        volatile ScheduledFuture<?> timeout;
        volatile long interval = T1;
        volatile boolean provisional;

        Pending(SipRequest request, Transport transport, Consumer<SipRequest> sender) {
            this.request = request;
            this.transport = transport;
            this.sender = sender;
        }
    }

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer;

    public ClientTransactions(ScheduledExecutorService timer) {
        this.timer = timer;
    }

    /**
     * 发出请求并开始等应答。
     *
     * @param sender 真正写到网络上（重传也调它）
     */
    public CompletableFuture<SipResponse> send(SipRequest request, Transport transport, long timeoutMs,
                                        Consumer<SipRequest> sender) {
        String key = key(request.topVia().branch(), request.method());
        Pending p = new Pending(request, transport, sender);
        pending.put(key, p);
        p.timeout = timer.schedule(() -> {
            if (pending.remove(key, p)) {
                cancelTimers(p);
                p.future.completeExceptionally(new Gb28181Exception(Gb28181Exception.Kind.TIMEOUT,
                        request.method() + " 超时没有应答"));
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);
        try {
            sender.accept(request);
        } catch (RuntimeException e) {
            pending.remove(key, p);
            cancelTimers(p);
            p.future.completeExceptionally(e);
            return p.future;
        }
        if (transport == Transport.UDP) {
            scheduleRetransmit(key, p);
        }
        return p.future;
    }

    private void scheduleRetransmit(String key, Pending p) {
        p.retransmit = timer.schedule(() -> {
            if (pending.get(key) != p || p.future.isDone()) {
                return;
            }
            if (p.provisional && p.request.method().equals(SipRequest.INVITE)) {
                return;
            }
            try {
                p.sender.accept(p.request);
            } catch (RuntimeException e) {
                // 发不出去就等超时
            }
            boolean invite = p.request.method().equals(SipRequest.INVITE);
            p.interval = invite ? p.interval * 2 : Math.min(p.interval * 2, T2);
            scheduleRetransmit(key, p);
        }, p.interval, TimeUnit.MILLISECONDS);
    }

    /**
     * 收到应答：匹配到事务返回 true。
     */
    public boolean onResponse(SipResponse response) {
        Via via = response.topVia();
        CSeq cseq = response.cseq();
        if (via == null || via.branch() == null || cseq == null) {
            return false;
        }
        String key = key(via.branch(), cseq.method());
        Pending p = pending.get(key);
        if (p == null) {
            return false;
        }
        if (response.isProvisional()) {
            p.provisional = true;
            return true;
        }
        if (pending.remove(key, p)) {
            cancelTimers(p);
            p.future.complete(response);
        }
        return true;
    }

    public int size() {
        return pending.size();
    }

    /** 停服：所有在等的请求失败 */
    public void failAll() {
        for (Map.Entry<String, Pending> e : new ArrayList<>(pending.entrySet())) {
            if (pending.remove(e.getKey(), e.getValue())) {
                cancelTimers(e.getValue());
                e.getValue().future.completeExceptionally(
                        new Gb28181Exception(Gb28181Exception.Kind.STOPPED, "SIP 服务已停止"));
            }
        }
    }

    private static void cancelTimers(Pending p) {
        ScheduledFuture<?> r = p.retransmit;
        if (r != null) {
            r.cancel(false);
        }
        ScheduledFuture<?> t = p.timeout;
        if (t != null) {
            t.cancel(false);
        }
    }

    private static String key(String branch, String method) {
        return branch + "|" + method;
    }
}
