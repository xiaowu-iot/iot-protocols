package io.github.xiaowuiot.protocol.gb28181.server;

import io.github.xiaowuiot.protocol.gb28181.sip.SipCodec;
import io.github.xiaowuiot.protocol.gb28181.sip.SipIds;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 测试用的模拟国标设备：UDP 或 TCP，手工拼报文、收报文。
 */
class TestDevice implements Closeable {

    final String id;
    final boolean tcp;
    private final InetSocketAddress server;
    private DatagramSocket udp;
    private Socket socket;
    private InputStream in;

    TestDevice(String id, InetSocketAddress server, boolean tcp) throws IOException {
        this.id = id;
        this.server = server;
        this.tcp = tcp;
        if (tcp) {
            socket = new Socket(server.getAddress(), server.getPort());
            socket.setSoTimeout(3000);
            in = socket.getInputStream();
        } else {
            udp = new DatagramSocket(0, server.getAddress());
            udp.setSoTimeout(3000);
        }
    }

    int localPort() {
        return tcp ? socket.getLocalPort() : udp.getLocalPort();
    }

    String via(String branch) {
        return "SIP/2.0/" + (tcp ? "TCP" : "UDP") + " 127.0.0.1:" + localPort() + ";rport;branch=" + branch;
    }

    String register(String authorization, int cseq, int expires) {
        return "REGISTER sip:34020000002000000001@3402000000 SIP/2.0\r\n"
                + "Via: " + via(SipIds.branch()) + "\r\n"
                + "From: <sip:" + id + "@3402000000>;tag=reg1\r\n"
                + "To: <sip:" + id + "@3402000000>\r\n"
                + "Call-ID: reg-" + id + "\r\n"
                + "CSeq: " + cseq + " REGISTER\r\n"
                + "Contact: <sip:" + id + "@127.0.0.1:" + localPort() + ">\r\n"
                + "Max-Forwards: 70\r\n"
                + "User-Agent: Test Camera\r\n"
                + "Expires: " + expires + "\r\n"
                + (authorization == null ? "" : "Authorization: " + authorization + "\r\n")
                + "Content-Length: 0\r\n\r\n";
    }

    String message(String branch, int cseq, String body) {
        int len = body.getBytes(StandardCharsets.UTF_8).length;
        return "MESSAGE sip:34020000002000000001@3402000000 SIP/2.0\r\n"
                + "Via: " + via(branch) + "\r\n"
                + "From: <sip:" + id + "@3402000000>;tag=m" + cseq + "\r\n"
                + "To: <sip:34020000002000000001@3402000000>\r\n"
                + "Call-ID: msg-" + branch + "\r\n"
                + "CSeq: " + cseq + " MESSAGE\r\n"
                + "Content-Type: Application/MANSCDP+xml\r\n"
                + "Max-Forwards: 70\r\n"
                + "Content-Length: " + len + "\r\n\r\n" + body;
    }

    void send(String text) throws IOException {
        send(text.getBytes(StandardCharsets.UTF_8));
    }

    void send(SipMessage m) throws IOException {
        send(m.encode());
    }

    void send(byte[] data) throws IOException {
        if (tcp) {
            socket.getOutputStream().write(data);
            socket.getOutputStream().flush();
        } else {
            udp.send(new DatagramPacket(data, data.length, server));
        }
    }

    SipMessage receive() throws IOException {
        if (!tcp) {
            byte[] buf = new byte[65536];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            udp.receive(p);
            return SipCodec.parse(buf, 0, p.getLength());
        }
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("连接已关闭");
            }
            if (head.size() == 0 && (b == '\r' || b == '\n')) {
                continue;
            }
            head.write(b);
            byte[] h = head.toByteArray();
            int n = h.length;
            if (n >= 4 && h[n - 4] == '\r' && h[n - 3] == '\n' && h[n - 2] == '\r' && h[n - 1] == '\n') {
                break;
            }
        }
        String h = new String(head.toByteArray(), StandardCharsets.UTF_8);
        int len = 0;
        for (String line : h.split("\r\n")) {
            if (line.toLowerCase().startsWith("content-length:")) {
                len = Integer.parseInt(line.substring(15).trim());
            }
        }
        byte[] body = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(body, off, len - off);
            if (n < 0) {
                throw new IOException("连接已关闭");
            }
            off += n;
        }
        head.write(body);
        return SipCodec.parse(head.toByteArray());
    }

    SipResponse response() throws IOException {
        SipMessage m = receive();
        if (m.isRequest()) {
            throw new AssertionError("等应答，却收到请求：" + m);
        }
        return (SipResponse) m;
    }

    SipRequest request() throws IOException {
        SipMessage m = receive();
        if (!m.isRequest()) {
            throw new AssertionError("等请求，却收到应答：" + m);
        }
        return (SipRequest) m;
    }

    @Override
    public void close() throws IOException {
        if (tcp) {
            socket.close();
        } else {
            udp.close();
        }
    }
}
