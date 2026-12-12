package io.github.xiaowuiot.protocol.hj212.server;

import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.channel.Channel;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台下发的一条命令，交给 {@link Hj212CommandSender#send(Hj212Request)}。
 * <pre>
 * Hj212Request.of(mn, "2011").st("44")
 *         .param("BeginTime", "20240601064500").param("EndTime", "20240601084500")
 *         .execTimeoutSeconds(600)
 * </pre>
 * 没指定的项按设备会话里记下的取（ST、PW、版本），QN 按发送器的生成规则
 */
public final class Hj212Request {

    /**
     * CP 加密方式（2025 版）
     */
    public enum Encryption {
        /** 按 6.4.4：平台下发的命令只有 1014 加密（默认） */
        AUTO,
        /** 不加密 */
        NEVER,
        /** 一定加密，没有密钥就不发 */
        ALWAYS
    }

    private final String mn;
    private final String cn;
    private String st;
    private String qn;
    private boolean needAck = true;
    private int execTimeoutSeconds = 60;
    private Encryption encryption = Encryption.AUTO;
    private final Map<String, String> params = new LinkedHashMap<>();
    private Channel channel;

    private Hj212Request(String mn, String cn) {
        this.mn = mn;
        this.cn = cn;
    }

    public static Hj212Request of(String mn, String cn) {
        return new Hj212Request(mn, cn);
    }

    /**
     * 系统编码。不指定时用这台设备最近上报的 ST：同一个 MN 可能用不同 ST 上报（2025 C.36~C.40 关键工况 45、用电 44、
     * 污染源 32），提取用电历史这类命令要明确指定
     */
    public Hj212Request st(String st) {
        this.st = st;
        return this;
    }

    /**
     * 指定 QN。不指定时由发送器生成（严格递增的毫秒时间戳）
     */
    public Hj212Request qn(String qn) {
        this.qn = qn;
        return this;
    }

    /**
     * 加一个 CP 参数。字段名、值都不能含分隔符 {@code ; , = &} 和控制字符（见 {@link Hj212Format#checkField}）：
     * 组包不转义，带着这些字符原样拼进去就成了另一条报文
     *
     * @throws IllegalArgumentException 字段名或值不合格
     */
    public Hj212Request param(String key, String value) {
        Hj212Format.checkField(key, value);
        params.put(key, value);
        return this;
    }

    /**
     * 加一批 CP 参数，规则同 {@link #param}；有一个不合格就一个也不加
     *
     * @throws IllegalArgumentException 字段名或值不合格
     */
    public Hj212Request params(Map<String, String> params) {
        if (params != null) {
            for (Map.Entry<String, String> e : params.entrySet()) {
                Hj212Format.checkField(e.getKey(), e.getValue());
            }
            this.params.putAll(params);
        }
        return this;
    }

    /**
     * Flag 是否要求应答，默认要求。不要求应答时现场机不回 9011，发出去就算完成，也不重发
     */
    public Hj212Request needAck(boolean needAck) {
        this.needAck = needAck;
        return this;
    }

    /**
     * 执行超时：收到 9011 之后，多久没收到任何回包（数据、9012）就判失败。每收到一包归属于这个请求的数据就重新计时，
     * 提取大量历史数据时不会传到一半被判超时（6.2.2）。默认 60 秒
     */
    public Hj212Request execTimeoutSeconds(int seconds) {
        this.execTimeoutSeconds = seconds;
        return this;
    }

    public Hj212Request encryption(Encryption encryption) {
        this.encryption = encryption;
        return this;
    }

    /**
     * 指定从哪条连接发出，不指定时用会话表里这台设备的连接（多连接时是最近活跃的那条）。
     * 回应某条连接上的请求时用，比如现场机用旧密钥加密发来的换钥请求（1014），新密钥要发回那条连接。
     * 这条连接必须已经以这个 MN 上线，否则不发
     */
    public Hj212Request channel(Channel channel) {
        this.channel = channel;
        return this;
    }

    public Channel channel() {
        return channel;
    }

    public String mn() {
        return mn;
    }

    public String cn() {
        return cn;
    }

    public String st() {
        return st;
    }

    public String qn() {
        return qn;
    }

    public boolean needAck() {
        return needAck;
    }

    public int execTimeoutSeconds() {
        return execTimeoutSeconds;
    }

    public Encryption encryption() {
        return encryption;
    }

    public Map<String, String> params() {
        return Collections.unmodifiableMap(params);
    }

    @Override
    public String toString() {
        return "Hj212Request{MN=" + mn + ", CN=" + cn + (st == null ? "" : ", ST=" + st) + ", " + Hj212Packet.maskSecrets(params) + '}';
    }
}
