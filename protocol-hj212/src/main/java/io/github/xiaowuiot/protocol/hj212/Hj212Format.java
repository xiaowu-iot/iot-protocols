package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.util.Checksums;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 数据段的解析和生成，以及整帧的组装。和 Netty 无关，可以单独使用。
 * <pre>
 * ##  0101  QN=...;ST=32;CN=1062;...;CP=&amp;&amp;...&amp;&amp;  1C80  \r\n
 * 包头 长度  数据段                              CRC   包尾
 * </pre>
 * 长度是数据段的字节数，4 位十进制；CRC 只算数据段，4 位十六进制。
 * <p>
 * 长度按 UTF-8 字节数算：标准表 2 写的是 ASCII 字符数，6.3.1 又规定汉字用 UTF-8（现场机日志可以写中文），
 * 两条合起来推断按 UTF-8 字节计，原文没有直接写明。
 * 2025 版加密传输时 CP 的内容是密文，加解密见 {@link Hj212Crypto}，这里只处理明文。
 * <p>
 * 解析默认宽进：附录 C 示例里的逗号当分号、字段名前多空格、缺分号这类写法照样能解析，
 * 每一处都记在 {@link Hj212Packet#getAnomalies()} 里，见 {@link Hj212Anomaly}。
 */
public final class Hj212Format {

    static final String CP_START = "CP=&&";
    static final String CP_END = "&&";

    /**
     * 标准表 2：数据段 0~1024 字节，超过要分包
     */
    public static final int STANDARD_MAX_DATA_LENGTH = 1024;

    /**
     * 标准表 3：CP（含 CP=&amp;&amp; 和结尾的 &amp;&amp;）0~950 字节
     */
    public static final int STANDARD_MAX_CP_LENGTH = 950;

    /**
     * 长度字段只有 4 位，接收时最多容忍到 9999
     */
    static final int FRAME_MAX_DATA_LENGTH = 9999;

    /**
     * 合规的监测因子编码：字母 + 5 位（w01018、d20105、p11a01），噪声 LA、L10、Leq，设备 SB1，
     * 2005 版的 011、01、B01、S01
     */
    private static final Pattern[] CODE_PATTERNS = {
            Pattern.compile("[a-z][0-9a-z]{5}"),
            Pattern.compile("L[A-Za-z0-9]{1,3}"),
            Pattern.compile("SB\\d+"),
            Pattern.compile("\\d{2,3}"),
            Pattern.compile("[A-Z]\\d{2}")
    };

    private Hj212Format() {
    }

    /**
     * 组包方式
     */
    public enum FormatStyle {
        /**
         * 参数在前，因子按编码分组（同一个因子的字段逗号分隔，组之间分号）。{@link #format(Hj212Packet)} 一直是这样
         */
        GROUPED,
        /**
         * 按 {@link Hj212Packet#getItems()} 的顺序原样输出：相邻两项是同一个因子编码用逗号，否则用分号。
         * 能原样复现噪声日数据这种同一编码不相邻的报文，转发时用
         */
        ORDERED
    }

    /**
     * 解析选项。默认（{@link #lenient()}）宽进并记录异常；{@link #strict()} 遇到任何不合规直接报错；
     * {@link #legacy()} 和 0.1 版的解析结果一致
     */
    public static final class ParseOptions {
        private boolean strict;
        private boolean headerComma = true;
        private boolean trimValues = true;
        private boolean keepItemsWithoutEquals;

        private ParseOptions() {
        }

        /**
         * 默认：宽进，异常记在包上
         */
        public static ParseOptions lenient() {
            return new ParseOptions();
        }

        /**
         * 严格校验：有任何不合规（MN 为空除外，那是没激活的数采仪的正常情况）就抛 {@link IllegalArgumentException}
         */
        public static ParseOptions strict() {
            ParseOptions o = new ParseOptions();
            o.strict = true;
            return o;
        }

        /**
         * 0.1 版的做法：包头只按分号切、值不去空格、没有等号的项当成值为空的参数。异常照样记
         */
        public static ParseOptions legacy() {
            return new ParseOptions().headerComma(false).trimValues(false).keepItemsWithoutEquals(true);
        }

        /**
         * CP 之前的逗号是否当分隔符，默认是
         */
        public ParseOptions headerComma(boolean on) {
            this.headerComma = on;
            return this;
        }

        /**
         * 值是否去掉首尾空白（// 包起来的日志不动），默认是
         */
        public ParseOptions trimValues(boolean on) {
            this.trimValues = on;
            return this;
        }

        /**
         * 没有等号的项（原文示例里的省略号）是否当成值为空的参数，默认否
         */
        public ParseOptions keepItemsWithoutEquals(boolean on) {
            this.keepItemsWithoutEquals = on;
            return this;
        }

        public boolean isStrict() {
            return strict;
        }
    }

    /**
     * 解析数据段，宽进，不合规的地方记在 {@link Hj212Packet#getAnomalies()}。
     *
     * @throws IllegalArgumentException 格式不对（找不到 CP、缺 CN 或 MN、Flag 不是数字……）
     */
    public static Hj212Packet parse(String data) {
        return parse(data, ParseOptions.lenient());
    }

    /**
     * 按选项解析数据段
     *
     * @throws IllegalArgumentException 格式不对；严格模式下有任何不合规
     */
    public static Hj212Packet parse(String data, ParseOptions options) {
        int cpIndex = data.indexOf(CP_START);
        if (cpIndex < 0 || !data.endsWith(CP_END) || data.length() < cpIndex + CP_START.length() + CP_END.length()) {
            throw new IllegalArgumentException("找不到 CP=&&...&&");
        }
        Hj212Packet p = new Hj212Packet();
        parseHeader(data, cpIndex, p, options);
        // 2025 版没激活的数采仪上传硬件序号（1001）时 MN 是空的："MN=;"，这里得到空字符串，不算缺
        if (p.getCn() == null || p.getMn() == null) {
            throw new IllegalArgumentException("缺少 CN 或 MN");
        }
        int cpStart = cpIndex + CP_START.length();
        parseCp(data.substring(cpStart, data.length() - CP_END.length()), cpStart, p, options);
        int bytes = data.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > STANDARD_MAX_DATA_LENGTH) {
            p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.OVERSIZE_DATA, -1, bytes + " 字节"));
        }
        int cpBytes = data.substring(cpIndex).getBytes(StandardCharsets.UTF_8).length;
        if (cpBytes > STANDARD_MAX_CP_LENGTH) {
            p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.OVERSIZE_CP, cpIndex, cpBytes + " 字节"));
        }
        if (options.strict) {
            for (Hj212Anomaly a : p.getAnomalies()) {
                if (a.type() != Hj212Anomaly.Type.MN_EMPTY) {
                    throw new IllegalArgumentException("报文不合规：" + p.getAnomalies());
                }
            }
        }
        return p;
    }

    /**
     * 只解析 CP 之前的明文包头（QN、ST、CN、PW、MN、Flag……），CP 不管是明文还是密文都不碰。
     * 解码器靠它在解密之前知道是哪台设备、什么命令、哪个版本
     *
     * @param dataSegment 数据段字节
     * @throws IllegalArgumentException 找不到 CP=&amp;&amp;、缺 CN 或 MN
     */
    public static Hj212Packet parseHeader(byte[] dataSegment) {
        byte[] cp = CP_START.getBytes(StandardCharsets.US_ASCII);
        int at = -1;
        outer:
        for (int i = 0; i <= dataSegment.length - cp.length; i++) {
            for (int j = 0; j < cp.length; j++) {
                if (dataSegment[i + j] != cp[j]) {
                    continue outer;
                }
            }
            at = i;
            break;
        }
        if (at < 0) {
            throw new IllegalArgumentException("找不到 CP=&&");
        }
        return parse(new String(dataSegment, 0, at, StandardCharsets.ISO_8859_1) + CP_START + CP_END);
    }

    /**
     * CP 之前的部分：key=value，分号分隔（宽进时逗号也算）
     */
    private static void parseHeader(String data, int cpIndex, Hj212Packet p, ParseOptions o) {
        if (cpIndex > 0 && data.charAt(cpIndex - 1) != ';' && data.charAt(cpIndex - 1) != ',') {
            p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.MISSING_SEMICOLON_BEFORE_CP, cpIndex, null));
        }
        Set<String> seen = new HashSet<>();
        int start = 0;
        for (int i = 0; i <= cpIndex; i++) {
            char c = i < cpIndex ? data.charAt(i) : ';';
            boolean sep = c == ';' || (c == ',' && o.headerComma);
            if (!sep) {
                continue;
            }
            if (c == ',') {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.HEADER_COMMA, i, null));
            }
            String kv = data.substring(start, i);
            int at = start;
            start = i + 1;
            if (kv.isEmpty()) {
                continue;
            }
            int eq = kv.indexOf('=');
            if (eq < 0) {
                throw new IllegalArgumentException("非法字段：" + kv);
            }
            String rawKey = kv.substring(0, eq);
            String key = rawKey.trim();
            if (!key.equals(rawKey)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.KEY_WHITESPACE, at, rawKey));
            }
            String value = kv.substring(eq + 1);
            if (o.trimValues && !value.trim().equals(value)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.VALUE_WHITESPACE, at + eq + 1, key));
                value = value.trim();
            }
            if (!seen.add(key)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.DUPLICATE_FIELD, at, key));
            }
            switch (key) {
                case "QN":
                    p.setQn(value);
                    break;
                case "ST":
                    p.setSt(value);
                    break;
                case "CN":
                    p.setCn(value);
                    break;
                case "PW":
                    p.setPw(value);
                    break;
                case "MN":
                    p.setMn(value);
                    if (value.isEmpty()) {
                        p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.MN_EMPTY, at, null));
                    }
                    break;
                case "Flag":
                    p.setFlag(Integer.parseInt(value));
                    break;
                case "PNUM":
                    p.setPnum(Integer.parseInt(value));
                    break;
                case "PNO":
                    p.setPno(Integer.parseInt(value));
                    break;
                case "RF":
                    // 原文 6.3.3 只定义了 RF=1，其他值当成不是补传，原值留着查
                    p.setRefill("1".equals(value));
                    p.setRfRaw(value);
                    if (!"1".equals(value)) {
                        p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.RF_NOT_1, at, value));
                    }
                    break;
                default:
                    // 标准之外的字段不报错，厂家经常加
                    break;
            }
        }
    }

    /**
     * CP 内部：组之间用分号，组内用逗号，每一项都是 key=value。
     * 带 "-" 的是监测因子，比如 w01018-Rtd；不带的是普通参数，比如 DataTime。
     * <p>
     * 现场机日志写在一对 "//" 中间（比如 i11001-Info=//清洗管路//），里面可能有分号、逗号，整段当成值，不拆开。
     * 附录 C 的示例本身有几处不统一：BeginTime 和 EndTime 之间有的用分号、有的用逗号，有的字段名前多一个空格。
     * 这里都按能解析处理：分号、逗号都当分隔符，字段名、值去掉首尾空格，每一处都记异常。
     */
    private static void parseCp(String cp, int offset, Hj212Packet p, ParseOptions o) {
        if (cp.isEmpty()) {
            return;
        }
        Set<String> seen = new HashSet<>();
        boolean hasPrev = false;
        String prevCode = null;
        for (Segment s : segments(cp)) {
            int at = offset + s.start;
            if (s.text.trim().isEmpty()) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.EMPTY_CP_ITEM, at, null));
                hasPrev = false;
                continue;
            }
            int eq = s.text.indexOf('=');
            if (eq < 0) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.ITEM_WITHOUT_EQUALS, at, s.text));
                if (o.keepItemsWithoutEquals) {
                    p.addParsedItem(null, s.text.trim(), "");
                }
                hasPrev = false;
                continue;
            }
            String rawKey = s.text.substring(0, eq);
            String key = rawKey.trim();
            if (!key.equals(rawKey)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.KEY_WHITESPACE, at, rawKey));
            }
            String value = s.text.substring(eq + 1);
            if (o.trimValues && !value.startsWith("//") && !value.trim().equals(value)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.VALUE_WHITESPACE, at + eq + 1, key));
                value = value.trim();
            }
            if (!seen.add(key)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.DUPLICATE_FIELD, at, key));
            }
            int dash = key.indexOf('-');
            String code = dash > 0 ? key.substring(0, dash) : null;
            if (code != null && !isWellFormedCode(code)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.SUSPICIOUS_CODE, at, code));
            }
            if (s.separator == ',' && hasPrev && (code == null || prevCode == null || !code.equals(prevCode))) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.COMMA_BETWEEN_ITEMS, at - 1, key));
            }
            if (code != null) {
                p.addParsedItem(code, key.substring(dash + 1), value);
            } else {
                p.addParsedItem(null, key, value);
            }
            hasPrev = true;
            prevCode = code;
        }
    }

    static boolean isWellFormedCode(String code) {
        for (Pattern pt : CODE_PATTERNS) {
            if (pt.matcher(code).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * CP 里切出来的一项：文本、在 CP 内容里的起点、前面的分隔符（第一项为 0）
     */
    private static final class Segment {
        final String text;
        final int start;
        final char separator;

        Segment(String text, int start, char separator) {
            this.text = text;
            this.start = start;
            this.separator = separator;
        }
    }

    /**
     * 按分号、逗号切开 CP，"//" 包起来的日志原样保留。
     * 只有紧跟在 "=" 后面的 "//" 才算日志开头，后面是分号、逗号或结尾的 "//" 才算日志结尾，
     * 这样值里的网址（FwUrl=http://...）不会被当成日志
     */
    private static List<Segment> segments(String cp) {
        List<Segment> items = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inLog = false;
        int start = 0;
        char sep = 0;
        for (int i = 0; i < cp.length(); i++) {
            char c = cp.charAt(i);
            boolean slashes = c == '/' && i + 1 < cp.length() && cp.charAt(i + 1) == '/';
            if (slashes && !inLog && cur.length() > 0 && cur.charAt(cur.length() - 1) == '=') {
                inLog = true;
                cur.append("//");
                i++;
            } else if (slashes && inLog && (i + 2 == cp.length() || cp.charAt(i + 2) == ';' || cp.charAt(i + 2) == ',')) {
                inLog = false;
                cur.append("//");
                i++;
            } else if (!inLog && (c == ';' || c == ',')) {
                items.add(new Segment(cur.toString(), start, sep));
                cur.setLength(0);
                start = i + 1;
                sep = c;
            } else {
                cur.append(c);
            }
        }
        items.add(new Segment(cur.toString(), start, sep));
        return items;
    }

    /**
     * 按分号、逗号切开 CP，日志不拆
     */
    static List<String> splitCp(String cp) {
        List<String> out = new ArrayList<>();
        for (Segment s : segments(cp)) {
            out.add(s.text);
        }
        return out;
    }

    /**
     * 生成数据段。每个监测因子的字段放在一组里（逗号分隔），组之间用分号。
     */
    public static String format(Hj212Packet p) {
        return format(p, FormatStyle.GROUPED);
    }

    /**
     * 按指定方式生成数据段
     */
    public static String format(Hj212Packet p, FormatStyle style) {
        StringBuilder sb = new StringBuilder(256);
        append(sb, "QN", p.getQn());
        append(sb, "ST", p.getSt());
        append(sb, "CN", p.getCn());
        append(sb, "PW", p.getPw());
        append(sb, "MN", p.getMn());
        append(sb, "Flag", String.valueOf(p.getFlag()));
        if (p.getPnum() != null) {
            append(sb, "PNUM", String.valueOf(p.getPnum()));
            append(sb, "PNO", String.valueOf(p.getPno()));
        }
        if (p.isRefill()) {
            append(sb, "RF", "1");
        }
        sb.append(CP_START);
        if (style == FormatStyle.ORDERED) {
            String prevCode = null;
            boolean first = true;
            for (Hj212Packet.Item it : p.getItems()) {
                if (!first) {
                    sb.append(it.code() != null && it.code().equals(prevCode) ? ',' : ';');
                }
                first = false;
                sb.append(it.key()).append('=').append(it.value());
                prevCode = it.code();
            }
            return sb.append(CP_END).toString();
        }
        boolean firstGroup = true;
        for (Map.Entry<String, String> e : p.getParams().entrySet()) {
            if (!firstGroup) {
                sb.append(';');
            }
            firstGroup = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        for (Map.Entry<String, Map<String, String>> f : p.getFactors().entrySet()) {
            if (!firstGroup) {
                sb.append(';');
            }
            firstGroup = false;
            boolean firstField = true;
            for (Map.Entry<String, String> field : f.getValue().entrySet()) {
                if (!firstField) {
                    sb.append(',');
                }
                firstField = false;
                sb.append(f.getKey()).append('-').append(field.getKey()).append('=').append(field.getValue());
            }
        }
        return sb.append(CP_END).toString();
    }

    /**
     * 数据段 → 完整的一帧（明文）。最多 9999 字节（长度字段只有 4 位），标准上限 1024 见 {@link #frame(String, int)}
     */
    public static String frame(String data) {
        return frame(data, FRAME_MAX_DATA_LENGTH);
    }

    /**
     * 数据段 → 完整的一帧（明文），超过 maxDataLength 字节就报错。按标准发送用 {@link #STANDARD_MAX_DATA_LENGTH}
     */
    public static String frame(String data, int maxDataLength) {
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > Math.min(maxDataLength, FRAME_MAX_DATA_LENGTH)) {
            throw new IllegalArgumentException("数据段 " + bytes.length + " 字节，超过 " + maxDataLength + "，需要分包");
        }
        return String.format("##%04d%s%04X\r\n", bytes.length, data, Checksums.crc16Hj212(bytes));
    }

    /**
     * 数据段 → 完整一帧的字节。key 不为空时按 2025 版加密 CP：长度和 CRC 都按明文算，先组包再加密
     */
    public static byte[] frameBytes(String data, byte[] key) {
        byte[] plain = data.getBytes(StandardCharsets.UTF_8);
        if (plain.length > FRAME_MAX_DATA_LENGTH) {
            throw new IllegalArgumentException("数据段超过 9999 字节，需要分包");
        }
        byte[] body = key == null ? plain : Hj212Crypto.encrypt(plain, key);
        byte[] head = String.format("##%04d", plain.length).getBytes(StandardCharsets.US_ASCII);
        byte[] tail = String.format("%04X\r\n", Checksums.crc16Hj212(plain)).getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[head.length + body.length + tail.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(body, 0, out, head.length, body.length);
        System.arraycopy(tail, 0, out, head.length + body.length, tail.length);
        return out;
    }

    /**
     * 数据段字节数、CP 字节数是否超过标准上限（1024 / 950）
     */
    public static boolean exceedsStandard(String data) {
        int cp = data.indexOf(CP_START);
        return data.getBytes(StandardCharsets.UTF_8).length > STANDARD_MAX_DATA_LENGTH
                || cp >= 0 && data.substring(cp).getBytes(StandardCharsets.UTF_8).length > STANDARD_MAX_CP_LENGTH;
    }

    /**
     * 能不能原样拼进数据段：不含分隔符 {@code ; , = &}（{@code &} 连写就是 CP 的结束符）和控制字符（含回车换行）。
     * 平台下发命令的字段名、值都要满足，否则接收方按分隔符会切出多余的字段，按 {@code \r\n} 切帧的现场机
     * 甚至会把后半截当成另一条命令。null 和空串算合格（由调用方决定要不要）
     */
    public static boolean isSafeField(String s) {
        if (s == null) {
            return true;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ';' || c == ',' || c == '=' || c == '&' || c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }

    /**
     * 检查平台下发命令的一个参数：字段名不能为空，字段名和值都要 {@link #isSafeField 能原样拼进数据段}
     *
     * @throws IllegalArgumentException 不合格时，消息里只有字段名，不带值（值可能是密码、密钥）
     */
    public static void checkField(String key, String value) {
        if (key == null || key.isEmpty() || !isSafeField(key)) {
            throw new IllegalArgumentException("字段名不合法（不能为空，不能含 ; , = & 和控制字符）：" + printable(key));
        }
        if (!isSafeField(value)) {
            throw new IllegalArgumentException("字段 " + key + " 的值含有 ; , = & 或控制字符，不能拼进报文");
        }
    }

    private static String printable(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && i < 32; i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7F ? '?' : c);
        }
        return sb.toString();
    }

    private static void append(StringBuilder sb, String key, String value) {
        if (value != null) {
            sb.append(key).append('=').append(value).append(';');
        }
    }
}
