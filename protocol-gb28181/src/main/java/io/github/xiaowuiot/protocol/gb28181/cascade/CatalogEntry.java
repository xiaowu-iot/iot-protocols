package io.github.xiaowuiot.protocol.gb28181.cascade;

import io.github.xiaowuiot.protocol.gb28181.manscdp.XmlNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 目录应答里的一项（业务分组、虚拟组织、通道……）。字段按加入顺序写进 {@code <Item>}，写什么由上层决定：
 * <pre>
 * CatalogEntry.of("34020000001310000001", "粤B12345 通道1")
 *         .field("Manufacturer", "vehicle-hub").field("Parental", 0).field("ParentID", vehicleCode)
 *         .field("Status", "ON").info("PTZType", 3);
 * </pre>
 * 不是线程安全的，构造好交给客户端之后不要再改。
 */
public final class CatalogEntry {

    private final String deviceId;
    private final Map<String, String> fields = new LinkedHashMap<>();
    private final Map<String, String> info = new LinkedHashMap<>();

    private CatalogEntry(String deviceId, String name) {
        if (deviceId == null || deviceId.isEmpty()) {
            throw new IllegalArgumentException("deviceId");
        }
        this.deviceId = deviceId;
        fields.put("Name", name == null ? "" : name);
    }

    public static CatalogEntry of(String deviceId, String name) {
        return new CatalogEntry(deviceId, name);
    }

    public String deviceId() {
        return deviceId;
    }

    public String name() {
        return fields.get("Name");
    }

    /** 一个字段；值为 null 时不写 */
    public CatalogEntry field(String name, Object value) {
        if (value == null) {
            fields.remove(name);
        } else {
            fields.put(name, String.valueOf(value));
        }
        return this;
    }

    public String field(String name) {
        return fields.get(name);
    }

    /** {@code <Info>} 里的字段（如 PTZType）；值为 null 时不写 */
    public CatalogEntry info(String name, Object value) {
        if (value == null) {
            info.remove(name);
        } else {
            info.put(name, String.valueOf(value));
        }
        return this;
    }

    public XmlNode toXml() {
        List<XmlNode> children = new ArrayList<>();
        children.add(XmlNode.text("DeviceID", deviceId));
        for (Map.Entry<String, String> e : fields.entrySet()) {
            children.add(XmlNode.text(e.getKey(), e.getValue()));
        }
        if (!info.isEmpty()) {
            List<XmlNode> in = new ArrayList<>();
            for (Map.Entry<String, String> e : info.entrySet()) {
                in.add(XmlNode.text(e.getKey(), e.getValue()));
            }
            children.add(new XmlNode("Info", null, null, in));
        }
        return new XmlNode("Item", null, null, children);
    }

    @Override
    public String toString() {
        return deviceId + " " + name();
    }
}
