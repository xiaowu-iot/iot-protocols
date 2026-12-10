package io.github.xiaowuiot.protocol.hj212;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 2005 版、2017 版、2025 版的识别与转换。
 * <p>
 * 很多地方还有大量 2005 版的数采仪在运行，同一个平台上几个版本并存是常态。几版的帧格式、CRC 一样，主要差别：
 * <ul>
 *     <li>版本号：写在 Flag 的 bit2~7，2005 版是 0，2017 版是 1，2025 版是 2。
 *     所以 2017 版的 Flag 是 4~7，2025 版是 8~11（bit0 要不要应答，bit1 是否分包）</li>
 *     <li>MN：2017 版 24 位，2005 版 14 位；2025 版也是 24 位，但改叫"数采仪入网编码"，由上位机按硬件指纹分配（命令 1001 / 1002）</li>
 *     <li>因子编码：2017 版是"字母 + 5 位数字"（w01018），2005 版是两三位的编码（011）。
 *     2025 版沿用 2017 版的编码，另外新增用电（d 开头）、关键生产工况（p 开头）两类参数</li>
 *     <li>2025 版还新增了数据段加密（SM4）、补传标志 RF、心跳包、最长 3 位的数据标记，见 {@link Hj212Crypto}、{@link Hj212Commands}</li>
 * </ul>
 * 平台内部统一按 2017 / 2025 版的编码处理，2005 版的数据进来时先转换，同时保留原始编码，方便排查。
 * 2005 版编码的对照取自 2025 版附录 B 表 B.1、B.2 的"原编码"一栏（水 49 个、气 45 个）：
 * 水是 3 位数字和 B01，气是 2 位数字、B02、S01~S08，两张表没有重复的原编码，所以不知道 ST 时合在一起查也不会错。
 */
public final class Hj212Versions {

    public static final String V2005 = "2005";
    public static final String V2017 = "2017";
    public static final String V2025 = "2025";

    /**
     * 水类系统编码（表 7）：地表水、地下水、海水质量监测，地表水体、地下水体、海洋环境污染源，废水工况监控
     */
    private static final Set<String> WATER_ST = new HashSet<>(Arrays.asList("21", "24", "26", "32", "33", "34", "43"));
    /**
     * 气类系统编码（表 7）：环境空气、挥发性有机物监测，大气环境污染源，工地扬尘，废气工况监控，温室气体
     */
    private static final Set<String> GAS_ST = new HashSet<>(Arrays.asList("22", "27", "31", "39", "42", "51"));

    private static final Map<String, String> WATER_2005 = new LinkedHashMap<>();
    private static final Map<String, String> GAS_2005 = new LinkedHashMap<>();
    private static final Map<String, String> CODES_2005 = new LinkedHashMap<>();

    static {
        for (Hj212Factors.Factor f : Hj212Factors.all(Hj212Packet.VERSION_2025)) {
            if (f.code2005.isEmpty()) {
                continue;
            }
            if (f.category == Hj212Factors.Category.WATER) {
                WATER_2005.put(f.code2005, f.code);
            } else if (f.category == Hj212Factors.Category.GAS) {
                GAS_2005.put(f.code2005, f.code);
            }
        }
        CODES_2005.putAll(WATER_2005);
        CODES_2005.putAll(GAS_2005);
    }

    private Hj212Versions() {
    }

    /**
     * 判断版本：先看 Flag 里的版本号，再看 MN 长度。都不像 2017 / 2025 版才判为 2005 版。
     * Flag 版本号 3 及以上（以后的新版本）返回 {@code "unknown(n)"}
     */
    public static String detect(Hj212Packet p) {
        int v = detectVersion(p);
        switch (v) {
            case Hj212Packet.VERSION_2025:
                return V2025;
            case Hj212Packet.VERSION_2017:
                return V2017;
            case Hj212Packet.VERSION_2005:
                return V2005;
            default:
                return "unknown(" + v + ")";
        }
    }

    /**
     * 判断版本，返回 {@link Hj212Packet#VERSION_2005}、{@link Hj212Packet#VERSION_2017}、{@link Hj212Packet#VERSION_2025}，
     * Flag 版本号 3 及以上原样返回。Flag 版本号是 0 但 MN 有 24 位的，按 2017 版
     */
    public static int detectVersion(Hj212Packet p) {
        int v = p.version();
        if (v >= Hj212Packet.VERSION_2017) {
            return v;
        }
        return p.getMn() != null && p.getMn().length() == 24 ? Hj212Packet.VERSION_2017 : Hj212Packet.VERSION_2005;
    }

    /**
     * 2005 版的因子编码换成 2017 版，不区分水、气。对照表里没有的保留原编码
     */
    public static String toCode2017(String code2005) {
        return CODES_2005.getOrDefault(code2005, code2005);
    }

    /**
     * 2005 版的因子编码换成 2017 版，按系统编码 ST 选水表（21、24、26、32、33、34、43）或气表（22、27、31、39、42、51），
     * 其他 ST 两张表合在一起查。对照表里没有的保留原编码
     */
    public static String toCode2017(String code2005, String st) {
        Map<String, String> table = WATER_ST.contains(st) ? WATER_2005 : GAS_ST.contains(st) ? GAS_2005 : CODES_2005;
        return table.getOrDefault(code2005, code2005);
    }

    /**
     * 2005 版原编码 → 2017 版编码，水、气合在一起
     */
    public static Map<String, String> codeTable() {
        return Collections.unmodifiableMap(CODES_2005);
    }

    /**
     * 把 2005 版的包转成 2017 版的因子编码（按包里的 ST 选水表或气表）。返回新包，原包不变
     *
     * @param originalCodes 输出参数：2017 编码 → 2005 原始编码
     */
    public static Hj212Packet normalize(Hj212Packet p, Map<String, String> originalCodes) {
        if (!V2005.equals(detect(p))) {
            return p;
        }
        Hj212Packet n = new Hj212Packet().setQn(p.getQn()).setSt(p.getSt()).setCn(p.getCn()).setPw(p.getPw())
                .setMn(p.getMn()).setFlag(p.getFlag()).setPnum(p.getPnum()).setPno(p.getPno()).setRefill(p.isRefill());
        p.getParams().forEach(n::putParam);
        Map<String, String> mapped = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, String>> f : p.getFactors().entrySet()) {
            String code = toCode2017(f.getKey(), p.getSt());
            if (!code.equals(f.getKey())) {
                mapped.put(code, f.getKey());
            }
            f.getValue().forEach((k, v) -> n.putFactor(code, k, v));
        }
        if (originalCodes != null) {
            originalCodes.putAll(mapped);
        }
        if (p.isRequested()) {
            n.markRequested();
        }
        return n;
    }
}
