package io.github.xiaowuiot.protocol.adas;

import io.github.xiaowuiot.protocol.codec.proxy.RealAddress;

import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.AlarmAttachmentInfo;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileChunk;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileInfo;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileItem;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.Range;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.UploadResult;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * 一条附件连接的处理。每条连接一个实例，状态都在实例里。
 * <p>
 * 完整性靠"按偏移量拼装 + 完成时检查缺口"保证：数据帧带着偏移量，收到 0x1212 时
 * 把收到的区间排序，找出没覆盖到的部分，通过 0x9212 告诉终端补传哪几段。
 * 不能只比较"收到的总字节数等于文件大小"：重复的数据帧会让总数凑够，中间却缺了一段。
 */
class AttachmentServerHandler extends SimpleChannelInboundHandler<Object> {

    private static final Logger log = LoggerFactory.getLogger(AttachmentServerHandler.class);

    /**
     * 0x9212 里补传数据包数量是 1 个字节
     */
    private static final int MAX_RANGES = 255;

    /**
     * 一条连接同时在拼的文件数：终端是一个一个文件传的，同时有很多个说明不对劲
     */
    private static final int MAX_FILES_IN_PROGRESS = 2;

    private final AttachmentListener listener;
    private final AsyncAttachmentListener asyncListener;
    private final long maxFileSize;
    private final java.util.concurrent.atomic.AtomicLong inFlight;
    private final long maxInFlight;
    private final Map<String, FileState> files = new HashMap<>();
    private final Set<String> done = new HashSet<>();
    private AlarmAttachmentInfo info;
    private int serialNo;

    AttachmentServerHandler(AttachmentListener listener, long maxFileSize, java.util.concurrent.atomic.AtomicLong inFlight,
                            long maxInFlight) {
        this(listener, null, maxFileSize, inFlight, maxInFlight);
    }

    /**
     * 两个回调只用一个：异步回调不为 null 时走"先存储、后回完成"
     */
    AttachmentServerHandler(AttachmentListener listener, AsyncAttachmentListener asyncListener, long maxFileSize,
                            java.util.concurrent.atomic.AtomicLong inFlight, long maxInFlight) {
        this.listener = listener;
        this.asyncListener = asyncListener;
        this.maxFileSize = maxFileSize;
        this.inFlight = inFlight;
        this.maxInFlight = maxInFlight;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof FileChunk) {
            onChunk(ctx, (FileChunk) msg);
            return;
        }
        if (!(msg instanceof Jt808Message)) {
            return;
        }
        Jt808Message m = (Jt808Message) msg;
        switch (m.getMsgId()) {
            case ActiveSafetyExtension.ALARM_ATTACHMENT_INFO:
                info = m.getBody();
                log.info("{} 报警附件信息：报警编号 {}，{} 个附件 {}", RealAddress.of(ctx.channel()), info.alarmNo,
                        info.files.size(), info.files);
                reply(ctx, m.getHeader(), GeneralResponse.SUCCESS);
                break;
            case ActiveSafetyExtension.FILE_INFO: {
                FileInfo f = m.getBody();
                String reason = reject(f);
                if (reason != null) {
                    log.warn("{} 拒绝文件 {}：{}", RealAddress.of(ctx.channel()), f, reason);
                    reply(ctx, m.getHeader(), GeneralResponse.FAILURE);
                    break;
                }
                // 同名文件再发一次 0x1211，说明终端要从头重传，以前收到的作废
                release(files.put(f.name, new FileState(f)));
                reply(ctx, m.getHeader(), GeneralResponse.SUCCESS);
                break;
            }
            case ActiveSafetyExtension.FILE_UPLOAD_COMPLETE:
                onComplete(ctx, m.getHeader(), m.getBody());
                break;
            case MessageId.HEARTBEAT:
                reply(ctx, m.getHeader(), GeneralResponse.SUCCESS);
                break;
            default:
                reply(ctx, m.getHeader(), GeneralResponse.UNSUPPORTED);
        }
    }

    /**
     * 0x1211 能不能收：附件端口不鉴权，文件大小又是终端自己报的，按这个直接分配内存的话几条报文就能把服务器撑爆。
     * 只收 0x1210 里列出的文件、大小要和列表一致；一条连接同时只拼两个文件；所有连接加起来有总量上限
     */
    private String reject(FileInfo f) {
        if (info == null) {
            return "没有先发 0x1210";
        }
        if (f.size < 0 || f.size > maxFileSize) {
            return "大小 " + f.size + " 不在 0~" + maxFileSize + " 之间";
        }
        FileItem listed = null;
        for (FileItem item : info.files) {
            if (item.name.equals(f.name)) {
                listed = item;
            }
        }
        if (listed == null) {
            return "不在 0x1210 的附件列表里";
        }
        if (listed.size != f.size) {
            return "大小和附件列表里的 " + listed.size + " 不一致";
        }
        if (!files.containsKey(f.name) && files.size() >= MAX_FILES_IN_PROGRESS) {
            return "同时在传的文件超过 " + MAX_FILES_IN_PROGRESS + " 个";
        }
        FileState old = files.get(f.name);
        long need = f.size - (old == null ? 0 : old.info.size);
        if (inFlight.addAndGet(need) > maxInFlight) {
            inFlight.addAndGet(-need);
            return "服务器正在接收的附件太多，稍后重传";
        }
        if (old != null) {
            // 预留的字节已经按新旧差值算过了，旧的不再单独释放
            old.released = true;
        }
        return null;
    }

    private void release(FileState s) {
        if (s != null && !s.released) {
            s.released = true;
            inFlight.addAndGet(-s.info.size);
        }
    }

    private void onChunk(ChannelHandlerContext ctx, FileChunk c) {
        if (c.data.length == 0) {
            return;
        }
        FileState s = files.get(c.name);
        if (s == null) {
            log.warn("{} 收到未登记文件的数据 {}，丢弃", RealAddress.of(ctx.channel()), c);
            return;
        }
        if (c.offset + c.data.length > s.info.size) {
            log.warn("{} 数据超出文件大小 {}：{}，丢弃", RealAddress.of(ctx.channel()), s.info.size, c);
            return;
        }
        if (c.offset < 0) {
            return;
        }
        if (s.storing) {
            // 正在交给平台存储，内容不能再变
            log.warn("{} 文件 {} 正在存储，丢弃数据 {}", RealAddress.of(ctx.channel()), c.name, c);
            return;
        }
        System.arraycopy(c.data, 0, s.data, (int) c.offset, c.data.length);
        s.received.add(new long[]{c.offset, c.offset + c.data.length});
        if (s.received.size() > 4096) {
            // 重复的数据帧会让区间列表一直变长，定期合并
            s.merge();
        }
    }

    private void onComplete(ChannelHandlerContext ctx, Jt808Header req, FileInfo f) {
        FileState s = files.get(f.name);
        if (s == null) {
            reply(ctx, req, GeneralResponse.FAILURE);
            return;
        }
        if (s.storing) {
            // 终端等不到 0x9212 又发了一次 0x1212：存储完成后会统一应答，这里不重复交给平台
            log.info("{} 文件 {} 正在存储，忽略重复的上传完成", RealAddress.of(ctx.channel()), f.name);
            return;
        }
        List<Range> missing = s.missing();
        if (!missing.isEmpty()) {
            log.warn("{} 文件 {} 缺 {} 段，要求补传 {}", RealAddress.of(ctx.channel()), f.name, missing.size(), missing);
            send(ctx, req, ActiveSafetyExtension.FILE_UPLOAD_RESULT,
                    new UploadResult(f.name, f.type, UploadResult.RESEND,
                            missing.size() > MAX_RANGES ? missing.subList(0, MAX_RANGES) : missing));
            return;
        }
        if (asyncListener != null) {
            storeAsync(ctx, req, s);
            return;
        }
        send(ctx, req, ActiveSafetyExtension.FILE_UPLOAD_RESULT,
                new UploadResult(f.name, f.type, UploadResult.COMPLETE, new ArrayList<>()));
        release(files.remove(f.name));
        done.add(f.name);
        log.info("{} 文件 {} 收齐，{} 字节", RealAddress.of(ctx.channel()), f.name, s.data.length);
        listener.onFile(info, s.info, s.data);
        boolean all = true;
        for (FileItem item : info.files) {
            all &= done.contains(item.name);
        }
        if (all) {
            log.info("{} 报警 {} 的 {} 个附件全部收齐", RealAddress.of(ctx.channel()), info.alarmNo, info.files.size());
            listener.onAllFiles(info);
        }
    }

    /**
     * 收齐的文件交给平台存储，存好了才回 0x9212 完成。存储失败回 0x9212 补传整个文件：
     * 终端的文件还没删，从头再传一遍；平台这边内存里的数据保留到再次存储成功或连接断开
     */
    private void storeAsync(ChannelHandlerContext ctx, Jt808Header req, FileState s) {
        AlarmAttachmentInfo alarm = info;
        s.storing = true;
        log.info("{} 文件 {} 收齐，{} 字节，交给平台存储", RealAddress.of(ctx.channel()), s.info.name, s.data.length);
        CompletionStage<Void> stage;
        try {
            stage = asyncListener.onFile(alarm, s.info, s.data);
        } catch (RuntimeException e) {
            stage = failed(e);
        }
        if (stage == null) {
            stage = failed(new IllegalStateException("AsyncAttachmentListener.onFile 返回了 null"));
        }
        stage.whenComplete((v, e) -> {
            Runnable r = () -> afterStore(ctx, req, alarm, s, e);
            if (ctx.executor().inEventLoop()) {
                r.run();
            } else {
                ctx.executor().execute(r);
            }
        });
    }

    private void afterStore(ChannelHandlerContext ctx, Jt808Header req, AlarmAttachmentInfo alarm, FileState s, Throwable e) {
        s.storing = false;
        String name = s.info.name;
        boolean current = files.get(name) == s;
        if (e == null) {
            if (current) {
                files.remove(name);
            }
            release(s);
            done.add(name);
            log.info("{} 文件 {} 存储完成", RealAddress.of(ctx.channel()), name);
            if (ctx.channel().isActive()) {
                send(ctx, req, ActiveSafetyExtension.FILE_UPLOAD_RESULT,
                        new UploadResult(name, s.info.type, UploadResult.COMPLETE, new ArrayList<>()));
            }
            boolean all = true;
            for (FileItem item : alarm.files) {
                all &= done.contains(item.name);
            }
            if (all) {
                log.info("{} 报警 {} 的 {} 个附件全部存储完成", RealAddress.of(ctx.channel()), alarm.alarmNo, alarm.files.size());
                asyncListener.onAllFiles(alarm);
            }
            return;
        }
        if (!current || !ctx.channel().isActive()) {
            // 连接断了（或者终端已经用新的 0x1211 从头重传）：终端下次连上来会重新上传
            log.warn("{} 文件 {} 存储失败，连接已断开或文件已重传：{}", RealAddress.of(ctx.channel()), name, e.toString());
            release(s);
            return;
        }
        log.warn("{} 文件 {} 存储失败，要求终端重传整个文件：{}", RealAddress.of(ctx.channel()), name, e.toString());
        s.received.clear();
        List<Range> all = new ArrayList<>();
        all.add(new Range(0, s.info.size));
        send(ctx, req, ActiveSafetyExtension.FILE_UPLOAD_RESULT, new UploadResult(name, s.info.type, UploadResult.RESEND, all));
    }

    private static CompletionStage<Void> failed(Throwable e) {
        CompletableFuture<Void> f = new CompletableFuture<>();
        f.completeExceptionally(e);
        return f;
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (!files.isEmpty()) {
            log.warn("{} 连接断开，{} 个文件没传完：{}", RealAddress.of(ctx.channel()), files.size(), files.keySet());
        }
        files.values().forEach(this::release);
        files.clear();
        ctx.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.warn("{} 附件连接异常，关闭：{}", RealAddress.of(ctx.channel()), cause.toString());
        ctx.close();
    }

    private void reply(ChannelHandlerContext ctx, Jt808Header req, int result) {
        send(ctx, req, MessageId.PLATFORM_GENERAL_RESPONSE, new GeneralResponse(req.getSerialNo(), req.getMsgId(), result));
    }

    private void send(ChannelHandlerContext ctx, Jt808Header req, int msgId, Object body) {
        Jt808Header h = Jt808Header.to(req, msgId, serialNo++ & 0xFFFF);
        ctx.writeAndFlush(new Jt808Message(h, body));
    }

    private static final class FileState {
        final FileInfo info;
        final byte[] data;
        List<long[]> received = new ArrayList<>();
        boolean released;
        /** 已交给异步回调存储、还没有结果 */
        boolean storing;

        FileState(FileInfo info) {
            this.info = info;
            this.data = new byte[(int) info.size];
        }

        /**
         * 收到的区间排序后从头扫一遍，没覆盖到的就是缺口。区间可以重叠（补传、重发都会造成重叠）
         */
        void merge() {
            received.sort((a, b) -> Long.compare(a[0], b[0]));
            List<long[]> merged = new ArrayList<>();
            for (long[] r : received) {
                long[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
                if (last != null && r[0] <= last[1]) {
                    last[1] = Math.max(last[1], r[1]);
                } else {
                    merged.add(new long[]{r[0], r[1]});
                }
            }
            received = merged;
        }

        List<Range> missing() {
            received.sort((a, b) -> Long.compare(a[0], b[0]));
            List<Range> gaps = new ArrayList<>();
            long covered = 0;
            for (long[] r : received) {
                if (r[0] > covered) {
                    gaps.add(new Range(covered, r[0] - covered));
                }
                covered = Math.max(covered, r[1]);
            }
            if (covered < info.size) {
                gaps.add(new Range(covered, info.size - covered));
            }
            return gaps;
        }
    }
}
