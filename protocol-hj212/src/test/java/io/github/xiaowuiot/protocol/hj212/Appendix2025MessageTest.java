package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;

/**
 * HJ 212—2025 附录 C 的全部报文（表 C.1~C.63，188 条）
 */
class Appendix2025MessageTest {

    static List<Row> rows() {
        return AppendixFixtures.appendixC("2025");
    }

    @Test
    void everyTableHasMessages() {
        AppendixMessageChecks.tablesComplete("2025", 63, 188);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void frame(Row r) {
        AppendixMessageChecks.frameMatches(r);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void parse(Row r) {
        AppendixMessageChecks.parsesWithHeader(r);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void anomalies(Row r) {
        AppendixMessageChecks.anomaliesMatch(r);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void orderedFormat(Row r) {
        AppendixMessageChecks.orderedRoundTrip(r);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void strict(Row r) {
        AppendixMessageChecks.strictMode(r);
    }
}
