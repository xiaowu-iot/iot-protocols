package io.github.xiaowuiot.protocol.gb28181.manscdp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 心跳通知（Notify / Keepalive）。Status 为 OK 表示正常；有故障的设备在 Info/DeviceID 里列出故障通道。
 */
public final class Keepalive {

    public final String deviceId;
    public final String status;
    public final List<String> faultDevices;

    private Keepalive(MansMessage m) {
        this.deviceId = m.deviceId();
        this.status = m.root().childText("Status");
        List<String> faults = new ArrayList<>();
        XmlNode info = m.root().child("Info");
        if (info != null) {
            for (XmlNode d : info.children("DeviceID")) {
                if (!d.text().isEmpty()) {
                    faults.add(d.text());
                }
            }
        }
        this.faultDevices = Collections.unmodifiableList(faults);
    }

    public static Keepalive of(MansMessage m) {
        return new Keepalive(m);
    }

    public boolean ok() {
        return status == null || status.equalsIgnoreCase("OK");
    }
}
