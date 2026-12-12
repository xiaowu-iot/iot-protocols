package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.Hj212Flags.Kind;
import io.github.xiaowuiot.protocol.hj212.Hj212Flags.Medium;
import io.github.xiaowuiot.protocol.hj212.Hj212Flags.Validity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据标记：2017 表 8，2025 表 10、表 11，统计选取按 8.1.1 e）、8.2.1 d）
 */
class FlagsTest {

    /**
     * 标记、版本、水的名称、气的名称、水的有效性、气的有效性、种类
     */
    private static final Object[][] TABLE = {
            // ---- 2017 表 8（有效性沿用库的约定）----
            {null, 1, "未标记", "未标记", Validity.VALID, Validity.VALID, Kind.UNKNOWN},
            {"N", 1, "仪器仪表工作正常", "仪器仪表工作正常", Validity.VALID, Validity.VALID, Kind.DEVICE},
            {"F", 1, "仪器仪表停运", "仪器仪表停运", Validity.EXCLUDED, Validity.EXCLUDED, Kind.DEVICE},
            {"M", 1, "维护期间", "维护期间", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"S", 1, "手工输入的设定值", "手工输入的设定值", Validity.VALID, Validity.VALID, Kind.DEVICE},
            {"D", 1, "故障", "故障", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"C", 1, "校准状态", "校准状态", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"T", 1, "采样数值超过测量上限", "采样数值超过测量上限", Validity.VALID, Validity.VALID, Kind.DEVICE},
            {"B", 1, "与数采仪通讯异常", "与数采仪通讯异常", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"Td", 1, "未知标记 Td", "未知标记 Td", Validity.UNKNOWN, Validity.UNKNOWN, Kind.UNKNOWN},
            {"St", 1, "未知标记 St", "未知标记 St", Validity.UNKNOWN, Validity.UNKNOWN, Kind.UNKNOWN},
            {"Stc", 1, "未知标记 Stc", "未知标记 Stc", Validity.UNKNOWN, Validity.UNKNOWN, Kind.UNKNOWN},
            {"Sth", 1, "未知标记 Sth", "未知标记 Sth", Validity.UNKNOWN, Validity.UNKNOWN, Kind.UNKNOWN},
            {"Sd", 1, "未知标记 Sd", "未知标记 Sd", Validity.UNKNOWN, Validity.UNKNOWN, Kind.UNKNOWN},
            {"Sr", 1, "未知标记 Sr", "未知标记 Sr", Validity.VALID, Validity.VALID, Kind.UNKNOWN},
            // ---- 2025 表 10、表 11 ----
            {null, 2, "未标记", "未标记", Validity.UNMARKED, Validity.UNMARKED, Kind.UNKNOWN},
            {"N", 2, "数据有效 / 正常运行", "数据有效 / 正常运行", Validity.VALID, Validity.VALID, Kind.DEVICE},
            {"F", 2, "停排", "停运", Validity.EXCLUDED, Validity.EXCLUDED, Kind.PRODUCTION},
            {"M", 2, "日常维护", "日常维护", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"S", 2, "未知标记 S", "未知标记 S", Validity.UNKNOWN, Validity.UNKNOWN, Kind.UNKNOWN},
            {"D", 2, "故障", "故障", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"C", 2, "校准", "校准", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"T", 2, "超量程", "超量程", Validity.INVALID, Validity.VALID_AFTER_CORRECTION, Kind.DEVICE},
            {"B", 2, "闷炉", "闷炉", Validity.PRODUCTION_STATE, Validity.PRODUCTION_STATE, Kind.PRODUCTION},
            {"Td", 2, "关键工况参数故障", "关键工况参数故障", Validity.INVALID, Validity.INVALID, Kind.DEVICE},
            {"St", 2, "启动", "启动", Validity.PRODUCTION_STATE, Validity.PRODUCTION_STATE, Kind.PRODUCTION},
            {"Stc", 2, "冷启动", "冷启动", Validity.PRODUCTION_STATE, Validity.PRODUCTION_STATE, Kind.PRODUCTION},
            {"Sth", 2, "热启动", "热启动", Validity.PRODUCTION_STATE, Validity.PRODUCTION_STATE, Kind.PRODUCTION},
            {"Sd", 2, "停炉（机）", "停炉（机）", Validity.PRODUCTION_STATE, Validity.PRODUCTION_STATE, Kind.PRODUCTION},
            {"Sr", 2, "故障 / 事故", "故障 / 事故", Validity.VALID, Validity.VALID, Kind.PRODUCTION},
    };

    static List<Arguments> cases() {
        List<Arguments> out = new ArrayList<>();
        for (Object[] r : TABLE) {
            out.add(Arguments.of(r[0], r[1], Medium.WATER, r[2], r[4], r[6]));
            out.add(Arguments.of(r[0], r[1], Medium.GAS, r[3], r[5], r[6]));
        }
        return out;
    }

    @ParameterizedTest(name = "{0} 版本={1} {2} → {3} {4} {5}")
    @MethodSource("cases")
    void flag(String flag, int version, Medium medium, String name, Validity validity, Kind kind) {
        assertEquals(name, Hj212Flags.name(flag, version, medium));
        assertEquals(validity, Hj212Flags.validity(flag, version, medium));
        assertEquals(kind, Hj212Flags.kind(flag, version));
        // 2005 按 2017
        if (version == Hj212Packet.VERSION_2017) {
            assertEquals(validity, Hj212Flags.validity(flag, Hj212Packet.VERSION_2005, medium));
        }
    }

    @Test
    void priority2025() {
        List<String> flags = new ArrayList<>(Arrays.asList("Td", "M", "D", "T", "C"));
        flags.sort((a, b) -> Hj212Flags.priority(b) - Hj212Flags.priority(a));
        assertEquals(Arrays.asList("D", "C", "M", "T", "Td"), flags);
        assertEquals(0, Hj212Flags.priority("N"));
        assertEquals(0, Hj212Flags.priority(null));
    }

    private static final Function<String, String> SELF = s -> s;

    /**
     * 有有效数据：只取有效的（含废气超量程修正后有效），停运的不参与
     */
    @Test
    void selectValidOnly() {
        List<String> flags = Arrays.asList("N", "D", "T", "F", "N");
        assertEquals(Arrays.asList("N", "T", "N"), Hj212Flags.selectForStatistics(flags, SELF, 2, Medium.GAS));
        assertEquals(Arrays.asList("N", "N"), Hj212Flags.selectForStatistics(flags, SELF, 2, Medium.WATER));
    }

    /**
     * 一个有效的都没有：全部无效数据参与统计，停运的照样不参与
     */
    @Test
    void selectAllInvalidWhenNoValid() {
        List<String> flags = Arrays.asList("D", "C", "F", "M");
        assertEquals(Arrays.asList("D", "C", "M"), Hj212Flags.selectForStatistics(flags, SELF, 2, Medium.WATER));
    }

    @Test
    void selectNothingWhenAllStopped() {
        assertEquals(Collections.emptyList(), Hj212Flags.selectForStatistics(Arrays.asList("F", "F"), SELF, 2, Medium.GAS));
    }

    @Test
    void mediumFromSt() {
        assertEquals(Medium.WATER, Medium.fromSt("32"));
        assertEquals(Medium.WATER, Medium.fromSt("21"));
        assertEquals(Medium.GAS, Medium.fromSt("31"));
        assertEquals(Medium.GAS, Medium.fromSt("22"));
        assertEquals(Medium.NOISE, Medium.fromSt("23"));
        assertEquals(Medium.OTHER, Medium.fromSt("44"));
        assertEquals(Medium.OTHER, Medium.fromSt(null));
    }

    /**
     * 生产工况标记也出现在 p 编码的 Rtd 值里（2025 C.36 p99101-Rtd=St）
     */
    @Test
    void productionFlagInRtdValue() {
        Hj212Packet p = Hj212Format.parse(LenientParseTest.row("2025", "C.36", 1).norm);
        String v = p.getFactors().get("p99101").get("Rtd");
        assertEquals("启动", Hj212Flags.name(v, p.version(), Medium.fromSt(p.getSt())));
        assertEquals(Kind.PRODUCTION, Hj212Flags.kind(v, p.version()));
    }

    /**
     * 旧方法旧语义不变
     */
    @Test
    @SuppressWarnings("deprecation")
    void legacyMethods() {
        assertTrue(Hj212Commands.isValidFlag(null));
        assertTrue(Hj212Commands.isValidFlag("N"));
        assertTrue(Hj212Commands.isValidFlag("T"));
        assertTrue(Hj212Commands.isValidFlag("S"));
        assertTrue(Hj212Commands.isValidFlag("Sr"));
        assertFalse(Hj212Commands.isValidFlag("F"));
        assertFalse(Hj212Commands.isValidFlag("D"));
        assertFalse(Hj212Commands.isValidFlag("Td"));
        assertFalse(Hj212Commands.isValidFlag("Sd"));
        assertEquals("停运", Hj212Commands.flagName("F"));
        assertEquals("超限", Hj212Commands.flagName("T"));
        assertEquals("通讯异常", Hj212Commands.flagName("B"));
        assertEquals("闷炉", Hj212Commands.flagName("B", Hj212Packet.VERSION_2025));
        assertEquals("超量程", Hj212Commands.flagName("T", Hj212Packet.VERSION_2025));
    }
}
