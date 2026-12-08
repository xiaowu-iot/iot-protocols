package io.github.xiaowuiot.protocol.gb28181.cascade;

import io.github.xiaowuiot.protocol.gb28181.manscdp.MansMessage;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Manscdp;
import io.github.xiaowuiot.protocol.gb28181.manscdp.ManscdpXml;
import io.github.xiaowuiot.protocol.gb28181.manscdp.XmlNode;
import io.github.xiaowuiot.protocol.gb28181.sdp.Sdp;
import io.github.xiaowuiot.protocol.gb28181.server.ClientTransactions;
import io.github.xiaowuiot.protocol.gb28181.server.ServerTransactions;
import io.github.xiaowuiot.protocol.gb28181.sip.DigestAuth;
import io.github.xiaowuiot.protocol.gb28181.sip.SipAddress;
import io.github.xiaowuiot.protocol.gb28181.sip.SipFrameDecoder;
import io.github.xiaowuiot.protocol.gb28181.sip.SipHeaders;
import io.github.xiaowuiot.protocol.gb28181.sip.SipIds;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;
import io.github.xiaowuiot.protocol.gb28181.sip.SipUri;
import io.github.xiaowuiot.protocol.gb28181.sip.Transport;
import io.github.xiaowuiot.protocol.gb28181.sip.Via;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;

import java.net.InetSocketAddress;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 和一个上级平台的连接：注册状态机、上级发来的请求、点播会话、位置订阅。
 * 状态字段都在 {@code synchronized (this)} 里改；上层回调经 {@link Gb28181CascadeClient#post} 放到锁外执行。
 */
final class UpstreamLink {

    private static final DateTimeFormatter GB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final long MIN_BACKOFF = 2000;
    private static final long MAX_BACKOFF = 60_000;
    private static final long T1 = 500;
    private static final long T2 = 4000;

    private final Gb28181CascadeClient client;
    private volatile Upstream cfg;

    // 注册
    private final String regCallId;
    private final String regTag = SipIds.tag();
    private final AtomicLong cseq = new AtomicLong(1);
    private UpstreamState state = UpstreamState.CONNECTING;
    private String reason;
    private long registeredAt;
    private long expiresAt;
    private long refreshAt;
    private long nextKeepaliveAt;
    private long lastKeepaliveAt;
    private int keepaliveMisses;
    private boolean keepaliveInFlight;
    private long nextRetryAt;
    private long backoff = MIN_BACKOFF;
    private Map<String, String> challenge;
    private int authTries;
    /** 每次重新开始注册加一，旧的应答、旧连接的事件据此忽略 */
    private int attempt;
    private volatile InetSocketAddress remote;
    private volatile Channel tcp;

    private final Map<String, InviteState> invites = new ConcurrentHashMap<>();
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();

    UpstreamLink(Gb28181CascadeClient client, Upstream cfg) {
        this.client = client;
        this.cfg = cfg;
        this.regCallId = SipIds.callId(client.host());
    }

    String key() {
        return cfg.key();
    }

    Upstream config() {
        return cfg;
    }

    InetSocketAddress remote() {
        return remote;
    }

    void update(Upstream u) {
        this.cfg = u;
    }

    synchronized UpstreamStatus status() {
        return new UpstreamStatus(cfg.key(), state, reason, registeredAt, expiresAt, lastKeepaliveAt, keepaliveMisses,
                invites.size(), subscriptions.size(), state == UpstreamState.FAILED ? nextRetryAt : 0);
    }

    // ======================= 注册 =======================

    /** 开始（或重新开始）注册：TCP 先建连。 */
    void begin() {
        boolean connect;
        int a;
        synchronized (this) {
            if (state == UpstreamState.STOPPED) {
                return;
            }
            a = ++attempt;
            challenge = null;
            authTries = 0;
            try {
                remote = new InetSocketAddress(cfg.serverHost(), cfg.serverPort());
            } catch (RuntimeException e) {
                remote = null;
            }
            if (remote == null || remote.isUnresolved()) {
                failLocked("上级地址解析不了：" + cfg.serverHost());
                return;
            }
            connect = cfg.transport() == Transport.TCP && (tcp == null || !tcp.isActive());
            setState(connect ? UpstreamState.CONNECTING : UpstreamState.REGISTERING, null);
        }
        if (connect) {
            connectTcp(a);
        } else {
            sendRegister(a, 0);
        }
    }

    private void connectTcp(int a) {
        if (client.group == null) {
            return;
        }
        final UpstreamLink self = this;
        Bootstrap b = new Bootstrap().group(client.group).channel(NioSocketChannel.class)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .option(ChannelOption.TCP_NODELAY, true)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(new SipFrameDecoder()).addLast(new TcpHandler(self));
                    }
                });
        ChannelFuture f = b.connect(remote);
        f.addListener(done -> {
            synchronized (this) {
                if (a != attempt || state == UpstreamState.STOPPED) {
                    if (done.isSuccess()) {
                        f.channel().close();
                    }
                    return;
                }
                if (!done.isSuccess()) {
                    failLocked("连不上上级 " + remote + "：" + done.cause().getMessage());
                    return;
                }
                tcp = f.channel();
                setState(UpstreamState.REGISTERING, null);
            }
            f.channel().closeFuture().addListener(c -> onTcpClosed(f.channel()));
            sendRegister(a, 0);
        });
    }

    void onTcpClosed(Channel ch) {
        synchronized (this) {
            if (tcp != ch) {
                return;
            }
            tcp = null;
            if (state == UpstreamState.STOPPED) {
                return;
            }
            failLocked("TCP 连接断开");
        }
    }

    /**
     * @param expires 0 表示用配置的有效期；-1 表示注销
     */
    private void sendRegister(int a, int expires) {
        Upstream u = cfg;
        SipRequest r = new SipRequest(SipRequest.REGISTER, "sip:" + u.serverId() + "@" + u.serverDomain());
        addCommon(r, "<sip:" + u.localId() + "@" + u.serverDomain() + ">;tag=" + regTag,
                "<sip:" + u.localId() + "@" + u.serverDomain() + ">", regCallId, SipRequest.REGISTER);
        r.addHeader(SipHeaders.CONTACT, contact());
        int exp = expires < 0 ? 0 : expires == 0 ? u.expires() : expires;
        r.addHeader(SipHeaders.EXPIRES, exp);
        Map<String, String> c;
        synchronized (this) {
            c = challenge;
        }
        if (c != null) {
            r.addHeader(SipHeaders.AUTHORIZATION, DigestAuth.authorization(c, u.username(), u.password(),
                    SipRequest.REGISTER, "sip:" + u.serverId() + "@" + u.serverDomain()));
        }
        r.body(null, null);
        CompletableFuture<SipResponse> f = request(r);
        if (expires < 0) {
            return;
        }
        f.whenComplete((resp, e) -> onRegisterResponse(a, resp, e));
    }

    private void onRegisterResponse(int a, SipResponse r, Throwable e) {
        boolean retry = false;
        synchronized (this) {
            if (a != attempt || state == UpstreamState.STOPPED) {
                return;
            }
            if (e != null) {
                failLocked("注册没有应答（" + rootMessage(e) + "）");
                return;
            }
            if (r.status() == SipResponse.UNAUTHORIZED || r.status() == 407) {
                String www = r.header(r.status() == 407 ? "Proxy-Authenticate" : SipHeaders.WWW_AUTHENTICATE);
                if (www == null) {
                    failLocked("上级回 " + r.status() + " 但没有给认证挑战");
                    return;
                }
                Map<String, String> c = DigestAuth.parse(www);
                boolean stale = "true".equalsIgnoreCase(c.get("stale"));
                if (++authTries > 2 && !stale) {
                    failLocked("认证没通过（连续 401，检查本平台编码和注册密码）");
                    return;
                }
                challenge = c;
                retry = true;
            } else if (!r.isSuccess()) {
                failLocked("注册被拒：" + r.status() + " " + r.reason());
                return;
            } else {
                int exp = r.expires();
                if (exp <= 0) {
                    String contact = r.header(SipHeaders.CONTACT);
                    if (contact != null) {
                        try {
                            String p = SipAddress.parse(contact).param("expires");
                            exp = p == null ? -1 : Integer.parseInt(p.trim());
                        } catch (RuntimeException ignore) {
                            exp = -1;
                        }
                    }
                }
                if (exp <= 0) {
                    exp = cfg.expires();
                }
                long now = client.now();
                boolean first = state != UpstreamState.REGISTERED;
                authTries = 0;
                backoff = MIN_BACKOFF;
                expiresAt = now + exp * 1000L;
                refreshAt = now + exp * 1000L * 2 / 3;
                if (first) {
                    registeredAt = now;
                    keepaliveMisses = 0;
                    keepaliveInFlight = false;
                    nextKeepaliveAt = now;
                    Gb28181CascadeClient.log.info("已注册到上级平台 {}，有效期 {} 秒", cfg, exp);
                    setState(UpstreamState.REGISTERED, null);
                }
            }
        }
        if (retry) {
            sendRegister(a, 0);
        }
    }

    /** 失败：作废会话，按退避时间重试。调用方持有锁。 */
    private void failLocked(String why) {
        boolean wasRegistered = state == UpstreamState.REGISTERED;
        attempt++;
        challenge = null;
        authTries = 0;
        registeredAt = 0;
        expiresAt = 0;
        nextRetryAt = client.now() + backoff;
        backoff = Math.min(backoff * 2, MAX_BACKOFF);
        Channel ch = tcp;
        tcp = null;
        if (ch != null) {
            ch.close();
        }
        if (wasRegistered) {
            Gb28181CascadeClient.log.info("上级平台 {} 注册失效：{}", cfg, why);
        } else {
            Gb28181CascadeClient.BAD_LOG.warn("向上级平台注册失败", cfg + "：" + why, null);
        }
        setState(UpstreamState.FAILED, why);
        endSessionsLocked("注册失效：" + why, false);
    }

    /** 心跳被拒（上级重启等）：马上重新注册，不等退避。调用方持有锁。 */
    private void reregisterLocked(String why) {
        Gb28181CascadeClient.log.info("上级平台 {}：{}，重新注册", cfg, why);
        failLocked(why);
        nextRetryAt = client.now();
        backoff = MIN_BACKOFF;
    }

    private void setState(UpstreamState s, String why) {
        boolean changed = state != s || (why != null && !why.equals(reason));
        state = s;
        reason = why;
        if (changed) {
            final UpstreamStatus st = new UpstreamStatus(cfg.key(), state, reason, registeredAt, expiresAt,
                    lastKeepaliveAt, keepaliveMisses, invites.size(), subscriptions.size(), nextRetryAt);
            final Upstream u = cfg;
            client.post(() -> client.handler.onStateChanged(u, st));
        }
    }

    /** 每 500 毫秒：重试、刷新注册、心跳、位置上报、订阅到期。 */
    void tick(long now) {
        boolean retry = false;
        boolean refresh = false;
        boolean keepalive = false;
        int a;
        synchronized (this) {
            a = attempt;
            if (state == UpstreamState.STOPPED) {
                return;
            }
            if (state == UpstreamState.FAILED && now >= nextRetryAt) {
                retry = true;
            } else if (state == UpstreamState.REGISTERED) {
                if (now >= refreshAt) {
                    refreshAt = now + 30_000;
                    refresh = true;
                }
                if (now >= nextKeepaliveAt && !keepaliveInFlight) {
                    nextKeepaliveAt = now + cfg.keepaliveInterval() * 1000L;
                    keepaliveInFlight = true;
                    keepalive = true;
                }
            }
        }
        if (retry) {
            begin();
            return;
        }
        if (refresh) {
            sendRegister(a, 0);
        }
        if (keepalive) {
            sendKeepalive(a);
        }
        positions(now);
    }

    private void sendKeepalive(int a) {
        Upstream u = cfg;
        XmlNode body = Manscdp.notify(Manscdp.KEEPALIVE, client.nextSn(), u.localId(), XmlNode.text("Status", "OK"));
        message(body).whenComplete((r, e) -> {
            synchronized (this) {
                keepaliveInFlight = false;
                if (a != attempt || state != UpstreamState.REGISTERED) {
                    return;
                }
                if (e == null && r.isSuccess()) {
                    keepaliveMisses = 0;
                    lastKeepaliveAt = client.now();
                    return;
                }
                if (e == null) {
                    // 上级重启后不认识这个下级了（一般回 403）
                    reregisterLocked("心跳被拒 " + r.status() + " " + r.reason());
                    return;
                }
                if (++keepaliveMisses >= cfg.keepaliveMaxMisses()) {
                    reregisterLocked("心跳连续 " + keepaliveMisses + " 次没有应答");
                }
            }
        });
    }

    /** 停用 / 移除：挂断点播、结束订阅、注销、断开。 */
    void stop(String why) {
        boolean unregister;
        int a;
        synchronized (this) {
            if (state == UpstreamState.STOPPED) {
                return;
            }
            unregister = state == UpstreamState.REGISTERED;
            endSessionsLocked(why, true);
            state = UpstreamState.STOPPED;
            reason = why;
            a = ++attempt;
        }
        final UpstreamStatus st = status();
        final Upstream u = cfg;
        client.post(() -> client.handler.onStateChanged(u, st));
        if (unregister) {
            sendRegister(a, -1);
        }
        final Channel ch = tcp;
        tcp = null;
        if (ch != null) {
            ScheduledExecutorService t = client.timer;
            if (t != null && unregister) {
                t.schedule(() -> ch.close(), 300, TimeUnit.MILLISECONDS);
            } else {
                ch.close();
            }
        }
    }

    /** 结束全部点播和订阅。调用方持有锁。 */
    private void endSessionsLocked(String why, boolean sendBye) {
        for (InviteState s : new ArrayList<>(invites.values())) {
            s.end(why, sendBye);
        }
        subscriptions.clear();
    }

    // ======================= 上级发来的请求 =======================

    void onRequest(SipRequest req, InetSocketAddress from) {
        String method = req.method();
        if (method.equals(SipRequest.ACK)) {
            onAck(req);
            return;
        }
        SipResponse cached = client.serverTx.begin(req, client.now());
        if (cached != null) {
            if (cached != ServerTransactions.IN_PROGRESS) {
                writeQuietly(from, cached);
            } else if (method.equals(SipRequest.INVITE)) {
                writeQuietly(from, withAgent(req.createResponse(SipResponse.TRYING)));
            }
            return;
        }
        switch (method) {
            case SipRequest.MESSAGE:
                onMessage(req, from);
                break;
            case SipRequest.INVITE:
                onInvite(req, from);
                break;
            case SipRequest.BYE:
                onBye(req, from);
                break;
            case SipRequest.CANCEL:
                onCancel(req, from);
                break;
            case SipRequest.SUBSCRIBE:
                onSubscribe(req, from);
                break;
            case SipRequest.NOTIFY:
            case SipRequest.INFO:
            case SipRequest.OPTIONS:
                respond(req, from, req.createResponse(SipResponse.OK));
                break;
            default:
                respond(req, from, req.createResponse(501, "Not Implemented", null));
        }
    }

    private void onMessage(SipRequest req, InetSocketAddress from) {
        respond(req, from, req.createResponse(SipResponse.OK, "OK", SipIds.tag()));
        if (!req.hasBody()) {
            return;
        }
        MansMessage m;
        try {
            m = MansMessage.parse(req.body());
        } catch (RuntimeException e) {
            Gb28181CascadeClient.BAD_LOG.warn("上级的 MANSCDP 解析失败", cfg + " " + e.getMessage(), null);
            return;
        }
        Upstream u = cfg;
        String target = m.deviceId() != null ? m.deviceId() : u.localId();
        if (m.is(Manscdp.QUERY, Manscdp.CATALOG)) {
            sendCatalog(m.sn(), target);
        } else if (m.is(Manscdp.QUERY, Manscdp.DEVICE_INFO)) {
            List<XmlNode> fields = new ArrayList<>();
            fields.add(XmlNode.text("DeviceName", u.deviceName() == null ? "vehicle-hub" : u.deviceName()));
            fields.add(XmlNode.text("Result", "OK"));
            fields.add(XmlNode.text("Manufacturer", u.manufacturer() == null ? "" : u.manufacturer()));
            fields.add(XmlNode.text("Model", u.model() == null ? "" : u.model()));
            fields.add(XmlNode.text("Firmware", u.firmware() == null ? "" : u.firmware()));
            int channels = -1;
            try {
                channels = client.handler.channelCount(u);
            } catch (RuntimeException e) {
                // 不写通道数
            }
            if (channels >= 0) {
                fields.add(XmlNode.text("Channel", channels));
            }
            message(Manscdp.response(Manscdp.DEVICE_INFO, m.sn(), target, fields.toArray(new XmlNode[0])));
        } else if (m.is(Manscdp.QUERY, Manscdp.DEVICE_STATUS)) {
            message(Manscdp.response(Manscdp.DEVICE_STATUS, m.sn(), target,
                    XmlNode.text("Result", "OK"),
                    XmlNode.text("Online", "ONLINE"),
                    XmlNode.text("Status", "OK"),
                    XmlNode.text("Encode", "ON"),
                    XmlNode.text("Record", "OFF"),
                    XmlNode.text("DeviceTime", LocalDateTime.now(client.clock).format(GB_TIME))));
        } else {
            client.post(() -> client.handler.onMessage(u, m));
        }
    }

    private void sendCatalog(long querySn, String target) {
        Upstream u = cfg;
        CompletionStage<List<CatalogEntry>> stage;
        try {
            stage = client.handler.catalog(u, target);
        } catch (RuntimeException e) {
            Gb28181CascadeClient.BAD_LOG.warn("生成目录出错", cfg.toString(), e);
            return;
        }
        stage.whenComplete((list, e) -> {
            if (e != null) {
                Gb28181CascadeClient.BAD_LOG.warn("生成目录出错", cfg.toString(), e);
                return;
            }
            List<CatalogEntry> items = list == null ? Collections.<CatalogEntry>emptyList() : list;
            sendCatalogPacket(querySn, target, items, 0, u.catalogPerPacket());
        });
    }

    /** 一包收到 200 再发下一包：不让上级一下子收到几百个 UDP 包 */
    private void sendCatalogPacket(long querySn, String target, List<CatalogEntry> items, int offset, int per) {
        if (state == UpstreamState.STOPPED) {
            return;
        }
        int end = Math.min(items.size(), offset + per);
        List<XmlNode> nodes = new ArrayList<>();
        for (int i = offset; i < end; i++) {
            nodes.add(items.get(i).toXml());
        }
        Map<String, String> attrs = Collections.singletonMap("Num", String.valueOf(nodes.size()));
        XmlNode body = Manscdp.response(Manscdp.CATALOG, querySn, target, XmlNode.text("SumNum", items.size()),
                new XmlNode("DeviceList", null, attrs, nodes));
        message(body).whenComplete((r, e) -> {
            if (e != null || !r.isSuccess()) {
                Gb28181CascadeClient.BAD_LOG.warn("目录分包发送中断", cfg + " 第 " + (offset / per + 1) + " 包："
                        + (e != null ? rootMessage(e) : r.status() + " " + r.reason()), null);
                return;
            }
            if (end < items.size()) {
                sendCatalogPacket(querySn, target, items, end, per);
            }
        });
    }

    // ---------------- 点播 ----------------

    private void onInvite(SipRequest req, InetSocketAddress from) {
        Sdp offer;
        try {
            offer = Sdp.parse(req.body());
        } catch (RuntimeException e) {
            respond(req, from, req.createResponse(SipResponse.BAD_REQUEST, "Bad Request", SipIds.tag()));
            return;
        }
        String channelId = null;
        try {
            channelId = SipUri.parse(req.requestUri()).user();
        } catch (RuntimeException e) {
            // 退回用 To
        }
        if (channelId == null && req.to() != null) {
            channelId = req.to().user();
        }
        if (channelId == null || offer.connectionAddress() == null) {
            respond(req, from, req.createResponse(SipResponse.BAD_REQUEST, "Bad Request", SipIds.tag()));
            return;
        }
        String ssrc = offer.ssrc();
        if (ssrc == null || ssrc.isEmpty()) {
            ssrc = subjectSsrc(req.header(SipHeaders.SUBJECT));
        }
        writeQuietly(from, withAgent(req.createResponse(SipResponse.TRYING)));
        CascadeInvite invite = new CascadeInvite(cfg.key(), req.callId(), channelId, offer, ssrc, client.now());
        InviteState st = new InviteState(req, from, invite, SipIds.tag());
        invites.put(req.callId(), st);
        ScheduledExecutorService t = client.timer;
        if (t != null) {
            st.timeout = t.schedule(st::timedOut, client.inviteTimeoutMs, TimeUnit.MILLISECONDS);
        }
        CompletionStage<CascadeAnswer> stage;
        try {
            stage = client.handler.invite(cfg, invite);
        } catch (RuntimeException e) {
            CompletableFuture<CascadeAnswer> f = new CompletableFuture<>();
            f.completeExceptionally(e);
            stage = f;
        }
        stage.whenComplete(st::completed);
    }

    private void onAck(SipRequest req) {
        InviteState st = invites.get(req.callId());
        if (st != null) {
            st.acked();
        }
    }

    private void onBye(SipRequest req, InetSocketAddress from) {
        InviteState st = invites.get(req.callId());
        if (st == null) {
            respond(req, from, req.createResponse(SipResponse.CALL_DOES_NOT_EXIST));
            return;
        }
        respond(req, from, req.createResponse(SipResponse.OK));
        st.end("上级挂断", false);
    }

    private void onCancel(SipRequest req, InetSocketAddress from) {
        InviteState st = invites.get(req.callId());
        respond(req, from, req.createResponse(st == null ? SipResponse.CALL_DOES_NOT_EXIST : SipResponse.OK));
        if (st != null) {
            st.cancelled();
        }
    }

    /** 本平台挂断 */
    boolean bye(String callId, String why) {
        InviteState st = invites.get(callId);
        if (st == null) {
            return false;
        }
        st.end(why, true);
        return true;
    }

    /** 一次点播：等上层 → 应答 → 等 ACK → 通话 → 结束。 */
    private final class InviteState {
        final SipRequest request;
        final InetSocketAddress from;
        final CascadeInvite invite;
        final String toTag;
        /** PENDING / ANSWERED / CONFIRMED / ENDED */
        String phase = "PENDING";
        /** 还在等上层时就结束了（取消、超时、注册失效）：上层完成后要再通知它停推 */
        String endedEarly;
        boolean answeredOk;
        long localCseq = 1;
        SipResponse ok;
        volatile ScheduledFuture<?> timeout;
        volatile ScheduledFuture<?> retransmit;

        InviteState(SipRequest request, InetSocketAddress from, CascadeInvite invite, String toTag) {
            this.request = request;
            this.from = from;
            this.invite = invite;
            this.toTag = toTag;
        }

        void completed(CascadeAnswer answer, Throwable error) {
            String release = null;
            synchronized (this) {
                cancel(timeout);
                if (!phase.equals("PENDING")) {
                    if (error == null) {
                        release = endedEarly != null ? endedEarly : "点播已结束";
                    }
                } else if (error != null) {
                    phase = "ENDED";
                    invites.remove(invite.callId(), this);
                    Throwable cause = unwrap(error);
                    SipResponse r;
                    if (cause instanceof CascadeRejection) {
                        CascadeRejection rej = (CascadeRejection) cause;
                        r = request.createResponse(rej.status(), rej.reason(), toTag);
                    } else {
                        r = request.createResponse(SipResponse.SERVER_ERROR, null, toTag);
                    }
                    Gb28181CascadeClient.log.info("上级 {} 点播 {} 失败：{}", cfg.key(), invite.channelId(),
                            cause.getMessage());
                    respond(request, from, r);
                    return;
                } else {
                    answeredOk = true;
                    String ssrc = answer.ssrc != null ? answer.ssrc : invite.ssrc();
                    Sdp sdp = Sdp.answer(invite.sessionName(), invite.channelId(), answer.ip, answer.port, ssrc,
                            invite.transport());
                    ok = request.createResponse(SipResponse.OK, "OK", toTag);
                    ok.addHeader(SipHeaders.CONTACT, contact());
                    ok.body("APPLICATION/SDP", sdp.encode());
                    phase = "ANSWERED";
                    respond(request, from, ok);
                    Gb28181CascadeClient.log.info("上级 {} 点播 {}：{}:{} → {}", cfg.key(), invite.channelId(),
                            answer.ip, answer.port, invite);
                    if (cfg.transport() == Transport.UDP) {
                        scheduleRetransmit(T1, 0);
                    }
                    return;
                }
            }
            if (release != null) {
                notifyEnded(release);
            }
        }

        private void scheduleRetransmit(long interval, long elapsed) {
            ScheduledExecutorService t = client.timer;
            if (t == null || elapsed >= 32_000) {
                return;
            }
            retransmit = t.schedule(() -> {
                synchronized (this) {
                    if (!phase.equals("ANSWERED")) {
                        return;
                    }
                    writeQuietly(from, ok);
                }
                scheduleRetransmit(Math.min(interval * 2, T2), elapsed + interval);
            }, interval, TimeUnit.MILLISECONDS);
        }

        synchronized void acked() {
            if (phase.equals("ANSWERED")) {
                phase = "CONFIRMED";
                cancel(retransmit);
            }
        }

        void timedOut() {
            synchronized (this) {
                if (!phase.equals("PENDING")) {
                    return;
                }
                phase = "ENDED";
                endedEarly = "应答超时";
                invites.remove(invite.callId(), this);
                respond(request, from, request.createResponse(SipResponse.REQUEST_TIMEOUT, null, toTag));
            }
            Gb28181CascadeClient.log.info("上级 {} 点播 {}：准备推流超时，回 408", cfg.key(), invite.channelId());
        }

        void cancelled() {
            synchronized (this) {
                if (phase.equals("PENDING")) {
                    phase = "ENDED";
                    endedEarly = "上级取消";
                    cancel(timeout);
                    invites.remove(invite.callId(), this);
                    respond(request, from, request.createResponse(SipResponse.REQUEST_TERMINATED, null, toTag));
                    return;
                }
                // 已经应答过的 CANCEL 没有作用（RFC 3261 9.2），上级会接着发 BYE
            }
        }

        /** 结束：通话中的通知上层；还在等上层的标记一下，等上层完成后再通知。 */
        void end(String why, boolean sendBye) {
            boolean notify = false;
            synchronized (this) {
                if (phase.equals("ENDED")) {
                    return;
                }
                invites.remove(invite.callId(), this);
                cancel(retransmit);
                if (phase.equals("PENDING")) {
                    cancel(timeout);
                    endedEarly = why;
                    phase = "ENDED";
                    respond(request, from, request.createResponse(503, "Service Unavailable", toTag));
                    return;
                }
                phase = "ENDED";
                notify = true;
                if (sendBye) {
                    sendBye();
                }
            }
            if (notify) {
                Gb28181CascadeClient.log.info("上级 {} 点播 {} 结束：{}", cfg.key(), invite.channelId(), why);
                notifyEnded(why);
            }
        }

        private void sendBye() {
            String target;
            try {
                String c = request.header(SipHeaders.CONTACT);
                target = c != null ? SipAddress.parse(c).uri().toString() : request.from().uri().toString();
            } catch (RuntimeException e) {
                target = "sip:" + cfg.serverId() + "@" + cfg.serverDomain();
            }
            SipRequest bye = new SipRequest(SipRequest.BYE, target);
            String to = request.header(SipHeaders.TO);
            String localAddr = SipAddress.parse(to).tag() == null ? to + ";tag=" + toTag : to;
            addCommon(bye, localAddr, request.header(SipHeaders.FROM), invite.callId(), null);
            bye.setHeader(SipHeaders.CSEQ, (++localCseq) + " " + SipRequest.BYE);
            request(bye, from);
        }

        private void notifyEnded(String why) {
            final Upstream u = cfg;
            client.post(() -> client.handler.onInviteEnded(u, invite, why));
        }
    }

    // ---------------- 移动位置订阅 ----------------

    private void onSubscribe(SipRequest req, InetSocketAddress from) {
        MansMessage q = null;
        if (req.hasBody()) {
            try {
                q = MansMessage.parse(req.body());
            } catch (RuntimeException e) {
                Gb28181CascadeClient.BAD_LOG.warn("上级的订阅正文解析失败", cfg + " " + e.getMessage(), null);
            }
        }
        String callId = req.callId();
        Subscription existing = subscriptions.get(callId);
        String event = req.header(SipHeaders.EVENT);
        int expires = req.expires();
        if (expires < 0) {
            expires = 3600;
        }
        String toTag = existing != null ? existing.toTag : SipIds.tag();
        SipResponse ok = req.createResponse(SipResponse.OK, "OK", toTag);
        ok.addHeader(SipHeaders.EXPIRES, expires);
        ok.addHeader(SipHeaders.CONTACT, contact());
        respond(req, from, ok);
        boolean position = q != null ? Manscdp.MOBILE_POSITION.equalsIgnoreCase(q.cmdType())
                : existing != null;
        if (!position) {
            if (q != null) {
                final MansMessage m = q;
                final Upstream u = cfg;
                client.post(() -> client.handler.onMessage(u, m));
            }
            return;
        }
        if (expires == 0) {
            if (subscriptions.remove(callId) != null) {
                Gb28181CascadeClient.log.info("上级 {} 取消了移动位置订阅", cfg.key());
            }
            return;
        }
        long now = client.now();
        int interval = existing != null ? existing.interval : 5;
        if (q != null) {
            Integer iv = q.root().childInt("Interval");
            if (iv != null && iv > 0) {
                interval = iv;
            }
        }
        interval = Math.max(interval, client.minPositionInterval);
        Subscription s = existing;
        if (s == null) {
            String to = req.header(SipHeaders.TO);
            String localAddr = SipAddress.parse(to).tag() == null ? to + ";tag=" + toTag : to;
            String target;
            try {
                String c = req.header(SipHeaders.CONTACT);
                target = c != null ? SipAddress.parse(c).uri().toString() : req.from().uri().toString();
            } catch (RuntimeException e) {
                target = "sip:" + cfg.serverId() + "@" + cfg.serverDomain();
            }
            String targetId = q != null && q.deviceId() != null ? q.deviceId() : cfg.localId();
            s = new Subscription(callId, toTag, localAddr, req.header(SipHeaders.FROM), target, from, targetId,
                    event == null ? "presence" : event);
            s.nextAt = now + 500;
            subscriptions.put(callId, s);
            Gb28181CascadeClient.log.info("上级 {} 订阅移动位置：{}，每 {} 秒，有效期 {} 秒", cfg.key(), targetId,
                    interval, expires);
        }
        s.interval = interval;
        s.expiresAt = now + expires * 1000L;
    }

    private void positions(long now) {
        if (subscriptions.isEmpty()) {
            return;
        }
        boolean registered;
        synchronized (this) {
            registered = state == UpstreamState.REGISTERED;
        }
        for (Iterator<Subscription> it = subscriptions.values().iterator(); it.hasNext(); ) {
            Subscription s = it.next();
            if (now >= s.expiresAt) {
                it.remove();
                Gb28181CascadeClient.log.info("上级 {} 的移动位置订阅到期", cfg.key());
                continue;
            }
            if (now < s.nextAt || !registered) {
                continue;
            }
            s.nextAt = now + s.interval * 1000L;
            List<PositionEntry> list;
            try {
                list = client.handler.positions(cfg, s.targetId);
            } catch (RuntimeException e) {
                Gb28181CascadeClient.BAD_LOG.warn("取位置出错", cfg.toString(), e);
                continue;
            }
            if (list == null) {
                continue;
            }
            long remain = Math.max(0, (s.expiresAt - now) / 1000);
            for (PositionEntry p : list) {
                sendPosition(s, p, remain);
            }
        }
    }

    private void sendPosition(Subscription s, PositionEntry p, long remain) {
        XmlNode body = Manscdp.notify(Manscdp.MOBILE_POSITION, client.nextSn(), p.deviceId,
                XmlNode.text("Time", (p.time == null ? LocalDateTime.now(client.clock) : p.time).format(GB_TIME)),
                XmlNode.text("Longitude", String.format(Locale.ROOT, "%.6f", p.longitude)),
                XmlNode.text("Latitude", String.format(Locale.ROOT, "%.6f", p.latitude)),
                XmlNode.text("Speed", String.format(Locale.ROOT, "%.1f", p.speed)),
                XmlNode.text("Direction", String.format(Locale.ROOT, "%.0f", p.direction)),
                XmlNode.text("Altitude", String.format(Locale.ROOT, "%.0f", p.altitude)));
        SipRequest r = new SipRequest(SipRequest.NOTIFY, s.target);
        addCommon(r, s.localAddr, s.remoteAddr, s.callId, null);
        r.setHeader(SipHeaders.CSEQ, s.cseq.incrementAndGet() + " " + SipRequest.NOTIFY);
        r.addHeader(SipHeaders.CONTACT, contact());
        r.addHeader(SipHeaders.EVENT, s.event);
        r.addHeader(SipHeaders.SUBSCRIPTION_STATE, "active;expires=" + remain);
        r.body(ManscdpXml.CONTENT_TYPE, ManscdpXml.encode(body, client.xmlCharset));
        s.sent++;
        request(r, s.from).whenComplete((resp, e) -> {
            if (e == null && resp.status() == SipResponse.CALL_DOES_NOT_EXIST) {
                // 上级已经不认这个订阅了
                subscriptions.remove(s.callId, s);
            }
        });
    }

    private static final class Subscription {
        final String callId;
        final String toTag;
        /** 本平台这一端的地址（SUBSCRIBE 的 To 加上我们的 tag），NOTIFY 的 From */
        final String localAddr;
        /** 上级那一端（SUBSCRIBE 的 From），NOTIFY 的 To */
        final String remoteAddr;
        final String target;
        final InetSocketAddress from;
        final String targetId;
        final String event;
        final AtomicLong cseq = new AtomicLong(0);
        volatile int interval;
        volatile long expiresAt;
        volatile long nextAt;
        volatile long sent;

        Subscription(String callId, String toTag, String localAddr, String remoteAddr, String target,
                     InetSocketAddress from, String targetId, String event) {
            this.callId = callId;
            this.toTag = toTag;
            this.localAddr = localAddr;
            this.remoteAddr = remoteAddr;
            this.target = target;
            this.from = from;
            this.targetId = targetId;
            this.event = event;
        }
    }

    // ======================= 发送 =======================

    /** 发给上级的 MANSCDP（心跳、目录、应答）：新的 Call-ID，发往上级地址 */
    private CompletableFuture<SipResponse> message(XmlNode body) {
        Upstream u = cfg;
        SipRequest r = new SipRequest(SipRequest.MESSAGE, "sip:" + u.serverId() + "@" + u.serverDomain());
        addCommon(r, "<sip:" + u.localId() + "@" + u.serverDomain() + ">;tag=" + SipIds.tag(),
                "<sip:" + u.serverId() + "@" + u.serverDomain() + ">", SipIds.callId(client.host()), SipRequest.MESSAGE);
        r.body(ManscdpXml.CONTENT_TYPE, ManscdpXml.encode(body, client.xmlCharset));
        return request(r);
    }

    /** Via、From、To、Call-ID、CSeq、Max-Forwards、User-Agent。method 为 null 时 CSeq 由调用方另设。 */
    private void addCommon(SipRequest r, String from, String to, String callId, String method) {
        r.addHeader(SipHeaders.VIA, Via.format(cfg.transport().name(), client.host(), client.getPort(), SipIds.branch()));
        r.addHeader(SipHeaders.FROM, from);
        r.addHeader(SipHeaders.TO, to);
        r.addHeader(SipHeaders.CALL_ID, callId);
        r.addHeader(SipHeaders.CSEQ, cseq.getAndIncrement() + " " + (method == null ? r.method() : method));
        r.addHeader(SipHeaders.MAX_FORWARDS, 70);
        r.addHeader(SipHeaders.USER_AGENT, client.userAgent);
    }

    private String contact() {
        return "<sip:" + cfg.localId() + "@" + client.host() + ":" + client.getPort() + ">";
    }

    private CompletableFuture<SipResponse> request(SipRequest r) {
        return request(r, remote);
    }

    /** 走客户端事务（UDP 重传、等应答） */
    private CompletableFuture<SipResponse> request(SipRequest r, InetSocketAddress to) {
        ClientTransactions tx = client.clientTx;
        if (tx == null) {
            CompletableFuture<SipResponse> f = new CompletableFuture<>();
            f.completeExceptionally(new IllegalStateException("级联客户端没有启动"));
            return f;
        }
        client.calls.put(r.callId(), new Gb28181CascadeClient.CallOwner(cfg.key(), client.now()));
        final InetSocketAddress dest = to != null ? to : remote;
        return tx.send(r, cfg.transport(), client.requestTimeoutMs, req -> write(dest, req));
    }

    void respond(SipRequest req, InetSocketAddress from, SipResponse r) {
        withAgent(r);
        client.serverTx.complete(req, r);
        writeQuietly(from, r);
    }

    private SipResponse withAgent(SipResponse r) {
        if (r.header(SipHeaders.USER_AGENT) == null) {
            r.addHeader(SipHeaders.USER_AGENT, client.userAgent);
        }
        return r;
    }

    /** 应答、重发：发不出去（TCP 已断）只记日志，不往上抛 */
    private void writeQuietly(InetSocketAddress to, SipMessage msg) {
        try {
            write(to, msg);
        } catch (RuntimeException e) {
            Gb28181CascadeClient.BAD_LOG.warn("发给上级失败", cfg + " " + e.getMessage(), null);
        }
    }

    private void write(InetSocketAddress to, SipMessage msg) {
        if (cfg.transport() == Transport.TCP) {
            Channel ch = tcp;
            if (ch == null || !ch.isActive()) {
                throw new IllegalStateException("和上级的 TCP 连接已断开");
            }
            client.writeTcp(ch, remote, msg, cfg.key());
        } else {
            client.writeUdp(to != null ? to : remote, msg, cfg.key());
        }
    }

    // ======================= 工具 =======================

    /** Subject: 通道编码:SSRC,平台编码:0 */
    static String subjectSsrc(String subject) {
        if (subject == null) {
            return null;
        }
        int colon = subject.indexOf(':');
        int comma = subject.indexOf(',');
        if (colon < 0) {
            return null;
        }
        String s = comma > colon ? subject.substring(colon + 1, comma) : subject.substring(colon + 1);
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    private static Throwable unwrap(Throwable e) {
        Throwable t = e;
        while ((t instanceof java.util.concurrent.CompletionException
                || t instanceof java.util.concurrent.ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = unwrap(e);
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private static void cancel(ScheduledFuture<?> f) {
        if (f != null) {
            f.cancel(false);
        }
    }

    private static final class TcpHandler extends SimpleChannelInboundHandler<SipMessage> {
        private final UpstreamLink link;

        TcpHandler(UpstreamLink link) {
            this.link = link;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, SipMessage msg) {
            link.client.receive(msg, (InetSocketAddress) ctx.channel().remoteAddress(), link);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (cause instanceof io.netty.handler.codec.DecoderException) {
                Gb28181CascadeClient.BAD_LOG.warn("级联 TCP 上收到解析不了的数据", link.cfg + " " + cause.getMessage(), null);
                return;
            }
            Gb28181CascadeClient.log.info("级联 TCP 连接异常，关闭：{} {}", link.cfg, cause.toString());
            ctx.close();
        }
    }
}
