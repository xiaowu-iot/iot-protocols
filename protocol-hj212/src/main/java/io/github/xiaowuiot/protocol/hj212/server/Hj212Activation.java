package io.github.xiaowuiot.protocol.hj212.server;

import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.channel.Channel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 一台等待激活的数采仪（2025 版 6.8、附录 C.2）：没有 MN，连上来先发 1001 上传硬件序号，
 * 上位机核对硬件指纹后用 1002 给它分配入网编码（MN）
 */
public final class Hj212Activation {

    private final Hj212Packet packet;
    private final Channel channel;
    private final long receivedAt;

    Hj212Activation(Hj212Packet packet, Channel channel) {
        this.packet = packet;
        this.channel = channel;
        this.receivedAt = System.currentTimeMillis();
    }

    /**
     * 数采仪唯一标识（i23005）
     */
    public String hardwareSn() {
        return info("i23005");
    }

    /**
     * CPUID（i23006）
     */
    public String cpuId() {
        return info("i23006");
    }

    /**
     * 网络适配器物理地址（i23007、i23008、i23009），没有的不列
     */
    public List<String> macs() {
        List<String> out = new ArrayList<>();
        for (String code : new String[]{"i23007", "i23008", "i23009"}) {
            String v = info(code);
            if (v != null) {
                out.add(v);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public String pw() {
        return packet.getPw();
    }

    public String st() {
        return packet.getSt();
    }

    public String qn() {
        return packet.getQn();
    }

    public int version() {
        return packet.version();
    }

    public Hj212Packet packet() {
        return packet;
    }

    public long receivedAt() {
        return receivedAt;
    }

    /**
     * 原来那条连接还在不在：1002 只能从这条连接发出去
     */
    public boolean isConnected() {
        return channel.isActive();
    }

    Channel channel() {
        return channel;
    }

    private String info(String code) {
        Map<String, String> f = packet.getFactors().get(code);
        return f == null ? null : f.get("Info");
    }

    @Override
    public String toString() {
        return "Hj212Activation{" + hardwareSn() + ", CPUID=" + cpuId() + ", MAC=" + macs() + ", " + channel.remoteAddress() + '}';
    }
}
