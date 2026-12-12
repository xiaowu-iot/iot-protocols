package io.github.xiaowuiot.protocol.hj212;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * 数据标记（xxx-Flag）按版本、介质给名称和有效性。
 * <ul>
 *     <li>2017 版表 8：N 正常、F 停运、M 维护、S 手工输入、D 故障、C 校准、T 超过测量上限、B 通讯异常。
 *     原文没有规定有效性，沿用库一直以来的约定（N、S、T、Sr、未标记算有效），以免改变已有平台的统计结果</li>
 *     <li>2025 版分两张表：表 10 自动监测设备标记（N 数据有效、D 故障、C 校准、M 日常维护、T 超量程、Td 关键工况参数故障），
 *     表 11 生产工况标记（N 正常运行、St / Stc / Sth 启动、Sd 停炉（机）、B 闷炉、F 停运 / 停排、Sr 故障 / 事故）。
 *     S 已删除；B 的含义和 2017 版完全不同</li>
 *     <li>2005 版按 2017 版处理</li>
 * </ul>
 * 生产工况标记也出现在 p 编码的 Rtd 值里（2025 C.36 {@code p99101-Rtd=St}），本类的方法对这类值同样适用。
 */
public final class Hj212Flags {

    private Hj212Flags() {
    }

    /**
     * 监测介质：F 在废气叫停运、在废水叫停排；T 超量程在废气可以按量程上限修正后算有效
     */
    public enum Medium {
        WATER, GAS, NOISE, OTHER;

        /**
         * 按系统编码（ST，2025 表 7）判断介质
         */
        public static Medium fromSt(String st) {
            if (st == null) {
                return OTHER;
            }
            switch (st) {
                case "21":
                case "24":
                case "26":
                case "32":
                case "33":
                case "34":
                case "43":
                    return WATER;
                case "22":
                case "27":
                case "31":
                case "39":
                case "42":
                case "51":
                    return GAS;
                case "23":
                case "36":
                    return NOISE;
                default:
                    return OTHER;
            }
        }
    }

    /**
     * 标记属于哪张表
     */
    public enum Kind {
        /** 自动监测设备标记（2025 表 10，2017 表 8） */
        DEVICE,
        /** 生产工况标记（2025 表 11） */
        PRODUCTION,
        UNKNOWN
    }

    public enum Validity {
        /** 有效数据 */
        VALID,
        /** 修正后有效：2025 版废气超量程（T），8.1.1 b）上位机以工作量程上限值作为有效数据 */
        VALID_AFTER_CORRECTION,
        /** 无效数据。统计时段内没有有效数据时，全部无效数据参与统计（8.1.1 e）、8.2.1 d）） */
        INVALID,
        /** 不参与统计：停运（8.1.1 e）、停排（8.2.1 f）） */
        EXCLUDED,
        /** 生产工况状态（启停炉、闷炉），由业务按行业规则判断 */
        PRODUCTION_STATE,
        /** 没有标记：2025 版由上位机按附录 G 判定 */
        UNMARKED,
        /** 这个版本里没有这个标记 */
        UNKNOWN
    }

    /**
     * 标记的名称，用原文的叫法
     */
    public static String name(String flag, int version, Medium medium) {
        if (flag == null) {
            return "未标记";
        }
        if (version >= Hj212Packet.VERSION_2025) {
            switch (flag) {
                case "N":
                    return "数据有效 / 正常运行";
                case "D":
                    return "故障";
                case "C":
                    return "校准";
                case "M":
                    return "日常维护";
                case "T":
                    return "超量程";
                case "Td":
                    return "关键工况参数故障";
                case "St":
                    return "启动";
                case "Stc":
                    return "冷启动";
                case "Sth":
                    return "热启动";
                case "Sd":
                    return "停炉（机）";
                case "B":
                    return "闷炉";
                case "F":
                    return medium == Medium.GAS ? "停运" : medium == Medium.WATER ? "停排" : "停运 / 停排";
                case "Sr":
                    return "故障 / 事故";
                default:
                    return "未知标记 " + flag;
            }
        }
        switch (flag) {
            case "N":
                return "仪器仪表工作正常";
            case "F":
                return "仪器仪表停运";
            case "M":
                return "维护期间";
            case "S":
                return "手工输入的设定值";
            case "D":
                return "故障";
            case "C":
                return "校准状态";
            case "T":
                return "采样数值超过测量上限";
            case "B":
                return "与数采仪通讯异常";
            default:
                return "未知标记 " + flag;
        }
    }

    /**
     * 标记的有效性，见 {@link Validity}
     */
    public static Validity validity(String flag, int version, Medium medium) {
        if (version >= Hj212Packet.VERSION_2025) {
            if (flag == null) {
                return Validity.UNMARKED;
            }
            switch (flag) {
                case "N":
                case "Sr":
                    return Validity.VALID;
                case "D":
                case "C":
                case "M":
                case "Td":
                    return Validity.INVALID;
                case "T":
                    return medium == Medium.GAS ? Validity.VALID_AFTER_CORRECTION : Validity.INVALID;
                case "F":
                    return Validity.EXCLUDED;
                case "St":
                case "Stc":
                case "Sth":
                case "Sd":
                case "B":
                    return Validity.PRODUCTION_STATE;
                default:
                    return Validity.UNKNOWN;
            }
        }
        if (flag == null) {
            return Validity.VALID;
        }
        switch (flag) {
            case "N":
            case "S":
            case "T":
            case "Sr":
                return Validity.VALID;
            case "F":
                return Validity.EXCLUDED;
            case "M":
            case "D":
            case "C":
            case "B":
                return Validity.INVALID;
            default:
                return Validity.UNKNOWN;
        }
    }

    public static Kind kind(String flag, int version) {
        if (flag == null) {
            return Kind.UNKNOWN;
        }
        if (version >= Hj212Packet.VERSION_2025) {
            switch (flag) {
                case "N":
                case "D":
                case "C":
                case "M":
                case "T":
                case "Td":
                    return Kind.DEVICE;
                case "St":
                case "Stc":
                case "Sth":
                case "Sd":
                case "B":
                case "F":
                case "Sr":
                    return Kind.PRODUCTION;
                default:
                    return Kind.UNKNOWN;
            }
        }
        switch (flag) {
            case "N":
            case "F":
            case "M":
            case "S":
            case "D":
            case "C":
            case "T":
            case "B":
                return Kind.DEVICE;
            default:
                return Kind.UNKNOWN;
        }
    }

    /**
     * 2025 版 6.7.4.1：多种维护标记标记时间相同时的优先级，D &gt; C &gt; M &gt; T &gt; Td，数越大越优先；其他标记为 0
     */
    public static int priority(String flag) {
        if (flag == null) {
            return 0;
        }
        switch (flag) {
            case "D":
                return 5;
            case "C":
                return 4;
            case "M":
                return 3;
            case "T":
                return 2;
            case "Td":
                return 1;
            default:
                return 0;
        }
    }

    /**
     * 统计时段内哪些数据参与统计（8.1.1 e）、8.2.1 d））：先去掉不参与统计的（停运、停排）；
     * 剩下的有有效数据就只取有效的（含修正后有效）；一个有效的都没有时取全部无效数据。
     * 未标记（2025 版）、生产工况状态、未知标记不参与选取，调用方应先按附录 G、行业规则判定后再传进来
     */
    public static <T> List<T> selectForStatistics(List<T> items, Function<T, String> flagOf, int version, Medium medium) {
        List<T> valid = new ArrayList<>();
        List<T> invalid = new ArrayList<>();
        for (T item : items) {
            switch (validity(flagOf.apply(item), version, medium)) {
                case VALID:
                case VALID_AFTER_CORRECTION:
                    valid.add(item);
                    break;
                case INVALID:
                    invalid.add(item);
                    break;
                default:
                    break;
            }
        }
        return valid.isEmpty() ? invalid : valid;
    }
}
