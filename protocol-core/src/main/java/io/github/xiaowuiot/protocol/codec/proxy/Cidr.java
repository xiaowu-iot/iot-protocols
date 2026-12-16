package io.github.xiaowuiot.protocol.codec.proxy;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 一个 IP 段（CIDR，如 10.0.0.0/8、2001:db8::/32），也可以是单个 IP。IPv4 和 IPv6 都支持，只认数字地址，不做域名解析。
 */
public final class Cidr {

    private final byte[] network;
    private final int prefix;
    private final String text;

    private Cidr(byte[] network, int prefix, String text) {
        this.network = network;
        this.prefix = prefix;
        this.text = text;
    }

    /**
     * @throws IllegalArgumentException 格式不对
     */
    public static Cidr parse(String s) {
        if (s == null || s.trim().isEmpty()) {
            throw new IllegalArgumentException("IP 段为空");
        }
        String t = s.trim();
        int slash = t.indexOf('/');
        String ip = slash < 0 ? t : t.substring(0, slash);
        byte[] addr = literal(ip);
        int max = addr.length * 8;
        int prefix = max;
        if (slash >= 0) {
            try {
                prefix = Integer.parseInt(t.substring(slash + 1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("IP 段的前缀长度不对：" + s);
            }
            if (prefix < 0 || prefix > max) {
                throw new IllegalArgumentException("IP 段的前缀长度不对：" + s);
            }
        }
        return new Cidr(mask(addr, prefix), prefix, t);
    }

    public boolean contains(InetAddress address) {
        if (address == null) {
            return false;
        }
        byte[] a = address.getAddress();
        if (a.length != network.length) {
            // IPv4 映射的 IPv6 地址（::ffff:10.0.0.1）按 IPv4 比
            if (a.length == 16 && network.length == 4 && isV4Mapped(a)) {
                byte[] v4 = new byte[4];
                System.arraycopy(a, 12, v4, 0, 4);
                a = v4;
            } else {
                return false;
            }
        }
        byte[] m = mask(a, prefix);
        for (int i = 0; i < m.length; i++) {
            if (m[i] != network[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isV4Mapped(byte[] a) {
        for (int i = 0; i < 10; i++) {
            if (a[i] != 0) {
                return false;
            }
        }
        return a[10] == (byte) 0xFF && a[11] == (byte) 0xFF;
    }

    private static byte[] mask(byte[] addr, int prefix) {
        byte[] out = addr.clone();
        for (int i = 0; i < out.length; i++) {
            int bits = Math.max(0, Math.min(8, prefix - i * 8));
            out[i] = (byte) (out[i] & (bits == 0 ? 0 : (0xFF << (8 - bits))));
        }
        return out;
    }

    /** 只接受数字地址：含字母的必须是 IPv6（带冒号），否则当域名拒绝，避免启动时去做 DNS 解析 */
    private static byte[] literal(String ip) {
        boolean v6 = ip.indexOf(':') >= 0;
        if (!v6 && !ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            throw new IllegalArgumentException("不是 IP 地址：" + ip);
        }
        if (v6 && !ip.matches("[0-9A-Fa-f:.]+")) {
            throw new IllegalArgumentException("不是 IP 地址：" + ip);
        }
        try {
            return InetAddress.getByName(ip).getAddress();
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("不是 IP 地址：" + ip, e);
        }
    }

    @Override
    public String toString() {
        return text;
    }
}
