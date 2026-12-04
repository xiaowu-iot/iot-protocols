package io.github.xiaowuiot.protocol.gb32960.inspect;

/**
 * HJ 1239 的报文解析器（帧格式和 GB/T 32960 相同，见 {@link GbInspector}）
 */
public class Hj1239Inspector extends GbInspector {

    public Hj1239Inspector() {
        super(true);
    }
}
