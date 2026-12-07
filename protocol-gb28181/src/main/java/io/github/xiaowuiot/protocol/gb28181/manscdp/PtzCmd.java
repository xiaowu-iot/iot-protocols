package io.github.xiaowuiot.protocol.gb28181.manscdp;

import java.util.Locale;

/**
 * 前端设备控制指令（PTZCmd）：8 字节，十六进制写在 DeviceControl 里。
 * <pre>
 * 字节1  A5H
 * 字节2  高 4 位版本号（0），低 4 位校验位 = (字节1 高 4 位 + 字节1 低 4 位 + 字节2 高 4 位) % 16
 * 字节3  地址低 8 位
 * 字节4  指令码
 * 字节5  数据1
 * 字节6  数据2
 * 字节7  高 4 位数据3，低 4 位地址高 4 位
 * 字节8  校验码 = 字节1~7 之和 % 256
 * </pre>
 * PTZ 指令（字节4 高两位 00）：bit5 变倍缩小、bit4 变倍放大、bit3 上、bit2 下、bit1 左、bit0 右；
 * 数据1 水平速度、数据2 垂直速度（0~255），数据3 变倍速度（0~15）。
 * <br>
 * FI 指令（字节4 高四位 0100）：bit3 光圈缩小、bit2 光圈放大、bit1 聚焦近、bit0 聚焦远；数据1 聚焦速度、数据2 光圈速度。
 * <br>
 * 停止：PTZ 指令码 00（{@code A50F0100000000B5}）。
 */
public final class PtzCmd {

    public static final int PRESET_SET = 0x81;
    public static final int PRESET_CALL = 0x82;
    public static final int PRESET_DELETE = 0x83;

    private static final int HEAD = 0xA5;

    private final byte[] bytes;

    private PtzCmd(byte[] bytes) {
        this.bytes = bytes;
    }

    /**
     * 通用构造。
     *
     * @param address 设备地址 0~4095，一般填 1
     */
    public static PtzCmd of(int code, int data1, int data2, int data3, int address) {
        byte[] b = new byte[8];
        b[0] = (byte) HEAD;
        int version = 0;
        int check = ((HEAD >> 4) + (HEAD & 0xF) + version) % 16;
        b[1] = (byte) ((version << 4) | check);
        b[2] = (byte) (address & 0xFF);
        b[3] = (byte) code;
        b[4] = (byte) clamp(data1, 255);
        b[5] = (byte) clamp(data2, 255);
        b[6] = (byte) ((clamp(data3, 15) << 4) | ((address >> 8) & 0xF));
        int sum = 0;
        for (int i = 0; i < 7; i++) {
            sum += b[i] & 0xFF;
        }
        b[7] = (byte) (sum % 256);
        return new PtzCmd(b);
    }

    /**
     * 方向和变倍。
     *
     * @param pan   -1 左、0 不动、1 右
     * @param tilt  -1 下、0 不动、1 上
     * @param zoom  -1 缩小（广角）、0 不动、1 放大（长焦）
     * @param speed 水平、垂直速度 0~255
     * @param zoomSpeed 变倍速度 0~15
     */
    public static PtzCmd move(int pan, int tilt, int zoom, int speed, int zoomSpeed) {
        int code = 0;
        if (pan > 0) {
            code |= 0x01;
        } else if (pan < 0) {
            code |= 0x02;
        }
        if (tilt < 0) {
            code |= 0x04;
        } else if (tilt > 0) {
            code |= 0x08;
        }
        if (zoom > 0) {
            code |= 0x10;
        } else if (zoom < 0) {
            code |= 0x20;
        }
        return of(code, pan != 0 ? speed : 0, tilt != 0 ? speed : 0, zoom != 0 ? zoomSpeed : 0, 1);
    }

    /**
     * 聚焦和光圈。
     *
     * @param focus -1 近、0 不动、1 远
     * @param iris  -1 缩小、0 不动、1 放大
     */
    public static PtzCmd focusIris(int focus, int iris, int speed) {
        int code = 0x40;
        if (focus > 0) {
            code |= 0x01;
        } else if (focus < 0) {
            code |= 0x02;
        }
        if (iris > 0) {
            code |= 0x04;
        } else if (iris < 0) {
            code |= 0x08;
        }
        return of(code, focus != 0 ? speed : 0, iris != 0 ? speed : 0, 0, 1);
    }

    /** 停止所有动作（PTZ 和 FI 都停） */
    public static PtzCmd stop() {
        return of(0, 0, 0, 0, 1);
    }

    /** 预置位：{@link #PRESET_SET} / {@link #PRESET_CALL} / {@link #PRESET_DELETE}，序号 1~255 */
    public static PtzCmd preset(int op, int index) {
        return of(op, 0, index, 0, 1);
    }

    public static PtzCmd parse(String hex) {
        String h = hex.trim();
        if (h.length() != 16) {
            throw new ManscdpException("PTZCmd 长度不对：" + hex);
        }
        byte[] b = new byte[8];
        for (int i = 0; i < 8; i++) {
            b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return new PtzCmd(b);
    }

    public int code() {
        return bytes[3] & 0xFF;
    }

    public int data1() {
        return bytes[4] & 0xFF;
    }

    public int data2() {
        return bytes[5] & 0xFF;
    }

    public int data3() {
        return (bytes[6] >> 4) & 0xF;
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    /** 大写十六进制，16 个字符 */
    public String hex() {
        StringBuilder sb = new StringBuilder(16);
        for (byte x : bytes) {
            sb.append(String.format(Locale.ROOT, "%02X", x & 0xFF));
        }
        return sb.toString();
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }

    @Override
    public String toString() {
        return hex();
    }
}
