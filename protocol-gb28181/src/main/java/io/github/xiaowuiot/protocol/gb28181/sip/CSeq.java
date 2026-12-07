package io.github.xiaowuiot.protocol.gb28181.sip;

/**
 * CSeq 头：序号 + 方法。
 */
public final class CSeq {

    private final long seq;
    private final String method;

    public CSeq(long seq, String method) {
        this.seq = seq;
        this.method = method;
    }

    public static CSeq parse(String value) {
        String v = value.trim();
        int sp = v.indexOf(' ');
        if (sp < 0) {
            throw new SipParseException("CSeq 格式不对：" + value);
        }
        try {
            return new CSeq(Long.parseLong(v.substring(0, sp).trim()), v.substring(sp + 1).trim());
        } catch (NumberFormatException e) {
            throw new SipParseException("CSeq 序号不对：" + value);
        }
    }

    public long seq() {
        return seq;
    }

    public String method() {
        return method;
    }

    @Override
    public String toString() {
        return seq + " " + method;
    }
}
