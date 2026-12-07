package io.github.xiaowuiot.protocol.gb28181.sip;

/**
 * 信令传输方式。
 */
public enum Transport {
    UDP, TCP;

    public static Transport of(String s) {
        return s != null && s.equalsIgnoreCase("TCP") ? TCP : UDP;
    }
}
