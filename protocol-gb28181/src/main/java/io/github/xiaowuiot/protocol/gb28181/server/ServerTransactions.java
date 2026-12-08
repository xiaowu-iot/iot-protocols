package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sip.CSeq;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;
import io.github.xiaowuiot.protocol.gb28181.sip.Via;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 设备发来的请求（服务端事务）去重：UDP 上设备没收到应答会重发同一个请求（branch 不变），
 * 这时不能再处理一遍（目录分包会重复、注册会重复查库），而是把上次的应答再发一次；还在处理中的直接丢掉。
 * 记录保留 32 秒（RFC 3261 Timer J）。ACK 不进事务。
 * <p>
 * 平台端 {@link Gb28181SipServer} 和下级平台端（级联）共用。
 */
public final class ServerTransactions {

    private static final long KEEP_MS = 32_000;

    private static final class Entry {
        final long createdAt;
        volatile SipResponse response;

        Entry(long createdAt) {
            this.createdAt = createdAt;
        }
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    /**
     * 新请求返回 null（调用方继续处理）；重发的请求返回上次的应答（还没应答过的返回 {@link #IN_PROGRESS}）。
     */
    public SipResponse begin(SipRequest request, long now) {
        String key = key(request);
        if (key == null) {
            return null;
        }
        Entry fresh = new Entry(now);
        Entry existing = entries.putIfAbsent(key, fresh);
        if (existing == null) {
            return null;
        }
        SipResponse r = existing.response;
        return r != null ? r : IN_PROGRESS;
    }

    /** 记下最终应答，重发的请求直接回它 */
    public void complete(SipRequest request, SipResponse response) {
        if (response.isProvisional()) {
            return;
        }
        String key = key(request);
        if (key == null) {
            return;
        }
        Entry e = entries.get(key);
        if (e != null) {
            e.response = response;
        }
    }

    /** 处理失败、没有应答的请求：清掉记录，设备重发时重新处理 */
    public void abandon(SipRequest request) {
        String key = key(request);
        if (key != null) {
            entries.remove(key);
        }
    }

    public void expire(long now) {
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext(); ) {
            if (now - it.next().createdAt > KEEP_MS) {
                it.remove();
            }
        }
    }

    public int size() {
        return entries.size();
    }

    /** 标记「还在处理」的占位应答，不会发出去 */
    public static final SipResponse IN_PROGRESS = new SipResponse(100, "In Progress");

    private static String key(SipRequest request) {
        Via via = request.topVia();
        CSeq cseq = request.cseq();
        if (via == null || cseq == null) {
            return null;
        }
        String branch = via.branch();
        // 老设备的 branch 不带 z9hG4bK 前缀、甚至没有，退回用 Call-ID + CSeq 区分
        String id = branch != null && branch.startsWith(Via.MAGIC) ? branch
                : request.callId() + "/" + cseq.seq() + "/" + via.host() + ":" + via.port();
        return id + "|" + cseq.method();
    }
}
