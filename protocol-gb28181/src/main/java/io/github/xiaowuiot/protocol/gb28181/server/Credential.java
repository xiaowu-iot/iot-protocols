package io.github.xiaowuiot.protocol.gb28181.server;

/**
 * 设备注册鉴权的结果：允许（带密码，按摘要认证校验）、允许且不校验密码（只适合调试）、拒绝。
 */
public final class Credential {

    private final boolean allowed;
    private final String password;
    private final String algorithm;
    private final String reason;

    private Credential(boolean allowed, String password, String algorithm, String reason) {
        this.allowed = allowed;
        this.password = password;
        this.algorithm = algorithm;
        this.reason = reason;
    }

    /**
     * @param algorithm 挑战里要求的摘要算法：MD5 或 SHA-256；为 null 按 MD5
     */
    public static Credential password(String password, String algorithm) {
        if (password == null) {
            throw new IllegalArgumentException("password");
        }
        return new Credential(true, password, algorithm, null);
    }

    /** 不校验密码直接放行，只适合调试 */
    public static Credential noAuth() {
        return new Credential(true, null, null, null);
    }

    public static Credential reject(String reason) {
        return new Credential(false, null, null, reason);
    }

    public boolean allowed() {
        return allowed;
    }

    /** 为 null 表示不校验 */
    public String password() {
        return password;
    }

    public String algorithm() {
        return algorithm;
    }

    public String reason() {
        return reason;
    }
}
