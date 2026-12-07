package io.github.xiaowuiot.protocol.gb28181.manscdp;

import java.util.Collections;
import java.util.Map;

/**
 * 目录里的一项（通道、行政区划、业务分组、虚拟组织……）。
 * <p>
 * 两版标准的目录字段有增减，这里只把常用的解成字段，全部原始字段平铺在 {@link #fields} 里（嵌套的用 . 连接，
 * 比如 {@code Info.PTZType}），不认识的也保留。
 */
public final class CatalogItem {

    public final String deviceId;
    public final String name;
    public final String manufacturer;
    public final String model;
    public final String owner;
    public final String civilCode;
    public final String address;
    /** 是否有子设备：1 有、0 没有 */
    public final Integer parental;
    public final String parentId;
    public final String ipAddress;
    public final Integer port;
    /** ON / OFF（也有设备写 ONLINE / OFFLINE） */
    public final String status;
    public final Double longitude;
    public final Double latitude;
    /** 摄像机结构类型：1 球机 2 半球 3 固定枪机 4 遥控枪机（云台面板据此判断能不能控） */
    public final Integer ptzType;
    /** 订阅通知里的事件：ON / OFF / VLOST / DEFECT / ADD / DEL / UPDATE，目录查询应答里没有 */
    public final String event;
    public final Map<String, String> fields;

    CatalogItem(XmlNode n) {
        this.deviceId = n.childText("DeviceID");
        this.name = n.childText("Name");
        this.manufacturer = n.childText("Manufacturer");
        this.model = n.childText("Model");
        this.owner = n.childText("Owner");
        this.civilCode = n.childText("CivilCode");
        this.address = n.childText("Address");
        this.parental = n.childInt("Parental");
        this.parentId = n.childText("ParentID");
        this.ipAddress = n.childText("IPAddress");
        this.port = n.childInt("Port");
        this.status = n.childText("Status");
        this.longitude = n.childDouble("Longitude");
        this.latitude = n.childDouble("Latitude");
        Integer ptz = n.childInt("Info/PTZType");
        this.ptzType = ptz != null ? ptz : n.childInt("PTZType");
        this.event = n.childText("Event");
        this.fields = Collections.unmodifiableMap(n.flatten());
    }

    /** 状态是否在线：ON / ONLINE 算在线，其余（含没写）算离线。 */
    public boolean online() {
        return status != null && (status.equalsIgnoreCase("ON") || status.equalsIgnoreCase("ONLINE"));
    }

    /** 20 位编码里的类型码（第 11~13 位），编码长度不对返回 null。 */
    public String typeCode() {
        return GbCode.typeCode(deviceId);
    }

    @Override
    public String toString() {
        return deviceId + " " + name;
    }
}
