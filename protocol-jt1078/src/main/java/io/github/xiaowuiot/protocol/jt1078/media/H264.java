package io.github.xiaowuiot.protocol.jt1078.media;

import java.util.ArrayList;
import java.util.List;

/**
 * H.264 / H.265 码流（Annex B）的拆分：终端推上来的帧是"起始码 00 00 01 / 00 00 00 01 + NAL"的序列，
 * FLV 里要的是"4 字节长度 + NAL"，参数集（SPS、PPS，H.265 还有 VPS）要单独放进序列头。
 */
public final class H264 {

    public static final int NAL_SLICE = 1;
    public static final int NAL_IDR = 5;
    public static final int NAL_SEI = 6;
    public static final int NAL_SPS = 7;
    public static final int NAL_PPS = 8;
    public static final int NAL_AUD = 9;

    public static final int HEVC_VPS = 32;
    public static final int HEVC_SPS = 33;
    public static final int HEVC_PPS = 34;
    public static final int HEVC_AUD = 35;

    private H264() {
    }

    /**
     * 按起始码拆出 NAL（不含起始码）
     */
    public static List<byte[]> split(byte[] data) {
        List<byte[]> list = new ArrayList<>();
        int n = data.length;
        int start = -1;
        int i = 0;
        while (i + 2 < n) {
            if (data[i] == 0 && data[i + 1] == 0 && (data[i + 2] == 1 || (i + 3 < n && data[i + 2] == 0 && data[i + 3] == 1))) {
                int codeLength = data[i + 2] == 1 ? 3 : 4;
                if (start >= 0) {
                    add(list, data, start, i);
                }
                start = i + codeLength;
                i = start;
            } else {
                i++;
            }
        }
        if (start >= 0) {
            add(list, data, start, n);
        } else if (n > 0) {
            // 没有起始码：有的终端每包就是一个裸 NAL
            list.add(data);
        }
        return list;
    }

    private static void add(List<byte[]> list, byte[] data, int from, int to) {
        // 去掉 NAL 末尾的 0（下一个 4 字节起始码的第一个 0 会被算进来）
        while (to > from && data[to - 1] == 0) {
            to--;
        }
        if (to > from) {
            byte[] nal = new byte[to - from];
            System.arraycopy(data, from, nal, 0, nal.length);
            list.add(nal);
        }
    }

    /**
     * 去掉防竞争字节：编码器在 NAL 里遇到 00 00 后面跟 00~03 时插入一个 03，按位读字段之前要先去掉
     */
    public static byte[] removeEmulationPrevention(byte[] nal) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(nal.length);
        int zeros = 0;
        for (byte b : nal) {
            if (zeros >= 2 && b == 3) {
                zeros = 0;
                continue;
            }
            zeros = b == 0 ? zeros + 1 : 0;
            out.write(b);
        }
        return out.toByteArray();
    }

    public static int type(byte[] nal) {
        return nal[0] & 0x1F;
    }

    public static int hevcType(byte[] nal) {
        return (nal[0] >> 1) & 0x3F;
    }

    /** H.264 SPS 第 2 字节 profile_idc 的取值 */
    private static final int[] AVC_PROFILES = {66, 77, 88, 100, 110, 122, 244, 44, 83, 86, 118, 128, 134, 135, 138, 139};

    /**
     * 按参数集认真实编码：有的终端负载类型填错（H.265 的流标成 98 H.264，或者反过来），
     * 按标的类型封装，播放器拿到对不上的序列头会直接解码失败。
     * <ul>
     * <li>H.265 的 VPS / SPS：NAL 头两字节是 40 01 / 42 01（H.264 里对应的类型 0、2 实际不会出现）</li>
     * <li>H.264 的 SPS：类型 7、nal_ref_idc 不为 0，第 2 字节是 profile_idc（66、77、100 等，H.265 这里是 01）</li>
     * </ul>
     *
     * @return true 是 H.265，false 是 H.264，这一帧没有参数集判断不了返回 null
     */
    public static Boolean detectHevc(List<byte[]> nals) {
        for (byte[] n : nals) {
            if (n.length < 2) {
                continue;
            }
            int b0 = n[0] & 0xFF;
            int b1 = n[1] & 0xFF;
            if ((b0 == 0x40 || b0 == 0x42) && b1 == 0x01) {
                return Boolean.TRUE;
            }
            if ((b0 & 0x9F) == NAL_SPS && (b0 & 0x60) != 0 && n.length >= 4) {
                for (int p : AVC_PROFILES) {
                    if (b1 == p) {
                        return Boolean.FALSE;
                    }
                }
            }
        }
        return null;
    }
}
