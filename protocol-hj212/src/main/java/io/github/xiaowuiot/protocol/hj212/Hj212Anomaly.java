package io.github.xiaowuiot.protocol.hj212;

/**
 * 报文里不合规、但库照样收下的地方（宽进）。解析、解码、归属时记在 {@link Hj212Packet#getAnomalies()} 里，
 * 平台做报文解读、接入诊断时可以拿来提示现场。
 * <p>
 * 标准附录 C 的示例本身就有不少这类写法（逗号当分号、字段名前多空格、缺分号……），现场设备照着抄的不少，
 * 所以默认不拒收；要严格校验时用 {@link Hj212Format.ParseOptions#strict()}。
 */
public final class Hj212Anomaly {

    public enum Type {
        /** CP 之前出现逗号分隔，按分号处理（2017 C.22、C.48 的 QN=…534,ST=32） */
        HEADER_COMMA,
        /** CP 前面少了分号，比如 Flag=5CP=&amp;&amp;（2017 C.19） */
        MISSING_SEMICOLON_BEFORE_CP,
        /** 字段名前后有空格，已去掉 */
        KEY_WHITESPACE,
        /** 值前后有空格，已去掉（// 包起来的日志不动） */
        VALUE_WHITESPACE,
        /** CP 里有空项，比如 CP=&amp;&amp; &amp;&amp;、连续两个分隔符 */
        EMPTY_CP_ITEM,
        /** 逗号两边是不同的参数或不同的编码（组之间应该用分号） */
        COMMA_BETWEEN_ITEMS,
        /** 没有等号的项（原文示例里的省略号），不进参数表 */
        ITEM_WITHOUT_EQUALS,
        /** 同名字段重复，参数表里保留最后一个，{@link Hj212Packet#getItems()} 里全保留 */
        DUPLICATE_FIELD,
        /** 带 "-" 的字段，编码不符合任何编码规则（比如 2017 C.14 的 01018，少了 w），照存不猜 */
        SUSPICIOUS_CODE,
        /** RF 出现了但值不是 1，当非补传处理 */
        RF_NOT_1,
        /** MN 为空：2025 版没激活的数采仪 */
        MN_EMPTY,
        /** 数据段超过 1024 字节（标准表 2） */
        OVERSIZE_DATA,
        /** CP 超过 950 字节（标准表 3） */
        OVERSIZE_CP,
        /** 帧里的 CRC 是小写十六进制 */
        LOWERCASE_CRC,
        /** 登记为必须加密的设备发来了明文 */
        PLAINTEXT_BUT_ENCRYPTION_REQUIRED,
        /** 回包的 DataTime 不在请求的时间段内，宽松归属时记下 */
        DATATIME_OUT_OF_RANGE,
        /** 没激活（MN 为空）的数采仪发来 1001 以外的命令 */
        UNACTIVATED_DATA,
        /** 分包没有 DataTime，只能按 QN 归组 */
        SPLIT_WITHOUT_DATATIME
    }

    private final Type type;
    private final int position;
    private final String detail;

    public Hj212Anomaly(Type type, int position, String detail) {
        this.type = type;
        this.position = position;
        this.detail = detail;
    }

    public Type type() {
        return type;
    }

    /**
     * 在数据段里的字符位置，从 0 开始；和位置无关的是 -1
     */
    public int position() {
        return position;
    }

    public String detail() {
        return detail;
    }

    @Override
    public String toString() {
        return type + (position >= 0 ? "@" + position : "") + (detail == null ? "" : "(" + detail + ")");
    }
}
