package io.github.xiaowuiot.protocol.hj212;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 监测参数和现场端信息编码表（HJ 212 附录 B）。
 * <p>
 * 编码是"1 个小写字母 + 5 位"：w 开头是水，a 开头是气，比如 w01018 化学需氧量、a21026 二氧化硫；噪声用 LA、Leq 这类缩写。
 * 2025 版附录 B 另有废水 / 废气工况参数（e、g）、现场端信息（i）、设施用电（d）、关键生产工况（p）几类，
 * e、g、d、p 编码最后两位是设备编号，表里写成 xx（比如 d205xx 生产设施总正向有功电能示值，d20501 就是 1 号设备）。
 * <p>
 * 字典按 2025 版附录 B 全表逐行录入（资源文件 {@code hj212/factors-2025.csv}、{@code site-info-2025.csv}、
 * {@code classes.csv}），2017 版只存和 2025 版不同的行（{@code factors-2017.csv}、{@code site-info-2017.csv}）。
 * {@link #get(String)} 按 2025 版给，{@link #get(String, int)} 按指定版本给（2005 版没有编码表，按 2017 版）。
 * <p>
 * 标准里没有的监测项（地方平台要求的、企业自己关心的），编码要<b>和平台方书面约定</b>，并且确认不和标准附录里的编码冲突。
 * 约定好的编码用 {@link #register} 登记；没登记的编码不报错，原样保留，由下游决定怎么处理。
 */
public final class Hj212Factors {

    /**
     * 2017 版因子编码的格式
     */
    public static final Pattern CODE_2017 = Pattern.compile("[a-z]\\d{5}");

    /**
     * 2025 版的 6 位编码：第 1 位类别字母，后 5 位数字或小写字母（新增的用电参数 d 开头、关键生产工况 p 开头，
     * 像 p11a01 这种第 4 位是字母）
     */
    public static final Pattern CODE_2025 = Pattern.compile("[a-z][0-9a-z]{5}");

    /**
     * 噪声参数：LA、Leq、L5、L10、Ldn……，不是 6 位编码
     */
    public static final Pattern NOISE = Pattern.compile("L[0-9A-Za-z]{1,3}");

    /**
     * 编码属于附录 B 的哪一类
     */
    public enum Category {
        /** 表 B.1 水监测参数 */
        WATER,
        /** 表 B.2 气监测参数 */
        GAS,
        /** 表 B.3 声环境监测参数 */
        NOISE,
        /** 表 B.5 废水污染物排放过程（工况）监控参数，e 开头 */
        WASTEWATER_PROCESS,
        /** 表 B.7 废气污染物排放过程（工况）监控参数，g 开头 */
        WASTE_GAS_PROCESS,
        /** 表 B.10 现场端信息，i 开头 */
        SITE_INFO,
        /** 表 B.12 设施用电监测参数，d 开头 */
        ELECTRICITY,
        /** 表 B.14 关键生产工况参数，p 开头 */
        PRODUCTION,
        /** 自定义登记的 */
        OTHER
    }

    public static final class Factor {
        public final String code;
        public final String name;
        /**
         * 缺省计量单位（浓度）。原文印"—"的照录"—"，空着的是空串
         */
        public final String unit;
        /**
         * 缺省数据类型的小数位：N5.2 是 2，N4、C24 是 0
         */
        public final int decimals;
        public final boolean custom;

        /**
         * 英文名称。原文没有英文，这里是译名；自定义因子为空串
         */
        public final String nameEn;
        /**
         * 缺省计量单位（排放量），只有水、气参数有，排放量的数据类型都是 N12.6
         */
        public final String emissionUnit;
        /**
         * 缺省数据类型原文，如 N5.2、C24、YYYYMMDDhhmmss、—
         */
        public final String dataType;
        /**
         * 2005 版的原编码（附录 B "原编码"一栏），没有的为空串
         */
        public final String code2005;
        /**
         * 所属表，如 B.1、B.10；自定义因子为空串
         */
        public final String table;
        /**
         * 缺省数据类型的整数位：N5.2 是 5，字符型和时间为 0
         */
        public final int integerDigits;
        public final Category category;
        /**
         * 表 B.10 现场端信息的分段（如"数采仪（状态）"），其他表为空串
         */
        public final String section;
        /**
         * 表 B.10 的描述（状态取值、适用范围等），其他表为空串
         */
        public final String description;
        /**
         * 录入说明（原文笔误、合并单元格等），一般为空串
         */
        public final String note;

        public Factor(String code, String name, String unit, int decimals, boolean custom) {
            this(code, name, "", unit, "", decimals > 0 ? "N." + decimals : "", "", "", Category.OTHER, "", "", "", custom);
        }

        private Factor(String code, String name, String nameEn, String unit, String emissionUnit, String dataType,
                       String code2005, String table, Category category, String section, String description, String note,
                       boolean custom) {
            this.code = code;
            this.name = name;
            this.nameEn = nameEn;
            this.unit = unit;
            this.emissionUnit = emissionUnit;
            this.dataType = dataType;
            this.code2005 = code2005;
            this.table = table;
            this.category = category;
            this.section = section;
            this.description = description;
            this.note = note;
            this.custom = custom;
            Matcher m = NUMERIC_TYPE.matcher(dataType);
            if (m.matches()) {
                this.integerDigits = m.group(1).isEmpty() ? 0 : Integer.parseInt(m.group(1));
                this.decimals = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            } else {
                this.integerDigits = 0;
                this.decimals = 0;
            }
        }

        /**
         * 缺省数据类型是不是数字型（N 开头）
         */
        public boolean isNumeric() {
            return dataType.startsWith("N");
        }

        /**
         * 是不是带通配位的编码（w1911x、d101xx 这类）。按实际编码（w19113、d10101）查到的就是这一条
         */
        public boolean isWildcard() {
            return category != Category.NOISE && code.length() == 6 && code.endsWith("x");
        }

        @Override
        public String toString() {
            return code + " " + name + (hasUnit(unit) ? "（" + unit + "）" : "") + (custom ? " [自定义]" : "");
        }
    }

    /**
     * 附录 B 的分类表一行（工艺、现场设备、信息分类、用电分类、行业分类）
     */
    public static final class CodeClass {
        public final String table;
        public final String code;
        public final String name;
        public final String nameEn;
        /**
         * 上一级类别，如表 B.6 的"脱硫设施"，没有的为空串
         */
        public final String group;

        CodeClass(String table, String code, String name, String nameEn, String group) {
            this.table = table;
            this.code = code;
            this.name = name;
            this.nameEn = nameEn;
            this.group = group;
        }

        @Override
        public String toString() {
            return table + " " + code + " " + name;
        }
    }

    private static final Pattern NUMERIC_TYPE = Pattern.compile("N(\\d*)(?:\\.(\\d+))?");

    /**
     * 原文印成大写的编码：2025 版 W20200（总锡），2017 版 I33400（生产负荷）。按编码规则首位是小写，两种写法都认
     */
    private static final Map<String, String> MISPRINTED = new HashMap<>();

    static {
        MISPRINTED.put("W20200", "w20200");
        MISPRINTED.put("I33400", "i33400");
    }

    /**
     * 一个版本的编码表
     */
    private static final class Edition {
        /**
         * 全部行，按原文顺序（表 B.10 里重复出现的编码两行都在）
         */
        final List<Factor> rows = new ArrayList<>();
        /**
         * 不带通配位的编码，重复出现的取第一行
         */
        final Map<String, Factor> exact = new HashMap<>();
        /**
         * 带通配位的编码 → 匹配用的正则
         */
        final Map<Factor, Pattern> wildcards = new LinkedHashMap<>();
        final Map<String, List<CodeClass>> classes = new LinkedHashMap<>();

        void add(Factor f) {
            rows.add(f);
            if (f.isWildcard()) {
                wildcards.put(f, wildcardPattern(f.code));
            } else {
                exact.putIfAbsent(f.code, f);
            }
        }

        Factor find(String code) {
            Factor f = exact.get(code);
            if (f != null) {
                return f;
            }
            for (Map.Entry<Factor, Pattern> e : wildcards.entrySet()) {
                if (e.getValue().matcher(code).matches()) {
                    return e.getKey();
                }
            }
            return null;
        }
    }

    private static final Edition E2025 = new Edition();
    private static final Edition E2017 = new Edition();

    /**
     * 自定义因子
     */
    private static final Map<String, Factor> CUSTOM = new ConcurrentHashMap<>();

    static {
        load();
    }

    private Hj212Factors() {
    }

    /**
     * 登记一个和平台方约定好的自定义因子。和标准编码冲突时拒绝（2025、2017 两版都查，含通配编码）：
     * 自定义编码不能改变标准编码的含义
     */
    public static void register(String code, String name, String unit, int decimals) {
        Factor existing = standard(code);
        if (existing != null) {
            throw new IllegalArgumentException("自定义因子 " + code + " 和标准编码冲突：" + existing);
        }
        CUSTOM.put(code, new Factor(code, name, unit, decimals, true));
    }

    public static void unregister(String code) {
        CUSTOM.remove(code);
    }

    /**
     * 按 2025 版查，名称、单位、小数位都是 2025 版的。带通配位的编码按实际编码查（{@code get("d20105")} 返回 d205xx 这一条）
     *
     * @return 没登记的返回 null
     */
    public static Factor get(String code) {
        return get(code, Hj212Packet.VERSION_2025);
    }

    /**
     * 按指定版本查：{@link Hj212Packet#VERSION_2017}、{@link Hj212Packet#VERSION_2005} 取 2017 版的名称、单位、数据类型；
     * 2017 版没有的编码（比如 d、p 开头的）按 2025 版给，要区分可以用 {@link #isStandard(String, int)}。
     * 2025 及以后的版本号按 2025 版
     *
     * @return 没登记的返回 null
     */
    public static Factor get(String code, int version) {
        if (code == null) {
            return null;
        }
        String c = MISPRINTED.getOrDefault(code, code);
        Factor f = null;
        if (version < Hj212Packet.VERSION_2025) {
            f = E2017.find(c);
        }
        if (f == null) {
            f = E2025.find(c);
        }
        return f != null ? f : CUSTOM.get(code);
    }

    /**
     * 这个编码在不在该版本的附录 B 里（含通配编码，不含自定义）
     */
    public static boolean isStandard(String code, int version) {
        if (code == null) {
            return false;
        }
        return edition(version).find(MISPRINTED.getOrDefault(code, code)) != null;
    }

    /**
     * 该版本附录 B 的全部行，不含自定义因子。顺序：表 B.1、B.2、B.3、B.5、B.7、B.12、B.14，然后是 B.10，各表内同原文。
     * 表 B.10 里在水、气两段重复出现的编码（i13001 等）两行都在
     */
    public static List<Factor> all(int version) {
        return Collections.unmodifiableList(edition(version).rows);
    }

    /**
     * 附录 B 的分类表，不含预留扩充：B.4、B.6（e、g 编码第 2 位，处理工艺）、B.8、B.9（i 编码第 2、3 位）、
     * B.11（d 编码第 2 位）、B.13（p 编码第 2~3 位，行业）。2017 版只有 B.4、B.6、B.8、B.9
     */
    public static List<CodeClass> classes(String table, int version) {
        List<CodeClass> list = edition(version).classes.get(table);
        return list == null ? Collections.<CodeClass>emptyList() : Collections.unmodifiableList(list);
    }

    /**
     * 按 2025 版解释一个编码，通配位拆开说明，比如：
     * <ul>
     *     <li>{@code d20105} → 生产设施 A 相电流（A），设备号 05</li>
     *     <li>{@code e30101} → 传统活性污泥法：污水提升泵（A），设备号 01</li>
     *     <li>{@code p99101} → 其他行业（未发布工况标记规则行业）：其他行业生产工况标记，设备号 01</li>
     *     <li>{@code i23007} → 网络适配器物理地址，x=7</li>
     * </ul>
     *
     * @return 不认识的返回 null
     */
    public static String describe(String code) {
        Factor f = get(code);
        if (f == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        String prefix = classPrefix(f);
        if (prefix != null) {
            sb.append(prefix).append('：');
        }
        sb.append(f.name);
        if (hasUnit(f.unit) && !"年月日时分秒".equals(f.unit)) {
            sb.append('（').append(f.unit).append('）');
        }
        if (f.isWildcard()) {
            String actual = MISPRINTED.getOrDefault(code, code);
            if (f.code.endsWith("xx")) {
                sb.append("，设备号 ").append(actual.substring(4));
            } else {
                sb.append("，x=").append(actual.substring(5));
            }
        }
        return sb.toString();
    }

    /**
     * 是不是监测因子编码（而不是 i1xxxx 现场机信息编码之类）
     */
    public static boolean isFactorCode(String code) {
        if (code == null || code.isEmpty() || code.charAt(0) == 'i') {
            return false;
        }
        return CODE_2017.matcher(code).matches() || CODE_2025.matcher(code).matches() || NOISE.matcher(code).matches();
    }

    private static boolean hasUnit(String unit) {
        return !unit.isEmpty() && !"—".equals(unit) && !"无量纲".equals(unit);
    }

    private static Edition edition(int version) {
        return version < Hj212Packet.VERSION_2025 ? E2017 : E2025;
    }

    private static Factor standard(String code) {
        String c = MISPRINTED.getOrDefault(code, code);
        Factor f = E2025.find(c);
        return f != null ? f : E2017.find(c);
    }

    private static String classPrefix(Factor f) {
        switch (f.category) {
            case WASTEWATER_PROCESS:
                return className("B.4", f.code.substring(1, 2));
            case WASTE_GAS_PROCESS:
                return className("B.6", f.code.substring(1, 2));
            case PRODUCTION:
                return className("B.13", f.code.substring(1, 3));
            default:
                return null;
        }
    }

    private static String className(String table, String code) {
        for (CodeClass c : classes(table, Hj212Packet.VERSION_2025)) {
            if (c.code.equals(code)) {
                return c.name;
            }
        }
        return null;
    }

    /**
     * 通配位的取值：xx 是设备编号 01～99；x 取 0～9，只有 i2300x（网络适配器编号）取 7～9
     */
    private static Pattern wildcardPattern(String code) {
        if (code.endsWith("xx")) {
            return Pattern.compile(Pattern.quote(code.substring(0, 4)) + "(0[1-9]|[1-9][0-9])");
        }
        String digit = "i2300x".equals(code) ? "[7-9]" : "[0-9]";
        return Pattern.compile(Pattern.quote(code.substring(0, 5)) + digit);
    }

    private static Category category(String table) {
        switch (table) {
            case "B.1":
                return Category.WATER;
            case "B.2":
                return Category.GAS;
            case "B.3":
                return Category.NOISE;
            case "B.5":
                return Category.WASTEWATER_PROCESS;
            case "B.7":
                return Category.WASTE_GAS_PROCESS;
            case "B.10":
                return Category.SITE_INFO;
            case "B.12":
                return Category.ELECTRICITY;
            case "B.14":
                return Category.PRODUCTION;
            default:
                return Category.OTHER;
        }
    }

    // ---------------------------------------------------------------- 加载

    private static void load() {
        for (Map<String, String> r : readCsv("factors-2025.csv")) {
            E2025.add(factor(r));
        }
        for (Map<String, String> r : readCsv("site-info-2025.csv")) {
            E2025.add(factor(r));
        }
        for (Map<String, String> r : readCsv("classes.csv")) {
            Edition e = "2017".equals(r.get("edition")) ? E2017 : E2025;
            e.classes.computeIfAbsent(r.get("table"), k -> new ArrayList<>())
                    .add(new CodeClass(r.get("table"), r.get("code"), r.get("name"), r.get("nameEn"), r.get("group")));
        }
        load2017();
    }

    /**
     * 2017 版 = 2025 版去掉 NEW2025 的编码，CHANGED 的行换成 2017 版的，ONLY2017 的接在同一张表后面。
     * 2025 版表 B.10 里重复出现的编码，2017 版只留一行
     */
    private static void load2017() {
        Map<String, Factor> changed = new HashMap<>();
        Map<String, List<Factor>> only = new LinkedHashMap<>();
        Set<String> absent = new HashSet<>();
        List<Map<String, String>> rows = new ArrayList<>(readCsv("factors-2017.csv"));
        rows.addAll(readCsv("site-info-2017.csv"));
        for (Map<String, String> r : rows) {
            String diff = r.get("diff");
            String code = r.get("code");
            switch (diff) {
                case "NEW2025":
                    absent.add(code);
                    break;
                case "CHANGED":
                    changed.put(code, factor(r));
                    break;
                case "ONLY2017":
                    only.computeIfAbsent(r.get("table"), k -> new ArrayList<>()).add(factor(r));
                    break;
                case "DUPLICATE":
                    // 原文重复印出的编码，只做记录，不参与查找
                    break;
                default:
                    throw new IllegalStateException("2017 版差异表里的 diff 不认识：" + diff);
            }
        }
        Set<String> added = new HashSet<>();
        String table = null;
        for (Factor f : E2025.rows) {
            if (table != null && !table.equals(f.table)) {
                addAll(only.remove(table));
            }
            table = f.table;
            if (absent.contains(f.code) || !added.add(f.code)) {
                continue;
            }
            Factor c = changed.get(f.code);
            E2017.add(c != null ? c : f);
        }
        addAll(only.remove(table));
        for (List<Factor> rest : only.values()) {
            addAll(rest);
        }
    }

    private static void addAll(List<Factor> list) {
        if (list != null) {
            list.forEach(E2017::add);
        }
    }

    private static Factor factor(Map<String, String> r) {
        String table = r.get("table");
        return new Factor(r.get("code"), r.get("name"), r.getOrDefault("nameEn", ""), r.getOrDefault("unit", ""),
                r.getOrDefault("emissionUnit", ""), r.getOrDefault("dataType", ""), r.getOrDefault("code2005", ""), table,
                category(table), r.getOrDefault("section", ""), r.getOrDefault("description", ""),
                r.getOrDefault("note", ""), false);
    }

    /**
     * 读 {@code hj212/} 下的 CSV：# 开头的是说明，第一行非说明的是表头；字段含逗号、引号的用双引号括起来
     */
    static List<Map<String, String>> readCsv(String name) {
        String path = "/hj212/" + name;
        InputStream in = Hj212Factors.class.getResourceAsStream(path);
        if (in == null) {
            throw new IllegalStateException("缺少资源文件 " + path);
        }
        List<Map<String, String>> rows = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            List<String> header = null;
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                List<String> cells = splitCsv(line);
                if (header == null) {
                    header = cells;
                    continue;
                }
                if (cells.size() != header.size()) {
                    throw new IllegalStateException(path + " 列数不对：" + line);
                }
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 0; i < header.size(); i++) {
                    row.put(header.get(i), cells.get(i));
                }
                rows.add(row);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return rows;
    }

    private static List<String> splitCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        sb.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    sb.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                cells.add(sb.toString());
                sb.setLength(0);
            } else {
                sb.append(c);
            }
        }
        cells.add(sb.toString());
        return cells;
    }
}
