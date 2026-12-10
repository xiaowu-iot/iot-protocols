package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.Hj212Factors.Category;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors.Factor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static io.github.xiaowuiot.protocol.hj212.Hj212Packet.VERSION_2005;
import static io.github.xiaowuiot.protocol.hj212.Hj212Packet.VERSION_2017;
import static io.github.xiaowuiot.protocol.hj212.Hj212Packet.VERSION_2025;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 附录 B 编码表：行数、重点行、通配编码、2017 版差异、2005 原编码
 */
class FactorsTest {

    @AfterEach
    void tearDown() {
        Hj212Factors.unregister("w99901");
    }

    private static Map<String, Long> countByTable(int version) {
        return Hj212Factors.all(version).stream()
                .collect(Collectors.groupingBy(f -> f.table, LinkedHashMap::new, Collectors.counting()));
    }

    @Test
    void rowCounts2025() {
        Map<String, Long> n = countByTable(VERSION_2025);
        assertEquals(68L, n.get("B.1"));
        assertEquals(125L, n.get("B.2"));
        assertEquals(13L, n.get("B.3"));
        assertEquals(91L, n.get("B.5"));
        assertEquals(55L, n.get("B.7"));
        assertEquals(176L, n.get("B.10"));
        assertEquals(27L, n.get("B.12"));
        assertEquals(45L, n.get("B.14"));
        assertEquals(600, Hj212Factors.all(VERSION_2025).size());
        // 表的顺序：B.1、B.2、B.3、B.5、B.7、B.12、B.14、B.10
        assertEquals(Arrays.asList("B.1", "B.2", "B.3", "B.5", "B.7", "B.12", "B.14", "B.10"), Arrays.asList(n.keySet().toArray()));

        assertEquals(9, Hj212Factors.classes("B.4", VERSION_2025).size());
        assertEquals(7, Hj212Factors.classes("B.6", VERSION_2025).size());
        assertEquals(8, Hj212Factors.classes("B.8", VERSION_2025).size());
        assertEquals(3, Hj212Factors.classes("B.9", VERSION_2025).size());
        assertEquals(3, Hj212Factors.classes("B.11", VERSION_2025).size());
        assertEquals(8, Hj212Factors.classes("B.13", VERSION_2025).size());
    }

    @Test
    void rowCounts2017() {
        Map<String, Long> n = countByTable(VERSION_2017);
        assertEquals(63L, n.get("B.1"));
        assertEquals(121L, n.get("B.2"));
        assertEquals(12L, n.get("B.3"));
        // 原文 e701xx、g119xx 各印了两次，重复的一行不算
        assertEquals(89L, n.get("B.5"));
        assertEquals(54L, n.get("B.7"));
        assertEquals(38L, n.get("B.10"));
        assertNull(n.get("B.12"));
        assertNull(n.get("B.14"));
        assertEquals(6, Hj212Factors.classes("B.6", VERSION_2017).size());
        assertEquals(3, Hj212Factors.classes("B.8", VERSION_2017).size());
        assertTrue(Hj212Factors.classes("B.13", VERSION_2017).isEmpty());
        // 2005 版没有编码表，按 2017 版
        assertEquals(Hj212Factors.all(VERSION_2017), Hj212Factors.all(VERSION_2005));
        assertEquals(377, Hj212Factors.all(VERSION_2017).size());
    }

    /**
     * 只有表 B.10 的水、气两段有重复编码，其余编码唯一
     */
    @Test
    void codesUniqueExceptSiteInfoSections() {
        Set<String> seen = new HashSet<>();
        Set<String> dup = new TreeSet<>();
        for (Factor f : Hj212Factors.all(VERSION_2025)) {
            if (!seen.add(f.code)) {
                dup.add(f.code);
            }
        }
        assertEquals(new TreeSet<>(Arrays.asList("i13001", "i13002", "i13013", "i13014", "i13015", "i13016",
                "i13037", "i13038", "i13039")), dup);
        assertEquals("水质自动监测现场仪器仪表参数", Hj212Factors.get("i13013").section);
        List<Factor> i13013 = Hj212Factors.all(VERSION_2025).stream().filter(f -> f.code.equals("i13013"))
                .collect(Collectors.toList());
        assertEquals("废气自动监测现场仪器仪表参数", i13013.get(1).section);
        assertTrue(i13013.get(1).description.contains("颗粒物"));
    }

    @Test
    void everyRowComplete() {
        for (int v : new int[]{VERSION_2025, VERSION_2017}) {
            for (Factor f : Hj212Factors.all(v)) {
                assertFalse(f.name.isEmpty(), f.code);
                assertFalse(f.nameEn.isEmpty(), f.code);
                assertFalse(f.custom, f.code);
                assertTrue(f.code.matches("[a-z][0-9a-z]{5}|L[0-9A-Za-z]{1,3}"), f.code);
                assertTrue(f.category != Category.OTHER, f.code);
                if (f.isNumeric()) {
                    assertTrue(f.integerDigits > 0, f.code);
                }
            }
        }
    }

    /**
     * 修订设计 4.7 节的重点行：编码、名称、单位、数据类型、原编码，2025 / 2017 两版
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "w21003|氨氮|mg/L|kg|N4.3|060|氨氮|N4.2",
            "a21026|二氧化硫|mg/m³|kg|N5.2|02|二氧化硫|N5.2",
            "a21002|氮氧化物|mg/m³|kg|N4.2|03|氮氧化物|N5.1",
            "a19001|氧含量|%||N2.2|S01|氧气含量|N3.1",
            "a34013|颗粒物（烟尘）|mg/m³|kg|N4.1|01|烟尘|N4",
            "w00000|废水流量|L/s|m³|N5.2|B01|污水|N5.2",
            "w21011|总磷|mg/L|kg|N3.3|101|总磷|N3.2",
            "w01018|化学需氧量|mg/L|kg|N5.1|011|化学需氧量|N5.1",
            "w01001|pH 值|无量纲||N2.2|001|pH 值|N2.2",
    })
    void keyRows(String code, String name, String unit, String emission, String type, String code2005,
                 String name2017, String type2017) {
        Factor f = Hj212Factors.get(code);
        assertEquals(name, f.name);
        assertEquals(unit, f.unit);
        assertEquals(emission == null ? "" : emission, f.emissionUnit);
        assertEquals(type, f.dataType);
        assertEquals(code2005, f.code2005);
        Factor old = Hj212Factors.get(code, VERSION_2017);
        assertEquals(name2017, old.name);
        assertEquals(type2017, old.dataType);
        assertEquals(code2005, old.code2005);
        assertSame(old, Hj212Factors.get(code, VERSION_2005));
    }

    @Test
    void dataTypeParsed() {
        Factor nh3 = Hj212Factors.get("w21003");
        assertEquals(4, nh3.integerDigits);
        assertEquals(3, nh3.decimals);
        assertEquals(2, Hj212Factors.get("w21003", VERSION_2017).decimals);
        assertEquals(0, Hj212Factors.get("a34013", VERSION_2017).decimals);
        assertEquals(12, Hj212Factors.get("p10201").integerDigits);
        Factor sn = Hj212Factors.get("i23005");
        assertEquals("C24", sn.dataType);
        assertFalse(sn.isNumeric());
        assertEquals(0, sn.decimals);
        assertEquals("YYYYMMDDhhmmss", Hj212Factors.get("i13015").dataType);
        // 原文没有数据类型的行
        assertEquals("", Hj212Factors.get("a34011").dataType);
        assertEquals("t/km²•m", Hj212Factors.get("a34011").unit);
        assertEquals("—", Hj212Factors.get("a01911").unit);
        assertEquals("μS/cm", Hj212Factors.get("w01014").unit);
        assertEquals("Electrical conductivity", Hj212Factors.get("w01014").nameEn);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "d20105|d201xx|生产设施 A 相电流（A），设备号 05",
            "d30599|d305xx|污染治理设施总正向有功电能示值（kW·h），设备号 99",
            "p99101|p991xx|其他行业（未发布工况标记规则行业）：其他行业生产工况标记，设备号 01",
            "p11a01|p11axx|加油站：是否达标（是 1、否 0），设备号 01",
            "p10102|p101xx|火力发电：锅炉/燃气轮机工况标记，设备号 02",
            "e30101|e301xx|传统活性污泥法：污水提升泵（A），设备号 01",
            "g11901|g119xx|湿法脱硫（石灰石/石灰-石膏法）：入口二氧化硫 SO2（mg/m³），设备号 01",
            "w19111|w1911x|产品产量，x=1",
            "a01910|a0191x|产品产量，x=0",
            "i23007|i2300x|网络适配器物理地址，x=7",
            "i23009|i2300x|网络适配器物理地址，x=9",
            "i13065|i1306x|校准液浓度（mg/L），x=5",
            "i33312|i3331x|焚烧炉断面（区域）1 温度（℃），x=2",
    })
    void wildcards(String code, String tableCode, String description) {
        Factor f = Hj212Factors.get(code);
        assertNotNull(f, code);
        assertEquals(tableCode, f.code);
        assertTrue(f.isWildcard());
        assertEquals(description, Hj212Factors.describe(code));
    }

    @Test
    void wildcardBounds() {
        // 设备号 00 不合法；i2300x 的 x 只取 7~9
        assertNull(Hj212Factors.get("d20100"));
        assertNull(Hj212Factors.get("i23002"));
        assertNull(Hj212Factors.get("d40101"));
        assertNull(Hj212Factors.describe("w88123"));
        assertFalse(Hj212Factors.get("LMx").isWildcard());
        assertEquals("最大的瞬时声级（dB）", Hj212Factors.describe("LMx"));
        assertEquals("化学需氧量（mg/L）", Hj212Factors.describe("w01018"));
    }

    /**
     * 联网激活用到的硬件指纹 i23005~i23008
     */
    @Test
    void hardwareFingerprintCodes() {
        assertEquals("数采仪唯一标识", Hj212Factors.get("i23005").name);
        assertEquals("中央处理器编码", Hj212Factors.get("i23006").name);
        assertEquals("i2300x", Hj212Factors.get("i23007").code);
        assertEquals("i2300x", Hj212Factors.get("i23008").code);
        assertEquals("C12", Hj212Factors.get("i23008").dataType);
        assertEquals(Category.SITE_INFO, Hj212Factors.get("i23005").category);
        // 现场端信息不算监测因子
        assertFalse(Hj212Factors.isFactorCode("i23005"));
    }

    /**
     * 2017 版和 2025 版同一个编码含义不同的现场端信息
     */
    @Test
    void siteInfo2017Differs() {
        assertEquals("消解温度设定值", Hj212Factors.get("i13005").name);
        assertEquals("消解时长", Hj212Factors.get("i13005", VERSION_2017).name);
        assertEquals("监测点经度", Hj212Factors.get("i33001").name);
        assertEquals("CEMS 伴热管温度", Hj212Factors.get("i33001", VERSION_2017).name);
        assertEquals("%", Hj212Factors.get("i33102").unit);
        assertEquals("℃", Hj212Factors.get("i33102", VERSION_2017).unit);
        assertEquals("炉膛内上部焚烧温度", Hj212Factors.get("i33315", VERSION_2017).name);
        // 只有 2017 版有的
        assertNull(Hj212Factors.get("i12003"));
        assertEquals("COD 分析仪报警状态", Hj212Factors.get("i12003", VERSION_2017).name);
        assertEquals("数采仪通道通讯状态", Hj212Factors.get("i22101", VERSION_2017).name);
        assertTrue(Hj212Factors.isStandard("i31001", VERSION_2017));
        assertFalse(Hj212Factors.isStandard("i31001", VERSION_2025));
        // 2017 版没有的编码按 2025 版给，isStandard 能分出来
        assertEquals("登录日志", Hj212Factors.get("i21002", VERSION_2017).name);
        assertFalse(Hj212Factors.isStandard("i21002", VERSION_2017));
        assertFalse(Hj212Factors.isStandard("d20105", VERSION_2017));
        assertTrue(Hj212Factors.isStandard("d20105", VERSION_2025));
        // 和 2025 一样的行直接共用
        assertSame(Hj212Factors.get("i23001"), Hj212Factors.get("i23001", VERSION_2017));
    }

    @Test
    void duplicatesIn2017() {
        // 2017 原文 g119xx 印了两次（脱硫率、入口二氧化硫），查找按入口二氧化硫；2025 版脱硫率改为 g135xx
        assertEquals("入口二氧化硫 SO2", Hj212Factors.get("g11901", VERSION_2017).name);
        assertEquals("N3.3", Hj212Factors.get("g11901", VERSION_2017).dataType);
        assertEquals("N4.1", Hj212Factors.get("g11901").dataType);
        assertFalse(Hj212Factors.isStandard("g13501", VERSION_2017));
        // 2017 原文 e701xx 印了两次，第二次是 e711xx 加药量的笔误
        assertEquals("污水提升泵", Hj212Factors.get("e70101", VERSION_2017).name);
        assertFalse(Hj212Factors.isStandard("e71101", VERSION_2017));
        assertEquals("加药量", Hj212Factors.get("e71101").name);
    }

    @Test
    void misprintedUppercaseCodes() {
        assertEquals("w20200", Hj212Factors.get("W20200").code);
        assertEquals("总锡", Hj212Factors.get("w20200").name);
        assertFalse(Hj212Factors.isStandard("w20200", VERSION_2017));
        assertEquals("生产负荷", Hj212Factors.get("I33400", VERSION_2017).name);
        assertTrue(Hj212Factors.isStandard("I33400", VERSION_2017));
        // 其他编码区分大小写
        assertNull(Hj212Factors.get("W01018"));
        assertNull(Hj212Factors.get("la"));
        assertNotNull(Hj212Factors.get("LA"));
    }

    /**
     * 2005 原编码一栏全表：水 49 个、气 45 个，互不重复
     */
    @Test
    void code2005Column() {
        Map<String, String> table = Hj212Versions.codeTable();
        assertEquals(94, table.size());
        long water = Hj212Factors.all(VERSION_2025).stream().filter(f -> !f.code2005.isEmpty() && f.category == Category.WATER).count();
        long gas = Hj212Factors.all(VERSION_2025).stream().filter(f -> !f.code2005.isEmpty() && f.category == Category.GAS).count();
        assertEquals(49, water);
        assertEquals(45, gas);
        table.forEach((c2005, code) -> assertEquals(c2005, Hj212Factors.get(code).code2005, code));
        for (Factor f : Hj212Factors.all(VERSION_2025)) {
            if (!f.code2005.isEmpty()) {
                assertTrue(f.code2005.matches(f.category == Category.WATER ? "\\d{3}|B01" : "\\d{2}|B02|S0[1-8]"), f.code);
            }
        }
        // 2017 版的原编码一栏和 2025 版一致
        for (Factor f : Hj212Factors.all(VERSION_2017)) {
            if (f.category == Category.WATER || f.category == Category.GAS) {
                assertEquals(Hj212Factors.get(f.code).code2005, f.code2005, f.code);
            }
        }
    }

    @Test
    void customFactors() {
        Hj212Factors.register("w99901", "雨水排口液位", "m", 2);
        Factor f = Hj212Factors.get("w99901");
        assertTrue(f.custom);
        assertEquals(2, f.decimals);
        assertEquals(Category.OTHER, f.category);
        assertSame(f, Hj212Factors.get("w99901", VERSION_2017));
        assertFalse(Hj212Factors.isStandard("w99901", VERSION_2025));
        // w99001 是标准里的有机氮；d10101 落在通配编码 d101xx 上；i12003 是 2017 版的编码
        assertThrows(IllegalArgumentException.class, () -> Hj212Factors.register("w99001", "x", "", 0));
        assertThrows(IllegalArgumentException.class, () -> Hj212Factors.register("d10101", "x", "", 0));
        assertThrows(IllegalArgumentException.class, () -> Hj212Factors.register("i12003", "x", "", 0));
        assertThrows(IllegalArgumentException.class, () -> Hj212Factors.register("W20200", "x", "", 0));
        assertEquals("有机氮", Hj212Factors.get("w99001").name);
    }
}
