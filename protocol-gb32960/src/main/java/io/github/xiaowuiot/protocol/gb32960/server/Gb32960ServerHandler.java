package io.github.xiaowuiot.protocol.gb32960.server;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.concurrent.CompletionStage;
import java.util.function.BiPredicate;

/**
 * GB/T 32960 / HJ 1239 / HJ 1322 平台端处理：登入建会话、需要应答的命令回应答（HJ 1239 / HJ 1322 只回校时），所有帧交给 {@link Gb32960Listener}。
 * <p>
 * 本身无状态（状态在 {@link Session} 里），所有连接共用一个实例。
 */
@ChannelHandler.Sharable
public class Gb32960ServerHandler extends SimpleChannelInboundHandler<GbFrame> {

    private static final Logger log = LoggerFactory.getLogger(Gb32960ServerHandler.class);
    private static final RateLimitedLog FAILURE_LOG = new RateLimitedLog(log, 1000);

    private final Gb32960Server.Dialect dialect;
    private final SessionManager sessions;
    private final Gb32960Listener listener;
    private final BiPredicate<String, GbFrame> loginFilter;
    private final boolean requireLogin;
    private final Clock beijingClock;

    Gb32960ServerHandler(Gb32960Server.Dialect dialect, SessionManager sessions, Gb32960Listener listener,
                         BiPredicate<String, GbFrame> loginFilter, boolean requireLogin, Clock beijingClock) {
        this.dialect = dialect;
        this.sessions = sessions;
        this.listener = listener;
        this.loginFilter = loginFilter;
        this.requireLogin = requireLogin;
        this.beijingClock = beijingClock;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, GbFrame frame) {
        Session session = SessionManager.get(ctx.channel());
        if (frame.command == dialect.login) {
            onLogin(ctx, frame);
            return;
        }
        if (session == null) {
            if (requireLogin && !dialect.allowedWithoutLogin(frame.command)) {
                // 没登入就发数据：VIN 是终端自己报的，不能直接信；需要应答的回错误，其他的丢掉
                log.warn("{} {} 未登入，拒绝处理 {}", ctx.channel(), frame.vin, frame);
                if (dialect.hasResponseFlag() && needsReply(frame)) {
                    ctx.writeAndFlush(frame.reply(GbFrame.ERROR));
                }
                return;
            }
        } else if (!session.getDeviceId().equals(frame.vin)) {
            log.warn("{} 登入的是 {}，却发来 {} 的数据，丢弃", ctx.channel(), session.getDeviceId(), frame.vin);
            return;
        } else {
            session.touch();
        }
        handle(ctx, session, frame);
    }

    private void onLogin(ChannelHandlerContext ctx, GbFrame frame) {
        if (!loginFilter.test(frame.vin, frame)) {
            log.warn("{} 车辆 {} 登入被拒绝", ctx.channel(), frame.vin);
            sessions.authResult(dialect.protocol, ctx.channel(), frame.vin, "登入", false, "车辆不允许接入");
            if (dialect.hasResponseFlag()) {
                ctx.writeAndFlush(frame.reply(GbFrame.ERROR));
            }
            return;
        }
        sessions.authResult(dialect.protocol, ctx.channel(), frame.vin, "登入", true, null);
        Session session = sessions.register(frame.vin, dialect.protocol, ctx.channel());
        handle(ctx, session, frame);
    }

    private void handle(ChannelHandlerContext ctx, Session session, GbFrame frame) {
        CompletionStage<Void> result;
        try {
            result = listener.onFrame(session, frame);
        } catch (RuntimeException e) {
            // 业务代码的 bug 不能让车辆掉线：当作处理失败，不回应答
            FAILURE_LOG.warn("业务处理抛出异常，不回应答", ctx.channel() + " " + frame, e);
            return;
        }
        if (result == null) {
            FAILURE_LOG.warn("业务处理返回了 null，按处理失败对待", ctx.channel() + " " + frame, null);
            return;
        }
        result.whenComplete((v, e) -> {
            if (e != null) {
                FAILURE_LOG.warn("处理失败，不回应答，等终端重发", ctx.channel() + " " + frame, e);
                return;
            }
            boolean reply = needsReply(frame);
            if (reply) {
                if (frame.command == dialect.timeSync) {
                    ctx.writeAndFlush(timeSyncReply(frame));
                } else {
                    ctx.writeAndFlush(frame.reply(GbFrame.OK));
                }
            }
            // 登出之后要重新登入才能再发数据（GB 17691 帧头的标准不回登出应答，处理成功就结束会话）
            if (frame.command == dialect.logout && session != null && (reply || !dialect.hasResponseFlag())) {
                sessions.unregister(ctx.channel());
            }
        });
    }

    /**
     * 校时应答带平台当前时间（北京时间）：GB/T 32960 帧头应答标志填成功，GB 17691 帧头带回终端的软件版本号
     */
    private GbFrame timeSyncReply(GbFrame frame) {
        byte[] now = Gb32960.TimeSync.reply(LocalDateTime.now(beijingClock).withNano(0));
        return dialect.hasResponseFlag()
                ? new GbFrame(frame.command, GbFrame.OK, frame.vin, GbFrame.PLAIN, now)
                : GbFrame.gb17691(frame.command, frame.vin, frame.version, GbFrame.PLAIN, now);
    }

    /**
     * GB/T 32960 帧头：终端发的命令（应答标志 0xFE）里的登入、登出、心跳、校时要应答，实时、补发信息不应答。
     * GB 17691 帧头（HJ 1239 / HJ 1322）没有应答标志，只回校时
     */
    private boolean needsReply(GbFrame frame) {
        if (!dialect.hasResponseFlag()) {
            return frame.command == dialect.timeSync;
        }
        if (!frame.isRequest()) {
            return false;
        }
        int c = frame.command;
        return c == dialect.login || c == dialect.logout || c == dialect.timeSync || (dialect.heartbeat >= 0 && c == dialect.heartbeat);
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        sessions.connected(dialect.protocol, ctx.channel());
        ctx.fireChannelActive();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        sessions.disconnected(dialect.protocol, ctx.channel());
        ctx.fireChannelInactive();
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
        if (evt instanceof IdleStateEvent) {
            log.info("{} 长时间没有收到数据，判定离线", ctx.channel());
            SessionManager.closeReason(ctx.channel(), "心跳超时");
            ctx.close();
            return;
        }
        ctx.fireUserEventTriggered(evt);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.info("{} 连接异常，关闭：{}", ctx.channel(), cause.toString());
        SessionManager.closeReason(ctx.channel(), "连接异常：" + cause.getMessage());
        ctx.close();
    }
}
