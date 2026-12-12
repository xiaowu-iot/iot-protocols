package io.github.xiaowuiot.protocol.hj212;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 版本识别和 2005 版编码转换
 */
class VersionsTest {

    private static Hj212Packet packet(String st, int flag, String mn, String cp) {
        return Hj212Format.parse("QN=20261018080000000;ST=" + st + ";CN=2011;PW=123456;MN=" + mn + ";Flag=" + flag
                + ";CP=&&DataTime=20261018080000;" + cp + "&&");
    }

    private static final String MN_2005 = "88888880000002";
    private static final String MN_24 = "010000A8900016F000169DC0";

    @ParameterizedTest(name = "Flag={0} MN 长 {1}")
    @CsvSource({
            "0, 14, 2005, 0",
            "1, 14, 2005, 0",
            "0, 24, 2017, 1",
            "1, 24, 2017, 1",
            "4, 24, 2017, 1",
            "5, 14, 2017, 1",
            "8, 24, 2025, 2",
            "11, 24, 2025, 2",
            "12, 24, unknown(3), 3",
            "13, 14, unknown(3), 3",
            "17, 24, unknown(4), 4",
    })
    void detect(int flag, int mnLength, String name, int version) {
        Hj212Packet p = packet("32", flag, mnLength == 24 ? MN_24 : MN_2005, "w01018-Rtd=1");
        assertEquals(name, Hj212Versions.detect(p));
        assertEquals(version, Hj212Versions.detectVersion(p));
    }

    @Test
    void unknownVersionNotNormalized() {
        Hj212Packet p = packet("32", 13, MN_2005, "011-Rtd=48.6");
        assertSame(p, Hj212Versions.normalize(p, null));
    }

    @Test
    void normalizeWater2005() {
        Hj212Packet p = packet("32", 1, MN_2005, "B01-Rtd=12.5;011-Rtd=48.6;060-Rtd=1.32;101-Rtd=0.21;001-Rtd=7.21;065-Rtd=9.9");
        Map<String, String> original = new HashMap<>();
        Hj212Packet n = Hj212Versions.normalize(p, original);
        assertEquals("12.5", n.getFactors().get("w00000").get("Rtd"));
        assertEquals("48.6", n.getFactors().get("w01018").get("Rtd"));
        assertEquals("1.32", n.getFactors().get("w21003").get("Rtd"));
        assertEquals("0.21", n.getFactors().get("w21011").get("Rtd"));
        assertEquals("7.21", n.getFactors().get("w01001").get("Rtd"));
        assertEquals("9.9", n.getFactors().get("w21001").get("Rtd"));
        assertEquals("101", original.get("w21011"));
        assertEquals("B01", original.get("w00000"));
        assertEquals(6, original.size());
        // 原包不变
        assertTrue(p.getFactors().containsKey("011"));
        assertEquals("20261018080000", n.getParam("DataTime"));
    }

    @Test
    void normalizeGas2005() {
        Hj212Packet p = packet("31", 1, MN_2005, "01-Rtd=10.1;02-Rtd=35.2;03-Rtd=50.3;S01-Rtd=8.5;S03-Rtd=120.0;B02-Rtd=60.0;37-Rtd=1");
        Map<String, String> original = new HashMap<>();
        Hj212Packet n = Hj212Versions.normalize(p, original);
        assertEquals("10.1", n.getFactors().get("a34013").get("Rtd"));
        assertEquals("35.2", n.getFactors().get("a21026").get("Rtd"));
        assertEquals("50.3", n.getFactors().get("a21002").get("Rtd"));
        assertEquals("8.5", n.getFactors().get("a19001").get("Rtd"));
        assertEquals("120.0", n.getFactors().get("a01012").get("Rtd"));
        assertEquals("60.0", n.getFactors().get("a00000").get("Rtd"));
        assertEquals("1", n.getFactors().get("a01010").get("Rtd"));
        assertEquals("S01", original.get("a19001"));
    }

    /**
     * 按 ST 选表：水的 ST 只查水表，气的 ST 只查气表，其他 ST 两表合查
     */
    @ParameterizedTest(name = "{0} ST={1}")
    @CsvSource({
            "001, 32, w01001",
            "001, 21, w01001",
            "001, 43, w01001",
            "001, 31, 001",
            "02, 31, a21026",
            "02, 22, a21026",
            "02, 42, a21026",
            "02, 32, 02",
            "S01, 31, a19001",
            "S01, 32, S01",
            "B01, 32, w00000",
            "B02, 32, B02",
            "02, 91, a21026",
            "060, , w21003",
            "999, 32, 999",
    })
    void toCode2017BySt(String code2005, String st, String expected) {
        assertEquals(expected, Hj212Versions.toCode2017(code2005, st));
    }

    @Test
    void legacyLookupStillMerged() {
        assertEquals("w01018", Hj212Versions.toCode2017("011"));
        assertEquals("a21026", Hj212Versions.toCode2017("02"));
        assertEquals("w99001", Hj212Versions.toCode2017("061"));
        assertEquals("a99051", Hj212Versions.toCode2017("12"));
        assertEquals("w01014", Hj212Versions.toCode2017("w01014"));
        assertEquals("w01018", Hj212Versions.codeTable().get("011"));
        assertThrows(UnsupportedOperationException.class, () -> Hj212Versions.codeTable().put("x", "y"));
    }

    @Test
    void mismatchedStKeepsOriginal() {
        // 废水排口的数采仪发来气的原编码：不转换，留给下游判断
        Hj212Packet p = packet("32", 1, MN_2005, "02-Rtd=35.2;011-Rtd=48.6");
        Map<String, String> original = new HashMap<>();
        Hj212Packet n = Hj212Versions.normalize(p, original);
        assertEquals("35.2", n.getFactors().get("02").get("Rtd"));
        assertEquals("48.6", n.getFactors().get("w01018").get("Rtd"));
        assertEquals(1, original.size());
    }
}
