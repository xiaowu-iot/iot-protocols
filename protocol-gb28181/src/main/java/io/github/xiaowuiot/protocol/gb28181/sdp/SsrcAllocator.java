package io.github.xiaowuiot.protocol.gb28181.sdp;

import java.util.HashSet;
import java.util.Set;

/**
 * 点播用的 SSRC 分配：10 位十进制，第 1 位 0 实时 / 1 历史，第 2~6 位取 SIP 域编码的第 4~8 位，后 4 位是序号。
 * 同一时刻正在用的不会重复；释放后可以再分配。线程安全。
 */
public class SsrcAllocator {

    private static final int RANGE = 10000;

    private final String domainPart;
    private final Set<String> inUse = new HashSet<>();
    private int next;

    /** @param domain 平台的 SIP 域（10 位），不够 8 位时补 0 */
    public SsrcAllocator(String domain) {
        String d = domain == null ? "" : domain.replaceAll("\\D", "");
        while (d.length() < 8) {
            d = d + "0";
        }
        this.domainPart = d.substring(3, 8);
    }

    /** @param history true 回放 / 下载，false 实时 */
    public synchronized String allocate(boolean history) {
        for (int i = 0; i < RANGE; i++) {
            int seq = next;
            next = (next + 1) % RANGE;
            if (seq == 0) {
                // 序号 0 留着不用：整段 SSRC 为 0 时不少设备当作「不指定」
                continue;
            }
            String ssrc = (history ? "1" : "0") + domainPart + String.format("%04d", seq);
            if (inUse.add(ssrc)) {
                return ssrc;
            }
        }
        throw new IllegalStateException("SSRC 已用完：同时点播超过 " + (RANGE - 1) + " 路");
    }

    /** 记下一个外部指定的 SSRC（比如重启后接管的流），返回是否之前没被占用 */
    public synchronized boolean reserve(String ssrc) {
        return inUse.add(ssrc);
    }

    public synchronized void release(String ssrc) {
        if (ssrc != null) {
            inUse.remove(ssrc);
        }
    }

    public synchronized int inUse() {
        return inUse.size();
    }
}
