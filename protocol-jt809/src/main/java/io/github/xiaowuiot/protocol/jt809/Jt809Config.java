package io.github.xiaowuiot.protocol.jt809;

/**
 * 一条 809 链路两端必须一致的参数，由上级平台分配给下级平台：接入码、加密参数。
 */
public class Jt809Config {

    /**
     * 下级平台接入码（GNSS 中心 ID），上级平台分配
     */
    private final long accessCode;

    /**
     * 协议版本号，3 个字节，比如 1.2.15 写成 01 02 0F
     */
    private final byte[] version;

    /**
     * 是否加密数据体
     */
    private final boolean encrypt;

    /**
     * 加密算法的三个参数，上级平台分配
     */
    private final long m1;
    private final long ia1;
    private final long ic1;

    /**
     * 2019 版：数据头末尾多了 8 字节的 UTC 时间戳（秒），数据头从 22 字节变成 30 字节。
     * 子业务的数据体本实现仍按 2011 版，对接 2019 版上级平台前以对方的对接文档为准
     */
    private boolean v2019;

    public Jt809Config(long accessCode, boolean encrypt, long m1, long ia1, long ic1) {
        this(accessCode, new byte[]{1, 2, 15}, encrypt, m1, ia1, ic1);
    }

    public Jt809Config(long accessCode, byte[] version, boolean encrypt, long m1, long ia1, long ic1) {
        this.accessCode = accessCode;
        this.version = version.clone();
        this.encrypt = encrypt;
        this.m1 = m1;
        this.ia1 = ia1;
        this.ic1 = ic1;
    }

    /**
     * 按 2019 版的数据头编解码
     */
    public Jt809Config v2019(boolean v2019) {
        this.v2019 = v2019;
        return this;
    }

    public boolean isV2019() {
        return v2019;
    }

    public int headerLength() {
        return v2019 ? 30 : 22;
    }

    public long getAccessCode() {
        return accessCode;
    }

    public byte[] getVersion() {
        return version.clone();
    }

    public boolean isEncrypt() {
        return encrypt;
    }

    public long getM1() {
        return m1;
    }

    public long getIa1() {
        return ia1;
    }

    public long getIc1() {
        return ic1;
    }
}
