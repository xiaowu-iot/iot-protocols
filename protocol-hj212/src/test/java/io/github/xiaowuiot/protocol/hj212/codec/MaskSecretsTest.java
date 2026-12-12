package io.github.xiaowuiot.protocol.hj212.codec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 丢弃帧写日志前把访问密码、新密码、新密钥打码。
 */
class MaskSecretsTest {

    @Test
    void masksPasswordAndKeys() {
        String frame = "##0101QN=20160801085857223;ST=32;CN=1062;PW=100000;MN=010000A8900016F000169DC0;Flag=5;"
                + "CP=&&NewPW=654321;NewSK=1234567890abcdef&&1C80";
        assertEquals("##0101QN=20160801085857223;ST=32;CN=1062;PW=******;MN=010000A8900016F000169DC0;Flag=5;"
                + "CP=&&NewPW=******;NewSK=******&&1C80", Hj212Codecs.maskSecrets(frame));
    }

    @Test
    void leavesOtherFieldsAlone() {
        // 字段名里带 PW 的其他内容（比如因子编码、MN）不受影响
        String text = "QN=1;MN=PW0001;CP=&&a01PW=1&&";
        assertEquals(text, Hj212Codecs.maskSecrets(text));
        assertEquals("PW=******,MN=1", Hj212Codecs.maskSecrets("PW=abc,MN=1"));
        assertNull(Hj212Codecs.maskSecrets(null));
    }
}
