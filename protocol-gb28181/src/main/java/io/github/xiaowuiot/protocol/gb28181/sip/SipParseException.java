package io.github.xiaowuiot.protocol.gb28181.sip;

/**
 * 报文格式不对（起始行、头、Content-Length……）。
 */
public class SipParseException extends RuntimeException {

    public SipParseException(String message) {
        super(message);
    }
}
