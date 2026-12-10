package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.hj212.AppendixFixtures.Row;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;

/**
 * HJ 212—2017 附录 C 的全部报文（表 C.1~C.50，155 条）
 */
class Appendix2017MessageTest {

    static List<Row> rows() {
        return AppendixFixtures.appendixC("2017");
    }

    @Test
    void everyTableHasMessages() {
        AppendixMessageChecks.tablesComplete("2017", 50, 155);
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
