package io.github.xiaowuiot.protocol.gb19056;

/**
 * 记录仪数据包不合法，或者记录仪回了出错应答
 */
public class Gb19056Exception extends RuntimeException {

    public Gb19056Exception(String message) {
        super(message);
    }
}
