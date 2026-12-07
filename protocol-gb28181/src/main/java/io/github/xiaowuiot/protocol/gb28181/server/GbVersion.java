package io.github.xiaowuiot.protocol.gb28181.server;

/**
 * 设备遵循的标准版本。具体按什么判断、两版流程上有哪些不同，以版本差异清单为准。
 */
public enum GbVersion {
    V2016("2016"),
    V2022("2022"),
    /** 没有可判断的信息，按 2016 的流程处理 */
    UNKNOWN(null);

    private final String year;

    GbVersion(String year) {
        this.year = year;
    }

    /** 2016 / 2022，未知为 null */
    public String year() {
        return year;
    }

    /**
     * 按注册请求判断：带了 X-GB-Ver 头的按头的值（3.x 为 2022，2.x 为 2016）；
     * 没带的看鉴权算法，SHA-256 只在 2022 里出现，按 2022；其余未知。
     */
    public static GbVersion detect(String versionHeader, String authAlgorithm) {
        if (versionHeader != null) {
            String v = versionHeader.trim();
            if (v.startsWith("3")) {
                return V2022;
            }
            if (v.startsWith("2")) {
                return V2016;
            }
        }
        if (authAlgorithm != null && authAlgorithm.toUpperCase(java.util.Locale.ROOT).startsWith("SHA-256")) {
            return V2022;
        }
        return UNKNOWN;
    }

    public static GbVersion ofYear(String year) {
        if ("2022".equals(year)) {
            return V2022;
        }
        if ("2016".equals(year)) {
            return V2016;
        }
        return UNKNOWN;
    }
}
