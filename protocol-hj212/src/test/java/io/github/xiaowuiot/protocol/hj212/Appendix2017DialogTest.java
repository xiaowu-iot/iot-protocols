package io.github.xiaowuiot.protocol.hj212;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;

/**
 * HJ 212—2017 附录 C 逐张对话回放（C.1~C.50）。原文自身的毛病：
 * <ul>
 *     <li>C.22、C.34 的回包 Flag=5 要求应答，表里没印 9014，平台照 Flag 回</li>
 *     <li>C.43 的 9011 QN 印成 20101110010101001，归不到请求上，结果不算成功</li>
 * </ul>
 */
class Appendix2017DialogTest {

    static List<String> tables() {
        return AppendixDialogChecks.tables("2017", 50);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tables")
    void replay(String table) {
        AppendixDialogChecks.replay("2017", table, false);
    }
}
