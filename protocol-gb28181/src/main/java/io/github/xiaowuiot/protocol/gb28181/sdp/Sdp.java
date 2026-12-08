package io.github.xiaowuiot.protocol.gb28181.sdp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 28181 点播用到的 SDP（RFC 4566 子集 + 28181 扩展的 y=、f= 行）。
 * <p>
 * 只认一路 m=video（点播只要视频这一路，音频复用在 PS 里）。按行保存，未知的行原样保留。
 */
public final class Sdp {

    /** PS 流的 rtpmap，平台点播时都按 PS 收 */
    public static final String[] DEFAULT_RTPMAP = {"96 PS/90000", "98 H264/90000", "97 MPEG4/90000", "99 H265/90000"};

    private final List<String> lines;

    private Sdp(List<String> lines) {
        this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
    }

    public static Sdp parse(byte[] body) {
        return parse(new String(body, StandardCharsets.UTF_8));
    }

    public static Sdp parse(String text) {
        List<String> lines = new ArrayList<>();
        for (String l : text.split("\r?\n")) {
            String t = l.trim();
            if (t.length() >= 2 && t.charAt(1) == '=') {
                lines.add(t);
            }
        }
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("SDP 为空");
        }
        return new Sdp(lines);
    }

    /**
     * 平台发给设备的点播 SDP（INVITE 正文）。
     *
     * @param sessionName Play（实时）/ Playback（回放）/ Download（下载）
     * @param owner       o= 行里的用户名，填平台的 20 位编码
     * @param ip          收流地址（流媒体服务器对设备可达的地址）
     * @param port        收流端口
     * @param ssrc        10 位十进制 SSRC，写在 y= 行
     * @param transport   传输方式
     */
    public static Sdp offer(String sessionName, String owner, String ip, int port, String ssrc, MediaTransport transport) {
        List<String> l = new ArrayList<>();
        String family = ip.contains(":") ? "IP6" : "IP4";
        l.add("v=0");
        l.add("o=" + owner + " 0 0 IN " + family + " " + ip);
        l.add("s=" + sessionName);
        l.add("c=IN " + family + " " + ip);
        l.add("t=0 0");
        StringBuilder m = new StringBuilder("m=video ").append(port).append(transport.tcp() ? " TCP/RTP/AVP" : " RTP/AVP");
        for (String r : DEFAULT_RTPMAP) {
            m.append(' ').append(r, 0, r.indexOf(' '));
        }
        l.add(m.toString());
        l.add("a=recvonly");
        for (String r : DEFAULT_RTPMAP) {
            l.add("a=rtpmap:" + r);
        }
        if (transport == MediaTransport.TCP_PASSIVE) {
            l.add("a=setup:passive");
            l.add("a=connection:new");
        } else if (transport == MediaTransport.TCP_ACTIVE) {
            l.add("a=setup:active");
            l.add("a=connection:new");
        }
        l.add("y=" + ssrc);
        return new Sdp(l);
    }

    /**
     * 发流一方（设备、下级平台）回给点播方的 SDP（INVITE 的 200 OK 正文）：只有一路 PS 视频，a=sendonly。
     * TCP 时 a=setup 和点播方相反：点播方 passive（它监听）这边写 active（这边去连），反之亦然。
     *
     * @param owner     o= 行里的用户名，填通道编码
     * @param ip        发流地址（流媒体服务器的地址）
     * @param port      发流端口（TCP 由点播方来连时是这边监听的端口）
     * @param ssrc      SSRC，写在 y= 行，为空时不写
     * @param transport 点播方 SDP 里的传输方式（{@link #transport()}，站在点播方看）
     */
    public static Sdp answer(String sessionName, String owner, String ip, int port, String ssrc,
                             MediaTransport transport) {
        List<String> l = new ArrayList<>();
        String family = ip.contains(":") ? "IP6" : "IP4";
        l.add("v=0");
        l.add("o=" + owner + " 0 0 IN " + family + " " + ip);
        l.add("s=" + (sessionName == null || sessionName.isEmpty() ? "Play" : sessionName));
        l.add("c=IN " + family + " " + ip);
        l.add("t=0 0");
        l.add("m=video " + port + (transport.tcp() ? " TCP/RTP/AVP 96" : " RTP/AVP 96"));
        l.add("a=sendonly");
        l.add("a=rtpmap:96 PS/90000");
        if (transport == MediaTransport.TCP_PASSIVE) {
            l.add("a=setup:active");
            l.add("a=connection:new");
        } else if (transport == MediaTransport.TCP_ACTIVE) {
            l.add("a=setup:passive");
            l.add("a=connection:new");
        }
        if (ssrc != null && !ssrc.isEmpty()) {
            l.add("y=" + ssrc);
        }
        l.add("f=");
        return new Sdp(l);
    }

    /** 第一个以 type= 开头的行的值，没有返回 null */
    public String value(char type) {
        String prefix = type + "=";
        for (String l : lines) {
            if (l.startsWith(prefix)) {
                return l.substring(2);
            }
        }
        return null;
    }

    public List<String> attributes() {
        List<String> out = new ArrayList<>();
        for (String l : lines) {
            if (l.startsWith("a=")) {
                out.add(l.substring(2));
            }
        }
        return out;
    }

    /** c= 行的地址；没有 c= 行时用 o= 行的地址 */
    public String connectionAddress() {
        String c = value('c');
        if (c == null) {
            c = value('o');
        }
        if (c == null) {
            return null;
        }
        String[] p = c.trim().split("\\s+");
        return p[p.length - 1];
    }

    /** m=video 的端口，没有返回 -1 */
    public int mediaPort() {
        String[] m = videoLine();
        if (m == null || m.length < 2) {
            return -1;
        }
        String port = m[1];
        int slash = port.indexOf('/');
        try {
            return Integer.parseInt(slash < 0 ? port : port.substring(0, slash));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 按 m= 行的协议和 a=setup 判断传输方式（站在发这份 SDP 的一方看） */
    public MediaTransport transport() {
        String[] m = videoLine();
        boolean tcp = m != null && m.length > 2 && m[2].toUpperCase(Locale.ROOT).startsWith("TCP");
        if (!tcp) {
            return MediaTransport.UDP;
        }
        String setup = attribute("setup");
        return "active".equalsIgnoreCase(setup) ? MediaTransport.TCP_ACTIVE : MediaTransport.TCP_PASSIVE;
    }

    /** y= 行的 SSRC，没有返回 null */
    public String ssrc() {
        String y = value('y');
        return y == null ? null : y.trim();
    }

    public String sessionName() {
        return value('s');
    }

    /** a=name:value 的 value；a=name 没有值返回空串；没有返回 null */
    public String attribute(String name) {
        for (String a : attributes()) {
            if (a.equalsIgnoreCase(name)) {
                return "";
            }
            if (a.regionMatches(true, 0, name + ":", 0, name.length() + 1)) {
                return a.substring(name.length() + 1).trim();
            }
        }
        return null;
    }

    private String[] videoLine() {
        for (String l : lines) {
            if (l.startsWith("m=video")) {
                return l.substring(2).trim().split("\\s+");
            }
        }
        return null;
    }

    public List<String> lines() {
        return lines;
    }

    public byte[] encode() {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(l).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return new String(encode(), StandardCharsets.UTF_8);
    }
}
