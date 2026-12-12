package io.github.xiaowuiot.protocol.hj212.server;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 上位机（平台）向现场机下发命令。交互流程：
 * <pre>
 * 上位机 ── 请求（QN=新生成，Flag 要求应答）──────▶ 现场机
 * 上位机 ◀── 9011 请求应答（QnRtn，QN 原样带回）── 现场机     1 准备执行；2~9 拒绝及原因
 * 上位机 ◀── 数据（CN 和请求一样）────────────────── 现场机     有数据返回的命令才有，可能有多条
 * 上位机 ◀── 9012 执行结果（ExeRtn，QN 原样带回）── 现场机     1 成功；100 没有数据……
 * </pre>
 * 9011、9012 和单条参数响应（1011、1061、1063、3017~3019）沿用请求的 QN；两版附录 C 里历史数据、日志、状态这类回包
 * 每条都是新 QN（2017 C.20~C.23、C.47~C.50，2025 C.24~C.26、C.48、C.50、C.55~C.58），要按设备、命令和时间段归属，
 * 规则见 {@link #onPacket(Hj212Packet)}。
 * <p>
 * 超时时间内没收到 9011 就重发（同一个 QN），重发次数用完才算失败：超时时间和重发次数就是 1000 命令设置给现场机的那两个值，
 * 双方要一致，默认按表 1 的 GPRS / 4G 取 10 秒、3 次。收到 9011 之后按执行超时等回包，每收到一包都重新计时。
 */
public class Hj212CommandSender {

    private static final Logger log = LoggerFactory.getLogger(Hj212CommandSender.class);
    private static final DateTimeFormatter QN = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final DateTimeFormatter SYSTEM_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ZoneOffset GMT8 = ZoneOffset.ofHours(8);

    /**
     * 会话里记下设备上报时用的 ST 和 PW，下发命令时照着用
     */
    public static final String ATTR_ST = "hj212.st";
    public static final String ATTR_PW = "hj212.pw";
    public static final String ATTR_VERSION = "hj212.version";
    /**
     * 2025 版：最近一次解开这台设备加密报文用的密钥，只供诊断查看。
     * 平台下发要加密的命令时不用它，用 {@link Hj212Codecs.KeyLookup#currentKey(String)}
     */
    public static final String ATTR_KEY = "hj212.key";

    /**
     * 新 QN 回包怎么归属到请求
     */
    public enum AttributionPolicy {
        /**
         * 默认：请求带时间段的，回包 DataTime 必须落在段内。误归属会让实时数据被当成提取数据、不触发报警，
         * 漏归属只是少一个 requested 标记、数据照样入库，所以宁可漏
         */
        STRICT,
        /**
         * DataTime 不在段内、但只有一个候选请求时也归属，包上记 {@code DATATIME_OUT_OF_RANGE}（2025 C.60 示例就是这样）
         */
        LENIENT
    }

    public static final class Result {
        public final String qn;
        public volatile int qnRtn;
        public volatile Integer exeRtn;
        public final List<Hj212Packet> data = Collections.synchronizedList(new ArrayList<>());
        public volatile int sendTimes;
        /**
         * 通知类命令（比如 2012 停止上传实时数据）：现场机回 9013 通知应答，没有 9011 / 9012
         */
        public volatile boolean notified;

        Result(String qn) {
            this.qn = qn;
        }

        public boolean isSuccess() {
            if (notified) {
                return true;
            }
            return qnRtn == Hj212Commands.QN_READY && exeRtn != null && exeRtn == Hj212Commands.EXE_SUCCESS;
        }

        @Override
        public String toString() {
            if (notified) {
                return "Result{QN=" + qn + ", 通知应答, 发送 " + sendTimes + " 次}";
            }
            return "Result{QN=" + qn + ", QnRtn=" + qnRtn + "(" + Hj212Commands.qnRtnName(qnRtn) + "), ExeRtn="
                    + (exeRtn == null ? "-" : exeRtn + "(" + Hj212Commands.exeRtnName(exeRtn) + ")") + ", 数据 "
                    + data.size() + " 条, 发送 " + sendTimes + " 次}";
        }
    }

    static final class Pending {
        final Hj212Packet request;
        final Channel channel;
        final Result result;
        final CompletableFuture<Result> future = new CompletableFuture<>();
        final int execTimeoutSeconds;
        final int overTimeSeconds;
        final int reCount;
        /** 请求带的时间段，按 14 位补齐；不带时间段为 null */
        final String begin;
        final String end;
        volatile boolean ready;
        volatile ScheduledFuture<?> retry;
        volatile ScheduledFuture<?> exec;

        Pending(Hj212Packet request, Channel channel, int execTimeoutSeconds, int overTimeSeconds, int reCount) {
            this.request = request;
            this.channel = channel;
            this.result = new Result(request.getQn());
            this.execTimeoutSeconds = execTimeoutSeconds;
            this.overTimeSeconds = overTimeSeconds;
            this.reCount = reCount;
            String b = request.getParam("BeginTime");
            String e = request.getParam("EndTime");
            this.begin = b != null && e != null ? pad(b) : null;
            this.end = b != null && e != null ? pad(e) : null;
        }

        boolean hasRange() {
            return begin != null;
        }

        boolean inRange(Hj212Packet p) {
            String t = p.getParam("DataTime");
            if (t == null) {
                return false;
            }
            String dt = pad(t);
            return dt.compareTo(begin) >= 0 && dt.compareTo(end) <= 0;
        }
    }

    /**
     * 不带时间段的请求，用新 QN 回包时只认这几类：参数、信息类的单次响应（3015 只在 2017 版是请求）
     */
    private static final Set<String> NEW_QN_WITHOUT_RANGE = new HashSet<>(Arrays.asList(
            Hj212Commands.GET_TIME, Hj212Commands.GET_RTD_INTERVAL, Hj212Commands.GET_MIN_INTERVAL,
            Hj212Commands.GET_SAMPLE_PERIOD, Hj212Commands.GET_SAMPLE_OUT_TIME, Hj212Commands.GET_SN,
            Hj212Commands.GET_INFO));

    private final SessionManager sessions;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final AtomicLong lastQn = new AtomicLong();
    private final Map<String, int[]> deviceRetry = new ConcurrentHashMap<>();
    private volatile int overTimeSeconds = 10;
    private volatile int reCount = 3;
    private volatile Hj212Codecs.KeyLookup keys;
    private volatile Hj212KeyEvents keyEvents;
    private volatile AttributionPolicy attributionPolicy = AttributionPolicy.STRICT;
    private volatile Supplier<String> qnGenerator;
    private volatile Supplier<LocalDateTime> clock = () -> LocalDateTime.now(GMT8);

    public Hj212CommandSender(SessionManager sessions) {
        this.sessions = sessions;
    }

    /**
     * 2025 版下发要加密的命令（1014）时用的密钥来源，取 {@link Hj212Codecs.KeyLookup#currentKey(String)}
     */
    public void setKeys(Hj212Codecs.KeyLookup keys) {
        this.keys = keys;
    }

    /**
     * 1014 设置新密钥执行成功后回调
     */
    public void setKeyEvents(Hj212KeyEvents keyEvents) {
        this.keyEvents = keyEvents;
    }

    /**
     * 平台等 9011 的超时和重发次数，所有设备的默认值（标准表 1：GPRS、4G 等 10 秒 3 次，ADSL 5 秒，NB-IoT 30 秒 5 次）。
     * 单台设备用 {@link #setRetry(String, int, int)}
     */
    public void setRetry(int overTimeSeconds, int reCount) {
        this.overTimeSeconds = overTimeSeconds;
        this.reCount = reCount;
    }

    /**
     * 单台设备的超时和重发次数（不同网络的设备混接时）。下发 1000 执行成功后会自动按设置的值更新
     */
    public void setRetry(String mn, int overTimeSeconds, int reCount) {
        deviceRetry.put(mn, new int[]{overTimeSeconds, reCount});
    }

    public void setAttributionPolicy(AttributionPolicy policy) {
        this.attributionPolicy = policy;
    }

    /**
     * QN 生成规则，默认严格递增的毫秒时间戳（东八区）。对话回放测试可以注入原文里的 QN
     */
    public void setQnGenerator(Supplier<String> qnGenerator) {
        this.qnGenerator = qnGenerator;
    }

    /**
     * 时钟，校时（1012）下发的时间从这里取，默认东八区系统时间
     */
    public void setClock(Supplier<LocalDateTime> clock) {
        this.clock = clock;
    }

    LocalDateTime now() {
        return clock.get();
    }

    /**
     * 下发命令。
     *
     * @param params         CP 里的参数，比如 SystemTime、BeginTime、PolId
     * @param timeoutSeconds 收到 9011 之后，多久没收到回包就判失败（每收到一包重新计时）
     * @return 参数里带分隔符、控制字符时不发，future 以 IllegalArgumentException 失败
     */
    public CompletableFuture<Result> send(String mn, String cn, Map<String, String> params, int timeoutSeconds) {
        Hj212Request req;
        try {
            req = Hj212Request.of(mn, cn).params(params);
        } catch (IllegalArgumentException e) {
            return failed(e);
        }
        return send(req.execTimeoutSeconds(timeoutSeconds));
    }

    /**
     * 下发命令，ST、QN、Flag 是否要求应答、执行超时、加密方式都可以指定
     */
    public CompletableFuture<Result> send(Hj212Request req) {
        Session session;
        if (req.channel() != null) {
            session = SessionManager.get(req.channel());
            if (session == null || !session.isActive() || !session.getDeviceId().equals(req.mn())) {
                return failed(new IllegalStateException("设备 " + req.mn() + " 不在指定的连接上，或者连接已断开"));
            }
        } else {
            session = sessions.get(req.mn());
        }
        if (session == null || !session.isActive()) {
            return failed(new IllegalStateException("设备 " + req.mn() + " 不在线"));
        }
        String st = req.st() != null ? req.st() : session.getAttribute(ATTR_ST);
        String pw = session.getAttribute(ATTR_PW);
        Integer version = session.getAttribute(ATTR_VERSION);
        // 按现场机的版本组包：给 2005 版的数采仪发 2017 版的版本号，它可能不认
        Hj212Packet p = new Hj212Packet().setQn(req.qn() != null ? req.qn() : nextQn()).setSt(st != null ? st : "32")
                .setCn(req.cn()).setPw(pw).setMn(req.mn())
                .setFlag((version != null ? version : Hj212Packet.VERSION_2017) << 2 | (req.needAck() ? Hj212Packet.FLAG_NEED_ACK : 0));
        req.params().forEach(p::putParam);
        return dispatch(p, session.getChannel(), req);
    }

    /**
     * 加密、登记、发出
     */
    CompletableFuture<Result> dispatch(Hj212Packet p, Channel channel, Hj212Request req) {
        String mn = p.getMn();
        String newSk = p.getParam("NewSK");
        if (Hj212Commands.SECRET_KEY.equals(p.getCn()) && newSk != null && !isValidKey(newSk)) {
            // 表 5：NewSK 是 C16（0~9、a~z、A~Z）。格式不对的密钥现场机设不上，平台这边换上了反而解不开数据
            return failed(new IllegalArgumentException("NewSK 要 16 位 0~9、a~z、A~Z"));
        }
        boolean encrypt;
        switch (req.encryption()) {
            case NEVER:
                encrypt = false;
                break;
            case ALWAYS:
                encrypt = true;
                break;
            default:
                // 6.4.4：平台下发的命令里只有 1014 要加密（用旧密钥，附录 C.8），2xxx、3020 请求不加密
                encrypt = Hj212Crypto.mustEncrypt(p.getCn(), Hj212Crypto.Direction.DOWNLINK, p.version());
        }
        if (encrypt) {
            // 密钥从登记处取，不从最近一条报文取：设备的心跳、9011 都是明文，不能因此把 1014 明文发出去
            Hj212Codecs.KeyLookup k = keys;
            byte[] cipherKey = k == null ? null : k.currentKey(mn);
            if (cipherKey == null) {
                return failed(new IllegalStateException("设备 " + mn + " 没有登记通信密钥，" + p.getCn() + " 不能明文下发"));
            }
            p.encryptWith(cipherKey);
        }
        int[] retry = deviceRetry.get(mn);
        Pending pd = new Pending(p, channel, req.execTimeoutSeconds(),
                retry != null ? retry[0] : overTimeSeconds, retry != null ? retry[1] : reCount);
        String key = key(mn, p.getQn());
        pending.put(key, pd);
        pd.future.whenComplete((r, e) -> {
            pending.remove(key, pd);
            cancel(pd.retry);
            cancel(pd.exec);
        });
        if (!req.needAck()) {
            // 不要求应答：现场机不回 9011，发出去就算完成
            pd.result.sendTimes = 1;
            channel.writeAndFlush(p);
            pd.future.complete(pd.result);
            return pd.future;
        }
        transmit(pd);
        return pd.future;
    }

    private void transmit(Pending pd) {
        if (pd.future.isDone() || pd.ready) {
            return;
        }
        if (pd.result.sendTimes > pd.reCount) {
            pd.future.completeExceptionally(new TimeoutException("重发 " + pd.reCount + " 次仍没有收到请求应答 9011"));
            return;
        }
        if (pd.result.sendTimes > 0) {
            log.info("{} 没有收到 {} 的请求应答，第 {} 次重发（QN 不变）", pd.request.getMn(), pd.request.getCn(), pd.result.sendTimes);
            if (Hj212Commands.SET_TIME.equals(pd.request.getCn())) {
                // 校时命令重发时要换成当前时间：原样重发的话，现场机会被设成几秒之前的时间
                pd.request.putParam("SystemTime", now().format(SYSTEM_TIME));
            }
        }
        pd.result.sendTimes++;
        pd.channel.writeAndFlush(pd.request);
        pd.retry = pd.channel.eventLoop().schedule(() -> transmit(pd), pd.overTimeSeconds, TimeUnit.SECONDS);
    }

    /**
     * 执行超时从最近一次收到 9011 或者回包起算（6.2.2：收到请求应答或一个分包后规定时间内没有返回数据或执行结果才算超时）
     */
    private void touchExec(Pending pd) {
        cancel(pd.exec);
        if (pd.future.isDone()) {
            return;
        }
        pd.exec = pd.channel.eventLoop().schedule(() -> pd.future.completeExceptionally(
                new TimeoutException(pd.execTimeoutSeconds + " 秒没有收到回包或执行结果 9012")), pd.execTimeoutSeconds, TimeUnit.SECONDS);
    }

    /**
     * 现场机发来的包，如果是某个请求的回复（9011 / 9012 / 9013 或者返回的数据），在这里处理。归属规则（命中即停）：
     * <ol>
     *     <li>MN + QN 和进行中的请求一样</li>
     *     <li>9011~9015 交互命令只按 QN 归属（2017 C.43 的 9011 印错了 QN，就归不上）</li>
     *     <li>候选：同 MN、同 CN、已回 9011、还没结束、会返回数据的请求</li>
     *     <li>请求带 BeginTime / EndTime：回包的 DataTime 要落在段内（两端都含）。提取用电历史期间同 CN 的实时上传
     *     （2025 C.39）就不会被吸走</li>
     *     <li>请求不带时间段：只认 1011、1061、1063、3017、3018、3019、3020（2017 版还有 3015）。
     *     取实时数据（2011、2021）之后的周期上传不归属</li>
     *     <li>多个候选取 QN 最新的</li>
     *     <li>{@link AttributionPolicy#LENIENT}：DataTime 不在段内但候选只有一个，也归属并记异常</li>
     * </ol>
     * 全版本适用。归属上的数据进 {@link Result#data}，执行超时重新计时。
     *
     * @return true 表示是请求的回复
     */
    public boolean onPacket(Hj212Packet p) {
        return onPacket(p, null);
    }

    /**
     * 同 {@link #onPacket(Hj212Packet)}，另外要求回包来自请求发出的那条连接。
     * 同一个 MN 可能有多条连接（或者有人知道 MN 和密码另开一条），QN 又是可以猜的时间戳：
     * 不看连接的话，别的连接发一条 9011 / 9012 就能替现场机"确认"命令，激活时还能把新 MN 的执行结果抢走
     *
     * @param from 报文来自哪条连接，null 表示不检查
     */
    public boolean onPacket(Hj212Packet p, Channel from) {
        if (p.getCn() == null || p.getMn() == null) {
            return false;
        }
        Pending pd = pending.get(key(p.getMn(), p.getQn()));
        if (pd != null && from != null && pd.channel != from) {
            pd = null;
        }
        if (pd == null) {
            pd = attribute(p, from);
        }
        if (pd == null) {
            return false;
        }
        switch (p.getCn()) {
            case Hj212Commands.REQUEST_ACK: {
                int rtn = parseInt(p.getParam("QnRtn"));
                pd.result.qnRtn = rtn;
                pd.ready = true;
                cancel(pd.retry);
                if (rtn != Hj212Commands.QN_READY) {
                    // 请求被拒绝，后面不会有执行结果
                    pd.future.complete(pd.result);
                } else {
                    touchExec(pd);
                }
                break;
            }
            case Hj212Commands.EXEC_RESULT:
                pd.result.exeRtn = parseInt(p.getParam("ExeRtn"));
                onExecuted(pd, p);
                pd.future.complete(pd.result);
                break;
            case Hj212Commands.NOTIFY_ACK:
                pd.result.notified = true;
                pd.future.complete(pd.result);
                break;
            default:
                pd.result.data.add(p);
                if (pd.ready) {
                    touchExec(pd);
                }
        }
        return true;
    }

    /**
     * 执行成功后的连带处理：改密码、设置重发参数、换密钥
     */
    private void onExecuted(Pending pd, Hj212Packet p) {
        if (!pd.result.isSuccess()) {
            return;
        }
        String cn = pd.request.getCn();
        String mn = pd.request.getMn();
        if (Hj212Commands.SET_PASSWORD.equals(cn)) {
            // 改密码成功：马上换成新密码，否则紧接着下发的命令还带着旧密码，现场机回"PW 错误"
            Session s = sessions.get(p.getMn());
            if (s != null) {
                s.setAttribute(ATTR_PW, pd.request.getParam("NewPW"));
            }
        }
        if (Hj212Commands.SET_TIMEOUT.equals(cn)) {
            // 1000 设置成功：平台这边等 9011 的超时、重发次数和现场机保持一致
            int over = parseInt(pd.request.getParam("OverTime"));
            int re = parseInt(pd.request.getParam("ReCount"));
            if (over > 0 && over != Hj212Commands.QN_UNKNOWN && re >= 0 && re != Hj212Commands.QN_UNKNOWN) {
                setRetry(mn, over, re);
            }
        }
        Hj212KeyEvents ke = keyEvents;
        if (Hj212Commands.SECRET_KEY.equals(cn) && ke != null && pd.request.getParam("NewSK") != null) {
            try {
                ke.onKeyChanged(mn, pd.request.getParam("NewSK"), pd.request.getParam("SKCreateTime"));
            } catch (RuntimeException e) {
                log.warn("{} 新密钥回调失败", mn, e);
            }
        }
    }

    /**
     * 新 QN 的回包找请求，规则见 {@link #onPacket(Hj212Packet)}
     */
    private Pending attribute(Hj212Packet p, Channel from) {
        if (p.getCn().startsWith("90")) {
            return null;
        }
        List<Pending> candidates = new ArrayList<>();
        for (Pending pd : pending.values()) {
            if (pd.ready && !pd.future.isDone() && pd.request.getCn().equals(p.getCn()) && pd.request.getMn().equals(p.getMn())
                    && (from == null || pd.channel == from)) {
                Hj212Commands.Spec spec = Hj212Commands.spec(pd.request.getCn(), pd.request.version());
                if (spec == null || spec.replyStyle != Hj212Commands.ReplyStyle.NONE) {
                    candidates.add(pd);
                }
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        Pending found = null;
        for (Pending pd : candidates) {
            boolean ok = pd.hasRange() ? pd.inRange(p) : acceptsWithoutRange(pd.request);
            if (ok && (found == null || pd.request.getQn().compareTo(found.request.getQn()) > 0)) {
                found = pd;
            }
        }
        if (found == null && attributionPolicy == AttributionPolicy.LENIENT && candidates.size() == 1
                && candidates.get(0).hasRange()) {
            found = candidates.get(0);
            p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.DATATIME_OUT_OF_RANGE, -1,
                    p.getParam("DataTime") + " 不在 " + found.begin + "~" + found.end));
        }
        return found;
    }

    private static boolean acceptsWithoutRange(Hj212Packet request) {
        String cn = request.getCn();
        return NEW_QN_WITHOUT_RANGE.contains(cn)
                || Hj212Commands.OVER_LIMIT_SAMPLE.equals(cn) && request.version() < Hj212Packet.VERSION_2025;
    }

    public int pendingCount() {
        return pending.size();
    }

    // ===== 联网激活（2025 版 1001 / 1002） =====

    /**
     * 连接上记下"激活后应该用的 MN"：现场机回 9011 时 MN 从空变成这个值，身份检查放行。
     * 这条连接上已经有别的 MN 的会话时（设备重置后重新激活、上一次赋码失败），这个 MN 回的 9011 / 9012 也放行并换号
     */
    static final AttributeKey<String> EXPECTED_MN = AttributeKey.valueOf("hj212.expectedMn");

    /**
     * 连接上的会话是为赋码建的（现场机用新 MN 回 9011 时）：赋码没成功的话撤掉，记的是那个新 MN
     */
    static final AttributeKey<String> ACTIVATION_SESSION = AttributeKey.valueOf("hj212.activationSession");

    /**
     * 待激活表：按连接分组，组内按硬件序号（插入顺序即先后，最老的在前）。没激活的数采仪不进会话表（MN 都是空的，
     * 进了会互相顶掉）。组内的读写都锁这个组；收到 1001 时只动本连接的组，不用遍历全表
     */
    private final Map<Channel, java.util.LinkedHashMap<String, Hj212Activation>> activations = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger activationCount = new java.util.concurrent.atomic.AtomicInteger();
    private volatile int maxActivations = DEFAULT_MAX_ACTIVATIONS;
    private volatile Hj212ActivationHandler activationHandler;

    /**
     * 待激活表全表默认最多多少条
     */
    public static final int DEFAULT_MAX_ACTIVATIONS = 10_000;

    public void setActivationHandler(Hj212ActivationHandler handler) {
        this.activationHandler = handler;
    }

    public Hj212ActivationHandler getActivationHandler() {
        return activationHandler;
    }

    /**
     * 待激活表全表最多多少条（所有连接合计），满了新的硬件序号不再记（同一条连接上已有的照常更新）。
     * 1001 不校验密码，开很多连接各发几条就能把表撑大，所以全表也要有上限。0 或负数按默认值
     */
    public void setMaxActivations(int max) {
        this.maxActivations = max > 0 ? max : DEFAULT_MAX_ACTIVATIONS;
    }

    /**
     * 待激活表现在有多少条（含已断开、还没清掉的）
     */
    public int activationCount() {
        return activationCount.get();
    }

    /**
     * 收到 1001（MN 为空）：记进待激活表，同一条连接、同一个硬件序号重复发的更新原记录。
     * 1001 不校验密码，一条连接换着硬件序号一直发的话：每条连接只留最近几条，挤掉本连接最老的；全表满了不记新的。
     * 只动这条连接自己的组，不遍历全表（在 IO 线程上，每帧 1001 都会走到）
     *
     * @return false 表示全表满了没有记
     */
    boolean registerActivation(Hj212Activation a) {
        String key = String.valueOf(a.hardwareSn());
        boolean[] recorded = {true};
        activations.compute(a.channel(), (ch, group) -> {
            java.util.LinkedHashMap<String, Hj212Activation> g = group != null ? group : new java.util.LinkedHashMap<>();
            synchronized (g) {
                if (g.remove(key) == null) {
                    if (g.size() >= MAX_ACTIVATIONS_PER_CHANNEL) {
                        // 挤掉本连接最老的一条，总数不变
                        java.util.Iterator<Hj212Activation> it = g.values().iterator();
                        it.next();
                        it.remove();
                    } else if (activationCount.get() >= maxActivations) {
                        recorded[0] = false;
                        return g.isEmpty() ? null : g;
                    } else {
                        activationCount.incrementAndGet();
                    }
                }
                // 重新放进去：插入顺序就是先后
                g.put(key, a);
                return g;
            }
        });
        return recorded[0];
    }

    /**
     * 一条连接上最多留几条待激活记录。正常一条连接就是一台数采仪、一个硬件序号
     */
    static final int MAX_ACTIVATIONS_PER_CHANNEL = 4;

    /**
     * 连接断开：这条连接上的待激活记录清掉
     */
    void removeActivations(Channel channel) {
        java.util.LinkedHashMap<String, Hj212Activation> g = activations.remove(channel);
        if (g != null) {
            synchronized (g) {
                activationCount.addAndGet(-g.size());
                g.clear();
            }
        }
    }

    /**
     * 待激活的数采仪（已断开的不列）
     */
    public Collection<Hj212Activation> pendingActivations() {
        List<Hj212Activation> out = new ArrayList<>();
        for (java.util.LinkedHashMap<String, Hj212Activation> g : activations.values()) {
            synchronized (g) {
                for (Hj212Activation a : g.values()) {
                    if (a.isConnected()) {
                        out.add(a);
                    }
                }
            }
        }
        return out;
    }

    /**
     * 待激活表里这条连接、这个硬件序号现在的那条记录
     */
    private Hj212Activation findActivation(Channel channel, String hardwareSn) {
        java.util.LinkedHashMap<String, Hj212Activation> g = activations.get(channel);
        if (g == null) {
            return null;
        }
        synchronized (g) {
            return g.get(String.valueOf(hardwareSn));
        }
    }

    /**
     * 赋码成功：表里还是这一条的话删掉
     */
    private void removeActivation(Channel channel, Hj212Activation a) {
        String key = String.valueOf(a.hardwareSn());
        activations.computeIfPresent(channel, (ch, g) -> {
            synchronized (g) {
                if (g.get(key) == a) {
                    g.remove(key);
                    activationCount.decrementAndGet();
                }
                return g.isEmpty() ? null : g;
            }
        });
    }

    /**
     * 给待激活的数采仪分配入网编码：从它发 1001 的那条连接下发 1002（附录 C.3），ST、PW 用 1001 里的。
     * 现场机用新 MN 回 9011 时平台按新 MN 建会话；9012 执行成功后回调 {@link Hj212ActivationHandler#onActivated}，
     * 失败回调 {@link Hj212ActivationHandler#onActivationFailed}，数采仪留在待激活表里
     *
     * @param hardwareSn 1001 里的 i23005
     * @param newMn      分配的入网编码
     */
    public CompletableFuture<Result> activate(String hardwareSn, String newMn) {
        Hj212Activation a = null;
        for (Hj212Activation x : pendingActivations()) {
            if (hardwareSn.equals(x.hardwareSn()) && (a == null || x.receivedAt() >= a.receivedAt())) {
                a = x;
            }
        }
        if (a == null) {
            return failed(new IllegalStateException("硬件序号 " + hardwareSn + " 不在待激活表里，或者连接已断开"));
        }
        return activate(a, newMn);
    }

    /**
     * 给指定的那条待激活记录（{@link #pendingActivations()} 里取的）分配入网编码。
     * 同一个硬件序号可能出现在几条连接上（有一条是冒充的），业务层核对过远端地址后用这个方法，
     * 保证下发 1002 的就是核对过的那条连接
     *
     * @param activation 待激活记录
     * @param newMn      分配的入网编码
     */
    public CompletableFuture<Result> activate(Hj212Activation activation, String newMn) {
        // 同一条连接重发的 1001 会换成新记录，按连接 + 硬件序号取表里现在的那条
        Hj212Activation a = activation == null ? null : findActivation(activation.channel(), activation.hardwareSn());
        if (a == null || !a.isConnected()) {
            return failed(new IllegalStateException("这条记录不在待激活表里，或者连接已断开"));
        }
        String hardwareSn = a.hardwareSn();
        if (hardwareSn == null) {
            return failed(new IllegalStateException("1001 里没有硬件序号 i23005，不能激活"));
        }
        if (newMn == null || newMn.isEmpty()) {
            return failed(new IllegalArgumentException("入网编码不能为空"));
        }
        Channel channel = a.channel();
        Hj212Packet p = new Hj212Packet().setQn(nextQn()).setSt(a.st() != null ? a.st() : "32").setCn(Hj212Commands.SET_MN)
                .setPw(a.pw()).setMn(newMn).setFlag(a.version() << 2 | Hj212Packet.FLAG_NEED_ACK)
                .putFactor("i23005", "Info", hardwareSn);
        channel.attr(EXPECTED_MN).set(newMn);
        CompletableFuture<Result> f = dispatch(p, channel, Hj212Request.of(newMn, Hj212Commands.SET_MN));
        f.whenComplete((r, e) -> {
            channel.attr(EXPECTED_MN).compareAndSet(newMn, null);
            Hj212ActivationHandler h = activationHandler;
            boolean ok = e == null && r.isSuccess();
            boolean temporary = channel.attr(ACTIVATION_SESSION).compareAndSet(newMn, null);
            if (ok) {
                removeActivation(channel, a);
            } else if (temporary) {
                // 现场机用新 MN 回了 9011（拒绝或者之后没有成功）：为这次赋码建的会话撤掉，
                // 这条连接还能再赋别的 MN，现场机接着用原来的 MN 上报也能重新上线
                Session s = SessionManager.get(channel);
                if (s != null && newMn.equals(s.getDeviceId())) {
                    sessions.unregister(channel);
                    log.info("{} 赋码 {} 没有成功，撤掉为激活建的会话", channel, newMn);
                }
            }
            if (h == null) {
                return;
            }
            try {
                if (ok) {
                    h.onActivated(sessions.get(newMn), a);
                } else {
                    h.onActivationFailed(a, e == null ? r : null, e);
                }
            } catch (RuntimeException ex) {
                log.warn("{} 激活回调失败", hardwareSn, ex);
            }
        });
        return f;
    }

    /**
     * QN 精确到毫秒。同一毫秒发两条命令的话，QN 会重复，回复就分不清是哪一条的，所以要保证递增
     */
    String nextQn() {
        Supplier<String> g = qnGenerator;
        if (g != null) {
            return g.get();
        }
        long now = LocalDateTime.now(GMT8).toInstant(GMT8).toEpochMilli();
        long qn = lastQn.updateAndGet(prev -> Math.max(prev + 1, now));
        return LocalDateTime.ofEpochSecond(qn / 1000, (int) (qn % 1000) * 1_000_000, GMT8).format(QN);
    }

    private static String key(String mn, String qn) {
        return mn + "/" + qn;
    }

    /**
     * 时间串按 14 位比较，不足的右边补 0（20240601 → 20240601000000）
     */
    static String pad(String t) {
        StringBuilder sb = new StringBuilder(t.trim());
        while (sb.length() < 14) {
            sb.append('0');
        }
        return sb.toString();
    }

    private static void cancel(ScheduledFuture<?> f) {
        if (f != null) {
            f.cancel(false);
        }
    }

    /**
     * 密钥格式：16 个字符，0~9、a~z、A~Z
     */
    static boolean isValidKey(String key) {
        if (key.length() != Hj212Crypto.KEY_LENGTH) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z')) {
                return false;
            }
        }
        return true;
    }

    private static CompletableFuture<Result> failed(Throwable t) {
        CompletableFuture<Result> f = new CompletableFuture<>();
        f.completeExceptionally(t);
        return f;
    }

    private static int parseInt(String s) {
        try {
            return s == null ? Hj212Commands.QN_UNKNOWN : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return Hj212Commands.QN_UNKNOWN;
        }
    }
}
