package io.github.xiaowuiot.protocol.adas;

/**
 * 主动安全的地方标准（"方言"）。
 * <p>
 * 各地标准都以苏标为蓝本，消息 ID、附加信息 ID、附件上传流程一致，差异集中在几个字段的长度上。
 * 这里实现了最常见的一处差异：报警标识号和 0x1210 里的终端 ID，苏标 7 字节，粤标 30 字节。
 * 解码时按长度自动识别，不需要事先知道终端用的是哪种标准；编码（平台下发 0x9208）时跟着终端上报的走。
 * <p>
 * 其他省份的差异（川标、冀标、鲁标……）对接时对照各自的标准原文，在这里加枚举值和长度即可。
 */
public enum Dialect {

    JIANGSU("苏标", 7),
    GUANGDONG("粤标", 30);

    private final String label;
    private final int terminalIdLength;

    Dialect(String label, int terminalIdLength) {
        this.label = label;
        this.terminalIdLength = terminalIdLength;
    }

    public String label() {
        return label;
    }

    public int terminalIdLength() {
        return terminalIdLength;
    }

    /**
     * 报警标识号的长度：终端 ID + 时间 6 + 序号 1 + 附件数量 1 + 预留 1
     */
    public int markLength() {
        return terminalIdLength + 9;
    }

    /**
     * 按报警标识号的长度认出是哪种标准，认不出返回 null
     */
    public static Dialect ofMarkLength(int length) {
        for (Dialect d : values()) {
            if (d.markLength() == length) {
                return d;
            }
        }
        return null;
    }
}
