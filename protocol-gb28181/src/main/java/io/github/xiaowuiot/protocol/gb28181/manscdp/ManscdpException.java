package io.github.xiaowuiot.protocol.gb28181.manscdp;

/**
 * MANSCDP 正文不合法（XML 写坏了、缺 CmdType 等）。
 */
public class ManscdpException extends RuntimeException {

    public ManscdpException(String message) {
        super(message);
    }
}
